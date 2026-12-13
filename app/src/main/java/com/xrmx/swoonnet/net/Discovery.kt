package com.xrmx.swoonnet.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------------------------
// mDNS / Bonjour
// ---------------------------------------------------------------------------------------------

data class MdnsInfo(
    val ip: String,
    var name: String? = null,
    var host: String? = null,
    var model: String? = null,
    val services: MutableSet<String> = linkedSetOf(),
)

object Mdns {
    private const val META = "_services._dns-sd._udp.local"

    val SERVICE_TYPES = listOf(
        "_http._tcp", "_https._tcp", "_googlecast._tcp", "_airplay._tcp", "_raop._tcp",
        "_ipp._tcp", "_ipps._tcp", "_printer._tcp", "_pdl-datastream._tcp", "_scanner._tcp",
        "_uscan._tcp", "_smb._tcp", "_afpovertcp._tcp", "_workstation._tcp", "_device-info._tcp",
        "_companion-link._tcp", "_apple-mobdev2._tcp", "_homekit._tcp", "_hap._tcp", "_matter._tcp",
        "_matterc._udp", "_hue._tcp", "_spotify-connect._tcp", "_sonos._tcp", "_amzn-wplay._tcp",
        "_androidtvremote2._tcp", "_ssh._tcp", "_sftp-ssh._tcp", "_rfb._tcp", "_nfs._tcp",
        "_daap._tcp", "_touch-able._tcp", "_sleep-proxy._udp", "_esphomelib._tcp", "_home-assistant._tcp",
        "_mqtt._tcp", "_googlezone._tcp", "_nvstream._tcp", "_adb-tls-connect._tcp", "_eppc._tcp",
    )

    /** Sends legacy-unicast mDNS queries (source port != 5353), so replies come straight back to us. */
    suspend fun discover(timeoutMs: Long = 5000): Map<String, MdnsInfo> = withContext(Dispatchers.IO) {
        val result = HashMap<String, MdnsInfo>()
        try {
            DatagramSocket().use { sock ->
                sock.soTimeout = 250
                val group = InetAddress.getByName("224.0.0.251")
                val queried = HashSet<String>()
                fun query(types: Collection<String>) {
                    types.filter { queried.add(it) }.chunked(6).forEach { chunk ->
                        val q = Dns.buildQuery(0, chunk.map { it to DnsType.PTR }, unicastResponse = true, recursion = false)
                        try { sock.send(DatagramPacket(q, q.size, group, 5353)) } catch (_: Exception) {}
                    }
                }
                query(listOf(META) + SERVICE_TYPES.map { "$it.local" })
                val discovered = HashSet<String>()
                val buf = ByteArray(9000)
                val start = System.currentTimeMillis()
                var resent = false
                while (System.currentTimeMillis() - start < timeoutMs) {
                    ensureActive()
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                    } catch (e: SocketTimeoutException) {
                        query(discovered)
                        if (!resent && System.currentTimeMillis() - start > timeoutMs / 2) {
                            resent = true
                            queried.clear()
                            query(listOf(META) + SERVICE_TYPES.map { "$it.local" } + discovered)
                        }
                        continue
                    }
                    val src = pkt.address as? Inet4Address ?: continue
                    val ip = src.hostAddress ?: continue
                    val msg = Dns.parse(pkt.data, pkt.length) ?: continue
                    val info = result.getOrPut(ip) { MdnsInfo(ip) }
                    for (r in msg.records) {
                        val rname = r.name.lowercase()
                        when (r.type) {
                            DnsType.PTR -> if (rname == META) {
                                discovered += r.data.lowercase()
                            } else if (rname.startsWith("_") && rname.endsWith(".local")) {
                                info.services += serviceLabel(rname)
                                if (info.name == null) {
                                    val instance = r.data.removeSuffix(".${r.name}").removeSuffix("." + rname)
                                    if (instance.isNotBlank() && !instance.startsWith("_")) info.name = cleanName(instance)
                                }
                            }
                            DnsType.SRV -> if (info.host == null) info.host = r.srvTarget?.removeSuffix(".local")
                            DnsType.A -> if (r.data == ip && info.host == null) info.host = r.name.removeSuffix(".local")
                            DnsType.TXT -> for (kv in r.txt) {
                                val k = kv.substringBefore('=').lowercase()
                                val v = kv.substringAfter('=', "").trim()
                                if (v.isEmpty()) continue
                                when (k) {
                                    "fn", "n" -> info.name = v
                                    "md", "model", "ty", "product" -> if (info.model == null) info.model = v.trim('(', ')')
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        result.filterValues { it.name != null || it.host != null || it.services.isNotEmpty() }
    }

    private fun serviceLabel(type: String): String =
        type.removeSuffix(".local").substringBefore("._tcp").substringBefore("._udp").removePrefix("_")
            .substringAfterLast("._")

    // Google cast instance names look like "Google-Nest-Mini-1a2b3c...". Strip the long hex suffix.
    private fun cleanName(s: String): String =
        s.replace(Regex("-[0-9a-f]{24,}$", RegexOption.IGNORE_CASE), "").replace('\\', ' ').trim()
}

// ---------------------------------------------------------------------------------------------
// SSDP / UPnP
// ---------------------------------------------------------------------------------------------

data class UpnpInfo(
    val ip: String,
    val server: String?,
    val location: String?,
    var friendlyName: String? = null,
    var manufacturer: String? = null,
    var model: String? = null,
    var deviceType: String? = null,
)

object Ssdp {
    suspend fun discover(timeoutMs: Long = 3500): Map<String, UpnpInfo> = withContext(Dispatchers.IO) {
        val found = HashMap<String, UpnpInfo>()
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 250
                val addr = InetAddress.getByName("239.255.255.250")
                fun search(st: String) {
                    val m = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\nST: $st\r\nUSER-AGENT: Android UPnP/1.1 SwoonNet/1.0\r\n\r\n").toByteArray()
                    try { s.send(DatagramPacket(m, m.size, addr, 1900)) } catch (_: Exception) {}
                }
                search("ssdp:all"); search("upnp:rootdevice")
                val buf = ByteArray(4096)
                val start = System.currentTimeMillis()
                var resent = false
                while (System.currentTimeMillis() - start < timeoutMs) {
                    ensureActive()
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(pkt)
                    } catch (e: SocketTimeoutException) {
                        if (!resent && System.currentTimeMillis() - start > 1000) {
                            resent = true; search("ssdp:all")
                        }
                        continue
                    }
                    val ip = (pkt.address as? Inet4Address)?.hostAddress ?: continue
                    val headers = String(pkt.data, 0, pkt.length).split("\r\n")
                        .mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim().uppercase() to line.substring(it + 1).trim() } }
                        .toMap()
                    val location = headers["LOCATION"]
                    val existing = found[ip]
                    if (existing == null || (existing.location == null && location != null) ||
                        (headers["ST"]?.contains("rootdevice") == true && location != null)
                    ) {
                        found[ip] = UpnpInfo(ip, headers["SERVER"], location)
                    }
                }
            }
            coroutineScope {
                found.values.filter { it.location != null }.map { async { describe(it) } }.awaitAll()
            }
        } catch (_: Exception) {
        }
        found
    }

    private fun describe(info: UpnpInfo) {
        try {
            val url = URL(info.location)
            // Only fetch descriptions served by the device that answered.
            if (url.host != info.ip || (url.protocol != "http" && url.protocol != "https")) return
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 2000; c.readTimeout = 2500
            val xml = c.inputStream.bufferedReader().use { r ->
                val cb = CharArray(200_000); val n = r.read(cb); if (n > 0) String(cb, 0, n) else ""
            }
            c.disconnect()
            info.friendlyName = tag(xml, "friendlyName")
            info.manufacturer = tag(xml, "manufacturer")
            info.model = listOfNotNull(tag(xml, "modelName"), tag(xml, "modelNumber")).distinct().joinToString(" ").ifBlank { null }
            info.deviceType = tag(xml, "deviceType")?.removePrefix("urn:schemas-upnp-org:device:")
        } catch (_: Exception) {
        }
    }

    private fun tag(xml: String, name: String): String? =
        Regex("<$name>([^<]*)</$name>", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)
            ?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&apos;", "'")?.replace("&quot;", "\"")
            ?.trim()?.takeIf { it.isNotBlank() }
}

// ---------------------------------------------------------------------------------------------
// NetBIOS name service (NBSTAT) – returns Windows/Samba names and, usefully, the MAC address.
// ---------------------------------------------------------------------------------------------

data class NetBiosInfo(val ip: String, val name: String?, val group: String?, val mac: String?)

object NetBios {
    private val QUERY: ByteArray = run {
        val b = ArrayList<Byte>()
        fun add(vararg v: Int) = v.forEach { b += it.toByte() }
        add(0x13, 0x37, 0x00, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0)
        add(0x20)
        "CKAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA".forEach { b += it.code.toByte() }
        add(0x00, 0x00, 0x21, 0x00, 0x01)
        b.toByteArray()
    }

    suspend fun scan(hosts: List<String>, listenMs: Long = 2500): Map<String, NetBiosInfo> = withContext(Dispatchers.IO) {
        val out = HashMap<String, NetBiosInfo>()
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 200
                hosts.forEachIndexed { i, h ->
                    try { s.send(DatagramPacket(QUERY, QUERY.size, InetAddress.getByName(h), 137)) } catch (_: Exception) {}
                    if (i % 64 == 63) delay(5)
                }
                val buf = ByteArray(1500)
                val start = System.currentTimeMillis()
                while (System.currentTimeMillis() - start < listenMs) {
                    ensureActive()
                    val pkt = DatagramPacket(buf, buf.size)
                    try { s.receive(pkt) } catch (e: SocketTimeoutException) { continue }
                    val ip = pkt.address.hostAddress ?: continue
                    parse(pkt.data, pkt.length, ip)?.let { out[ip] = it }
                }
            }
        } catch (_: Exception) {
        }
        out
    }

    fun parse(b: ByteArray, len: Int, ip: String): NetBiosInfo? {
        if (len < 57) return null
        var p = 12
        p += if ((b[p].toInt() and 0xC0) == 0xC0) 2 else (b[p].toInt() and 0xff) + 2
        p += 10 // type, class, ttl, rdlength
        if (p >= len) return null
        val count = b[p].toInt() and 0xff
        p++
        var name: String? = null
        var group: String? = null
        for (i in 0 until count) {
            if (p + 18 > len) return null
            val nm = String(b, p, 15, Charsets.US_ASCII).trim { it <= ' ' }
            val suffix = b[p + 15].toInt() and 0xff
            val flags = ((b[p + 16].toInt() and 0xff) shl 8) or (b[p + 17].toInt() and 0xff)
            val isGroup = (flags and 0x8000) != 0
            if (suffix == 0 && !isGroup && name == null) name = nm
            if (suffix == 0 && isGroup && group == null) group = nm
            p += 18
        }
        val mac = if (p + 6 <= len) {
            val m = (0 until 6).map { b[p + it].toInt() and 0xff }
            if (m.all { it == 0 }) null else m.joinToString(":") { "%02x".format(it) }
        } else null
        return NetBiosInfo(ip, name?.takeIf { it.isNotBlank() }, group, mac)
    }
}

// ---------------------------------------------------------------------------------------------
// ARP / neighbour table (readable on older Android versions; blocked on newer ones)
// ---------------------------------------------------------------------------------------------

object Arp {
    fun read(): Map<String, String> {
        val m = HashMap<String, String>()
        try {
            File("/proc/net/arp").readLines().drop(1).forEach { line ->
                val c = line.trim().split(Regex("\\s+"))
                if (c.size >= 4 && c[2] != "0x0" && c[3] != "00:00:00:00:00:00") m[c[0]] = c[3].lowercase()
            }
        } catch (_: Exception) {
        }
        if (m.isEmpty()) {
            try {
                val p = ProcessBuilder("ip", "neigh", "show").redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                p.waitFor(2, TimeUnit.SECONDS)
                text.lines().forEach { line ->
                    val parts = line.trim().split(Regex("\\s+"))
                    val i = parts.indexOf("lladdr")
                    if (parts.isNotEmpty() && i >= 0 && i + 1 < parts.size &&
                        "FAILED" !in parts && "INCOMPLETE" !in parts && Ip.isIpv4(parts[0])
                    ) m[parts[0]] = parts[i + 1].lowercase()
                }
            } catch (_: Exception) {
            }
        }
        return m
    }
}
