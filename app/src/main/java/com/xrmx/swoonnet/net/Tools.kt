package com.xrmx.swoonnet.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.random.Random

// ---------------------------------------------------------------------------------------------
// Ping & traceroute (use the system ping binary, which works unprivileged on Android)
// ---------------------------------------------------------------------------------------------

object PingTool {
    private val TIME = Regex("""time[=<]([\d.]+)""")

    fun parseTime(line: String): Double? = TIME.find(line)?.groupValues?.get(1)?.toDoubleOrNull()

    /**
     * Streams ping output lines. [count] <= 0 pings until cancelled. Cancelling kills the ping
     * process at once, even while it's waiting for a reply.
     */
    fun ping(host: String, count: Int, intervalSec: Double = 1.0): Flow<String> = callbackFlow {
        // Resolve first so a bad name fails with a clear UnknownHostException.
        val addr = InetAddress.getByName(host)
        val args = mutableListOf("ping")
        if (count > 0) args += listOf("-c", count.toString())
        args += listOf("-i", intervalSec.toString(), "-W", "2", host)
        val proc = try {
            ProcessBuilder(args).redirectErrorStream(true).start()
        } catch (e: Exception) {
            null
        }
        if (proc == null) {
            // Fallback when no ping binary: time InetAddress.isReachable.
            launch {
                trySend("PING $host (${addr.hostAddress})")
                var i = 0
                while (isActive && (count <= 0 || i < count)) {
                    i++
                    val t0 = System.nanoTime()
                    val ok = addr.isReachable(2000)
                    val ms = (System.nanoTime() - t0) / 1e6
                    trySend(if (ok) "reply from ${addr.hostAddress}: icmp_seq=$i time=${"%.1f".format(ms)} ms" else "icmp_seq=$i no reply")
                    delay((intervalSec * 1000 - ms).toLong().coerceAtLeast(0))
                }
                if (count > 0) trySend("$count packets transmitted")
                close()
            }
            awaitClose { }
            return@callbackFlow
        }
        launch {
            try {
                proc.inputStream.bufferedReader().use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.isNotBlank()) trySend(line)
                    }
                }
            } catch (_: Exception) {
            }
            close()
        }
        awaitClose { proc.destroy() }
    }.flowOn(Dispatchers.IO)

    data class Hop(val ttl: Int, val ip: String?, val host: String?, val rttMs: Double?, val reached: Boolean)

    fun traceroute(host: String, maxHops: Int = 30): Flow<Hop> = flow {
        val target = InetAddress.getByName(host).hostAddress ?: throw IllegalArgumentException("Unknown host")
        for (ttl in 1..maxHops) {
            currentCoroutineContext().ensureActive()
            val out = run("ping", "-c", "1", "-W", "1", "-t", ttl.toString(), target)
            val replyFrom = Regex("""bytes from ([0-9.]+)""").find(out)?.groupValues?.get(1)
            val exceededFrom = Regex("""[Ff]rom ([0-9.]+)""").find(out)?.groupValues?.get(1)
            val ip = replyFrom ?: exceededFrom
            var rtt = parseTime(out)
            if (ip != null && rtt == null) {
                // TTL-exceeded replies carry no time; ping the hop itself to get its latency.
                rtt = parseTime(run("ping", "-c", "1", "-W", "1", ip))
            }
            val name = ip?.let { reverse(it) }
            val reached = replyFrom != null || ip == target
            emit(Hop(ttl, ip, name, rtt, reached))
            if (reached) break
        }
    }.flowOn(Dispatchers.IO)

    private fun run(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor(4, TimeUnit.SECONDS)
        text
    } catch (e: Exception) {
        ""
    }

    suspend fun reverse(ip: String, timeoutMs: Long = 1500): String? {
        val d = CoroutineScope(Dispatchers.IO).async {
            try { InetAddress.getByName(ip).canonicalHostName } catch (_: Exception) { null }
        }
        return withTimeoutOrNull(timeoutMs) { d.await() }?.takeIf { it != ip }
    }
}

// ---------------------------------------------------------------------------------------------
// DNS lookup
// ---------------------------------------------------------------------------------------------

object DnsLookup {
    val TYPES = listOf(DnsType.A, DnsType.AAAA, DnsType.CNAME, DnsType.MX, DnsType.NS, DnsType.TXT, DnsType.SOA, DnsType.PTR, DnsType.SRV)

    fun reverseName(ip: String): String = ip.split('.').reversed().joinToString(".") + ".in-addr.arpa"

    suspend fun query(name: String, type: Int, server: String): List<DnsRecord> = withContext(Dispatchers.IO) {
        val qname = if (type == DnsType.PTR && Ip.isIpv4(name)) reverseName(name) else name.trim()
        DatagramSocket().use { s ->
            s.soTimeout = 3000
            val id = Random.nextInt(1, 0xffff)
            val q = Dns.buildQuery(id, listOf(qname to type))
            val dst = InetAddress.getByName(server)
            val buf = ByteArray(4096)
            repeat(3) { attempt ->
                s.send(DatagramPacket(q, q.size, dst, 53))
                try {
                    while (true) {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val msg = Dns.parse(buf, p.length) ?: continue
                        if (msg.id != id) continue
                        when (msg.rcode) {
                            0 -> return@withContext msg.answers
                            3 -> throw IllegalStateException("NXDOMAIN – name does not exist")
                            2 -> throw IllegalStateException("SERVFAIL – server failure")
                            5 -> throw IllegalStateException("REFUSED by server")
                            else -> throw IllegalStateException("DNS error code ${msg.rcode}")
                        }
                    }
                } catch (e: SocketTimeoutException) {
                    if (attempt == 2) throw IllegalStateException("No response from $server")
                }
            }
            emptyList<DnsRecord>()
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Wake on LAN
// ---------------------------------------------------------------------------------------------

object WakeOnLan {
    fun parseMac(s: String): ByteArray? {
        val hex = s.filter { it.isLetterOrDigit() }
        if (hex.length != 12 || !hex.all { it in "0123456789abcdefABCDEF" }) return null
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    suspend fun send(mac: String, broadcast: String, port: Int = 9) = withContext(Dispatchers.IO) {
        val m = parseMac(mac) ?: throw IllegalArgumentException("Invalid MAC address")
        val data = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) data[i] = 0xff.toByte()
        for (i in 0 until 16) System.arraycopy(m, 0, data, 6 + i * 6, 6)
        var sent = 0
        DatagramSocket().use { s ->
            s.broadcast = true
            for (addr in listOf(broadcast, "255.255.255.255").distinct()) {
                repeat(3) {
                    try {
                        s.send(DatagramPacket(data, data.size, InetAddress.getByName(addr), port)); sent++
                    } catch (_: Exception) {
                    }
                }
            }
        }
        if (sent == 0) throw IllegalStateException("Could not send the magic packet")
    }
}

// ---------------------------------------------------------------------------------------------
// Public IP / ISP
// ---------------------------------------------------------------------------------------------

data class PublicInfo(
    val ip: String?,
    val isp: String?,
    val asn: String?,
    val city: String?,
    val region: String?,
    val country: String?,
    val colo: String?,
)

object PublicInfoFetcher {
    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("User-Agent", "SwoonNet/1.0 (Android)")
        c.setRequestProperty("Accept", "application/json, text/plain")
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode} from ${c.url.host}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** ipinfo.io gives IP + ISP + location; Cloudflare's trace page is the fallback (IP + country only). */
    suspend fun fetch(): PublicInfo = withContext(Dispatchers.IO) {
        val ipinfo = runCatching {
            val j = JSONObject(get("https://ipinfo.io/json"))
            fun s(k: String) = j.optString(k).ifBlank { null }
            val org = s("org") // e.g. "AS2856 British Telecommunications Limited"
            val asn = org?.substringBefore(' ')?.takeIf { it.startsWith("AS") }
            PublicInfo(
                ip = s("ip") ?: error("no ip"),
                isp = if (asn != null) org!!.substringAfter(' ') else org,
                asn = asn,
                city = s("city"),
                region = s("region"),
                country = s("country"),
                colo = null,
            )
        }
        ipinfo.getOrNull() ?: run {
            val kv = get("https://1.1.1.1/cdn-cgi/trace").lines()
                .mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }
                .toMap()
            val ip = kv["ip"] ?: throw (ipinfo.exceptionOrNull() ?: IllegalStateException("No public IP returned"))
            PublicInfo(ip = ip, isp = null, asn = null, city = null, region = null, country = kv["loc"], colo = kv["colo"])
        }
    }
}
