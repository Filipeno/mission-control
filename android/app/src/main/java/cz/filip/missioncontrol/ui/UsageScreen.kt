package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.SwitchChange
import cz.filip.missioncontrol.data.SwitchesLogic
import cz.filip.missioncontrol.data.SwitchesView
import cz.filip.missioncontrol.data.UsageChat
import cz.filip.missioncontrol.data.UsageConnector
import cz.filip.missioncontrol.data.UsageLogic
import cz.filip.missioncontrol.data.UsageLogic.Band
import cz.filip.missioncontrol.data.UsageView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun bandColor(b: Band): Color = when (b) { Band.Good -> Mc.Good; Band.Warn -> Mc.Warn; Band.Bad -> Mc.Bad }

private fun nowS() = System.currentTimeMillis() / 1000.0

/**
 * Usage view (Systems > Usage): the PC's usage guard on the phone. Two limit gauges, the running chats with context bars and one-tap
 * actions, the guard's switches, the connector chips and the event feed. Everything comes from GET /api/usage (polled every 3 s while
 * the screen is on, which also makes mc-pc report every ~4 s); settings go to POST /api/usage/settings, chat actions to
 * POST /api/usage/action (typed into the chat, one tap like a message from the Claude tab).
 */
@Composable
fun UsageScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<UsageView?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(nowS()) }
    val busy = remember { mutableStateListOf<String>() }          // "<chat>|<action>" while a request runs
    var connectorPick by remember { mutableStateOf<UsageConnector?>(null) }
    var switches by remember { mutableStateOf<SwitchesView?>(null) }

    suspend fun load() {
        try {
            val j = withContext(Dispatchers.IO) { Api.get(ctx, "/api/usage") }
            view = UsageLogic.parse(j)
            error = null
        } catch (e: ApiError) {
            if (e.code == 401) onLoggedOut() else error = e.message
        }
        try { // the Switches section is optional: an older Pi without /api/switches just shows nothing
            switches = SwitchesLogic.parse(withContext(Dispatchers.IO) { Api.get(ctx, "/api/switches") })
        } catch (e: ApiError) {
            if (e.code == 401) onLoggedOut()
        }
    }

    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) { while (resumed) { load(); delay(3000) } }
    LaunchedEffect(resumed) { while (resumed) { now = nowS(); delay(20_000) } }

    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    fun postSettings(body: JSONObject) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Api.post(ctx, "/api/usage/settings", body) }
                load()
            } catch (e: ApiError) {
                toast(e.message ?: "Could not save"); load()
            }
        }
    }

    /** One action on one chat. allow_opus / block_opus change a setting; the others type into the chat (tier 0). */
    fun act(chat: UsageChat, action: String, connector: String = "", done: String) {
        val key = "${chat.id}|$action"
        if (key in busy) return
        busy.add(key)
        val body = JSONObject().put("action", action).put("session", chat.id).apply { if (connector.isNotEmpty()) put("connector", connector) }
        if (action == "allow_opus" || action == "block_opus") {
            scope.launch {
                try { withContext(Dispatchers.IO) { Api.post(ctx, "/api/usage/action", body) }; toast(done) } catch (e: ApiError) { toast(e.message ?: "Failed") }
                busy.remove(key); load()
            }
            return
        }
        signedPost(ctx, "${chat.title.take(40)}: ${actionTitle(action, connector)}", UsageLogic.signedString(action, chat.id, connector),
            "/api/usage/action", body, view?.hasKey == true, tier = "0") { err ->
            busy.remove(key)
            toast(if (err == null) done else if (err == "cancelled") err else "Not sent: $err")
            scope.launch { load() }
        }
    }

    /** The Off button of one tool server in one chat (one tap: it only takes a tool away). */
    fun switchOff(chatId: String, server: String) {
        val key = "$chatId|off|$server"
        if (key in busy) return
        busy.add(key)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Api.post(ctx, "/api/switches/off", JSONObject().put("chat", chatId).put("server", server)) }
                toast("$server off from the chat's next message")
            } catch (e: ApiError) { toast(e.message ?: "Failed") }
            busy.remove(key); load()
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val v = view
        Row(verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) { Header("Usage guard") }
            if (v != null && v.exists) {
                val ok = v.live && v.pcOnline
                Text(if (ok) "Live" else "Old data", color = if (ok) Mc.Good else Mc.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 8.dp).clip(RoundedCornerShape(50)).background(if (ok) Mc.GoodBg else Mc.WarnBg)
                        .padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        error?.let { McCard { Text(it, color = Mc.Bad, fontSize = 14.sp) } }
        if (v == null) { if (error == null) SkeletonCards(); return@Column }
        if (!v.exists) {
            SwitchesSection(switches, now, busy, ::switchOff)
            McCard {
                Text("The usage guard has not reported yet.", color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(v.detail.ifBlank { "Switch the PC on and check that the guard writes usage-guard.json." }, color = Mc.Muted, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp))
            }
            return@Column
        }
        if (v.changeState == "failed") McCard { Text("Setting not saved: ${v.changeDetail.ifBlank { "the PC did not answer" }}", color = Mc.Bad, fontSize = 13.sp) }

        // ---- gauges
        val lim = v.limits
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Box(Modifier.weight(1f)) { Gauge("5-hour", lim?.fivePct, v.settings.limit5h, UsageLogic.countdown(lim?.fiveResets, now)) }
            Box(Modifier.weight(1f)) { Gauge("Weekly", lim?.sevenPct, v.settings.limit7d, UsageLogic.countdown(lim?.sevenResets, now)) }
        }
        McCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CapFontScale(ROW_FONT_SCALE) { Label("Saved today") }
                Spacer(Modifier.width(12.dp))
                Text("${v.handoffsToday} hand-off${if (v.handoffsToday == 1) "" else "s"}  ·  ${v.blockedToday} Opus turn${if (v.blockedToday == 1) "" else "s"} blocked",
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }

        // ---- chats
        Label("Chats (${v.chats.size})")
        if (v.chats.isEmpty()) Text("No Claude chat is running.", color = Mc.Muted, fontSize = 14.sp)
        v.chats.sortedByDescending { it.ctxPct ?: -1.0 }.forEach { c -> ChatCard(c, busy, ::act) }

        // ---- switches and sliders
        McCard {
            Label("Guard settings")
            SwitchRow("Auto-handoff", "A chat over the context limit is handed off by itself.", v.settings.autoHandoff, "mc-usage-auto-handoff") { postSettings(JSONObject().put("auto_handoff", it)) }
            SwitchRow("Block Opus", "Opus turns are stopped unless the chat is allowed.", v.settings.opusBlock, "mc-usage-block-opus") { postSettings(JSONObject().put("opus_block", it)) }
            SliderRow("Context warning", v.settings.ctxWarnPct, 10f..90f) { postSettings(JSONObject().put("ctx_warn_pct", it)) }
            SliderRow("5-hour limit warning", v.settings.limit5h, 30f..100f) { postSettings(JSONObject().put("limit_warn_5h", it)) }
            SliderRow("Weekly limit warning", v.settings.limit7d, 30f..100f) { postSettings(JSONObject().put("limit_warn_7d", it)) }
            if (v.changeState == "requested") Text("saving…", color = Mc.Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }

        // ---- tool switches
        SwitchesSection(switches, now, busy, ::switchOff)

        // ---- connectors
        Label("Connectors")
        ConnectorGrid(v.connectors, onTap = { connectorPick = it })
        Text("Turned on = loaded into every new chat. Tap one to turn it on or off in a chosen chat. Heavy = more than 40 tools.",
            color = Mc.Muted, fontSize = 12.sp)

        // ---- events
        Label("Events")
        if (v.events.isEmpty()) Text("Nothing yet.", color = Mc.Muted, fontSize = 14.sp)
        else McCard {
            v.events.take(15).forEachIndexed { i, e ->
                if (i > 0) Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 5.dp).size(8.dp).clip(CircleShape).background(when (e.kind) {
                        "block" -> Mc.Bad; "handoff" -> Mc.Good; "connector" -> Mc.Accent; else -> Mc.Warn }))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.text.ifBlank { e.kind }, color = Mc.Text, fontSize = 13.sp)
                        val who = v.chats.firstOrNull { it.id == e.session }?.title
                        Text(listOfNotNull(who, clock(e.at)).joinToString("  ·  "), color = Mc.Muted, fontSize = 11.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    connectorPick?.let { c ->
        val chats = view?.chats.orEmpty().filter { it.canMessage }
        val turnOn = !c.on
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-connector"), 
            onDismissRequest = { connectorPick = null }, containerColor = Mc.Card,
            title = { Text("${if (turnOn) "Turn on" else "Turn off"} ${c.name} in…", color = Mc.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (c.blurb.isNotBlank()) Text(c.blurb, color = Mc.Muted, fontSize = 13.sp)
                    Text("${c.tools} tools" + if (c.heavy) " - heavy: it adds a long tool list to the chat's context." else "", color = if (c.heavy) Mc.Warn else Mc.Muted, fontSize = 13.sp)
                    if (chats.isEmpty()) Text("No running Claude Desktop chat can be messaged from the phone.", color = Mc.Muted, fontSize = 13.sp)
                    chats.forEach { chat ->
                        TextButton(onClick = {
                            connectorPick = null
                            act(chat, if (turnOn) "connector_on" else "connector_off", c.name, "Asked ${chat.title.take(30)} to turn ${if (turnOn) "on" else "off"} ${c.name}")
                        }, modifier = Modifier.fillMaxWidth().mcTag("mc-usage-connector-chat")) { Text(chat.title, color = Mc.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onClick = { connectorPick = null }, modifier = Modifier.mcTag("mc-usage-connector-cancel")) { Text("Cancel", color = Mc.Muted) } },
        )
    }
}

/**
 * Switches: per running chat the tool servers that are on (name, blurb, lease or permanent) with an Off button, then the last changes.
 * Off applies from the chat's next message (mc-desk restarts the chat with --resume). Hidden while mc-desk has not reported switches.
 */
@Composable
private fun SwitchesSection(sw: SwitchesView?, now: Double, busy: List<String>, onOff: (String, String) -> Unit) {
    if (sw == null || !sw.known) return
    Label("Switches")
    if (sw.changeState == "failed") McCard { Text("Not switched off: ${sw.changeDetail.ifBlank { "the PC did not answer" }}", color = Mc.Bad, fontSize = 13.sp) }
    if (sw.chats.isEmpty()) Text("No chat has an extra tool server on.", color = Mc.Muted, fontSize = 14.sp)
    sw.chats.forEach { c ->
        McCard {
            Text(c.title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            c.servers.forEach { s ->
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name + if (s.tools > 0) "  ${s.tools}" else "", color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        if (s.blurb.isNotBlank()) Text(s.blurb, color = Mc.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(SwitchesLogic.lease(s, now), color = if (s.permanent) Mc.Muted else Mc.Warn, fontSize = 12.sp)
                    }
                    val working = "${c.id}|off|${s.name}" in busy
                    TextButton(onClick = { onOff(c.id, s.name) }, enabled = !working && sw.pcOnline, modifier = Modifier.mcTag("mc-usage-switch-off")) {
                        Text(if (working) "…" else "Off", color = if (sw.pcOnline) Mc.Accent else Mc.Muted, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (sw.log.isNotEmpty()) McCard {
        Label("Last changes")
        sw.log.take(8).forEach { e -> SwitchLogRow(e, sw) }
    }
}

@Composable
private fun SwitchLogRow(e: SwitchChange, sw: SwitchesView) {
    Column(Modifier.padding(top = 6.dp)) {
        Text(SwitchesLogic.describe(e), color = Mc.Text, fontSize = 13.sp)
        val who = sw.chats.firstOrNull { it.id == e.chat }?.title
        Text(listOfNotNull(who, clock(e.at)).joinToString("  ·  "), color = Mc.Muted, fontSize = 11.sp)
    }
}

private fun actionTitle(action: String, connector: String) = when (action) {
    "handoff" -> "hand off now"
    "switch_model" -> "switch to Sonnet"
    "connector_on" -> "turn on $connector"
    "connector_off" -> "turn off $connector"
    else -> action
}

/** A 270-degree arc gauge. The little tick marks the warning threshold; the arc animates when the value changes. */
@Composable
private fun Gauge(label: String, pct: Double?, warn: Int, resets: String) {
    val band = UsageLogic.gaugeBand(pct, warn)
    val color = bandColor(band)
    val target = ((pct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    val shown by animateFloatAsState(target, tween(600), label = "gauge")
    val track = Mc.ButtonDark
    val tick = Mc.Text
    McCard {
        Label(label)
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(120.dp)) {
                val stroke = 12.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(inset, inset)
                drawArc(track, 135f, 270f, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                if (shown > 0f) drawArc(color, 135f, 270f * shown, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                val a = Math.toRadians((135.0 + 270.0 * warn / 100.0))
                val r = size.width / 2
                val c = Offset(size.width / 2, size.height / 2)
                drawLine(tick, c + Offset((Math.cos(a) * (r - stroke * 1.3)).toFloat(), (Math.sin(a) * (r - stroke * 1.3)).toFloat()),
                    c + Offset((Math.cos(a) * (r + 2)).toFloat(), (Math.sin(a) * (r + 2)).toFloat()), strokeWidth = 2.dp.toPx())
            }
            Text(if (pct == null) "?" else "${pct.toInt()}%", color = color, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(if (pct == null) "no data" else "resets in $resets", color = Mc.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatCard(c: UsageChat, busy: List<String>, act: (UsageChat, String, String, String) -> Unit) {
    val band = UsageLogic.ctxBand(c.ctxPct)
    val frac by animateFloatAsState(((c.ctxPct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f), tween(500), label = "ctx")
    McCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(c.title, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(UsageLogic.modelLabel(c.model), color = if (c.opus) Mc.OnBad else Mc.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (c.opus) Mc.Bad else Mc.ButtonDark).padding(horizontal = 10.dp, vertical = 3.dp))
        }
        Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Mc.ButtonDark)) {
            Box(Modifier.fillMaxWidth(frac).height(8.dp).clip(RoundedCornerShape(4.dp)).background(bandColor(band)))
        }
        Text("context ${c.ctxPct?.let { "${it.toInt()}%" } ?: "?"}  ·  ${c.turns} turns", color = Mc.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        if (c.flags.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                c.flags.forEach { f ->
                    Text(when (f) { "context_high" -> "context high"; "opus" -> "Opus"; "limit_high" -> "near limit"; else -> f }, color = Mc.Warn, fontSize = 11.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.WarnBg).padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
        }
        FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val strong = c.suggest == "handoff" || band == Band.Bad
            ActionButton("Hand off now", strong, c.canMessage && "${c.id}|handoff" !in busy, keyedTag("mc-usage-handoff", c.id.toString())) { act(c, "handoff", "", "Hand-off asked in ${c.title.take(30)}") }
            if (UsageLogic.canSwitch(c)) ActionButton("Switch to Sonnet", c.suggest == "switch_model", c.canMessage && "${c.id}|switch_model" !in busy, keyedTag("mc-usage-switch-sonnet", c.id.toString())) { act(c, "switch_model", "", "Switch asked in ${c.title.take(30)}") }
            if (c.opus) {
                if (c.opusAllowed) ActionButton("Opus allowed - block", false, "${c.id}|block_opus" !in busy, keyedTag("mc-usage-block-opus", c.id.toString())) { act(c, "block_opus", "", "Opus blocked for this chat") }
                else ActionButton("Allow Opus", false, "${c.id}|allow_opus" !in busy, keyedTag("mc-usage-allow-opus", c.id.toString())) { act(c, "allow_opus", "", "Opus allowed for this chat") }
            }
        }
        if (!c.canMessage) Text("The phone can only type into Claude Desktop chats on the PC.", color = Mc.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun ActionButton(text: String, primary: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Text(text, color = if (!enabled) Mc.Muted else if (primary) Mc.OnAccent else Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.mcTag(tag).clip(RoundedCornerShape(12.dp)).background(if (primary && enabled) Mc.Accent else Mc.ButtonDark)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp))
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(hint, color = Mc.Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.mcTag(tag), colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent))
    }
}

/** A slider that only talks to the Pi when the finger lifts (not on every tick). */
@Composable
private fun SliderRow(title: String, value: Int, range: ClosedFloatingPointRange<Float>, onSet: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.padding(top = 8.dp)) {
        Row {
            Text(title, color = Mc.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text("${v.toInt()}%", color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(value = v, onValueChange = { v = it }, onValueChangeFinished = { if (v.toInt() != value) onSet(v.toInt()) },
            valueRange = range, steps = (range.endInclusive - range.start).toInt() / 5 - 1,
            colors = SliderDefaults.colors(thumbColor = Mc.Accent, activeTrackColor = Mc.Accent, inactiveTrackColor = Mc.ButtonDark))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectorGrid(list: List<UsageConnector>, onTap: (UsageConnector) -> Unit) {
    if (list.isEmpty()) { Text("The guard has not listed any connectors.", color = Mc.Muted, fontSize = 14.sp); return }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        list.sortedWith(compareByDescending<UsageConnector> { it.on }.thenBy { it.name }).forEach { c ->
            androidx.compose.material3.Surface(
                onClick = { onTap(c) }, shape = RoundedCornerShape(50), color = if (c.on) Mc.NavSelected else Mc.Card,
                border = BorderStroke(1.dp, if (c.on) Mc.Accent else if (c.heavy) Mc.WarnBorder else Mc.Border),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (c.on) Mc.Good else Mc.Idle))
                    Spacer(Modifier.width(7.dp))
                    Text(c.name, color = if (c.on) Mc.Text else Mc.Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("  ${c.tools}", color = if (c.heavy) Mc.Warn else Mc.Muted, fontSize = 12.sp)
                    if (c.heavy) Text("  heavy", color = Mc.Warn, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
