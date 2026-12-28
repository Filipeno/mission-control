package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import cz.filip.missioncontrol.Pages
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskOrg
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Need
import cz.filip.missioncontrol.data.Store
import cz.filip.missioncontrol.data.WorkApi
import cz.filip.missioncontrol.data.WorkItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Which chats the first screen lists, and which wait behind "Older, starts later, archived". Pure, unit tested. */
object ChatSplit {
    /** [main] in the order the list shows them; the three others are the Older page. */
    class Split(val main: List<DeskChatSummary>, val older: List<DeskChatSummary>, val later: List<DeskChatSummary>,
                val archived: List<DeskChatSummary>) {
        val behind: Int get() = older.size + later.size + archived.size
    }

    private const val DAY_S = 86_400L

    private fun seconds(at: String): Long? = runCatching { java.time.Instant.parse(at).epochSecond }.getOrNull() ?: at.toDoubleOrNull()?.toLong()

    /**
     * [inNeeds]: chats already listed under "Needs you" (never listed twice). [laterIds]: chats a waiting task starts later.
     * A pinned or working chat stays on the first screen however old; a chat without a time counts as recent.
     */
    fun split(chats: List<DeskChatSummary>, inNeeds: Set<String>, laterIds: Set<String>, nowS: Long): Split {
        val (archived, open) = chats.partition { it.archived }
        val free = open.filter { it.id !in inNeeds }
        val (later, rest) = free.partition { it.id in laterIds && !ChatGroups.isWorking(it) }
        val (main, older) = rest.partition { c -> c.pinned || ChatGroups.isWorking(c) || seconds(c.lastActivity)?.let { nowS - it < DAY_S } != false }
        return Split(main.sortedByDescending { it.pinned }, older, later, archived)
    }

    /**
     * The chats that wait under "Needs you" and so are not listed again. An expired request does not count: nothing
     * can be answered there, and its chat would be hard to find.
     */
    fun inNeeds(items: List<Need>, gateChats: List<String>, hubSessions: List<String>, chats: List<DeskChatSummary>): Set<String> {
        val titles = hubSessions.filter { it.isNotBlank() }.toSet()
        return items.filterNot { it.expired }.map { it.chatId }.filter { it.isNotBlank() }.toSet() + gateChats +
            chats.groupBy { it.title }.filter { (t, same) -> t in titles && same.size == 1 }.map { it.value.first().id }
    }

    /** The word beside a row's age, from the state the PC reports. */
    fun stateWord(state: String): String = when (state.lowercase()) {
        "working", "running", "busy" -> "Working"
        "waiting", "needs" -> "Needs you"
        "queued" -> "Queued"
        "error", "failed" -> "Error"
        "done", "finished" -> "Done"
        "" -> ""
        else -> state.replaceFirstChar { it.uppercase() }
    }
}

/** Pin, rename and archive, for a list row and the open chat's menu. The change shows at once; a refusal takes it back. */
class ChatOrg(val apply: (chat: DeskChatSummary, pinned: Boolean?, archived: Boolean?, title: String?) -> Unit,
              val rename: (DeskChatSummary) -> Unit, val pending: Map<String, String>, val changed: Map<String, DeskChatSummary>)

@Composable
fun rememberChatOrg(onDone: () -> Unit = {}): ChatOrg {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var changed by remember { mutableStateOf<Map<String, DeskChatSummary>>(emptyMap()) }
    var renameFor by remember { mutableStateOf<DeskChatSummary?>(null) }
    var renameText by remember { mutableStateOf("") }

    fun put(row: DeskChatSummary) {
        val all = DeskChatsCache.chats?.map { if (it.id == row.id) row else it } ?: return
        DeskChatsCache.chats = all; Store.setDeskChats(ctx, encodeDeskChats(all))
    }

    fun apply(chat: DeskChatSummary, pinned: Boolean?, archived: Boolean?, title: String?) {
        if (chat.id in pending) return   // one change per row at a time (double-tap guard)
        DeskOrg.problem(pinned, archived, title)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show(); return }
        val act = ctx as? FragmentActivity ?: run { Toast.makeText(ctx, "Reopen the app and try again.", Toast.LENGTH_SHORT).show(); return }
        val verb = when { title != null -> "Renaming…"; pinned == true -> "Pinning…"; pinned == false -> "Unpinning…"; archived == true -> "Archiving…"; else -> "Unarchiving…" }
        val done = when { title != null -> "Renamed to ${title.trim()}"; pinned == true -> "Pinned"; pinned == false -> "Unpinned"; archived == true -> "Archived"; else -> "Unarchived" }
        val optimistic = chat.withOrg(pinned, archived, title?.trim())
        pending = pending + (chat.id to verb); changed = changed + (chat.id to optimistic); put(optimistic)
        fun rollback(message: String) {
            changed = changed - chat.id; put(chat)
            Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
        }
        scope.launch {
            try {
                val name = chat.title.ifBlank { chat.engine.ifBlank { chat.id } }
                when (val r = Desk.setChatOrg(act, chat.id, pinned, archived, title, "$verb $name".take(60))) {
                    is DeskResult.Ok -> { Toast.makeText(ctx, done, Toast.LENGTH_SHORT).show(); onDone() }
                    is DeskResult.Cancelled -> rollback(r.reason)
                    is DeskResult.NotConfigured -> rollback("mc-desk relay is not set up on the Pi.")
                    is DeskResult.Unauthorized -> rollback("The login has expired. Log in again.")
                    // A lost answer may still have landed: roll back, say so, and ask for the real state.
                    is DeskResult.Offline -> { rollback("${r.message} The change may still have landed."); onDone() }
                    is DeskResult.Error -> rollback(r.detail.ifBlank { "Not changed: ${r.code} (${r.status})" })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rollback("Not changed: ${e.message}")
            } finally {
                pending = pending - chat.id; changed = changed - chat.id
            }
        }
    }

    renameFor?.let { chat ->
        val problem = DeskOrg.problem(null, null, renameText)
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-rename-chat"), onDismissRequest = { renameFor = null }, containerColor = Mc.Card,
            title = { Text("Rename chat") },
            text = {
                Column {
                    OutlinedTextField(value = renameText, onValueChange = { renameText = it }, label = { Text("Name") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().mcTag("mc-rename-chat-input"))
                    if (problem != null && renameText.isNotEmpty()) Text(problem, color = Mc.Bad, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = {
                TextButton(enabled = problem == null && chat.id !in pending, modifier = Modifier.mcTag("mc-chats-rename-confirm"),
                    onClick = { val t = renameText.trim(); renameFor = null; apply(chat, null, null, t) }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameFor = null }, modifier = Modifier.mcTag("mc-chats-rename-cancel")) { Text("Cancel") } })
    }
    return ChatOrg(::apply, { renameFor = it; renameText = it.title }, pending, changed)
}

/**
 * The chat list. [older] false: the first screen (recent, working and pinned chats, then the row to the rest);
 * true: the Older page. [inNeeds] chats are listed above and left out. The list refreshes itself while it is on screen.
 */
@Composable
fun ChatList(older: Boolean, inNeeds: Set<String>, onOpen: (DeskChatSummary) -> Unit, onOpenPage: (String) -> Unit) {
    val ctx = LocalContext.current
    var chats by remember { mutableStateOf(DeskChatsCache.chats ?: decodeDeskChats(Store.deskChats(ctx)).also { DeskChatsCache.chats = it }) }
    var fresh by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(DeskChatsCache.hidden) }
    var error by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableStateOf(0) }
    val org = rememberChatOrg { again++ }
    LaunchedEffect(again) {
        while (true) {
            when (val r = Desk.fetchChats(ctx)) {
                is DeskResult.Ok -> {
                    val rows = r.value.map { org.changed[it.id] ?: it }
                    chats = rows; DeskChatsCache.chats = rows; Store.setDeskChats(ctx, encodeDeskChats(rows))
                    fresh = true; hidden = false; DeskChatsCache.hidden = false; error = null
                }
                is DeskResult.NotConfigured -> { hidden = true; DeskChatsCache.hidden = true; DeskChatsCache.chats = null; Store.setDeskChats(ctx, "") }
                is DeskResult.Unauthorized -> error = "The login has expired. Log in again."
                is DeskResult.Offline -> error = r.message
                is DeskResult.Cancelled -> error = r.reason
                is DeskResult.Error -> error = plainError(r.status, r.code, r.detail)
            }
            delay(8000)
        }
    }
    // A change made here or in the open chat shows before the next answer.
    val all = (DeskChatsCache.chats ?: chats).orEmpty().map { org.changed[it.id] ?: it }
    if (hidden) return
    val tasks = workItems()
    val waiting = LaterTasks.startsLater(tasks, "")
    val split = ChatSplit.split(all, inNeeds, waiting.map { it.chatId }.toSet(), System.currentTimeMillis() / 1000)

    CompactText { Column(Modifier.fillMaxWidth()) {
        error?.let { Box(Modifier.padding(horizontal = 12.dp)) { ErrorRetry(it) { error = null; again++ } } }
        val row: @Composable (DeskChatSummary, String) -> Unit = { chat, later -> ChatRow(chat, later, org, onOpen) }
        if (!older) {
            Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp)) {
                Label("Chats")
                if (!fresh && error == null) { Spacer(Modifier.width(8.dp)); Text("updating…", color = Mc.Muted, fontSize = 11.sp, modifier = Modifier.mcTag("mc-chats-updating")) }
            }
            split.main.forEach { row(it, "") }
            if (fresh && all.isEmpty()) Text("No mc-desk chats yet. Start one with +.", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
            val more = split.behind + waiting.count { w -> split.later.none { it.id == w.chatId } }
            Row(Modifier.fillMaxWidth().mcTag("mc-chats-older").clickable { onOpenPage(Pages.OLDER) }.heightIn(min = 48.dp)
                .padding(start = 36.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Older, starts later, archived · $more", color = Mc.Accent, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Mc.Muted)
            }
        } else {
            val head: @Composable (String) -> Unit = { Box(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp)) { Label(it) } }
            if (waiting.isNotEmpty()) {
                head("Starts later")
                val words: (WorkItem) -> String = { w -> "${w.title} · ${w.reason.ifBlank { WorkApi.stateWord(w.state) }}" }
                split.later.forEach { c -> row(c, waiting.filter { it.chatId == c.id }.joinToString("\n", transform = words)) }
                // A task whose chat is listed elsewhere, or has none yet.
                waiting.filter { w -> split.later.none { it.id == w.chatId } }.forEach { w ->
                    Column(Modifier.fillMaxWidth().mcTag(keyedTag("mc-chats-later", w.id))
                        .clickable { all.firstOrNull { it.id == w.chatId }?.let(onOpen) ?: onOpenPage(Pages.QUEUE) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(words(w), color = Mc.Text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (split.older.isNotEmpty()) { head("Earlier"); split.older.forEach { row(it, "") } }
            if (split.archived.isNotEmpty()) { head("Archived · ${split.archived.size}"); split.archived.forEach { row(it, "") } }
            if (split.behind == 0 && waiting.isEmpty()) Text("Nothing older.", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
        }
    } }
}

/** Two lines: state dot, title, state and age; then the folder, and only when set: queued, laptop, context, AUTO. Hold for options. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(chat: DeskChatSummary, later: String, org: ChatOrg, onOpen: (DeskChatSummary) -> Unit) {
    var menu by remember(chat.id) { mutableStateOf(false) }
    val pending = org.pending[chat.id]
    val color = when (chat.state.lowercase()) {
        "working", "running", "busy" -> Mc.Good
        "waiting", "needs", "queued" -> Mc.Warn
        "error", "failed" -> Mc.Bad
        else -> Mc.Muted
    }
    val title = chat.title.ifBlank { chat.engine.ifBlank { chat.id } }
    // Pin, rename and archive are kept by the host that runs the chat: not offered for a laptop row.
    val options = chat.host.isBlank()
    Box(Modifier.mcTag(keyedTag("mc-chats-row", chat.id))) {
        Column(Modifier.fillMaxWidth().combinedClickable(onClick = { onOpen(chat) },
            onLongClick = if (options) ({ menu = true }) else null, onLongClickLabel = "Chat options")) {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    CapFontScale(ROW_FONT_SCALE) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, color = if (chat.archived) Mc.Muted else Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            Text(pending ?: listOf(ChatSplit.stateWord(chat.state), shortAge(chat.lastActivity)).filter { it.isNotBlank() }.joinToString(" · "),
                                color = if (pending != null) Mc.Accent else color, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    val second = listOf(ProjectList.folderName(chat.folder),
                        chat.queueCount?.takeIf { it > 0 }?.let { "queued $it" }.orEmpty(),
                        if (chat.host.isNotBlank()) "on ${chat.host}" else "").filter { it.isNotBlank() }.joinToString(" · ")
                    CapFontScale(ROW_FONT_SCALE) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(second, color = Mc.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            chat.contextPct?.takeIf { it >= 65 }?.let {
                                Text(ctxLabel(it), color = if (it >= 85) Mc.Bad else Mc.Warn, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1, modifier = Modifier.padding(start = 6.dp))
                            }
                            if (chat.auto) Text("A", color = Mc.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp)
                                .clip(RoundedCornerShape(4.dp)).background(Mc.AccentBg).padding(horizontal = 5.dp)
                                .semantics { contentDescription = "AUTO on" })
                        }
                    }
                    if (later.isNotBlank()) Text(later, color = Mc.Muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(Modifier.padding(start = 36.dp), color = Mc.Border)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { OrgItems(chat, org) { menu = false } }
    }
}

/** The three menu entries of a chat. */
@Composable
fun OrgItems(chat: DeskChatSummary, org: ChatOrg, onPicked: () -> Unit) {
    DropdownMenuItem(text = { Text(if (chat.pinned) "Unpin" else "Pin") }, onClick = { onPicked(); org.apply(chat, !chat.pinned, null, null) })
    DropdownMenuItem(text = { Text("Rename") }, onClick = { onPicked(); org.rename(chat) })
    DropdownMenuItem(text = { Text(if (chat.archived) "Unarchive" else "Archive") }, onClick = { onPicked(); org.apply(chat, null, !chat.archived, null) })
}
