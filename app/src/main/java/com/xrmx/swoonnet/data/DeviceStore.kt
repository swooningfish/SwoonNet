package com.xrmx.swoonnet.data

import android.content.Context
import com.xrmx.swoonnet.model.Device
import com.xrmx.swoonnet.model.DeviceType
import com.xrmx.swoonnet.net.NetInfo
import org.json.JSONArray
import org.json.JSONObject

data class KnownDevice(
    val key: String,
    val network: String,
    var ip: String,
    var mac: String?,
    var name: String?,
    var vendor: String?,
    var type: String?,
    var customName: String?,
    var notes: String?,
    val firstSeen: Long,
    var lastSeen: Long,
    /** Newest first. */
    var ipHistory: List<String> = emptyList(),
    /** Newest first. */
    var nameHistory: List<String> = emptyList(),
) {
    fun toDevice(online: Boolean = false) = Device(
        ip = ip, mac = mac, vendor = vendor, hostname = name, customName = customName, notes = notes,
        firstSeen = firstSeen, lastSeen = lastSeen, online = online,
        storedType = storedType,
    )

    val storedType: DeviceType? get() = type?.let { t -> DeviceType.entries.firstOrNull { it.name == t } }
}

data class NetworkRecord(
    val id: String,
    var ssid: String?,
    var cidr: String?,
    var gateway: String?,
    var customName: String?,
    val firstSeen: Long,
    var lastSeen: Long,
) {
    val label: String get() = customName ?: ssid ?: cidr ?: id
}

/** A name/notes label attached to a MAC address. Applies on every network, and can be imported from a CSV. */
data class MacLabel(val mac: String, val name: String?, val notes: String?)

/** Everything known about one MAC address across all networks. */
data class KnownMac(
    val mac: String,
    val label: MacLabel?,
    val sightings: List<KnownDevice>,
) {
    val latest: KnownDevice? get() = sightings.maxByOrNull { it.lastSeen }
    val name: String
        get() = label?.name ?: sightings.firstNotNullOfOrNull { it.customName } ?: latest?.name ?: latest?.vendor?.let { "$it device" } ?: mac.uppercase()
    val vendor: String? get() = sightings.firstNotNullOfOrNull { it.vendor }
    val lastSeen: Long get() = sightings.maxOfOrNull { it.lastSeen } ?: 0
    val firstSeen: Long get() = sightings.minOfOrNull { it.firstSeen } ?: 0
    val type: DeviceType? get() = latest?.storedType
}

data class ScanRecord(val time: Long, val network: String, val label: String, val online: Int, val newDevices: Int, val durationMs: Long)

/** Remembers every network and device seen, user-given names/notes, MAC labels and the scan history. */
class DeviceStore private constructor(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("swoonnet_store", Context.MODE_PRIVATE)
    private val devices = LinkedHashMap<String, KnownDevice>()
    private val networks = LinkedHashMap<String, NetworkRecord>()
    private val labels = LinkedHashMap<String, MacLabel>()
    private val history = ArrayList<ScanRecord>()

    init {
        load()
    }

    private fun id(network: String, key: String) = "$network|$key"

    companion object {
        @Volatile private var instance: DeviceStore? = null

        /** One shared instance per process, so the app and background alerts never overwrite each other. */
        fun get(ctx: Context): DeviceStore =
            instance ?: synchronized(this) { instance ?: DeviceStore(ctx.applicationContext).also { instance = it } }

        fun normalizeMac(s: String): String? {
            val hex = s.filter { it.isLetterOrDigit() }.lowercase()
            if (hex.length != 12 || !hex.all { it in "0123456789abcdef" }) return null
            return hex.chunked(2).joinToString(":")
        }
    }

    // ---- networks -------------------------------------------------------------------------------

    /**
     * Works out which saved network we are on. Two different networks often share the same subnet and
     * gateway (e.g. 192.168.1.0/24 via 192.168.1.1), so the Wi-Fi name is part of the id when Android
     * reveals it. Without it, the most recently used network with that subnet + gateway is assumed.
     */
    @Synchronized
    fun resolveNetwork(info: NetInfo, now: Long = System.currentTimeMillis()): String {
        val base = info.networkId
        if (!info.isLocalNetwork) return base
        val ssid = info.ssid
        val id: String
        if (ssid != null) {
            id = "$base#$ssid"
            if (networks[id] == null) {
                // Data saved before the Wi-Fi name was known belongs to this network: adopt it.
                val legacy = networks[base]
                if (legacy != null && (legacy.ssid == null || legacy.ssid == ssid)) migrate(base, id)
            }
        } else {
            id = networks.values.filter { it.id == base || it.id.startsWith("$base#") }.maxByOrNull { it.lastSeen }?.id ?: base
        }
        val rec = networks[id]
        if (rec == null) {
            networks[id] = NetworkRecord(id, ssid, info.subnet?.cidr, info.gateway, null, now, now)
            save()
        } else {
            var changed = false
            if (ssid != null && rec.ssid != ssid) { rec.ssid = ssid; changed = true }
            if (now - rec.lastSeen > 60_000) { rec.lastSeen = now; changed = true }
            if (changed) save()
        }
        return id
    }

    private fun migrate(from: String, to: String) {
        val moved = devices.values.filter { it.network == from }
        for (d in moved) {
            devices.remove(id(from, d.key))
            devices[id(to, d.key)] = d.copy(network = to)
        }
        networks.remove(from)?.let { networks[to] = it.copy(id = to) }
        for (i in history.indices) if (history[i].network == from) history[i] = history[i].copy(network = to)
    }

    @Synchronized
    fun networks(): List<Pair<NetworkRecord, Int>> =
        networks.values.map { n -> n.copy() to devices.values.count { it.network == n.id } }.sortedByDescending { it.first.lastSeen }

    @Synchronized
    fun network(id: String): NetworkRecord? = networks[id]?.copy()

    @Synchronized
    fun renameNetwork(id: String, name: String?) {
        networks[id]?.customName = name?.trim()?.ifEmpty { null }; save()
    }

    @Synchronized
    fun deleteNetwork(id: String) {
        networks.remove(id)
        devices.entries.removeAll { it.value.network == id }
        history.removeAll { it.network == id }
        save()
    }

    // ---- devices --------------------------------------------------------------------------------

    @Synchronized
    fun forNetwork(network: String): List<KnownDevice> = devices.values.filter { it.network == network }.map { it.copy() }

    @Synchronized
    fun get(network: String, key: String): KnownDevice? = devices[id(network, key)]?.copy()

    /** Records a finished scan. Returns keys of devices never seen before on this network. */
    @Synchronized
    fun recordScan(network: String, found: List<Device>, now: Long): Set<String> {
        val firstScan = devices.values.none { it.network == network }
        val newKeys = HashSet<String>()
        for (d in found) {
            val id = id(network, d.key)
            var k = devices[id]
            if (k == null && d.mac != null) {
                val old = devices.remove(id(network, "ip:${d.ip}"))
                if (old != null) k = old.copy(key = d.key, network = network)
            }
            val name = d.discoveredName
            if (k == null) {
                k = KnownDevice(
                    d.key, network, d.ip, d.mac, name, d.vendor, d.type.name, null, null, now, now,
                    ipHistory = listOf(d.ip), nameHistory = listOfNotNull(name),
                )
                if (!firstScan) newKeys += d.key
            } else {
                k.ip = d.ip
                k.mac = d.mac ?: k.mac
                k.name = name ?: k.name
                k.vendor = d.vendor ?: k.vendor
                k.type = d.type.name
                k.lastSeen = now
                k.ipHistory = (listOf(d.ip) + k.ipHistory).distinct().take(20)
                if (name != null) k.nameHistory = (listOf(name) + k.nameHistory).distinct().take(20)
            }
            devices[id] = k
        }
        networks[network]?.lastSeen = now
        save()
        return newKeys
    }

    @Synchronized
    fun setCustom(network: String, device: Device, name: String?, notes: String?) {
        val now = System.currentTimeMillis()
        val k = devices.getOrPut(id(network, device.key)) {
            KnownDevice(
                device.key, network, device.ip, device.mac, device.discoveredName, device.vendor, device.type.name,
                null, null, now, now, ipHistory = listOf(device.ip),
            )
        }
        k.customName = name?.trim()?.ifEmpty { null }
        k.notes = notes?.trim()?.ifEmpty { null }
        save()
    }

    @Synchronized
    fun forget(network: String, key: String) {
        devices.remove(id(network, key)); save()
    }

    // ---- MAC labels & cross-network view --------------------------------------------------------

    @Synchronized
    fun label(mac: String?): MacLabel? = mac?.let { normalizeMac(it) }?.let { labels[it] }

    @Synchronized
    fun setLabel(mac: String, name: String?, notes: String?) {
        val m = normalizeMac(mac) ?: return
        val n = name?.trim()?.ifEmpty { null }
        val t = notes?.trim()?.ifEmpty { null }
        if (n == null && t == null) labels.remove(m) else labels[m] = MacLabel(m, n, t)
        save()
    }

    @Synchronized
    fun removeMac(mac: String) {
        val m = normalizeMac(mac) ?: return
        labels.remove(m)
        devices.entries.removeAll { it.value.mac?.let(::normalizeMac) == m }
        save()
    }

    @Synchronized
    fun allMacs(): List<KnownMac> {
        val byMac = devices.values.filter { it.mac != null }.groupBy { normalizeMac(it.mac!!) ?: it.mac!! }
        val keys = (byMac.keys + labels.keys).toSet()
        return keys.map { m -> KnownMac(m, labels[m], byMac[m].orEmpty().map { it.copy() }) }
            .sortedByDescending { it.lastSeen }
    }

    @Synchronized
    fun macInfo(mac: String): KnownMac? {
        val m = normalizeMac(mac) ?: return null
        val sightings = devices.values.filter { it.mac?.let(::normalizeMac) == m }.map { it.copy() }
        if (sightings.isEmpty() && labels[m] == null) return null
        return KnownMac(m, labels[m], sightings)
    }

    /** Imports `mac,name,notes` rows (header optional, extra columns ignored). Returns rows imported. */
    @Synchronized
    fun importCsv(text: String): Int {
        val lines = text.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return 0
        val first = Csv.parseLine(lines[0]).map { it.lowercase() }
        val hasHeader = first.any { it.contains("mac") } || first.contains("name")
        val macCol = if (hasHeader) first.indexOfFirst { it.contains("mac") }.takeIf { it >= 0 } ?: 0 else 0
        val nameCol = if (hasHeader) first.indexOfFirst { it == "name" || it.contains("name") }.takeIf { it >= 0 } ?: 1 else 1
        val notesCol = if (hasHeader) first.indexOfFirst { it.contains("note") }.takeIf { it >= 0 } ?: -1 else 2
        var n = 0
        for (line in if (hasHeader) lines.drop(1) else lines) {
            val f = Csv.parseLine(line)
            val mac = f.getOrNull(macCol)?.let { normalizeMac(it) } ?: continue
            val name = f.getOrNull(nameCol)?.ifBlank { null }
            val notes = if (notesCol >= 0) f.getOrNull(notesCol)?.ifBlank { null } else null
            val old = labels[mac]
            if (name == null && notes == null) continue
            labels[mac] = MacLabel(mac, name ?: old?.name, notes ?: old?.notes)
            n++
        }
        save()
        return n
    }

    @Synchronized
    fun exportCsv(): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        fun t(ms: Long) = if (ms > 0) fmt.format(java.util.Date(ms)) else ""
        val sb = StringBuilder()
        sb.append(Csv.row("mac", "name", "notes", "vendor", "type", "last_ip", "ip_history", "networks", "first_seen", "last_seen")).append('\n')
        for (k in allMacs()) {
            val nets = k.sightings.map { s -> networks[s.network]?.label ?: s.network }.distinct()
            val ips = k.sightings.sortedByDescending { it.lastSeen }.flatMap { it.ipHistory }.distinct()
            sb.append(
                Csv.row(
                    k.mac.uppercase(), k.label?.name ?: k.sightings.firstNotNullOfOrNull { it.customName } ?: k.latest?.name,
                    k.label?.notes ?: k.sightings.firstNotNullOfOrNull { it.notes }, k.vendor, k.type?.label,
                    k.latest?.ip, ips.joinToString(" "), nets.joinToString(" | "), t(k.firstSeen), t(k.lastSeen),
                ),
            ).append('\n')
        }
        // Devices without a known MAC are exported too (by IP), but cannot be re-imported.
        for (d in devices.values.filter { it.mac == null }.sortedByDescending { it.lastSeen }) {
            sb.append(
                Csv.row(
                    "", d.customName ?: d.name, d.notes, d.vendor, d.storedType?.label, d.ip, d.ipHistory.joinToString(" "),
                    networks[d.network]?.label ?: d.network, t(d.firstSeen), t(d.lastSeen),
                ),
            ).append('\n')
        }
        return sb.toString()
    }

    // ---- history --------------------------------------------------------------------------------

    @Synchronized
    fun addHistory(r: ScanRecord) {
        history.add(0, r)
        while (history.size > 100) history.removeAt(history.size - 1)
        save()
    }

    @Synchronized
    fun history(): List<ScanRecord> = history.toList()

    @Synchronized
    fun clearAll() {
        devices.clear(); history.clear(); networks.clear(); labels.clear(); save()
    }

    // ---- persistence ----------------------------------------------------------------------------

    private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null
    private fun JSONObject.strList(k: String): List<String> =
        optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    private fun load() {
        try {
            val arr = JSONArray(prefs.getString("devices", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ip = o.getString("ip")
                val k = KnownDevice(
                    key = o.getString("key"), network = o.getString("network"), ip = ip,
                    mac = o.str("mac"), name = o.str("name"), vendor = o.str("vendor"), type = o.str("type"),
                    customName = o.str("customName"), notes = o.str("notes"),
                    firstSeen = o.optLong("firstSeen"), lastSeen = o.optLong("lastSeen"),
                    ipHistory = o.strList("ips").ifEmpty { listOf(ip) },
                    nameHistory = o.strList("names").ifEmpty { listOfNotNull(o.str("name")) },
                )
                devices[id(k.network, k.key)] = k
            }
            val nets = JSONArray(prefs.getString("networks", "[]"))
            for (i in 0 until nets.length()) {
                val o = nets.getJSONObject(i)
                val r = NetworkRecord(
                    o.getString("id"), o.str("ssid"), o.str("cidr"), o.str("gateway"), o.str("customName"),
                    o.optLong("firstSeen"), o.optLong("lastSeen"),
                )
                networks[r.id] = r
            }
            val lab = JSONArray(prefs.getString("labels", "[]"))
            for (i in 0 until lab.length()) {
                val o = lab.getJSONObject(i)
                val m = o.getString("mac")
                labels[m] = MacLabel(m, o.str("name"), o.str("notes"))
            }
            val h = JSONArray(prefs.getString("history", "[]"))
            for (i in 0 until h.length()) {
                val o = h.getJSONObject(i)
                history += ScanRecord(
                    o.optLong("time"), o.optString("network"), o.optString("label"),
                    o.optInt("online"), o.optInt("new"), o.optLong("duration"),
                )
            }
            // Data from version 1.0 has devices but no network records: create them.
            for (net in devices.values.map { it.network }.distinct()) {
                if (networks[net] == null) {
                    val ds = devices.values.filter { it.network == net }
                    val base = net.substringBefore('#')
                    networks[net] = NetworkRecord(
                        net,
                        net.substringAfter('#', "").ifEmpty { null }
                            ?: history.firstOrNull { it.network == net }?.label?.takeIf { !it.contains('/') },
                        base.substringBefore('@').takeIf { it != "none" }, base.substringAfter('@', "").takeIf { it.isNotEmpty() && it != "-" },
                        null,
                        ds.minOf { it.firstSeen }, ds.maxOf { it.lastSeen },
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun save() {
        val arr = JSONArray()
        devices.values.forEach { d ->
            arr.put(JSONObject().apply {
                put("key", d.key); put("network", d.network); put("ip", d.ip)
                putOpt("mac", d.mac); putOpt("name", d.name); putOpt("vendor", d.vendor); putOpt("type", d.type)
                putOpt("customName", d.customName); putOpt("notes", d.notes)
                put("firstSeen", d.firstSeen); put("lastSeen", d.lastSeen)
                put("ips", JSONArray(d.ipHistory)); put("names", JSONArray(d.nameHistory))
            })
        }
        val nets = JSONArray()
        networks.values.forEach { n ->
            nets.put(JSONObject().apply {
                put("id", n.id); putOpt("ssid", n.ssid); putOpt("cidr", n.cidr); putOpt("gateway", n.gateway)
                putOpt("customName", n.customName); put("firstSeen", n.firstSeen); put("lastSeen", n.lastSeen)
            })
        }
        val lab = JSONArray()
        labels.values.forEach { l -> lab.put(JSONObject().apply { put("mac", l.mac); putOpt("name", l.name); putOpt("notes", l.notes) }) }
        val h = JSONArray()
        history.forEach { r ->
            h.put(JSONObject().apply {
                put("time", r.time); put("network", r.network); put("label", r.label)
                put("online", r.online); put("new", r.newDevices); put("duration", r.durationMs)
            })
        }
        prefs.edit()
            .putString("devices", arr.toString()).putString("networks", nets.toString())
            .putString("labels", lab.toString()).putString("history", h.toString())
            .apply()
    }
}
