package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskAgents
import cz.filip.missioncontrol.data.DeskAgentsState
import cz.filip.missioncontrol.data.DeskResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Agents on the phone (More > Agents, next to Graphify): who is running, who is queued
 * and why (mc-pi's reason_detail), usage against the daily cap, and the kill switch.
 * Data rides GET /api/desk/agents; flipping the switch is tier H (confirm dialog, then
 * fingerprint, then POST). Polls while open; a failed refresh keeps the last good
 * overview under an honest error line instead of blanking it.
 */

@Composable
fun AgentsScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<DeskAgentsState?>(null) }
    var kill by remember { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var killPending by remember { mutableStateOf<Boolean?>(null) }
    var confirmKill by remember { mutableStateOf<Boolean?>(null) }

    suspend fun refresh(manual: Boolean = false) {
        if (manual) refreshing = true
        try {
            when (val r = Desk.fetchAgents(ctx)) {
                is DeskResult.Ok -> {
                    data = r.value
                    if (killPending == null) kill = r.value.killSwitch
                    error = null
                }
                is DeskResult.NotConfigured ->
                    error = "Agents relay is not set up on the Pi yet (mc-pi needs the desk relay)."
                is DeskResult.Unauthorized -> onLoggedOut()
                is DeskResult.Offline -> error = r.message
                is DeskResult.Cancelled -> error = r.reason
                is DeskResult.Error -> error = when {
                    r.status == 404 -> "This Pi does not offer Agents yet — update mc-pi and mc-desk."
                    r.detail.isNotBlank() -> r.detail
                    else -> "Agents unavailable: ${r.code} (${r.status})"
                }
            }
        } finally {
            if (manual) refreshing = false
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(8000)
        }
    }

    fun flipKill(on: Boolean) {
        if (killPending != null) return
        val act = ctx as? FragmentActivity
        if (act == null) { Toast.makeText(ctx, "Reopen the app and try again.", Toast.LENGTH_SHORT).show(); return }
        killPending = on   // instant pending feedback, before the fingerprint prompt
        scope.launch {
            try {
                when (val r = Desk.setKillSwitch(act, on, "Kill switch ${if (on) "ON" else "OFF"}")) {
                    is DeskResult.Ok -> {
                        kill = r.value
                        Toast.makeText(ctx, "Kill switch ${if (r.value) "on — agents stopped" else "off — agents may run"}",
                            Toast.LENGTH_SHORT).show()
                        refresh()
                    }
                    is DeskResult.Cancelled -> error = r.reason
                    is DeskResult.NotConfigured -> error = "Agents relay is not set up on the Pi yet."
                    is DeskResult.Unauthorized -> onLoggedOut()
                    is DeskResult.Offline -> { error = "${r.message} The switch may still have flipped."; refresh() }
                    is DeskResult.Error -> error = r.detail.ifBlank { "Kill switch not flipped: ${r.code} (${r.status})" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Kill switch not flipped: ${e.message}"
            } finally {
                killPending = null
            }
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Agents", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                val d = data
                Text(
                    when {
                        d == null -> "loading…"
                        else -> "${d.runningTotal ?: d.running.size} running · ${d.queueTotal ?: d.queue.size} queued" +
                            if (d.generatedAt.isNotBlank()) " · ${NeedsLogic.relTime(d.generatedAt)}" else ""
                    },
                    color = Mc.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Button(onClick = { scope.launch { refresh(manual = true) } }, enabled = !refreshing,
                modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-agents-refresh")) {
                if (refreshing) {
                    CircularProgressIndicator(Modifier.size(15.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(7.dp))
                }
                Text(if (refreshing) "Refreshing…" else "Refresh", maxLines = 1, softWrap = false)
            }
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Mc.Bad, fontSize = 13.sp)
            if (data != null) Text("Showing the last overview mc-pi sent.", color = Mc.Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(12.dp))

        // Kill switch first: it is the one control on this screen.
        McCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Kill switch", color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            killPending != null -> "Waiting for fingerprint…"
                            kill == true -> "On — agents are stopped"
                            kill == false -> "Off — agents may run"
                            data == null -> "loading…"
                            else -> "mc-pi did not report the switch state"
                        },
                        color = if (kill == true && killPending == null) Mc.Bad else Mc.Muted, fontSize = 12.5.sp,
                    )
                    Text("Fingerprint required to flip.", color = Mc.Muted, fontSize = 11.5.sp)
                }
                if (killPending != null) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Switch(
                    checked = killPending ?: (kill == true),
                    enabled = killPending == null && data != null,
                    onCheckedChange = { confirmKill = it },
                    modifier = Modifier.mcTag("mc-agents-kill-switch"),
                )
            }
        }

        val d = data
        if (d == null) {
            if (error == null) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(9.dp))
                    Text("Loading agents…", color = Mc.Muted, fontSize = 14.sp)
                }
            }
        } else {
            Spacer(Modifier.height(16.dp))
            Label("Usage today")
            Spacer(Modifier.height(6.dp))
            McCard {
                Text(DeskAgents.usageText(d.usedToday, d.dailyCap), color = Mc.Text,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                UsageBar(d.usedToday, d.dailyCap)
            }

            Spacer(Modifier.height(16.dp))
            Label("Agent cards")
            Spacer(Modifier.height(6.dp))
            if (d.cards.isEmpty()) {
                Text("mc-pi reported no agents.", color = Mc.Muted, fontSize = 14.sp)
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                d.cards.forEach { card ->
                    McCard {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(CircleShape)
                                .background(if ((card.running ?: 0) > 0) Mc.Good else Mc.Muted))
                            Spacer(Modifier.width(9.dp))
                            Text(card.name, color = Mc.Text, fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("${card.running?.toString() ?: "—"} running · ${card.queued?.toString() ?: "—"} queued",
                                color = Mc.Muted, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(DeskAgents.usageText(card.usedToday, card.dailyCap),
                            color = Mc.Muted, fontSize = 12.5.sp)
                        UsageBar(card.usedToday, card.dailyCap)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Label("Running · ${d.runningTotal ?: d.running.size}")
            Spacer(Modifier.height(6.dp))
            if (d.running.isEmpty()) {
                Text("Nothing running.", color = Mc.Muted, fontSize = 14.sp)
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                d.running.forEach { r ->
                    McCard {
                        Text(r.title.ifBlank { r.agent.ifBlank { r.id.ifBlank { "agent job" } } },
                            color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val sub = listOf(r.agent, r.state, NeedsLogic.relTime(r.startedAt))
                            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        if (sub.isNotBlank()) Text(sub, color = Mc.Muted, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Label("Queue · ${d.queueTotal ?: d.queue.size}")
            Spacer(Modifier.height(6.dp))
            if (d.queue.isEmpty()) {
                Text("Queue is empty.", color = Mc.Muted, fontSize = 14.sp)
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                d.queue.forEachIndexed { i, q ->
                    McCard {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}.", color = Mc.Muted, fontSize = 13.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                            Spacer(Modifier.width(8.dp))
                            Text(q.title.ifBlank { q.agent.ifBlank { q.id.ifBlank { "agent job" } } },
                                color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                        val sub = listOf(q.agent, q.state, NeedsLogic.relTime(q.createdAt))
                            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        if (sub.isNotBlank()) Text(sub, color = Mc.Muted, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Why: ${DeskAgents.whyText(q)}", color = Mc.Warn, fontSize = 12.5.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    confirmKill?.let { on ->
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-kill-switch"), 
            onDismissRequest = { confirmKill = null }, containerColor = Mc.Card,
            title = { Text(if (on) "Turn the kill switch on?" else "Turn the kill switch off?") },
            text = {
                Text(
                    (if (on) "Queued agent work will not run while the kill switch is on. "
                    else "Agents may run queued work again. ") +
                        "Your fingerprint confirms the flip.",
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmKill = null; flipKill(on) }, modifier = Modifier.mcTag("mc-agents-kill-confirm")) {
                    Text(if (on) "Stop agents" else "Allow agents")
                }
            },
            dismissButton = { TextButton(onClick = { confirmKill = null }, modifier = Modifier.mcTag("mc-agents-kill-cancel")) { Text("Cancel") } },
        )
    }
}

/** Usage against the daily cap as a bar; nothing when either number was not reported. */
@Composable
private fun UsageBar(usedToday: Int?, dailyCap: Int?) {
    if (usedToday == null || dailyCap == null || dailyCap <= 0) return
    val fraction = (usedToday.toFloat() / dailyCap.toFloat()).coerceIn(0f, 1f)
    Spacer(Modifier.height(7.dp))
    Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).background(Mc.ButtonDark)) {
        Box(Modifier.fillMaxWidth(fraction).height(7.dp).clip(RoundedCornerShape(4.dp))
            .background(if (fraction >= 0.9f) Mc.Bad else if (fraction >= 0.7f) Mc.Warn else Mc.Accent))
    }
}
