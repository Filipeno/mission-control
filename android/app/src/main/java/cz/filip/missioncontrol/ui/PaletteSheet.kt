package cz.filip.missioncontrol.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Palette
import cz.filip.missioncontrol.data.PaletteFuzzy
import cz.filip.missioncontrol.data.PaletteItem
import cz.filip.missioncontrol.data.PhonePages
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Command palette sheet (FEATURE-SPECS #3): one search over chats, engines,
 * slash commands, needs, plans and Graphify hits. The daemon fuzzy-searches
 * server-side (GET /api/palette, debounced); PaletteFuzzy re-ranks client-side
 * on every keystroke so rows move instantly while the reply is in flight.
 * Navigation actions are the app's own; runnable everyday actions
 * (toggle AUTO, load model, run command, queue message) POST /api/palette/run
 * at tier 0. Tier-H rows (key registration, gate-config) show locked and are
 * never run from here - mc-pi refuses them too. Recent picks float first on
 * an empty query (deterministic, stored on the phone only).
 */

/** Where palette taps land; MainActivity owns the tabs/overlays behind these. */
class PaletteNav(
    val onOpenChat: (chatId: String, title: String) -> Unit,
    val onOpenNeeds: (needsId: String) -> Unit,
    val onOpenPlan: (needsId: String, chatId: String) -> Unit,
    val onNewChat: (engine: String, model: String) -> Unit,
    val onOpenArtifacts: (chatId: String, title: String) -> Unit,
    val onLoggedOut: () -> Unit,
    val onOpenExtras: () -> Unit = {},
    val onOpenGraphify: (query: String) -> Unit = {},
    val onOpenPage: (place: Int, page: String) -> Unit = { _, _ -> },
)

private val KIND_ORDER = listOf("page", "chat", "needs", "plan", "command", "engine", "graphify", "artifact", "action")
private val KIND_LABEL = mapOf(
    "page" to "Screens", "chat" to "Chats", "needs" to "Needs", "plan" to "Plans", "command" to "Commands",
    "engine" to "Engines", "graphify" to "Graphify", "artifact" to "Artifacts", "action" to "More",
)

/** Shown when the daemon sends no text of its own. AUTO never answers a question (Filip 2026-12-23).
 *  Pinned by AutoTextTest. */
internal const val AUTO_CONFIRM_TEXT =
    "AUTO on allows every pending approval in this chat at once. Questions still wait for you."

private fun recentIds(ctx: Context): List<String> =
    ctx.getSharedPreferences("mc", Context.MODE_PRIVATE)
        .getString("palette_recent", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()

private fun rememberRecent(ctx: Context, id: String) {
    val next = (listOf(id) + recentIds(ctx).filter { it != id }).take(12)
    ctx.getSharedPreferences("mc", Context.MODE_PRIVATE).edit()
        .putString("palette_recent", next.joinToString("\n")).apply()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaletteSheet(nav: PaletteNav, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<PaletteItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingId by remember { mutableStateOf<String?>(null) }
    // Second steps: pick a chat for a command, or type its args / a queued message.
    var pickChatFor by remember { mutableStateOf<PaletteItem?>(null) }
    // AUTO-on confirm: daemon 409 auto_pending_confirm (count in the
    // detail) parks the run here until Filip explicitly confirms
    // allowing every pending approval, or cancels (questions keep waiting for him).
    var confirmFor by remember { mutableStateOf<Triple<PaletteItem, Map<String, Any?>, String>?>(null) }
    var argsFor by remember { mutableStateOf<Pair<PaletteItem, String>?>(null) }   // item to chatId
    var argsText by remember { mutableStateOf("") }
    var chats by remember { mutableStateOf<List<DeskChatSummary>?>(null) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(query) {
        if (query.isNotBlank()) delay(250)          // debounce; client ranking covers the gap
        loading = true
        when (val r = Palette.search(ctx, query.trim())) {
            is DeskResult.Ok -> { items = r.value; error = null }
            is DeskResult.NotConfigured ->
                error = "Palette is not set up yet: the Pi has no mc-desk relay configured."
            is DeskResult.Unauthorized -> nav.onLoggedOut()
            is DeskResult.Offline -> error = r.message
            is DeskResult.Cancelled -> error = r.reason
            is DeskResult.Error -> error = r.detail.ifBlank {
                if (r.status == 404) "This Pi/daemon does not offer the palette yet."
                else "Palette search failed: ${r.code} (${r.status})"
            }
        }
        loading = false
    }
    LaunchedEffect(pickChatFor) {
        if (pickChatFor != null && chats == null) {
            chats = when (val r = Desk.fetchChats(ctx)) {
                is DeskResult.Ok -> r.value
                is DeskResult.Unauthorized -> { nav.onLoggedOut(); emptyList() }
                else -> emptyList()
            }
        }
    }

    fun run(item: PaletteItem, params: Map<String, Any?>) {
        if (pendingId != null) return
        pendingId = item.id; notice = null            // instant pending feedback on the row
        scope.launch {
            when (val r = Palette.run(ctx, item.actionType, item.targetId, params)) {
                is DeskResult.Ok -> {
                    rememberRecent(ctx, item.id)
                    Toast.makeText(ctx, r.value.detail.ifBlank { "Done: ${item.title}" },
                        Toast.LENGTH_SHORT).show()
                    onClose()
                }
                is DeskResult.Unauthorized -> nav.onLoggedOut()
                is DeskResult.NotConfigured -> notice = "Palette is not set up on the Pi yet."
                is DeskResult.Offline -> notice = "${r.message} It may still have run."
                is DeskResult.Cancelled -> notice = r.reason
                is DeskResult.Error -> if (r.code == "auto_pending_confirm") {
                    confirmFor = Triple(item, params, r.detail)
                } else notice = r.detail.ifBlank {
                    "Not run: ${r.code} (${r.status})"
                }
            }
            pendingId = null
        }
    }

    fun tap(item: PaletteItem) {
        if (pendingId != null) return
        if (item.locked) {
            notice = "“${item.title}” needs a fingerprint (key/gate settings) - " +
                "the palette cannot run it."
            return
        }
        when (item.actionType) {
            "open_page" -> {
                nav.onOpenPage(item.param("place").toInt(), item.targetId); onClose()
            }
            "open_chat" -> {
                rememberRecent(ctx, item.id)
                nav.onOpenChat(item.param("chat_id").ifBlank { item.targetId }, item.title)
                onClose()
            }
            "open_needs" -> {
                rememberRecent(ctx, item.id)
                nav.onOpenNeeds(item.param("needs_id").ifBlank { item.targetId }); onClose()
            }
            "open_plan" -> {
                rememberRecent(ctx, item.id)
                nav.onOpenPlan(item.param("needs_id").ifBlank { item.targetId },
                    item.param("chat_id")); onClose()
            }
            "new_chat" -> {
                rememberRecent(ctx, item.id)
                nav.onNewChat(item.param("engine").ifBlank { item.targetId }, item.param("model"))
                onClose()
            }
            "open_artifacts" -> {
                rememberRecent(ctx, item.id)
                nav.onOpenArtifacts(item.param("chat_id").ifBlank { item.targetId }, item.title)
                onClose()
            }
            "open_graphify" -> {
                rememberRecent(ctx, item.id)
                nav.onOpenGraphify(item.param("path").ifBlank { item.title })
                onClose()
            }
            "open_capture", "open_extras", "open_timeline", "open_digest", "open_verify", "open_brainstorm", "open_devicelab",
            "open_advisor", "open_extensions", "open_agentbrowser", "open_habits",
            "open_ideas", "open_stage18", "open_final23" -> {
                rememberRecent(ctx, item.id)
                nav.onOpenExtras(); onClose()
            }
            "toggle_auto" -> {
                val auto = item.params["auto"] as? Boolean
                if (auto == null) notice = "The daemon did not say which AUTO state to set."
                else run(item, mapOf("auto" to auto))
            }
            "load_model" -> run(item, emptyMap())
            "run_command" -> {
                val chatId = item.param("chat_id")
                when {
                    chatId.isBlank() -> { pickChatFor = item; argsFor = null }
                    item.param("args_required") == "true" && item.param("args").isBlank() -> {
                        argsFor = item to chatId; argsText = ""
                    }
                    else -> run(item, buildMap {
                        put("chat_id", chatId)
                        if (item.param("args").isNotBlank()) put("args", item.param("args"))
                    })
                }
            }
            "queue_message" -> {
                val text = item.param("text")
                if (text.isBlank()) { argsFor = item to item.targetId; argsText = "" }
                else run(item, mapOf("text" to text))
            }
            else -> notice = "This palette action is not supported by the app yet."
        }
    }

    ModalBottomSheet(onDismissRequest = { if (pendingId == null) onClose() }, containerColor = Mc.Bg, modifier = Modifier.mcTag("mc-sheet-palette")) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Search", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                if (loading) CircularProgressIndicator(
                    Modifier.size(20.dp), color = Mc.Accent, strokeWidth = 2.dp)
                IconButton(onClick = onClose, modifier = Modifier.mcTag("mc-palette-close")) {
                    Icon(Icons.Filled.Close, "Close search", tint = Mc.Muted)
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it; notice = null },
                modifier = Modifier.mcTag("mc-palette-input").fillMaxWidth().focusRequester(focus),
                singleLine = true,
                placeholder = { Text("Chats, commands, needs, plans, Graphify…", color = Mc.Muted) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = Mc.Muted) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { query = "" }, modifier = Modifier.mcTag("mc-palette-clear")) {
                        Icon(Icons.Filled.Close, "Clear search", tint = Mc.Muted) } }
                } else null,
                shape = RoundedCornerShape(14.dp),
            )
            notice?.let {
                // Short only: a notice is never a wall of path/snippet text.
                Text(it, color = Mc.Warn, fontSize = 13.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            }
            error?.let {
                McCard(Modifier.padding(top = 10.dp)) {
                    Text(it, color = Mc.Bad, fontSize = 14.sp, maxLines = 3,
                        overflow = TextOverflow.Ellipsis)
                }
            }

            // AUTO-on confirm card: nothing has run yet.
            confirmFor?.let { (item, params, detail) ->
                McCard(Modifier.padding(top = 10.dp)) {
                    Text("Turn AUTO on?", color = Mc.Text, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text(detail.ifBlank { AUTO_CONFIRM_TEXT }, color = Mc.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    Row(Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val confirmed = params + ("confirm_pending" to true)
                            confirmFor = null
                            run(item, confirmed)
                        }, enabled = pendingId == null,
                            modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-palette-auto-confirm"),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Mc.Accent, contentColor = Mc.OnAccent)) {
                            Text("Allow all + AUTO on", maxLines = 1)
                        }
                        OutlinedButton(onClick = {
                            confirmFor = null
                            notice = "Cancelled - pending approvals left untouched."
                        }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-palette-auto-cancel"),
                            shape = RoundedCornerShape(12.dp)) { Text("Cancel", maxLines = 1) }
                    }
                }
            }

            // Second step: args / message text for one item.
            argsFor?.let { (item, chatId) ->
                McCard(Modifier.padding(top = 10.dp)) {
                    Text(item.title, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (item.actionType == "queue_message") "Message to queue in this chat"
                    else "Arguments for /${item.targetId}",
                        color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                    OutlinedTextField(value = argsText, onValueChange = { argsText = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).mcTag("mc-palette-args"),
                        placeholder = { Text(item.param("args_hint").ifBlank { "Type here…" },
                            color = Mc.Muted) },
                        shape = RoundedCornerShape(12.dp))
                    Row(Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val text = argsText.trim()
                            if (item.actionType == "queue_message")
                                run(item, mapOf("text" to text))
                            else run(item, buildMap {
                                put("chat_id", chatId)
                                if (text.isNotBlank()) put("args", text)
                            })
                        }, enabled = pendingId == null &&
                            (item.actionType != "queue_message" || argsText.isNotBlank()),
                            modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-palette-args-run"), shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Mc.Accent, contentColor = Mc.OnAccent)) {
                            if (pendingId == item.id) CircularProgressIndicator(
                                Modifier.size(16.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                            Text(if (pendingId == item.id) "Running…" else "Run", maxLines = 1)
                        }
                        OutlinedButton(onClick = { argsFor = null },
                            modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-palette-args-back"),
                            shape = RoundedCornerShape(12.dp)) { Text("Back", maxLines = 1) }
                    }
                }
            }

            // Second step: which chat a command runs in.
            pickChatFor?.let { item ->
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Run /${item.targetId} in…", color = Mc.Text, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { pickChatFor = null }, modifier = Modifier.mcTag("mc-palette-pick-back")) { Text("Back") }
                }
                val list = chats
                when {
                    list == null -> Text("Loading chats…", color = Mc.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 8.dp))
                    list.isEmpty() -> Text("No chats to run it in. Start one first.",
                        color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                    else -> Column(Modifier.verticalScroll(rememberScrollState())
                        .padding(top = 6.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        list.forEach { chat ->
                            McCard(onClick = {
                                pickChatFor = null
                                if (item.param("args_required") == "true" &&
                                    item.param("args").isBlank()) {
                                    argsFor = item to chat.id; argsText = ""
                                } else run(item, buildMap {
                                    put("chat_id", chat.id)
                                    if (item.param("args").isNotBlank())
                                        put("args", item.param("args"))
                                })
                            }) {
                                Text(chat.title.ifBlank { chat.id }, color = Mc.Text,
                                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(chat.engine, chat.model, chat.state)
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                    color = Mc.Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (pickChatFor == null && argsFor == null && confirmFor == null) {
                val recents = remember(items, query) { recentIds(ctx) }
                val ranked = remember(items, query, recents) {
                    val base = PhonePages.merge(PaletteFuzzy.rank(items, query), query)
                    if (query.isBlank() && recents.isNotEmpty())
                        base.sortedBy { recents.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                    else base
                }
                Column(Modifier.verticalScroll(rememberScrollState())
                    .padding(top = 10.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Chats the phone already knows, archived ones too: found here even when the PC's search leaves them out.
                    val own = if (query.isBlank()) emptyList() else DeskChatsCache.chats.orEmpty()
                        .filter { cz.filip.missioncontrol.data.DeskChatSections.matches(it, query) }
                    val ownIds = own.take(20).map { it.id }.toSet()
                    if (own.isNotEmpty()) {
                        Label("Your chats", Mc.Accent)
                        own.take(20).forEach { c ->
                            McCard(onClick = { nav.onOpenChat(c.id, c.title); onClose() }, modifier = Modifier.mcTag(keyedTag("mc-chats-found", c.id))) {
                                Text(c.title.ifBlank { c.id }, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(ProjectList.folderName(c.folder), if (c.archived) "archived" else ChatSplit.stateWord(c.state)).filter { it.isNotBlank() }.joinToString(" · "),
                                    color = Mc.Muted, fontSize = 13.sp, maxLines = 1)
                            }
                        }
                    }
                    if (!loading && ranked.isEmpty() && own.isEmpty() && error == null)
                        Text(if (query.isBlank())
                            "Nothing here yet. Chats, commands, needs, plans and Graphify hits will appear."
                        else "No matches for “$query”.",
                            color = Mc.Muted, fontSize = 14.sp)
                    // Groups ordered by their best-ranked item, not a fixed kind order:
                    // the strongest match's group comes first.
                    val orderedKinds = ranked.map { it.kind }.distinct()
                    orderedKinds.forEach { kind ->
                        val group = ranked.filter { it.kind == kind && !(it.kind == "chat" && it.param("chat_id").ifBlank { it.targetId } in ownIds) }
                        if (group.isNotEmpty()) {
                            Label(KIND_LABEL[kind] ?: kind, Mc.Accent)
                            group.forEach { item ->
                                PaletteRow(item, pending = pendingId == item.id,
                                    recent = query.isBlank() && item.id in recents,
                                    onTap = { tap(item) })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Graphify rows: basename first, folder second, snippet short - never the full path twice. */
private fun paletteTitle(item: PaletteItem): String {
    if (item.kind != "graphify") return item.title
    val path = item.param("path").ifBlank { item.title }
    return path.substringAfterLast('/').ifBlank { item.title }
}

private fun paletteSubtitle(item: PaletteItem): String {
    if (item.kind != "graphify") return item.subtitle
    val path = item.param("path").ifBlank { item.title }
    val folder = path.substringBeforeLast('/', "")
    val snippet = item.subtitle.replace(path, "").replace(item.title, "")
        .trim().trim('·', '-', '—', ':', ' ').take(120)
    return listOf(folder, snippet).filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
private fun PaletteRow(item: PaletteItem, pending: Boolean, recent: Boolean, onTap: () -> Unit) {
    McCard(onClick = onTap) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(paletteTitle(item), color = if (item.locked) Mc.Muted else Mc.Text,
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    if (recent) Text("recent", color = Mc.Accent, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                    if (item.locked) Text("fingerprint", color = Mc.Warn, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(50))
                            .background(Mc.WarnBg).padding(horizontal = 7.dp, vertical = 2.dp))
                }
                if (paletteSubtitle(item).isNotBlank())
                    Text(paletteSubtitle(item), color = Mc.Muted, fontSize = 13.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(10.dp))
            if (pending) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Mc.Accent, strokeWidth = 2.dp)
                Text("Running…", color = Mc.Accent, fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 3.dp))
            } else Text(actionLabel(item), color = Mc.Accent, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun actionLabel(item: PaletteItem): String = when (item.actionType) {
    "open_chat" -> "Open"
    "new_chat" -> "New chat"
    "open_needs", "open_plan" -> "Review"
    "open_artifacts" -> "Artifacts"
    "open_graphify" -> "Graphify"
    "toggle_auto" -> if (item.params["auto"] == true) "AUTO on" else "AUTO off"
    "load_model" -> "Load"
    "run_command" -> "Run"
    "queue_message" -> "Queue"
    else -> if (item.locked) "Locked" else ""
}
