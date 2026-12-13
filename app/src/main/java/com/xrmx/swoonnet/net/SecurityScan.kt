package com.xrmx.swoonnet.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

data class ServiceInfo(val port: Int, val service: String, val detail: String?)

data class SecurityReport(val host: String, val services: List<ServiceInfo>, val findings: List<Finding>) {
    val worst: Severity get() = findings.minByOrNull { it.severity.ordinal }?.severity ?: Severity.OK
}

/**
 * Non-intrusive security check of one device: finds open services, reads the version each one
 * announces (SSH banner, HTTP Server header, FTP banner, TLS details, SMB dialect) and compares them
 * with a built-in list of known-old or vulnerable versions. It never tries passwords or exploits.
 */
object SecurityScanner {

    suspend fun scan(host: String, onStep: (String, Float) -> Unit): SecurityReport = coroutineScope {
        onStep("Finding open services", 0f)
        val ports = (Ports.COMMON.keys + listOf(2222, 8000, 8001, 8090, 9443)).distinct()
        val open = PortScanner.scan(host, ports, timeoutMs = 900, onProgress = { d, t -> onStep("Finding open services", d.toFloat() / t * 0.5f) })
        onStep("Reading service versions", 0.55f)
        val results = open.map { port -> async(Dispatchers.IO) { inspect(host, port) } }.awaitAll()
        val services = results.map { it.first }
        val findings = results.flatMap { it.second }.toMutableList()

        val web = open.filter { it in Ports.WEB }
        val tls = setOf(443, 8443, 5001, 9443)
        if (web.isNotEmpty() && web.none { it in tls }) {
            findings += Finding(Severity.LOW, "Web interface is not encrypted",
                "Port ${web.joinToString()} serves HTTP only. Passwords typed into this device's web page can be captured on the network.")
        }
        if (findings.none { it.severity <= Severity.MEDIUM }) {
            findings.add(0, Finding(Severity.OK, "No known issues found",
                if (open.isEmpty()) "No open services were found." else "None of the ${open.size} open services matched a known-old or risky version."))
        }
        onStep("Done", 1f)
        SecurityReport(host, services, findings.distinctBy { it.title + it.detail }.sortedBy { it.severity.ordinal })
    }

    private fun inspect(host: String, port: Int): Pair<ServiceInfo, List<Finding>> {
        val f = ArrayList<Finding>()
        val name = Ports.name(port)
        var detail: String? = null
        try {
            when (port) {
                22, 2222 -> {
                    val b = banner(host, port)?.lineSequence()?.firstOrNull()?.trim()
                    detail = b
                    if (b != null) f += VulnRules.ssh(b, port)
                }
                21 -> {
                    val b = banner(host, port)?.lineSequence()?.firstOrNull()?.trim()
                    detail = b
                    f += Finding(Severity.MEDIUM, "FTP server on port 21", "FTP sends passwords and files unencrypted. Use SFTP or turn it off if unused.")
                    if (b != null) f += VulnRules.ftp(b)
                }
                23 -> {
                    detail = banner(host, port)?.filter { it.code in 32..126 }?.take(80)?.ifBlank { null }
                    f += Finding(Severity.HIGH, "Telnet is open",
                        "Telnet sends passwords in clear text and is the main way IoT botnets (e.g. Mirai) take over devices. Disable it.")
                }
                25, 110, 143, 587 -> detail = banner(host, port)?.lineSequence()?.firstOrNull()?.trim()
                445 -> {
                    val v1 = smb1Enabled(host)
                    detail = if (v1) "SMBv1 accepted" else "SMBv2+ only"
                    if (v1) f += Finding(Severity.HIGH, "SMBv1 is enabled",
                        "This device accepts SMB version 1, the protocol abused by WannaCry/EternalBlue. Disable SMBv1 and use SMB2/3.", CveDb.smbv1())
                }
                5900 -> {
                    val b = banner(host, port)?.trim()
                    detail = b
                    f += Finding(Severity.MEDIUM, "VNC remote desktop is open", "Make sure VNC has a strong password and isn't reachable from the internet.")
                    if (b != null && b.startsWith("RFB 003.003")) f += Finding(Severity.LOW, "Old VNC protocol (RFB 3.3)", "Uses the oldest VNC protocol with weak authentication.")
                }
                3389 -> f += Finding(Severity.MEDIUM, "Remote Desktop (RDP) is open",
                    "Fine on a trusted LAN, but RDP should never be port-forwarded to the internet. Keep Windows updated (e.g. BlueKeep, CVE-2019-0708).", CveDb.rdpBlueKeep())
                5555 -> f += Finding(Severity.HIGH, "Android Debug Bridge (ADB) over network is open",
                    "Anyone on the network can install apps or run commands on this device. Turn off network/wireless debugging.")
                6379 -> {
                    val r = banner(host, port, "PING\r\n".toByteArray())?.trim()
                    detail = r
                    if (r?.startsWith("+PONG") == true) f += Finding(Severity.HIGH, "Redis has no password", "Redis answers commands without authentication.")
                }
                2375 -> f += Finding(Severity.HIGH, "Docker API without TLS (port 2375)", "Anyone on the network can control containers on this host, which equals root access.")
                9200, 27017 -> f += Finding(Severity.MEDIUM, "Database port is open (${name})", "Check that authentication is enabled; these databases have often been left open.")
                1883 -> f += Finding(Severity.LOW, "MQTT without TLS", "Smart-home messages on port 1883 are unencrypted; check that the broker needs a password.")
                7547 -> f += Finding(Severity.MEDIUM, "TR-069 management port is open", "ISP remote-management port. Keep the firmware updated.")
                in setOf(443, 8443, 5001, 9443) -> {
                    val r = tlsInfo(host, port)
                    detail = r.first
                    f += r.second
                }
                in Ports.WEB -> {
                    val r = httpInfo(host, port)
                    detail = r.first
                    f += r.second
                }
            }
        } catch (_: Exception) {
        }
        return ServiceInfo(port, name, detail) to f
    }

    private val TLS_PORTS = setOf(443, 8443, 5001, 9443)
    private val USELESS_TITLE = Regex("^(index of|\\d{3}\\b|error|redirect|document moved|moved|untitled|loading|login|log in|sign in|welcome)", RegexOption.IGNORE_CASE)

    /** Quick look at a device's web page during discovery: (page title, Server header). */
    fun webIdentity(host: String, port: Int): Pair<String?, String?>? = try {
        fun get(path: String): String = if (port in TLS_PORTS) {
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
            (ctx.socketFactory.createSocket(connect(host, port, 1500), host, port, true) as SSLSocket).use { s ->
                s.soTimeout = 1500; s.startHandshake(); s.outputStream.write(request(host, port, path)); readSome(s, 16_384)
            }
        } else connect(host, port, 1500).use { s -> s.getOutputStream().write(request(host, port, path)); readSome(s, 16_384) }
        var raw = get("/")
        var h = if (raw.startsWith("HTTP/")) parseHttp(raw) else emptyMap()
        // Follow one redirect on the same device (routers often bounce "/" to a login page).
        val loc = h["location"]
        if (h[":status"]?.contains(Regex(" 30[1278] ")) == true && loc != null) {
            val path = when {
                loc.startsWith("/") -> loc
                loc.contains("://$host") -> "/" + loc.substringAfter("://").substringAfter('/', "")
                else -> null
            }
            if (path != null) { raw = get(path); if (raw.startsWith("HTTP/")) h = parseHttp(raw) }
        }
        if (h.isEmpty()) null
        else {
            val title = h[":title"]?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.length in 2..60 && !USELESS_TITLE.containsMatchIn(it) }
            val server = h["server"]?.takeIf { it.isNotBlank() }
            if (title == null && server == null) null else title to server
        }
    } catch (_: Exception) {
        null
    }

    // ---- probes ---------------------------------------------------------------------------------

    private fun connect(host: String, port: Int, timeout: Int = 2500): Socket =
        Socket().apply { connect(InetSocketAddress(host, port), timeout); soTimeout = timeout }

    private fun readSome(s: Socket, max: Int = 4096): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(2048)
        try {
            while (out.size() < max) {
                val n = s.getInputStream().read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (n < buf.size && out.size() > 0 && s.getInputStream().available() == 0) {
                    s.soTimeout = 400 // a little more may still be coming
                }
            }
        } catch (_: SocketTimeoutException) {
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    private fun banner(host: String, port: Int, send: ByteArray? = null): String? =
        connect(host, port).use { s ->
            if (send != null) s.getOutputStream().write(send)
            readSome(s, 2048).ifBlank { null }
        }

    private fun request(host: String, port: Int, path: String = "/") =
        "GET $path HTTP/1.1\r\nHost: $host:$port\r\nUser-Agent: SwoonNet-SecurityCheck/1.0\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()

    private fun parseHttp(raw: String): Map<String, String> {
        val head = raw.substringBefore("\r\n\r\n")
        val lines = head.split("\r\n")
        val map = LinkedHashMap<String, String>()
        map[":status"] = lines.firstOrNull() ?: ""
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) map.putIfAbsent(l.substring(0, i).trim().lowercase(), l.substring(i + 1).trim())
        }
        map[":title"] = Regex("<title>([^<]{1,120})</title>", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.trim() ?: ""
        return map
    }

    private fun httpInfo(host: String, port: Int): Pair<String?, List<Finding>> {
        val raw = connect(host, port).use { s -> s.getOutputStream().write(request(host, port)); readSome(s, 16_384) }
        if (!raw.startsWith("HTTP/")) return null to emptyList()
        val h = parseHttp(raw)
        val f = ArrayList<Finding>()
        f += VulnRules.httpHeaders(h, port, tls = false)
        if (h["www-authenticate"]?.startsWith("Basic", ignoreCase = true) == true) {
            f += Finding(Severity.MEDIUM, "Password sent unencrypted (port $port)",
                "The device asks for a login using HTTP Basic authentication without HTTPS, so the password crosses the network in plain text.")
        }
        val detail = listOfNotNull(h["server"], h["x-powered-by"], h[":title"]?.ifBlank { null }).joinToString(" · ").ifBlank { h[":status"] }
        return detail to f
    }

    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Connects without validating the certificate (we only inspect it; nothing sensitive is sent). */
    private fun tlsInfo(host: String, port: Int): Pair<String?, List<Finding>> {
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        val plain = connect(host, port, 3000)
        val f = ArrayList<Finding>()
        (ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket).use { s ->
            s.soTimeout = 3000
            s.startHandshake()
            val proto = s.session.protocol
            val cert = s.session.peerCertificates.firstOrNull() as? X509Certificate
            if (proto == "TLSv1" || proto == "TLSv1.1" || proto.startsWith("SSL")) {
                f += Finding(Severity.MEDIUM, "Outdated encryption ($proto) on port $port", "TLS 1.0/1.1 are deprecated. The device firmware is probably old.")
            }
            if (cert != null) {
                if (cert.notAfter.time < System.currentTimeMillis()) {
                    f += Finding(Severity.LOW, "Expired certificate on port $port", "The HTTPS certificate expired on ${cert.notAfter}. Often a sign the firmware hasn't been updated.")
                }
                val keyBits = (cert.publicKey as? java.security.interfaces.RSAPublicKey)?.modulus?.bitLength()
                if (keyBits != null && keyBits < 2048) {
                    f += Finding(Severity.MEDIUM, "Weak $keyBits-bit RSA key on port $port", "Keys under 2048 bits are considered breakable.")
                }
                if (cert.sigAlgName.contains("SHA1", true) || cert.sigAlgName.contains("MD5", true)) {
                    f += Finding(Severity.LOW, "Weak certificate signature (${cert.sigAlgName})", "SHA-1/MD5 signatures are obsolete; the firmware is probably old.")
                }
            }
            s.outputStream.write(request(host, port))
            val raw = readSome(s, 16_384)
            val h = if (raw.startsWith("HTTP/")) parseHttp(raw) else emptyMap()
            f += VulnRules.httpHeaders(h, port, tls = true)
            val subj = cert?.subjectX500Principal?.name?.substringAfter("CN=", "")?.substringBefore(',')?.ifBlank { null }
            return listOfNotNull(proto, h["server"], subj?.let { "cert: $it" }).joinToString(" · ") to f
        }
    }

    /** Sends an SMB1-only negotiate request; a positive SMB1 answer means SMBv1 is enabled. */
    private fun smb1Enabled(host: String): Boolean {
        val body = ArrayList<Int>()
        body += listOf(0xFF, 'S'.code, 'M'.code, 'B'.code, 0x72, 0, 0, 0, 0, 0x18, 0x01, 0x28, 0, 0)
        body += List(8) { 0 }
        body += listOf(0, 0, 0, 0, 0xFF, 0xFE, 0, 0, 0, 0)
        val dialect = listOf(0x02) + "NT LM 0.12".map { it.code } + 0
        body += 0 // word count
        body += listOf(dialect.size and 0xff, dialect.size shr 8)
        body += dialect
        val pkt = (listOf(0, 0, 0, body.size) + body).map { it.toByte() }.toByteArray()
        connect(host, 445).use { s ->
            s.getOutputStream().write(pkt)
            val buf = ByteArray(512)
            var n = 0
            try {
                while (n < 40) {
                    val r = s.getInputStream().read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
            } catch (_: Exception) {
            }
            if (n < 39) return false
            val isSmb1 = buf[4] == 0xFF.toByte() && buf[5] == 'S'.code.toByte() && buf[6] == 'M'.code.toByte() && buf[7] == 'B'.code.toByte()
            val status = (9..12).all { buf[it] == 0.toByte() }
            val dialectIndex = (buf[37].toInt() and 0xff) or ((buf[38].toInt() and 0xff) shl 8)
            return isSmb1 && status && buf[36] > 0 && dialectIndex != 0xFFFF
        }
    }
}

/** Version rules. Banners can be wrong (Linux distros back-port fixes), so findings say "reports". */
object VulnRules {
    private fun cmp(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
    private fun ver(s: String) = s.split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }

    fun ssh(banner: String, port: Int): List<Finding> {
        val f = ArrayList<Finding>()
        if (banner.startsWith("SSH-1.") && !banner.startsWith("SSH-1.99")) {
            f += Finding(Severity.HIGH, "SSH protocol version 1", "SSH-1 is broken and was retired in 2006 (port $port).")
        }
        Regex("""OpenSSH_(\d+\.\d+)(p\d+)?""").find(banner)?.let { m ->
            val v = ver(m.groupValues[1])
            val shown = "OpenSSH ${m.groupValues[1]}${m.groupValues[2]}"
            when {
                cmp(v, listOf(7, 4)) < 0 -> f += Finding(Severity.HIGH, "Very old SSH server: $shown",
                    "Released 2016 or earlier, with many published vulnerabilities. Update the device's firmware or OS.", CveDb.openssh(v))
                cmp(v, listOf(8, 5)) < 0 -> f += Finding(Severity.MEDIUM, "Old SSH server: $shown",
                    "Affected by several published issues incl. Terrapin (CVE-2023-48795). Update unless your OS vendor has back-ported fixes.", CveDb.openssh(v))
                cmp(v, listOf(9, 8)) < 0 -> f += Finding(Severity.MEDIUM, "SSH server in regreSSHion range: $shown",
                    "OpenSSH 8.5p1–9.7p1 is affected by CVE-2024-6387 (remote code execution) unless patched by the OS vendor. Update to 9.8 or later.", CveDb.openssh(v))
                else -> f += Finding(Severity.INFO, "SSH server: $shown", "Recent OpenSSH version.")
            }
        }
        Regex("""dropbear_(\d{4})\.(\d+)""", RegexOption.IGNORE_CASE).find(banner)?.let { m ->
            val year = m.groupValues[1].toInt()
            if (year < 2022) f += Finding(Severity.MEDIUM, "Old SSH server: Dropbear ${m.groupValues[1]}.${m.groupValues[2]}",
                "This embedded SSH server is from $year or earlier, a sign of outdated firmware. Check for a firmware update.")
            else f += Finding(Severity.INFO, "SSH server: Dropbear ${m.groupValues[1]}.${m.groupValues[2]}", "Embedded SSH server.")
        }
        return f
    }

    fun ftp(banner: String): List<Finding> {
        val f = ArrayList<Finding>()
        if (banner.contains("vsFTPd 2.3.4", true)) f += Finding(Severity.HIGH, "Backdoored FTP server: vsFTPd 2.3.4",
            "This exact version shipped with a known backdoor (CVE-2011-2523).", CveDb.vsftpd(banner))
        Regex("""ProFTPD (\d+\.\d+\.\d+)""", RegexOption.IGNORE_CASE).find(banner)?.let { m ->
            if (cmp(ver(m.groupValues[1]), listOf(1, 3, 6)) < 0) f += Finding(Severity.MEDIUM, "Old FTP server: ProFTPD ${m.groupValues[1]}",
                "Versions before 1.3.6 have published vulnerabilities (e.g. CVE-2015-3306).", CveDb.proftpd(ver(m.groupValues[1])))
        }
        return f
    }

    fun httpHeaders(h: Map<String, String>, port: Int, tls: Boolean): List<Finding> {
        val f = ArrayList<Finding>()
        val server = h["server"] ?: ""
        val powered = h["x-powered-by"] ?: ""
        Regex("""Apache/(\d+\.\d+\.\d+)""").find(server)?.let { m ->
            val v = ver(m.groupValues[1])
            when {
                cmp(v, listOf(2, 4)) < 0 -> f += Finding(Severity.HIGH, "Unsupported web server: Apache ${m.groupValues[1]}",
                    "Apache 2.2 and older stopped receiving security fixes in 2017 (port $port).")
                v == listOf(2, 4, 49) || v == listOf(2, 4, 50) -> f += Finding(Severity.HIGH, "Vulnerable web server: Apache ${m.groupValues[1]}",
                    "Affected by path traversal / remote code execution CVE-2021-41773 and CVE-2021-42013.", CveDb.apache(v))
                cmp(v, listOf(2, 4, 62)) < 0 -> f += Finding(Severity.MEDIUM, "Old web server: Apache ${m.groupValues[1]}",
                    "Versions before 2.4.62 have published vulnerabilities. Update unless your OS vendor back-ports fixes.", CveDb.apache(v))
            }
        }
        Regex("""nginx/(\d+\.\d+\.\d+)""").find(server)?.let { m ->
            if (cmp(ver(m.groupValues[1]), listOf(1, 20)) < 0) f += Finding(Severity.MEDIUM, "Old web server: nginx ${m.groupValues[1]}",
                "nginx older than 1.20 (2021) no longer gets security updates.", CveDb.nginx(ver(m.groupValues[1])))
        }
        Regex("""Microsoft-IIS/(\d+)\.(\d+)""").find(server)?.let { m ->
            val major = m.groupValues[1].toInt()
            if (major <= 6) f += Finding(Severity.HIGH, "Unsupported Windows web server: IIS ${m.groupValues[1]}.${m.groupValues[2]}", "Belongs to Windows Server 2003 or older, unsupported since 2015.", CveDb.iis(major))
            else if (major == 7) f += Finding(Severity.MEDIUM, "Unsupported Windows web server: IIS ${m.groupValues[1]}.${m.groupValues[2]}", "Belongs to Windows Server 2008, unsupported since 2020.")
        }
        Regex("""lighttpd/(\d+\.\d+\.\d+)""").find(server)?.let { m ->
            if (cmp(ver(m.groupValues[1]), listOf(1, 4, 60)) < 0) f += Finding(Severity.LOW, "Old embedded web server: lighttpd ${m.groupValues[1]}",
                "Common in router/NAS firmware; versions before 1.4.60 are several years old.")
        }
        Regex("""OpenSSL/(\d+\.\d+\.\d+[a-z]?)""").find(server)?.let { m ->
            if (cmp(ver(m.groupValues[1]), listOf(3, 0)) < 0) f += Finding(Severity.MEDIUM, "Unsupported OpenSSL ${m.groupValues[1]}",
                "OpenSSL 1.1.1 and older no longer receive public security fixes (since 2023).", CveDb.openssl(ver(m.groupValues[1])))
        }
        val low = server.lowercase()
        when {
            low.startsWith("boa/") -> f += Finding(Severity.HIGH, "Unmaintained web server: $server",
                "Boa hasn't been updated since 2005 but is still found in old camera/router firmware with known vulnerabilities. Check for a firmware update or replace the device.")
            low.contains("rompager") -> {
                val v = Regex("""RomPager/(\d+\.\d+)""").find(server)?.groupValues?.get(1)
                if (v == null || cmp(ver(v), listOf(4, 34)) < 0) f += Finding(Severity.HIGH, "Vulnerable router web server: $server",
                    "RomPager before 4.34 is affected by 'Misfortune Cookie' (CVE-2014-9222). Update the router firmware or replace it.", CveDb.rompager(if (v != null) ver(v) else listOf(0)))
            }
            low.startsWith("uc-httpd") -> f += Finding(Severity.HIGH, "Camera/DVR web server with known flaws: $server",
                "uc-httpd is used in XiongMai-based cameras/DVRs which have many published critical vulnerabilities. Keep it off the internet and update firmware.")
            low.startsWith("goahead-webs") -> f += Finding(Severity.MEDIUM, "Old embedded web server: $server",
                "Older GoAhead versions have published remote vulnerabilities. Check for a firmware update.")
            low.startsWith("mini_httpd") || low.startsWith("micro_httpd") || low.startsWith("thttpd") ->
                f += Finding(Severity.LOW, "Basic embedded web server: $server", "Typical of older or low-cost device firmware. Check the maker's site for updates.")
        }
        Regex("""PHP/(\d+\.\d+)""").find(powered + " " + server)?.let { m ->
            if (cmp(ver(m.groupValues[1]), listOf(8, 2)) < 0) f += Finding(Severity.MEDIUM, "End-of-life PHP ${m.groupValues[1]}",
                "This PHP version no longer receives security fixes.", CveDb.php(ver(m.groupValues[1])))
        }
        if (server.isNotBlank() && f.none { it.severity <= Severity.MEDIUM } && Regex("""\d""").containsMatchIn(server)) {
            f += Finding(Severity.INFO, "Web server version (port $port${if (tls) ", HTTPS" else ""})", server)
        }
        return f
    }
}
