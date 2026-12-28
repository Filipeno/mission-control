package cz.filip.missioncontrol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import cz.filip.missioncontrol.data.CheckpointMode
import cz.filip.missioncontrol.data.Checkpoints
import cz.filip.missioncontrol.data.DeskCheckpoint
import cz.filip.missioncontrol.data.DeskCheckpointList
import cz.filip.missioncontrol.data.DeskCheckpointPreview
import cz.filip.missioncontrol.data.DeskResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/*
 * Checkpoint chip + bottom sheet for one mc-desk chat (undo / restore).
 * Tier 0: no fingerprint anywhere here; the restore gate is the in-app
 * preview + Deny-left / Allow-right confirm. Every tap answers at once
 * (Filip's rule): the sheet opens with a spinner, a tapped row highlights
 * and spins its preview, a mode tap highlights before the refetch lands,
 * Allow turns into a spinner + "Restoring…" on the tap itself.
 * Strings: Czech when the phone language is cs, English otherwise (the app
 * has no strings.xml i18n yet; this table is the checkpoint slice's own).
 */

class CheckpointStrings(
    val chip: String, val undoChip: String, val title: String, val subtitle: String,
    val loading: String, val undoLastTurn: String, val undoHint: String,
    val empty: String, val notSetUp: String, val retry: String, val retrying: String,
    val turn: String, val messages: String, val filesChanged: String,
    val modeFiles: String, val modeConversation: String, val modeBoth: String,
    val previewTitle: String, val previewLoading: String, val previewPick: String,
    val messagesRemoved: String, val moreFiles: String, val noFileChanges: String,
    val deny: String, val allowRestore: String, val restoring: String,
    val restored: String, val restoreFailed: String, val previewFailed: String,
    val loadFailed: String, val close: String,
) {
    fun modeLabel(m: CheckpointMode): String = when (m) {
        CheckpointMode.Files -> modeFiles
        CheckpointMode.Conversation -> modeConversation
        CheckpointMode.Both -> modeBoth
    }
}

fun checkpointStrings(language: String): CheckpointStrings = if (language.lowercase().startsWith("cs")) CheckpointStrings(
    chip = "Checkpointy", undoChip = "Vrátit poslední tah", title = "Checkpointy",
    subtitle = "Obnovení vrátí soubory, konverzaci, nebo obojí do stavu před tahem. Nejdřív uvidíš náhled změn.",
    loading = "Načítám checkpointy…", undoLastTurn = "Vrátit poslední tah",
    undoHint = "Náhled a potvrzení jako u obnovení níže.",
    empty = "Zatím žádné checkpointy. Vznikají před každým tahem chatu.",
    notSetUp = "Checkpointy zatím nejsou na Pi nastavené (chybí forwarding v desk hubu). Až bude hotový, objeví se tady.",
    retry = "Zkusit znovu", retrying = "Zkouším znovu…",
    turn = "tah", messages = "zpráv", filesChanged = "změněných souborů",
    modeFiles = "Soubory", modeConversation = "Konverzace", modeBoth = "Obojí",
    previewTitle = "Náhled obnovení", previewLoading = "Načítám náhled…",
    previewPick = "Vyber checkpoint výše a uvidíš, co by obnovení změnilo.",
    messagesRemoved = "zpráv se z konverzace odebere", moreFiles = "dalších souborů",
    noFileChanges = "Žádné změny souborů.",
    deny = "Zamítnout", allowRestore = "Povolit obnovení", restoring = "Obnovuji…",
    restored = "Obnoveno.", restoreFailed = "Neobnoveno", previewFailed = "Náhled se nepodařilo načíst",
    loadFailed = "Checkpointy se nepodařilo načíst", close = "Zavřít",
) else CheckpointStrings(
    chip = "Checkpoints", undoChip = "Undo last turn", title = "Checkpoints",
    subtitle = "Restore files, the conversation, or both to how they were before a turn. You see a preview first.",
    loading = "Loading checkpoints…", undoLastTurn = "Undo last turn",
    undoHint = "Same preview and confirm as a restore below.",
    empty = "No checkpoints yet. One is taken before each turn of the chat.",
    notSetUp = "Checkpoints are not set up on the Pi yet (desk-hub forwarding missing). They will appear here once it lands.",
    retry = "Try again", retrying = "Retrying…",
    turn = "turn", messages = "messages", filesChanged = "files changed",
    modeFiles = "Files", modeConversation = "Conversation", modeBoth = "Both",
    previewTitle = "Restore preview", previewLoading = "Loading preview…",
    previewPick = "Pick a checkpoint above to see what a restore would change.",
    messagesRemoved = "messages would leave the conversation", moreFiles = "more files",
    noFileChanges = "No file changes.",
    deny = "Deny", allowRestore = "Allow restore", restoring = "Restoring…",
    restored = "Restored.", restoreFailed = "Not restored", previewFailed = "Preview failed to load",
    loadFailed = "Checkpoints failed to load", close = "Close",
)

/** "2026-12-18T20:31:00Z" -> "18.12. 20:31"; anything else is shown as sent. Pure, unit-tested. */
fun checkpointTimeText(createdAt: String): String {
    val m = Regex("""^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})""").find(createdAt) ?: return createdAt
    val (_, mo, d, hh, mm) = m.destructured
    return "${d.trimStart('0').ifBlank { "0" }}.${mo.trimStart('0').ifBlank { "0" }}. $hh:$mm"
}

/** The marker chip above the composer: count once known, spinner while the first fetch runs. */
@Composable
fun CheckpointChip(count: Int?, pending: Boolean, onClick: () -> Unit) {
    val t = checkpointStrings(Locale.getDefault().language)
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark)
            .mcTag("mc-checkpoint-chip").clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (pending) {
            CircularProgressIndicator(Modifier.size(13.dp), color = Mc.Accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            "⎇ ${t.chip}" + (count?.let { " · $it" } ?: ""),
            color = Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, softWrap = false,
        )
    }
}

/** The Undo chip beside it: opens the sheet with the undo target already previewing. */
@Composable
fun UndoTurnChip(onClick: () -> Unit) {
    val t = checkpointStrings(Locale.getDefault().language)
    Text(
        "↩ ${t.undoChip}", color = Mc.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, softWrap = false,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.ButtonDark)
            .mcTag("mc-checkpoint-undo-chip").clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckpointSheet(
    chatId: String, startWithUndo: Boolean,
    onClose: () -> Unit, onLoggedOut: () -> Unit, onRestored: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val t = checkpointStrings(Locale.getDefault().language)
    var list by remember { mutableStateOf<DeskCheckpointList?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var notSetUp by remember { mutableStateOf(false) }
    var retrying by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<DeskCheckpoint?>(null) }
    var mode by remember { mutableStateOf(CheckpointMode.Both) }
    var preview by remember { mutableStateOf<DeskCheckpointPreview?>(null) }
    var previewBusy by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }
    var bannerBad by remember { mutableStateOf(false) }
    var undoPicked by remember { mutableStateOf(false) }

    fun loadPreview(cp: DeskCheckpoint, m: CheckpointMode) {
        // Instant feedback: the row/mode already highlighted by the caller;
        // the preview area spins until mc-pi answers.
        previewBusy = true; previewError = null; preview = null
        scope.launch {
            try {
                when (val r = Checkpoints.preview(ctx, chatId, cp.id, m)) {
                    is DeskResult.Ok -> preview = r.value
                    is DeskResult.NotConfigured -> { notSetUp = true; previewError = t.notSetUp }
                    is DeskResult.Unauthorized -> onLoggedOut()
                    is DeskResult.Offline -> previewError = "${t.previewFailed}: ${r.message}"
                    is DeskResult.Cancelled -> previewError = "${t.previewFailed}: ${r.reason}"
                    is DeskResult.Error -> previewError =
                        if (r.status == 404) t.notSetUp
                        else "${t.previewFailed}: ${r.detail.ifBlank { "${r.code} (${r.status})" }}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                previewError = "${t.previewFailed}: ${e.message}"
            } finally {
                previewBusy = false
            }
        }
    }

    fun pick(cp: DeskCheckpoint) {
        if (restoring) return
        selected = cp; banner = null
        loadPreview(cp, mode)
    }

    fun load() {
        loadError = null; notSetUp = false
        scope.launch {
            try {
                when (val r = Checkpoints.fetch(ctx, chatId)) {
                    is DeskResult.Ok -> {
                        list = r.value
                        if (startWithUndo && !undoPicked) {
                            undoPicked = true
                            r.value.undoTarget()?.let { pick(it) }
                        }
                    }
                    is DeskResult.NotConfigured -> notSetUp = true
                    is DeskResult.Unauthorized -> onLoggedOut()
                    is DeskResult.Offline -> loadError = "${t.loadFailed}: ${r.message}"
                    is DeskResult.Cancelled -> loadError = "${t.loadFailed}: ${r.reason}"
                    is DeskResult.Error ->
                        if (r.status == 404) notSetUp = true
                        else loadError = "${t.loadFailed}: ${r.detail.ifBlank { "${r.code} (${r.status})" }}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = "${t.loadFailed}: ${e.message}"
            } finally {
                retrying = false
            }
        }
    }
    LaunchedEffect(chatId) { load() }

    fun restore() {
        val cp = selected ?: return
        if (restoring || preview == null) return
        restoring = true; banner = null   // Allow spins on the tap itself
        scope.launch {
            try {
                when (val r = Checkpoints.restore(ctx, chatId, cp.id, mode)) {
                    is DeskResult.Ok -> {
                        banner = t.restored; bannerBad = false
                        selected = null; preview = null
                        val fresh = r.value.checkpoints
                        if (fresh != null) list = DeskCheckpointList(chatId, fresh)
                        else load()
                        onRestored()
                    }
                    is DeskResult.NotConfigured -> { banner = t.notSetUp; bannerBad = true }
                    is DeskResult.Unauthorized -> onLoggedOut()
                    is DeskResult.Offline -> { banner = "${t.restoreFailed}: ${r.message}"; bannerBad = true }
                    is DeskResult.Cancelled -> { banner = "${t.restoreFailed}: ${r.reason}"; bannerBad = true }
                    is DeskResult.Error -> {
                        banner = if (r.status == 404) t.notSetUp
                        else "${t.restoreFailed}: ${r.detail.ifBlank { "${r.code} (${r.status})" }}"
                        bannerBad = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                banner = "${t.restoreFailed}: ${e.message}"; bannerBad = true
            } finally {
                restoring = false
            }
        }
    }

    ModalBottomSheet(onDismissRequest = { if (!restoring) onClose() }, containerColor = Mc.Bg, modifier = Modifier.mcTag("mc-sheet-checkpoint"),
        // Half open would put the rows below the screen.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // One height from the start: a sheet that grows once its list loads can stay anchored below the screen.
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.9f).verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(t.title.uppercase(), color = Mc.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(t.subtitle, color = Mc.Muted, fontSize = 13.sp)
            banner?.let { Text(it, color = if (bannerBad) Mc.Bad else Mc.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            when {
                list == null && loadError == null && !notSetUp -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(t.loading, color = Mc.Muted, fontSize = 14.sp, maxLines = 1)
                }
                notSetUp -> Text(t.notSetUp, color = Mc.Warn, fontSize = 14.sp)
                loadError != null -> {
                    Text(loadError!!, color = Mc.Bad, fontSize = 14.sp)
                    OutlinedButton(
                        onClick = { retrying = true; load() }, enabled = !retrying,
                        modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-checkpoint-retry"), shape = RoundedCornerShape(14.dp),
                    ) {
                        if (retrying) {
                            CircularProgressIndicator(Modifier.size(15.dp), color = Mc.Accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(7.dp))
                        }
                        Text(if (retrying) t.retrying else t.retry, maxLines = 1)
                    }
                }
                list != null -> {
                    val cps = list!!.checkpoints
                    val undo = list!!.undoTarget()
                    // Undo last turn: same preview + confirm, target preselected.
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (undo != null && selected?.id == undo.id) Mc.Chip else Mc.Card)
                            .border(1.dp, if (undo != null && selected?.id == undo.id) Mc.Accent else Mc.Border, RoundedCornerShape(14.dp))
                            .mcTag(keyedTag("mc-checkpoint-undo-row", undo?.id)).then(if (undo != null && !restoring) Modifier.clickable { pick(undo) } else Modifier)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "↩ ${t.undoLastTurn}",
                                color = if (undo != null) Mc.Text else Mc.Idle,
                                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            )
                            Text(t.undoHint, color = Mc.Muted, fontSize = 12.sp, maxLines = 2)
                        }
                        if (undo != null && selected?.id == undo.id && previewBusy)
                            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    }
                    if (cps.isEmpty()) Text(t.empty, color = Mc.Muted, fontSize = 14.sp)
                    cps.forEach { cp ->
                        val isSel = selected?.id == cp.id
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(if (isSel) Mc.Chip else Mc.Card)
                                .border(1.dp, if (isSel) Mc.Accent else Mc.Border, RoundedCornerShape(14.dp))
                                .mcTag(keyedTag("mc-checkpoint-row", cp.id)).then(if (!restoring) Modifier.clickable { pick(cp) } else Modifier)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "⎇ " + cp.label.ifBlank {
                                        listOfNotNull(
                                            cp.turn?.let { "${t.turn} $it" },
                                            checkpointTimeText(cp.createdAt).ifBlank { null },
                                        ).joinToString(" · ").ifBlank { cp.id }
                                    },
                                    color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                )
                                if (isSel && previewBusy)
                                    CircularProgressIndicator(Modifier.size(15.dp), color = Mc.Accent, strokeWidth = 2.dp)
                            }
                            val meta = listOfNotNull(
                                checkpointTimeText(cp.createdAt).ifBlank { null },
                                cp.messageCount?.let { "$it ${t.messages}" },
                                cp.filesChanged?.let { "$it ${t.filesChanged}" },
                                if (cp.insertions != null || cp.deletions != null)
                                    "+${cp.insertions ?: 0} −${cp.deletions ?: 0}" else null,
                            ).joinToString(" · ")
                            if (meta.isNotBlank()) Text(meta, color = Mc.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (cp.summary.isNotBlank())
                                Text(cp.summary, color = Mc.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    HorizontalDivider(color = Mc.Border)
                    // Mode: files / conversation / both. Tap highlights at once, preview refetches.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CheckpointMode.entries.forEach { m ->
                            val isSel = mode == m
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                    .background(if (isSel) Mc.Accent else Mc.ButtonDark)
                                    .mcTag(keyedTag("mc-checkpoint-mode", m.name)).clickable(enabled = !restoring && !isSel) {
                                        mode = m
                                        selected?.let { loadPreview(it, m) }
                                    }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    t.modeLabel(m),
                                    color = if (isSel) Mc.OnAccent else Mc.Text,
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                )
                            }
                        }
                    }
                    Text(t.previewTitle, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    when {
                        previewBusy -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(t.previewLoading, color = Mc.Muted, fontSize = 14.sp, maxLines = 1)
                        }
                        previewError != null -> Text(previewError!!, color = Mc.Bad, fontSize = 14.sp)
                        preview != null -> {
                            val p = preview!!
                            if (p.summary.isNotBlank()) Text(p.summary, color = Mc.Muted, fontSize = 13.sp)
                            val counts = listOfNotNull(
                                p.filesChanged?.let { "$it ${t.filesChanged}" },
                                if (p.insertions != null || p.deletions != null)
                                    "+${p.insertions ?: 0} −${p.deletions ?: 0}" else null,
                                p.messagesRemoved?.takeIf { it > 0 }?.let { "$it ${t.messagesRemoved}" },
                            ).joinToString(" · ")
                            if (counts.isNotBlank())
                                Text(counts, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            if (p.files.isEmpty() && mode != CheckpointMode.Conversation)
                                Text(t.noFileChanges, color = Mc.Muted, fontSize = 13.sp)
                            p.files.take(30).forEach { f ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        f.path, color = Mc.Text, fontSize = 13.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                    )
                                    val tail = listOfNotNull(
                                        f.action.ifBlank { null },
                                        if (f.insertions != null || f.deletions != null)
                                            "+${f.insertions ?: 0} −${f.deletions ?: 0}" else null,
                                    ).joinToString(" · ")
                                    if (tail.isNotBlank()) Text(tail, color = Mc.Muted, fontSize = 12.sp, maxLines = 1, softWrap = false)
                                }
                            }
                            if (p.files.size > 30)
                                Text("+${p.files.size - 30} ${t.moreFiles}", color = Mc.Muted, fontSize = 13.sp)
                            // Confirm grammar: Deny left, Allow right. In-app only, no fingerprint.
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { selected = null; preview = null; previewError = null },
                                    enabled = !restoring,
                                    modifier = Modifier.weight(1f).heightIn(min = 52.dp).mcTag("mc-checkpoint-back"),
                                    shape = RoundedCornerShape(14.dp),
                                ) { Text(t.deny, color = Mc.Bad, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                                Button(
                                    onClick = { restore() }, enabled = !restoring,
                                    modifier = Modifier.weight(1f).heightIn(min = 52.dp).mcTag("mc-checkpoint-restore"),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                                ) {
                                    if (restoring) {
                                        CircularProgressIndicator(Modifier.size(16.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                                        Spacer(Modifier.width(7.dp))
                                    }
                                    Text(if (restoring) t.restoring else t.allowRestore, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }
                        else -> Text(t.previewPick, color = Mc.Muted, fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.size(4.dp))
        }
    }
}
