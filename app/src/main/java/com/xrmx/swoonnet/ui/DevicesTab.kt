package com.xrmx.swoonnet.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.Screen
import com.xrmx.swoonnet.model.Device

@Composable
fun DevicesTab(vm: AppViewModel, modifier: Modifier) {
    val net by vm.net.collectAsState()
    val devices by vm.devices.collectAsState()
    val offline by vm.offline.collectAsState()
    val progress by vm.progress.collectAsState()
    val scanned by vm.scanned.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }

    fun matches(d: Device): Boolean {
        if (query.isBlank()) return true
        val q = query.trim().lowercase()
        return listOfNotNull(d.displayName, d.ip, d.mac, d.vendor, d.hostname, d.type.label)
            .any { it.lowercase().contains(q) }
    }

    val online = devices.filter(::matches)
    val off = offline.filter(::matches)

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionCard {
                    Text(net.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (net.isLocalNetwork) "${net.transport} · ${net.subnet?.cidr} · gateway ${net.gateway ?: "—"}"
                        else "Not on a local network",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val newCount = devices.count { it.isNew }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tag("${devices.size} online")
                        if (scanned && offline.isNotEmpty()) Tag("${offline.size} offline", MaterialTheme.colorScheme.outline)
                        if (newCount > 0) Tag("$newCount new", Color(0xFFE65100))
                    }
                    progress?.let { p ->
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(4.dp))
                        Text(p.phase, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (devices.isNotEmpty() || offline.isNotEmpty()) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("Search name, IP, MAC, vendor") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear") }
                        },
                    )
                }
            }
        }

        if (!net.isLocalNetwork) {
            item { EmptyState(Icons.Filled.WifiOff, "Connect to Wi-Fi to discover the devices on your network.") }
        } else if (devices.isEmpty() && progress == null && offline.isEmpty()) {
            item { EmptyState(Icons.Filled.Search, "Tap Scan to find every device on ${net.label}.") }
        }

        items(online, key = { "on-" + it.key + it.ip }) { d ->
            DeviceRow(d) { vm.open(Screen.DeviceDetail(d.key)) }
        }

        if (off.isNotEmpty()) {
            item {
                Text(
                    if (scanned) "Offline (${off.size})" else "Previously seen (${off.size})",
                    Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
            }
            items(off, key = { "off-" + it.key }) { d ->
                DeviceRow(d) { vm.open(Screen.DeviceDetail(d.key)) }
            }
        }
    }
}

@Composable
fun DeviceRow(d: Device, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { TypeIcon(d.type, d.online) },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    d.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                    color = if (d.online) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (d.isNew) Tag("NEW", Color(0xFFE65100))
                if (d.isSelf) Tag("YOU")
            }
        },
        supportingContent = {
            val sub = buildList {
                if (!d.unnamed) add(d.ip)
                add(d.vendor ?: d.type.label)
                if (!d.online && d.lastSeen > 0) add("seen ${formatTime(d.lastSeen)}")
            }.joinToString(" · ")
            Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = {
            d.latencyMs?.takeIf { d.online && !d.isSelf }?.let {
                Text("$it ms", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
fun EmptyState(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.padding(8.dp), tint = MaterialTheme.colorScheme.outline)
            Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
