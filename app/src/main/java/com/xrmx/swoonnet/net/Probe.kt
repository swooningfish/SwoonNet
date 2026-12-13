package com.xrmx.swoonnet.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

enum class TcpState { OPEN, CLOSED, FILTERED }

/**
 * Probes spend nearly all their time waiting on timeouts, so they need far more threads than
 * Dispatchers.IO's default 64 (which made a /24 sweep take ~35 s instead of ~5 s).
 */
val ProbeDispatcher = Dispatchers.IO.limitedParallelism(512)

object Tcp {
    fun connect(addr: InetAddress, port: Int, timeoutMs: Int): TcpState = try {
        Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs) }
        TcpState.OPEN
    } catch (e: ConnectException) {
        // "Connection refused" means a host answered with RST: it is alive, the port is closed.
        if (e.message?.contains("refused", ignoreCase = true) == true) TcpState.CLOSED else TcpState.FILTERED
    } catch (e: Exception) {
        TcpState.FILTERED
    }
}

object HostProber {
    /** Ports used to detect hosts that ignore ping; also hint at the device type. */
    val PROBE_PORTS = intArrayOf(80, 443, 22, 445, 139, 62078, 8080, 554, 9100, 7000, 8008)

    data class Result(val alive: Boolean, val latencyMs: Long?, val openPorts: Set<Int>)

    suspend fun probe(ip: String, timeoutMs: Int = 700): Result = coroutineScope {
        val addr = withContext(Dispatchers.IO) { InetAddress.getByName(ip) }
        val icmp = async(ProbeDispatcher) {
            val t0 = System.nanoTime()
            val ok = try { addr.isReachable(timeoutMs) } catch (_: Exception) { false }
            if (ok) ((System.nanoTime() - t0) / 1_000_000).coerceAtLeast(1) else null
        }
        val tcp = PROBE_PORTS.map { port ->
            async(ProbeDispatcher) {
                val t0 = System.nanoTime()
                val st = Tcp.connect(addr, port, timeoutMs)
                Triple(port, st, (System.nanoTime() - t0) / 1_000_000)
            }
        }.awaitAll()
        val ping = icmp.await()
        val responded = tcp.filter { it.second != TcpState.FILTERED }
        val latency = ping ?: responded.minOfOrNull { it.third }?.coerceAtLeast(1)
        Result(
            alive = ping != null || responded.isNotEmpty(),
            latencyMs = latency,
            openPorts = tcp.filter { it.second == TcpState.OPEN }.map { it.first }.toSet(),
        )
    }
}

object Ports {
    val COMMON: Map<Int, String> = linkedMapOf(
        20 to "FTP data", 21 to "FTP", 22 to "SSH", 23 to "Telnet", 25 to "SMTP", 53 to "DNS",
        80 to "HTTP", 81 to "HTTP alt", 88 to "Kerberos", 110 to "POP3", 111 to "RPCbind",
        135 to "MS RPC", 139 to "NetBIOS", 143 to "IMAP", 389 to "LDAP", 443 to "HTTPS",
        445 to "SMB", 465 to "SMTPS", 515 to "LPD printer", 548 to "AFP", 554 to "RTSP",
        587 to "SMTP submission", 631 to "IPP printer", 636 to "LDAPS", 853 to "DNS over TLS",
        873 to "rsync", 993 to "IMAPS", 995 to "POP3S", 1080 to "SOCKS", 1194 to "OpenVPN",
        1433 to "MS SQL", 1521 to "Oracle DB", 1723 to "PPTP", 1883 to "MQTT", 1900 to "UPnP",
        2049 to "NFS", 2375 to "Docker", 2869 to "UPnP (SSDP event)", 3000 to "HTTP dev", 3128 to "HTTP proxy",
        3306 to "MySQL", 3389 to "Remote Desktop", 3689 to "DAAP (iTunes)", 4070 to "Spotify Connect",
        5000 to "UPnP / Synology", 5001 to "Synology HTTPS", 5060 to "SIP", 5357 to "WSD",
        5432 to "PostgreSQL", 5555 to "Android ADB", 5900 to "VNC", 5985 to "WinRM",
        6379 to "Redis", 6668 to "Tuya", 7000 to "AirPlay", 7547 to "TR-069", 8000 to "HTTP alt",
        8008 to "Chromecast HTTP", 8009 to "Chromecast", 8080 to "HTTP proxy/alt", 8081 to "HTTP alt",
        8123 to "Home Assistant", 8291 to "MikroTik Winbox", 8443 to "HTTPS alt", 8883 to "MQTT TLS",
        8888 to "HTTP alt", 9000 to "HTTP alt", 9090 to "HTTP admin", 9100 to "Raw printing",
        9200 to "Elasticsearch", 10000 to "Webmin", 27017 to "MongoDB", 32400 to "Plex",
        49152 to "UPnP", 62078 to "Apple iOS sync",
    )

    val WEB = setOf(80, 81, 443, 3000, 5000, 5001, 8000, 8008, 8080, 8081, 8123, 8443, 8888, 9000, 9090, 10000, 32400)

    fun name(port: Int): String = COMMON[port] ?: "Unknown"

    fun webUrl(host: String, port: Int): String {
        val https = port == 443 || port == 8443 || port == 5001
        val scheme = if (https) "https" else "http"
        val default = (https && port == 443) || (!https && port == 80)
        return if (default) "$scheme://$host/" else "$scheme://$host:$port/"
    }
}

object PortScanner {
    suspend fun scan(
        host: String,
        ports: List<Int>,
        timeoutMs: Int = 800,
        concurrency: Int = 128,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onOpen: (Int) -> Unit = {},
    ): List<Int> = coroutineScope {
        val addr = withContext(Dispatchers.IO) { InetAddress.getByName(host) }
        val sem = Semaphore(concurrency)
        val done = AtomicInteger()
        val open = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        ports.map { port ->
            async(ProbeDispatcher) {
                sem.withPermit {
                    if (Tcp.connect(addr, port, timeoutMs) == TcpState.OPEN) {
                        open += port; onOpen(port)
                    }
                    onProgress(done.incrementAndGet(), ports.size)
                }
            }
        }.awaitAll()
        open.sorted()
    }
}
