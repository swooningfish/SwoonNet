package com.xrmx.swoonnet.model

data class Device(
    val ip: String,
    val mac: String? = null,
    val vendor: String? = null,
    val hostname: String? = null,
    val mdnsName: String? = null,
    val mdnsModel: String? = null,
    val netbiosName: String? = null,
    val netbiosGroup: String? = null,
    val upnpName: String? = null,
    val upnpManufacturer: String? = null,
    val upnpModel: String? = null,
    val upnpType: String? = null,
    val webTitle: String? = null,
    val httpServer: String? = null,
    val services: Set<String> = emptySet(),
    val openPorts: Set<Int> = emptySet(),
    val latencyMs: Long? = null,
    val isGateway: Boolean = false,
    val isSelf: Boolean = false,
    val customName: String? = null,
    val notes: String? = null,
    val firstSeen: Long = 0,
    val lastSeen: Long = 0,
    val isNew: Boolean = false,
    val online: Boolean = true,
    val storedType: DeviceType? = null,
) {
    /** Persistent identity: MAC when known, otherwise IP. */
    val key: String get() = mac?.let { "mac:$it" } ?: "ip:$ip"

    val discoveredName: String?
        get() = upnpName ?: mdnsName ?: netbiosName ?: hostname?.takeIf { it != ip }

    val displayName: String
        get() = customName ?: discoveredName ?: upnpModel ?: mdnsModel ?: webTitle ?: vendor?.let { "$it device" } ?: ip

    /** True when we know nothing better than the IP address to call it. */
    val unnamed: Boolean get() = displayName == ip

    val macRandomized: Boolean
        get() = mac?.let { m -> ((m.filter { it.isLetterOrDigit() }.take(2).toIntOrNull(16) ?: 0) and 0x02) != 0 } == true

    val type: DeviceType get() = if (!online && storedType != null) storedType else DeviceClassifier.classify(this)
}

enum class DeviceType(val label: String) {
    ROUTER("Router"),
    PHONE("Phone"),
    TABLET("Tablet"),
    COMPUTER("Computer"),
    PRINTER("Printer"),
    TV("TV / Streamer"),
    SPEAKER("Speaker"),
    CAMERA("Camera"),
    NAS("Storage / NAS"),
    GAME_CONSOLE("Game console"),
    SMART_HOME("Smart home"),
    UNKNOWN("Device"),
}

object DeviceClassifier {
    fun classify(d: Device): DeviceType {
        if (d.isGateway) return DeviceType.ROUTER
        val text = listOfNotNull(
            d.customName, d.hostname, d.mdnsName, d.mdnsModel, d.netbiosName, d.upnpName,
            d.upnpManufacturer, d.upnpModel, d.upnpType, d.vendor, d.webTitle, d.httpServer,
        ).joinToString(" ").lowercase()
        val tokens = text.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        // Short keys must start a word ("tv" shouldn't match "atv5"); longer ones may sit inside a
        // hostname ("webos" in "LGwebOSTV").
        fun has(vararg keys: String) = keys.any { k ->
            when {
                k.contains(' ') || k.contains('-') -> text.contains(k)
                k.length >= 5 -> tokens.any { it.contains(k) }
                else -> tokens.any { it.startsWith(k) }
            }
        }
        val raspberryPi = tokens.any { (it.length >= 4 && it.endsWith("pi")) || it.startsWith("pihole") || it == "rpi" }
        val s = d.services
        val p = d.openPorts
        return when {
            s.any { it in setOf("ipp", "ipps", "printer", "pdl-datastream", "scanner", "uscan") } || 9100 in p || 631 in p ||
                has("printer", "laserjet", "officejet", "deskjet", "envy", "epson", "brother", "canon", "kyocera", "xerox", "lexmark", "ricoh") ->
                DeviceType.PRINTER
            "sonos" in s || "spotify-connect" in s || "raop" in s && "airplay" !in s ||
                has("sonos", "bose", "homepod", "echo", "nest mini", "nest audio", "google home", "speaker", "denon", "marantz", "bluesound", "audio", "spotify") ->
                DeviceType.SPEAKER
            has("playstation", "ps4", "ps5", "xbox", "nintendo") -> DeviceType.GAME_CONSOLE
            "googlecast" in s || "androidtvremote2" in s || "amzn-wplay" in s || 8008 in p ||
                has("chromecast", "roku", "bravia", "appletv", "apple tv", "firetv", "fire tv", "aftmm", "smarttv", "smart tv",
                    "webos", "tizen", "shield", "television", "tv", "vizio", "hisense", "tcl", "mediarenderer") ->
                DeviceType.TV
            554 in p || has("camera", "ipcam", "hikvision", "dahua", "reolink", "arlo", "wyze", "eufy", "doorbell") -> DeviceType.CAMERA
            has("synology", "qnap", "diskstation", "readynas", "truenas", "unraid", "my cloud", "mycloud") -> DeviceType.NAS
            "hap" in s || "homekit" in s || "hue" in s || "matter" in s || "matterc" in s || "esphomelib" in s ||
                has("hue", "tuya", "shelly", "sonoff", "espressif", "esp32", "esp8266", "tasmota", "kasa", "wemo", "meross",
                    "ecobee", "nest", "yeelight", "lifx", "tado", "netatmo", "switchbot", "smart plug", "thermostat", "bulb") ->
                DeviceType.SMART_HOME
            has("ipad", "tablet", "galaxy tab", "kindle", "fire hd") -> DeviceType.TABLET
            62078 in p || "apple-mobdev2" in s ||
                has("iphone", "android", "galaxy", "pixel", "oneplus", "oppo", "vivo", "motorola", "moto", "redmi", "huawei", "phone") ->
                DeviceType.PHONE
            has("macbook", "imac", "mac mini", "macmini", "macpro", "desktop", "laptop", "pc", "windows", "thinkpad",
                "surface", "workstation", "raspberry", "ubuntu", "linux", "dell", "lenovo", "asus", "debian", "fedora", "synology") || raspberryPi ||
                3389 in p || 445 in p || 139 in p || "smb" in s || "workstation" in s || "rfb" in s || "ssh" in s ||
                d.netbiosName != null -> DeviceType.COMPUTER
            d.isSelf -> DeviceType.PHONE
            else -> DeviceType.UNKNOWN
        }
    }
}
