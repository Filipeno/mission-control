package cz.filip.missioncontrol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.Extras
import cz.filip.missioncontrol.data.ExtrasData
import cz.filip.missioncontrol.data.BrainstormSession
import cz.filip.missioncontrol.data.LabStatus
import cz.filip.missioncontrol.data.Stage89
import cz.filip.missioncontrol.data.Stage89Parse
import cz.filip.missioncontrol.data.AdvisorData
import cz.filip.missioncontrol.data.ExtensionsData
import cz.filip.missioncontrol.data.Stage1115
import cz.filip.missioncontrol.data.BrowserData
import cz.filip.missioncontrol.data.HabitsData
import cz.filip.missioncontrol.data.Signer
import cz.filip.missioncontrol.data.TapSign
import cz.filip.missioncontrol.data.Stage1617
import cz.filip.missioncontrol.data.IdeasData
import cz.filip.missioncontrol.data.Stage18Data
import cz.filip.missioncontrol.data.Stage12184
import cz.filip.missioncontrol.data.Final23
import cz.filip.missioncontrol.data.Final23Data
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/*
 * Stage10 extras (More > Extras): quick capture -> inbox ->
 * brainstorm, timeline + known/unknown cost, morning/evening
 * digest, verification-gate results (read-only here; running a
 * gate is main/session on the daemon). Every tap shows pending
 * state until mc-pi answers.
 */
@Composable
fun ExtrasScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<ExtrasData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf("") }
    var captureText by remember { mutableStateOf("") }
    var digest by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var sessions by remember { mutableStateOf<List<BrainstormSession>>(emptyList()) }
    var lab by remember { mutableStateOf<LabStatus?>(null) }
    var ideaText by remember { mutableStateOf("") }
    var advisor by remember { mutableStateOf<AdvisorData?>(null) }
    var extensions by remember { mutableStateOf<ExtensionsData?>(null) }
    var projectText by remember { mutableStateOf("") }
    var browser by remember { mutableStateOf<BrowserData?>(null) }
    var habits by remember { mutableStateOf<HabitsData?>(null) }
    var siteText by remember { mutableStateOf("") }
    var ideas by remember { mutableStateOf<IdeasData?>(null) }
    var stage18 by remember { mutableStateOf<Stage18Data?>(null) }
    var ideaUrl by remember { mutableStateOf("") }
    var final23 by remember { mutableStateOf<Final23Data?>(null) }
    var proposalTitle by remember { mutableStateOf("") }

    fun load() {
        scope.launch {
            try {
                data = withContext(Dispatchers.IO) { Extras.load(ctx) }
                error = null
            } catch (e: ApiError) {
                if (e.code == 401) onLoggedOut() else error = e.message
            } catch (e: Exception) {
                error = e.message ?: "Extras unavailable"
            }
        }
    }
    fun load89() {
        scope.launch {
            try {
                sessions = withContext(Dispatchers.IO) { Stage89.sessions(ctx) }
                lab = withContext(Dispatchers.IO) { Stage89.lab(ctx) }
            } catch (e: Exception) {
                notice = "Stage 8/9 unavailable: ${e.message ?: "error"}"
            }
        }
    }
    fun load1115() {
        val project = projectText.trim()
        scope.launch {
            try {
                advisor = withContext(Dispatchers.IO) { Stage1115.advisor(ctx) }
                extensions = withContext(Dispatchers.IO) { Stage1115.extensions(ctx, project) }
            } catch (e: Exception) {
                notice = "Stage 11/15 unavailable: ${e.message ?: "error"}"
            }
        }
    }
    fun load1617() {
        scope.launch {
            try {
                browser = withContext(Dispatchers.IO) { Stage1617.browser(ctx) }
                habits = withContext(Dispatchers.IO) { Stage1617.habits(ctx) }
            } catch (e: Exception) {
                notice = "Stage 16/17 unavailable: ${e.message ?: "error"}"
            }
        }
    }
    fun load12184() {
        scope.launch {
            try {
                ideas = withContext(Dispatchers.IO) { Stage12184.ideas(ctx) }
                stage18 = withContext(Dispatchers.IO) { Stage12184.stage18(ctx) }
            } catch (e: Exception) {
                notice = "Stage 12/18 unavailable: ${e.message ?: "error"}"
            }
        }
    }
    fun loadFinal23() {
        scope.launch {
            try {
                final23 = withContext(Dispatchers.IO) { Final23.load(ctx) }
            } catch (e: Exception) {
                notice = "Final23 unavailable: ${e.message ?: "error"}"
            }
        }
    }
    LaunchedEffect(Unit) { load(); load89(); load1115(); load1617(); load12184(); loadFinal23() }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Extras", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Text("Capture → inbox → brainstorm · timeline + cost · digest · verify gate",
            color = Mc.Muted, fontSize = 12.sp)
        error?.let { Text(it, color = Mc.Muted, fontSize = 13.sp) }
        notice?.let { Text(it, color = Mc.Muted, fontSize = 13.sp) }

        OutlinedTextField(value = captureText, onValueChange = { captureText = it },
            label = { Text("Quick capture") }, modifier = Modifier.fillMaxWidth().mcTag("mc-extras-capture"), minLines = 2)
        Button(enabled = busy.isEmpty() && captureText.isNotBlank(),
            modifier = Modifier.fillMaxWidth().mcTag("mc-extras-capture-submit"), shape = RoundedCornerShape(10.dp),
            onClick = {
                busy = "capture"; notice = null
                val text = captureText.trim()
                scope.launch {
                    try {
                        val r = withContext(Dispatchers.IO) { Extras.capture(ctx, text) }
                        notice = if (r.optBoolean("deduped")) "Already in inbox." else "Captured to inbox."
                        captureText = ""; load()
                    } catch (e: Exception) {
                        notice = "Capture failed: ${e.message ?: "error"}"
                    }
                    busy = ""
                }
            }) { Text(if (busy == "capture") "Capturing…" else "Capture to inbox") }

        val d = data
        if (d == null && error == null) Text("Loading extras…", color = Mc.Muted, fontSize = 13.sp)
        if (d != null) {
            Text("INBOX", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (d.captures.isEmpty()) Text("Inbox empty.", color = Mc.Muted, fontSize = 13.sp)
            d.captures.forEach { c ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Mc.Card).padding(horizontal = 12.dp, vertical = 11.dp)) {
                    Text(c.text, color = Mc.Text, fontSize = 13.sp)
                    Text("${c.source} · ${c.status}", color = Mc.Muted, fontSize = 11.sp)
                    if (c.status == "inbox") Row {
                        TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-capture-brainstorm", c.id.toString())), enabled = busy.isEmpty(), onClick = {
                            busy = c.id
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { Extras.route(ctx, c.id, "brainstorm") }
                                    notice = "Routed to brainstorm."; load()
                                } catch (e: Exception) {
                                    notice = "Route failed: ${e.message ?: "error"}"
                                }
                                busy = ""
                            }
                        }) { Text(if (busy == c.id) "Routing…" else "Brainstorm") }
                        TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-capture-done", c.id.toString())), enabled = busy.isEmpty(), onClick = {
                            busy = c.id
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { Extras.route(ctx, c.id, "done") }
                                    load()
                                } catch (e: Exception) {
                                    notice = "Route failed: ${e.message ?: "error"}"
                                }
                                busy = ""
                            }
                        }) { Text("Done") }
                    }
                }
            }
            Text("TIMELINE + COST (24H)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(String.format(Locale.US, "Known cost $%.2f · %d cost-unknown rows (never invented)",
                d.knownCostUsd, d.unknownCostRows), color = Mc.Muted, fontSize = 12.sp)
            d.events.takeLast(20).reversed().forEach { e ->
                Text("${e.title}" + (e.costUsd?.let { String.format(Locale.US, " · $%.2f", it) }
                    ?: if (e.kind == "chat" || e.kind == "helper") " · cost unknown" else "") +
                    if (e.sideEffect) " · replay: view-only" else "",
                    color = Mc.Text, fontSize = 13.sp)
            }
            Text("DIGEST", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("morning" to "Morning", "evening" to "Evening").forEach { (kind, label) ->
                    Button(modifier = Modifier.mcTag(keyedTag("mc-extras-digest", kind)), enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
                        busy = kind
                        scope.launch {
                            try {
                                digest = withContext(Dispatchers.IO) { Extras.digest(ctx, kind) }
                            } catch (e: Exception) {
                                notice = "Digest failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == kind) "Loading…" else label) }
                }
            }
            if (digest.isNotBlank()) Text(digest, color = Mc.Text, fontSize = 13.sp)
            Text("VERIFICATION GATE", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (d.verifies.isEmpty()) Text("No gate runs yet — unknown, not pass.",
                color = Mc.Muted, fontSize = 13.sp)
            d.verifies.takeLast(5).reversed().forEach { v ->
                Text("${if (v.pass) "PASS" else "FAIL"} ${v.argv.joinToString(" ")} · exit ${v.exitCode ?: "—"}",
                    color = Mc.Text, fontSize = 13.sp)
            }
            Text("BRAINSTORM (STAGE 8)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = ideaText, onValueChange = { ideaText = it },
                label = { Text("Idea to draft, critique, merge") }, modifier = Modifier.fillMaxWidth().mcTag("mc-extras-idea"), minLines = 2)
            Button(enabled = busy.isEmpty() && ideaText.isNotBlank(),
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-brainstorm-start"), shape = RoundedCornerShape(10.dp),
                onClick = {
                    busy = "bs"; val idea = ideaText.trim()
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { Stage89.create(ctx, idea) }
                            notice = "Brainstorm started at intake."; ideaText = ""; load89()
                        } catch (e: Exception) {
                            notice = "Brainstorm failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "bs") "Starting…" else "Start brainstorm") }
            if (sessions.isEmpty()) Text("No brainstorm sessions yet.", color = Mc.Muted, fontSize = 13.sp)
            sessions.forEach { s ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Mc.Card).padding(horizontal = 12.dp, vertical = 11.dp)) {
                    Text(s.title, color = Mc.Text, fontSize = 13.sp)
                    Text("${s.stage} · ${s.entries} entries · ${s.participants.joinToString(", ")}",
                        color = Mc.Muted, fontSize = 11.sp)
                    if (s.plan.isNotBlank()) Text(s.plan, color = Mc.Text, fontSize = 12.sp)
                    Stage89Parse.nextStage(s.stage)?.let { next ->
                        TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-session-advance", s.id.toString())), enabled = busy.isEmpty(), onClick = {
                            busy = s.id
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { Stage89.advance(ctx, s.id, next) }
                                    notice = "Advanced to $next."; load89()
                                } catch (e: Exception) {
                                    notice = "Advance failed: ${e.message ?: "error"}"
                                }
                                busy = ""
                            }
                        }) { Text(if (busy == s.id) "Advancing…" else "→ $next") }
                    }
                }
            }
            Text("DEVICE LAB (STAGE 9)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            lab?.let { l ->
                Text("Ladder USB → Wi-Fi → companion (${l.companion}) · kill switch ${if (l.killed) "ON" else "off"} · AVD ${l.emulatorAvd}",
                    color = Mc.Muted, fontSize = 12.sp)
                if (l.devices.isEmpty()) Text("No devices on the ladder.", color = Mc.Muted, fontSize = 13.sp)
                l.devices.forEach { dev ->
                    Text("${dev.serial} · ${dev.transport} · ${dev.state}${if (dev.model.isNotBlank()) " · ${dev.model}" else ""}",
                        color = Mc.Text, fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(modifier = Modifier.mcTag("mc-extras-kill-switch"), enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
                        busy = "kill"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Stage89.kill(ctx, !l.killed) }
                                load89()
                            } catch (e: Exception) {
                                notice = "Kill switch failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "kill") "…" else if (l.killed) "Release kill (main only)" else "Engage kill switch") }
                    Button(modifier = Modifier.mcTag("mc-extras-emulator-start"), enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
                        busy = "emu"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Stage89.emulator(ctx, "start") }
                                notice = "Emulator start sent."; load89()
                            } catch (e: Exception) {
                                notice = "Emulator failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "emu") "Starting…" else "Start emulator") }
                    Button(modifier = Modifier.mcTag("mc-extras-screenshot"), enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
                        busy = "shot"
                        scope.launch {
                            try {
                                val r = withContext(Dispatchers.IO) { Stage89.screenshot(ctx) }
                                notice = "Screenshot: ${r.optString("path")} (${r.optInt("bytes")} B)"
                            } catch (e: Exception) {
                                notice = "Screenshot failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "shot") "Shooting…" else "Screenshot") }
                }
            }
        }
        Text("ADVISOR (STAGE 11)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(value = projectText, onValueChange = { projectText = it },
            label = { Text("Project name") }, modifier = Modifier.fillMaxWidth().mcTag("mc-extras-project"), singleLine = true)
        Button(enabled = busy.isEmpty() && projectText.isNotBlank(),
            modifier = Modifier.fillMaxWidth().mcTag("mc-extras-project-scan"), shape = RoundedCornerShape(10.dp),
            onClick = {
                busy = "scan"; val project = projectText.trim()
                scope.launch {
                    try {
                        advisor = withContext(Dispatchers.IO) { Stage1115.scan(ctx, project) }
                        extensions = withContext(Dispatchers.IO) {
                            Stage1115.extensions(ctx, project)
                        }
                        notice = "Advisor scan done for $project."
                    } catch (e: Exception) {
                        notice = "Scan failed: ${e.message ?: "error"}"
                    }
                    busy = ""
                }
            }) { Text(if (busy == "scan") "Scanning…" else "Scan project") }
        val adv = advisor
        if (adv == null) Text("Loading advisor…", color = Mc.Muted, fontSize = 13.sp)
        if (adv != null) {
            if (adv.whatsnew.due || adv.whatsnew.items.isNotEmpty())
                Text("What's new${if (adv.whatsnew.due) " (due)" else ""}" +
                    (if (adv.whatsnew.lastScan.isNotBlank())
                        " · last scan ${adv.whatsnew.lastScan}" else "") +
                    adv.whatsnew.items.joinToString("") { "\n· $it" },
                    color = Mc.Muted, fontSize = 12.sp)
            adv.projects.forEach { p ->
                TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-project-pick", p.name)), enabled = busy.isEmpty(), onClick = { projectText = p.name }) {
                    Text("${p.name}${if (p.hasExtension) " · extension" else ""}" +
                        (if (p.path.isNotBlank()) " · ${p.path}" else ""))
                }
            }
            if (adv.suggestions.isEmpty())
                Text("No advisor suggestions yet — scan a project.", color = Mc.Muted, fontSize = 13.sp)
            adv.suggestions.forEach { s ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Mc.Card).padding(horizontal = 12.dp, vertical = 11.dp)) {
                    Text(s.title.ifBlank { s.kind }, color = Mc.Text, fontSize = 13.sp)
                    Text(listOf(s.project, s.kind, s.status, s.source)
                        .filter { it.isNotBlank() }.joinToString(" · ") +
                        (if (s.expectedSaving.isNotBlank()) " · saves ${s.expectedSaving}" else ""),
                        color = Mc.Muted, fontSize = 11.sp)
                    if (s.reason.isNotBlank()) Text(s.reason, color = Mc.Text, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (s.status == "applied") {
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-suggestion-undo", s.id.toString())), enabled = busy.isEmpty(), onClick = {
                                busy = "undo:${s.id}"
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Stage1115.undo(ctx, s.id) }
                                        notice = "Undone: ${s.title}"; load1115()
                                    } catch (e: Exception) {
                                        notice = "Undo failed: ${e.message ?: "error"}"
                                    }
                                    busy = ""
                                }
                            }) { Text(if (busy == "undo:${s.id}") "Undoing…" else "Undo") }
                        } else {
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-suggestion-apply", s.id.toString())), enabled = busy.isEmpty(), onClick = {
                                busy = "apply:${s.id}"
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Stage1115.apply(ctx, s.id) }
                                        notice = "Applied: ${s.title}"; load1115()
                                    } catch (e: Exception) {
                                        notice = "Apply failed: ${e.message ?: "error"}"
                                    }
                                    busy = ""
                                }
                            }) { Text(if (busy == "apply:${s.id}") "Applying…" else "Apply") }
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-suggestion-dismiss", s.id.toString())), enabled = busy.isEmpty(), onClick = {
                                busy = "dismiss:${s.id}"
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Stage1115.dismiss(ctx, s.id) }
                                        notice = "Dismissed: ${s.title}"; load1115()
                                    } catch (e: Exception) {
                                        notice = "Dismiss failed: ${e.message ?: "error"}"
                                    }
                                    busy = ""
                                }
                            }) { Text(if (busy == "dismiss:${s.id}") "Dismissing…" else "Dismiss") }
                        }
                    }
                }
            }
            if (adv.applied.isNotEmpty())
                Text("Applied: " + adv.applied.joinToString(", "),
                    color = Mc.Muted, fontSize = 12.sp)
        }
        Text("EXTENSIONS (STAGE 15)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val exts = extensions
        if (exts == null) Text("Loading extensions…", color = Mc.Muted, fontSize = 13.sp)
        if (exts != null) {
            if (exts.extensions.isEmpty())
                Text("No extensions for this project yet.", color = Mc.Muted, fontSize = 13.sp)
            exts.extensions.forEach { e ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Mc.Card).padding(horizontal = 12.dp, vertical = 11.dp)) {
                    Text("${e.name}${if (e.version.isNotBlank()) " ${e.version}" else ""}",
                        color = Mc.Text, fontSize = 13.sp)
                    val meta = listOf(
                        e.project.takeIf { it.isNotBlank() },
                        e.panels.takeIf { it.isNotEmpty() }?.joinToString(", ", "panels: "),
                        e.connectors.takeIf { it.isNotEmpty() }?.joinToString(", ", "connectors: "),
                        e.checks.takeIf { it.isNotEmpty() }?.joinToString(", ", "checks: "),
                    ).filterNotNull().joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, color = Mc.Muted, fontSize = 11.sp)
                    if (e.error.isNotBlank()) Text(e.error, color = Mc.Muted, fontSize = 12.sp)
                    e.tools.forEach { tool ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${tool.name}" +
                                (if (tool.description.isNotBlank()) " — ${tool.description}" else ""),
                                color = Mc.Text, fontSize = 12.sp,
                                modifier = Modifier.weight(1f))
                            val runProject = e.project.ifBlank { projectText.trim() }
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-tool-run", "${e.name}-${tool.name}")), enabled = busy.isEmpty() && runProject.isNotBlank(),
                                onClick = {
                                    busy = "run:${e.name}/${tool.name}"
                                    scope.launch {
                                        try {
                                            val r = withContext(Dispatchers.IO) {
                                                Stage1115.run(ctx, runProject, tool.name)
                                            }
                                            notice = r.optString("output")
                                                .ifBlank { r.optString("detail") }
                                                .ifBlank { "Ran ${tool.name}." }
                                        } catch (ex: Exception) {
                                            notice = "Run failed: ${ex.message ?: "error"}"
                                        }
                                        busy = ""
                                    }
                                }) {
                                Text(if (busy == "run:${e.name}/${tool.name}") "Running…" else "Run")
                            }
                        }
                    }
                }
            }
            if (exts.promotions.isNotEmpty())
                Text("Promotions: " + exts.promotions.joinToString(", "),
                    color = Mc.Muted, fontSize = 12.sp)
        }
        Text("AGENT BROWSER (STAGE 16)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val br = browser
        if (br == null) Text("Loading agent browser…", color = Mc.Muted, fontSize = 13.sp)
        if (br != null) {
            Text((if (br.running) "Running" else "Stopped") +
                " · vault " + (if (br.vaultReady) "ready" else "locked (one-time sign-in owed)") +
                (if (br.takeover) " · takeover ON (agents paused)" else ""),
                color = Mc.Muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(modifier = Modifier.mcTag("mc-extras-browser-start"), enabled = busy.isEmpty(), onClick = {
                    busy = "browser-start"
                    scope.launch {
                        try {
                            browser = withContext(Dispatchers.IO) { Stage1617.start(ctx, "") }
                            notice = "Agent browser started."
                        } catch (e: Exception) {
                            notice = "Start failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "browser-start") "Starting…" else "Start") }
                TextButton(modifier = Modifier.mcTag("mc-extras-browser-takeover"), enabled = busy.isEmpty(), onClick = {
                    busy = "takeover"
                    scope.launch {
                        try {
                            browser = withContext(Dispatchers.IO) { Stage1617.takeover(ctx, !br.takeover) }
                            notice = if (br.takeover) "Takeover ended." else "Takeover on — agents paused."
                        } catch (e: Exception) {
                            notice = "Takeover failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "takeover") "…" else if (br.takeover) "End takeover" else "Take over") }
            }
            br.tabs.forEach { tab ->
                Text("${tab.title.ifBlank { tab.url }}${if (tab.filled) " · password filled" else ""}",
                    color = Mc.Text, fontSize = 12.sp)
            }
            OutlinedTextField(value = siteText, onValueChange = { siteText = it },
                label = { Text("Login site (example.com)") },
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-site"), singleLine = true)
            Button(enabled = busy.isEmpty() && siteText.isNotBlank(),
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-browser-login"), shape = RoundedCornerShape(10.dp),
                onClick = {
                    busy = "login"; val site = siteText.trim()
                    scope.launch {
                        try {
                            val status = withContext(Dispatchers.IO) { Stage1617.login(ctx, site) }
                            notice = "login $site: $status"
                            load1617()
                        } catch (e: Exception) {
                            notice = "Login failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "login") "Filling…" else "browser.login") }
            br.pending.forEach { site ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$site needs fingerprint (first fill)", color = Mc.Text,
                        fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-site-approve", site)), enabled = busy.isEmpty(), onClick = {
                        val act = ctx as? FragmentActivity
                        if (act == null) {
                            notice = "Fingerprint prompt unavailable here."
                        } else {
                            busy = "approve:$site"
                            val ts = System.currentTimeMillis() / 1000
                            Signer.sign(act, "First fill for $site", TapSign.browserMessage(site, ts), "H") { sig, err ->
                                if (sig == null) {
                                    notice = "Fingerprint not confirmed: ${err ?: "cancelled"}"
                                    busy = ""
                                } else {
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { Stage1617.approve(ctx, site, ts, sig) }
                                            notice = "$site trusted. Retry login."
                                            load1617()
                                        } catch (e: Exception) {
                                            notice = "Approve failed: ${e.message ?: "error"}"
                                        }
                                        busy = ""
                                    }
                                }
                            }
                        }
                    }) { Text(if (busy == "approve:$site") "Approving…" else "Approve") }
                }
            }
            br.trusted.forEach { site ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Trusted: $site", color = Mc.Muted, fontSize = 12.sp,
                        modifier = Modifier.weight(1f))
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-site-revoke", site)), enabled = busy.isEmpty(), onClick = {
                        busy = "revoke:$site"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Stage1617.revoke(ctx, site) }
                                notice = "Revoked $site."
                                load1617()
                            } catch (e: Exception) {
                                notice = "Revoke failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "revoke:$site") "Revoking…" else "Revoke") }
                }
            }
            br.log.takeLast(5).reversed().forEach { l ->
                Text("${l.site} · ${l.result}", color = Mc.Muted, fontSize = 11.sp)
            }
        }
        Text("HABIT MINER (STAGE 17)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val hb = habits
        if (hb == null) Text("Loading habits…", color = Mc.Muted, fontSize = 13.sp)
        if (hb != null) {
            if (hb.candidates.isEmpty())
                Text("No 3× habits yet.", color = Mc.Muted, fontSize = 13.sp)
            hb.candidates.forEach { c ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Mc.Card).padding(horizontal = 12.dp, vertical = 11.dp)) {
                    Text("${c.become} · ${c.count}× · ${c.status}", color = Mc.Text, fontSize = 13.sp)
                    Text(c.steps.joinToString(" → "), color = Mc.Muted, fontSize = 12.sp)
                    if (c.uses > 0)
                        Text("Used ${c.uses}× · saved ${c.tokensSaved} tokens, ${c.toolCallsSaved} calls",
                            color = Mc.Muted, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (c.status == "candidate") {
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-habit-build", c.id.toString())), enabled = busy.isEmpty(), onClick = {
                                busy = "habit-build:${c.id}"
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Stage1617.build(ctx, c.id) }
                                        notice = "Built ${c.become} draft."
                                        load1617()
                                    } catch (e: Exception) {
                                        notice = "Build failed: ${e.message ?: "error"}"
                                    }
                                    busy = ""
                                }
                            }) { Text(if (busy == "habit-build:${c.id}") "Building…" else "Build") }
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-habit-dismiss", c.id.toString())), enabled = busy.isEmpty(), onClick = {
                                busy = "habit-dismiss:${c.id}"
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Stage1617.dismiss(ctx, c.id) }
                                        load1617()
                                    } catch (e: Exception) {
                                        notice = "Dismiss failed: ${e.message ?: "error"}"
                                    }
                                    busy = ""
                                }
                            }) { Text("Dismiss") }
                        }
                        if (c.status == "built") {
                            TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-habit-use", c.id.toString())), enabled = busy.isEmpty(), onClick = {
                                busy = "habit-use:${c.id}"
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Stage1617.use(ctx, c.id) }
                                        notice = "Savings counter moved."
                                        load1617()
                                    } catch (e: Exception) {
                                        notice = "Use failed: ${e.message ?: "error"}"
                                    }
                                    busy = ""
                                }
                            }) { Text(if (busy == "habit-use:${c.id}") "Recording…" else "Record use") }
                        }
                    }
                }
            }
            if (hb.report.isNotBlank())
                Text(hb.report, color = Mc.Muted, fontSize = 12.sp)
        }

        Text("IDEAS INBOX (STAGE 12)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val idata = ideas
        if (idata == null) Text("Loading ideas…", color = Mc.Muted, fontSize = 13.sp)
        if (idata != null) {
            Text("${idata.total} ideas · 0-token fetch · needs_tool ${idata.needsTool}",
                color = Mc.Muted, fontSize = 12.sp)
            OutlinedTextField(value = ideaUrl, onValueChange = { ideaUrl = it },
                label = { Text("TikTok / shared link") },
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-idea-url"), singleLine = true)
            Button(enabled = busy.isEmpty() && ideaUrl.isNotBlank(),
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-idea-add"), shape = RoundedCornerShape(10.dp),
                onClick = {
                    busy = "idea-add"; val url = ideaUrl.trim()
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { Stage12184.add(ctx, url) }
                            notice = "Idea added."; ideaUrl = ""; load12184()
                        } catch (e: Exception) {
                            notice = "Add failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "idea-add") "Adding…" else "Add idea") }
            idata.ideas.forEach { idea ->
                Text("${idea.title.ifBlank { idea.url }} · ${idea.kind}/${idea.state}" +
                    if (idea.toolStatus == "needs_tool") " · needs_tool: ${idea.toolReason}" else "",
                    color = Mc.Text, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Keep" to "keep", "Skip" to "skip",
                        "Needs Filip" to "needs", "Process" to "process",
                        "Route" to "route").forEach { (label, verb) ->
                        TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-idea-$verb", idea.id.toString())), enabled = busy.isEmpty(), onClick = {
                            busy = "idea-$verb:${idea.id}"
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        when (verb) {
                                            "keep" -> Stage12184.keep(ctx, idea.id)
                                            "skip" -> Stage12184.skip(ctx, idea.id)
                                            "needs" -> Stage12184.needsFilip(ctx, idea.id)
                                            "route" -> Stage12184.route(ctx, idea.id)
                                            else -> Stage12184.process(ctx, idea.id)
                                        }
                                    }
                                    load12184()
                                } catch (e: Exception) {
                                    notice = "$label failed: ${e.message ?: "error"}"
                                }
                                busy = ""
                            }
                        }) { Text(if (busy == "idea-$verb:${idea.id}") "…" else label) }
                    }
                }
            }
        }
        Text("HARDENING + LEDGER (STAGE 18)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val s18 = stage18
        if (s18 == null) Text("Loading hardening…", color = Mc.Muted, fontSize = 13.sp)
        if (s18 != null) {
            Text("Needs badge (all): ${s18.needsCount} · doctor ${if (s18.doctorOk) "ok" else "check"} · daemon RAM ${s18.ramMb} MB",
                color = Mc.Muted, fontSize = 12.sp)
            s18.ledger.forEach { row ->
                Text("${row.provider}: ${row.entries} entries · ${row.totalTokens} tokens · cost " +
                    (row.costKnown?.toString() ?: "unknown") +
                    if (row.costComplete) "" else " (partial)",
                    color = Mc.Text, fontSize = 12.sp)
            }
            s18.inbox.filter { !it.acked }.forEach { job ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(job.title, color = Mc.Text, fontSize = 12.sp,
                        modifier = Modifier.weight(1f))
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-inbox-ack", job.id.toString())), enabled = busy.isEmpty(), onClick = {
                        busy = "inbox-ack:${job.id}"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Stage12184.ack(ctx, job.id) }
                                load12184()
                            } catch (e: Exception) {
                                notice = "Ack failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "inbox-ack:${job.id}") "…" else "Ack") }
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-inbox-reask", job.id.toString())), enabled = busy.isEmpty(), onClick = {
                        busy = "inbox-reask:${job.id}"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Stage12184.reask(ctx, job.id) }
                                notice = "Re-asked."; load12184()
                            } catch (e: Exception) {
                                notice = "Re-ask failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "inbox-reask:${job.id}") "…" else "Re-ask") }
                }
            }
            s18.checks.forEach { check ->
                Text("${check.status} · ${check.name} · ${check.detail}",
                    color = Mc.Muted, fontSize = 12.sp)
            }
            Text("SUBAGENTS (FI-9)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("running ${s18.subRunning} · done ${s18.subDone} · failed ${s18.subFailed} · stale ${s18.subStale}",
                color = Mc.Muted, fontSize = 12.sp)
            if (s18.subagents.isEmpty())
                Text("No subagents registered yet.", color = Mc.Muted, fontSize = 12.sp)
            s18.subagents.take(20).forEach { n ->
                Text("${"— ".repeat(n.depth)}${n.label} · ${n.status}" +
                    (if (n.orphan) " · orphan" else "") +
                    (if (n.note.isNotBlank()) " · ${n.note}" else ""),
                    color = Mc.Text, fontSize = 12.sp)
            }
            Text("LAYERED MEMORY (FI-6)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("${s18.memoryTotal} entries · ${s18.memoryPinned} pinned",
                color = Mc.Muted, fontSize = 12.sp)
            if (s18.memory.isEmpty())
                Text("No layered-memory entries yet.", color = Mc.Muted, fontSize = 12.sp)
            s18.memory.take(15).forEach { m ->
                Text("${m.title} · ${m.scope}" +
                    (if (m.project.isNotBlank()) "/${m.project}" else "") +
                    (if (m.pinned) " · pinned" else "") +
                    (if (m.body.isNotBlank()) " — ${m.body}" else ""),
                    color = Mc.Text, fontSize = 12.sp)
            }
        }


        Text("PARITY, WATCHDOG, CARETAKER, BACKUPS (FINAL23)", color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val f23 = final23
        if (f23 == null) Text("Loading parity/watchdog…", color = Mc.Muted, fontSize = 13.sp)
        if (f23 != null) {
            Text("${f23.gaps.size} parity gaps · ${f23.stuckCount} stuck · unknown stays unknown",
                color = Mc.Muted, fontSize = 12.sp)
            Button(enabled = busy.isEmpty(), modifier = Modifier.fillMaxWidth().mcTag("mc-extras-f23-probe"),
                shape = RoundedCornerShape(10.dp), onClick = {
                    busy = "f23-probe"
                    scope.launch {
                        try {
                            val route = withContext(Dispatchers.IO) { Final23.probe(ctx) }
                            notice = "Gemini route: $route (probe, not live proof)"
                        } catch (e: Exception) {
                            notice = "Probe failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "f23-probe") "Probing…" else "Probe engines") }
            f23.gaps.take(20).forEach { g ->
                Text("${g.engine} ${g.feature}: ${g.state} — ${g.note}",
                    color = Mc.Text, fontSize = 12.sp)
            }
            f23.watchdog.forEach { w ->
                Text("${w.serviceId}: ${w.state} · ${w.action}" +
                    if (w.lastAt.isBlank()) " · never reported" else " · ${w.lastAt}",
                    color = Mc.Muted, fontSize = 12.sp)
            }
            OutlinedTextField(value = proposalTitle, onValueChange = { proposalTitle = it },
                label = { Text("Caretaker proposal (mc-desk)") },
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-proposal"), singleLine = true)
            Button(enabled = busy.isEmpty() && proposalTitle.isNotBlank(),
                modifier = Modifier.fillMaxWidth().mcTag("mc-extras-f23-proposal"), shape = RoundedCornerShape(10.dp),
                onClick = {
                    busy = "f23-proposal"; val title = proposalTitle.trim()
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { Final23.proposalAdd(ctx, "mc-desk", title) }
                            notice = "Proposal recorded (never auto-applies)."
                            proposalTitle = ""; loadFinal23()
                        } catch (e: Exception) {
                            notice = "Proposal failed: ${e.message ?: "error"}"
                        }
                        busy = ""
                    }
                }) { Text(if (busy == "f23-proposal") "Recording…" else "Record proposal") }
            f23.proposals.forEach { pr ->
                Text("${pr.title} · ${pr.project}/${pr.kind} · ${pr.state} · canary ${pr.canary}",
                    color = Mc.Text, fontSize = 12.sp)
            }
            if (f23.backups.isEmpty())
                Text("No backups yet — restore unproven.", color = Mc.Muted, fontSize = 12.sp)
            f23.backups.forEach { b ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${b.id} · ${b.files} files · ${if (b.verified) "verified" else "NOT verified"}" +
                        " · restore ${b.restoreTest.ifBlank { "not tested" }}",
                        color = Mc.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-extras-backup-verify", b.id.toString())), enabled = busy.isEmpty(), onClick = {
                        busy = "f23-verify:${b.id}"
                        scope.launch {
                            try {
                                val ok = withContext(Dispatchers.IO) { Final23.backupVerify(ctx, b.id) }
                                notice = if (ok) "Backup verified." else "Backup NOT verified."
                                loadFinal23()
                            } catch (e: Exception) {
                                notice = "Verify failed: ${e.message ?: "error"}"
                            }
                            busy = ""
                        }
                    }) { Text(if (busy == "f23-verify:${b.id}") "…" else "Verify") }
                }
            }
        }


    }
}
