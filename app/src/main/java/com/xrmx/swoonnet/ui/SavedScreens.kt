package com.xrmx.swoonnet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.Screen
import com.xrmx.swoonnet.model.DeviceType

// ---------------------------------------------------------------------------------------------
// Saved networks
// ---------------------------------------------------------------------------------------------

@Composable
fun NetworksScreen(vm: AppViewModel) {
    val version by vm.storeVersion.collectAsState()
    val current by vm.networkId.collectAsState()
    val nets = remember(version) { vm.store.networks() }
    SubScreen("Saved networks", vm::back) { pad ->
        if (nets.isEmpty()) {
            EmptyState(Icons.Filled.Wifi, "No networks saved yet. Scan a network and it will appear here.")
            return@SubScreen
        }
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            items(nets, key = { it.first.id }) { (n, count) ->
                ListItem(
                    modifier = Modifier.clickable { vm.open(Screen.NetworkDevices(n.id)) },
                    leadingContent = { Icon(Icons.Filled.Wifi, null) },
                    headlineContent = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(n.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (n.id == current) Tag("CONNECTED", Color(0xFF388E3C))
                        }
                    },
                    supportingContent = {
                        Text(listOfNotNull(n.cidr, n.gateway?.let { "gw $it" }, "last seen ${formatTime(n.lastSeen)}").joinToString(" · "))
                    },
                    trailingContent = { Text("$count devices", style = MaterialTheme.typography.labelMedium) },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun NetworkDevicesScreen(vm: AppViewModel, id: String) {
    val version by vm.storeVersion.collectAsState()
    val current by vm.networkId.collectAsState()
    val liveDevices by vm.devices.collectAsState()
    val liveOffline by vm.offline.collectAsState()
    val net = remember(version) { vm.store.network(id) }
    val isCurrent = id == current
    val devices = remember(version, liveDevices, liveOffline, isCurrent) {
        if (isCurrent) liveDevices + liveOffline else vm.storedDevices(id).sortedByDescending { it.lastSeen }
    }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    SubScreen(net?.label ?: "Network", vm::back, actions = {
        IconButton(onClick = { renaming = true }) { Icon(Icons.Filled.Edit, "Rename network") }
        IconButton(onClick = { deleting = true }) { Icon(Icons.Filled.Delete, "Delete network") }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.padding(16.dp)) {
                    SectionCard {
                        InfoRow("Wi-Fi name", net?.ssid ?: "Unknown")
                        InfoRow("Subnet", net?.cidr, mono = true)
                        InfoRow("Gateway", net?.gateway, mono = true)
                        InfoRow("First seen", net?.firstSeen?.let(::formatTime))
                        InfoRow("Last seen", net?.lastSeen?.let(::formatTime))
                        InfoRow("Devices", devices.size.toString())
                        if (!isCurrent) {
                            Spacer(Modifier.height(4.dp))
                            Text("You're not connected to this network, so devices show their last known details.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            items(devices, key = { it.key + it.ip + it.online }) { d ->
                DeviceRow(d) { vm.open(Screen.DeviceDetail(d.key, if (isCurrent) null else id)) }
            }
        }
    }

    if (renaming) {
        var name by remember { mutableStateOf(net?.customName ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename network") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true,
                    placeholder = { Text(net?.ssid ?: net?.cidr ?: "") }, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = { TextButton(onClick = { vm.renameNetwork(id, name); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete this network?") },
            text = { Text("Its ${devices.size} saved devices, their names and its scan history will be deleted. Names saved by MAC address are kept. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = false; vm.deleteNetwork(id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// All devices by MAC
// ---------------------------------------------------------------------------------------------

@Composable
fun AllDevicesScreen(vm: AppViewModel) {
    val version by vm.storeVersion.collectAsState()
    val all = remember(version) { vm.store.allMacs() }
    val netNames = remember(version) { vm.store.networks().associate { it.first.id to it.first.label } }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = all.filter { k ->
        query.isBlank() || listOfNotNull(k.name, k.mac, k.vendor, k.latest?.ip).any { it.contains(query.trim(), ignoreCase = true) }
    }

    SubScreen("All known devices", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Every MAC address seen on any network, plus names you've imported. Devices whose MAC Android couldn't read are only listed under their network.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("Search name, MAC, vendor, IP") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear") } },
                    )
                    Text("${shown.size} device${if (shown.size == 1) "" else "s"}", style = MaterialTheme.typography.labelMedium)
                }
            }
            if (all.isEmpty()) item { EmptyState(Icons.Filled.Search, "No MAC addresses recorded yet.") }
            items(shown, key = { it.mac }) { k ->
                val nets = k.sightings.map { netNames[it.network] ?: it.network }.distinct()
                ListItem(
                    modifier = Modifier.clickable { vm.open(Screen.MacDetail(k.mac)) },
                    leadingContent = { TypeIcon(k.type ?: DeviceType.UNKNOWN, online = k.sightings.isNotEmpty()) },
                    headlineContent = { Text(k.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Mono(listOfNotNull(k.mac.uppercase(), k.vendor).joinToString(" · "))
                            Text(
                                if (nets.isEmpty()) "Imported, not seen yet" else nets.joinToString(", "),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                    trailingContent = { if (k.lastSeen > 0) Text(formatTime(k.lastSeen), style = MaterialTheme.typography.labelSmall) },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun MacDetailScreen(vm: AppViewModel, mac: String) {
    val version by vm.storeVersion.collectAsState()
    val k = remember(version) { vm.store.macInfo(mac) }
    val netNames = remember(version) { vm.store.networks().associate { it.first.id to it.first.label } }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    if (k == null) {
        SubScreen("Device", vm::back) { pad -> Text("Nothing saved for this MAC address.", Modifier.padding(pad).padding(16.dp)) }
        return
    }
    val randomized = ((k.mac.take(2).toIntOrNull(16) ?: 0) and 0x02) != 0

    SubScreen(k.name, vm::back, actions = {
        IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, "Rename") }
        IconButton(onClick = { deleting = true }) { Icon(Icons.Filled.Delete, "Delete") }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TypeIcon(k.type ?: DeviceType.UNKNOWN, size = 56)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(k.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Mono(k.mac.uppercase())
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    InfoRow("Vendor", k.vendor ?: if (randomized) "Private (randomized) MAC" else null)
                    InfoRow("Name label", k.label?.name)
                    InfoRow("Notes", k.label?.notes ?: k.sightings.firstNotNullOfOrNull { it.notes })
                    InfoRow("First seen", formatTime(k.firstSeen))
                    InfoRow("Last seen", formatTime(k.lastSeen))
                    InfoRow("Networks", k.sightings.size.toString())
                    InfoRow("All IPs used", k.sightings.flatMap { it.ipHistory }.distinct().joinToString("\n").ifBlank { null }, mono = true)
                    InfoRow("Names seen", k.sightings.flatMap { it.nameHistory }.distinct().joinToString("\n").ifBlank { null })
                }
            }
            if (k.sightings.isEmpty()) item {
                Text("This MAC address came from an imported list and hasn't been seen on a scan yet. Its name will be used as soon as it is.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            items(k.sightings.sortedByDescending { it.lastSeen }) { s ->
                SectionCard(netNames[s.network] ?: s.network, Modifier.clickable { vm.open(Screen.DeviceDetail(s.key, s.network)) }) {
                    InfoRow("Last IP", s.ip, mono = true)
                    InfoRow("IP history", s.ipHistory.joinToString("\n"), mono = true)
                    InfoRow("Name", s.customName ?: s.name)
                    InfoRow("First seen", formatTime(s.firstSeen))
                    InfoRow("Last seen", formatTime(s.lastSeen))
                }
            }
        }
    }

    if (editing) {
        var name by remember { mutableStateOf(k.label?.name ?: "") }
        var notes by remember { mutableStateOf(k.label?.notes ?: "") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Name this device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The name is used on every network this MAC address appears on.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { vm.setMacLabel(k.mac, name, notes); editing = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete this device everywhere?") },
            text = { Text("Removes its name label and its saved entries on all ${k.sightings.size} networks. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = false; vm.removeMac(k.mac) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}
