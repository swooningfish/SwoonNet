package com.xrmx.swoonnet.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address

data class NetInfo(
    val connected: Boolean = false,
    val transport: String = "Not connected",
    val isLocalNetwork: Boolean = false,
    val ssid: String? = null,
    val bssid: String? = null,
    val localIp: String? = null,
    val prefix: Int = 24,
    val gateway: String? = null,
    val dns: List<String> = emptyList(),
    val iface: String? = null,
    val linkSpeedMbps: Int? = null,
    val frequencyMhz: Int? = null,
    val rssi: Int? = null,
    val wifiStandard: String? = null,
) {
    val subnet: Subnet? get() = localIp?.let { Subnet(it, prefix) }

    /** Stable id for "this network" that does not need location permission. */
    val networkId: String get() = "${subnet?.cidr ?: "none"}@${gateway ?: "-"}"

    val label: String get() = ssid ?: subnet?.cidr ?: transport

    val band: String?
        get() = frequencyMhz?.let {
            when {
                it in 2400..2500 -> "2.4 GHz"
                it in 4900..5900 -> "5 GHz"
                it in 5925..7125 -> "6 GHz"
                else -> "$it MHz"
            }
        }
}

object NetInfoProvider {

    fun read(ctx: Context): NetInfo {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return NetInfo()
        // Prefer a Wi-Fi/Ethernet network even when a VPN is the default route.
        @Suppress("DEPRECATION")
        val candidates: List<Network> = listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()
        val net = candidates.firstOrNull { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        } ?: cm.activeNetwork ?: return NetInfo()

        val caps = cm.getNetworkCapabilities(net)
        val lp = cm.getLinkProperties(net)
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val transport = when {
            isWifi -> "Wi-Fi"
            isEth -> "Ethernet"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile data"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "VPN"
            else -> "Other"
        }
        val v4 = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        val gateway = lp?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address && !it.gateway!!.isAnyLocalAddress }
            ?.gateway?.hostAddress
        val dns = lp?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()

        var info = NetInfo(
            connected = true,
            transport = transport,
            isLocalNetwork = (isWifi || isEth) && v4 != null,
            localIp = v4?.address?.hostAddress,
            prefix = v4?.prefixLength ?: 24,
            gateway = gateway,
            dns = dns,
            iface = lp?.interfaceName,
        )

        if (isWifi) {
            val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val wi = wm?.connectionInfo
            if (wi != null) {
                val ssid = wi.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
                val bssid = wi.bssid?.takeIf { it != "02:00:00:00:00:00" }
                val standard = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    when (wi.wifiStandard) {
                        1 -> "802.11a/b/g"
                        4 -> "Wi-Fi 4 (802.11n)"
                        5 -> "Wi-Fi 5 (802.11ac)"
                        6 -> "Wi-Fi 6 (802.11ax)"
                        7 -> "802.11ad"
                        8 -> "Wi-Fi 7 (802.11be)"
                        else -> null
                    }
                } else null
                info = info.copy(
                    ssid = ssid,
                    bssid = bssid,
                    linkSpeedMbps = wi.linkSpeed.takeIf { it > 0 },
                    frequencyMhz = wi.frequency.takeIf { it > 0 },
                    rssi = wi.rssi.takeIf { it in -126..0 },
                    wifiStandard = standard,
                )
            }
        }
        return info
    }
}
