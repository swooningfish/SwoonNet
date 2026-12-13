package com.xrmx.swoonnet

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xrmx.swoonnet.data.AlertConfig
import com.xrmx.swoonnet.data.AlertScheduler
import com.xrmx.swoonnet.data.AlertSettings
import com.xrmx.swoonnet.data.DeviceStore
import com.xrmx.swoonnet.data.ScanRecord
import com.xrmx.swoonnet.data.VendorDb
import com.xrmx.swoonnet.model.Device
import com.xrmx.swoonnet.net.DeviceScanner
import com.xrmx.swoonnet.net.Ip
import com.xrmx.swoonnet.net.NetInfo
import com.xrmx.swoonnet.net.NetInfoProvider
import com.xrmx.swoonnet.net.PublicInfo
import com.xrmx.swoonnet.net.PublicInfoFetcher
import com.xrmx.swoonnet.net.ScanProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    /** [network] null = the network we're on now. */
    data class DeviceDetail(val key: String, val network: String? = null) : Screen
    data class Ping(val host: String = "") : Screen
    data class Traceroute(val host: String = "") : Screen
    data class PortScan(val host: String = "") : Screen
    data class DnsLookup(val host: String = "") : Screen
    data class WakeOnLan(val mac: String = "") : Screen
    data class SecurityScan(val host: String = "") : Screen
    data class ActiveTest(val host: String = "") : Screen
    data object ActivityLog : Screen
    data object SpeedTest : Screen
    data object RouterCheck : Screen
    data object History : Screen
    data object Networks : Screen
    data class NetworkDevices(val id: String) : Screen
    data object AllDevices : Screen
    data class MacDetail(val mac: String) : Screen
    data object Alerts : Screen
    data object Recap : Screen
    data object Cameras : Screen
}

enum class Tab { DEVICES, TOOLS, NETWORK }

/** One line in the session activity log: an authorization grant or an active test that was run. */
data class ActivityEntry(val time: Long, val target: String, val action: String, val detail: String)

class AppViewModel(private val app: Application) : AndroidViewModel(app) {
    val vendors = VendorDb.get(app)
    val store = DeviceStore.get(app)
    private val scanner = DeviceScanner(app, vendors)

    private val _net = MutableStateFlow(NetInfo())
    val net = _net.asStateFlow()

    /** Id of the saved network we're on (see DeviceStore.resolveNetwork). */
    private val _networkId = MutableStateFlow("")
    val networkId = _networkId.asStateFlow()

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices = _devices.asStateFlow()

    /** Devices remembered for this network that did not answer the last scan. */
    private val _offline = MutableStateFlow<List<Device>>(emptyList())
    val offline = _offline.asStateFlow()

    private val _progress = MutableStateFlow<ScanProgress?>(null)
    val progress = _progress.asStateFlow()

    private val _scanned = MutableStateFlow(false)
    val scanned = _scanned.asStateFlow()

    private val _publicInfo = MutableStateFlow<PublicInfo?>(null)
    val publicInfo = _publicInfo.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    private val _vendorCount = MutableStateFlow(0)
    val vendorCount = _vendorCount.asStateFlow()
    private val _vendorUpdating = MutableStateFlow(false)
    val vendorUpdating = _vendorUpdating.asStateFlow()

    /** Bumped whenever saved data changes, so screens reading the store recompose. */
    private val _storeVersion = MutableStateFlow(0)
    val storeVersion = _storeVersion.asStateFlow()

    val nav = mutableStateListOf<Screen>(Screen.Home)
    var tab by mutableStateOf(Tab.DEVICES)

    private var scanJob: Job? = null
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshNet()
        override fun onLost(network: Network) = refreshNet()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = refreshNet()
    }

    init {
        refreshNet()
        try { cm?.registerDefaultNetworkCallback(callback) } catch (_: Exception) {}
        viewModelScope.launch {
            vendors.load()
            _vendorCount.value = vendors.size
            if (!vendors.isLoaded) updateVendors(silent = true)
        }
    }

    override fun onCleared() {
        try { cm?.unregisterNetworkCallback(callback) } catch (_: Exception) {}
    }

    private fun storeChanged() { _storeVersion.value++ }

    // ---- navigation -------------------------------------------------------------------------

    fun open(s: Screen) { nav.add(s) }
    fun back() { if (nav.size > 1) nav.removeAt(nav.lastIndex) }

    // ---- network ----------------------------------------------------------------------------

    @Synchronized
    fun refreshNet() {
        val now = NetInfoProvider.read(app)
        _net.value = now
        val id = store.resolveNetwork(now)
        if (id != _networkId.value) {
            scanJob?.cancel()
            _networkId.value = id
            _devices.value = emptyList()
            _scanned.value = false
            _offline.value = storedDevices(id)
            _publicInfo.value = null
            storeChanged()
        }
    }

    fun loadPublicInfo() {
        viewModelScope.launch {
            try { _publicInfo.value = PublicInfoFetcher.fetch() } catch (e: Exception) { toast("Could not get public IP: ${e.message}") }
        }
    }

    // ---- scanning ---------------------------------------------------------------------------

    fun startScan() {
        if (scanJob?.isActive == true) return
        refreshNet()
        val info = _net.value
        val netId = _networkId.value
        if (!info.isLocalNetwork) {
            toast("Connect to Wi-Fi or Ethernet to scan the local network")
            return
        }
        scanJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            _progress.value = ScanProgress("Starting scan", 0f, 0)
            try {
                val found = scanner.scan(info) { p, list ->
                    _progress.value = p
                    _devices.value = list.map { enrich(it, netId, emptySet()) }
                }
                val now = System.currentTimeMillis()
                val newKeys = store.recordScan(netId, found, now)
                _devices.value = found.map { enrich(it, netId, newKeys) }
                val foundKeys = found.map { it.key }.toSet()
                val foundIps = found.map { it.ip }.toSet()
                _offline.value = storedDevices(netId)
                    .filter { it.key !in foundKeys && !(it.mac == null && it.ip in foundIps) }
                    .sortedByDescending { it.lastSeen }
                _scanned.value = true
                store.addHistory(ScanRecord(now, netId, info.label, found.size, newKeys.size, now - started))
                storeChanged()
                if (newKeys.isNotEmpty()) toast("${newKeys.size} new device${if (newKeys.size == 1) "" else "s"} on your network")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Scan failed: ${e.message}")
            } finally {
                _progress.value = null
            }
        }
    }

    fun stopScan() { scanJob?.cancel() }

    suspend fun scanAndWait() {
        startScan()
        scanJob?.join()
    }

    private fun enrich(d: Device, network: String, newKeys: Set<String>): Device {
        val k = store.get(network, d.key)
        val label = store.label(d.mac)
        return d.copy(
            customName = k?.customName ?: label?.name,
            notes = k?.notes ?: label?.notes,
            firstSeen = k?.firstSeen ?: System.currentTimeMillis(),
            lastSeen = System.currentTimeMillis(),
            isNew = d.key in newKeys,
        )
    }

    /** Saved devices of a network as offline Device objects, with MAC labels applied. */
    fun storedDevices(network: String): List<Device> =
        store.forNetwork(network).map { k ->
            val label = store.label(k.mac)
            k.toDevice().copy(customName = k.customName ?: label?.name, notes = k.notes ?: label?.notes)
        }.sortedBy { Ip.sortKey(it.ip) }

    fun findDevice(key: String, network: String?): Device? {
        if (network == null || network == _networkId.value) {
            _devices.value.firstOrNull { it.key == key }?.let { return it }
            _offline.value.firstOrNull { it.key == key }?.let { return it }
        }
        return storedDevices(network ?: _networkId.value).firstOrNull { it.key == key }
    }

    fun rename(device: Device, name: String, notes: String, network: String? = null) {
        val net = network ?: _networkId.value
        store.setCustom(net, device, name, notes)
        // Names given to a device with a MAC follow it to every network.
        device.mac?.let { store.setLabel(it, name, notes) }
        val n = name.trim().ifEmpty { null }
        val t = notes.trim().ifEmpty { null }
        fun upd(list: List<Device>) = list.map {
            if (it.key == device.key || (device.mac != null && it.mac == device.mac)) it.copy(customName = n, notes = t) else it
        }
        _devices.value = upd(_devices.value)
        _offline.value = upd(_offline.value)
        storeChanged()
    }

    fun forget(device: Device, network: String? = null) {
        val net = network ?: _networkId.value
        store.forget(net, device.key)
        if (net == _networkId.value) _offline.value = _offline.value.filter { it.key != device.key }
        storeChanged()
        back()
    }

    // ---- saved networks & MAC history -------------------------------------------------------

    fun renameNetwork(id: String, name: String) { store.renameNetwork(id, name); storeChanged() }

    fun deleteNetwork(id: String) {
        store.deleteNetwork(id)
        if (id == _networkId.value) _offline.value = emptyList()
        storeChanged()
        back()
    }

    fun setMacLabel(mac: String, name: String, notes: String) {
        store.setLabel(mac, name, notes)
        val label = store.label(mac)
        fun upd(list: List<Device>) = list.map {
            if (it.mac != null && DeviceStore.normalizeMac(it.mac) == DeviceStore.normalizeMac(mac)) {
                it.copy(customName = label?.name, notes = label?.notes)
            } else it
        }
        _devices.value = upd(_devices.value)
        _offline.value = upd(_offline.value)
        storeChanged()
    }

    fun removeMac(mac: String) {
        store.removeMac(mac)
        _offline.value = _offline.value.filter { it.mac == null || DeviceStore.normalizeMac(it.mac) != DeviceStore.normalizeMac(mac) }
        storeChanged()
        back()
    }

    fun importList(uri: Uri) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                }
                val n = store.importCsv(text)
                val netId = _networkId.value
                _devices.value = _devices.value.map { enrich(it, netId, if (it.isNew) setOf(it.key) else emptySet()) }
                _offline.value = _offline.value.map { d ->
                    val l = store.label(d.mac)
                    if (l != null) d.copy(customName = d.customName ?: l.name, notes = d.notes ?: l.notes) else d
                }
                storeChanged()
                toast(if (n > 0) "Imported $n device name${if (n == 1) "" else "s"}" else "No rows with a valid MAC address found")
            } catch (e: Exception) {
                toast("Import failed: ${e.message}")
            }
        }
    }

    fun exportList(uri: Uri) {
        viewModelScope.launch {
            try {
                val csv = store.exportCsv()
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(csv) }
                        ?: throw IllegalStateException("Could not open file")
                }
                toast("Device list exported")
            } catch (e: Exception) {
                toast("Export failed: ${e.message}")
            }
        }
    }

    fun clearHistory() {
        store.clearAll()
        _offline.value = emptyList()
        _networkId.value = ""
        refreshNet()
        storeChanged()
        toast("Saved devices and history cleared")
    }

    // ---- vendor database --------------------------------------------------------------------

    fun updateVendors(silent: Boolean = false) {
        if (_vendorUpdating.value) return
        viewModelScope.launch {
            _vendorUpdating.value = true
            try {
                val n = vendors.update()
                _vendorCount.value = n
                if (!silent) toast("Vendor database updated: $n manufacturers")
                _devices.value = _devices.value.map { if (it.vendor == null && it.mac != null) it.copy(vendor = vendors.lookup(it.mac)) else it }
            } catch (e: Exception) {
                if (!silent) toast("Vendor update failed: ${e.message}")
            } finally {
                _vendorUpdating.value = false
            }
        }
    }

    // ---- alerts -----------------------------------------------------------------------------

    val alertSettings = AlertSettings(app)
    private val _alerts = MutableStateFlow(alertSettings.load())
    val alerts = _alerts.asStateFlow()

    fun updateAlerts(c: AlertConfig) {
        alertSettings.save(c)
        _alerts.value = c
        AlertScheduler.apply(app, c)
    }

    private fun watchId(d: Device, network: String?) = "${network ?: _networkId.value}|${d.key}"

    fun isWatched(d: Device, network: String?) = watchId(d, network) in _alerts.value.watched

    fun setWatched(d: Device, network: String?, on: Boolean) {
        val id = watchId(d, network)
        val c = _alerts.value
        updateAlerts(c.copy(watched = if (on) c.watched + id else c.watched - id))
        if (on && !c.enabled) toast("Turn on background alerts in Tools → Alerts to get notified")
    }

    // ---- saved results for the recap --------------------------------------------------------

    private val results = app.getSharedPreferences("swoonnet_results", android.content.Context.MODE_PRIVATE)

    data class LastSpeed(val down: Double, val up: Double, val ping: Double, val time: Long)
    data class LastRouterCheck(val high: Int, val medium: Int, val low: Int, val time: Long)

    private val _lastSpeed = MutableStateFlow(readSpeed())
    val lastSpeed = _lastSpeed.asStateFlow()

    private fun readSpeed(): LastSpeed? = results.getLong("speedTime", 0).takeIf { it > 0 }?.let {
        LastSpeed(
            results.getFloat("down", 0f).toDouble(), results.getFloat("up", 0f).toDouble(),
            results.getFloat("ping", 0f).toDouble(), it,
        )
    }

    fun saveSpeed(s: com.xrmx.swoonnet.net.SpeedState) {
        if (s.downMbps == null || s.upMbps == null) return
        results.edit().putFloat("down", s.downMbps.toFloat()).putFloat("up", s.upMbps.toFloat())
            .putFloat("ping", (s.pingMs ?: 0.0).toFloat()).putLong("speedTime", System.currentTimeMillis()).apply()
        _lastSpeed.value = readSpeed()
    }

    fun lastRouterCheck(): LastRouterCheck? {
        val p = "router_${_networkId.value}_"
        val t = results.getLong(p + "time", 0)
        if (t == 0L) return null
        return LastRouterCheck(results.getInt(p + "high", 0), results.getInt(p + "medium", 0), results.getInt(p + "low", 0), t)
    }

    fun saveRouterCheck(f: List<com.xrmx.swoonnet.net.Finding>) {
        val p = "router_${_networkId.value}_"
        results.edit()
            .putInt(p + "high", f.count { it.severity == com.xrmx.swoonnet.net.Severity.HIGH })
            .putInt(p + "medium", f.count { it.severity == com.xrmx.swoonnet.net.Severity.MEDIUM })
            .putInt(p + "low", f.count { it.severity == com.xrmx.swoonnet.net.Severity.LOW })
            .putLong(p + "time", System.currentTimeMillis()).apply()
        storeChanged()
    }

    /** Device security scan results for this session, by IP. */
    private val _security = MutableStateFlow<Map<String, com.xrmx.swoonnet.net.SecurityReport>>(emptyMap())
    val security = _security.asStateFlow()
    fun saveSecurity(r: com.xrmx.swoonnet.net.SecurityReport) { _security.value = _security.value + (r.host to r) }

    /** Active credential-test reports for this session, by host. Sensitive; never persisted to disk. */
    private val _activeTests = MutableStateFlow<Map<String, com.xrmx.swoonnet.net.ActiveTestReport>>(emptyMap())
    val activeTests = _activeTests.asStateFlow()
    fun saveActiveTest(r: com.xrmx.swoonnet.net.ActiveTestReport) { _activeTests.value = _activeTests.value + (r.host to r) }
    fun clearActiveTests() { _activeTests.value = emptyMap() }

    /**
     * Append-only in-memory log of authorizations and active tests run this session. Records that a
     * target was authorized and what ran, but never the recovered passwords themselves.
     */
    private val _activityLog = MutableStateFlow<List<ActivityEntry>>(emptyList())
    val activityLog = _activityLog.asStateFlow()
    fun logActivity(target: String, action: String, detail: String) {
        _activityLog.value = listOf(ActivityEntry(System.currentTimeMillis(), target, action, detail)) + _activityLog.value
    }

    /** ONVIF cameras found this session, by IP. */
    private val _onvif = MutableStateFlow<Map<String, com.xrmx.swoonnet.net.OnvifCamera>>(emptyMap())
    val onvif = _onvif.asStateFlow()
    fun saveOnvif(m: Map<String, com.xrmx.swoonnet.net.OnvifCamera>) { _onvif.value = m }

    // ---- messages ---------------------------------------------------------------------------

    fun toast(msg: String) { _message.value = msg }
    fun messageShown() { _message.value = null }
}
