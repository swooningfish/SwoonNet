package com.xrmx.swoonnet.net

/**
 * A single CVE entry shown next to a security finding.
 *
 * This is a small, curated, offline set tied to the versions [VulnRules] already detects. It is not a
 * live feed: like the rest of the security scan, it only knows about issues up to this release, and a
 * match means "this version is in the affected range" — distributions often back-port fixes without
 * changing the banner, so treat it as a lead to verify, not proof.
 */
data class Cve(val id: String, val cvss: Double? = null, val summary: String = "") {
    val url: String get() = "https://nvd.nist.gov/vuln/detail/$id"
    val severity: Severity
        get() = when {
            cvss == null -> Severity.INFO
            cvss >= 9.0 -> Severity.HIGH
            cvss >= 7.0 -> Severity.HIGH
            cvss >= 4.0 -> Severity.MEDIUM
            else -> Severity.LOW
        }
}

/**
 * Maps a detected product + numeric version to known CVEs. Kept deliberately small and high-signal:
 * the well-known, widely-scanned issues for each product the banner parser recognises.
 */
object CveDb {

    private fun cmp(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    private val C6387 = Cve("CVE-2024-6387", 8.1, "regreSSHion: unauthenticated remote code execution in OpenSSH 8.5p1–9.7p1 (sshd signal handler race).")
    private val C48795 = Cve("CVE-2023-48795", 5.9, "Terrapin: SSH transport prefix truncation weakens the handshake; affects OpenSSH before 9.6.")
    private val C15778 = Cve("CVE-2020-15778", 7.8, "OpenSSH scp command injection via crafted file names.")
    private val C25136 = Cve("CVE-2023-25136", 6.5, "OpenSSH 9.1 double-free in the pre-auth path.")
    private val C10010 = Cve("CVE-2016-10009", 7.5, "OpenSSH before 7.4 agent forwarding arbitrary library loading.")

    fun openssh(v: List<Int>): List<Cve> = buildList {
        if (cmp(v, listOf(7, 4)) < 0) add(C10010)
        if (cmp(v, listOf(8, 5)) >= 0 && cmp(v, listOf(9, 8)) < 0) add(C6387)
        if (cmp(v, listOf(9, 6)) < 0) add(C48795)
        if (cmp(v, listOf(8, 4)) < 0) add(C15778)
        if (v.size >= 2 && v[0] == 9 && v[1] == 1) add(C25136)
    }

    fun vsftpd(banner: String): List<Cve> =
        if (banner.contains("2.3.4")) listOf(Cve("CVE-2011-2523", 10.0, "vsFTPd 2.3.4 shipped with a backdoor that opens a root shell on port 6200.")) else emptyList()

    fun proftpd(v: List<Int>): List<Cve> =
        if (cmp(v, listOf(1, 3, 6)) < 0) listOf(Cve("CVE-2015-3306", 10.0, "ProFTPD mod_copy allows unauthenticated file copy / remote code execution.")) else emptyList()

    fun apache(v: List<Int>): List<Cve> = buildList {
        if (v == listOf(2, 4, 49)) {
            add(Cve("CVE-2021-41773", 7.5, "Apache 2.4.49 path traversal; with mods enabled, remote code execution."))
        }
        if (v == listOf(2, 4, 49) || v == listOf(2, 4, 50)) {
            add(Cve("CVE-2021-42013", 9.8, "Apache 2.4.49/2.4.50 path traversal and remote code execution (incomplete fix for 41773)."))
        }
        if (cmp(v, listOf(2, 4, 56)) < 0 && cmp(v, listOf(2, 4)) >= 0) {
            add(Cve("CVE-2023-25690", 9.8, "Apache mod_proxy HTTP request smuggling."))
        }
        if (cmp(v, listOf(2, 4, 52)) < 0 && cmp(v, listOf(2, 4)) >= 0) {
            add(Cve("CVE-2021-44790", 9.8, "Apache mod_lua buffer overflow on crafted multipart request."))
        }
    }

    fun nginx(v: List<Int>): List<Cve> = buildList {
        if (cmp(v, listOf(1, 21, 0)) < 0) add(Cve("CVE-2021-23017", 9.8, "nginx resolver off-by-one heap write; remote code execution via crafted DNS response."))
    }

    fun openssl(v: List<Int>): List<Cve> = buildList {
        if (cmp(v, listOf(3, 0, 7)) < 0 && cmp(v, listOf(3, 0)) >= 0)
            add(Cve("CVE-2022-3602", 7.5, "OpenSSL 3.0 X.509 email address 4-byte stack buffer overflow (punycode)."))
        if (cmp(v, listOf(1, 0, 2)) >= 0 && cmp(v, listOf(1, 0, 2, 7)) < 0)
            add(Cve("CVE-2016-0800", 5.9, "DROWN: SSLv2 cross-protocol attack on TLS."))
        if (cmp(v, listOf(1, 0, 1, 7)) < 0)
            add(Cve("CVE-2014-0160", 7.5, "Heartbleed: OpenSSL heartbeat memory disclosure."))
    }

    fun php(v: List<Int>): List<Cve> = buildList {
        if (cmp(v, listOf(8, 1)) < 0) add(Cve("CVE-2019-11043", 9.8, "PHP-FPM + nginx underflow allows remote code execution on some configs."))
    }

    fun iis(major: Int): List<Cve> =
        if (major == 6) listOf(Cve("CVE-2017-7269", 7.5, "IIS 6.0 WebDAV ScStoragePathFromUrl buffer overflow; remote code execution.")) else emptyList()

    fun rompager(v: List<Int>): List<Cve> =
        if (cmp(v, listOf(4, 34)) < 0) listOf(Cve("CVE-2014-9222", 9.8, "Misfortune Cookie: RomPager before 4.34 lets a remote attacker take over the device.")) else emptyList()

    fun smbv1(): List<Cve> = listOf(Cve("CVE-2017-0144", 8.1, "EternalBlue: SMBv1 remote code execution, used by WannaCry and NotPetya."))

    fun rdpBlueKeep(): List<Cve> = listOf(Cve("CVE-2019-0708", 9.8, "BlueKeep: pre-auth RDP remote code execution on older Windows."))
}
