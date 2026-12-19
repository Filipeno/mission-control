package cz.filip.missioncontrol.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskCommand
import cz.filip.missioncontrol.data.DeskCommands
import cz.filip.missioncontrol.data.DeskQueuedItem
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Checkpoints
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.Signer
import cz.filip.missioncontrol.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val MicIconS: androidx.compose.ui.graphics.vector.ImageVector = androidx.compose.ui.graphics.vector.ImageVector.Builder("mic", 24.dp, 24.dp, 24f, 24f).addPath(
    pathData = androidx.compose.ui.graphics.vector.addPathNodes("M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z"),
    fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
).build()

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/**
 * Sign "[msg]|ts" at [tier], then POST [body] + ts + sig to [path]. Tier "0" (every everyday
 * action) sends unsigned with no prompt; only tier "H" (gate-config) prompts. Registers the
 * signing key first if mc-pi has none. Calls [done] on the main thread with null (ok) or an error.
 */
fun signedPost(ctx: Context, title: String, msg: String, path: String, body: JSONObject, hasKey0: Boolean, tier: String = "H", done: (String?) -> Unit) =
    signedPostEx(ctx, title, msg, path, body, hasKey0, {}, tier, done)

/**
 * Like [signedPost], but calls [onSigned] (main thread) the moment the tap is accepted, before the Pi has answered: update the UI there.
 * [tier]: "0" not signed at all (everyday, Filip 2026-12-18); "H" a fingerprint prompt every time (gate-config only);
 * "M" the 5-minute window (no everyday caller left). mc-pi checks it again.
 */
fun signedPostEx(ctx: Context, title: String, msg: String, path: String, body: JSONObject, hasKey0: Boolean, onSigned: () -> Unit,
                 tier: String = "H", done: (String?) -> Unit) {
    val hasKey = hasKey0 && !Signer.needsRegister(ctx)
    val act = ctx as? FragmentActivity ?: return done("no activity")
    val scope = kotlinx.coroutines.MainScope()
    val ts = System.currentTimeMillis() / 1000
    if (tier == "0") {
        onSigned()
        scope.launch {
            try { withContext(Dispatchers.IO) { Api.post(ctx, path, body) }; done(null) }
            catch (e: ApiError) { done(e.message ?: "error") }
        }
        return
    }
    scope.launch {
        if (!hasKey) {
            try { withContext(Dispatchers.IO) { Signer.register(ctx) } } catch (e: Exception) {
                done(if ("biometric" in (e.message ?: "").lowercase() || e is IllegalStateException) "Set up a fingerprint on this phone first."
                     else "Could not register the fingerprint key: ${e.message}"); return@launch
            }
        }
        Signer.sign(act, title, "$msg|$ts", tier) { sig, err ->
            if (sig == null) { done(err ?: "cancelled"); return@sign }
            onSigned()
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { Api.post(ctx, path, body.put("ts", ts).put("sig", sig)) }
                    done(null)
                } catch (e: ApiError) {
                    if (e.code == 403 && tier == "M") Signer.forgetWindowKey(ctx)      // re-vouch the window key next time
                    if (e.code == 403 && e.message?.contains("key") == true) runCatching { withContext(Dispatchers.IO) { Signer.register(ctx) } }
                    done(e.message ?: "error")
                }
            }
        }
    }
}

/** Mirrors mc-pi's tiers.answer_tier (mc-pi checks it again): allow, deny and answer are
 * all tier "0" (one tap, Filip 2026-12-17). */
fun gateTier(g: JSONObject?, decision: String, payload: String): String = when (decision) {
    "allow", "deny", "answer" -> "0"
    else -> "H"
}


/** Unix seconds -> "now", "5 min ago", "3 h ago", else the clock. */
fun sinceText(t: Double): String {
    val s = System.currentTimeMillis() / 1000 - t.toLong()
    return when { s < 60 -> "now"; s < 3600 -> "${s / 60} min ago"; s < 6 * 3600 -> "${s / 3600} h ago"; else -> clock(t) }
}

fun stateChip(state: String): Pair<String, Color> = when (state.lowercase()) {
    "waiting", "needs_you", "needs-you" -> "Needs you" to Mc.Warn
    "working", "running", "busy" -> "Working" to Mc.Accent
    "error", "failed" -> "Error" to Mc.Bad
    else -> "Idle" to Mc.Idle
}

/** Claude sessions block of the Claude tab: requests on top, then the live sessions. */
/** The Asks (gates, proposals) go to the Needs tab, the session rows to Chats. */
enum class SessionPart { All, Asks, Sessions }

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SessionList(s: JSONObject, onOpen: (String) -> Unit, onConfig: () -> Unit, part: SessionPart = SessionPart.All) {
    val sessions = s.optJSONArray("sessions").objs()
    val gates = s.optJSONArray("gates").objs()
    val props = s.optJSONArray("proposals").objs()
    val needs = gates.map { it.optString("session_id") }.toSet() + props.map { it.optString("session_id") }.toSet()
    if (!s.optBoolean("fresh")) Text("The PC is not reporting sessions right now (asleep or helper off).", color = Mc.Warn, fontSize = 13.sp)
    if (part != SessionPart.Sessions && (gates.isNotEmpty() || props.isNotEmpty())) {
        Label("Asks you · ${gates.size + props.size}", Mc.Warn)
        gates.forEach { g ->
            // An app card whose PC session is not in the live list opens on its own (the Pi serves it by its gate id).
            McCard(onClick = { onOpen(g.optString("session_id").ifBlank { g.optString("id") }) }) {
                Label(when (g.optString("kind")) { "question" -> "Question"; "plan" -> "Plan"; "appcard" -> "Claude app card · ${toolShort(g.optString("tool"))}"
                    else -> "Permission · ${g.optString("tool")}" }, Mc.Warn)
                Text(g.optString("summary"), color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                Text(g.optString("session"), color = Mc.Muted, fontSize = 13.sp)
            }
        }
        props.forEach { p ->
            McCard(onClick = { onOpen(p.optString("session_id")) }) {
                Label("New session", Mc.Warn)
                Text(p.optString("title"), color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                Text(p.optString("session"), color = Mc.Muted, fontSize = 13.sp)
            }
        }
    }
    if (part == SessionPart.Asks) {
        val cfg0 = s.optJSONObject("gate_config") ?: JSONObject()
        Text("Auto-approve: " + (if (cfg0.optString("auto") == "readonly") "read-only tools" else "nothing") + " · change",
            color = Mc.Accent, fontSize = 13.sp, modifier = Modifier.heightIn(min = 48.dp).clickable(onClick = onConfig).padding(vertical = 12.dp))
        return
    }
    Label("Claude sessions · ${sessions.size}")
    if (sessions.isEmpty()) Text("No Claude session is running.", color = Mc.Muted, fontSize = 14.sp)
    val sorted = sessions.sortedWith(compareBy<JSONObject>({ if (it.optString("id") in needs) 0 else when (it.optString("state")) { "waiting" -> 1; "working" -> 2; else -> 3 } },
        { -it.optDouble("updated", 0.0) }))
    var all by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var pin by remember { mutableStateOf(cz.filip.missioncontrol.widget.SessionWidget.pin(ctx)) }
    val active = sorted.count { it.optString("id") in needs || it.optString("state") != "idle" }
    val shown = if (all) sorted else sorted.take(maxOf(active + 3, 5))
    Column {
        shown.forEachIndexed { i, x ->
            val (chip, color) = if (x.optString("id") in needs) "Asks you" to Mc.Warn else stateChip(x.optString("state"))
            val pinned = x.optString("id") == pin
            Row(Modifier.fillMaxWidth().combinedClickable(onClick = { onOpen(x.optString("id")) }, onLongClick = {
                // Long-press pins this session to the home-screen session widget (press again to unpin).
                pin = if (pinned) "" else x.optString("id")
                cz.filip.missioncontrol.widget.SessionWidget.setPin(ctx, pin)
                Toast.makeText(ctx, if (pinned) "Unpinned from the widget" else "Pinned to the session widget", Toast.LENGTH_SHORT).show()
            }).padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 6.dp).size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text((if (pinned) "📌 " else "") + x.optString("title"), color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(chip, color = if (color == Mc.Idle) Mc.Muted else color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                    x.optString("last").takeIf { it.isNotBlank() }?.let { Text(it, color = Mc.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Text(x.optString("cwd").substringAfterLast('\\') + (x.optDouble("updated", 0.0).takeIf { it > 0 }?.let { " · ${sinceText(it)}" } ?: ""),
                        color = Mc.Idle, fontSize = 12.sp)
                }
            }
            if (i < shown.size - 1) HorizontalDivider(color = Mc.Border)
        }
        if (sorted.size > shown.size || all) Text(if (all) "Show fewer" else "Show ${sorted.size - shown.size} more idle sessions",
            color = Mc.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().clickable { all = !all }.padding(vertical = 12.dp))
    }
    val cfg = s.optJSONObject("gate_config") ?: JSONObject()
    Text("Auto-approve: " + (if (cfg.optString("auto") == "readonly") "read-only tools" else "nothing") + " · change",
        color = Mc.Accent, fontSize = 13.sp, modifier = Modifier.heightIn(min = 48.dp).clickable(onClick = onConfig).padding(vertical = 12.dp))
}

/** Dialog to change what the phone gate auto-approves (needs the fingerprint). */
@Composable
fun GateConfigDialog(current: String, hasKey: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(onDismissRequest = onClose, containerColor = Mc.Card,
        title = { Text("Auto-approve") },
        text = { Text("Changing this needs your fingerprint. Which permission requests may Claude allow automatically, without asking you? Questions are never answered automatically.\n\nNow: " +
            if (current == "readonly") "read-only tools (Read, Glob, Grep, LS)" else "nothing") },
        confirmButton = {
            val next = if (current == "readonly") "none" else "readonly"
            TextButton(onClick = {
                signedPostEx(ctx, "Auto-approve: $next", "gate-config|$next|1", "/api/gate/config", JSONObject().put("auto", next).put("enabled", true), hasKey,
                    onSigned = { Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show(); onClose() }, tier = "H") { err ->
                    if (err != null) { Toast.makeText(ctx, "Not saved: $err", Toast.LENGTH_LONG).show(); onClose() }
                }
            }) { Text(if (current == "readonly") "Ask for everything" else "Allow read-only tools") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } })
}

/**
 * One open session, Variant A (Claude flat, round 6h): the user's messages are pills on the
 * right, the AI's text is flat full-width with no bubble or border, thinking/tool rows are
 * collapsed "▸ …" lines that expand on tap, and elapsed times tick every second while work
 * runs. [desk] is the mc-desk summary the chat was opened from (header fallback when the
 * session overlay has no model/context yet); [autoToggle] renders the compact AUTO pill in
 * the header for mc-desk chats and nothing otherwise. All new row/session fields
 * (detail/started_at/elapsed_ms/running/status, model/context_pct/agent) are optional:
 * an old daemon/Pi simply shows less, never a crash or an invented value.
 */
@Composable
fun SessionView(sid: String, hasKey: Boolean, onBack: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier,
                desk: DeskChatSummary? = null,
                autoToggle: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    // Composer draft per chat (D03): restored from the phone's store, written back on every
    // change below, so rotation, a tab switch or process death never loses typed text.
    var text by rememberSaveable(sid) { mutableStateOf(Store.draft(ctx, sid)) }
    LaunchedEffect(sid, text) { Store.setDraft(ctx, sid, text) }
    var sendBusy by remember { mutableStateOf(false) }           // composer send only; gates never block it (D09)
    // Per-card pending (D09): key -> verb/side of the tap in flight on that one card. Answering
    // one gate disables only that card; the composer and every other card stay usable.
    val pending = remember { mutableStateOf<Map<String, CardPending>>(emptyMap()) }
    fun beginCard(key: String, verb: String, side: PendingSide): Boolean {
        val next = beginPending(pending.value, key, CardPending(verb, side)) ?: return false
        pending.value = next; return true
    }
    fun endCard(key: String) { pending.value = endPending(pending.value, key) }
    // Gates / proposals answered here: hidden at once, and kept across rotation (D03).
    var goneRaw by rememberSaveable(sid) { mutableStateOf("") }
    val gone = goneRaw.split("\n").filter { it.isNotEmpty() }.toSet()
    fun markGone(key: String) {
        val cur = goneRaw.split("\n").filter { it.isNotEmpty() }.toSet()
        if (key !in cur) goneRaw = (cur + key).joinToString("\n")
    }
    fun unmarkGone(key: String) {
        goneRaw = goneRaw.split("\n").filter { it.isNotEmpty() && it != key }.joinToString("\n")
    }
    // Messages typed here, shown as a sending pill until the real user row appears (then deduped
    // by text + recency), or dropped after 3 min if no user row ever comes (old daemon).
    val sending = remember { mutableStateListOf<Pair<String, Long>>() }   // text to sent-at epoch ms
    // Round 6i queue + slash menu. Explicit state holders (not delegated vars) so the poll loop
    // and action callbacks always read the current values, never a stale captured copy.
    // queueItems null = not loaded yet / not a desk chat; queueAvailable false = old Pi or not an
    // mc-desk chat (stop polling, hide the panel, composer falls back to the message route).
    val queueItems = remember { mutableStateOf<List<DeskQueuedItem>?>(null) }
    val queueAvailable = remember { mutableStateOf<Boolean?>(null) }
    val queuePending = remember { mutableStateOf<Map<String, String>>(emptyMap()) }   // qid -> pending label
    val queueError = remember { mutableStateOf<String?>(null) }
    var commands by remember { mutableStateOf<List<DeskCommand>>(emptyList()) }
    var commandsFor by remember { mutableStateOf<String?>(null) }   // engine the commands were fetched for
    var queueAddBusy by remember { mutableStateOf(false) }
    var stopBusy by remember { mutableStateOf(false) }
    // Queue edit survives rotation/kill (D03): the qid + text are saveable, the row is
    // re-derived from the polled queue (or rebuilt from the saved text if the row is gone).
    var editingQid by rememberSaveable(sid) { mutableStateOf<String?>(null) }
    var editText by rememberSaveable(sid) { mutableStateOf("") }
    val scroll = rememberSaveable(sid, saver = ScrollState.Saver) { ScrollState(0) }
    // Keyboard state drives the D02 layout: queue collapses, slash replaces it, caps shrink.
    val density = LocalDensity.current
    val imeOpen = WindowInsets.ime.getBottom(density) > 0
    var queueExpandedIme by rememberSaveable(sid) { mutableStateOf(false) }
    var queueManualCollapsed by rememberSaveable(sid) { mutableStateOf(false) }
    LaunchedEffect(imeOpen) { if (imeOpen) queueExpandedIme = false }
    var showArtifacts by remember { mutableStateOf(false) }   // this chat's artifacts (round palette/artifacts)
    var checkpointSheet by remember { mutableStateOf<Boolean?>(null) }
    var checkpointCount by remember { mutableStateOf<Int?>(null) }
    var checkpointPending by remember { mutableStateOf(false) }
    var checkpointRefresh by remember { mutableStateOf(0) }
    BackHandler(onBack = onBack)
    if (showArtifacts) {
        ArtifactsScreen(chatId = sid, chatTitle = desk?.title ?: "",
            onBack = { showArtifacts = false }, onLoggedOut = onLoggedOut, modifier = modifier)
        return
    }

    suspend fun load() {
        try { data = withContext(Dispatchers.IO) { Api.get(ctx, "/api/sessions/$sid") }; error = null }
        catch (e: ApiError) { if (e.code == 401) onLoggedOut() else error = e.message }
    }
    /** The chat's queue, polled with the session load. A pending row keeps its optimistic state:
     *  the poll must not wipe an edit/move/add that mc-pi has not answered yet. */
    suspend fun loadQueue() {
        if (queueAvailable.value == false) return
        when (val r = Desk.fetchQueue(ctx, sid)) {
            is DeskResult.Ok -> {
                queueAvailable.value = true
                if (queuePending.value.isEmpty()) queueItems.value = r.value.queue
            }
            is DeskResult.NotConfigured -> { queueAvailable.value = false; queueItems.value = null }
            is DeskResult.Unauthorized -> onLoggedOut()
            is DeskResult.Error -> if (r.status == 404) { queueAvailable.value = false; queueItems.value = null }
            else -> Unit   // offline/cancelled: keep the last known queue, retry next cycle
        }
    }
    /** One queue-row action with instant pending feedback: [label] + spinner on the row at once,
     *  [optimistic] applied to the shown list, the confirmed list from mc-pi replaces it. */
    fun queueAction(item: DeskQueuedItem, action: String, label: String, text: String? = null, to: Int? = null,
                    optimistic: (List<DeskQueuedItem>) -> List<DeskQueuedItem> = { it }) {
        if (item.qid in queuePending.value) return
        val act = ctx as? FragmentActivity
        if (act == null) { Toast.makeText(ctx, "Reopen the app and try again.", Toast.LENGTH_LONG).show(); return }
        queuePending.value = queuePending.value + (item.qid to label)
        queueError.value = null
        queueItems.value = queueItems.value?.let(optimistic)
        scope.launch {
            var failed = false
            try {
                when (val r = Desk.queueAction(act, sid, item.qid, action, text, to, label.removeSuffix("…"))) {
                    is DeskResult.Ok -> { queueAvailable.value = true; queueItems.value = r.value.queue }
                    is DeskResult.Cancelled -> { failed = true; queueError.value = r.reason }
                    is DeskResult.NotConfigured -> {
                        failed = true; queueAvailable.value = false; queueItems.value = null
                        queueError.value = "Queue is not set up on the Pi yet."
                    }
                    is DeskResult.Unauthorized -> onLoggedOut()
                    is DeskResult.Offline -> {
                        failed = true
                        queueError.value = "${r.message} The change may still have landed; the queue shows the real state."
                    }
                    is DeskResult.Error -> {
                        failed = true
                        queueError.value = r.detail.ifBlank { "Queue not changed: ${r.code} (${r.status})" }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true; queueError.value = "Queue not changed: ${e.message}"
            } finally {
                queuePending.value = queuePending.value - item.qid
                if (failed && queueAvailable.value != false) loadQueue()   // revert the optimistic row
            }
        }
    }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) { while (resumed) { load(); loadQueue(); delay(1500) } }
    val speech = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = if (text.isBlank()) it else "$text $it" }
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val rows = data?.optJSONArray("rows").objs()
    // Follow new activity only while the user is at the bottom; reading older rows must not jump.
    var stick by rememberSaveable(sid) { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        androidx.compose.runtime.snapshotFlow { scroll.isScrollInProgress }.collect { moving ->
            if (!moving) stick = scroll.maxValue - scroll.value < 300
        }
    }
    LaunchedEffect(rows.size, data?.optJSONArray("gates")?.length()) { if (stick) scroll.animateScrollTo(scroll.maxValue) }

    val s = data?.optJSONObject("session")
    val working = s?.optString("state")?.lowercase() in setOf("working", "running", "busy") ||
        rows.any { it.optBoolean("running") }
    // An mc-desk chat (opened from the desk list, or its queue route answered) gets the queue
    // panel, slash menu, Queue primary button and Stop; a plain Claude Desktop session does not.
    val isDeskChat = desk != null || queueAvailable.value == true
    val commandsEngine = desk?.engine?.takeIf { it.isNotBlank() }
        ?: s?.optString("engine")?.takeIf { it.isNotBlank() }
        ?: s?.optString("agent")?.takeIf { it.lowercase() in setOf("claude", "codex", "gemini", "local") }
        ?: ""
    val slashOpen = isDeskChat && DeskCommands.shouldShow(text)
    // Checkpoint count for the chip, fetched once per open/refresh (desk chats only).
    // A 404 (Pi forwarding not landed yet) leaves the chip count-less; the sheet
    // itself explains the blocker instead of the feature silently vanishing.
    LaunchedEffect(isDeskChat, checkpointRefresh) {
        if (!isDeskChat) return@LaunchedEffect
        checkpointPending = true
        when (val r = Checkpoints.fetch(ctx, sid)) {
            is DeskResult.Ok -> checkpointCount = r.value.checkpoints.size
            is DeskResult.Unauthorized -> onLoggedOut()
            else -> Unit
        }
        checkpointPending = false
    }
    LaunchedEffect(commandsEngine, slashOpen, isDeskChat) {
        if (!isDeskChat || commandsFor == commandsEngine) return@LaunchedEffect
        when (val r = Desk.fetchCommands(ctx, commandsEngine)) {
            is DeskResult.Ok -> { commands = r.value; commandsFor = commandsEngine }
            is DeskResult.NotConfigured -> { commands = emptyList(); commandsFor = commandsEngine }
            is DeskResult.Error -> if (r.status == 404) { commands = emptyList(); commandsFor = commandsEngine }
            else -> Unit   // offline: retry when the slash menu opens again or the engine settles
        }
    }
    // Live elapsed ticking: one 1 s clock while anything runs (or a sending pill may expire).
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(working, sending.isNotEmpty()) {
        while (working || sending.isNotEmpty()) { nowMs = System.currentTimeMillis(); delay(1000) }
    }
    // Sending-pill dedup: once the real user row is in place (same text, recent), the pill goes.
    LaunchedEffect(rows, nowMs) {
        val userRows = rows.filter { it.optString("role") == "user" }
        sending.removeAll { (t, atMs) ->
            nowMs - atMs > 180_000 || userRows.any { u ->
                u.optString("text").trim() == t && (u.optDouble("at", 0.0) == 0.0 || u.optDouble("at", 0.0) * 1000 >= atMs - 300_000)
            }
        }
    }
    // Stable row keys, so an expanded thinking/tool row stays expanded across polls even when
    // the 120-row cap drops rows from the head. Identical rows get an occurrence suffix.
    val rowKeys = remember(rows) {
        val seen = mutableMapOf<String, Int>()
        rows.map { r ->
            val base = "${r.optString("role")}|${r.optDouble("at", 0.0)}|${r.optString("text").hashCode()}"
            val n = seen.getOrDefault(base, 0); seen[base] = n + 1
            if (n == 0) base else "$base#$n"
        }
    }
    Column(modifier.fillMaxSize().imePadding()) {
        // Header (Variant A): back, the real title, model · context % · state, AUTO pill.
        // Title: the session name; a folder-name title (old daemon overlay) yields to the first
        // user prompt when one is in the rows. Model/context/agent come from the session overlay,
        // falling back to the mc-desk summary the chat was opened from; absent = not shown.
        val cwdBase = s?.optString("cwd")?.substringAfterLast('\\')?.substringAfterLast('/') ?: ""
        val firstUser = rows.firstOrNull { it.optString("role") == "user" }?.optString("text")?.trim()
        val rawTitle = s?.optString("title")?.takeIf { it.isNotBlank() } ?: desk?.title?.takeIf { it.isNotBlank() }
        val title = when {
            rawTitle != null && rawTitle != cwdBase -> rawTitle
            !firstUser.isNullOrBlank() -> firstUser.lineSequence().first().take(80)
            rawTitle != null -> rawTitle
            cwdBase.isNotBlank() -> cwdBase
            else -> "Session"
        }
        val model = s?.optString("model")?.takeIf { it.isNotBlank() } ?: desk?.model?.takeIf { it.isNotBlank() } ?: ""
        val agent = s?.optString("agent")?.takeIf { it.isNotBlank() }
            ?: s?.optString("engine")?.takeIf { it.isNotBlank() }
            ?: desk?.agent?.takeIf { it.isNotBlank() } ?: desk?.engine?.takeIf { it.isNotBlank() } ?: ""
        val contextPct = s?.let { if (it.has("context_pct") && !it.isNull("context_pct")) it.optInt("context_pct", -1) else -1 }
            ?.takeIf { it in 0..100 } ?: desk?.contextPct
        val state = s?.optString("state")?.takeIf { it.isNotBlank() } ?: desk?.state ?: ""
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.Top) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Mc.Accent) }
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                Text(title, color = Mc.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = if (imeOpen) 1 else 2,
                    overflow = TextOverflow.Ellipsis, lineHeight = 22.sp)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    if (state.isNotBlank()) {
                        val (chip, color) = stateChip(state)
                        Text(chip, color = if (color == Mc.Idle) Mc.Muted else color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark).padding(horizontal = 10.dp, vertical = 3.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    val meta = listOf(model, contextPct?.let { "$it% context" } ?: "",
                        agent.takeIf { it.isNotBlank() && it != model && it != "claude" } ?: "",
                        cwdBase.takeIf { it.isNotBlank() && it != title } ?: "")
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, color = Mc.Muted, fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    val rc = s?.optString("rc_id") ?: ""
                    if (rc.isNotBlank()) Text("Claude app ↗", color = Mc.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/code/$rc"))) }
                        }.padding(horizontal = 6.dp, vertical = 4.dp))
                }
            }
            if (isDeskChat) TextButton(onClick = { showArtifacts = true },
                modifier = Modifier.padding(top = 2.dp)) {
                Text("Artifacts", color = Mc.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(Modifier.padding(start = 8.dp)) { autoToggle() }   // AUTO pill (DeskChats.kt); nothing for non-desk sessions
        }
        HorizontalDivider(color = Mc.Border, modifier = Modifier.padding(top = 8.dp))
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            error?.let { Text(it, color = Mc.Bad, fontSize = 14.sp) }
            val d = data ?: run { if (error == null) Text("Loading…", color = Mc.Muted); null }
            if (d != null) {
                if (s == null) Text(if (d.optJSONArray("gates").objs().isEmpty()) "This session is not running any more."
                    else "A background Claude session (not in the list) asks you:", color = Mc.Warn, fontSize = 14.sp)
                if (!d.optBoolean("fresh", true)) Text("The PC is not reporting right now (asleep or helper off). This may be old.", color = Mc.Warn, fontSize = 13.sp)
                if (rows.isEmpty() && s != null) Text(when {
                    d.optBoolean("gone") -> "No activity from the PC for this chat yet."
                    working -> "Loading activity from the PC…"
                    state.lowercase() in setOf("idle", "ready") ->
                        "Ready — no messages yet. Write below, or type / for commands."
                    else -> "Loading activity from the PC…"
                }, color = Mc.Muted, fontSize = 14.sp)
                rows.forEachIndexed { i, r -> key(rowKeys.getOrElse(i) { "row$i" }) { ActivityRow(r, nowMs, rowKeys.getOrElse(i) { "row$i" }) } }
                if (working) {
                    val a by androidx.compose.animation.core.rememberInfiniteTransition(label = "w").animateFloat(0.35f, 1f,
                        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900), androidx.compose.animation.core.RepeatMode.Reverse), label = "a")
                    // Elapsed of the current turn: from the last user row, else a running row's start.
                    val turnStart = rows.lastOrNull { it.optString("role") == "user" }?.optDouble("at", 0.0)?.takeIf { it > 0 }
                        ?: rows.lastOrNull { it.optBoolean("running") }?.let { rowStartedSec(it) }
                    val elapsed = turnStart?.let { ((nowMs / 1000.0 - it) * 1000).toLong() }?.takeIf { it in 0..4 * 3600_000L }?.let { formatElapsed(it) }
                    Text("● Working…" + (elapsed?.let { " $it" } ?: ""), color = Mc.Accent.copy(alpha = a),
                        fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
                }
                d.optJSONArray("gates").objs().filter { it.optString("kind") == "appcard" }.forEach { g ->
                    // App card: Allow and Deny are one tap each. It stays on screen to show what the PC did.
                    // Pending is per card (D09) and Deny is guarded exactly like Allow: a double
                    // tap sends once. Deciding marks the shared registry, so any other copy of
                    // this gate is non-actionable at once (D01).
                    val gid = g.optString("id")
                    val key = decidedKey("gate", gid)
                    val label = "Claude app card · ${toolShort(g.optString("tool"))}"
                    fun answerApp(decision: String, verb: String, side: PendingSide) {
                        if (!beginCard(key, verb, side)) return
                        DecidedCards.mark(key, if (decision == "allow") "Allowed" else "Denied")
                        signedPostEx(ctx, "${if (decision == "allow") "Allow once" else "Deny"}: $label",
                            "gate|$gid|$decision|", "/api/gate/$gid/answer",
                            JSONObject().put("decision", decision).put("payload", ""), hasKey,
                            onSigned = { Toast.makeText(ctx, "Sent to the PC", Toast.LENGTH_SHORT).show() }, tier = "0") { err ->
                            endCard(key)
                            if (err != null) {
                                DecidedCards.unmark(key)
                                Toast.makeText(ctx, "Not sent: $err", Toast.LENGTH_LONG).show()
                            }
                            scope.launch { load() }
                        }
                    }
                    AppCardGate(g, pending.value[key],
                        onAlways = {
                            if (beginCard(key, "Always allowing…", PendingSide.Always)) scope.launch {
                                gateAlwaysTap(ctx, gid); endCard(key); load()
                            }
                        },
                        onAllow = { answerApp("allow", "Allowing…", PendingSide.Allow) },
                        onDeny = { answerApp("deny", "Denying…", PendingSide.Deny) })
                }
                d.optJSONArray("gates").objs().filter { it.optString("kind") != "appcard" && "gate:" + it.optString("id") !in gone }.forEach { g ->
                    val gid = g.optString("id")
                    val key = decidedKey("gate", gid)
                    GateCard(g, pending.value[key],
                        onAlways = {
                            if (beginCard(key, "Always allowing…", PendingSide.Always)) scope.launch {
                                gateAlwaysTap(ctx, gid); endCard(key); load()
                            }
                        }) { decision, payload, label ->
                        val verb = when (decision) {
                            "allow" -> if (g.optString("kind") == "plan") "Approving…" else "Allowing…"
                            "deny" -> if (g.optString("kind") == "plan") "Rejecting…" else "Denying…"
                            else -> "Sending answer…"
                        }
                        val side = if (decision == "deny") PendingSide.Deny else PendingSide.Allow
                        if (!beginCard(key, verb, side)) return@GateCard
                        DecidedCards.mark(key, when (decision) {
                            "allow" -> if (g.optString("kind") == "plan") "Approved" else "Allowed"
                            "deny" -> if (g.optString("kind") == "plan") "Rejected" else "Denied"
                            else -> "Answered"
                        })
                        signedPostEx(ctx, label, "gate|$gid|$decision|$payload", "/api/gate/$gid/answer",
                            JSONObject().put("decision", decision).put("payload", payload), hasKey,
                            onSigned = { markGone(key); Toast.makeText(ctx, "Sent to the PC", Toast.LENGTH_SHORT).show() },
                            tier = gateTier(g, decision, payload)) { err ->
                            endCard(key)
                            if (err != null) {
                                unmarkGone(key); DecidedCards.unmark(key)
                                Toast.makeText(ctx, "Not sent: $err", Toast.LENGTH_LONG).show()
                            }
                            scope.launch { load() }
                        }
                    }
                }
                d.optJSONArray("proposals").objs().filter { "prop:" + it.optString("key") !in gone }.forEach { p ->
                    val key = decidedKey("prop", p.optString("key"))
                    ProposalCard(p, pending.value[key],
                        onStart = {
                            if (!beginCard(key, "Starting…", PendingSide.Allow)) return@ProposalCard
                            DecidedCards.mark(key, "Started")
                            signedPostEx(ctx, "Start: ${p.optString("title")}", "start|${p.optString("key")}", "/api/proposals/${p.optString("key")}/start",
                                JSONObject(), hasKey,
                                onSigned = { markGone(key); Toast.makeText(ctx, "Start sent to the session", Toast.LENGTH_SHORT).show() }, tier = "0") { err ->
                                endCard(key)
                                if (err != null) {
                                    unmarkGone(key); DecidedCards.unmark(key)
                                    Toast.makeText(ctx, "Not sent: $err", Toast.LENGTH_LONG).show()
                                }
                                scope.launch { load() }
                            }
                        },
                        onHide = {
                            if (!beginCard(key, "Hiding…", PendingSide.Deny)) return@ProposalCard
                            DecidedCards.mark(key, "Hidden")
                            markGone(key)
                            scope.launch {
                                try { withContext(Dispatchers.IO) { Api.post(ctx, "/api/proposals/${p.optString("key")}/hide") } }
                                catch (e: ApiError) {
                                    unmarkGone(key); DecidedCards.unmark(key)
                                    Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show()
                                }
                                endCard(key); load()
                            }
                        })
                }
                sending.forEach { (t, _) ->
                    Box(Modifier.fillMaxWidth().padding(start = 48.dp)) {
                        Text(t + "  · sending…", color = Mc.Muted, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(Mc.Chip).padding(horizontal = 12.dp, vertical = 9.dp))
                    }
                }
            }
        }
        if (s != null) {
            val desktop = s.optString("kind") == "desktop"
            HorizontalDivider(color = Mc.Border)
            if (!desktop) Text("Messages from the phone work only for Claude Desktop sessions. Use the Claude app link above.",
                color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            // Composer (Variant A + round 6i, keyboard layout D02): the slash menu REPLACES the
            // queue panel (never stacks on it), the queue collapses to "Queued · N" under the
            // keyboard, Stop lives in the composer row, and the primary button becomes Queue
            // while working. The transcript (weight 1f above) keeps the remaining height.
            if (desktop) {
                val items = queueItems.value.orEmpty()
                if (slashOpen) SlashMenu(DeskCommands.filter(commands, text), loaded = commandsFor == commandsEngine,
                    maxDp = panelMaxDp(imeOpen, slash = true)) { cmd ->
                    text = DeskCommands.insertText(cmd)
                } else if (items.isNotEmpty()) QueuePanel(items, queuePending.value,
                    collapsed = queueCollapsed(imeOpen, queueExpandedIme, queueManualCollapsed),
                    maxDp = panelMaxDp(imeOpen, slash = false),
                    onToggleCollapsed = {
                        if (imeOpen) queueExpandedIme = !queueExpandedIme
                        else queueManualCollapsed = !queueManualCollapsed
                    },
                    onEdit = { item -> editingQid = item.qid; editText = item.text },
                    onRemove = { item -> queueAction(item, "remove", "Removing…") },
                    onMove = { item, to ->
                        queueAction(item, "move",
                            if (to < items.indexOfFirst { it.qid == item.qid }) "Moving up…" else "Moving down…",
                            to = to) { cur ->
                            val from = cur.indexOfFirst { it.qid == item.qid }
                            if (from < 0 || to !in cur.indices) cur
                            else cur.toMutableList().apply { add(to, removeAt(from)) }
                        }
                    },
                    onSendNow = { item -> queueAction(item, "send_now", "Sending now…") },
                )
                if (!slashOpen) queueError.value?.let {
                    Text(it, color = Mc.Bad, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
                if (isDeskChat) Row(
                    Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    CheckpointChip(checkpointCount, checkpointPending) { checkpointSheet = false }
                    UndoTurnChip { checkpointSheet = true }
                    Spacer(Modifier.weight(1f))
                    if (working) Row(
                        Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark)
                            .clickable(enabled = !stopBusy) {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                stopBusy = true   // instant pending state on the chip itself
                                signedPostEx(ctx, "Stop $title".take(60), "msg|$sid|/stop", "/api/sessions/$sid/message",
                                    JSONObject().put("text", "/stop"), hasKey,
                                    onSigned = {}, tier = "0") { err ->
                                    stopBusy = false
                                    Toast.makeText(ctx,
                                        if (err == null) "Stop sent" else if (err == "cancelled") err else "Not sent: $err",
                                        Toast.LENGTH_LONG).show()
                                    scope.launch { load(); loadQueue() }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (stopBusy) {
                            CircularProgressIndicator(Modifier.size(13.dp), color = Mc.Bad, strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (stopBusy) "Stopping…" else "■ Stop", color = Mc.Bad, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                }
                // Send, or queue while the chat works. The queue route is used when it answered
                // (the panel then shows the confirmed list); otherwise the signed message route,
                // which the daemon also queues for phone sends while working.
                fun sendComposer() {
                    if (sendBusy || queueAddBusy || text.isBlank()) return
                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    val t = text.trim()
                    if (working && queueAvailable.value == true) {
                        val act = ctx as? FragmentActivity
                        if (act == null) {
                            Toast.makeText(ctx, "Reopen the app and try again.", Toast.LENGTH_LONG).show(); return
                        }
                        // Instant feedback: an optimistic queued row with a Queueing… label and a
                        // clear field on the tap itself, before the Pi answers.
                        val tempQid = "pending-${System.currentTimeMillis()}"
                        queueAddBusy = true; text = ""; queueError.value = null
                        queuePending.value = queuePending.value + (tempQid to "Queueing…")
                        queueItems.value = queueItems.value.orEmpty() + DeskQueuedItem(tempQid, t, "phone", "")
                        scope.launch {
                            var failed = false
                            try {
                                when (val r = Desk.queueAdd(act, sid, t, "Queue message · $title".take(60))) {
                                    is DeskResult.Ok -> {
                                        queueItems.value = r.value.queue
                                        if (r.value.queued == false)
                                            Toast.makeText(ctx, "Sent", Toast.LENGTH_SHORT).show()
                                    }
                                    is DeskResult.Cancelled -> { failed = true; queueError.value = r.reason }
                                    is DeskResult.NotConfigured -> {
                                        failed = true; queueAvailable.value = false
                                        queueError.value = "Queue is not set up on the Pi yet."
                                    }
                                    is DeskResult.Unauthorized -> onLoggedOut()
                                    is DeskResult.Offline -> {
                                        failed = true
                                        queueError.value = "${r.message} It may still have queued; the queue shows the real state."
                                    }
                                    is DeskResult.Error -> {
                                        failed = true
                                        queueError.value = r.detail.ifBlank { "Not queued: ${r.code} (${r.status})" }
                                    }
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failed = true; queueError.value = "Not queued: ${e.message}"
                            } finally {
                                queueAddBusy = false
                                queuePending.value = queuePending.value - tempQid
                                if (failed) {
                                    queueItems.value = queueItems.value.orEmpty().filter { it.qid != tempQid }
                                    if (text.isBlank()) text = t
                                    if (queueAvailable.value != false) loadQueue()
                                }
                            }
                        }
                        return
                    }
                    // Instant feedback: the sending pill is in place and the field is clear on
                    // the tap itself, before the Pi answers.
                    val entry = t to System.currentTimeMillis()
                    sendBusy = true; text = ""; sending.add(entry)
                    signedPostEx(ctx, "Send to $title".take(60), "msg|$sid|$t", "/api/sessions/$sid/message",
                        JSONObject().put("text", t), hasKey,
                        onSigned = { sendBusy = false }, tier = "0") { err ->
                        sendBusy = false
                        if (err != null) {
                            sending.remove(entry)
                            if (text.isBlank()) text = t
                            Toast.makeText(ctx, if (err == "cancelled") err else "Not sent: $err", Toast.LENGTH_LONG).show()
                        }
                        // On success the pill stays until the user row appears (dedup effect
                        // above) or the 3-minute cap drops it; it is not removed here.
                        scope.launch { load(); loadQueue() }
                    }
                }
                Row(Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text("Message…", maxLines = 1) },
                        maxLines = if (imeOpen) 3 else 5, shape = RoundedCornerShape(24.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 16.sp),
                        modifier = Modifier.weight(1f))
                    // Stop merged into the composer row (D02): no separate row eating transcript
                    // height. Sends "/stop" through the message route; the daemon interrupts.
                    if (working && isDeskChat) Row(
                        Modifier.padding(bottom = 3.dp).heightIn(min = 50.dp).clip(RoundedCornerShape(25.dp))
                            .background(Mc.ButtonDark)
                            .clickable(enabled = !stopBusy) {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                stopBusy = true   // instant pending state on the chip itself
                                signedPostEx(ctx, "Stop $title".take(60), "msg|$sid|/stop", "/api/sessions/$sid/message",
                                    JSONObject().put("text", "/stop"), hasKey,
                                    onSigned = {}, tier = "0") { err ->
                                    stopBusy = false
                                    Toast.makeText(ctx,
                                        if (err == null) "Stop sent" else if (err == "cancelled") err else "Not sent: $err",
                                        Toast.LENGTH_LONG).show()
                                    scope.launch { load(); loadQueue() }
                                }
                            }
                            .semantics { role = Role.Button; contentDescription = "Stop the current turn" }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (stopBusy) {
                            CircularProgressIndicator(Modifier.size(13.dp), color = Mc.Bad, strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (stopBusy) "Stopping…" else "■ Stop", color = Mc.Bad, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                    IconButton(onClick = {
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        runCatching { speech.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) }
                            .onFailure { Toast.makeText(ctx, "No speech recognition on this phone", Toast.LENGTH_LONG).show() }
                    }, modifier = Modifier.padding(bottom = 3.dp).size(50.dp).clip(CircleShape).background(Mc.ButtonDark)) {
                        Icon(MicIconS, contentDescription = "Speak", tint = Mc.Text)
                    }
                    if (working && isDeskChat) {
                        // Primary button while working: Queue (label + icon), with a spinner and
                        // a Queueing… label while the queue add is in flight.
                        val queueEnabled = !sendBusy && !queueAddBusy && text.isNotBlank()
                        Row(
                            Modifier.padding(bottom = 3.dp).heightIn(min = 50.dp).clip(RoundedCornerShape(25.dp))
                                .background(if (queueEnabled || queueAddBusy) Mc.Accent else Mc.ButtonDark)
                                .clickable(enabled = queueEnabled) { sendComposer() }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (queueAddBusy) {
                                CircularProgressIndicator(Modifier.size(15.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                                Spacer(Modifier.width(7.dp))
                            }
                            Text(if (queueAddBusy) "Queueing…" else "Queue",
                                color = if (queueEnabled || queueAddBusy) Mc.OnAccent else Mc.Muted,
                                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            if (!queueAddBusy) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Queue message",
                                    tint = if (queueEnabled) Mc.OnAccent else Mc.Muted, modifier = Modifier.size(17.dp))
                            }
                        }
                    } else {
                        IconButton(enabled = !sendBusy && text.isNotBlank(), onClick = { sendComposer() },
                            modifier = Modifier.padding(bottom = 3.dp).size(50.dp).clip(CircleShape)
                                .background(if (!sendBusy && text.isNotBlank()) Mc.Accent else Mc.ButtonDark)) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send",
                                tint = if (!sendBusy && text.isNotBlank()) Mc.OnAccent else Mc.Muted)
                        }
                    }
                }
            }
        }
    }
    // Edit one queued message; Save applies the new text to the row at once (Saving… pending
    // label in the panel) and mc-pi's confirmed queue replaces it.
    editingQid?.let { qid ->
        val item = queueItems.value.orEmpty().firstOrNull { it.qid == qid }
            ?: DeskQueuedItem(qid, editText, "", "")
        AlertDialog(onDismissRequest = { editingQid = null }, containerColor = Mc.Card,
            title = { Text("Edit queued message") },
            text = {
                OutlinedTextField(value = editText, onValueChange = { editText = it },
                    minLines = 3, maxLines = 8, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(enabled = editText.isNotBlank(), onClick = {
                    val t = editText.trim(); editingQid = null
                    queueAction(item, "edit", "Saving…", text = t) { cur ->
                        cur.map { if (it.qid == item.qid) it.withText(t) else it }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingQid = null }) { Text("Cancel") } })
    }
    // Checkpoints: list + undo + restore preview/confirm (tier 0, in-app confirm only).
    checkpointSheet?.let { undo ->
        CheckpointSheet(sid, startWithUndo = undo,
            onClose = { checkpointSheet = null; checkpointRefresh++ },
            onLoggedOut = onLoggedOut,
            onRestored = { checkpointRefresh++; scope.launch { load(); loadQueue() } })
    }
}

/**
 * The queued messages above the composer (round 6i; keyboard/overflow fixes D02/D04):
 * numbered rows in send order. Each row is two lines — number + text (wraps, clamps to 3
 * lines, tap to expand) on line one; origin/pending plus the actions on line two, wrapping
 * into a FlowRow so nothing clips at 360dp / font 1.3 and every action is a 48dp target.
 * A row with an action in flight shows that action's pending label with a spinner and its
 * actions disabled; other rows stay usable. Collapsed (under the keyboard) only the
 * "Queued · N" header shows; tapping it expands/collapses.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueuePanel(
    items: List<DeskQueuedItem>, pending: Map<String, String>,
    collapsed: Boolean, maxDp: Int, onToggleCollapsed: () -> Unit,
    onEdit: (DeskQueuedItem) -> Unit, onRemove: (DeskQueuedItem) -> Unit,
    onMove: (DeskQueuedItem, Int) -> Unit, onSendNow: (DeskQueuedItem) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleCollapsed)
                .semantics { role = Role.Button; contentDescription = if (collapsed) "Show queued messages" else "Hide queued messages" }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Queued · ${items.size}", color = Mc.Text, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            Spacer(Modifier.width(8.dp))
            Text(if (collapsed) "sends in order when the current turn ends" else "sends in order",
                color = Mc.Idle, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (collapsed) "▸" else "▾", color = Mc.Muted, fontSize = 15.sp, maxLines = 1, softWrap = false)
        }
        if (collapsed) return@Column
        Column(
            Modifier.fillMaxWidth().heightIn(max = maxDp.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items.forEachIndexed { i, item ->
                key(item.qid) {
                    val label = pending[item.qid]
                    val rowBusy = label != null
                    var expanded by rememberSaveable(item.qid) { mutableStateOf(false) }
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mc.Card)
                            .border(1.dp, if (rowBusy) Mc.Accent else Mc.Border, RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Text("${i + 1}", color = Mc.OnAccent, fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                                modifier = Modifier.clip(CircleShape).background(Mc.Accent)
                                    .padding(horizontal = 7.dp, vertical = 2.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(item.text, color = Mc.Text, fontSize = 14.sp, lineHeight = 19.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                                    .clickable { expanded = !expanded }
                                    .semantics { contentDescription = if (expanded) "Collapse queued message" else "Expand queued message" })
                        }
                        // Line two wraps instead of clipping: origin/pending first, then the
                        // 48dp actions; at font 1.3 "Send now" flows to the next line whole.
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                Modifier.widthIn(max = 150.dp).heightIn(min = 48.dp).padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (label != null) {
                                    CircularProgressIndicator(Modifier.size(13.dp), color = Mc.Accent, strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(label, color = Mc.Accent, fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold, maxLines = 2)
                                } else if (item.origin.isNotBlank()) {
                                    Text("from ${item.origin}", color = Mc.Idle, fontSize = 12.sp, maxLines = 2)
                                }
                            }
                            QueueActionText("↑", "Move up", enabled = !rowBusy && i > 0) { onMove(item, i - 1) }
                            QueueActionText("↓", "Move down", enabled = !rowBusy && i < items.size - 1) { onMove(item, i + 1) }
                            QueueActionText("Edit", "Edit queued message", enabled = !rowBusy) { onEdit(item) }
                            QueueActionText("Remove", "Remove queued message", enabled = !rowBusy, color = Mc.Bad) { onRemove(item) }
                            QueueActionText("Send now", "Send queued message now", enabled = !rowBusy, color = Mc.Accent, bold = true) { onSendNow(item) }
                        }
                    }
                }
            }
        }
    }
}

/** One queue-row action: a real 48dp target, labelled for TalkBack. Disabled reads muted. */
@Composable
private fun QueueActionText(
    label: String, description: String, enabled: Boolean, color: Color = Mc.Muted, bold: Boolean = false, onClick: () -> Unit,
) {
    Text(label, color = if (enabled) color else Mc.Idle, fontSize = 13.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, softWrap = false,
        modifier = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics { role = Role.Button; contentDescription = description }
            .padding(horizontal = 10.dp, vertical = 14.dp))
}

/**
 * The slash-command menu above the composer (round 6i), shown while "/name" is being typed and
 * filtered as typed. Tapping a command inserts "/name " (or "/name" when it takes no args) into
 * the composer; sending is still the primary button. [loaded] false = commands still fetching.
 */
@Composable
private fun SlashMenu(commands: List<DeskCommand>, loaded: Boolean, maxDp: Int, onPick: (DeskCommand) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Mc.Card)
                .border(1.dp, Mc.Border, RoundedCornerShape(14.dp))
                .heightIn(max = maxDp.dp).verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
        ) {
            when {
                commands.isEmpty() && !loaded ->
                    Text("Loading commands…", color = Mc.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                commands.isEmpty() ->
                    Text("No matching command", color = Mc.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                else -> commands.forEachIndexed { i, c ->
                    if (i > 0) HorizontalDivider(color = Mc.Border, modifier = Modifier.padding(horizontal = 14.dp))
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(c) }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("/${c.name}", color = Mc.Text, fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            if (c.args.isNotBlank()) Text(" ${c.args}", color = Mc.Muted, fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                        if (c.description.isNotBlank()) Text(c.description, color = Mc.Muted, fontSize = 13.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Light Markdown for Claude's text: **bold**, `code`, # headings, bullet dashes. */
private fun md(t: String) = buildAnnotatedString {
    t.lines().forEachIndexed { i, raw ->
        if (i > 0) append("\n")
        var line = raw
        val heading = line.startsWith("#")
        if (heading) line = line.trimStart('#').trim()
        if (line.startsWith("- ") || line.startsWith("* ")) line = "• " + line.drop(2)
        val start = length
        var j = 0
        while (j < line.length) {
            when {
                line.startsWith("**", j) && line.indexOf("**", j + 2) > j -> {
                    val e = line.indexOf("**", j + 2)
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(line.substring(j + 2, e)) }; j = e + 2
                }
                line[j] == '`' && line.indexOf('`', j + 1) > j -> {
                    val e = line.indexOf('`', j + 1)
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Mc.ButtonDark, fontSize = 13.sp)) { append(line.substring(j + 1, e)) }; j = e + 1
                }
                else -> { append(line[j]); j++ }
            }
        }
        if (heading) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
    }
}

// ---- Variant A rows (round 6h) -------------------------------------------------------------
// user: pill on the right. claude: flat full-width, no bubble/border. thinking/tool: one
// collapsed "▸ …" line, tap expands. note: small muted line. Every new field is optional.

/** "4s", "0:23", "41s", "2:05", "1:02:03"; null for a missing/negative duration. */
private fun formatElapsed(ms: Long): String? {
    if (ms < 0) return null
    val sec = ms / 1000
    return when {
        sec < 60 -> "${sec}s"
        sec < 3600 -> "%d:%02d".format(sec / 60, sec % 60)
        else -> "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)
    }
}

/** A row's start as unix seconds: started_at, else at. Tolerates a millisecond epoch. */
private fun rowStartedSec(r: JSONObject): Double? {
    val v = r.optDouble("started_at", 0.0).takeIf { it > 0 } ?: r.optDouble("at", 0.0).takeIf { it > 0 } ?: return null
    return if (v > 1e12) v / 1000 else v
}

/**
 * How long a thinking/tool row took or has been running, for its collapsed line.
 * Running rows tick from started_at (else elapsed_ms as of the row's `at`, plus the time
 * since); finished rows show elapsed_ms, else at - started_at when both are known.
 */
private fun rowElapsedText(r: JSONObject, nowMs: Long): String? {
    val elapsedMs = if (r.has("elapsed_ms") && !r.isNull("elapsed_ms")) r.optLong("elapsed_ms", -1) else -1
    if (r.optBoolean("running")) {
        val start = rowStartedSec(r)
        if (start != null) return formatElapsed(nowMs - (start * 1000).toLong())
        if (elapsedMs >= 0) {
            val at = r.optDouble("at", 0.0)
            val since = if (at > 0) nowMs - (at * 1000).toLong() else 0
            return formatElapsed(elapsedMs + maxOf(0, since))
        }
        return null
    }
    if (elapsedMs >= 0) return formatElapsed(elapsedMs)
    val start = r.optDouble("started_at", 0.0).takeIf { it > 0 }?.let { if (it > 1e12) it / 1000 else it }
    val at = r.optDouble("at", 0.0)
    if (start != null && at > start) return formatElapsed(((at - start) * 1000).toLong())
    return null
}

/** Turn footer under an AI/note row when the row carries it: "13% context · 32 tok/s · 41s". */
private fun turnFooter(r: JSONObject): String? {
    val parts = mutableListOf<String>()
    if (r.has("context_pct") && !r.isNull("context_pct")) {
        val pct = r.optInt("context_pct", -1)
        if (pct in 0..100) parts += "$pct% context"
    }
    val tokS = r.optDouble("gen_tok_s", 0.0)
    if (tokS > 0) parts += (if (tokS % 1.0 == 0.0) "${tokS.toInt()}" else String.format(java.util.Locale.US, "%.1f", tokS)) + " tok/s"
    if (r.has("elapsed_ms") && !r.isNull("elapsed_ms")) formatElapsed(r.optLong("elapsed_ms", -1))?.let { parts += it }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** Monospace block with a scroll cap, for an expanded tool command / output tail. */
@Composable
private fun MonoBlock(text: String, color: Color) {
    Text(text, color = color, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp,
        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(8.dp))
            .background(Mc.ButtonDark).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp))
}

/**
 * One collapsed thinking/tool row: "▸ Thinking · 4s" / "▸ run_command · running 0:23" /
 * "▸ run_command · exit 0 · 41s". The tap flips it open at once (instant feedback);
 * expanded thinking shows the reasoning, an expanded tool its command + output tail.
 */
@Composable
private fun CollapsedRow(r: JSONObject, nowMs: Long, rowKey: String) {
    var open by rememberSaveable(rowKey) { mutableStateOf(false) }
    val role = r.optString("role")
    val text = r.optString("text")
    val running = r.optBoolean("running")
    val elapsed = rowElapsedText(r, nowMs)
    val name: String
    val summary: String
    val status: String
    if (role == "thinking") {
        name = "Thinking"; summary = ""
        status = when {
            running -> "thinking" + (elapsed?.let { " $it" } ?: "…")
            elapsed != null -> elapsed
            else -> ""
        }
    } else {
        val tool = r.optString("tool").takeIf { it.isNotBlank() }
        val rawName = tool ?: text.substringBefore(':').trim().ifBlank { "tool" }
        summary = text.removePrefix(rawName).removePrefix(":").trim()
        name = rawName.take(48)
        val exit = if (r.has("exit") && !r.isNull("exit")) r.optInt("exit", Int.MIN_VALUE) else Int.MIN_VALUE
        status = when {
            running -> "running" + (elapsed?.let { " $it" } ?: "")
            r.optString("status").isNotBlank() -> r.optString("status") + (elapsed?.let { " · $it" } ?: "")
            exit != Int.MIN_VALUE -> "exit $exit" + (elapsed?.let { " · $it" } ?: "")
            r.optBoolean("error") -> "failed" + (elapsed?.let { " · $it" } ?: "")
            elapsed != null -> elapsed
            else -> ""
        }
    }
    val failed = r.optBoolean("error") && !running
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = !open }
        .padding(horizontal = 4.dp, vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) "▾" else "▸", color = Mc.Idle, fontSize = 13.sp, modifier = Modifier.width(16.dp))
            Text(name, color = if (failed) Mc.Bad else Mc.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, softWrap = false)
            if (summary.isNotBlank() && !open) Text(" $summary", color = Mc.Idle, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (status.isNotBlank()) Text(" · $status", color = if (running) Mc.Accent else Mc.Idle,
                fontSize = 13.sp, maxLines = 1, softWrap = false)
        }
        if (open) {
            Column(Modifier.padding(start = 16.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (role == "thinking") {
                    if (text.isNotBlank()) Text(text, color = Mc.Muted, fontSize = 13.5.sp, lineHeight = 19.sp,
                        fontStyle = FontStyle.Italic,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()))
                    else Text("No reasoning text was sent for this step.", color = Mc.Idle, fontSize = 13.sp)
                } else {
                    if (summary.isNotBlank()) Text(summary, color = Mc.Text, fontSize = 13.sp, lineHeight = 18.sp)
                    r.optString("detail").takeIf { it.isNotBlank() }?.let { MonoBlock(it, Mc.Text) }
                    r.optString("result").takeIf { it.isNotBlank() }?.let { MonoBlock(it, if (failed) Mc.Bad else Mc.Muted) }
                    if (summary.isBlank() && r.optString("detail").isBlank() && r.optString("result").isBlank())
                        Text(text.ifBlank { name }, color = Mc.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ActivityRow(r: JSONObject, nowMs: Long, rowKey: String) {
    val role = r.optString("role")
    val t = r.optString("text")
    when (role) {
        "user" -> Box(Modifier.fillMaxWidth().padding(start = 48.dp)) {
            Text(t, color = Mc.Text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.align(Alignment.CenterEnd)
                .clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(Mc.Chip).padding(horizontal = 12.dp, vertical = 9.dp))
        }
        "thinking", "tool" -> CollapsedRow(r, nowMs, rowKey)
        "claude" -> {
            // Flat AI text: full width, no bubble, no border (Variant A).
            var open by rememberSaveable(rowKey) { mutableStateOf(false) }
            val long = t.length > 1200
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                Text(md(if (open || !long) t else t.take(1200).substringBeforeLast(' ') + " …"),
                    color = Mc.Text, fontSize = 15.sp, lineHeight = 22.sp)
                if (long) Text(if (open) "Show less" else "Show more", color = Mc.Accent, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { open = !open }.padding(vertical = 4.dp, horizontal = 2.dp))
                turnFooter(r)?.let { Text(it, color = Mc.Idle, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        else -> {
            val footer = turnFooter(r)
            if (t.isNotBlank()) Text(t, color = if (r.optBoolean("error")) Mc.Bad else Mc.Idle, fontSize = 12.5.sp,
                lineHeight = 17.sp, modifier = Modifier.padding(horizontal = 4.dp))
            if (footer != null) Text(footer, color = Mc.Idle, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

@Composable
internal fun CodeBox(text: String) {
    Text(text, color = Mc.Text, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 420.dp).clip(RoundedCornerShape(10.dp)).background(Mc.Bg)
            .border(1.dp, Mc.Border, RoundedCornerShape(10.dp)).verticalScroll(rememberScrollState()).padding(10.dp))
}

@Composable
private fun DiffBox(old: String, new: String) {
    val s = buildAnnotatedString {
        old.lines().forEach { withStyle(SpanStyle(color = Mc.Bad)) { append("- $it\n") } }
        new.lines().forEach { withStyle(SpanStyle(color = Mc.Good)) { append("+ $it\n") } }
    }
    Text(s, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 420.dp).clip(RoundedCornerShape(10.dp)).background(Mc.Bg)
            .border(1.dp, Mc.Border, RoundedCornerShape(10.dp)).verticalScroll(rememberScrollState()).padding(10.dp))
}

@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                           pendingVerb: String? = null, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = enabled && pendingVerb == null, shape = RoundedCornerShape(14.dp),
        modifier = modifier.heightIn(min = 50.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent,
            disabledContainerColor = if (pendingVerb != null) Mc.Accent else Mc.ButtonDark,
            disabledContentColor = if (pendingVerb != null) Mc.OnAccent else Mc.Muted)) {
        if (pendingVerb != null) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(pendingVerb ?: text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }

@Composable
internal fun DarkBtn(text: String, modifier: Modifier = Modifier, color: Color = Mc.Text, outlined: Boolean = false,
                     enabled: Boolean = true, pendingVerb: String? = null, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, enabled = enabled && pendingVerb == null,
        modifier = modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (outlined) Color.Transparent else Mc.ButtonDark, contentColor = color,
            disabledContainerColor = if (outlined) Color.Transparent else Mc.ButtonDark,
            disabledContentColor = if (pendingVerb != null) color else Mc.Muted),
        border = BorderStroke(1.dp, if (outlined) Mc.NavIdle else Mc.Border)) {
        if (pendingVerb != null) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(pendingVerb ?: text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }

/** A phone-gate request: a question (options + own text) or a permission (exact input, Allow / Deny). */
@Composable
private fun GateCard(g: JSONObject, pending: CardPending?, onAlways: () -> Unit, send: (decision: String, payload: String, label: String) -> Unit) {
    val ctx = LocalContext.current
    val inp = g.optJSONObject("input") ?: JSONObject()
    val kind = g.optString("kind")
    val tool = g.optString("tool")
    val decided = DecidedCards.label(decidedKey("gate", g.optString("id")))
    val locked = pending != null || decided != null
    McCard(modifier = Modifier.border(1.dp, Mc.WarnBorder, RoundedCornerShape(18.dp))) {
        if (kind == "question") {
            val qs = inp.optJSONArray("questions").objs()
            var pickedRaw by rememberSaveable(g.optString("id")) { mutableStateOf("") }
            var otherRaw by rememberSaveable(g.optString("id")) { mutableStateOf("") }
            val picked = decodePicks(pickedRaw)
            val other = decodeOther(otherRaw)
            fun setPicked(qt: String, labels: Set<String>?) {
                pickedRaw = encodePicks(if (labels == null) picked - qt else picked + (qt to labels))
            }
            fun setOther(qt: String, text: String?) {
                otherRaw = encodeOther(if (text == null) other - qt else other + (qt to text))
            }
            qs.forEach { q ->
                val qt = q.optString("question")
                val multi = q.optBoolean("multiSelect")
                Label("Question · ${q.optString("header")}" + if (multi) " · pick any" else "", Mc.Warn)
                Text(qt, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                q.optJSONArray("options").objs().forEach { o ->
                    val label = o.optString("label")
                    val sel = label in (picked[qt] ?: emptySet())
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (sel) Mc.Chip else Color.Transparent)
                        .border(1.dp, if (sel) Mc.Accent else Mc.Border, RoundedCornerShape(12.dp))
                        .clickable(enabled = !locked) {
                            val cur = picked[qt] ?: emptySet()
                            setPicked(qt, if (multi) (if (sel) cur - label else cur + label) else setOf(label))
                            if (!multi) setOther(qt, null)
                        }.padding(10.dp)) {
                        Text(label, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        o.optString("description").takeIf { it.isNotBlank() }?.let { Text(it, color = Mc.Muted, fontSize = 13.sp) }
                    }
                }
                OutlinedTextField(value = other[qt] ?: "", enabled = !locked,
                    onValueChange = { setOther(qt, it); if (!multi && it.isNotBlank()) setPicked(qt, null) },
                    placeholder = { Text("Other… (your own answer)") }, maxLines = 4, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp))
            }
            fun answerOf(q: JSONObject): String {
                val qt = q.optString("question")
                val parts = (picked[qt] ?: emptySet()).toList() + listOfNotNull(other[qt]?.trim()?.takeIf { it.isNotBlank() })
                return parts.joinToString(", ")
            }
            val ready = qs.isNotEmpty() && qs.all { answerOf(it).isNotBlank() }
            GateShot(g)
            Spacer(Modifier.height(10.dp))
            if (decided != null && pending == null) Text("✓ $decided", color = Mc.Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            else PrimaryButton("Send answer", Modifier.fillMaxWidth(), enabled = ready && !locked,
                pendingVerb = pending?.verb) {
                val a = JSONObject(); qs.forEach { a.put(it.optString("question"), answerOf(it)) }
                send("answer", a.toString(), "Answer: ${qs.firstOrNull()?.optString("question")?.take(60)}")
            }
            return@McCard
        }
        Label(if (kind == "plan") "Plan · approve to start" else "Wants to run · $tool", Mc.Warn)
        val planDoc = if (kind == "plan") g.optString("doc") else ""
        when {
            kind == "plan" && inp.optString("plan").isBlank() -> Text(
                if (planDoc.isNotBlank()) "Claude's plan is ready. Open it to read it, comment on lines and approve or reject it."
                else "Claude's plan is ready, but this phone cannot find the plan file. Read it at the PC.", color = Mc.Text, fontSize = 15.sp,
                modifier = Modifier.padding(top = 6.dp))
            tool == "Bash" || tool == "PowerShell" -> {
                CodeBox(inp.optString("command"))
                inp.optString("description").takeIf { it.isNotBlank() }?.let { Text(it, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
            tool == "Edit" -> { Text(inp.optString("file_path"), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                DiffBox(inp.optString("old_string"), inp.optString("new_string"))
                if (inp.optBoolean("replace_all")) Text("Replaces every match", color = Mc.Warn, fontSize = 13.sp) }
            tool == "Write" -> { Text(inp.optString("file_path"), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                CodeBox(inp.optString("content")) }
            kind == "plan" -> CodeBox(inp.optString("plan"))
            else -> CodeBox(inp.toString(2))
        }
        Text("Folder: ${g.optString("cwd")}" + (g.optString("agent").takeIf { it.isNotBlank() }?.let { " · subagent $it" } ?: ""),
            color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        if (g.optBoolean("truncated")) Text("Too long to show fully here: check it at the PC before allowing.", color = Mc.Warn, fontSize = 13.sp)
        if (kind != "plan") GateShot(g)
        Spacer(Modifier.height(10.dp))
        var note by rememberSaveable(g.optString("id")) { mutableStateOf<String?>(null) }
        var askComments by rememberSaveable(g.optString("id")) { mutableStateOf(false) }
        val openComments = g.optInt("doc_open_comments")
        if (planDoc.isNotBlank() && !locked) {
            PrimaryButton(if (openComments > 0) "Open plan · $openComments comment${if (openComments > 1) "s" else ""}" else "Open plan to review", Modifier.fillMaxWidth()) {
                cz.filip.missioncontrol.MainActivity.wantDoc.value = planDoc; cz.filip.missioncontrol.MainActivity.wantTab.intValue = cz.filip.missioncontrol.Tabs.BOARD
            }
            Spacer(Modifier.height(8.dp))
        }
        ApprovalFooter(
            denyLabel = if (kind == "plan") "Reject" else "Deny",
            allowLabel = if (kind == "plan") "Approve" else "Allow",
            pending = pending,
            decidedLabel = decided,
            onDeny = {
                if (kind == "plan") {
                    if (openComments > 0 && planDoc.isNotBlank()) {
                        // the comments are the feedback: reject in the plan, where they are listed
                        Toast.makeText(ctx, "Reject it in the plan: your comments go with it", Toast.LENGTH_LONG).show()
                        cz.filip.missioncontrol.MainActivity.wantDoc.value = planDoc
                        cz.filip.missioncontrol.MainActivity.wantTab.intValue = cz.filip.missioncontrol.Tabs.BOARD
                    } else note = ""
                } else send("deny", "", "Deny $tool")
            },
            onAllow = {
                if (kind == "plan") {
                    if (openComments > 0) askComments = true else send("allow", "", "Approve plan")
                } else send("allow", "", "Allow $tool")
            },
            // Always for this folder: alone below the pair, only when the Pi says this gate
            // can be remembered. Never for plan/question/appcard kinds.
            alwaysLabel = if (kind != "plan" && kind != "question" && kind != "appcard" && g.optBoolean("can_always"))
                "Always for this folder" else null,
            onAlways = onAlways,
            secondaryLabel = if (kind != "plan") "Deny and tell Claude why…" else null,
            onSecondary = { note = "" },
        )
        if (kind != "plan" && kind != "question" && kind != "appcard" && g.optBoolean("can_always") && decided == null) {
            Text("${toolShort(tool)} in ${g.optString("cwd")}", color = Mc.Muted, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
        note?.let { n ->
            AlertDialog(onDismissRequest = { note = null }, containerColor = Mc.Card, title = { Text(if (kind == "plan") "Reject the plan" else "Deny with a note") },
                text = { OutlinedTextField(value = n, onValueChange = { note = it }, minLines = 3, modifier = Modifier.fillMaxWidth()) },
                confirmButton = { TextButton(enabled = n.isNotBlank(), onClick = { note = null; send("deny", n.trim(), if (kind == "plan") "Reject plan" else "Deny $tool") }) { Text("Send") } },
                dismissButton = { TextButton(onClick = { note = null }) { Text("Cancel") } })
        }
        if (askComments) AlertDialog(onDismissRequest = { askComments = false }, containerColor = Mc.Card,
            title = { Text("Send the comments as changes instead?") },
            text = { Text("This plan has $openComments open comment${if (openComments > 1) "s" else ""}. Approving takes the plan as it is. Open the plan to reject it with the comments as the changes.") },
            // D01 grammar: safe action left (dismiss), Approve right (confirm).
            confirmButton = { TextButton(onClick = { askComments = false; send("allow", "", "Approve plan") }) { Text("Approve anyway") } },
            dismissButton = { Row {
                TextButton(onClick = { askComments = false }) { Text("Cancel") }
                TextButton(onClick = {
                    askComments = false
                    cz.filip.missioncontrol.MainActivity.wantDoc.value = planDoc; cz.filip.missioncontrol.MainActivity.wantTab.intValue = cz.filip.missioncontrol.Tabs.BOARD
                }) { Text("Open the plan") }
            } })
    }
}

@Composable
private fun ProposalCard(p: JSONObject, pending: CardPending?, onStart: () -> Unit, onHide: () -> Unit) {
    McCard(modifier = Modifier.border(1.dp, Mc.WarnBorder, RoundedCornerShape(18.dp))) {
        Label("New session", Mc.Warn)
        Text(p.optString("title"), color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        Text(listOf(p.optString("folder"), p.optString("context"), p.optString("model")).filter { it.isNotBlank() }.joinToString(" · "),
            color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        CodeBox(p.optString("prompt"))
        Spacer(Modifier.height(10.dp))
        if (p.optBoolean("offer")) { Text("This card waits in Claude Desktop: answer it there or in the Claude app.", color = Mc.Muted, fontSize = 13.sp); return@McCard }
        ApprovalFooter(
            denyLabel = "Hide", allowLabel = "Start",
            pending = pending,
            decidedLabel = DecidedCards.label(decidedKey("prop", p.optString("key"))),
            onDeny = onHide, onAllow = onStart,
        )
        Text("Start is typed into the session as your words (PC must be unlocked and unused for 2 min).", color = Mc.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp))
    }
}

/** Always-allow for a Claude Desktop gate (one tap), with a toast saying what happened. */
internal suspend fun gateAlwaysTap(ctx: Context, gid: String) {
    val act = ctx as? FragmentActivity ?: return
    val msg = when (val r = cz.filip.missioncontrol.data.Needs.gateAlways(act, gid)) {
        is cz.filip.missioncontrol.data.NeedsResult.Ok -> "Always-allow saved. Remove it under Systems > Always-allow."
        is cz.filip.missioncontrol.data.NeedsResult.Cancelled -> null
        is cz.filip.missioncontrol.data.NeedsResult.Offline -> "Not saved: the Pi is not reachable."
        is cz.filip.missioncontrol.data.NeedsResult.Fingerprint -> "Not saved: the Pi refused the signature. ${r.detail}"
        is cz.filip.missioncontrol.data.NeedsResult.Invalid -> "Not saved: ${r.code.replace('_', ' ')}"
        is cz.filip.missioncontrol.data.NeedsResult.Unauthorized -> "Not saved: the Pi refused this phone's login."
        else -> "Not saved."
    }
    if (msg != null) Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
}
