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
import cz.filip.missioncontrol.data.DeskOffload
import cz.filip.missioncontrol.data.DeskOffloadExecution
import cz.filip.missioncontrol.data.DeskOffloadHost
import cz.filip.missioncontrol.data.DeskOffloadState
import cz.filip.missioncontrol.data.DeskResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Offload on the phone (More > Offload, hosts card variant A): where work runs.
 * PC/laptop online, RAM free/total with a used bar, chats working/idle, the
 * profile segmented control (Seamless | Full performance — local model | Gaming) and RAM freed
 * since the profile started. Tapping another profile first asks mc-desk for a
 * dry-run (nothing changes), shows the preview steps in a dialog, and only the
 * confirm tap sends execute=true (tier 0, no fingerprint - the preview+confirm
 * is the gate). Seamless is invisible: it applies at once with a toast, no
 * dialog. Polls while open; a failed refresh keeps the last good card
 * under an honest error line instead of blanking it.
 */

@Composable
fun OffloadScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<DeskOffloadState?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    // Preview/confirm dialog state: one profile at a time, dry-run first.
    var dialogProfile by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<DeskOffloadExecution?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var executing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DeskOffloadExecution?>(null) }
    var dialogError by remember { mutableStateOf<String?>(null) }

    suspend fun refresh(manual: Boolean = false) {
        if (manual) refreshing = true
        try {
            when (val r = Desk.fetchOffload(ctx)) {
                is DeskResult.Ok -> { data = r.value; error = null }
                is DeskResult.NotConfigured ->
                    error = "Offload relay is not set up on the Pi yet (mc-pi needs the desk relay)."
                is DeskResult.Unauthorized -> onLoggedOut()
                is DeskResult.Offline -> error = r.message
                is DeskResult.Cancelled -> error = r.reason
                is DeskResult.Error -> error = when {
                    r.status == 404 -> "This Pi does not offer Offload yet — update mc-pi and mc-desk."
                    r.detail.isNotBlank() -> r.detail
                    else -> "Offload unavailable: ${r.code} (${r.status})"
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

    fun closeDialog() {
        if (executing) return
        dialogProfile = null; preview = null; result = null; dialogError = null
    }

    fun startPreview(profile: String) {
        val act = ctx as? FragmentActivity
        if (act == null) { Toast.makeText(ctx, "Reopen the app and try again.", Toast.LENGTH_SHORT).show(); return }
        // Instant feedback: the dialog opens in its loading state before any network.
        dialogProfile = profile; preview = null; result = null; dialogError = null
        previewLoading = true
        scope.launch {
            try {
                when (val r = Desk.applyOffload(act, profile, execute = false)) {
                    is DeskResult.Ok -> preview = r.value
                    is DeskResult.NotConfigured -> dialogError = "Offload relay is not set up on the Pi yet."
                    is DeskResult.Unauthorized -> { closeDialog(); onLoggedOut() }
                    is DeskResult.Offline -> dialogError = r.message
                    is DeskResult.Cancelled -> dialogError = r.reason
                    is DeskResult.Error -> dialogError =
                        r.detail.ifBlank { "Preview failed: ${r.code} (${r.status})" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dialogError = "Preview failed: ${e.message}"
            } finally {
                previewLoading = false
            }
        }
    }

    fun execute(profile: String) {
        val act = ctx as? FragmentActivity ?: return
        if (executing) return
        executing = true   // pending state in the dialog until mc-desk answers
        dialogError = null
        scope.launch {
            try {
                when (val r = Desk.applyOffload(act, profile, execute = true)) {
                    is DeskResult.Ok -> {
                        result = r.value
                        if (!r.value.failed) {
                            Toast.makeText(ctx, "${DeskOffload.profileLabel(profile)} applied",
                                Toast.LENGTH_SHORT).show()
                        }
                        refresh()
                    }
                    is DeskResult.NotConfigured -> dialogError = "Offload relay is not set up on the Pi yet."
                    is DeskResult.Unauthorized -> { executing = false; closeDialog(); onLoggedOut() }
                    is DeskResult.Offline -> {
                        dialogError = "${r.message} The profile may still have applied — check the card."
                        refresh()
                    }
                    is DeskResult.Cancelled -> dialogError = r.reason
                    is DeskResult.Error -> dialogError =
                        r.detail.ifBlank { "Not applied: ${r.code} (${r.status})" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dialogError = "Not applied: ${e.message}"
            } finally {
                executing = false
            }
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Offload", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                val d = data
                Text(
                    when {
                        d == null -> "where work runs · loading…"
                        else -> "where work runs · ${DeskOffload.profileLabel(d.profile)}" +
                            if (d.offloadMode.isNotBlank()) " · mode ${d.offloadMode}" else ""
                    },
                    color = Mc.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Button(onClick = { scope.launch { refresh(manual = true) } }, enabled = !refreshing,
                modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-offload-refresh")) {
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
            if (data != null) Text("Showing the last card mc-pi sent.", color = Mc.Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(12.dp))

        val d = data
        if (d == null) {
            if (error == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(9.dp))
                    Text("Loading hosts…", color = Mc.Muted, fontSize = 14.sp)
                }
            }
        } else {
            // Hosts card (variant A): decided host, profile segmented, per-host cards.
            McCard {
                Text(
                    "New chats go to: ${hostLabel(d.decidedHost)}",
                    color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                )
                if (d.decidedReason.isNotBlank()) {
                    Text(d.decidedReason, color = Mc.Muted, fontSize = 12.5.sp)
                }
                Spacer(Modifier.height(10.dp))
                SegmentBar(
                    DeskOffload.PROFILES.map { DeskOffload.profileLabel(it) },
                    DeskOffload.PROFILES.indexOf(d.profile).coerceAtLeast(0),
                    onSelect = { i ->
                        val p = DeskOffload.PROFILES[i]
                        if (dialogProfile == null && !executing) {
                            if (p == "seamless" && p != d.profile) execute(p)
                            else if (p != "seamless") startPreview(p)
                        }
                    },
                )
                Text(
                    "Seamless: chats + heavy work (emulator/Maestro, bots, routines) on laptop, you notice nothing (applies at once). " +
                        "Full performance/Gaming preview first — nothing changes until you confirm. Local mode (offload pc) keeps everything on the PC.",
                    color = Mc.Muted, fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            Spacer(Modifier.height(12.dp))
            val hosts = d.hosts.sortedWith(compareBy({ hostRank(it.name) }, { it.name }))
            if (hosts.isEmpty()) {
                Text("mc-pi reported no hosts.", color = Mc.Muted, fontSize = 14.sp)
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                hosts.forEach { h -> HostCard(h) }
            }

            val freed = DeskOffload.freedText(d)
            if (freed.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(freed, color = Mc.Good, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }

            if (d.services.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Label("Services")
                Spacer(Modifier.height(6.dp))
                McCard {
                    val essential = d.services.filter { it.tier == "essential" }.map { it.name }
                    val pausable = d.services.filter { it.tier == "pausable" }.map { it.name }
                    if (essential.isNotEmpty()) {
                        Text("Keeps: ${essential.joinToString(", ")}", color = Mc.Text, fontSize = 12.5.sp)
                    }
                    if (pausable.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text("Heavy work runs on laptop in Seamless/Full performance/Gaming (queues if laptop away in Full/Gaming; PC only in local mode or logged fallback): ${pausable.joinToString(", ")}",
                            color = Mc.Muted, fontSize = 12.5.sp)
                    }
                    if (d.runningWhere.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        d.runningWhere.entries.sortedBy { it.key }.forEach { (name, where) ->
                            Text("$name → $where", color = Mc.Muted, fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    dialogProfile?.let { profile ->
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-offload"), 
            onDismissRequest = { closeDialog() }, containerColor = Mc.Card,
            title = {
                Text(when {
                    result != null && result!!.failed -> "${DeskOffload.profileLabel(profile)} failed — rolled back"
                    result != null -> "${DeskOffload.profileLabel(profile)} applied"
                    else -> "Switch to ${DeskOffload.profileLabel(profile)}?"
                })
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when {
                        previewLoading -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(9.dp))
                            Text("Previewing (dry-run) — nothing changes yet…", color = Mc.Muted, fontSize = 13.5.sp)
                        }
                        executing -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(9.dp))
                            Text("Applying ${DeskOffload.profileLabel(profile)} — moving chats / pausing " +
                                "services can take a while…", color = Mc.Muted, fontSize = 13.5.sp)
                        }
                        result != null -> ExecutionText(result!!)
                        preview != null -> {
                            Text(DeskOffload.profileBlurb(profile), color = Mc.Text, fontSize = 13.5.sp)
                            Spacer(Modifier.height(8.dp))
                            if (preview!!.steps.isEmpty()) {
                                Text("Dry-run: no steps — already there, or nothing to move/pause.",
                                    color = Mc.Muted, fontSize = 13.sp)
                            } else preview!!.steps.forEach { s ->
                                Text("• ${s.detail.ifBlank { s.action }}", color = Mc.Muted, fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 2.dp))
                            }
                            if (preview!!.skipped.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Text("Could not complete: ${preview!!.skipped.joinToString("; ")}",
                                    color = Mc.Warn, fontSize = 12.5.sp)
                            }
                            preview!!.notes.forEach { n ->
                                Text(n, color = Mc.Muted, fontSize = 12.5.sp,
                                    modifier = Modifier.padding(vertical = 2.dp))
                            }
                            val est = DeskOffload.executionRamText(preview!!)
                            if (est.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(est, color = Mc.Good, fontSize = 12.5.sp)
                            }
                            if (preview!!.error.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(preview!!.error, color = Mc.Bad, fontSize = 13.sp)
                            }
                        }
                    }
                    dialogError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = Mc.Bad, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                when {
                    result != null -> TextButton(onClick = { closeDialog() }, modifier = Modifier.mcTag("mc-offload-done")) { Text("Done") }
                    preview != null && !executing -> TextButton(onClick = { execute(profile) }, modifier = Modifier.mcTag("mc-offload-apply")) {
                        Text("Apply ${DeskOffload.profileLabel(profile)}")
                    }
                    executing -> TextButton(onClick = {}, enabled = false, modifier = Modifier.mcTag("mc-offload-applying")) { Text("Applying…") }
                    dialogError != null && !previewLoading ->
                        TextButton(onClick = { startPreview(profile) }, modifier = Modifier.mcTag("mc-offload-retry-preview")) { Text("Retry preview") }
                }
            },
            dismissButton = {
                if (result == null) {
                    TextButton(onClick = { closeDialog() }, enabled = !executing, modifier = Modifier.mcTag("mc-offload-cancel")) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun ExecutionText(e: DeskOffloadExecution) {
    val phaseText = when (e.phase) {
        "done" -> "Done."
        "partial" -> "Partly done — a real blocker remains (below)."
        "failed_rolled_back" -> "Failed and rolled back — nothing was left half-applied."
        "rollback_incomplete" -> "Failed and rollback was incomplete — check mc-desk."
        else -> "Phase: ${e.phase}"
    }
    Text(phaseText, color = if (e.failed) Mc.Bad else Mc.Text, fontSize = 13.5.sp,
        fontWeight = FontWeight.Medium)
    val facts = mutableListOf<String>()
    if (e.movedCount > 0) facts += "moved to laptop: " +
        e.movedByAgent.entries.joinToString(", ") { "${it.value} ${it.key}" }
            .ifBlank { "${e.movedCount} chat(s)" }
    if (e.hibernatedCount > 0) facts += "hibernated ${e.hibernatedCount} idle codex/gemini on PC (0 RAM, sends queue)"
    if (e.queuedCount > 0) facts += "queued ${e.queuedCount} local chat(s)"
    if (e.pausedServices.isNotEmpty()) facts += "paused ${e.pausedServices.joinToString(", ")}"
    if (e.stoppedLocalModel.isNotBlank()) facts += "stopped local model ${e.stoppedLocalModel}"
    if (facts.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text(facts.joinToString(" · "), color = Mc.Muted, fontSize = 13.sp)
    }
    val ram = DeskOffload.executionRamText(e)
    if (ram.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        Text(ram, color = Mc.Good, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    if (e.steps.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        e.steps.forEach { s ->
            Text("• [${s.status}] ${s.detail.ifBlank { s.action }}",
                color = if (s.status == "failed" || s.status == "rollback_failed") Mc.Bad else Mc.Muted,
                fontSize = 12.5.sp, modifier = Modifier.padding(vertical = 2.dp))
        }
    }
    if (e.notes.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        e.notes.forEach { n ->
            Text(n, color = Mc.Muted, fontSize = 12.5.sp, modifier = Modifier.padding(vertical = 2.dp))
        }
    }
    if (e.topRam.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text("Still on PC, not managed by MC (close yourself for the RAM): " +
            e.topRam.joinToString(" · ") { "${it.first} ${it.second} MB" },
            color = Mc.Text, fontSize = 12.5.sp)
    }
    if (e.skipped.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text("Could not complete: ${e.skipped.joinToString("; ")}", color = Mc.Warn, fontSize = 12.5.sp)
    }
    if (e.error.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        Text(e.error, color = Mc.Bad, fontSize = 13.sp)
    }
}

@Composable
private fun HostCard(h: DeskOffloadHost) {
    McCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(hostLabel(h.name), color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (h.online) Mc.Good else Mc.Bad))
            Spacer(Modifier.width(5.dp))
            Text(if (h.online) "online" else "offline",
                color = if (h.online) Mc.Good else Mc.Bad, fontSize = 12.5.sp)
            if (h.aiMode) {
                Spacer(Modifier.width(8.dp))
                Text("AI mode on", color = Mc.Warn, fontSize = 12.5.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(DeskOffload.ramText(h), color = Mc.Muted, fontSize = 12.5.sp)
        DeskOffload.ramUsedFraction(h)?.let { fraction ->
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).background(Mc.ButtonDark)) {
                Box(Modifier.fillMaxWidth(fraction).height(7.dp).clip(RoundedCornerShape(4.dp))
                    .background(if (fraction >= 0.9f) Mc.Bad else if (fraction >= 0.7f) Mc.Warn else Mc.Accent))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(DeskOffload.chatsText(h), color = Mc.Text, fontSize = 13.sp)
        if (h.error.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(h.error, color = Mc.Bad, fontSize = 12.5.sp)
        }
    }
}

private fun hostLabel(name: String): String = when (name) {
    "pc" -> "PC"
    "laptop" -> "Laptop"
    "" -> "—"
    else -> name.replaceFirstChar { it.uppercase() }
}

private fun hostRank(name: String): Int = when (name) {
    "pc" -> 0
    "laptop" -> 1
    else -> 2
}
