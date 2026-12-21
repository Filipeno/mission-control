package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Plan
import cz.filip.missioncontrol.data.PlanItem
import cz.filip.missioncontrol.data.PlanResult
import cz.filip.missioncontrol.data.PlanSnapshot
import cz.filip.missioncontrol.data.planNextStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun statusLabel(s: String) = when (s) {
    "doing" -> "Doing"; "done" -> "Done"; "blocked" -> "Blocked"; else -> "To do"
}

private fun statusColor(s: String): Color = when (s) {
    "doing" -> Mc.Accent; "done" -> Mc.Good; "blocked" -> Mc.Warn; else -> Mc.Muted
}

/**
 * Plan (Board tab, round 6m): mc-desk projects + plan items grouped by status. Tapping a status
 * chip cycles todo -> doing -> done (blocked -> doing) with the change shown at once and a pending
 * spinner until mc-pi answers; a failure puts the old status back and says why. No badge: Plan is
 * not something waiting on Filip.
 */
@Composable
fun PlanScreen(onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var snap by remember { mutableStateOf<PlanSnapshot?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(false) }
    var project by rememberSaveable { mutableStateOf("") }          // "" = all projects
    var draft by rememberSaveable { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val pending = remember { mutableStateMapOf<String, String>() }  // item id -> what is in flight

    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed, reload) {
        while (resumed) {
            when (val r = Plan.load(ctx)) {
                is PlanResult.Ok -> {
                    // A poll must not undo an instant tap that is still in flight.
                    if (pending.isEmpty() && !creating) snap = r.value
                    error = null
                }
                is PlanResult.Unauthorized -> { onLoggedOut(); return@LaunchedEffect }
                is PlanResult.Invalid -> error = if (r.code == "not_configured")
                    "Plan is not available on this Pi yet (mc-desk relay not configured)." else "Plan: ${r.code} ${r.detail}".trim()
                is PlanResult.Offline -> if (snap == null) error = "mc-pi is not reachable. Plan will load when it is back."
                is PlanResult.Conflict -> error = "Plan changed elsewhere; reloading."
                is PlanResult.Error -> error = "Plan error ${r.status} ${r.code}".trim()
            }
            delay(15_000)
        }
    }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    fun replace(item: PlanItem) {
        val s = snap ?: return
        snap = PlanSnapshot(s.projects, s.items.map { if (it.id == item.id) item else it },
            s.mcOnline, s.cached, s.ageS, s.error)
    }

    fun fail(what: String, r: PlanResult<*>) {
        when (r) {
            is PlanResult.Unauthorized -> onLoggedOut()
            is PlanResult.Conflict -> { toast("$what changed elsewhere; reloading the plan."); reload++ }
            is PlanResult.Offline -> toast("$what was not saved: mc-desk is offline.")
            is PlanResult.Invalid -> { toast("$what was not saved: ${r.code} ${r.detail}".trim()); reload++ }
            is PlanResult.Error -> toast("$what was not saved: error ${r.status} ${r.code}".trim())
            is PlanResult.Ok -> {}
        }
    }

    fun cycle(item: PlanItem) {
        if (pending.containsKey(item.id) || item.id.startsWith("temp-")) return
        val next = planNextStatus(item.status)
        pending[item.id] = "Saving…"
        replace(item.withStatus(next))                              // instant: the chip moves now
        scope.launch {
            when (val r = Plan.update(ctx, item, status = next)) {
                is PlanResult.Ok -> r.value?.let(::replace) ?: reload++
                else -> { replace(item); fail(item.title, r) }      // put the old status back
            }
            pending.remove(item.id)
        }
    }

    fun delete(item: PlanItem) {
        if (pending.containsKey(item.id)) return
        val s = snap ?: return
        pending[item.id] = "Deleting…"
        snap = PlanSnapshot(s.projects, s.items.filter { it.id != item.id }, s.mcOnline, s.cached, s.ageS, s.error)
        scope.launch {
            when (val r = Plan.delete(ctx, item)) {
                is PlanResult.Ok -> {}
                else -> { reload++; fail(item.title, r) }
            }
            pending.remove(item.id)
        }
    }

    fun create() {
        val title = draft.trim()
        if (title.isEmpty() || creating) return
        creating = true
        val temp = PlanItem("temp-${System.nanoTime()}", title, "todo", project, "", "", "", "", "", 0)
        snap?.let { s -> snap = PlanSnapshot(s.projects, s.items + temp, s.mcOnline, s.cached, s.ageS, s.error) }
        draft = ""
        scope.launch {
            when (val r = Plan.create(ctx, title, projectId = project)) {
                is PlanResult.Ok -> reload++                         // the real row replaces the temp one
                else -> { fail(title, r); draft = title; reload++ }
            }
            creating = false
        }
    }

    Column(modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) { Header("Plan") }
            TextButton(onClick = { reload++ }, modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-plan-refresh")) {
                Text("Refresh", color = Mc.Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            IconButton(onClick = onSettings, modifier = Modifier.mcTag("mc-plan-settings").padding(bottom = 2.dp)) {
                Icon(Icons.Filled.Settings, "Settings", tint = Mc.Muted)
            }
        }
        error?.let { msg ->
            McCard {
                Text(msg, color = Mc.Warn, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { error = null; reload++ }, modifier = Modifier.mcTag("mc-plan-retry")) { Text("Retry", color = Mc.Accent) }
            }
        }
        val s = snap
        if (s == null) {
            if (error == null) SkeletonCards()
            return@Column
        }
        if (!s.mcOnline) McCard {
            Text("mc-desk offline" + (s.ageS?.let { ", showing the plan from ${NeedsLogic.ageMinutes(it)} ago" } ?: ""),
                color = Mc.Warn, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        if (s.projects.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlanChip("All projects", project.isEmpty()) { project = "" }
                s.projects.forEach { p -> PlanChip(p.title.ifBlank { p.id }, project == p.id) { project = p.id } }
            }
        }
        McCard {
            Label("New item" + if (project.isNotEmpty()) " · " + (s.projects.firstOrNull { it.id == project }?.title ?: "") else "")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                OutlinedTextField(value = draft, onValueChange = { draft = it.take(300) },
                    placeholder = { Text("What needs doing?") }, singleLine = true,
                    modifier = Modifier.weight(1f).mcTag("mc-plan-add"))
                Spacer(Modifier.width(8.dp))
                Button(onClick = { create() }, enabled = draft.isNotBlank() && !creating,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = Modifier.heightIn(min = 52.dp).mcTag("mc-plan-create")) {
                    if (creating) CircularProgressIndicator(color = Mc.OnAccent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Add", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        val shown = s.items.filter { project.isEmpty() || it.projectId == project }
        if (shown.isEmpty()) McCard {
            Label("Nothing planned")
            Text(if (project.isEmpty()) "Add the first item above, or let a chat create one."
                 else "No items in this project yet.", color = Mc.Muted, fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp))
        }
        for (status in listOf("doing", "todo", "blocked", "done")) {
            val group = shown.filter { it.status == status }
            if (group.isEmpty()) continue
            Label("${statusLabel(status)} · ${group.size}", statusColor(status))
            group.forEach { item ->
                val busy = pending[item.id]
                McCard(modifier = Modifier.alpha(if (busy != null) 0.75f else 1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, color = if (status == "done") Mc.Muted else Mc.Text, fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        // The status chip is the tap target: it cycles, and spins while saving.
                        Row(verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark)
                                .mcTag(keyedTag("mc-plan-cycle", item.id)).clickable(enabled = busy == null && !item.id.startsWith("temp-")) { cycle(item) }
                                .heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 8.dp)) {
                            if (busy != null) {
                                CircularProgressIndicator(color = statusColor(status),
                                    modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(busy ?: statusLabel(status), color = statusColor(status), fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                    val projectName = s.projects.firstOrNull { it.id == item.projectId }?.title
                    val meta = listOfNotNull(
                        projectName?.takeIf { it.isNotBlank() },
                        item.goal.takeIf { it.isNotBlank() }?.let { "Goal: $it" },
                        item.chatId.takeIf { it.isNotBlank() }?.let { "Chat $it" },
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, color = Mc.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.notes.isNotBlank()) Text(item.notes, color = Mc.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 4.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (busy == null && !item.id.startsWith("temp-")) Row {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { delete(item) }, modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-plan-delete")) {
                            Text("Delete", color = Mc.Muted, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanChip(text: String, selected: Boolean, onClick: () -> Unit) =
    Text(text, color = if (selected) Mc.Text else Mc.Muted, fontSize = 14.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) Mc.ButtonDark else Mc.Card)
            .mcTag(keyedTag("mc-plan-chip", text)).clickable { onClick() }.heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 12.dp))
