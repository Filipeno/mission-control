package cz.filip.missioncontrol.ui

import android.widget.Toast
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
import androidx.compose.runtime.mutableIntStateOf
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

/** The PC as the Pi last reported it. [data] null: no answer yet. */
class PcStateNow(val data: JSONObject?, val failed: Boolean) {
    val pc: JSONObject? get() = data?.optJSONObject("pc")
    val online: Boolean get() = pc?.optBoolean("online") == true
    val word: String get() = when {
        failed -> "Offline"
        pc == null -> "PC ?"
        online -> "PC on"
        else -> "PC asleep"
    }
    val good: Boolean get() = !failed && online
}

/** [tick] changes after a tap, so the answer is asked for again at once. */
@Composable
fun rememberPcState(tick: Int = 0): PcStateNow {
    val ctx = LocalContext.current
    val r = polled(8_000, "pc-$tick") { Api.get(ctx, "/api/home") }
    return PcStateNow(r.first, r.second != null)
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

/** The PC state sheet (Wake, Sleep, all devices) and the Sleep question, which a widget can also ask. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcControls(sheetOpen: Boolean, askSleep: Boolean, onSheet: (Boolean) -> Unit, onAskSleep: (Boolean) -> Unit, onAllDevices: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf("") }

    fun act(path: String, ok: String, word: String) {
        pending = word
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Api.post(ctx, path) }
                McWidget.refresh(ctx)
                Toast.makeText(ctx, ok, Toast.LENGTH_SHORT).show()
            } catch (e: ApiError) {
                pending = ""
                Toast.makeText(ctx, plainError(e), Toast.LENGTH_LONG).show()
            }
            tick++
        }
    }

    if (sheetOpen) ModalBottomSheet(onDismissRequest = { onSheet(false) }, containerColor = Mc.Bg, modifier = Modifier.mcTag("mc-sheet-pc")) {
        val state = rememberPcState(tick)
        if ((pending == "wake" && state.online) || (pending == "sleep" && !state.online)) pending = ""
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when {
                pending == "wake" -> "PC is waking…"
                pending == "sleep" -> "PC is going to sleep…"
                state.failed -> "Offline"
                state.data == null -> "Checking…"
                state.online -> "PC is on"
                else -> "PC is asleep"
            }, color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            val (net, _) = netLabel(ctx, if (state.failed) false else if (state.data != null) true else null)
            Text(if (state.failed) "The Pi is not answering. Check home Wi-Fi or VPN." else net, color = Mc.Muted, fontSize = 14.sp,
                modifier = Modifier.mcTag("mc-home-net"))
            if (state.data != null && !state.failed) {
                val pc = state.pc
                if (state.online) Button(onClick = { onAskSleep(true) }, enabled = pending.isEmpty() && pc?.optBoolean("helper") == true,
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).mcTag("mc-home-sleep")) { Text("Put to sleep") }
                else Button(onClick = { act("/api/pc/wake", "Wake sent", "wake") }, enabled = pending.isEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).mcTag("mc-home-wake")) { Text("Wake PC") }
                if (state.online && pc?.optBoolean("helper") != true)
                    Text("Sleep needs the PC helper (mc-pc), which is not reporting.", color = Mc.Muted, fontSize = 14.sp)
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
        confirmButton = { TextButton(modifier = Modifier.mcTag("mc-home-sleep-confirm"), onClick = { onAskSleep(false); act("/api/pc/sleep", "Sleep sent", "sleep") }) { Text("Sleep") } },
        dismissButton = { TextButton(onClick = { onAskSleep(false) }, modifier = Modifier.mcTag("mc-home-sleep-cancel")) { Text("Cancel") } },
        containerColor = Mc.Card,
    )
}
