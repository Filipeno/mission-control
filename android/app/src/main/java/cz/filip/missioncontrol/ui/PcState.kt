package cz.filip.missioncontrol.ui

import android.widget.Toast
import kotlinx.coroutines.delay
import kotlin.coroutines.cancellation.CancellationException
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.UsageLogic
import cz.filip.missioncontrol.widget.McWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** From this much of the 5-hour or weekly limit the top line says so; below it usage is only in More. */
internal const val USAGE_IN_TOP_FROM = 80

/** The top line's usage words, or null while both limits are under [USAGE_IN_TOP_FROM] or unknown. */
internal fun usageTopLabel(five: Double?, week: Double?): String? {
    val f = five?.takeIf { it >= USAGE_IN_TOP_FROM }
    val w = week?.takeIf { it >= USAGE_IN_TOP_FROM }
    if (f == null && w == null) return null
    return listOfNotNull(f?.let { "5 h ${it.toInt()}%" }, w?.let { "week ${it.toInt()}%" }).joinToString(" · ")
}

/** The PC as the Pi last reported it. [data] null: no answer yet. [code]: the failed answer's status, 0 = no answer at all. */
class PcStateNow(val data: JSONObject?, val failed: Boolean, val code: Int = 0) {
    val pc: JSONObject? get() = data?.optJSONObject("pc")
    val online: Boolean get() = pc?.optBoolean("online") == true
    /** Sleep is carried out by the PC helper; without it the button is off. */
    val helper: Boolean get() = pc?.optBoolean("helper") == true
    val word: String get() = pcWord(failed, code, pc != null, online, "")
    val good: Boolean get() = !failed && online
}

/** [pending] is "wake", "sleep" or "": what was tapped and is not confirmed yet. A 502 is the Pi saying it cannot see the PC. */
internal fun pcWord(failed: Boolean, code: Int, known: Boolean, online: Boolean, pending: String): String = when {
    failed && code == 0 -> "Offline"
    failed -> "PC unreachable"
    pending == "wake" -> "PC waking…"
    pending == "sleep" -> "Going to sleep…"
    !known -> "PC ?"
    online -> "PC on"
    else -> "PC asleep"
}

@Composable
fun rememberPcState(): PcStateNow {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(PcStateNow(null, false)) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) {
        while (resumed) {
            now = try { PcStateNow(withContext(Dispatchers.IO) { Api.get(ctx, "/api/home") }, false) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { PcStateNow(now.data, true, (e as? ApiError)?.code ?: 0) }
            delay(if (now.data == null) 2_000 else 5_000)
        }
    }
    return now
}

/** Wake and Sleep, shared by Home's button, the PC sheet and the Sleep question, so all of them see a tap that is on its way. */
class PcActions(private val run: (String, String, String) -> Unit, val pending: String) {
    fun wake() = run("/api/pc/wake", "Wake sent", "wake")
    fun sleep() = run("/api/pc/sleep", "Sleep sent", "sleep")
}

@Composable
fun rememberPcActions(state: PcStateNow): PcActions {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf("") }
    // The PC confirms by changing state; a tap it never confirmed is forgotten.
    if ((pending == "wake" && state.online) || (pending == "sleep" && !state.online && !state.failed)) pending = ""
    LaunchedEffect(pending) { if (pending.isNotEmpty()) { delay(90_000); pending = "" } }
    return PcActions({ path, ok, word ->
        if (pending.isEmpty()) {
            pending = word
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { Api.post(ctx, path) }
                    McWidget.refresh(ctx)
                    Toast.makeText(ctx, ok, Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    pending = ""
                    Toast.makeText(ctx, (e as? ApiError)?.let(::plainError) ?: "Failed", Toast.LENGTH_LONG).show()
                }
            }
        }
    }, pending)
}

/** Home's top line: the state (a tap opens the PC sheet) and the one button. Wake is filled; Sleep is outlined, unlike Allow. */
@Composable
fun HomeStatus(state: PcStateNow, actions: PcActions, onPc: () -> Unit, onSleep: () -> Unit) {
    CapFontScale(ROW_FONT_SCALE) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onPc, shape = RoundedCornerShape(50), color = Mc.ButtonDark, modifier = Modifier.weight(1f, fill = false).mcTag("mc-top-pc")) {
                Row(Modifier.heightIn(min = 48.dp).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (state.good) Mc.Good else if (state.failed) Mc.Bad else Mc.Idle))
                    Spacer(Modifier.width(8.dp))
                    Text(pcWord(state.failed, state.code, state.pc != null, state.online, actions.pending), color = Mc.Text, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, lineHeight = 18.sp, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = Mc.Muted)
                }
            }
            if (state.pc != null && !state.failed) {
                Spacer(Modifier.width(8.dp))
                val m = Modifier.heightIn(min = 48.dp)
                if (state.online) OutlinedButton(onClick = onSleep, enabled = state.helper && actions.pending.isEmpty(),
                    contentPadding = PaddingValues(horizontal = 16.dp), modifier = m.mcTag("mc-top-sleep")) { Text("Sleep", color = Mc.Text, maxLines = 1, softWrap = false) }
                else Button(onClick = { actions.wake() }, enabled = actions.pending.isEmpty(), contentPadding = PaddingValues(horizontal = 16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = m.mcTag("mc-top-wake")) { Text("Wake", maxLines = 1, softWrap = false) }
            }
        }
    }
}

/** The pill at the top left of every place; the usage warning sits beside it. */
@Composable
fun TopStatus(state: PcStateNow, onPc: () -> Unit, onUsage: () -> Unit) {
    val ctx = LocalContext.current
    val usage = polled(30_000, "usage") { UsageLogic.parse(Api.get(ctx, "/api/usage")) }.first
    CapFontScale(ROW_FONT_SCALE) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onPc, shape = RoundedCornerShape(50), color = Mc.ButtonDark, modifier = Modifier.mcTag("mc-top-pc")) {
                Row(Modifier.heightIn(min = 40.dp).padding(start = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (state.good) Mc.Good else if (state.failed) Mc.Bad else Mc.Idle))
                    Spacer(Modifier.width(8.dp))
                    Text(state.word, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = Mc.Muted)
                }
            }
            usageTopLabel(usage?.limits?.fivePct, usage?.limits?.sevenPct)?.let {
                TextButton(onClick = onUsage, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-top-usage")) {
                    Text(it, color = Mc.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                }
            }
        }
    }
}

/** The PC state sheet (Wake, Sleep, lights, laptop, Pi, all devices) and the Sleep question, which a widget can also ask. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcControls(state: PcStateNow, actions: PcActions, sheetOpen: Boolean, askSleep: Boolean, onSheet: (Boolean) -> Unit, onAskSleep: (Boolean) -> Unit,
               onAllDevices: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun post(path: String, body: JSONObject = JSONObject(), ok: String) {
        scope.launch {
            try { withContext(Dispatchers.IO) { Api.post(ctx, path, body) }; Toast.makeText(ctx, ok, Toast.LENGTH_SHORT).show() }
            catch (e: ApiError) { Toast.makeText(ctx, plainError(e), Toast.LENGTH_LONG).show() }
        }
    }

    if (sheetOpen) ModalBottomSheet(onDismissRequest = { onSheet(false) }, containerColor = Mc.Bg, modifier = Modifier.mcTag("mc-sheet-pc")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when {
                state.failed && state.code == 0 -> "Offline"
                state.failed -> "PC unreachable"
                actions.pending == "wake" -> "PC is waking…"
                actions.pending == "sleep" -> "PC is going to sleep…"
                state.data == null -> "Checking…"
                state.online -> "PC is on"
                else -> "PC is asleep"
            }, color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            val (net, _) = netLabel(ctx, if (state.failed && state.code == 0) false else if (state.data != null) true else null)
            Text(when {
                state.failed && state.code == 0 -> "The Pi is not answering. Check home Wi-Fi or VPN."
                state.failed -> "The Pi answers, but cannot see the PC."
                else -> net
            }, color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.mcTag("mc-home-net"))
            val d = state.data
            if (d != null && !state.failed) {
                if (state.online) OutlinedButton(onClick = { onAskSleep(true) }, enabled = actions.pending.isEmpty() && state.helper,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).mcTag("mc-home-sleep")) { Text("Put to sleep", color = Mc.Text) }
                else Button(onClick = { actions.wake() }, enabled = actions.pending.isEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).mcTag("mc-home-wake")) { Text("Wake PC") }
                if (state.online && !state.helper)
                    Text("Sleep needs the PC helper (mc-pc), which is not reporting.", color = Mc.Muted, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    d.optJSONObject("lights")?.takeIf { it.length() > 0 }?.let { l ->
                        SheetLightsTile(l, Modifier.weight(1f)) { on -> post("/api/lights", JSONObject().put("on", on), "Lights ${if (on) "on" else "off"} sent") }
                    }
                    d.optJSONObject("pi")?.takeIf { it.length() > 0 }?.let { SheetPiTile(it, Modifier.weight(1f)) }
                }
                d.optJSONObject("hosts")?.optJSONObject("laptop")?.let { lap ->
                    HostCard(lap, false, onWake = { post("/api/hosts/laptop/wake", ok = "Wake sent (not confirmed until the laptop answers)") }, onChanged = {})
                }
            }
            OutlinedButton(onClick = { onSheet(false); onAllDevices() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).mcTag("mc-pc-all")) {
                Text("All devices", color = Mc.Text)
            }
        }
    }

    if (askSleep) AlertDialog(
        modifier = Modifier.mcTag("mc-dialog-sleep"),
        onDismissRequest = { onAskSleep(false) },
        title = { Text("Put the PC to sleep?") },
        text = { Text("It sleeps right away, even if something is running.") },
        confirmButton = { TextButton(modifier = Modifier.mcTag("mc-home-sleep-confirm"), onClick = { onAskSleep(false); actions.sleep() }) { Text("Sleep") } },
        dismissButton = { TextButton(onClick = { onAskSleep(false) }, modifier = Modifier.mcTag("mc-home-sleep-cancel")) { Text("Cancel") } },
        containerColor = Mc.Card,
    )
}
