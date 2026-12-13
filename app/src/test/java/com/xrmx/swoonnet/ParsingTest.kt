package com.xrmx.swoonnet

import com.xrmx.swoonnet.model.Device
import com.xrmx.swoonnet.model.DeviceType
import com.xrmx.swoonnet.net.Dns
import com.xrmx.swoonnet.net.DnsType
import com.xrmx.swoonnet.net.Ip
import com.xrmx.swoonnet.net.NetBios
import com.xrmx.swoonnet.net.Subnet
import com.xrmx.swoonnet.net.WakeOnLan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ParsingTest {

    @Test fun subnetMathHandlesHighAddresses() {
        val s = Subnet("192.168.1.57", 24)
        assertEquals("192.168.1.0/24", s.cidr)
        assertEquals("192.168.1.255", s.broadcastAddress)
        assertEquals(254, s.hosts().size)
        assertEquals("192.168.1.1", s.hosts().first())
        assertEquals("192.168.1.254", s.hosts().last())
        assertTrue(s.contains("192.168.1.200"))
        assertFalse(s.contains("192.168.2.1"))
        assertEquals(1022, Subnet("10.0.5.9", 22).hosts().size)
        assertEquals("255.255.252.0", Ip.maskString(22))
        assertTrue(Ip.sortKey("192.168.1.10") > Ip.sortKey("192.168.1.9"))
    }

    @Test fun wakeOnLanMacParsing() {
        assertNotNull(WakeOnLan.parseMac("AA:BB:CC:dd:ee:ff"))
        assertNotNull(WakeOnLan.parseMac("aa-bb-cc-dd-ee-ff"))
        assertNull(WakeOnLan.parseMac("aa:bb:cc"))
        assertNull(WakeOnLan.parseMac("zz:bb:cc:dd:ee:ff"))
    }

    /** Builds a DNS response with a compressed name pointer and checks the parser. */
    @Test fun dnsResponseRoundTrip() {
        val q = Dns.buildQuery(0x1234, listOf("example.com" to DnsType.A))
        val out = ByteArrayOutputStream()
        out.write(q, 0, q.size)
        // Turn the query into a response: flags 0x8180, ancount 2
        val b = out.toByteArray()
        b[2] = 0x81.toByte(); b[3] = 0x80.toByte(); b[7] = 2
        val resp = ByteArrayOutputStream()
        resp.write(b, 0, b.size)
        fun w(vararg v: Int) = v.forEach { resp.write(it) }
        // Answer 1: A record, name = pointer to offset 12
        w(0xC0, 12, 0, 1, 0, 1, 0, 0, 0x0e, 0x10, 0, 4, 93, 184, 216, 34)
        // Answer 2: TXT record
        w(0xC0, 12, 0, 16, 0, 1, 0, 0, 0, 60, 0, 8, 3, 'f'.code, 'n'.code, '='.code, 3, 'a'.code, '='.code, 'b'.code)
        val bytes = resp.toByteArray()
        val msg = Dns.parse(bytes, bytes.size)!!
        assertEquals(0x1234, msg.id)
        assertEquals(0, msg.rcode)
        assertEquals(2, msg.answers.size)
        assertEquals("example.com", msg.answers[0].name)
        assertEquals("93.184.216.34", msg.answers[0].data)
        assertEquals(3600L, msg.answers[0].ttl)
        assertEquals(listOf("fn=", "a=b"), msg.answers[1].txt)
    }

    @Test fun dnsParserRejectsGarbage() {
        assertNull(Dns.parse(byteArrayOf(1, 2, 3), 3))
        // Pointer loop must not hang
        val loop = byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xC0.toByte(), 12, 0, 1, 0, 1)
        assertNull(Dns.parse(loop, loop.size))
    }

    @Test fun netbiosStatusResponse() {
        val r = ByteArrayOutputStream()
        fun w(vararg v: Int) = v.forEach { r.write(it) }
        w(0x13, 0x37, 0x84, 0x00, 0, 0, 0, 1, 0, 0, 0, 0)
        w(0x20); repeat(32) { r.write('A'.code) }; w(0)
        w(0, 0x21, 0, 1, 0, 0, 0, 0, 0, 0x65)
        w(2) // two names
        "DESKTOP-ABC    ".forEach { r.write(it.code) }; w(0x00, 0x04, 0x00)
        "WORKGROUP      ".forEach { r.write(it.code) }; w(0x00, 0x84, 0x00)
        w(0x00, 0x1a, 0x2b, 0x3c, 0x4d, 0x5e)
        val bytes = r.toByteArray()
        val info = NetBios.parse(bytes, bytes.size, "192.168.1.20")!!
        assertEquals("DESKTOP-ABC", info.name)
        assertEquals("WORKGROUP", info.group)
        assertEquals("00:1a:2b:3c:4d:5e", info.mac)
    }

    @Test fun classifier() {
        assertEquals(DeviceType.ROUTER, Device("192.168.1.1", isGateway = true).type)
        assertEquals(DeviceType.PRINTER, Device("192.168.1.5", services = setOf("ipp")).type)
        assertEquals(DeviceType.TV, Device("192.168.1.6", services = setOf("googlecast")).type)
        assertEquals(DeviceType.PHONE, Device("192.168.1.7", hostname = "My-iPhone.local").type)
        assertEquals(DeviceType.COMPUTER, Device("192.168.1.8", netbiosName = "DESKTOP-ABC").type)
        assertEquals(DeviceType.UNKNOWN, Device("192.168.1.9").type)
        assertTrue(Device("1.1.1.1", mac = "da:a1:19:00:00:01").macRandomized)
        assertFalse(Device("1.1.1.1", mac = "00:1a:2b:00:00:01").macRandomized)
    }
}
