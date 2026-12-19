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
    LaunchedEffect(Unit) { load(); load89() }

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
            label = { Text("Quick capture") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        Button(enabled = busy.isEmpty() && captureText.isNotBlank(),
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp),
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
                        TextButton(enabled = busy.isEmpty(), onClick = {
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
                        TextButton(enabled = busy.isEmpty(), onClick = {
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
                    Button(enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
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
                label = { Text("Idea to draft, critique, merge") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            Button(enabled = busy.isEmpty() && ideaText.isNotBlank(),
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp),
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
                        TextButton(enabled = busy.isEmpty(), onClick = {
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
                    Button(enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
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
                    Button(enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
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
                    Button(enabled = busy.isEmpty(), shape = RoundedCornerShape(10.dp), onClick = {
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
    }
}
