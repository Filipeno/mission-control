package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import cz.filip.missioncontrol.data.DeskChat
import cz.filip.missioncontrol.data.DeskChatRequest
import cz.filip.missioncontrol.data.DeskEngine
import cz.filip.missioncontrol.data.DeskModel
import cz.filip.missioncontrol.data.DeskModels
import cz.filip.missioncontrol.data.DeskEngines
import cz.filip.missioncontrol.data.DeskLoad
import cz.filip.missioncontrol.data.DeskResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val MAX_FIRST_MESSAGE = 8000
private const val MAX_TITLE = 120
private const val MAX_FOLDER = 260

/** AUTO never answers a question (Filip 2026-12-23). Pinned by AutoTextTest. */
internal const val NEW_CHAT_AUTO_TEXT =
    "Approvals are allowed automatically. Questions wait for your answer. AUTO stays on until you turn it off."

/** One engine as a tappable card; the picked one carries a check, an unavailable one is a
 *  single greyed line saying why and cannot be picked (D06). */
@Composable
private fun EngineCard(e: DeskEngine, selected: Boolean, onPick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    if (!e.available) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(Mc.Card)
                .border(1.dp, Mc.Border, shape).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(e.label, color = Mc.Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(" · " + e.reason.ifBlank { "Not available right now." }, color = Mc.Warn, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        return
    }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
            .background(if (selected) Mc.Chip else Mc.Card)
            .border(if (selected) 2.dp else 1.dp, if (selected) Mc.Accent else Mc.Border, shape)
            .mcTag(keyedTag("mc-new-chat-engine", e.id)).clickable { onPick() }
            .semantics { role = Role.RadioButton; this.selected = selected; contentDescription = e.label }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.label, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (selected) Text("✓", color = Mc.Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, softWrap = false)
        }
        if (e.goodFor.isNotBlank()) Text(e.goodFor, color = Mc.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Facts about the picked local model: registry note/ctx/spec/speeds plus bench notes when the PC sent any. */
@Composable
private fun LocalModelInfo(m: DeskModel) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Mc.Card)
            .border(1.dp, Mc.Border, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(m.label + if (m.loaded == true) " \u00b7 loaded" else "", color = Mc.Text, fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold)
        if (m.note.isNotBlank()) Text(m.note, color = Mc.Muted, fontSize = 13.sp)
        m.ctx?.let { Text("Context: ${String.format(Locale.US, "%,d", it)} tokens", color = Mc.Muted, fontSize = 13.sp) }
        m.spec?.let { Text("Speculative decoding: ${if (it) "yes" else "no"}", color = Mc.Muted, fontSize = 13.sp) }
        if (m.tokS.isNotEmpty()) {
            val names = listOf("short", "mid", "long")
            val parts = m.tokS.mapIndexed { i, v ->
                DeskModels.tokSText(v) + (names.getOrNull(i)?.let { " $it" } ?: "")
            }
            Text("Speed: ${parts.joinToString(" / ")} tok/s", color = Mc.Muted, fontSize = 13.sp)
        }
        m.bench?.let { b ->
            if (b.goodFor.isNotBlank()) Text("Good for: ${b.goodFor}", color = Mc.Muted, fontSize = 13.sp)
            if (b.speedNotes.isNotBlank()) Text(b.speedNotes, color = Mc.Muted, fontSize = 13.sp)
            b.tests.forEach { t ->
                val line = listOf(t.name, t.result).filter { it.isNotBlank() }.joinToString(": ") +
                    (if (t.date.isNotBlank()) " (${t.date})" else "") +
                    (if (t.note.isNotBlank()) " \u2014 ${t.note}" else "")
                Text("\u2022 $line", color = Mc.Muted, fontSize = 13.sp)
            }
        }
    }
}

/**
 * "New chat" bottom sheet in the Chats tab: starts a chat on the PC (mc-desk, any engine) through the Pi proxy.
 * Not the same as "New session" (a Claude Code session the main session starts). Tier 0: no fingerprint.
 * [initialEngine] preselects an engine (the command palette's engine rows).
 * [onStarted] gets the new chat's id after the sheet has closed, to open it. [onMore]: the Claude app session form.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewChatSheet(onClose: () -> Unit, onStarted: (String) -> Unit = {}, initialEngine: String = "",
                 onMore: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<DeskEngines?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    // The whole form is saveable (D03): rotation, process death or a tab switch mid-form
    // restores engine/model/folder/title/message/AUTO exactly as left.
    var engineId by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var effort by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var folderTouched by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf("") }
    var firstMessage by rememberSaveable { mutableStateOf("") }
    var auto by rememberSaveable { mutableStateOf(false) }   // AUTO mode from the start (no babysitting)
    var ask by rememberSaveable { mutableStateOf(false) }    // "Ask me before changes" (Claude only)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // The local model being loaded right now (request + poll); non-null blocks Start and a second load.
    var loadingModel by remember { mutableStateOf<String?>(null) }
    var cancellingLoad by remember { mutableStateOf(false) }
    var modelLoadError by remember { mutableStateOf<String?>(null) }
    var modelLoadNote by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(reload) {
        // A refresh after a model load keeps the form (and every typed field/selection) on screen;
        // only the first load blanks it. Preselect runs only when nothing is picked yet.
        if (loaded == null) loadError = null
        when (val r = Desk.fetchEngines(ctx)) {
            is DeskResult.Ok -> {
                loaded = r.value; loadError = null; loadingModel = null; cancellingLoad = false
                // Preselect once per load: the first available engine, its default model, the first allowed folder.
                val first = r.value.engines.firstOrNull { it.id == initialEngine && it.available }
                    ?: r.value.engines.firstOrNull { it.available }
                if (first != null && engineId.isEmpty()) {
                    engineId = first.id; model = first.preselectedModel(); effort = first.preselectedEffort()
                    if (!folderTouched) folder = if (first.id == DeskChat.LOCAL_ENGINE) "" else r.value.folderRoots.firstOrNull() ?: ""
                }
            }
            is DeskResult.NotConfigured ->
                if (loaded == null) loadError = "New chats are not set up yet: the Pi has no mc-desk relay configured."
                else { error = "New chats are not set up yet: the Pi has no mc-desk relay configured."; loadingModel = null }
            is DeskResult.Unauthorized ->
                if (loaded == null) loadError = "The login has expired. Log in again in Settings."
                else { error = "The login has expired. Log in again in Settings."; loadingModel = null }
            is DeskResult.Offline -> { if (loaded == null) loadError = r.message else error = r.message; loadingModel = null }
            is DeskResult.Cancelled -> { if (loaded == null) loadError = r.reason else error = r.reason; loadingModel = null }
            is DeskResult.Error -> {
                val msg = r.detail.ifBlank { "The Pi refused: ${r.code} (${r.status})" }
                if (loaded == null) loadError = msg else error = msg
                loadingModel = null
            }
        }
    }

    val data = loaded
    val engine = data?.engine(engineId)
    val request = DeskChatRequest(engineId, model, folder, title, firstMessage, effort, auto, ask && engineId == "claude").normalized()
    val problem = if (data == null) "Loading engines…" else DeskChat.validate(request, engine, data.folderRoots)
    // The folder problem is shown under the field. The first message is optional (round 6i):
    // Start is enabled without it and the chat opens ready, waiting for its first message.
    val folderProblem = if (data == null || engine == null) null else DeskChat.folderProblem(engineId, request.folder, data.folderRoots)
    val anyBusy = busy || loadingModel != null
    val selectedModel = engine?.models?.firstOrNull { it.id == model }
    val loadProblem = DeskChat.localLoadProblem(engine, model)

    fun pickEngine(e: DeskEngine) {
        // Read the state itself, not the captured anyBusy: a second tap can land before recomposition.
        if (!e.available || busy || loadingModel != null) return
        engineId = e.id; model = e.preselectedModel(); effort = e.preselectedEffort(); error = null; modelLoadError = null
        if (!folderTouched) folder = when {
            e.id == DeskChat.LOCAL_ENGINE -> ""
            folder.isBlank() -> data?.folderRoots?.firstOrNull() ?: ""
            else -> folder
        }
    }

    fun start() {
        if (busy || loadingModel != null || problem != null) return
        val act = ctx as? FragmentActivity
        if (act == null) { error = "Reopen the app and try again."; return }
        busy = true; error = null          // instant feedback; the button stays busy through prompt + request
        val summary = "Start chat · ${engine?.label ?: engineId}" +
            (if (request.auto) " · AUTO on" else "") +
            (if (request.ask) " · asks first" else "") +
            (if (request.folder.isNotBlank()) " · ${request.folder}" else "")
        scope.launch {
            try {
                when (val r = Desk.createChat(act, request, summary.take(60))) {
                    is DeskResult.Ok -> {
                        Toast.makeText(ctx, "Chat started${if (r.value.title.isNotBlank()) ": ${r.value.title}" else ""}" +
                            if (r.value.auto) " · AUTO on" else "", Toast.LENGTH_LONG).show()
                        // D03 devil F3: clear saveable form so title/message/AUTO do not resurrect.
                        title = ""; firstMessage = ""; auto = false; ask = false
                        onClose(); onStarted(r.value.id)
                    }
                    is DeskResult.Cancelled -> error = r.reason
                    is DeskResult.NotConfigured -> error = "New chats are not set up yet: the Pi has no mc-desk relay configured."
                    is DeskResult.Unauthorized -> error = "The login has expired. Log in again in Settings."
                    // A lost answer is not proof nothing started: the request may have reached the PC.
                    is DeskResult.Offline -> error = "${r.message} The chat may still have started; check the Chats list before trying again."
                    is DeskResult.Error -> error = when {
                        r.status >= 500 -> "${r.detail.ifBlank { "The Pi answered ${r.status} (${r.code})." }} The chat may still have started; check the Chats list before trying again."
                        else -> r.detail.ifBlank { "Not started: ${r.code} (${r.status})" }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not start the chat: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    // Explicit Load step for a not-loaded local model: one tap, then poll until loaded/failed.
    fun loadModel() {
        val m = selectedModel ?: return
        if (busy || loadingModel != null || loadProblem == null) return
        val act = ctx as? FragmentActivity
        if (act == null) { modelLoadError = "Reopen the app and try again."; return }
        loadingModel = m.id; cancellingLoad = false; modelLoadError = null; modelLoadNote = null; error = null   // instant pending state
        scope.launch {
            var refreshPending = false
            try {
                when (val r = Desk.loadLocalModel(act, m.id, "Load model \u00b7 ${m.label}".take(60))) {
                    is DeskResult.Ok -> when {
                        DeskLoad.isLoadedFor(r.value, m.id) -> { refreshPending = true; reload++ }
                        DeskLoad.isFailedFor(r.value, m.id) ->
                            modelLoadError = r.value.error.ifBlank { "Loading ${m.label} failed on the PC." }
                        DeskLoad.isCancelledFor(r.value, m.id) ->
                            modelLoadNote = "Loading ${m.label} cancelled."
                        else -> {
                            // loading/idle: poll ~2 s, cap ~5 min. A lost poll is not a failed load; keep going.
                            var lastProblem: String? = null
                            var done = false
                            var polls = 0
                            while (!done && polls < 150) {
                                delay(2000); polls++
                                when (val st = Desk.fetchLoadStatus(ctx)) {
                                    is DeskResult.Ok -> when {
                                        // Loaded first: another model's failure does not matter when ours is loaded.
                                        DeskLoad.isLoadedFor(st.value, m.id) -> { refreshPending = true; reload++; done = true }
                                        DeskLoad.isFailedFor(st.value, m.id) -> {
                                            modelLoadError = st.value.error.ifBlank { "Loading ${m.label} failed on the PC." }
                                            done = true
                                        }
                                        DeskLoad.isCancelledFor(st.value, m.id) -> {
                                            modelLoadNote = "Loading ${m.label} cancelled."
                                            done = true
                                        }
                                        else -> lastProblem = null
                                    }
                                    is DeskResult.Offline -> lastProblem = st.message
                                    is DeskResult.Error -> lastProblem = st.detail.ifBlank { "The Pi refused: ${st.code} (${st.status})" }
                                    is DeskResult.Unauthorized -> { modelLoadError = "The login has expired. Log in again in Settings."; done = true }
                                    is DeskResult.NotConfigured -> { modelLoadError = "New chats are not set up yet: the Pi has no mc-desk relay configured."; done = true }
                                    is DeskResult.Cancelled -> { modelLoadError = st.reason; done = true }
                                }
                            }
                            if (!done) modelLoadError = "Still loading ${m.label} after 5 minutes" +
                                (lastProblem?.let { " (last check: $it)" } ?: "") + ". Check the PC, then try again."
                        }
                    }
                    is DeskResult.Cancelled -> modelLoadError = r.reason
                    is DeskResult.NotConfigured -> modelLoadError = "New chats are not set up yet: the Pi has no mc-desk relay configured."
                    is DeskResult.Unauthorized -> modelLoadError = "The login has expired. Log in again in Settings."
                    is DeskResult.Offline -> modelLoadError = "${r.message} The load may still have started; wait a bit, then try again."
                    is DeskResult.Error -> modelLoadError = r.detail.ifBlank { "Not loaded: ${r.code} (${r.status})" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An unexpected throw must not leave the sheet busy forever with no way to retry.
                modelLoadError = "Could not load ${m.label}: ${e.message}"
            } finally {
                // On success loadingModel stays set until the engines refresh returns (no double load,
                // Start stays gated on the stale not-loaded row); every other exit clears it for a retry.
                if (!refreshPending && loadingModel == m.id) { loadingModel = null; cancellingLoad = false }
            }
        }
    }

    // Cancel a running load (tier 0): instant pending state; the load poll stays the source of
    // truth for the terminal state (cancelled/loaded/failed), this only reports a refused cancel.
    fun cancelLoad() {
        val id = loadingModel ?: return
        if (cancellingLoad) return
        val act = ctx as? FragmentActivity
        if (act == null) { modelLoadError = "Reopen the app and try again."; return }
        cancellingLoad = true; modelLoadError = null
        scope.launch {
            var accepted = false
            try {
                when (val r = Desk.cancelLocalLoad(act, "Cancel model load")) {
                    is DeskResult.Ok -> if (DeskLoad.isCancelledFor(r.value, id) || r.value.state == "idle") {
                        accepted = true; modelLoadNote = "Cancelling the load\u2026"
                    }
                    is DeskResult.Cancelled -> modelLoadError = r.reason
                    is DeskResult.NotConfigured -> modelLoadError = "New chats are not set up yet: the Pi has no mc-desk relay configured."
                    is DeskResult.Unauthorized -> modelLoadError = "The login has expired. Log in again in Settings."
                    is DeskResult.Offline -> modelLoadError = "${r.message} The load may still be running; try Cancel again."
                    is DeskResult.Error -> modelLoadError = r.detail.ifBlank { "Cancel refused: ${r.code} (${r.status})" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                modelLoadError = "Could not cancel the load: ${e.message}"
            } finally {
                // An accepted cancel stays pending until the poll confirms the terminal state
                // (loadModel's finally clears both flags); a refused one re-enables for a retry.
                if (!accepted && loadingModel == id) cancellingLoad = false
            }
        }
    }

    ModalBottomSheet(onDismissRequest = { if (!busy) onClose() }, containerColor = Mc.Bg, modifier = Modifier.mcTag("mc-sheet-new-chat"),
        // Half open would put the sticky Cancel/Start footer below the screen.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // One height from the start: a sheet that grows once the engines load can stay anchored below the screen.
        // Sticky Start/Cancel footer outside the scroll (D06): with the keyboard open on any
        // field, both actions stay visible; only the form above them scrolls.
        Column(
            Modifier.fillMaxWidth().heightIn(max = 760.dp).fillMaxHeight(0.9f).imePadding().navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
        Column(
            Modifier.weight(1f).verticalScroll(
                rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("NEW CHAT", color = Mc.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text("Starts a chat on the PC in a project folder, with the engine you pick. One tap to start.",
                color = Mc.Muted, fontSize = 13.sp)
            when {
                data == null && loadError == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Loading engines…", color = Mc.Muted, fontSize = 14.sp, maxLines = 1)
                }
                loadError != null -> {
                    Text(loadError!!, color = Mc.Bad, fontSize = 14.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { reload++ }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-new-chat-retry"), shape = RoundedCornerShape(14.dp)) {
                            Text("Try again", maxLines = 1)
                        }
                    }
                }
                data != null -> {
                    if (data.engines.isEmpty()) Text("The PC sent no engines.", color = Mc.Warn, fontSize = 14.sp)
                    Text("Engine", color = Mc.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    data.engines.forEach { e -> EngineCard(e, e.id == engineId) { pickEngine(e) } }
                    if (engine != null && engine.models.isNotEmpty() && engine.id == DeskChat.LOCAL_ENGINE) {
                        Text("Model", color = Mc.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DeskModels.sortedModels(engine.models).forEach { m ->
                                val sel = m.id == model
                                val speed = DeskModels.speedText(m)
                                val text = m.label +
                                    (if (speed.isNotBlank()) " \u00b7 $speed" else "") +
                                    (if (m.loaded == true) " \u00b7 loaded" else "")
                                Text(if (sel) "✓ $text" else text, color = if (sel) Mc.OnAccent else Mc.Text, fontSize = 14.sp, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 280.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                                        .background(if (sel) Mc.Accent else Mc.Card)
                                        .mcTag(keyedTag("mc-new-chat-model", m.id)).clickable(enabled = !anyBusy) {
                                            if (!busy && loadingModel == null) { model = m.id; modelLoadError = null }
                                        }
                                        .semantics { role = Role.RadioButton; selected = sel }
                                        .padding(horizontal = 12.dp, vertical = 12.dp))
                            }
                        }
                        selectedModel?.let { LocalModelInfo(it) }
                        if (loadProblem != null) selectedModel?.let { sel ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    enabled = !anyBusy, onClick = { loadModel() },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).mcTag("mc-new-chat-load-model"), shape = RoundedCornerShape(14.dp),
                                ) {
                                    if (loadingModel == sel.id) {
                                        CircularProgressIndicator(Modifier.size(18.dp), color = Mc.Accent, strokeWidth = 2.dp)
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Text(
                                        if (loadingModel == sel.id) "Loading ${sel.label}\u2026"
                                        else "Load ${sel.label}",
                                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (loadingModel == sel.id) OutlinedButton(
                                    enabled = !cancellingLoad, onClick = { cancelLoad() },
                                    modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-new-chat-cancel-load"), shape = RoundedCornerShape(14.dp),
                                ) {
                                    if (cancellingLoad) {
                                        CircularProgressIndicator(Modifier.size(18.dp), color = Mc.Accent, strokeWidth = 2.dp)
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Text(
                                        if (cancellingLoad) "Cancelling\u2026" else "Cancel load",
                                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                    )
                                }
                            }
                            modelLoadNote?.let { Text(it, color = Mc.Muted, fontSize = 14.sp) }
                            modelLoadError?.let { Text(it, color = Mc.Bad, fontSize = 14.sp) }
                        }
                    } else if (engine != null && engine.models.isNotEmpty()) {
                        Choice("Model", engine.models.map { m ->
                            m.id to (m.label + when (m.loaded) { true -> " \u00b7 loaded"; false -> " \u00b7 not loaded"; null -> "" })
                        }, model) { if (!busy && loadingModel == null) model = it }
                    }
                    if (engine != null && engine.efforts.isNotEmpty()) {
                        Choice("Effort", listOf("" to "Default") + engine.efforts.map { it to it.replaceFirstChar { c -> c.uppercase() } },
                            effort) { if (!busy && loadingModel == null) effort = it }
                    }
                    Text("Folder", color = Mc.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (data.folderRoots.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            data.folderRoots.forEach { root ->
                                val sel = request.folder.equals(root, ignoreCase = true)
                                Text(if (sel) "✓ $root" else root, color = if (sel) Mc.OnAccent else Mc.Text, fontSize = 14.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 260.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                                        .background(if (sel) Mc.Accent else Mc.Card)
                                        .mcTag(keyedTag("mc-new-chat-folder-root", root)).clickable(enabled = !anyBusy) { folder = root; folderTouched = true }
                                        .semantics { role = Role.RadioButton; selected = sel }
                                        .padding(horizontal = 12.dp, vertical = 12.dp))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = folder,
                        onValueChange = { if (it.length <= MAX_FOLDER) { folder = it; folderTouched = true } },
                        label = { Text(if (engineId == DeskChat.LOCAL_ENGINE) "Folder (optional)" else "Folder", maxLines = 1) },
                        placeholder = { Text(data.folderRoots.firstOrNull()?.let { "$it\\my-project" } ?: "D:\\projekty\\my-project", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingText = {
                            Text(folderProblem ?: if (engineId == DeskChat.LOCAL_ENGINE && folder.isBlank())
                                "Empty: the local chat uses its fixed folder on the PC."
                            else "Inside ${data.folderRoots.joinToString(" or ").ifBlank { "an allowed folder" }}.",
                                color = if (folderProblem != null) Mc.Bad else Mc.Muted)
                        },
                        isError = folderProblem != null,
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth().mcTag("mc-new-chat-folder"),
                    )
                    OutlinedTextField(
                        value = title,
                        onValueChange = { if (it.length <= MAX_TITLE) title = it },
                        label = { Text("Title (optional)", maxLines = 1) },
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth().mcTag("mc-new-chat-title"),
                    )
                    OutlinedTextField(
                        value = firstMessage,
                        onValueChange = { if (it.length <= MAX_FIRST_MESSAGE) firstMessage = it },
                        label = { Text("First message (optional)", maxLines = 1) },
                        supportingText = { Text("Empty: the chat starts ready and waits for your first message.", color = Mc.Muted) },
                        minLines = 4, maxLines = 10, enabled = !busy, modifier = Modifier.fillMaxWidth().mcTag("mc-new-chat-first-message"),
                    )
                    // AUTO mode: armed at Start; can be turned off any time inside the chat.
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (auto) Mc.Chip else Mc.Card)
                            .border(1.dp, if (auto) Mc.Accent else Mc.Border, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(if (auto) "AUTO on" else "AUTO mode", color = Mc.Text, fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(NEW_CHAT_AUTO_TEXT, color = Mc.Muted, fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = auto, onCheckedChange = { if (!busy && loadingModel == null) { auto = it; if (it) ask = false } },
                            enabled = !anyBusy, modifier = Modifier.mcTag("mc-new-chat-auto"), colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent),
                        )
                    }
                    if (engineId == "claude") {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(if (ask) Mc.Chip else Mc.Card)
                                .border(1.dp, if (ask) Mc.Accent else Mc.Border, RoundedCornerShape(14.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Ask me before changes", color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Text("A card before any edit or command. Turns AUTO off. Starting needs your fingerprint.",
                                    color = Mc.Muted, fontSize = 13.sp)
                            }
                            Spacer(Modifier.width(10.dp))
                            Switch(
                                checked = ask, onCheckedChange = { if (!busy && loadingModel == null) { ask = it; if (it) auto = false } },
                                enabled = !anyBusy, modifier = Modifier.mcTag("mc-new-chat-ask"), colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent),
                            )
                        }
                    }
                }
            }
            onMore?.let { more ->
                TextButton(onClick = more, enabled = !anyBusy, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-new-chat-more")) {
                    Text("More options: Claude app session (area, permission mode)", color = Mc.Accent)
                }
            }
        }
        // Sticky footer (D06): the blocking problem / error sits right above the actions it
        // blocks, Cancel left outlined, Start right primary — always on screen.
        error?.let { Text(it, color = Mc.Bad, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp)) }
        if (data != null && problem != null && !anyBusy && error == null)
            Text(problem, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                enabled = !busy, onClick = onClose,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).mcTag("mc-new-chat-cancel"), shape = RoundedCornerShape(14.dp),
            ) { Text("Cancel", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            Button(
                enabled = !anyBusy && data != null && problem == null, onClick = { start() },
                modifier = Modifier.weight(1.4f).heightIn(min = 52.dp).mcTag("mc-new-chat-start"), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Text(if (busy) "Starting…" else "Start chat", fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        }
    }
}
