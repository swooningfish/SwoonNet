package com.xrmx.swoonnet.net

import java.io.ByteArrayOutputStream
import java.net.InetAddress

object DnsType {
    const val A = 1
    const val NS = 2
    const val CNAME = 5
    const val SOA = 6
    const val PTR = 12
    const val MX = 15
    const val TXT = 16
    const val AAAA = 28
    const val SRV = 33
    const val ANY = 255

    fun name(t: Int): String = when (t) {
        A -> "A"; NS -> "NS"; CNAME -> "CNAME"; SOA -> "SOA"; PTR -> "PTR"; MX -> "MX"
        TXT -> "TXT"; AAAA -> "AAAA"; SRV -> "SRV"; ANY -> "ANY"; 47 -> "NSEC"; 41 -> "OPT"
        else -> "TYPE$t"
    }
}

data class DnsRecord(
    val name: String,
    val type: Int,
    val ttl: Long,
    val data: String,
    val txt: List<String> = emptyList(),
    val srvTarget: String? = null,
    val srvPort: Int = 0,
)

class DnsMessage(val id: Int, val flags: Int, val answerCount: Int, val records: List<DnsRecord>) {
    val rcode: Int get() = flags and 0xf
    val answers: List<DnsRecord> get() = records.take(answerCount)
    val truncated: Boolean get() = (flags and 0x0200) != 0
}

/** Minimal DNS wire-format encoder/decoder used for unicast DNS lookups and mDNS. */
object Dns {

    fun buildQuery(
        id: Int,
        questions: List<Pair<String, Int>>,
        unicastResponse: Boolean = false,
        recursion: Boolean = true,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun w16(v: Int) {
            out.write((v ushr 8) and 0xff); out.write(v and 0xff)
        }
        w16(id and 0xffff)
        w16(if (recursion) 0x0100 else 0)
        w16(questions.size); w16(0); w16(0); w16(0)
        for ((name, type) in questions) {
            name.trimEnd('.').split('.').filter { it.isNotEmpty() }.forEach { label ->
                val b = label.toByteArray(Charsets.UTF_8)
                out.write(b.size.coerceAtMost(63)); out.write(b, 0, b.size.coerceAtMost(63))
            }
            out.write(0)
            w16(type)
            w16(if (unicastResponse) 0x8001 else 0x0001)
        }
        return out.toByteArray()
    }

    fun parse(buf: ByteArray, len: Int): DnsMessage? = try {
        Reader(buf, len).message()
    } catch (e: Exception) {
        null
    }

    private class Reader(val b: ByteArray, val len: Int) {
        var pos = 0

        fun u8(): Int {
            if (pos >= len) throw IndexOutOfBoundsException()
            return b[pos++].toInt() and 0xff
        }

        fun u16(): Int = (u8() shl 8) or u8()
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()

        fun nameAt(start: Int): Pair<String, Int> {
            val labels = ArrayList<String>()
            var p = start
            var end = -1
            var jumps = 0
            while (true) {
                if (p >= len) throw IndexOutOfBoundsException()
                val l = b[p].toInt() and 0xff
                if (l == 0) {
                    p++; break
                } else if ((l and 0xC0) == 0xC0) {
                    if (p + 1 >= len) throw IndexOutOfBoundsException()
                    val ptr = ((l and 0x3f) shl 8) or (b[p + 1].toInt() and 0xff)
                    if (end < 0) end = p + 2
                    p = ptr
                    if (++jumps > 64) throw IllegalStateException("pointer loop")
                } else {
                    if (p + 1 + l > len) throw IndexOutOfBoundsException()
                    labels += String(b, p + 1, l, Charsets.UTF_8)
                    p += l + 1
                }
            }
            return labels.joinToString(".") to (if (end >= 0) end else p)
        }

        fun name(): String {
            val (n, next) = nameAt(pos); pos = next; return n
        }

        fun message(): DnsMessage {
            val id = u16()
            val flags = u16()
            val qd = u16()
            val an = u16()
            val ns = u16()
            val ar = u16()
            repeat(qd) { name(); u16(); u16() }
            val records = ArrayList<DnsRecord>()
            repeat(an + ns + ar) { records += record() }
            return DnsMessage(id, flags, an, records)
        }

        fun record(): DnsRecord {
            val name = name()
            val type = u16()
            u16() // class (top bit = cache flush in mDNS)
            val ttl = u32()
            val rdLen = u16()
            val start = pos
            if (start + rdLen > len) throw IndexOutOfBoundsException()
            var txt = emptyList<String>()
            var srvTarget: String? = null
            var srvPort = 0
            val data: String = when (type) {
                DnsType.A -> if (rdLen == 4) "${u8()}.${u8()}.${u8()}.${u8()}" else ""
                DnsType.AAAA -> if (rdLen == 16) InetAddress.getByAddress(b.copyOfRange(start, start + 16)).hostAddress ?: "" else ""
                DnsType.PTR, DnsType.CNAME, DnsType.NS -> nameAt(start).first
                DnsType.MX -> {
                    val pref = u16(); "$pref ${nameAt(pos).first}"
                }
                DnsType.TXT -> {
                    val parts = ArrayList<String>()
                    var p = start
                    while (p < start + rdLen) {
                        val l = b[p].toInt() and 0xff
                        if (p + 1 + l > start + rdLen) break
                        parts += String(b, p + 1, l, Charsets.UTF_8)
                        p += l + 1
                    }
                    txt = parts
                    parts.joinToString(" ") { "\"$it\"" }
                }
                DnsType.SRV -> {
                    val prio = u16(); val weight = u16(); srvPort = u16()
                    srvTarget = nameAt(pos).first
                    "$prio $weight $srvPort $srvTarget"
                }
                DnsType.SOA -> {
                    val (mname, n1) = nameAt(start)
                    val (rname, n2) = nameAt(n1)
                    pos = n2
                    val serial = u32(); val refresh = u32(); val retry = u32(); val expire = u32(); val min = u32()
                    "$mname $rname $serial $refresh $retry $expire $min"
                }
                else -> b.copyOfRange(start, start + rdLen).joinToString("") { "%02x".format(it) }
            }
            pos = start + rdLen
            return DnsRecord(name, type, ttl, data, txt, srvTarget, srvPort)
        }
    }
}
