package com.xrmx.swoonnet

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xrmx.swoonnet.ui.AllDevicesScreen
import com.xrmx.swoonnet.ui.DeviceDetailScreen
import com.xrmx.swoonnet.ui.MacDetailScreen
import com.xrmx.swoonnet.ui.NetworkDevicesScreen
import com.xrmx.swoonnet.ui.NetworksScreen
import com.xrmx.swoonnet.ui.tools.ActiveTestScreen
import com.xrmx.swoonnet.ui.tools.ActivityLogScreen
import com.xrmx.swoonnet.ui.tools.AlertsScreen
import com.xrmx.swoonnet.ui.tools.CamerasScreen
import com.xrmx.swoonnet.ui.tools.RecapScreen
import com.xrmx.swoonnet.ui.tools.SecurityScanScreen
import com.xrmx.swoonnet.ui.DevicesTab
import com.xrmx.swoonnet.ui.SwoonNetTheme
import com.xrmx.swoonnet.ui.NetworkTab
import com.xrmx.swoonnet.ui.ToolsTab
import com.xrmx.swoonnet.ui.tools.DnsScreen
import com.xrmx.swoonnet.ui.tools.HistoryScreen
import com.xrmx.swoonnet.ui.tools.PingScreen
import com.xrmx.swoonnet.ui.tools.PortScanScreen
import com.xrmx.swoonnet.ui.tools.RouterCheckScreen
import com.xrmx.swoonnet.ui.tools.SpeedTestScreen
import com.xrmx.swoonnet.ui.tools.TracerouteScreen
import com.xrmx.swoonnet.ui.tools.WakeOnLanScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SwoonNetTheme {
                val vm: AppViewModel = viewModel()
                AppRoot(vm)
            }
        }
    }
}

@Composable
fun AppRoot(vm: AppViewModel) {
    BackHandler(enabled = vm.nav.size > 1) { vm.back() }
    when (val s = vm.nav.last()) {
        Screen.Home -> HomeScreen(vm)
        is Screen.DeviceDetail -> DeviceDetailScreen(vm, s.key, s.network)
        is Screen.Ping -> PingScreen(vm, s.host)
        is Screen.Traceroute -> TracerouteScreen(s.host, vm::back)
        is Screen.PortScan -> PortScanScreen(s.host, vm::back)
        is Screen.DnsLookup -> DnsScreen(vm, s.host)
        is Screen.WakeOnLan -> WakeOnLanScreen(vm, s.mac)
        Screen.SpeedTest -> SpeedTestScreen(vm)
        is Screen.SecurityScan -> SecurityScanScreen(vm, s.host)
        is Screen.ActiveTest -> ActiveTestScreen(vm, s.host)
        Screen.ActivityLog -> ActivityLogScreen(vm)
        Screen.Networks -> NetworksScreen(vm)
        is Screen.NetworkDevices -> NetworkDevicesScreen(vm, s.id)
        Screen.AllDevices -> AllDevicesScreen(vm)
        is Screen.MacDetail -> MacDetailScreen(vm, s.mac)
        Screen.Alerts -> AlertsScreen(vm)
        Screen.Recap -> RecapScreen(vm)
        Screen.Cameras -> CamerasScreen(vm)
        Screen.RouterCheck -> RouterCheckScreen(vm)
        Screen.History -> HistoryScreen(vm)
    }
}

@Composable
fun HomeScreen(vm: AppViewModel) {
    val progress by vm.progress.collectAsState()
    val message by vm.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.messageShown() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (vm.tab) {
                            Tab.DEVICES -> "SwoonNet"
                            Tab.TOOLS -> "Tools"
                            Tab.NETWORK -> "Network"
                        },
                    )
                },
                actions = {
                    IconButton(onClick = {
                        vm.refreshNet()
                        if (vm.tab == Tab.NETWORK) vm.loadPublicInfo()
                    }) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = vm.tab == Tab.DEVICES, onClick = { vm.tab = Tab.DEVICES },
                    icon = { Icon(Icons.Filled.Devices, null) }, label = { Text("Devices") },
                )
                NavigationBarItem(
                    selected = vm.tab == Tab.TOOLS, onClick = { vm.tab = Tab.TOOLS },
                    icon = { Icon(Icons.Filled.Build, null) }, label = { Text("Tools") },
                )
                NavigationBarItem(
                    selected = vm.tab == Tab.NETWORK, onClick = { vm.tab = Tab.NETWORK },
                    icon = { Icon(Icons.Filled.Wifi, null) }, label = { Text("Network") },
                )
            }
        },
        floatingActionButton = {
            if (vm.tab == Tab.DEVICES) {
                val running = progress != null
                ExtendedFloatingActionButton(
                    onClick = { if (running) vm.stopScan() else vm.startScan() },
                    icon = { Icon(if (running) Icons.Filled.Stop else Icons.Filled.Radar, null) },
                    text = { Text(if (running) "Stop" else "Scan") },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        val m = Modifier.padding(pad)
        when (vm.tab) {
            Tab.DEVICES -> DevicesTab(vm, m)
            Tab.TOOLS -> ToolsTab(vm, m)
            Tab.NETWORK -> NetworkTab(vm, m)
        }
    }
}
