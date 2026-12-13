package com.xrmx.swoonnet.ui.tools

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.Screen
import com.xrmx.swoonnet.data.AlertSettings
import com.xrmx.swoonnet.data.Notifier
import com.xrmx.swoonnet.model.Device
import com.xrmx.swoonnet.model.DeviceType
import com.xrmx.swoonnet.net.CameraFinder
import com.xrmx.swoonnet.net.SecurityReport
import com.xrmx.swoonnet.net.SecurityScanner
import com.xrmx.swoonnet.net.Severity
import com.xrmx.swoonnet.net.Tcp
import com.xrmx.swoonnet.net.TcpState
import com.xrmx.swoonnet.ui.ContentPadding
import com.xrmx.swoonnet.ui.InfoRow
import com.xrmx.swoonnet.ui.Mono
import com.xrmx.swoonnet.ui.SectionCard
import com.xrmx.swoonnet.ui.Spacing
import com.xrmx.swoonnet.ui.SubScreen
import com.xrmx.swoonnet.ui.Tag
import com.xrmx.swoonnet.ui.TypeIcon
import com.xrmx.swoonnet.ui.color
import com.xrmx.swoonnet.ui.fmt
import com.xrmx.swoonnet.ui.formatTime
import com.xrmx.swoonnet.ui.openUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

// ---------------------------------------------------------------------------------------------
// Device security scan
// ---------------------------------------------------------------------------------------------

@Composable
fun SecurityScanScreen(vm: AppViewModel, initialHost: String) {
    val devices by vm.devices.collectAsState()
    val saved by vm.security.collectAsState()
    var host by rememberSaveable { mutableStateOf(initialHost) }
    var step by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    val job = rememberJob()
    val scope = rememberCoroutineScope()
    val running = job.running
    val report = saved[host.trim()]
    val targets = devices.filter { it.online && !it.isSelf }
    var autoStarted by rememberSaveable { mutableStateOf(false) }

    fun scanOne() {
        val h = host.trim().ifEmpty { return }
        job.job = scope.launch {
            try {
                val r = SecurityScanner.scan(h) { s, p -> step = s; progress = p }
                vm.saveSecurity(r)
                step = null
            } catch (e: CancellationException) { step = "Stopped"; throw e } catch (e: Exception) { step = "Error: ${e.message}" }
        }
    }

    fun scanAll() {
        job.job = scope.launch {
            try {
                targets.forEachIndexed { i, d ->
                    step = "Checking ${d.displayName} (${i + 1}/${targets.size})"
                    val r = SecurityScanner.scan(d.ip) { _, p -> progress = (i + p) / targets.size }
                    vm.saveSecurity(r)
                }
                step = null
            } catch (e: CancellationException) { step = "Stopped"; throw e } catch (e: Exception) { step = "Error: ${e.message}" }
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!autoStarted && initialHost.isNotBlank() && saved[initialHost] == null) { autoStarted = true; scanOne() }
    }

    SubScreen("Security scan", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard {
                    OutlinedTextField(host, { host = it }, label = { Text("Device IP or host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    if (running) {
                        OutlinedButton(onClick = job::stop, Modifier.fillMaxWidth()) { Text("Stop") }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        Button(onClick = ::scanOne, enabled = host.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Scan this device") }
                        if (targets.isNotEmpty()) {
                            OutlinedButton(onClick = ::scanAll, modifier = Modifier.fillMaxWidth()) { Text("Scan all ${targets.size} online devices") }
                        }
                        OutlinedButton(onClick = { vm.open(Screen.ActiveTest(host.trim())) }, enabled = host.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                            Text("Active test (authorized)…")
                        }
                    }
                    step?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                }
            }
            if (report != null) {
                item { ReportView(report) }
            }
            val others = saved.values.filter { it.host != host.trim() }.sortedBy { it.worst.ordinal }
            if (others.isNotEmpty()) {
                item { Text("Other devices checked", style = MaterialTheme.typography.titleSmall) }
                items(others, key = { it.host }) { r ->
                    val d = devices.firstOrNull { it.ip == r.host }
                    ListItem(
                        modifier = Modifier.clickable { host = r.host },
                        headlineContent = { Text(d?.displayName ?: r.host) },
                        supportingContent = { Text("${r.host} · ${r.services.size} open services") },
                        trailingContent = { Tag(r.worst.label.uppercase(), r.worst.color()) },
                    )
                }
            }
            item {
                Text(
                    "Checks are based on the version each service reports. Linux distributions and device makers sometimes fix problems without changing the version number, so an alert means \"check for an update\", not proof of a vulnerability. Nothing is logged into or attacked.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReportView(r: SecurityReport) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Spacing) {
        r.findings.forEach { f ->
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tag(f.severity.label.uppercase(), f.severity.color())
                    Text(f.title, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                Text(f.detail, style = MaterialTheme.typography.bodyMedium)
                if (f.cves.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Known CVEs", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        f.cves.forEach { cve ->
                            AssistChip(
                                onClick = { ctx.openUrl(cve.url) },
                                label = { Text(cve.id + (cve.cvss?.let { " · $it" } ?: "")) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                colors = AssistChipDefaults.assistChipColors(labelColor = cve.severity.color()),
                            )
                        }
                    }
                    f.cves.forEach { cve ->
                        if (cve.summary.isNotBlank()) Text("${cve.id}: ${cve.summary}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
        if (r.services.isNotEmpty()) {
            SectionCard("Open services") {
                r.services.forEach { s ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text("${s.port} · ${s.service}", fontWeight = FontWeight.Medium)
                        s.detail?.let { Mono(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Find cameras
// ---------------------------------------------------------------------------------------------

@Composable
fun CamerasScreen(vm: AppViewModel) {
    val devices by vm.devices.collectAsState()
    val onvif by vm.onvif.collectAsState()
    val progress by vm.progress.collectAsState()
    val net by vm.net.collectAsState()
    var step by remember { mutableStateOf<String?>(null) }
    val rtsp = remember { mutableStateListOf<String>() }
    var searched by rememberSaveable { mutableStateOf(false) }
    val job = rememberJob()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val running = job.running || progress != null

    fun find() {
        job.job = scope.launch {
            step = "Asking cameras to identify themselves (ONVIF)…"
            vm.saveOnvif(CameraFinder.onvif())
            if (vm.devices.value.isEmpty()) {
                step = "Scanning the network…"
                vm.scanAndWait()
            }
            step = "Checking video stream ports…"
            val found = withContext(Dispatchers.IO) {
                vm.devices.value.filter { !it.isSelf }.map { d ->
                    async {
                        val a = InetAddress.getByName(d.ip)
                        if (listOf(554, 8554).any { Tcp.connect(a, it, 800) == TcpState.OPEN }) d.ip else null
                    }
                }.awaitAll().filterNotNull()
            }
            rtsp.clear(); rtsp.addAll(found)
            searched = true
            step = null
        }
    }

    val cams: List<Pair<Device?, String>> = run {
        val ips = (devices.filter { it.type == DeviceType.CAMERA }.map { it.ip } + onvif.keys + rtsp).distinct()
        ips.map { ip -> devices.firstOrNull { it.ip == ip } to ip }
    }

    SubScreen("Find cameras", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard {
                    Text("Looks for IP cameras, doorbells and video recorders on ${net.label}.", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = ::find, enabled = !running && net.isLocalNetwork, modifier = Modifier.fillMaxWidth()) { Text("Find cameras") }
                    if (running) {
                        Spacer(Modifier.height(8.dp)); LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    step?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                }
            }
            item {
                Text(
                    if (cams.isEmpty()) (if (searched) "No cameras found on this network." else "Tap Find cameras to search.") else "${cams.size} camera${if (cams.size == 1) "" else "s"} found",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(cams, key = { it.second }) { (d, ip) ->
                val o = onvif[ip]
                val reasons = buildList {
                    if (o != null) add("answers ONVIF")
                    if (ip in rtsp || d?.openPorts?.contains(554) == true) add("RTSP video port open")
                    if (d?.type == DeviceType.CAMERA) add("identified as camera")
                }
                SectionCard(modifier = Modifier.clickable { if (d != null) vm.open(Screen.DeviceDetail(d.key)) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TypeIcon(DeviceType.CAMERA)
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(d?.customName ?: o?.name ?: d?.displayName ?: ip, fontWeight = FontWeight.SemiBold)
                            Text(listOfNotNull(ip, o?.hardware, d?.vendor).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                            Text(reasons.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.open(Screen.SecurityScan(ip)) }) { Text("Security scan") }
                        OutlinedButton(onClick = { ctx.openUrl("http://$ip/") }) { Text("Open web page") }
                    }
                }
            }
            item {
                Text(
                    "Only cameras connected to this same network can be found. A camera on another Wi-Fi, on mobile data, or that only records to a memory card can't be detected by any network scanner. Check rooms physically if you're worried.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Alert settings
// ---------------------------------------------------------------------------------------------

@Composable
fun AlertsScreen(vm: AppViewModel) {
    val c by vm.alerts.collectAsState()
    val ctx = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.updateAlerts(vm.alerts.value.copy(enabled = true))
        else vm.toast("Notifications are blocked, so alerts can't be shown")
    }

    @Composable
    fun toggle(title: String, sub: String, value: Boolean, enabled: Boolean = true, on: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = value, onCheckedChange = on, enabled = enabled)
        }
    }

    SubScreen("Alerts", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard {
                    toggle("Background alerts", "Scan the network in the background and notify you", c.enabled) { on ->
                        if (on && Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(ctx)) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else vm.updateAlerts(c.copy(enabled = on))
                    }
                }
            }
            item {
                SectionCard("Check every") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AlertSettings.INTERVALS.forEach { m ->
                            FilterChip(c.intervalMinutes == m, { vm.updateAlerts(c.copy(intervalMinutes = m)) },
                                label = { Text(AlertSettings.intervalLabel(m)) }, enabled = c.enabled)
                        }
                    }
                    Text(
                        "Android runs background checks roughly on this schedule. It may delay them when the battery is low or the phone is idle.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SectionCard("Notify me when") {
                    toggle("A new device joins", "A device never seen before on that network", c.newDevice, c.enabled) { vm.updateAlerts(c.copy(newDevice = it)) }
                    toggle("A watched device goes offline", "After it's missed two checks in a row", c.watchedOffline, c.enabled) { vm.updateAlerts(c.copy(watchedOffline = it)) }
                    toggle("A watched device comes back", "When it's seen again after being offline", c.watchedOnline, c.enabled) { vm.updateAlerts(c.copy(watchedOnline = it)) }
                    toggle("Only on Wi-Fi", "Skip checks when you're not on an unmetered network", c.wifiOnly, c.enabled) { vm.updateAlerts(c.copy(wifiOnly = it)) }
                }
            }
            item {
                SectionCard("Watched devices") {
                    if (c.watched.isEmpty()) {
                        Text("None yet. Open a device and turn on \"Alert when offline / back online\".", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        val nets = vm.store.networks().associate { it.first.id to it.first.label }
                        c.watched.sorted().forEach { w ->
                            val net = w.substringBefore('|'); val key = w.substringAfter('|')
                            val k = vm.store.get(net, key)
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(k?.customName ?: vm.store.label(k?.mac)?.name ?: k?.name ?: k?.ip ?: key)
                                    Text(nets[net] ?: net, style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(checked = true, onCheckedChange = { vm.updateAlerts(c.copy(watched = c.watched - w)) })
                            }
                        }
                    }
                }
            }
            item {
                SectionCard("Last background check") {
                    InfoRow("Time", formatTime(vm.alertSettings.lastRun))
                    InfoRow("Result", vm.alertSettings.lastResult ?: "Not run yet")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Network recap
// ---------------------------------------------------------------------------------------------

@Composable
fun RecapScreen(vm: AppViewModel) {
    val net by vm.net.collectAsState()
    val devices by vm.devices.collectAsState()
    val offline by vm.offline.collectAsState()
    val scanned by vm.scanned.collectAsState()
    val speed by vm.lastSpeed.collectAsState()
    val security by vm.security.collectAsState()
    val alerts by vm.alerts.collectAsState()
    val version by vm.storeVersion.collectAsState()
    val router = remember(version) { vm.lastRouterCheck() }
    val lastScan = remember(version) { vm.store.history().firstOrNull { it.network == vm.networkId.value } }

    SubScreen("Network recap", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard(net.label) {
                    InfoRow("Connection", net.transport + (net.band?.let { " · $it" } ?: ""))
                    InfoRow("Subnet", net.subnet?.cidr, mono = true)
                    InfoRow("Last scan", lastScan?.let { formatTime(it.time) } ?: "Never")
                    if (!scanned) {
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { vm.back(); vm.tab = com.xrmx.swoonnet.Tab.DEVICES; vm.startScan() }) { Text("Scan now") }
                    }
                }
            }
            item {
                SectionCard("Devices") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Big("${devices.size}", "online")
                        Big("${devices.count { it.isNew }}", "new")
                        Big("${offline.size}", "offline")
                    }
                    if (devices.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        val byType = devices.groupingBy { it.type }.eachCount().entries.sortedByDescending { it.value }
                        Text(
                            byType.joinToString(" · ") { (t, n) -> "$n " + if (t == DeviceType.UNKNOWN) "unidentified" else t.label.lowercase() },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val cams = devices.count { it.type == DeviceType.CAMERA }
                        if (cams > 0) Text("$cams camera${if (cams == 1) "" else "s"} on this network", color = Color(0xFFF57C00))
                    }
                    devices.filter { it.isNew }.take(5).forEach { d ->
                        Row(Modifier.padding(top = 4.dp).clickable { vm.open(Screen.DeviceDetail(d.key)) }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Tag("NEW", Color(0xFFE65100)); Text(if (d.unnamed) d.ip else "${d.displayName} · ${d.ip}")
                        }
                    }
                }
            }
            item {
                SectionCard("Internet speed", Modifier.clickable { vm.open(Screen.SpeedTest) }) {
                    if (speed == null) Text("No speed test yet. Tap to run one.")
                    else {
                        val s = speed!!
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            Big(fmt(s.down, 0), "Mbps down"); Big(fmt(s.up, 0), "Mbps up"); Big(fmt(s.ping, 0), "ms ping")
                        }
                        Text("Tested ${formatTime(s.time)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                SectionCard("Security", Modifier.clickable { vm.open(Screen.SecurityScan()) }) {
                    if (router == null) Text("Router not checked yet.", Modifier.clickable { vm.open(Screen.RouterCheck) })
                    else Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val sev = when { router.high > 0 -> Severity.HIGH; router.medium > 0 -> Severity.MEDIUM; router.low > 0 -> Severity.LOW; else -> Severity.OK }
                        Tag(sev.label.uppercase(), sev.color())
                        Text("Router: ${router.high} high, ${router.medium} medium, ${router.low} low (${formatTime(router.time)})")
                    }
                    Spacer(Modifier.height(6.dp))
                    if (security.isEmpty()) Text("No devices security-scanned yet. Tap to scan.")
                    else {
                        val bad = security.values.filter { it.worst <= Severity.MEDIUM }
                        Text("${security.size} devices checked, ${bad.size} with issues")
                        bad.sortedBy { it.worst.ordinal }.take(5).forEach { r ->
                            val name = devices.firstOrNull { it.ip == r.host }?.displayName ?: r.host
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Tag(r.worst.label.uppercase(), r.worst.color()); Text(name)
                            }
                        }
                    }
                }
            }
            item {
                SectionCard("Alerts", Modifier.clickable { vm.open(Screen.Alerts) }) {
                    Text(
                        if (alerts.enabled) "On: checking every ${AlertSettings.intervalLabel(alerts.intervalMinutes)}, watching ${alerts.watched.size} device(s)"
                        else "Off. Tap to set up alerts.",
                    )
                }
            }
        }
    }
}

@Composable
private fun Big(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
