package com.xrmx.swoonnet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Switch
import androidx.compose.foundation.clickable
import com.xrmx.swoonnet.data.AlertSettings
import com.xrmx.swoonnet.net.Severity
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.Screen
import com.xrmx.swoonnet.net.Ports

@Composable
fun DeviceDetailScreen(vm: AppViewModel, key: String, network: String? = null) {
    // Re-read on every list change so renames show immediately.
    val devices by vm.devices.collectAsState()
    val offline by vm.offline.collectAsState()
    val version by vm.storeVersion.collectAsState()
    val alerts by vm.alerts.collectAsState()
    val security by vm.security.collectAsState()
    val currentNet by vm.networkId.collectAsState()
    val d = remember(devices, offline, key, version) { vm.findDevice(key, network) }
    val otherNetwork = network != null && network != currentNet
    val known = remember(version, key, network) { vm.store.get(network ?: currentNet, key) }
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf(false) }

    if (d == null) {
        SubScreen("Device", vm::back) { pad ->
            Text("This device is no longer in the list.", Modifier.padding(pad).padding(16.dp))
        }
        return
    }

    SubScreen(d.displayName, vm::back, actions = {
        IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, "Rename") }
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Spacing,
        ) {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TypeIcon(d.type, d.online, size = 56)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.displayName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(d.type.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                            if (d.online) Tag("ONLINE", Color(0xFF388E3C)) else Tag("OFFLINE", MaterialTheme.colorScheme.outline)
                            if (d.isNew) Tag("NEW", Color(0xFFE65100))
                            if (d.isGateway) Tag("GATEWAY")
                            if (d.isSelf) Tag("THIS DEVICE")
                        }
                    }
                }
            }

            SectionCard("Actions") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!otherNetwork) {
                        Action("Security scan", Icons.Filled.Security) { vm.open(Screen.SecurityScan(d.ip)) }
                        Action("Active test", Icons.Filled.Key) { vm.open(Screen.ActiveTest(d.ip)) }
                        Action("Ping", Icons.Filled.NetworkCheck) { vm.open(Screen.Ping(d.ip)) }
                        Action("Traceroute", Icons.Filled.Timeline) { vm.open(Screen.Traceroute(d.ip)) }
                        Action("Scan ports", Icons.Filled.Search) { vm.open(Screen.PortScan(d.ip)) }
                    }
                    if (d.mac != null && !d.isSelf && !otherNetwork) Action("Wake on LAN", Icons.Filled.Power) { vm.open(Screen.WakeOnLan(d.mac)) }
                    d.openPorts.filter { it in Ports.WEB }.sorted().take(3).forEach { port ->
                        Action("Open :$port", Icons.Filled.OpenInBrowser) { ctx.openUrl(Ports.webUrl(d.ip, port)) }
                    }
                    Action("Copy IP", Icons.Filled.ContentCopy) { ctx.copyText("IP address", d.ip) }
                    d.mac?.let { m -> Action("History by MAC", Icons.Filled.History) { vm.open(Screen.MacDetail(m)) } }
                    if (!d.online) Action("Forget", Icons.Filled.Delete) { vm.forget(d, network) }
                }
            }

            if (!d.isSelf) SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Alert when offline / back online", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (alerts.enabled) "Checked every ${AlertSettings.intervalLabel(alerts.intervalMinutes)}" else "Background alerts are off (Tools → Alerts)",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = vm.isWatched(d, network), onCheckedChange = { vm.setWatched(d, network, it) })
                }
            }

            security[d.ip]?.takeIf { !otherNetwork }?.let { r ->
                SectionCard("Security scan", Modifier.clickable { vm.open(Screen.SecurityScan(d.ip)) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Tag(r.worst.label.uppercase(), r.worst.color())
                        Text("${r.findings.count { it.severity <= Severity.MEDIUM }} issue(s) · tap for details")
                    }
                }
            }

            SectionCard("Details") {
                InfoRow("IP address", d.ip, mono = true)
                InfoRow(
                    "MAC address",
                    d.mac?.uppercase()?.let { if (d.macRandomized) "$it (private / randomized)" else it }
                        ?: if (d.isSelf) "Hidden by Android" else "Not available",
                    mono = true,
                )
                InfoRow("Vendor", d.vendor)
                InfoRow("Hostname", d.hostname)
                InfoRow("Bonjour name", d.mdnsName)
                InfoRow("Model", d.upnpModel ?: d.mdnsModel)
                InfoRow("NetBIOS name", d.netbiosName)
                InfoRow("Workgroup", d.netbiosGroup)
                InfoRow("UPnP name", d.upnpName)
                InfoRow("Manufacturer", d.upnpManufacturer)
                InfoRow("UPnP type", d.upnpType)
                InfoRow("Web page", d.webTitle)
                InfoRow("Web server", d.httpServer)
                InfoRow("Services", d.services.sorted().joinToString(", ").ifBlank { null })
                InfoRow(
                    "Open ports",
                    d.openPorts.sorted().joinToString("\n") { "$it  ${Ports.name(it)}" }.ifBlank { null },
                )
                InfoRow("Response time", d.latencyMs?.takeIf { !d.isSelf }?.let { "$it ms" })
                InfoRow("IP history", known?.ipHistory?.takeIf { it.size > 1 }?.joinToString("\n"), mono = true)
                InfoRow("Names seen", known?.nameHistory?.takeIf { it.size > 1 }?.joinToString("\n"))
                InfoRow("First seen", formatTime(d.firstSeen))
                InfoRow("Last seen", formatTime(d.lastSeen))
                InfoRow("Notes", d.notes)
            }
            if (d.online && d.openPorts.isNotEmpty()) {
                Text(
                    "Open ports listed here come from the quick discovery probe. Use “Scan ports” for a full scan.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (editing) {
        var name by remember { mutableStateOf(d.customName ?: "") }
        var notes by remember { mutableStateOf(d.notes ?: "") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Rename device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        name, { name = it }, label = { Text("Name") },
                        placeholder = { Text(d.discoveredName ?: d.ip) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { vm.rename(d, name, notes, network); editing = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Action(label: String, icon: ImageVector, onClick: () -> Unit) {
    AssistChip(onClick = onClick, label = { Text(label) }, leadingIcon = { Icon(icon, null) })
}
