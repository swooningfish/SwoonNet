package com.xrmx.swoonnet.net

object Ip {
    private val V4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    fun isIpv4(s: String): Boolean =
        V4.matchEntire(s.trim())?.groupValues?.drop(1)?.all { it.toInt() in 0..255 } == true

    fun toInt(ip: String): Int {
        val p = ip.trim().split(".").map { it.toInt() }
        return (p[0] shl 24) or (p[1] shl 16) or (p[2] shl 8) or p[3]
    }

    fun fromInt(v: Int): String =
        "${(v ushr 24) and 0xff}.${(v ushr 16) and 0xff}.${(v ushr 8) and 0xff}.${v and 0xff}"

    /** Numeric sort key so 192.168.1.10 sorts after 192.168.1.9. */
    fun sortKey(ip: String): Long = if (isIpv4(ip)) toInt(ip).toLong() and 0xffffffffL else Long.MAX_VALUE

    fun maskString(prefix: Int): String = fromInt(if (prefix == 0) 0 else (-1 shl (32 - prefix)))
}

data class Subnet(val address: String, val prefix: Int) {
    private val mask: Int get() = if (prefix == 0) 0 else (-1 shl (32 - prefix))
    val network: Int get() = Ip.toInt(address) and mask
    val broadcast: Int get() = network or mask.inv()
    val cidr: String get() = "${Ip.fromInt(network)}/$prefix"
    val broadcastAddress: String get() = Ip.fromInt(broadcast)
    val hostCount: Int get() = if (prefix >= 31) 0 else broadcast - network - 1

    fun hosts(): List<String> =
        if (prefix >= 31) emptyList() else ((network + 1) until broadcast).map { Ip.fromInt(it) }

    fun contains(ip: String): Boolean = Ip.isIpv4(ip) && (Ip.toInt(ip) and mask) == network
}
