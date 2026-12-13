package com.xrmx.swoonnet.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.net.Ip

@Composable
fun NetworkTab(vm: AppViewModel, modifier: Modifier) {
    val net by vm.net.collectAsState()
    val pub by vm.publicInfo.collectAsState()
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refreshNet() }
    val hasLocation = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    LaunchedEffect(net.networkId) { if (net.connected && pub == null) vm.loadPublicInfo() }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Spacing,
    ) {
        SectionCard("Connection") {
            InfoRow("Type", net.transport)
            InfoRow("Network name", net.ssid ?: if (net.transport == "Wi-Fi") "Hidden (needs location permission)" else null)
            InfoRow("BSSID", net.bssid?.uppercase(), mono = true)
            InfoRow("Signal", net.rssi?.let { "$it dBm (${signalLabel(it)})" })
            InfoRow("Link speed", net.linkSpeedMbps?.let { "$it Mbps" })
            InfoRow("Band", net.band?.let { b -> net.frequencyMhz?.let { "$b ($it MHz)" } ?: b })
            InfoRow("Standard", net.wifiStandard)
            if (net.transport == "Wi-Fi" && (net.ssid == null || !hasLocation)) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Android only reveals the Wi-Fi name when the app has location permission. It is not used for anything else.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text("Allow to show Wi-Fi name") }
            }
        }

        SectionCard("IP configuration") {
            InfoRow("Local IP", net.localIp, mono = true)
            InfoRow("Subnet", net.subnet?.cidr, mono = true)
            InfoRow("Subnet mask", if (net.localIp != null) Ip.maskString(net.prefix) else null, mono = true)
            InfoRow("Broadcast", net.subnet?.broadcastAddress, mono = true)
            InfoRow("Gateway", net.gateway, mono = true)
            InfoRow("DNS servers", net.dns.joinToString("\n").ifBlank { null }, mono = true)
            InfoRow("Interface", net.iface)
            InfoRow("Hosts in subnet", net.subnet?.hostCount?.toString())
        }

        SectionCard("Internet") {
            if (pub == null) {
                Text("Public IP and provider not loaded.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val p = pub!!
                InfoRow("Public IP", p.ip, mono = true)
                InfoRow("Provider (ISP)", p.isp)
                InfoRow("ASN", p.asn)
                InfoRow("Location", listOfNotNull(p.city, p.region, p.country).joinToString(", ").ifBlank { null })
                InfoRow("Nearest edge", p.colo)
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { vm.loadPublicInfo() }) { Text(if (pub == null) "Look up public IP" else "Refresh") }
        }
    }
}

private fun signalLabel(rssi: Int) = when {
    rssi >= -55 -> "excellent"
    rssi >= -67 -> "good"
    rssi >= -75 -> "fair"
    else -> "weak"
}
