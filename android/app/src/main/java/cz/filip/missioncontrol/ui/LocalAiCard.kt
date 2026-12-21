package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun JSONObject.num(k: String): Double? = optDouble(k).takeIf { !it.isNaN() }

private val AI_SWITCH_SECONDS = 60

/** "Normal" / "AI (qwen)" / "Gaming (auto)" for the current PC mode (from /api/system pc_mode). */
fun pcModeLabel(m: JSONObject?): String {
    val mode = m?.optString("mode").orEmpty()
    return when (mode) {
        "normal" -> "Normal"
        "ai" -> "AI" + m?.optString("model").orEmpty().takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        "gaming" -> if (m?.optBoolean("auto") == true) "Gaming (auto)" else "Gaming"
        else -> "unknown"
    }
}

/**
 * The 3-way PC mode switch (inside the PC card). [onSwitch] (mode, model) posts the request; the card shows the
 * progress from the Pi's `switch` state (requested -> done / failed).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PcModeSwitch(pc: JSONObject?, onSwitch: (String, String) -> Unit, onAutoSave: ((JSONObject) -> Unit)? = null) {
    if (pc == null) return
    val sw = pc.optJSONObject("switch") ?: JSONObject()
    val switching = sw.optString("state") == "requested"
    val current = pc.optString("mode")
    // model chips come from the PC's registry list (pc.models = [{id,label,tuned}]); fall back to the two original ones
    val models = remember(pc.optJSONArray("models")?.toString()) {
        val a = pc.optJSONArray("models")
        val l = (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) }
            .map { Triple(it.optString("id"), it.optString("label").ifBlank { it.optString("id") }, it.optBoolean("tuned", true)) }
            .filter { it.first.isNotBlank() }
        l.ifEmpty { listOf(Triple("qwen", "Qwen3-Coder 30B", true), Triple("gptoss", "gpt-oss 20B", true)) }
    }
    var model by remember { mutableStateOf(models.firstOrNull()?.first ?: "qwen") }
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis() / 1000.0) }
    LaunchedEffect(switching) { while (switching) { now = System.currentTimeMillis() / 1000.0; delay(1000) } }
    LaunchedEffect(pc.optString("model"), models) { pc.optString("model").takeIf { m -> models.any { it.first == m } }?.let { model = it } }

    fun pick(mode: String, m: String) {
        if (switching) return
        if (current == "ai" && (mode != "ai" || m != pc.optString("model"))) confirm = mode to m      // stops the model server
        else onSwitch(mode, m)
    }

    Spacer(Modifier.height(8.dp))
    HorizontalSeparator()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Box(Modifier.weight(1f)) { Label("PC mode") }
        val label = pcModeLabel(pc)
        Text(if (pc.optBoolean("known")) label else "$label · stale", color = if (pc.optBoolean("known")) Mc.Text else Mc.Muted,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(Mc.Bg)
        .border(1.dp, Mc.Border, RoundedCornerShape(14.dp))) {
        listOf("normal" to "Normal", "ai" to "AI", "gaming" to "Gaming").forEach { (mode, text) ->
            val selected = current == mode
            val target = sw.optString("target") == mode && switching
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .background(if (selected) Mc.NavSelected else Color.Transparent)
                    .mcTag(keyedTag("mc-localai-mode", mode)).clickable(enabled = !switching && !selected) { pick(mode, if (mode == "ai") model else "") }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                CapFontScale {
                    Text(
                        if (selected && mode == "gaming" && pc.optBoolean("auto")) "Gaming (auto)" else text,
                        color = if (selected) Mc.Accent else if (target) Mc.Warn else if (switching) Mc.Idle else Mc.Text,
                        fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("AI model", color = Mc.Muted, fontSize = 13.sp)
        Spacer(Modifier.width(8.dp))
        Box {
            val cur = models.firstOrNull { it.first == model }
            Text(
                (cur?.first ?: model) + if (cur != null && !cur.third) " (untuned)" else "", color = Mc.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.NavSelected).mcTag("mc-localai-model").clickable(enabled = !switching) { menuOpen = true }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = Mc.Card) {
                models.forEach { (id, label, tuned) ->
                    DropdownMenuItem(
                        text = { Text(if (tuned) label else "$label (untuned)", color = if (model == id) Mc.Accent else Mc.Text, fontSize = 13.sp) },
                        onClick = { menuOpen = false; model = id; if (current == "ai" && pc.optString("model") != id) pick("ai", id) },
                    )
                }
            }
        }
        Text(" v", color = Mc.Muted, fontSize = 12.sp)
    }
    if (current == "gaming" && pc.optBoolean("auto")) {
        Text("The game watcher switched to Gaming by itself and will switch back when the game closes.", color = Mc.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp))
    }
    pc.num("since")?.let { if (!switching) Text("since ${clock(it)}", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
    if (switching) {
        val target = sw.optString("target")
        val elapsed = (now - (sw.num("at") ?: now)).coerceAtLeast(0.0)
        val tText = pcModeLabel(JSONObject().put("mode", target).put("model", sw.optString("model")))
        val ai = target == "ai"
        Text(
            "Switching to $tText… ${elapsed.toInt()} s" + if (ai) " of about $AI_SWITCH_SECONDS s" else "",
            color = Mc.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
        )
        if (ai) LinearProgressIndicator(progress = { (elapsed / AI_SWITCH_SECONDS).toFloat().coerceIn(0.02f, 0.98f) }, color = Mc.Warn, trackColor = Mc.ButtonDark,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp)))
        else LinearProgressIndicator(color = Mc.Warn, trackColor = Mc.ButtonDark, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp)))
    } else if (sw.optString("state") == "failed") {
        Text("Switch to ${sw.optString("target")} failed: ${sw.optString("detail").ifBlank { "no answer" }}", color = Mc.Bad, fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp))
    }
    if (onAutoSave != null) AutoModeSection(pc, onAutoSave)
    confirm?.let { (mode, m) ->
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-stop-local-ai"), 
            onDismissRequest = { confirm = null }, containerColor = Mc.Card,
            title = { Text("Stop the local AI?") },
            text = { Text("The model server stops and its running jobs end. Switch to ${pcModeLabel(JSONObject().put("mode", mode).put("model", m))}?", color = Mc.Muted) },
            confirmButton = { TextButton(onClick = { confirm = null; onSwitch(mode, m) }, modifier = Modifier.mcTag("mc-local-ai-switch-confirm")) { Text("Switch") } },
            dismissButton = { TextButton(onClick = { confirm = null }, modifier = Modifier.mcTag("mc-local-ai-switch-cancel")) { Text("Cancel") } },
        )
    }
}

/** Auto mode: switch, idle minutes (5/10/30) and the ai-friendly app list; every change is saved at once via [onSave]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoModeSection(pc: JSONObject, onSave: (JSONObject) -> Unit) {
    val am = pc.optJSONObject("auto_mode")
    val saved = pc.optJSONObject("auto_mode_save")?.optString("state").orEmpty()
    val enabled = am?.optBoolean("enabled") == true
    val idle = am?.optInt("idle_minutes", 10) ?: 10
    val apps = remember(am?.optJSONArray("rules")?.toString()) {
        val a = am?.optJSONArray("rules")
        (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it)?.optString("app")?.takeIf { n -> n.isNotBlank() } }
    }
    var newApp by remember { mutableStateOf("") }
    fun save(en: Boolean = enabled, mins: Int = idle, list: List<String> = apps) {
        val rules = org.json.JSONArray()
        list.forEach { rules.put(JSONObject().put("app", it).put("effect", "ai-friendly")) }
        onSave(JSONObject().put("enabled", en).put("idle_minutes", mins).put("rules", rules))
    }
    var appsOpen by remember { mutableStateOf(false) }
    Spacer(Modifier.height(8.dp))
    HorizontalSeparator()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f)) { Label("Auto mode") }
        if (saved == "requested") Text("saving…", color = Mc.Warn, fontSize = 12.sp, maxLines = 1, softWrap = false)
        Switch(checked = enabled, onCheckedChange = { save(en = it) }, enabled = am != null, modifier = Modifier.mcTag("mc-local-ai-auto"), colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent))
    }
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (am != null) (listOf(5, 10, 30) + if (idle in listOf(5, 10, 30)) emptyList() else listOf(idle)).forEach { m ->
            val on = idle == m
            Text("$m", color = if (on) Mc.Accent else Mc.Muted, fontSize = 12.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Mc.NavSelected else Mc.ButtonDark)
                    .mcTag(keyedTag("mc-localai-idle-mins", "$m")).clickable { if (!on) save(mins = m) }.padding(horizontal = 9.dp, vertical = 4.dp))
        }
        if (am != null) Text("min", color = Mc.Muted, fontSize = 12.sp)
    }
    if (am == null) { Text("Waiting for the PC to report its auto mode…", color = Mc.Muted, fontSize = 13.sp); return }
    Text("Idle PC + only AI-friendly apps open: AI on; game: Gaming.", color = Mc.Muted, fontSize = 12.sp)
    Text("AI-friendly apps (${apps.size})  ${if (appsOpen) "^" else "v"}", color = Mc.Muted, fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth().mcTag("mc-localai-apps-toggle").clickable { appsOpen = !appsOpen }.padding(top = 6.dp, bottom = 2.dp))
    if (appsOpen) {
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            apps.forEach { app ->
                Text("$app  ✕", color = Mc.Text, fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark).mcTag(keyedTag("mc-localai-app-remove", app)).clickable { save(list = apps - app) }.padding(horizontal = 10.dp, vertical = 4.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            BasicAddField(newApp, { if (it.length <= 80) newApp = it }, Modifier.weight(1f))
            TextButton(enabled = newApp.isNotBlank(), modifier = Modifier.mcTag("mc-local-ai-app-add"), onClick = {
                val n = newApp.trim()
                if (apps.none { it.equals(n, true) }) save(list = apps + n)
                newApp = ""
            }) { Text("Add") }
        }
    }
}

@Composable
private fun BasicAddField(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Mc.Bg).border(1.dp, Mc.Border, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        if (value.isEmpty()) Text("e.g. WindowsTerminal.exe", color = Mc.Muted, fontSize = 13.sp)
        androidx.compose.foundation.text.BasicTextField(value = value, onValueChange = onChange, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = Mc.Text, fontSize = 13.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Mc.Accent), modifier = Modifier.fillMaxWidth().mcTag("mc-local-ai-app"))
    }
}

@Composable
private fun HorizontalSeparator() = Box(Modifier.fillMaxWidth().height(1.dp).background(Mc.Border))

@Composable
private fun Meter(label: String, value: String, pct: Double?, color: Color = Mc.Accent) {
    Row(Modifier.padding(top = 8.dp)) {
        Text(label, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
    LinearProgressIndicator(progress = { ((pct ?: 0.0) / 100).toFloat().coerceIn(0f, 1f) }, color = color, trackColor = Mc.ButtonDark,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(5.dp).clip(RoundedCornerShape(3.dp)))
}

private fun pctColor(p: Double?) = when { (p ?: 0.0) >= 95 -> Mc.Bad; (p ?: 0.0) >= 85 -> Mc.Warn; else -> Mc.Accent }

private fun ago(unixS: Double): String {
    val s = (System.currentTimeMillis() / 1000.0 - unixS).toLong().coerceAtLeast(0)
    return when { s < 90 -> "${s} s ago"; s < 5400 -> "${s / 60} min ago"; else -> "${s / 3600} h ago" }
}

/** Live "Local AI" card. Refreshes every 5 s while it is on screen (the Pi then tells mc-pc to report faster). */
@Composable
fun LocalAiCard(active: Boolean, onOpenReport: (String) -> Unit, onOpenThinks: (String?) -> Unit, onOpenChat: () -> Unit, onLoggedOut: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var wantReport by remember { mutableStateOf(0.0) }          // unix time of the tap, 0 = not waiting
    var wantMorning by remember { mutableStateOf(0.0) }         // same for the morning summary

    LaunchedEffect(wantMorning) {
        val t0 = wantMorning
        if (t0 <= 0) return@LaunchedEffect
        while (wantMorning == t0) {
            delay(1500)
            try {
                val m = withContext(Dispatchers.IO) { Api.get(ctx, "/api/system/loop/morning") }
                val reqAt = m.num("requested_at") ?: 0.0
                val st = m.optString("state")
                if (st == "done" && reqAt >= t0 - 5) { wantMorning = 0.0; onOpenReport(m.optString("slug").ifBlank { "loop-morning" }); return@LaunchedEffect }
                if (st == "failed" && reqAt >= t0 - 5) {
                    wantMorning = 0.0; Toast.makeText(ctx, m.optString("detail").ifBlank { "Could not get the summary" }, Toast.LENGTH_LONG).show(); return@LaunchedEffect
                }
            } catch (e: ApiError) {
                if (e.code == 401) { wantMorning = 0.0; onLoggedOut(); return@LaunchedEffect }
            }
            if (System.currentTimeMillis() / 1000.0 - t0 > 45) {
                wantMorning = 0.0; Toast.makeText(ctx, "The PC did not answer", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(active) {
        while (active) {
            try {
                val v = withContext(Dispatchers.IO) { Api.get(ctx, "/api/system/localai") }
                d = v; error = null
                val rep = v.optJSONObject("report")
                if (wantReport > 0 && rep != null) {
                    val reqAt = rep.num("requested_at") ?: 0.0
                    when {
                        rep.optString("state") == "done" && reqAt >= wantReport - 5 -> { wantReport = 0.0; onOpenReport(rep.optString("slug")) }
                        rep.optString("state") == "failed" && reqAt >= wantReport - 5 -> {
                            wantReport = 0.0; Toast.makeText(ctx, rep.optString("detail").ifBlank { "Could not get the report" }, Toast.LENGTH_LONG).show()
                        }
                        System.currentTimeMillis() / 1000.0 - wantReport > 45 -> { wantReport = 0.0; Toast.makeText(ctx, "The PC did not answer", Toast.LENGTH_LONG).show() }
                    }
                }
            } catch (e: ApiError) {
                if (e.code == 401) onLoggedOut() else error = e.message
            }
            delay(5000)
        }
    }

    McCard {
        val live = d?.optBoolean("live") == true
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Label("Local AI") }
            Box(Modifier.size(9.dp).clip(CircleShape).background(if (live) Mc.Good else Mc.Idle))
            Spacer(Modifier.width(6.dp))
            Text(if (live) "live" else "no live data", color = if (live) Mc.Good else Mc.Muted, fontSize = 12.sp)
        }
        val v = d
        if (v == null) {
            Text(error ?: "Loading…", color = if (error != null) Mc.Bad else Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            return@McCard
        }
        error?.let { Text(it, color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        val mode = v.optJSONObject("mode")
        Text(pcModeLabel(mode), color = Mc.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        if (!live) {
            Text(if (v.optBoolean("pc_online")) "Waiting for the PC's first report…" else "The PC is off or its helper is not connected.",
                color = Mc.Muted, fontSize = 13.sp)
            return@McCard
        }
        // ---- model server
        val srv = v.optJSONObject("server") ?: JSONObject()
        val state = srv.optString("state", "down")
        val (stateText, stateColor) = when (state) {
            "busy" -> "Generating" to Mc.Accent
            "idle" -> "Idle, ready" to Mc.Good
            "loading" -> "Loading the model…" to Mc.Warn
            else -> "Server not running" to Mc.Muted
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(stateColor))
            Spacer(Modifier.width(8.dp))
            Text(stateText, color = stateColor, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            srv.optString("model").takeIf { it.isNotBlank() && it != "null" }?.let { Text("  ·  $it", color = Mc.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
        }
        if (state == "busy" || state == "idle") {
            val speed = srv.num("tok_s")?.let { "%.1f tok/s".format(it) } ?: "— tok/s"
            val slots = "${srv.optInt("busy")}/${srv.optInt("slots")} slots busy"
            val ctxText = srv.num("ctx")?.let { " · ctx ${(it / 1024).toInt()}k" } ?: ""
            Text("$speed · $slots$ctxText", color = Mc.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 4.dp))
            srv.num("prompt_tok_s")?.let { Text("prompt %.0f tok/s".format(it), color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
        }
        // ---- hardware
        val gpu = v.optJSONObject("gpu")
        if (gpu != null) {
            val util = gpu.num("util"); val used = gpu.num("mem_used_mb"); val total = gpu.num("mem_total_mb"); val temp = gpu.num("temp")
            Meter("GPU", (util?.let { "${it.toInt()}%" } ?: "—") + (temp?.let { " · ${it.toInt()} °C" } ?: ""), util, pctColor(util))
            val vp = if (used != null && total != null && total > 0) used / total * 100 else null
            Meter("VRAM", if (used != null && total != null) "%.1f / %.1f GB".format(used / 1024, total / 1024) else "—", vp, pctColor(vp))
        }
        v.num("cpu_pct")?.let { Meter("CPU", "${it.toInt()}%", it, pctColor(it)) }
        v.optJSONObject("ram")?.let { r ->
            val p = r.num("pct")
            Meter("RAM", if (r.num("used_gb") != null && r.num("total_gb") != null) "%.1f / %.1f GB".format(r.num("used_gb"), r.num("total_gb")) else "—", p, pctColor(p))
        }
        // ---- current job
        Spacer(Modifier.height(14.dp))
        HorizontalSeparator()
        Label("Current job")
        val job = v.optJSONObject("job")
        val agent = job?.optJSONObject("agent")
        if (agent == null) {
            Text("No loop running", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        } else {
            val updated = agent.num("updated")
            val stuck = updated != null && System.currentTimeMillis() / 1000.0 - updated > 300
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 8.dp)) {
                Text(agent.optString("task").removePrefix(agent.optString("id").takeIf { it.isNotBlank() && it != "null" }?.let { "$it: " } ?: ""), color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                val chipColor = if (stuck) Mc.Warn else Mc.Accent
                Text(if (stuck) "stuck" else "running", color = chipColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark).padding(horizontal = 10.dp, vertical = 4.dp))
            }
            val rounds = agent.optInt("rounds")
            val bits = listOfNotNull(
                if (rounds > 0) "round ${agent.optInt("iteration")}/$rounds" else "round ${agent.optInt("iteration")}",
                agent.optString("step").takeIf { it.isNotBlank() }?.let { "step $it" },
                agent.num("started")?.let { "started ${clock(it)}" },
                agent.num("eta")?.let { "ETA ${clock(it)}" })
            Text(bits.joinToString(" · "), color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
            val st = agent.num("started"); val eta = agent.num("eta")
            if (st != null && eta != null && eta > st) {
                val frac = ((System.currentTimeMillis() / 1000.0 - st) / (eta - st)).toFloat().coerceIn(0.02f, 1f)
                LinearProgressIndicator(progress = { frac }, color = if (stuck) Mc.Warn else Mc.Accent, trackColor = Mc.ButtonDark,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(5.dp).clip(RoundedCornerShape(3.dp)))
            }
            agent.optJSONObject("last_check")?.let { lc ->
                val ok = lc.optBoolean("ok")
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 4.dp).size(10.dp).clip(CircleShape).background(if (ok) Mc.Good else Mc.Bad))
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(lc.optString("cmd"), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        lc.num("at")?.let { Text("last check ${ago(it)}", color = Mc.Muted, fontSize = 13.sp) }
                        agent.optString("check_line").takeIf { it.isNotBlank() }?.let {
                            Text(it, color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        // ---- loop footer buttons
        val loopViews = v.optBoolean("loop_views")
        val chat = v.optJSONObject("chat")
        val chatOk = chat?.optBoolean("available") == true
        val btnColors = ButtonDefaults.buttonColors(containerColor = Mc.ButtonDark, contentColor = Mc.Accent,
            disabledContainerColor = Mc.ButtonDark, disabledContentColor = Mc.Muted)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (loopViews) {
                Button(onClick = { onOpenThinks(agent?.optString("id")?.takeIf { it.isNotBlank() }) }, modifier = Modifier.mcTag("mc-local-ai-thinks"), shape = RoundedCornerShape(14.dp),
                    colors = btnColors, border = BorderStroke(1.dp, Mc.Border)) {
                    Text("How it thinks", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        wantMorning = System.currentTimeMillis() / 1000.0
                        scope.launch {
                            try { withContext(Dispatchers.IO) { Api.post(ctx, "/api/system/loop/morning") } }
                            catch (e: ApiError) {
                                wantMorning = 0.0
                                if (e.code == 401) onLoggedOut() else Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    enabled = wantMorning <= 0, modifier = Modifier.mcTag("mc-local-ai-morning"), shape = RoundedCornerShape(14.dp), colors = btnColors, border = BorderStroke(1.dp, Mc.Border),
                ) { Text(if (wantMorning > 0) "Fetching…" else "Morning summary", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
            Button(onClick = onOpenChat, enabled = chatOk, modifier = Modifier.mcTag("mc-local-ai-chat"), shape = RoundedCornerShape(14.dp), colors = btnColors, border = BorderStroke(1.dp, Mc.Border)) {
                Text("Chat", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (!chatOk) chat?.optString("reason")?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = Mc.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        val log = job?.optJSONObject("log")
        if (log != null) {
            Text("Newest trial log", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            Text(log.optString("name") + (log.num("at")?.let { " · ${ago(it)}" } ?: ""), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            log.optString("line").takeIf { it.isNotBlank() }?.let {
                Text(it, color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        val rep = v.optJSONObject("report")
        if (rep?.optBoolean("exists") == true) {
            val waiting = wantReport > 0
            Button(
                onClick = {
                    wantReport = System.currentTimeMillis() / 1000.0
                    scope.launch {
                        try { withContext(Dispatchers.IO) { Api.post(ctx, "/api/system/localai/report") } }
                        catch (e: ApiError) { wantReport = 0.0; Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() }
                    }
                },
                enabled = !waiting, modifier = Modifier.padding(top = 12.dp).mcTag("mc-local-ai-report"), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Mc.ButtonDark, contentColor = Mc.Accent, disabledContainerColor = Mc.ButtonDark, disabledContentColor = Mc.Muted),
                border = BorderStroke(1.dp, Mc.Border),
            ) { Text(if (waiting) "Fetching report…" else "Open trials report", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}
