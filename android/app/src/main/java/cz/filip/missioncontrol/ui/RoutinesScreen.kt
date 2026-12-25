package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.DeskRoutine
import cz.filip.missioncontrol.data.DeskRoutineRequest
import cz.filip.missioncontrol.data.DeskRoutineRun
import cz.filip.missioncontrol.data.DeskRoutines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Routines (More tab segment): scheduled script/AI steps on mc-desk, through the mc-pi relay.
 * List with enable toggle, run now, dry-run, last/next/status, expandable run history, template
 * instantiate and a simple create form (name + schedule preset + script command OR AI prompt).
 * Every action shows instant pending feedback (spinner + target state) until mc-pi confirms.
 * All mutations are tier 0 (no fingerprint). Strings are CS+EN by device locale (the rest of the
 * app is EN-only today; this screen carries both so Czech phones read Czech).
 */
private class Rt(private val cs: Boolean) {
    fun t(en: String, csText: String) = if (cs) csText else en
    val title get() = t("Routines", "Rutiny")
    val refresh get() = t("Refresh", "Obnovit")
    val refreshing get() = t("Refreshing…", "Obnovuji…")
    val loading get() = t("Loading routines…", "Načítám rutiny…")
    val empty get() = t("No routines yet. Add one from a template or create your own below.",
        "Zatím žádné rutiny. Přidej jednu ze šablony, nebo si níže vytvoř vlastní.")
    val notConfigured get() = t("The desk relay is not configured on mc-pi, so routines are unavailable.",
        "Relay na mc-pi není nastavený, rutiny nejsou dostupné.")
    val runNow get() = t("Run now", "Spustit")
    val running get() = t("Starting…", "Spouštím…")
    val dryRun get() = t("Dry-run", "Zkušební běh")
    val history get() = t("History", "Historie")
    val hideHistory get() = t("Hide history", "Skrýt historii")
    val loadingRuns get() = t("Loading runs…", "Načítám běhy…")
    val noRuns get() = t("No runs yet.", "Zatím žádné běhy.")
    val last get() = t("Last", "Poslední")
    val next get() = t("Next", "Další")
    val never get() = t("never", "nikdy")
    val enabled get() = t("Enabled", "Zapnutá")
    val disabled get() = t("Disabled", "Vypnutá")
    val enabling get() = t("Enabling…", "Zapínám…")
    val disabling get() = t("Disabling…", "Vypínám…")
    val templates get() = t("Templates", "Šablony")
    val templatesHint get() = t("Templates start disabled; enable the routine when you are ready.",
        "Šablony začínají vypnuté; rutinu zapni, až budeš chtít.")
    val add get() = t("Add", "Přidat")
    val adding get() = t("Adding…", "Přidávám…")
    val create get() = t("New routine", "Nová rutina")
    val name get() = t("Name", "Název")
    val schedule get() = t("Schedule (cron)", "Rozvrh (cron)")
    val scriptCmd get() = t("Script command", "Příkaz skriptu")
    val aiPrompt get() = t("AI prompt", "AI prompt")
    val orHint get() = t("Fill in exactly one: a script command or an AI prompt.",
        "Vyplň právě jedno: příkaz skriptu, nebo AI prompt.")
    val createBtn get() = t("Create routine", "Vytvořit rutinu")
    val creating get() = t("Creating…", "Vytvářím…")
    val delete get() = t("Delete", "Smazat")
    val deleting get() = t("Deleting…", "Mažu…")
    val cancel get() = t("Cancel", "Zrušit")
    fun deleteAsk(name: String) = t("Delete routine “$name”?", "Smazat rutinu „$name“?")
    fun started(name: String, dry: Boolean) =
        if (dry) t("Dry-run started: $name", "Zkušební běh spuštěn: $name")
        else t("Run started: $name", "Běh spuštěn: $name")
    fun added(name: String) = t("Added (disabled): $name", "Přidáno (vypnuté): $name")
    fun created(name: String) = t("Created: $name", "Vytvořeno: $name")
    fun presetLabel(key: String): String = when (key) {
        "daily-7" -> t("Daily 7:00", "Denně 7:00")
        "weekdays-7" -> t("Weekdays 7:00", "Všední dny 7:00")
        "daily-22" -> t("Daily 22:00", "Denně 22:00")
        "hourly" -> t("Hourly", "Každou hodinu")
        "weekly-mon-7" -> t("Mon 7:00", "Po 7:00")
        else -> key
    }
    fun problem(code: String): String = when (code) {
        "name" -> t("Give the routine a name.", "Dej rutině název.")
        "schedule" -> t("Pick or type a schedule.", "Vyber nebo napiš rozvrh.")
        else -> orHint
    }
}

/** RFC3339 -> "18.12. 07:00" (date+time as sent; no timezone maths invented here), "" stays "". */
// Daemon stamps are UTC RFC3339; show Prague-local wall time.
private fun stampText(s: String): String {
    if (s.length < 16) return s
    return try {
        val z = java.time.OffsetDateTime.parse(s)
            .atZoneSameInstant(java.time.ZoneId.systemDefault())
        "${z.dayOfMonth}.${z.monthValue}. " +
            "%02d:%02d".format(java.util.Locale.ROOT, z.hour, z.minute)
    } catch (e: Exception) {
        val d = s.substring(8, 10).trimStart('0').ifBlank { "0" }
        val m = s.substring(5, 7).trimStart('0').ifBlank { "0" }
        "$d.$m. ${s.substring(11, 16)}"
    }
}

@Composable
fun RoutinesScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rt = remember { Rt(Locale.getDefault().language == "cs") }
    var routines by remember { mutableStateOf<List<DeskRoutine>?>(null) }
    var templates by remember { mutableStateOf<List<DeskRoutine>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var notConfigured by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    // Instant pending feedback: "<routineId>|<action>" (or "template|<id>", "create") while in flight.
    val pending = remember { mutableStateMapOf<String, Boolean>() }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val runs = remember { mutableStateMapOf<String, List<DeskRoutineRun>>() }
    val runsError = remember { mutableStateMapOf<String, String>() }
    var confirmDelete by remember { mutableStateOf<DeskRoutine?>(null) }
    var resumed by remember { mutableStateOf(false) }

    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    suspend fun load() {
        when (val r = Desk.fetchRoutines(ctx)) {
            is DeskResult.Ok -> { routines = r.value; error = null; notConfigured = false }
            is DeskResult.NotConfigured -> notConfigured = true
            is DeskResult.Unauthorized -> onLoggedOut()
            is DeskResult.Offline -> error = r.message
            is DeskResult.Cancelled -> error = r.reason
            is DeskResult.Error -> error = r.detail.ifBlank { "${r.code} (${r.status})" }
        }
        when (val r = Desk.fetchRoutineTemplates(ctx)) {
            is DeskResult.Ok -> templates = r.value
            is DeskResult.Unauthorized -> onLoggedOut()
            else -> Unit   // templates are optional chrome; the routine list above carries the error
        }
    }

    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) { if (resumed) load() }

    fun refresh() {
        if (refreshing) return
        refreshing = true   // instant feedback on the tap itself
        scope.launch { try { load() } finally { refreshing = false } }
    }

    /** Run one mutation with its pending key set before the request and cleared after, always. */
    fun act(key: String, block: suspend (FragmentActivity) -> Unit) {
        if (pending[key] == true) return
        val act = ctx as? FragmentActivity
        if (act == null) { error = "No activity."; return }
        pending[key] = true
        scope.launch {
            try {
                block(act)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message
            } finally {
                pending.remove(key)
            }
        }
    }

    // suspend + suspend ok: callers run inside act{} and ok reloads (load() is suspend).
    suspend fun <T> handle(r: DeskResult<T>, ok: suspend (T) -> Unit) {
        when (r) {
            is DeskResult.Ok -> { error = null; ok(r.value) }
            is DeskResult.NotConfigured -> notConfigured = true
            is DeskResult.Unauthorized -> onLoggedOut()
            is DeskResult.Offline -> { error = r.message; refresh() }  // may have landed: show real state
            is DeskResult.Cancelled -> error = r.reason
            is DeskResult.Error -> { error = r.detail.ifBlank { "${r.code} (${r.status})" }; refresh() }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(rt.title, color = Mc.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            PendingPill(label = if (refreshing) rt.refreshing else rt.refresh, busy = refreshing,
                enabled = !refreshing) { refresh() }
        }
        error?.let { Text(it, color = Mc.Bad, fontSize = 13.sp) }
        when {
            notConfigured -> Text(rt.notConfigured, color = Mc.Muted, fontSize = 14.sp)
            routines == null -> if (error == null) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(rt.loading, color = Mc.Muted, fontSize = 14.sp)
            }
            routines!!.isEmpty() -> Text(rt.empty, color = Mc.Muted, fontSize = 14.sp)
            else -> routines!!.forEach { r ->
                RoutineCard(
                    r = r, rt = rt,
                    pending = pending,
                    expanded = expanded[r.id] == true,
                    runs = runs[r.id], runsError = runsError[r.id],
                    onToggle = { want ->
                        // Optimistic target state at once; mc-pi's echo (or a refresh) settles it.
                        routines = routines?.map { if (it.id == r.id) it.withEnabled(want) else it }
                        act("${r.id}|toggle") { a ->
                            handle(Desk.setRoutineEnabled(a, r.id, want)) { confirmed ->
                                routines = routines?.map { if (it.id == r.id) confirmed else it }
                            }
                        }
                    },
                    onRun = { dry ->
                        act("${r.id}|${if (dry) "dry-run" else "run"}") { a ->
                            handle(Desk.runRoutine(a, r.id, dry)) {
                                toast(rt.started(r.name.ifBlank { r.id }, dry)); load()
                            }
                        }
                    },
                    onHistory = {
                        val open = expanded[r.id] != true
                        expanded[r.id] = open
                        if (open && runs[r.id] == null) {
                            act("${r.id}|runs") {
                                when (val res = Desk.fetchRoutineRuns(ctx, r.id)) {
                                    is DeskResult.Ok -> { runs[r.id] = res.value; runsError.remove(r.id) }
                                    is DeskResult.Unauthorized -> onLoggedOut()
                                    is DeskResult.Offline -> runsError[r.id] = res.message
                                    is DeskResult.Error -> runsError[r.id] =
                                        res.detail.ifBlank { "${res.code} (${res.status})" }
                                    else -> runsError[r.id] = rt.noRuns
                                }
                            }
                        }
                    },
                    onDelete = { confirmDelete = r },
                )
            }
        }

        if (templates.isNotEmpty() && !notConfigured) {
            Label(rt.templates)
            Text(rt.templatesHint, color = Mc.Muted, fontSize = 13.sp)
            templates.forEach { t ->
                McCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.name.ifBlank { t.id }, color = Mc.Text, fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (t.description.isNotBlank())
                                Text(t.description, color = Mc.Muted, fontSize = 13.sp, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                            Text("${t.schedule} ${t.timezone}".trim(), color = Mc.Muted, fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(8.dp))
                        val busy = pending["template|${t.id}"] == true
                        PendingPill(label = if (busy) rt.adding else rt.add, busy = busy, enabled = !busy) {
                            act("template|${t.id}") { a ->
                                handle(Desk.routineFromTemplate(a, t.id)) { created ->
                                    toast(rt.added(created.name.ifBlank { created.id }) +
                                        if (created.warnings.isEmpty()) "" else " — " + created.warnings.joinToString("; ")); load()
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!notConfigured) CreateRoutineForm(rt, busy = pending["create"] == true) { req ->
            act("create") { a ->
                handle(Desk.createRoutine(a, req)) { created ->
                    toast(rt.created(created.name.ifBlank { created.id }) +
                        if (created.warnings.isEmpty()) "" else " — " + created.warnings.joinToString("; ")); load()
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    confirmDelete?.let { r ->
        val busy = pending["${r.id}|delete"] == true
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-delete-routine"), 
            onDismissRequest = { if (!busy) confirmDelete = null },
            title = { Text(rt.deleteAsk(r.name.ifBlank { r.id })) },
            confirmButton = {
                TextButton(enabled = !busy, modifier = Modifier.mcTag("mc-routine-delete-confirm"), onClick = {
                    act("${r.id}|delete") { a ->
                        handle(Desk.deleteRoutine(a, r.id)) {
                            routines = routines?.filter { it.id != r.id }
                            confirmDelete = null
                        }
                    }
                }) { Text(if (busy) rt.deleting else rt.delete, color = Mc.Bad) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { confirmDelete = null }, modifier = Modifier.mcTag("mc-routine-delete-cancel")) { Text(rt.cancel) }
            },
        )
    }
}

@Composable
private fun RoutineCard(
    r: DeskRoutine, rt: Rt, pending: Map<String, Boolean>, expanded: Boolean,
    runs: List<DeskRoutineRun>?, runsError: String?,
    onToggle: (Boolean) -> Unit, onRun: (Boolean) -> Unit, onHistory: () -> Unit, onDelete: () -> Unit,
) {
    val toggling = pending["${r.id}|toggle"] == true
    McCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.name.ifBlank { r.id }, color = Mc.Text, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.schedule} ${r.timezone}".trim(), color = Mc.Muted, fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (toggling) {
                CircularProgressIndicator(Modifier.size(14.dp), color = Mc.Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                when {
                    toggling && r.enabled -> rt.enabling
                    toggling -> rt.disabling
                    r.enabled -> rt.enabled
                    else -> rt.disabled
                },
                color = if (r.enabled) Mc.Good else Mc.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(6.dp))
            Switch(checked = r.enabled, enabled = !toggling, onCheckedChange = onToggle, modifier = Modifier.mcTag(keyedTag("mc-routine-toggle", r.id)))
        }
        r.warnings.forEach { w ->
            Text(w, color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
        r.steps.forEach { s ->
            Text(s.label(), color = Mc.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
        val statusColor = when {
            r.failed() -> Mc.Bad
            r.lastStatus.isBlank() -> Mc.Muted
            else -> Mc.Good
        }
        Text(
            "${rt.last}: ${if (r.lastRun.isBlank()) rt.never else stampText(r.lastRun)}" +
                (if (r.lastStatus.isNotBlank()) " · ${r.lastStatus}" else "") +
                "   ${rt.next}: ${if (r.nextRun.isBlank()) "—" else stampText(r.nextRun)}",
            color = statusColor, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val runBusy = pending["${r.id}|run"] == true
            val dryBusy = pending["${r.id}|dry-run"] == true
            PendingPill(label = if (runBusy) rt.running else rt.runNow, busy = runBusy,
                enabled = !runBusy && !dryBusy, accent = true) { onRun(false) }
            PendingPill(label = if (dryBusy) rt.running else rt.dryRun, busy = dryBusy,
                enabled = !runBusy && !dryBusy) { onRun(true) }
            PendingPill(label = if (expanded) rt.hideHistory else rt.history, busy = false, enabled = true) { onHistory() }
            Spacer(Modifier.weight(1f))
            PendingPill(label = rt.delete, busy = false, enabled = true, danger = true) { onDelete() }
        }
        if (expanded) {
            when {
                pending["${r.id}|runs"] == true -> Row(
                    Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(rt.loadingRuns, color = Mc.Muted, fontSize = 13.sp)
                }
                runsError != null -> Text(runsError, color = Mc.Bad, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp))
                runs.isNullOrEmpty() -> Text(rt.noRuns, color = Mc.Muted, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp))
                else -> runs.forEach { run ->
                    Column(Modifier.padding(top = 10.dp)) {
                        Text(
                            "${stampText(run.started)} · ${run.status}" +
                                if (run.finished.isNotBlank()) " → ${stampText(run.finished)}" else "",
                            color = if (run.status.lowercase() in DeskRoutines.FAILED) Mc.Bad else Mc.Text,
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        )
                        if (run.summary.isNotBlank())
                            Text(run.summary, color = Mc.Muted, fontSize = 13.sp, maxLines = 4,
                                overflow = TextOverflow.Ellipsis)
                        run.steps.forEach { st ->
                            Text(
                                "· ${st.name.ifBlank { st.status }} ${st.status}" +
                                    if (st.summary.isNotBlank()) " — ${st.summary}" else "" +
                                    if (st.error.isNotBlank()) " — ${st.error}" else "",
                                color = Mc.Muted, fontSize = 12.sp, maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CreateRoutineForm(rt: Rt, busy: Boolean, onCreate: (DeskRoutineRequest) -> Unit) {
    var name by remember { mutableStateOf("") }
    var schedule by remember { mutableStateOf(DeskRoutines.PRESETS.first().second) }
    var command by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }

    Label(rt.create)
    McCard {
        FieldLabel(rt.name)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().mcTag("mc-routine-name"), singleLine = true, enabled = !busy)
        FieldLabel(rt.schedule)
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            DeskRoutines.PRESETS.forEach { (key, cron) ->
                val selected = schedule == cron
                Text(
                    rt.presetLabel(key),
                    color = if (selected) Mc.OnAccent else Mc.Text, fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (selected) Mc.Accent else Mc.ButtonDark)
                        .mcTag(keyedTag("mc-routine-preset", key)).clickable(enabled = !busy) { schedule = cron }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }
        OutlinedTextField(schedule, { schedule = it }, Modifier.fillMaxWidth().padding(top = 8.dp).mcTag("mc-routine-schedule"),
            singleLine = true, enabled = !busy)
        FieldLabel(rt.scriptCmd)
        OutlinedTextField(command, { command = it }, Modifier.fillMaxWidth().mcTag("mc-routine-command"), enabled = !busy,
            placeholder = { Text("powershell -File D:\\projekty\\check.ps1", fontSize = 13.sp) })
        FieldLabel(rt.aiPrompt)
        OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth().mcTag("mc-routine-prompt"), enabled = !busy)
        Text(rt.orHint, color = Mc.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        problem?.let { Text(it, color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        Row(Modifier.padding(top = 12.dp)) {
            PendingPill(label = if (busy) rt.creating else rt.createBtn, busy = busy, enabled = !busy,
                accent = true) {
                val req = DeskRoutineRequest(name, schedule, java.util.TimeZone.getDefault().id,
                    command, prompt, enabled = true).normalized()
                val p = DeskRoutines.validate(req)
                if (p != null) problem = rt.problem(p) else { problem = null; onCreate(req) }
            }
        }
    }
}

/** A pill button with instant pending feedback: spinner + pending label the moment it is tapped. */
@Composable
private fun PendingPill(
    label: String, busy: Boolean, enabled: Boolean,
    accent: Boolean = false, danger: Boolean = false, onClick: () -> Unit,
) {
    val bg = when {
        accent -> Mc.Accent
        danger -> Mc.BadBg
        else -> Mc.ButtonDark
    }
    val fg: Color = when {
        accent -> Mc.OnAccent
        danger -> Mc.Bad
        else -> Mc.Text
    }
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(bg)
            .mcTag(keyedTag("mc-routine-pill", label)).clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(13.dp), color = fg, strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, softWrap = false)
    }
}
