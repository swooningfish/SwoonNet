package com.xrmx.swoonnet.net

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64

/**
 * Active credential testing against a single, explicitly authorized target.
 *
 * Everything here actually attempts to log in, so it must only run after the per-run authorization
 * gate in the UI. It is deliberately conservative: attempts are rate-limited and capped, a single
 * target at a time, and it stops early when a host starts refusing connections (a sign of a lockout
 * or an IPS). It performs no exploitation — only authentication attempts with the supplied credentials.
 */

enum class AuthProto(val label: String, val defaultPort: Int) {
    SSH("SSH", 22),
    FTP("FTP", 21),
    TELNET("Telnet", 23),
    HTTP_BASIC("HTTP Basic auth", 80),
}

data class Credential(val username: String, val password: String) {
    /** For display: never auto-expand, caller decides when to reveal. */
    val masked: String get() = "$username : " + "•".repeat(password.length.coerceIn(1, 8))
    val shown: String get() = "$username : ${password.ifEmpty { "(empty)" }}"
}

/** Outcome of one test run against one service. */
data class AuthTestResult(
    val proto: AuthProto,
    val port: Int,
    val found: Credential?,
    val attempts: Int,
    val note: String? = null,
) {
    val success: Boolean get() = found != null
}

/** A tested target, kept so the UI can show / clear the (sensitive) findings for the session only. */
data class ActiveTestReport(val host: String, val startedAt: Long, val results: List<AuthTestResult>) {
    val anyFound: Boolean get() = results.any { it.success }
}

/** Safety cap on how many lines are read from an imported wordlist file, to protect memory and runtime. */
const val MAX_WORDLIST_LINES = 2000

object CredentialTester {

    /**
     * Builds up to [limit] username×password pairs without ever materialising the full cartesian
     * product — a 2000×2000 wordlist pair is 4,000,000 combinations, and [CredentialTester.run]
     * only needs the first [limit] of them anyway.
     */
    fun cartesian(users: List<String>, passwords: List<String>, limit: Int): List<Credential> {
        if (users.isEmpty() || passwords.isEmpty() || limit <= 0) return emptyList()
        val out = ArrayList<Credential>(minOf(limit, users.size * passwords.size))
        for (u in users) {
            for (p in passwords) {
                if (out.size >= limit) return out
                out.add(Credential(u, p))
            }
        }
        return out
    }

    /** Short, curated vendor-default pairs per protocol. Not a brute-force wordlist — just the common defaults. */
    val DEFAULTS: Map<AuthProto, List<Credential>> = mapOf(
        AuthProto.SSH to listOf(
            Credential("root", "root"), Credential("root", "admin"), Credential("root", "toor"),
            Credential("root", ""), Credential("admin", "admin"), Credential("admin", "password"),
            Credential("pi", "raspberry"), Credential("ubnt", "ubnt"), Credential("admin", "1234"),
        ),
        AuthProto.FTP to listOf(
            Credential("anonymous", "anonymous@example.com"), Credential("ftp", "ftp"),
            Credential("admin", "admin"), Credential("root", "root"), Credential("admin", "password"),
        ),
        AuthProto.TELNET to listOf(
            Credential("root", "root"), Credential("root", ""), Credential("admin", "admin"),
            Credential("admin", "password"), Credential("support", "support"), Credential("root", "admin"),
        ),
        AuthProto.HTTP_BASIC to listOf(
            Credential("admin", "admin"), Credential("admin", "password"), Credential("admin", ""),
            Credential("root", "root"), Credential("user", "user"), Credential("admin", "1234"),
        ),
    )

    /**
     * Runs one protocol against [host]:[port] with the given credential list.
     *
     * @param delayMs      pause between attempts (rate limit).
     * @param maxAttempts  hard cap regardless of list size.
     * @param onAttempt    progress callback (done, total, current credential text).
     * @param shouldStop   checked before each attempt so the UI Stop button works.
     */
    suspend fun run(
        host: String,
        proto: AuthProto,
        port: Int,
        creds: List<Credential>,
        delayMs: Long = 350,
        maxAttempts: Int = 300,
        onAttempt: (done: Int, total: Int, current: String) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): AuthTestResult = withContext(Dispatchers.IO) {
        val list = creds.take(maxAttempts)
        var attempts = 0
        var consecutiveErrors = 0
        for ((i, c) in list.withIndex()) {
            if (shouldStop()) return@withContext AuthTestResult(proto, port, null, attempts, "Stopped")
            onAttempt(i, list.size, c.username)
            attempts++
            val ok = try {
                val r = when (proto) {
                    AuthProto.SSH -> trySsh(host, port, c)
                    AuthProto.FTP -> tryFtp(host, port, c)
                    AuthProto.TELNET -> tryTelnet(host, port, c)
                    AuthProto.HTTP_BASIC -> tryHttpBasic(host, port, c)
                }
                consecutiveErrors = 0
                r
            } catch (e: SocketTimeoutException) {
                consecutiveErrors++; null
            } catch (e: Exception) {
                consecutiveErrors++; null
            }
            if (ok == true) return@withContext AuthTestResult(proto, port, c, attempts)
            // Back off / bail if the host stops answering — likely a lockout or rate limiter.
            if (consecutiveErrors >= 4) {
                return@withContext AuthTestResult(proto, port, null, attempts,
                    "Host stopped responding after $attempts attempts — possible lockout or rate limiting. Stopped.")
            }
            if (i < list.size - 1) delay(delayMs)
        }
        AuthTestResult(proto, port, null, attempts, if (attempts == 0) "No credentials to try" else null)
    }

    // ---- per-protocol attempts. Return true = accepted, false = rejected, null = inconclusive. ----

    private fun connect(host: String, port: Int, timeout: Int = 4000): Socket =
        Socket().apply { connect(InetSocketAddress(host, port), timeout); soTimeout = timeout }

    private fun trySsh(host: String, port: Int, c: Credential): Boolean? {
        val session = JSch().getSession(c.username, host, port)
        session.setPassword(c.password)
        session.setConfig("StrictHostKeyChecking", "no")
        session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        return try {
            session.connect(5000)
            val ok = session.isConnected
            session.disconnect()
            ok
        } catch (e: JSchException) {
            val m = e.message?.lowercase().orEmpty()
            when {
                "auth fail" in m || "auth cancel" in m -> false
                else -> null // connection/handshake problem, not an auth verdict
            }
        }
    }

    private fun readLine(s: Socket): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1)
        try {
            while (out.size() < 512) {
                val n = s.getInputStream().read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (buf[0] == '\n'.code.toByte()) break
            }
        } catch (_: SocketTimeoutException) {
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1).trim()
    }

    private fun tryFtp(host: String, port: Int, c: Credential): Boolean? = connect(host, port).use { s ->
        readLine(s) // 220 banner
        s.getOutputStream().write("USER ${c.username}\r\n".toByteArray())
        val afterUser = readLine(s)
        if (afterUser.startsWith("230")) return true // logged in with no password needed
        if (!afterUser.startsWith("331") && !afterUser.startsWith("33")) return false
        s.getOutputStream().write("PASS ${c.password}\r\n".toByteArray())
        val afterPass = readLine(s)
        when {
            afterPass.startsWith("230") -> true
            afterPass.startsWith("530") || afterPass.startsWith("5") -> false
            else -> null
        }
    }

    private fun readSome(s: Socket, max: Int = 2048, settle: Int = 600): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        val prev = s.soTimeout
        s.soTimeout = settle
        try {
            while (out.size() < max) {
                val n = s.getInputStream().read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        } catch (_: SocketTimeoutException) {
        } finally {
            s.soTimeout = prev
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    /** Best-effort Telnet: handles basic IAC negotiation, then a login:/password: exchange. Detection is heuristic. */
    private fun tryTelnet(host: String, port: Int, c: Credential): Boolean? = connect(host, port, 5000).use { s ->
        fun negotiateAndRead(): String {
            val raw = readSome(s)
            // Refuse every option the server offers so it sends us a plain login prompt.
            val reply = ByteArrayOutputStream()
            var i = 0
            val b = raw.toByteArray(Charsets.ISO_8859_1)
            while (i < b.size) {
                if (b[i] == 255.toByte() && i + 2 < b.size) {
                    val cmd = b[i + 1].toInt() and 0xff
                    val opt = b[i + 2]
                    when (cmd) {
                        251, 252 -> { reply.write(255); reply.write(254); reply.write(opt.toInt()) } // WILL/WONT -> DONT
                        253, 254 -> { reply.write(255); reply.write(252); reply.write(opt.toInt()) } // DO/DONT -> WONT
                    }
                    i += 3
                } else i++
            }
            if (reply.size() > 0) s.getOutputStream().write(reply.toByteArray())
            return raw.filter { it.code in 32..126 || it == '\n' }
        }
        var text = negotiateAndRead()
        if (text.contains("login", true) || text.contains("username", true)) {
            s.getOutputStream().write("${c.username}\r\n".toByteArray())
            text = readSome(s).filter { it.code in 32..126 || it == '\n' }
        }
        if (text.contains("password", true)) {
            s.getOutputStream().write("${c.password}\r\n".toByteArray())
            val after = readSome(s, settle = 900).filter { it.code in 32..126 || it == '\n' }
            return when {
                Regex("incorrect|fail|denied|invalid|bad|login:", RegexOption.IGNORE_CASE).containsMatchIn(after) -> false
                Regex("[#$>]\\s*$|welcome|last login|busybox", RegexOption.IGNORE_CASE).containsMatchIn(after.trim()) -> true
                else -> null
            }
        }
        null
    }

    private fun tryHttpBasic(host: String, port: Int, c: Credential): Boolean? {
        val auth = Base64.getEncoder().encodeToString("${c.username}:${c.password}".toByteArray())
        connect(host, port).use { s ->
            val req = "GET / HTTP/1.1\r\nHost: $host\r\nAuthorization: Basic $auth\r\n" +
                "User-Agent: SwoonNet-ActiveTest/1.0\r\nConnection: close\r\n\r\n"
            s.getOutputStream().write(req.toByteArray())
            val status = readLine(s)
            if (!status.startsWith("HTTP/")) return null
            val code = status.split(" ").getOrNull(1)?.toIntOrNull() ?: return null
            return when (code) {
                401, 403 -> false
                in 200..399 -> true
                else -> null
            }
        }
    }

    /** Which protocols are worth testing given the open ports found by the security scan. */
    fun candidates(openPorts: Set<Int>): List<Pair<AuthProto, Int>> = buildList {
        if (22 in openPorts) add(AuthProto.SSH to 22)
        if (2222 in openPorts) add(AuthProto.SSH to 2222)
        if (21 in openPorts) add(AuthProto.FTP to 21)
        if (23 in openPorts) add(AuthProto.TELNET to 23)
        for (p in listOf(80, 81, 8080, 8000, 8081, 9090, 10000)) if (p in openPorts) add(AuthProto.HTTP_BASIC to p)
    }
}
