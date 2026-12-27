package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Needs
import cz.filip.missioncontrol.data.NeedsResult
import cz.filip.missioncontrol.data.Rule
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Systems tab, "Always-allow" segment: every rule from both sources, one tap to remove (inline confirm). */
@Composable
fun RulesScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap by Needs.rules.collectAsState()
    val confirm = remember { mutableStateOf<String?>(null) }
    val busy = remember { mutableStateMapOf<String, String>() }
    val notes = remember { mutableStateMapOf<String, String>() }
    var loadError by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) {
        while (resumed) {
            val r = Needs.refreshRules(ctx)
            loadError = when (r) {
                is NeedsResult.Ok -> null
                is NeedsResult.Unauthorized -> { onLoggedOut(); break }
                is NeedsResult.Offline -> "Could not reach mc-pi."
                else -> "Could not load the rules."
            }
            delay(10_000)
        }
    }

    fun remove(r: Rule) {
        val act = ctx as? FragmentActivity ?: return
        confirm.value = null
        notes.remove(r.id)
        busy[r.id] = "Removing…"
        scope.launch {
            val res = Needs.removeRule(act, r.id)
            busy.remove(r.id)
            when (res) {
                is NeedsResult.Ok -> Toast.makeText(ctx, "Rule removed", Toast.LENGTH_SHORT).show()
                is NeedsResult.Cancelled -> {}
                is NeedsResult.Unauthorized -> onLoggedOut()
                is NeedsResult.Offline -> notes[r.id] = "Offline: the rule stays until you retry."
                is NeedsResult.RelayAuth -> notes[r.id] = "mc-pi cannot sign in to mc-desk right now."
                is NeedsResult.Fingerprint -> notes[r.id] = "Refused by the Pi. ${res.detail}".trim()
                else -> notes[r.id] = "Not removed."
            }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Tools you allowed for good in a folder. mc-desk chats and Claude app cards are listed together. Remove one and it asks again.",
            color = Mc.Muted, fontSize = 13.sp)
        loadError?.let { McCard { Text(it, color = Mc.Bad, fontSize = 14.sp) } }
        PhoneGate()
        val s = snap
        if (s != null && (!s.mcOnline || s.cached)) {
            McCard { Text("mc-desk offline" + (s.ageS?.let { ", rules last seen ${NeedsLogic.ageMinutes(it)}" } ?: ""), color = Mc.Warn, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        }
        if (s == null) { if (loadError == null) SkeletonCards(2); return@Column }
        Label("Rules · ${s.rules.size}")
        if (s.rules.isEmpty()) Text("No always-allow rules.", color = Mc.Muted, fontSize = 14.sp)
        s.rules.forEach { r ->
            McCard {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(r.source + (if (r.kind.isNotBlank()) " · ${r.kind}" else ""), color = Mc.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.Chip).padding(horizontal = 10.dp, vertical = 4.dp))
                }
                Text(toolShort(r.tool), color = Mc.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                Text(wholeDrive(r.folder).ifBlank { "any folder" }, color = Mc.Muted, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val last = r.lastUsedAt?.let { NeedsLogic.relTime(it).ifEmpty { it } } ?: "never"
                Text("last used $last · used ${r.useCount}×", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                busy[r.id]?.let { Text(it, color = Mc.Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
                notes[r.id]?.let { Text(it, color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
                if (busy[r.id] == null) {
                    if (confirm.value == r.id) {
                        Text("Remove this rule? The next call asks again.", color = Mc.Text, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            DarkBtn("Cancel", Modifier.weight(1f).mcTag(keyedTag("mc-rule-remove-cancel", r.id)), outlined = true) { confirm.value = null }
                            androidx.compose.foundation.layout.Spacer(Modifier.weight(0.35f))
                            PrimaryButton("Remove", Modifier.weight(1f).mcTag(keyedTag("mc-rule-remove-confirm", r.id))) { remove(r) }
                        }
                    } else OutlinedButton(onClick = { confirm.value = r.id; notes.remove(r.id) }, shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Mc.Border), colors = ButtonDefaults.outlinedButtonColors(containerColor = Mc.ButtonDark, contentColor = Mc.Bad),
                        modifier = Modifier.padding(top = 10.dp).heightIn(min = 48.dp).mcTag(keyedTag("mc-rule-remove", r.id))) { Text("Remove", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

/** What the Claude app's permission gate may allow by itself; changing it asks for the fingerprint. */
@Composable
private fun PhoneGate() {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    val live = polled(30_000, "gate-$reload") { cz.filip.missioncontrol.data.Api.get(ctx, "/api/sessions") }.first ?: return
    val auto = live.optJSONObject("gate_config")?.optString("auto") ?: "none"
    McCard(onClick = { open = true }, modifier = Modifier.mcTag("mc-session-auto-approve-change")) {
        Text("Claude app, without asking: " + if (auto == "readonly") "read-only tools" else "nothing", color = Mc.Text, fontSize = 15.sp)
        Text("Change", color = Mc.Accent, fontSize = 13.sp)
    }
    if (open) GateConfigDialog(auto, live.optBoolean("has_key")) { open = false; reload++ }
}
