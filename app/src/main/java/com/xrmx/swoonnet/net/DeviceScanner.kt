package com.xrmx.swoonnet.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.xrmx.swoonnet.data.VendorDb
import com.xrmx.swoonnet.model.Device
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ScanProgress(val phase: String, val fraction: Float, val found: Int)

/**
 * Discovers devices on the local IPv4 subnet by combining:
 *  ping + TCP probes, NetBIOS (names + MAC), mDNS/Bonjour, SSDP/UPnP, the ARP table and reverse DNS.
 */
class DeviceScanner(private val ctx: Context, private val vendors: VendorDb) {

    companion object {
        /** Never sweep more than a /22 (1022 hosts); bigger LANs are scanned around our own address. */
        const val MIN_PREFIX = 22
    }

    suspend fun scan(info: NetInfo, onUpdate: (ScanProgress, List<Device>) -> Unit): List<Device> = coroutineScope {
        val localIp = info.localIp ?: throw IllegalStateException("Connect to a Wi-Fi or Ethernet network first")
        val subnet = Subnet(localIp, maxOf(info.prefix, MIN_PREFIX))
        val hosts = subnet.hosts()
        val devices = ConcurrentHashMap<String, Device>()

        fun upd(ip: String, f: (Device) -> Device) {
            devices.compute(ip) { _, old -> f(old ?: Device(ip)) }
        }

        fun publish(phase: String, fraction: Float) {
            onUpdate(ScanProgress(phase, fraction, devices.size), devices.values.sortedBy { Ip.sortKey(it.ip) })
        }

        val t0 = System.currentTimeMillis()
        fun lap(what: String) = Log.i("SwoonNet", "scan: $what at ${System.currentTimeMillis() - t0} ms, ${devices.size} devices")
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("swoonnet-scan")?.apply { setReferenceCounted(false); acquire() }
        try {
            upd(localIp) {
                it.copy(
                    isSelf = true,
                    hostname = "${Build.MANUFACTURER.replaceFirstChar { c -> c.uppercase() }} ${Build.MODEL}",
                    vendor = Build.MANUFACTURER.replaceFirstChar { c -> c.uppercase() },
                    latencyMs = 0,
                )
            }
            info.gateway?.takeIf { subnet.contains(it) }?.let { gw -> upd(gw) { it.copy(isGateway = true) } }
            publish("Starting scan", 0f)

            val mdns = async { Mdns.discover(5000) }
            val ssdp = async { Ssdp.discover(4000) }
            val netbios = async { NetBios.scan(hosts, 3000) }

            val sem = Semaphore(32)
            val done = AtomicInteger()
            hosts.filter { it != localIp }.map { ip ->
                async {
                    sem.withPermit {
                        val r = HostProber.probe(ip)
                        if (r.alive) upd(ip) { it.copy(latencyMs = r.latencyMs, openPorts = it.openPorts + r.openPorts) }
                        val n = done.incrementAndGet()
                        if (r.alive || n % 16 == 0) publish("Scanning ${subnet.cidr}", n.toFloat() / hosts.size * 0.8f)
                    }
                }
            }.awaitAll()
            lap("ping sweep")

            publish("Identifying devices", 0.82f)
            val nbResult = netbios.await(); lap("netbios")
            for ((ip, nb) in nbResult) {
                if (!subnet.contains(ip)) continue
                upd(ip) { it.copy(netbiosName = nb.name, netbiosGroup = nb.group, mac = it.mac ?: nb.mac) }
            }
            val ssdpResult = ssdp.await(); lap("ssdp")
            for ((ip, u) in ssdpResult) {
                if (!subnet.contains(ip)) continue
                upd(ip) {
                    it.copy(
                        upnpName = u.friendlyName, upnpManufacturer = u.manufacturer,
                        upnpModel = u.model, upnpType = u.deviceType,
                    )
                }
            }
            val mdnsResult = mdns.await(); lap("mdns")
            for ((ip, m) in mdnsResult) {
                if (!subnet.contains(ip)) continue
                upd(ip) {
                    it.copy(
                        mdnsName = m.name ?: m.host, mdnsModel = m.model,
                        hostname = it.hostname ?: m.host?.let { h -> "$h.local" },
                        services = it.services + m.services,
                    )
                }
            }
            publish("Reading neighbour table", 0.88f)
            val hostSet = hosts.toHashSet()
            for ((ip, mac) in Arp.read()) {
                if (ip in hostSet && ip != localIp) upd(ip) { it.copy(mac = it.mac ?: mac) }
            }

            publish("Resolving names", 0.92f)
            devices.keys.toList().filter { it != localIp }.map { ip ->
                async {
                    val name = PingTool.reverse(ip)
                    if (name != null) upd(ip) { it.copy(hostname = it.hostname ?: name) }
                }
            }.awaitAll()
            lap("reverse dns")

            // Devices with nothing better to go on: read their web page title / server header.
            publish("Reading device web pages", 0.96f)
            devices.values.filter { d ->
                !d.isSelf && d.discoveredName == null && d.openPorts.any { it in Ports.WEB }
            }.map { d ->
                async {
                    val port = listOf(80, 443, 8080, 8443, 8000, 5000, 8008, 81).firstOrNull { it in d.openPorts }
                        ?: d.openPorts.first { it in Ports.WEB }
                    val id = SecurityScanner.webIdentity(d.ip, port)
                    if (id != null) upd(d.ip) { it.copy(webTitle = id.first, httpServer = id.second) }
                }
            }.awaitAll()
            lap("web titles")

            vendors.load()
            for (ip in devices.keys.toList()) {
                upd(ip) { d -> if (d.vendor == null && d.mac != null) d.copy(vendor = vendors.lookup(d.mac)) else d }
            }
            publish("Done", 1f)
            devices.values.sortedBy { Ip.sortKey(it.ip) }
        } finally {
            lock?.release()
        }
    }
}
