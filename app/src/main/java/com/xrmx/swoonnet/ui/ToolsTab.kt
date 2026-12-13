package com.xrmx.swoonnet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.Screen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class Tool(val title: String, val subtitle: String, val icon: ImageVector, val screen: Screen)

private val SECTIONS = listOf(
    "Your network" to listOf(
        Tool("Network recap", "Devices, speed, security and alerts at a glance", Icons.Filled.Summarize, Screen.Recap),
        Tool("Saved networks", "Every network you've scanned and its devices", Icons.Filled.Wifi, Screen.Networks),
        Tool("All known devices", "Every MAC address seen, with IP and name history", Icons.Filled.Devices, Screen.AllDevices),
        Tool("Alerts", "Background checks for new and offline devices", Icons.Filled.Notifications, Screen.Alerts),
        Tool("Scan history", "Past scans and device counts", Icons.Filled.History, Screen.History),
    ),
    "Security" to listOf(
        Tool("Device security scan", "Old SSH/web server versions, risky services, SMBv1", Icons.Filled.Shield, Screen.SecurityScan()),
        Tool("Router security check", "Risky open services on your router", Icons.Filled.Security, Screen.RouterCheck),
        Tool("Find cameras", "Look for IP cameras and video recorders", Icons.Filled.Videocam, Screen.Cameras),
    ),
    "Troubleshooting" to listOf(
        Tool("Internet speed test", "Download, upload, latency and jitter", Icons.Filled.Speed, Screen.SpeedTest),
        Tool("Ping", "Check if a host responds and how fast", Icons.Filled.NetworkCheck, Screen.Ping()),
        Tool("Traceroute", "See every hop to a host", Icons.Filled.Timeline, Screen.Traceroute()),
        Tool("Port scanner", "Find open services on any device", Icons.Filled.Search, Screen.PortScan()),
        Tool("DNS lookup", "A, AAAA, MX, TXT, NS and more", Icons.Filled.Dns, Screen.DnsLookup()),
        Tool("Wake on LAN", "Turn on a computer over the network", Icons.Filled.Power, Screen.WakeOnLan()),
    ),
)

@Composable
fun ToolsTab(vm: AppViewModel, modifier: Modifier) {
    val vendorCount by vm.vendorCount.collectAsState()
    val updating by vm.vendorUpdating.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importList) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(vm::exportList) }

    LazyColumn(modifier.fillMaxSize()) {
        SECTIONS.forEach { (title, tools) ->
            item { Header(title) }
            items(tools) { t ->
                ListItem(
                    modifier = Modifier.clickable { vm.open(t.screen) },
                    leadingContent = { Icon(t.icon, null) },
                    headlineContent = { Text(t.title) },
                    supportingContent = { Text(t.subtitle) },
                )
            }
        }
        item { Header("Device list") }
        item {
            ListItem(
                modifier = Modifier.clickable { importer.launch(arrayOf("text/*", "text/csv", "text/comma-separated-values", "application/csv", "*/*")) },
                leadingContent = { Icon(Icons.Filled.FileUpload, null) },
                headlineContent = { Text("Import device names (CSV)") },
                supportingContent = { Text("Columns: mac, name, notes. Names apply on every network") },
            )
        }
        item {
            ListItem(
                modifier = Modifier.clickable {
                    exporter.launch("swoonnet-devices-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".csv")
                },
                leadingContent = { Icon(Icons.Filled.FileDownload, null) },
                headlineContent = { Text("Export device list (CSV)") },
                supportingContent = { Text("All devices with MAC, names, IP history and networks") },
            )
        }
        item {
            ListItem(
                modifier = Modifier.clickable(enabled = !updating) { vm.updateVendors() },
                leadingContent = { Icon(Icons.Filled.CloudDownload, null) },
                headlineContent = { Text("Update vendor database") },
                supportingContent = {
                    Text(if (vendorCount > 0) "$vendorCount manufacturers (identifies devices from their MAC)" else "Not downloaded yet")
                },
                trailingContent = { if (updating) CircularProgressIndicator() },
            )
        }
        item {
            ListItem(
                modifier = Modifier.clickable { confirmClear = true },
                leadingContent = { Icon(Icons.Filled.DeleteSweep, null) },
                headlineContent = { Text("Clear all saved data") },
                supportingContent = { Text("Forget all networks, devices, names and history") },
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all saved data?") },
            text = { Text("All saved networks, devices, names, imported labels and scan history will be deleted. Export your device list first if you want a copy. This can't be undone.") },
            confirmButton = { TextButton(onClick = { vm.clearHistory(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    )
}
