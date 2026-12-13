package com.xrmx.swoonnet.ui.tools

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xrmx.swoonnet.AppViewModel
import com.xrmx.swoonnet.Screen
import com.xrmx.swoonnet.net.ActiveTestReport
import com.xrmx.swoonnet.net.AuthProto
import com.xrmx.swoonnet.net.AuthTestResult
import com.xrmx.swoonnet.net.Credential
import com.xrmx.swoonnet.net.CredentialTester
import com.xrmx.swoonnet.net.MAX_WORDLIST_LINES
import com.xrmx.swoonnet.net.Severity
import com.xrmx.swoonnet.ui.ContentPadding
import com.xrmx.swoonnet.ui.SectionCard
import com.xrmx.swoonnet.ui.Spacing
import com.xrmx.swoonnet.ui.SubScreen
import com.xrmx.swoonnet.ui.Tag
import com.xrmx.swoonnet.ui.color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Mode { DEFAULTS, CUSTOM, WORDLIST }
private enum class WordlistShape { SEPARATE, PAIRS }
private enum class Speed(val label: String, val delayMs: Long) { GENTLE("Gentle", 800), NORMAL("Normal", 350), FAST("Fast", 120) }
private val ATTEMPT_CAPS = listOf(100, 300, 1000, 3000)

/** Reads a text file picked via SAF: one entry per line, blank lines and "#" comments skipped, capped at [limit] lines. */
private suspend fun readWordlistLines(ctx: Context, uri: Uri, limit: Int): List<String> = withContext(Dispatchers.IO) {
    try {
        ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.useLines { seq ->
            seq.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(limit).toList()
        } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}

private fun displayName(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
    }
} catch (_: Exception) {
    null
}

/** One "user:pass" (or "user,pass" / tab-separated) line from a combined credential-pair wordlist. */
private fun parsePairLine(line: String): Credential? {
    val parts = line.split(Regex("[:,\t]"), limit = 2)
    if (parts.size != 2) return null
    val u = parts[0].trim()
    if (u.isEmpty()) return null
    return Credential(u, parts[1].trim())
}

@Composable
fun ActiveTestScreen(vm: AppViewModel, initialHost: String) {
    val devices by vm.devices.collectAsState()
    val security by vm.security.collectAsState()
    val reports by vm.activeTests.collectAsState()

    var host by rememberSaveable { mutableStateOf(initialHost) }
    // The gate: tests can only run against the host the user has explicitly authorized this session.
    var authorizedHost by rememberSaveable { mutableStateOf<String?>(null) }
    var consentChecked by rememberSaveable { mutableStateOf(false) }

    var mode by rememberSaveable { mutableStateOf(Mode.DEFAULTS) }
    var speed by rememberSaveable { mutableStateOf(Speed.NORMAL) }
    var usernames by rememberSaveable { mutableStateOf("admin\nroot") }
    var passwords by rememberSaveable { mutableStateOf("") }
    var attemptCap by rememberSaveable { mutableStateOf(300) }

    var wordlistShape by rememberSaveable { mutableStateOf(WordlistShape.SEPARATE) }
    var userFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var passFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var pairsFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var loadingFile by remember { mutableStateOf(false) }
    val wordlistUsers = remember { mutableStateListOf<String>() }
    val wordlistPasswords = remember { mutableStateListOf<String>() }
    val wordlistPairs = remember { mutableStateListOf<Credential>() }

    val selected = remember { mutableStateListOf<AuthProto>() }
    var step by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    val job = rememberJob()
    val scope = rememberCoroutineScope()
    val running = job.running
    val ctx = LocalContext.current

    val userFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loadingFile = true
            wordlistUsers.clear(); wordlistUsers.addAll(readWordlistLines(ctx, uri, MAX_WORDLIST_LINES))
            userFileName = displayName(ctx, uri) ?: "usernames.txt"
            loadingFile = false
        }
    }
    val passFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loadingFile = true
            wordlistPasswords.clear(); wordlistPasswords.addAll(readWordlistLines(ctx, uri, MAX_WORDLIST_LINES))
            passFileName = displayName(ctx, uri) ?: "passwords.txt"
            loadingFile = false
        }
    }
    val pairsFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loadingFile = true
            val lines = readWordlistLines(ctx, uri, MAX_WORDLIST_LINES)
            wordlistPairs.clear(); wordlistPairs.addAll(lines.mapNotNull(::parsePairLine))
            pairsFileName = displayName(ctx, uri) ?: "credentials.txt"
            loadingFile = false
        }
    }

    val target = host.trim()
    val gated = authorizedHost == target && target.isNotEmpty()
    val report = reports[target]

    // Suggest protocols from the open ports the security scan already found, else offer all four.
    val openPorts = security[target]?.services?.map { it.port }?.toSet() ?: emptySet()
    val candidates = CredentialTester.candidates(openPorts).ifEmpty {
        AuthProto.values().map { it to it.defaultPort }
    }

    fun credsFor(proto: AuthProto): List<Credential> = when (mode) {
        Mode.DEFAULTS -> CredentialTester.DEFAULTS[proto].orEmpty()
        Mode.CUSTOM -> {
            val us = usernames.split(Regex("[\\s,]+")).filter { it.isNotBlank() }.ifEmpty { listOf("admin") }
            val ps = passwords.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            CredentialTester.cartesian(us, ps, attemptCap)
        }
        Mode.WORDLIST -> when (wordlistShape) {
            WordlistShape.PAIRS -> wordlistPairs.take(attemptCap)
            WordlistShape.SEPARATE -> CredentialTester.cartesian(wordlistUsers.ifEmpty { listOf("admin") }, wordlistPasswords, attemptCap)
        }
    }

    fun runTests() {
        if (!gated) return
        val chosen = candidates.filter { it.first in selected }.ifEmpty { candidates }
        job.job = scope.launch {
            val results = ArrayList<AuthTestResult>()
            try {
                chosen.forEachIndexed { i, (proto, port) ->
                    val creds = credsFor(proto)
                    step = "Testing ${proto.label} on :$port (${i + 1}/${chosen.size})"
                    val r = CredentialTester.run(
                        host = target, proto = proto, port = port, creds = creds,
                        delayMs = speed.delayMs, maxAttempts = attemptCap,
                        onAttempt = { done, total, _ -> progress = (i + (if (total == 0) 1f else done.toFloat() / total)) / chosen.size },
                        shouldStop = { !job.running },
                    )
                    results += r
                    vm.logActivity(target, "${proto.label} test",
                        (if (r.success) "credential found" else "no valid credential") + " · ${r.attempts} attempts" + (r.note?.let { " · $it" } ?: ""))
                }
                vm.saveActiveTest(ActiveTestReport(target, System.currentTimeMillis(), results))
                step = null
            } catch (e: CancellationException) {
                if (results.isNotEmpty()) vm.saveActiveTest(ActiveTestReport(target, System.currentTimeMillis(), results))
                step = "Stopped"; throw e
            } catch (e: Exception) {
                step = "Error: ${e.message}"
            }
        }
    }

    SubScreen("Active test", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            item {
                SectionCard {
                    OutlinedTextField(host, { host = it; if (authorizedHost != it.trim()) { authorizedHost = null; consentChecked = false } },
                        label = { Text("Target IP or host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }

            if (!gated) {
                item { AuthorizationGate(target, consentChecked, { consentChecked = it }) {
                    authorizedHost = target
                    vm.logActivity(target, "Authorized", "User confirmed ownership / authorization to actively test this target")
                } }
            } else {
                item {
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Text("Authorized to test $target", fontWeight = FontWeight.Medium)
                        }
                        TextButton(onClick = { authorizedHost = null; consentChecked = false }) { Text("Revoke") }
                    }
                }
                item {
                    SectionCard("What to test") {
                        Text("Services", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            candidates.forEach { (proto, port) ->
                                FilterChip(selected = proto in selected || selected.isEmpty(),
                                    onClick = { if (proto in selected) selected.remove(proto) else selected.add(proto) },
                                    label = { Text("${proto.label} :$port") })
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("Credentials", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(mode == Mode.DEFAULTS, { mode = Mode.DEFAULTS }, label = { Text("Vendor defaults") })
                            FilterChip(mode == Mode.CUSTOM, { mode = Mode.CUSTOM }, label = { Text("Custom list") })
                            FilterChip(mode == Mode.WORDLIST, { mode = Mode.WORDLIST }, label = { Text("Wordlist file") })
                        }
                        if (mode == Mode.CUSTOM) {
                            OutlinedTextField(usernames, { usernames = it }, label = { Text("Usernames (space or comma separated)") }, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(passwords, { passwords = it }, label = { Text("Passwords (one per line)") }, modifier = Modifier.fillMaxWidth().height(120.dp))
                        }
                        if (mode == Mode.WORDLIST) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(wordlistShape == WordlistShape.SEPARATE, { wordlistShape = WordlistShape.SEPARATE }, label = { Text("Username + password files") })
                                FilterChip(wordlistShape == WordlistShape.PAIRS, { wordlistShape = WordlistShape.PAIRS }, label = { Text("user:pass list") })
                            }
                            Spacer(Modifier.height(6.dp))
                            if (loadingFile) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Text("Reading file…", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (wordlistShape == WordlistShape.SEPARATE) {
                                WordlistFilePicker("Usernames file", userFileName, wordlistUsers.size,
                                    onPick = { userFileLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) },
                                    onClear = { userFileName = null; wordlistUsers.clear() })
                                Spacer(Modifier.height(6.dp))
                                WordlistFilePicker("Passwords file", passFileName, wordlistPasswords.size,
                                    onPick = { passFileLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) },
                                    onClear = { passFileName = null; wordlistPasswords.clear() })
                                if (wordlistUsers.isEmpty()) {
                                    Text("No usernames file chosen — \"admin\" will be used as the username.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                                }
                            } else {
                                WordlistFilePicker("Credential list (user:pass per line)", pairsFileName, wordlistPairs.size,
                                    onPick = { pairsFileLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) },
                                    onClear = { pairsFileName = null; wordlistPairs.clear() })
                            }
                            Text(
                                "Only the first $MAX_WORDLIST_LINES lines of each file are read, and the attempt limit below still applies on top.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (mode != Mode.DEFAULTS) {
                            Spacer(Modifier.height(4.dp))
                            Text("Attempt limit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ATTEMPT_CAPS.forEach { cap -> FilterChip(attemptCap == cap, { attemptCap = cap }, label = { Text("$cap") }) }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("Speed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Speed.values().forEach { sp -> FilterChip(speed == sp, { speed = sp }, label = { Text(sp.label) }) }
                        }
                    }
                }
                item {
                    SectionCard {
                        if (running) {
                            OutlinedButton(onClick = job::stop, Modifier.fillMaxWidth()) { Text("Stop") }
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        } else {
                            Button(onClick = ::runTests, modifier = Modifier.fillMaxWidth()) { Text("Run test") }
                        }
                        step?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                    }
                }
                if (report != null) item { ResultView(report) }
            }

            item {
                ListItem(
                    modifier = Modifier.clickable { vm.open(Screen.ActivityLog) },
                    leadingContent = { Icon(Icons.Filled.History, contentDescription = null) },
                    headlineContent = { Text("Activity log") },
                    supportingContent = { Text("Everything authorized and tested this session") },
                )
            }
            item {
                Text(
                    "Active testing attempts real logins against the target you authorize. Only use it on networks and devices you own or have written permission to test. Recovered credentials are shown for this session only and are never saved to the device.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun WordlistFilePicker(label: String, fileName: String?, lineCount: Int, onPick: () -> Unit, onClear: () -> Unit) {
    if (fileName == null) {
        OutlinedButton(onClick = onPick, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(label)
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(fileName, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                Text("$lineCount line" + (if (lineCount == 1) "" else "s") + (if (lineCount >= MAX_WORDLIST_LINES) " (capped)" else ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onClear) { Icon(Icons.Filled.Clear, contentDescription = "Remove $label") }
        }
    }
}

@Composable
private fun AuthorizationGate(target: String, checked: Boolean, onCheck: (Boolean) -> Unit, onAuthorize: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = Severity.HIGH.color(), modifier = Modifier.size(20.dp))
            Text("Authorization required", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Active testing will attempt to log in to " + (target.ifEmpty { "the target" }) + ". Do this only against systems you own or are explicitly authorized to test. Unauthorized access to computer systems is illegal in most countries.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(enabled = target.isNotEmpty()) { onCheck(!checked) }) {
            Checkbox(checked = checked, onCheckedChange = { onCheck(it) }, enabled = target.isNotEmpty())
            Text("I own, or have written permission to test, $target", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(4.dp))
        Button(onClick = onAuthorize, enabled = checked && target.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("Authorize this target")
        }
    }
}

@Composable
private fun ResultView(r: ActiveTestReport) {
    Column(verticalArrangement = Spacing) {
        r.results.forEach { res ->
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tag(if (res.success) "ACCESS" else "NO ACCESS", if (res.success) Severity.HIGH.color() else Severity.OK.color())
                    Text("${res.proto.label} :${res.port}", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                if (res.found != null) {
                    var reveal by remember(res) { mutableStateOf(false) }
                    Text("Valid credential found:", style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.xrmx.swoonnet.ui.Mono(if (reveal) res.found.shown else res.found.masked)
                        TextButton(onClick = { reveal = !reveal }) {
                            Icon(if (reveal) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(if (reveal) "Hide" else "Reveal")
                        }
                    }
                } else {
                    Text("No valid credential from ${res.attempts} attempt" + (if (res.attempts == 1) "" else "s") + ".", style = MaterialTheme.typography.bodyMedium)
                }
                res.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
    }
}

@Composable
fun ActivityLogScreen(vm: AppViewModel) {
    val log by vm.activityLog.collectAsState()
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    SubScreen("Activity log", vm::back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Spacing) {
            if (log.isEmpty()) {
                item { SectionCard { Text("Nothing yet. Authorizations and active tests from this session appear here.") } }
            }
            items(log) { e ->
                SectionCard {
                    Text("${e.action} · ${e.target}", fontWeight = FontWeight.Medium)
                    Text(e.detail, style = MaterialTheme.typography.bodyMedium)
                    Text(fmt.format(Date(e.time)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
