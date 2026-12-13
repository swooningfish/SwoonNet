package com.xrmx.swoonnet.ui.tools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.net.DnsLookup
import com.xrmx.swoonnet.net.DnsRecord
import com.xrmx.swoonnet.net.DnsType
import com.xrmx.swoonnet.net.Finding
import com.xrmx.swoonnet.net.PingTool
import com.xrmx.swoonnet.net.PortScanner
import com.xrmx.swoonnet.net.Ports
import com.xrmx.swoonnet.net.RouterCheck
import com.xrmx.swoonnet.net.SpeedState
import com.xrmx.swoonnet.net.SpeedTest
import com.xrmx.swoonnet.net.WakeOnLan
import com.xrmx.swoonnet.ui.ContentPadding
import com.xrmx.swoonnet.ui.InfoRow
import com.xrmx.swoonnet.ui.Mono
import com.xrmx.swoonnet.ui.SectionCard
import com.xrmx.swoonnet.ui.Spacing
import com.xrmx.swoonnet.ui.SubScreen
import com.xrmx.swoonnet.ui.Tag
import com.xrmx.swoonnet.ui.color
import com.xrmx.swoonnet.ui.fmt
import com.xrmx.swoonnet.ui.formatTime
import com.xrmx.swoonnet.ui.openUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------------------------
// Shared bits
// ---------------------------------------------------------------------------------------------

@Composable
private fun HostField(value: String, onChange: (String) -> Unit, label: String = "Host or IP address", onGo: () -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { onGo() }),
    )
}

@Composable
private fun RunButton(running: Boolean, start: String, onStart: () -> Unit, onStop: () -> Unit, enabled: Boolean = true) {
    if (running) {
        Button(
            onClick = onStop, modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) {
            Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(8.dp)); Text("Stop")
        }
    } else {
        Button(onClick = onStart, enabled = enabled, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(start)
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Holds a tool screen's running job. [running] is real Compose state that flips back to false when
 * the job finishes, fails or is cancelled, so Start/Stop buttons always show the right label.
 */
internal class JobHolder {
    var running by mutableStateOf(false)
        private set
    var job: Job? = null
        set(v) {
            field?.cancel()
            field = v
            running = v?.isActive == true
            v?.invokeOnCompletion { if (field === v) running = false }
        }

    fun stop() { job?.cancel() }
}

@Composable
internal fun rememberJob(): JobHolder {
    val h = remember { JobHolder() }
    DisposableEffect(Unit) { onDispose { h.stop() } }
    return h
}

// ---------------------------------------------------------------------------------------------
// Ping
// ---------------------------------------------------------------------------------------------

private data class PingResult(val seq: Int, val ms: Double?, val note: String? = null)

private val PING_COUNTS = listOf(4 to "4", 10 to "10", 50 to "50", 0 to "Continuous")

private fun latencyColor(ms: Double?): Color = when {
    ms == null -> Color(0xFFD32F2F)
    ms < 50 -> Color(0xFF388E3C)
    ms < 150 -> Color(0xFFF9A825)
    else -> Color(0xFFE65100)
}

@Composable
fun PingScreen(vm: AppViewModel, initialHost: String) {
    val net by vm.net.collectAsState()
    var host by rememberSaveable { mutableStateOf(initialHost.ifBlank { net.gateway ?: "1.1.1.1" }) }
    var count by rememberSaveable { mutableStateOf(10) }
    val results = remember { mutableStateListOf<PingResult>() }
    val raw = remember { mutableStateListOf<String>() }
    var status by remember { mutableStateOf<String?>(null) }
    var showRaw by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val jh = rememberJob()
    val focus = LocalFocusManager.current

    fun start() {
        val target = host.trim()
        if (target.isEmpty()) return
        focus.clearFocus()
        results.clear(); raw.clear()
        status = "Pinging $target…"
        var lastSeq = 0
        var transmitted = -1
        jh.job = scope.launch {
            try {
                PingTool.ping(target, count).collect { line ->
                    raw += line
                    Regex("""^PING (\S+) \(([0-9.]+)\)""").find(line)?.let { m ->
                        status = if (m.groupValues[1] == m.groupValues[2]) "Pinging ${m.groupValues[2]}…" else "Pinging ${m.groupValues[1]} (${m.groupValues[2]})…"
                    }
                    Regex("""(\d+) packets transmitted""").find(line)?.let { transmitted = it.groupValues[1].toInt() }
                    val seq = Regex("""(?:icmp_seq|seq)=(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@collect
                    // ping prints nothing for lost packets, so a jump in sequence numbers means timeouts.
                    for (missing in (lastSeq + 1) until seq) results += PingResult(missing, null, "No reply")
                    val ms = PingTool.parseTime(line)
                    val note = when {
                        ms != null -> null
                        line.contains("unreachable", true) -> "Unreachable"
                        line.contains("exceeded", true) -> "TTL exceeded"
                        else -> "No reply"
                    }
                    if (seq > lastSeq) { results += PingResult(seq, ms, note); lastSeq = seq }
                }
                for (missing in (lastSeq + 1)..transmitted) results += PingResult(missing, null, "No reply")
                status = if (results.isEmpty()) "No response. Check the address." else "Finished"
            } catch (e: CancellationException) {
                status = "Stopped"
                throw e
            } catch (e: Exception) {
                status = when (e) {
                    is java.net.UnknownHostException -> "Couldn't find \"$target\". Check the spelling."
                    else -> "Error: ${e.message}"
                }
            }
        }
    }

    val replies = results.mapNotNull { it.ms }
    val sent = results.size
    val loss = if (sent > 0) 100.0 * (sent - replies.size) / sent else null
    val jitter = replies.zipWithNext { a, b -> kotlin.math.abs(a - b) }.takeIf { it.isNotEmpty() }?.average()

    SubScreen("Ping", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                OutlinedTextField(
                    value = host, onValueChange = { host = it }, label = { Text("Host or IP address") }, singleLine = true,
                    enabled = !jh.running, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { if (!jh.running) start() }),
                    trailingIcon = {
                        if (host.isNotEmpty() && !jh.running) IconButton(onClick = { host = "" }) { Icon(Icons.Filled.Close, "Clear") }
                    },
                )
            }
            item {
                val quick = listOfNotNull(net.gateway?.let { "Router" to it }, "Cloudflare" to "1.1.1.1", "Google DNS" to "8.8.8.8", "google.com" to "google.com")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    quick.forEach { (label, h) ->
                        AssistChip(onClick = { host = h }, enabled = !jh.running, label = { Text(label) })
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Pings", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 4.dp))
                    PING_COUNTS.forEach { (n, label) ->
                        FilterChip(count == n, { count = n }, label = { Text(label) }, enabled = !jh.running)
                    }
                }
            }
            item { RunButton(jh.running, "Start ping", ::start, jh::stop, enabled = host.isNotBlank()) }
            item {
                status?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (jh.running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (sent > 0) {
                item {
                    SectionCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            Stat("Replies", "${replies.size}/$sent")
                            Stat("Loss", fmt(loss, 0, "%"), color = if ((loss ?: 0.0) > 0) Color(0xFFD32F2F) else Color.Unspecified)
                            Stat("Avg", fmt(replies.takeIf { it.isNotEmpty() }?.average(), 1, "ms"))
                            Stat("Jitter", fmt(jitter, 1, "ms"))
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            Stat("Min", fmt(replies.minOrNull(), 1, "ms"))
                            Stat("Max", fmt(replies.maxOrNull(), 1, "ms"))
                        }
                        Spacer(Modifier.height(12.dp))
                        LatencyChart(results.takeLast(60))
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Replies", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Hide raw output" else "Show raw output") }
                    }
                }
            }
            if (showRaw) {
                items(raw.toList()) { Mono(it) }
            } else {
                items(results.reversed(), key = { it.seq }) { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(latencyColor(r.ms)))
                        Text("#${r.seq}", Modifier.padding(start = 10.dp).width(56.dp), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            r.ms?.let { fmt(it, 1, "ms") } ?: (r.note ?: "No reply"),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (r.ms == null) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (r.ms == null) Color(0xFFD32F2F) else Color.Unspecified,
                        )
                    }
                }
            }
        }
    }
}

/** Bar chart of recent pings; lost packets are full-height red bars. */
@Composable
private fun LatencyChart(results: List<PingResult>) {
    val max = (results.mapNotNull { it.ms }.maxOrNull() ?: 1.0).coerceAtLeast(10.0)
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column {
        Canvas(Modifier.fillMaxWidth().height(72.dp)) {
            val slots = 60
            val w = size.width / slots
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
            results.forEachIndexed { i, r ->
                val h = if (r.ms == null) size.height else (r.ms / max * size.height).toFloat().coerceAtLeast(2f)
                drawRect(
                    color = latencyColor(r.ms).copy(alpha = if (r.ms == null) 0.5f else 1f),
                    topLeft = Offset(i * w + w * 0.15f, size.height - h),
                    size = Size(w * 0.7f, h),
                )
            }
        }
        Text("Last ${results.size} pings · scale 0–${fmt(max, 0, "ms")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------------------------------------
// Traceroute
// ---------------------------------------------------------------------------------------------

@Composable
fun TracerouteScreen(initialHost: String, onBack: () -> Unit) {
    var host by rememberSaveable { mutableStateOf(initialHost.ifBlank { "google.com" }) }
    val hops = remember { mutableStateListOf<PingTool.Hop>() }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val jh = rememberJob()

    fun start() {
        hops.clear(); error = null
        jh.job = scope.launch {
            try {
                PingTool.traceroute(host.trim()).collect { hops += it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Traceroute failed"
            }
        }
    }

    SubScreen("Traceroute", onBack) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize(), verticalArrangement = Spacing) {
            HostField(host, { host = it }) { if (!jh.running) start() }
            RunButton(jh.running, "Trace route", ::start, jh::stop)
            if (jh.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.weight(1f)) {
                items(hops) { h ->
                    ListItem(
                        leadingContent = { Text("${h.ttl}", fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp)) },
                        headlineContent = { Text(h.host ?: h.ip ?: "* * *") },
                        supportingContent = { if (h.host != null && h.ip != null) Mono(h.ip) else if (h.ip == null) Text("No reply") },
                        trailingContent = { Text(h.rttMs?.let { fmt(it, 1, "ms") } ?: "") },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Port scanner
// ---------------------------------------------------------------------------------------------

@Composable
fun PortScanScreen(initialHost: String, onBack: () -> Unit) {
    var host by rememberSaveable { mutableStateOf(initialHost) }
    var mode by rememberSaveable { mutableStateOf(0) } // 0 common, 1 range
    var from by rememberSaveable { mutableStateOf("1") }
    var to by rememberSaveable { mutableStateOf("1024") }
    val open = remember { mutableStateListOf<Int>() }
    var progress by remember { mutableStateOf(0f) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val jh = rememberJob()
    val ctx = LocalContext.current

    fun start() {
        if (host.isBlank()) return
        val ports = if (mode == 0) Ports.COMMON.keys.toList() else {
            val a = from.toIntOrNull()?.coerceIn(1, 65535) ?: 1
            val b = to.toIntOrNull()?.coerceIn(1, 65535) ?: 1024
            (minOf(a, b)..maxOf(a, b)).toList()
        }
        open.clear(); progress = 0f; status = "Scanning ${ports.size} ports…"
        val started = System.currentTimeMillis()
        jh.job = scope.launch {
            try {
                PortScanner.scan(
                    host.trim(), ports,
                    onProgress = { d, t -> progress = d.toFloat() / t },
                    onOpen = { p -> scope.launch { open += p; open.sort() } },
                )
                status = "Finished in ${(System.currentTimeMillis() - started) / 1000.0}s · ${open.size} open"
            } catch (e: CancellationException) {
                status = "Stopped"; throw e
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            }
        }
    }

    SubScreen("Port scanner", onBack) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize(), verticalArrangement = Spacing) {
            HostField(host, { host = it }) { if (!jh.running) start() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(mode == 0, { mode = 0 }, label = { Text("Common (${Ports.COMMON.size})") })
                FilterChip(mode == 1, { mode = 1 }, label = { Text("Range") })
            }
            if (mode == 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(from, { from = it.filter(Char::isDigit).take(5) }, label = { Text("From") }, singleLine = true,
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(to, { to = it.filter(Char::isDigit).take(5) }, label = { Text("To") }, singleLine = true,
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
            RunButton(jh.running, "Scan ports", ::start, jh::stop)
            if (jh.running) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            LazyColumn(Modifier.weight(1f)) {
                items(open.toList(), key = { it }) { p ->
                    val web = p in Ports.WEB
                    ListItem(
                        modifier = if (web) Modifier.clickable { ctx.openUrl(Ports.webUrl(host.trim(), p)) } else Modifier,
                        headlineContent = { Text("$p  ·  ${Ports.name(p)}") },
                        supportingContent = { if (web) Text("Tap to open in browser") },
                        trailingContent = { Tag("OPEN", Color(0xFF388E3C)) },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// DNS lookup
// ---------------------------------------------------------------------------------------------

@Composable
fun DnsScreen(vm: AppViewModel, initialHost: String) {
    val net by vm.net.collectAsState()
    var name by rememberSaveable { mutableStateOf(initialHost.ifBlank { "example.com" }) }
    var type by rememberSaveable { mutableStateOf(DnsType.A) }
    val servers = remember(net.dns) { (net.dns.filter { !it.contains(':') } + listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")).distinct() }
    var server by rememberSaveable { mutableStateOf(servers.first()) }
    var results by remember { mutableStateOf<List<DnsRecord>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val jh = rememberJob()

    fun start() {
        if (name.isBlank()) return
        results = emptyList(); status = "Querying $server…"
        val t0 = System.currentTimeMillis()
        jh.job = scope.launch {
            try {
                results = DnsLookup.query(name, type, server)
                status = "${results.size} record(s) from $server in ${System.currentTimeMillis() - t0} ms"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.message ?: "Lookup failed"
            }
        }
    }

    SubScreen("DNS lookup", vm::back) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize(), verticalArrangement = Spacing) {
            HostField(name, { name = it }, "Domain name or IP (for PTR)") { if (!jh.running) start() }
            Text("Record type", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DnsLookup.TYPES.forEach { t -> FilterChip(type == t, { type = t }, label = { Text(DnsType.name(t)) }) }
            }
            Text("DNS server", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                servers.forEach { s -> FilterChip(server == s, { server = s }, label = { Text(s) }) }
            }
            RunButton(jh.running, "Look up", ::start, jh::stop)
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            LazyColumn(Modifier.weight(1f)) {
                items(results) { r ->
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Tag(DnsType.name(r.type))
                            Text("TTL ${r.ttl}s", style = MaterialTheme.typography.labelSmall)
                        }
                        Mono(r.data, Modifier.padding(top = 4.dp))
                        if (r.name.isNotEmpty()) Text(r.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Wake on LAN
// ---------------------------------------------------------------------------------------------

@Composable
fun WakeOnLanScreen(vm: AppViewModel, initialMac: String) {
    val net by vm.net.collectAsState()
    val devices by vm.devices.collectAsState()
    val offline by vm.offline.collectAsState()
    var mac by rememberSaveable { mutableStateOf(initialMac.uppercase()) }
    var bcast by rememberSaveable { mutableStateOf(net.subnet?.broadcastAddress ?: "255.255.255.255") }
    var port by rememberSaveable { mutableStateOf("9") }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val withMac = (devices + offline).filter { it.mac != null && !it.isSelf }.distinctBy { it.mac }

    SubScreen("Wake on LAN", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                OutlinedTextField(mac, { mac = it.uppercase() }, label = { Text("MAC address") }, singleLine = true,
                    placeholder = { Text("AA:BB:CC:DD:EE:FF") }, modifier = Modifier.fillMaxWidth(),
                    isError = mac.isNotBlank() && WakeOnLan.parseMac(mac) == null)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(bcast, { bcast = it }, label = { Text("Broadcast address") }, singleLine = true, modifier = Modifier.weight(2f))
                    OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
            item {
                Button(
                    onClick = {
                        scope.launch {
                            status = try {
                                WakeOnLan.send(mac, bcast.trim(), port.toIntOrNull() ?: 9)
                                "Magic packet sent to $mac"
                            } catch (e: Exception) {
                                "Error: ${e.message}"
                            }
                        }
                    },
                    enabled = WakeOnLan.parseMac(mac) != null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Send magic packet") }
            }
            item { status?.let { Text(it) } }
            item {
                Text(
                    "The target must support Wake on LAN and have it enabled in BIOS/UEFI and its network adapter settings.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (withMac.isNotEmpty()) {
                item { Text("Devices with a known MAC", style = MaterialTheme.typography.titleSmall) }
                items(withMac, key = { it.mac!! }) { d ->
                    ListItem(
                        modifier = Modifier.clickable { mac = d.mac!!.uppercase() },
                        headlineContent = { Text(d.displayName) },
                        supportingContent = { Mono("${d.mac!!.uppercase()} · ${d.ip}") },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Speed test
// ---------------------------------------------------------------------------------------------

@Composable
fun SpeedTestScreen(vm: AppViewModel) {
    val onBack = vm::back
    var state by remember { mutableStateOf(SpeedState()) }
    val scope = rememberCoroutineScope()
    val jh = rememberJob()

    fun start() {
        state = SpeedState(running = true, phase = "Starting")
        jh.job = scope.launch { SpeedTest.run().collect { state = it; if (it.phase == "Done") vm.saveSpeed(it) } }
    }

    SubScreen("Speed test", onBack) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Spacing, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))
            Box(contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val big = state.liveMbps ?: state.upMbps ?: state.downMbps
                    Text(fmt(big, 1), fontSize = 64.sp, fontWeight = FontWeight.Bold)
                    Text("Mbps", style = MaterialTheme.typography.titleMedium)
                    Text(state.phase, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (state.running) LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Stat("Download", fmt(state.downMbps, 1, "Mbps"))
                    Stat("Upload", fmt(state.upMbps, 1, "Mbps"))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Stat("Ping", fmt(state.pingMs, 0, "ms"))
                    Stat("Jitter", fmt(state.jitterMs, 1, "ms"))
                }
            }
            state.error?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
            RunButton(jh.running, if (state.phase == "Done") "Run again" else "Start test", ::start, {
                jh.stop(); state = state.copy(running = false, phase = "Stopped", liveMbps = null)
            })
            Text(
                "Uses Cloudflare's public speed test servers. A full test transfers roughly 100–500 MB on fast connections, so avoid running it on metered mobile data.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Router security check
// ---------------------------------------------------------------------------------------------

@Composable
fun RouterCheckScreen(vm: AppViewModel) {
    val net by vm.net.collectAsState()
    var findings by remember { mutableStateOf<List<Finding>>(emptyList()) }
    var step by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val jh = rememberJob()
    val gw = net.gateway

    fun start() {
        val g = gw ?: return
        findings = emptyList()
        jh.job = scope.launch {
            try {
                findings = RouterCheck.run(g, net.dns) { step = it }
                vm.saveRouterCheck(findings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                step = "Error: ${e.message}"; return@launch
            }
            step = null
        }
    }

    SubScreen("Router security check", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard {
                    InfoRow("Router", gw ?: "Not found")
                    InfoRow("Network", net.label)
                    Spacer(Modifier.height(8.dp))
                    RunButton(jh.running, "Check router", ::start, jh::stop, enabled = gw != null)
                    if (jh.running) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    step?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                }
            }
            items(findings) { f ->
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tag(f.severity.label.uppercase(), f.severity.color())
                        Text(f.title, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(f.detail, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (findings.isNotEmpty()) item {
                Text(
                    "This check only looks at what the router exposes on your local network. It does not try to log in.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Scan history
// ---------------------------------------------------------------------------------------------

@Composable
fun HistoryScreen(vm: AppViewModel) {
    val history = remember { vm.store.history() }
    SubScreen("Scan history", vm::back) { pad ->
        if (history.isEmpty()) {
            Text("No scans yet.", Modifier.padding(pad).padding(16.dp))
        } else {
            LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(history) { r ->
                    ListItem(
                        headlineContent = { Text(r.label) },
                        supportingContent = { Text("${formatTime(r.time)} · ${"%.1f".format(r.durationMs / 1000.0)} s") },
                        trailingContent = {
                            Column(horizontalAlignment = Alignment.End) {
                                Text("${r.online} devices", fontWeight = FontWeight.SemiBold)
                                if (r.newDevices > 0) Text("+${r.newDevices} new", color = Color(0xFFE65100), style = MaterialTheme.typography.labelSmall)
                            }
                        },
                        modifier = Modifier.clickable { vm.back(); vm.tab = com.xrmx.swoonnet.Tab.DEVICES },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
