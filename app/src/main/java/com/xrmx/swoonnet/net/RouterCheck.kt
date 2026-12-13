package com.xrmx.swoonnet.net

enum class Severity(val label: String) { HIGH("High risk"), MEDIUM("Medium risk"), LOW("Low risk"), INFO("Info"), OK("OK") }

data class Finding(val severity: Severity, val title: String, val detail: String, val cves: List<Cve> = emptyList())

/** Checks the router (gateway) for services that are commonly risky when left open. Read-only: no logins attempted. */
object RouterCheck {
    private val PORTS = listOf(21, 22, 23, 53, 80, 139, 443, 445, 1900, 2869, 5000, 7547, 8080, 8291, 8443, 49152)

    suspend fun run(gateway: String, dns: List<String>, onStep: (String) -> Unit): List<Finding> {
        val out = ArrayList<Finding>()
        onStep("Scanning router ports")
        val open = PortScanner.scan(gateway, PORTS, timeoutMs = 1200).toSet()

        if (23 in open) out += Finding(Severity.HIGH, "Telnet is enabled",
            "Port 23 is open. Telnet sends passwords in clear text and is a frequent target of IoT botnets. Disable it in the router settings.")
        if (21 in open) out += Finding(Severity.MEDIUM, "FTP server is running",
            "Port 21 is open. FTP is unencrypted. Turn it off unless you use the router's USB file sharing.")
        if (445 in open || 139 in open) out += Finding(Severity.MEDIUM, "File sharing (SMB) on the router",
            "SMB ports are open on the router. Make sure it requires a password and uses SMBv2 or later.")
        if (7547 in open) out += Finding(Severity.MEDIUM, "TR-069 remote management port",
            "Port 7547 answers on the local network. This is the ISP's remote-management protocol; keep firmware up to date.")
        if (8291 in open) out += Finding(Severity.LOW, "MikroTik Winbox exposed",
            "Port 8291 is reachable. Restrict Winbox access to trusted addresses.")
        val httpAdmin = open.intersect(setOf(80, 8080))
        val httpsAdmin = open.intersect(setOf(443, 8443))
        if (httpAdmin.isNotEmpty() && httpsAdmin.isEmpty()) out += Finding(Severity.LOW, "Admin page only over HTTP",
            "The router's web interface (port ${httpAdmin.joinToString()}) is not encrypted. Anyone on the Wi-Fi could capture the admin password.")
        if (22 in open) out += Finding(Severity.INFO, "SSH is enabled", "Port 22 is open. Fine if you use it; make sure the password is strong.")

        onStep("Looking for UPnP")
        val upnp = Ssdp.discover(3000)[gateway]
        if (upnp != null || 1900 in open || 5000 in open || 49152 in open || 2869 in open) {
            out += Finding(Severity.MEDIUM, "UPnP is enabled",
                "Devices on your network can open ports on the router automatically" +
                    (upnp?.model?.let { " ($it)" } ?: "") + ". Convenient for games and calls, but malware can abuse it too.")
        }
        if (upnp != null && (upnp.friendlyName != null || upnp.manufacturer != null)) {
            out += Finding(Severity.INFO, "Router identified",
                listOfNotNull(upnp.friendlyName, upnp.manufacturer, upnp.model, upnp.server).distinct().joinToString(" · "))
        }

        if (dns.isNotEmpty()) {
            val viaRouter = dns.any { it == gateway }
            out += Finding(Severity.INFO, "DNS servers",
                dns.joinToString() + if (viaRouter) " (the router forwards DNS lookups)" else "")
        }
        if (out.none { it.severity == Severity.HIGH || it.severity == Severity.MEDIUM }) {
            out.add(0, Finding(Severity.OK, "No risky services found", "None of the commonly abused router services answered on the local network."))
        }
        return out.sortedBy { it.severity.ordinal }
    }
}
