package com.xrmx.swoonnet

import com.xrmx.swoonnet.data.Csv
import com.xrmx.swoonnet.data.DeviceStore
import com.xrmx.swoonnet.net.Severity
import com.xrmx.swoonnet.net.VulnRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityRulesTest {
    private fun worst(f: List<com.xrmx.swoonnet.net.Finding>) = f.minByOrNull { it.severity.ordinal }?.severity

    @Test fun sshVersions() {
        assertEquals(Severity.HIGH, worst(VulnRules.ssh("SSH-2.0-OpenSSH_6.6.1p1 Ubuntu-2ubuntu2", 22)))
        assertEquals(Severity.MEDIUM, worst(VulnRules.ssh("SSH-2.0-OpenSSH_7.9p1 Debian-10", 22)))
        assertEquals(Severity.MEDIUM, worst(VulnRules.ssh("SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13", 22)))
        assertEquals(Severity.INFO, worst(VulnRules.ssh("SSH-2.0-OpenSSH_9.9", 22)))
        assertEquals(Severity.HIGH, worst(VulnRules.ssh("SSH-1.5-Cisco-1.25", 22)))
        assertEquals(Severity.MEDIUM, worst(VulnRules.ssh("SSH-2.0-dropbear_2017.75", 22)))
        assertEquals(Severity.INFO, worst(VulnRules.ssh("SSH-2.0-dropbear_2024.86", 22)))
    }

    @Test fun webServers() {
        fun h(server: String, powered: String = "") = VulnRules.httpHeaders(mapOf("server" to server, "x-powered-by" to powered), 80, false)
        assertEquals(Severity.HIGH, worst(h("Apache/2.4.49 (Unix)")))
        assertEquals(Severity.HIGH, worst(h("Apache/2.2.15 (CentOS)")))
        assertEquals(Severity.MEDIUM, worst(h("Apache/2.4.41 (Ubuntu)")))
        assertEquals(Severity.INFO, worst(h("Apache/2.4.62 (Debian)")))
        assertEquals(Severity.MEDIUM, worst(h("nginx/1.14.2")))
        assertEquals(Severity.HIGH, worst(h("Boa/0.94.14rc21")))
        assertEquals(Severity.HIGH, worst(h("RomPager/4.07 UPnP/1.0")))
        assertEquals(Severity.INFO, worst(h("RomPager/4.51")))
        assertEquals(Severity.HIGH, worst(h("Microsoft-IIS/6.0")))
        assertEquals(Severity.MEDIUM, worst(h("nginx", "PHP/7.4.3")))
        assertNull(worst(h("nginx")))
    }

    @Test fun ftp() {
        assertEquals(Severity.HIGH, worst(VulnRules.ftp("220 (vsFTPd 2.3.4)")))
        assertEquals(Severity.MEDIUM, worst(VulnRules.ftp("220 ProFTPD 1.3.5 Server")))
        assertTrue(VulnRules.ftp("220 ProFTPD 1.3.8 Server").isEmpty())
    }

    @Test fun cvesAttachToFindings() {
        // regreSSHion-range OpenSSH (9.0, pre-Terrapin-fix) carries CVE-2024-6387 and Terrapin.
        val ssh = VulnRules.ssh("SSH-2.0-OpenSSH_9.0p1 Ubuntu-3ubuntu13", 22).flatMap { it.cves }.map { it.id }
        assertTrue(ssh.contains("CVE-2024-6387"))
        assertTrue(ssh.contains("CVE-2023-48795"))
        // 9.6 already fixed Terrapin, so it must not be attached there.
        assertTrue(!VulnRules.ssh("SSH-2.0-OpenSSH_9.6p1", 22).flatMap { it.cves }.map { it.id }.contains("CVE-2023-48795"))
        // Apache 2.4.49 carries both path-traversal / RCE CVEs.
        val apache = VulnRules.httpHeaders(mapOf("server" to "Apache/2.4.49 (Unix)"), 80, false).flatMap { it.cves }.map { it.id }
        assertTrue(apache.contains("CVE-2021-41773"))
        assertTrue(apache.contains("CVE-2021-42013"))
        // vsFTPd 2.3.4 carries the backdoor CVE.
        assertTrue(VulnRules.ftp("220 (vsFTPd 2.3.4)").flatMap { it.cves }.map { it.id }.contains("CVE-2011-2523"))
        // A current server has no CVEs attached.
        assertTrue(VulnRules.ssh("SSH-2.0-OpenSSH_9.9", 22).all { it.cves.isEmpty() })
    }

    @Test fun csv() {
        assertEquals(listOf("aa:bb", "Kitchen, left", "say \"hi\""), Csv.parseLine("aa:bb,\"Kitchen, left\",\"say \"\"hi\"\"\""))
        assertEquals(listOf("aa", "b", "c"), Csv.parseLine("aa;b;c"))
        assertEquals("\"a,b\"", Csv.escape("a,b"))
        assertEquals("aa:bb:cc:dd:ee:ff", DeviceStore.normalizeMac("AA-BB-CC-DD-EE-FF"))
        assertEquals("aa:bb:cc:dd:ee:ff", DeviceStore.normalizeMac("aabb.ccdd.eeff"))
        assertNull(DeviceStore.normalizeMac("aa:bb"))
    }
}
