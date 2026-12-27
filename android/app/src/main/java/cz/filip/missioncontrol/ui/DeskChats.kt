package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import cz.filip.missioncontrol.Pages
import cz.filip.missioncontrol.data.Needs
import cz.filip.missioncontrol.data.WorkApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import cz.filip.missioncontrol.data.DeskChatSections
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskOrg
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The mc-desk chats in the Chats tab (Variant C, Filip 2026-12-18; round 2 organisation):
 * compact cards in Pinned / Recent / Archived sections (archived collapsed, labelled),
 * search over title/folder/engine (archived included, labelled), tap opens the chat,
 * AUTO shows as a badge only — the toggle lives inside the open chat ([DeskAutoToggle]).
 * The row ⋮ menu pins/unpins, renames and archives/unarchives (tier 0): the row moves at
 * once with a pending label, and a refusal rolls it back with a toast. Rows arrive most
 * recently used first (DeskParse.chats). The list refreshes itself while the tab is open;
 * a refresh never clobbers a row whose org change is still pending. Hidden entirely when
 * the Pi has no mc-desk relay configured (the New chat sheet explains that case).
 */
/** Last fetched chat list, kept across chat open/back so returning never flashes a loading/old list. */
object DeskChatsCache { var chats: List<DeskChatSummary>? = null; var hidden: Boolean = false }

@Composable
fun DeskChatsSection(onOpen: (DeskChatSummary) -> Unit, onOpenPage: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var chats by remember { mutableStateOf(DeskChatsCache.chats ?: decodeDeskChats(Store.deskChats(ctx)).also { DeskChatsCache.chats = it }) }
    var hidden by remember { mutableStateOf(DeskChatsCache.hidden) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var archivedOpen by remember { mutableStateOf(false) }
    // chatId -> pending verb ("Pinning…"); pendingRows is the optimistic row a refresh must keep.
    var pending by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var pendingRows by remember { mutableStateOf<Map<String, DeskChatSummary>>(emptyMap()) }
    var renameFor by remember { mutableStateOf<DeskChatSummary?>(null) }
    var renameText by remember { mutableStateOf("") }

    fun publish(rows: List<DeskChatSummary>) {
        chats = rows; DeskChatsCache.chats = rows; Store.setDeskChats(ctx, encodeDeskChats(rows))
    }

    suspend fun refresh() {
        when (val r = Desk.fetchChats(ctx)) {
            is DeskResult.Ok -> {
                // Keep optimistic rows for changes mc-pi has not answered yet.
                val merged = r.value.map { pendingRows[it.id] ?: it }
                publish(merged); DeskChatsCache.hidden = false; hidden = false; error = null
            }
            is DeskResult.NotConfigured -> { hidden = true; DeskChatsCache.hidden = true; DeskChatsCache.chats = null; Store.setDeskChats(ctx, "") }
            is DeskResult.Unauthorized -> error = "The login has expired. Log in again in Settings."
            is DeskResult.Offline -> error = r.message   // also with no saved list: the skeleton alone would wait for ever
            is DeskResult.Cancelled -> error = r.reason
            is DeskResult.Error -> error = r.detail.ifBlank { "mc-desk chats unavailable: ${r.code} (${r.status})" }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(8000)
        }
    }

    fun rollback(original: DeskChatSummary, message: String) {
        pendingRows = pendingRows - original.id   // a refresh must not resurrect the optimistic row
        publish(chats.orEmpty().map { if (it.id == original.id) original else it })
        Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
    }

    fun applyOrg(chat: DeskChatSummary, pinned: Boolean? = null, archived: Boolean? = null,
                 title: String? = null, verb: String, doneText: String) {
        if (chat.id in pending) return   // one org change per row at a time (double-tap guard)
        val problem = DeskOrg.problem(pinned, archived, title)
        if (problem != null) { Toast.makeText(ctx, problem, Toast.LENGTH_SHORT).show(); return }
        val act = ctx as? FragmentActivity
        if (act == null) { Toast.makeText(ctx, "Reopen the app and try again.", Toast.LENGTH_SHORT).show(); return }
        val optimistic = chat.withOrg(pinned, archived, title?.trim())
        pending = pending + (chat.id to verb)
        pendingRows = pendingRows + (chat.id to optimistic)
        publish(chats.orEmpty().map { if (it.id == chat.id) optimistic else it })   // instant feedback
        scope.launch {
            try {
                val name = chat.title.ifBlank { chat.engine.ifBlank { chat.id } }
                when (val r = Desk.setChatOrg(act, chat.id, pinned, archived, title, "$verb $name".take(60))) {
                    is DeskResult.Ok -> {
                        Toast.makeText(ctx, doneText, Toast.LENGTH_SHORT).show()
                        refresh()   // reconcile with the server's row (title echo, ordering)
                    }
                    is DeskResult.Cancelled -> rollback(chat, r.reason)
                    is DeskResult.NotConfigured -> { rollback(chat, "mc-desk relay is not set up on the Pi."); hidden = true; DeskChatsCache.hidden = true }
                    is DeskResult.Unauthorized -> rollback(chat, "The login has expired. Log in again in Settings.")
                    // A lost answer may still have landed: roll back, say so, and refresh to the real state.
                    is DeskResult.Offline -> { rollback(chat, "${r.message} The change may still have landed."); refresh() }
                    is DeskResult.Error -> rollback(chat, r.detail.ifBlank { "Not changed: ${r.code} (${r.status})" })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rollback(chat, "Not changed: ${e.message}")
            } finally {
                pending = pending - chat.id
                pendingRows = pendingRows - chat.id
            }
        }
    }

    if (hidden) return
    val all = chats.orEmpty()
    val tasks = workItems()
    val snap by Needs.snapshot.collectAsState()
    val needs = needsByChat(snap)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search title, folder, engine…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).mcTag("mc-chats-search"),
        )
        if (query.isNotEmpty()) {
            TextButton(onClick = { query = "" }, modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-chats-search-clear")) {
                Text("Clear", maxLines = 1, softWrap = false)
            }
        }
    }
    error?.let { Text(it, color = Mc.Bad, fontSize = 13.sp) }
    val rows = chats
    when {
        rows == null -> if (error == null) repeat(4) {
            // Skeleton in the new card design while the first fetch runs.
            McCard { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Spacer(Modifier.fillMaxWidth(0.55f).heightIn(min = 14.dp).clip(RoundedCornerShape(7.dp)).background(Mc.ButtonDark))
                Spacer(Modifier.fillMaxWidth(0.35f).heightIn(min = 11.dp).clip(RoundedCornerShape(6.dp)).background(Mc.ButtonDark))
            } }
        }
        else -> {
            if (rows.isEmpty()) Text("No mc-desk chats yet. Start one with + New.", color = Mc.Muted, fontSize = 14.sp)
            val shownLater = LaterTasks.startsLater(tasks, query)
            // Only a chat whose task card is on screen leaves the other groups; the card opens it.
            val g = ChatGroups.group(rows, query, needs.keys, shownLater.map { it.chatId }.toSet())
            if (rows.isNotEmpty() && g.total == 0 && shownLater.isEmpty()) {
                Text("No chats match “${query.trim()}” (archived chats are searched too).",
                    color = Mc.Muted, fontSize = 14.sp)
            }
            val row: @Composable (DeskChatSummary, String, Modifier) -> Unit = { chat, later, tagged ->
                key(chat.id) {
                    DeskChatRow(chat, pending[chat.id], needs[chat.id], onOpen, later = later, modifier = tagged,
                        onPin = {
                            if (chat.pinned) applyOrg(chat, pinned = false, verb = "Unpinning…", doneText = "Unpinned")
                            else applyOrg(chat, pinned = true, verb = "Pinning…", doneText = "Pinned")
                        },
                        onRename = { renameFor = chat; renameText = chat.title },
                        onArchive = {
                            if (chat.archived) applyOrg(chat, archived = false, verb = "Unarchiving…", doneText = "Unarchived")
                            else applyOrg(chat, archived = true, verb = "Archiving…", doneText = "Archived")
                        })
                }
            }
            if (g.needs.isNotEmpty()) { Label("Needs you"); g.needs.forEach { row(it, "", Modifier) } }
            if (g.working.isNotEmpty()) { Label("Working"); g.working.forEach { row(it, "", Modifier) } }
            if (shownLater.isNotEmpty()) {
                Label("Starts later")
                val (moved, loose) = LaterTasks.split(shownLater, rows, needs.keys)
                // A chat that waits here keeps its own name and menu; its tasks are named under it.
                moved.forEach { (chat, waiting) ->
                    row(chat, waiting.joinToString("\n") { w -> "${w.title} · ${w.reason.ifBlank { WorkApi.stateWord(w.state) }}" },
                        Modifier.mcTag(keyedTag("mc-chats-later", waiting.first().id)))
                }
                loose.forEach { w ->
                    McCard(onClick = { rows.firstOrNull { it.id == w.chatId }?.let(onOpen) ?: onOpenPage(Pages.QUEUE) }, modifier = Modifier.mcTag(keyedTag("mc-chats-later", w.id))) {
                        Text(w.title, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(w.reason.ifBlank { WorkApi.stateWord(w.state) }, color = Mc.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (g.pinned.isNotEmpty()) { Label("Pinned"); g.pinned.forEach { row(it, "", Modifier) } }
            if (g.earlier.isNotEmpty()) { Label("Earlier"); g.earlier.forEach { row(it, "", Modifier) } }
            if (g.archived.isNotEmpty()) {
                val searching = query.isNotBlank()
                val open = archivedOpen || searching
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .mcTag("mc-chats-archived-toggle").clickable(enabled = !searching) { archivedOpen = !archivedOpen }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Label("Archived · ${g.archived.size}" + if (searching) " · search matches" else "")
                    Spacer(Modifier.weight(1f))
                    if (!searching) Text(if (open) "Hide" else "Show", color = Mc.Accent, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                if (open) g.archived.forEach { row(it, "", Modifier) }
            }
        }
    }
    Row(Modifier.fillMaxWidth()) {
        TextButton(onClick = { onOpenPage(Pages.QUEUE) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).mcTag("mc-chats-queue")) { Text("Queue: all tasks", color = Mc.Accent) }
        TextButton(onClick = { onOpenPage(Pages.AGENTS) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).mcTag("mc-chats-agents")) { Text("Helper jobs", color = Mc.Accent) }
    }

    renameFor?.let { chat ->
        val problem = DeskOrg.problem(null, null, renameText)
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-rename-chat"), 
            onDismissRequest = { renameFor = null }, containerColor = Mc.Card,
            title = { Text("Rename chat") },
            text = {
                Column {
                    OutlinedTextField(value = renameText, onValueChange = { renameText = it },
                        label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().mcTag("mc-rename-chat-input"))
                    if (problem != null && renameText.isNotEmpty()) {
                        Text(problem, color = Mc.Bad, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = problem == null && chat.id !in pending,
                    onClick = {
                        val t = renameText.trim(); renameFor = null
                        applyOrg(chat, title = t, verb = "Renaming…", doneText = "Renamed to $t")
                    },
                    modifier = Modifier.mcTag("mc-chats-rename-confirm"),
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameFor = null }, modifier = Modifier.mcTag("mc-chats-rename-cancel")) { Text("Cancel") } },
        )
    }
}

/** The context chip: every number mc-desk reports, not only a high one. */
internal fun ctxLabel(pct: Int): String = "ctx $pct%"

/** One chat card: status dot, title/sub, ctx + AUTO chips, pending label, ⋮ org menu. */
@Composable
private fun DeskChatRow(
    chat: DeskChatSummary, pendingVerb: String?, need: String?, onOpen: (DeskChatSummary) -> Unit,
    onPin: () -> Unit, onRename: () -> Unit, onArchive: () -> Unit, later: String = "", modifier: Modifier = Modifier,
) {
    var menuOpen by remember(chat.id) { mutableStateOf(false) }
    val below = chipsBelow(androidx.compose.ui.platform.LocalDensity.current.fontScale)
    val chips: @Composable () -> Unit = {
        CapFontScale(ROW_FONT_SCALE) { Row(verticalAlignment = Alignment.CenterVertically) {
            if (pendingVerb != null) {
                if (!below) Spacer(Modifier.width(8.dp))
                Row(
                    Modifier.clip(RoundedCornerShape(5.dp)).background(Mc.AccentBg)
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(11.dp), color = Mc.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(5.dp))
                    Text(pendingVerb, color = Mc.Accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, softWrap = false)
                }
            } else {
                chat.contextPct?.let { pct ->
                    if (!below) Spacer(Modifier.width(8.dp))
                    Text(ctxLabel(pct), color = if (pct >= 85) Mc.Bad else if (pct >= 65) Mc.Warn else Mc.Accent,
                        fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(Mc.AccentBg)
                            .padding(horizontal = 7.dp, vertical = 4.dp))
                }
                if (chat.auto) {
                    if (!below || chat.contextPct != null) Spacer(Modifier.width(8.dp))
                    val working = chat.state.lowercase() in setOf("working", "running", "busy")
                    Text("AUTO", color = if (working) Mc.OnAccent else Mc.Accent, fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        modifier = Modifier.clip(RoundedCornerShape(5.dp))
                            .background(if (working) Mc.Accent else Mc.AccentBg)
                            .padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
        } }
    }
    McCard(onClick = { onOpen(chat) }, modifier = modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val dotColor = when (chat.state.lowercase()) {
                "working", "running", "busy" -> Mc.Good
                "waiting", "needs", "queued" -> Mc.Warn
                "error", "failed" -> Mc.Bad
                else -> Mc.Muted
            }
            Spacer(Modifier.size(7.dp).clip(androidx.compose.foundation.shape.CircleShape).background(dotColor))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(chat.title.ifBlank { chat.engine.ifBlank { chat.id } },
                    color = if (chat.archived) Mc.Muted else Mc.Text, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = need ?: listOf(
                    shortModel(chat.model).ifBlank { chat.engine }, chat.state,
                    NeedsLogic.relTime(chat.lastActivity),
                    chat.queueCount?.takeIf { it > 0 }?.let { "queued $it" } ?: "",
                    if (chat.host.isNotBlank()) "on ${chat.host}" else "",
                    if (chat.pinned) "pinned" else "",
                    if (chat.archived) "archived" else "",
                ).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, color = if (need != null) Mc.Warn else Mc.Muted, fontSize = 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (later.isNotBlank()) Text(later, color = Mc.Muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (below && (pendingVerb != null || chat.contextPct != null || chat.auto)) Box(Modifier.padding(top = 4.dp)) { chips() }
            }
            if (!below) chips()
            // Pin, rename and archive are kept by the host that runs the chat: not offered for a laptop row.
            if (chat.host.isBlank()) Box {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(8.dp))
                        .mcTag(keyedTag("mc-chats-row-menu", chat.id)).clickable(enabled = pendingVerb == null) { menuOpen = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⋮", color = if (pendingVerb == null) Mc.Muted else Mc.ButtonDark,
                        fontSize = 20.sp, maxLines = 1, softWrap = false)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (chat.pinned) "Unpin" else "Pin") },
                        onClick = { menuOpen = false; onPin() },
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = { menuOpen = false; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (chat.archived) "Unarchive" else "Archive") },
                        onClick = { menuOpen = false; onArchive() },
                    )
                }
            }
        }
    }
}

/**
 * AUTO pill inside an open mc-desk chat header (Variant A, compact). AUTO on means the chat auto-allows its tool approvals
 * while its questions still wait for Filip. Turning AUTO on
 * is one tap either way (tier 0, Filip 2026-12-18).
 * [initial] is the summary the chat was opened from, when known; otherwise the state is fetched
 * and matched by id, so the toggle works from any entry point. Hidden when this session is not
 * an mc-desk chat. A pending toggle shows its target state at once (instant feedback) until
 * mc-pi confirms or refuses it.
 */
@Composable
fun DeskAutoToggle(chatId: String, initial: DeskChatSummary?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var chat by remember(chatId) { mutableStateOf(initial?.takeIf { it.id == chatId }) }
    var pending by remember(chatId) { mutableStateOf<Boolean?>(null) }
    var error by remember(chatId) { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        when (val r = Desk.fetchChats(ctx)) {
            is DeskResult.Ok -> chat = r.value.firstOrNull { it.id == chatId }
            else -> Unit   // keep a known state over a failed refresh; no match above = not a desk chat
        }
    }

    LaunchedEffect(chatId) { refresh() }

    val row = chat ?: return   // unknown yet, or not an mc-desk chat: no toggle
    if (row.host.isNotEmpty()) return   // AUTO is switched on the host that runs the chat
    val target = pending
    val shownAuto = target ?: row.auto

    fun toggle(auto: Boolean) {
        if (pending != null) return
        val act = ctx as? FragmentActivity
        if (act == null) { error = "Reopen the app and try again."; return }
        pending = auto   // instant pending feedback, before prompt + request
        error = null
        val title = row.title.ifBlank { row.engine.ifBlank { row.id } }
        scope.launch {
            try {
                when (val r = Desk.setChatAuto(act, row.id, auto, "AUTO ${if (auto) "on" else "off"} · $title".take(60))) {
                    is DeskResult.Ok -> {
                        chat = row.withAuto(r.value.auto); DeskChatsCache.chats = DeskChatsCache.chats?.map { if (it.id == row.id) it.withAuto(r.value.auto) else it }; DeskChatsCache.chats?.let { Store.setDeskChats(ctx, encodeDeskChats(it)) }
                        Toast.makeText(ctx, "AUTO ${if (r.value.auto) "on" else "off"}: $title", Toast.LENGTH_SHORT).show()
                    }
                    is DeskResult.Cancelled -> error = r.reason
                    is DeskResult.NotConfigured -> chat = null
                    is DeskResult.Unauthorized -> error = "The login has expired. Log in again in Settings."
                    // A lost answer may still have landed: refresh shows the real state instead of guessing.
                    is DeskResult.Offline -> { error = "${r.message} AUTO may still have switched; the toggle shows the real state."; refresh() }
                    is DeskResult.Error -> { error = r.detail.ifBlank { "AUTO not switched: ${r.code} (${r.status})" }; refresh() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "AUTO not switched: ${e.message}"
            } finally {
                pending = null
            }
        }
    }

    // Compact AUTO pill for the session header (Variant A): one tap toggles; the pill shows the
    // target state at once with a spinner while mc-pi confirms (instant feedback).
    Column(horizontalAlignment = Alignment.End) {
        Row(
            Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(5.dp))
                .background(if (shownAuto) Mc.Accent else Mc.ButtonDark)
                .mcTag(keyedTag("mc-chats-auto-toggle", chatId)).clickable(enabled = target == null) { toggle(!shownAuto) }
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (target != null) {
                CircularProgressIndicator(
                    Modifier.size(13.dp),
                    color = if (shownAuto) Mc.OnAccent else Mc.Accent, strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                if (target != null) "AUTO…" else "AUTO",
                color = if (shownAuto) Mc.OnAccent else Mc.Muted, fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
            )
        }
        error?.let {
            Text(it, color = Mc.Bad, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).widthIn(max = 190.dp))
        }
    }
}
