package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The mc-desk chats in the Chats tab (Variant C, Filip 2026-12-18): compact cards, tap opens the
 * chat, AUTO shows as a badge only — the toggle lives inside the open chat ([DeskAutoToggle]).
 * Rows arrive most recently used first (DeskParse.chats). The list refreshes itself while the tab
 * is open. Hidden entirely when the Pi has no mc-desk relay configured (the New chat sheet
 * explains that case).
 */
/** Last fetched chat list, kept across chat open/back so returning never flashes a loading/old list. */
object DeskChatsCache { var chats: List<DeskChatSummary>? = null; var hidden: Boolean = false }

@Composable
fun DeskChatsSection(onOpen: (DeskChatSummary) -> Unit, weekPct: Int? = null) {
    val ctx = LocalContext.current
    var chats by remember { mutableStateOf(DeskChatsCache.chats ?: decodeDeskChats(Store.deskChats(ctx)).also { DeskChatsCache.chats = it }) }
    var hidden by remember { mutableStateOf(DeskChatsCache.hidden) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        when (val r = Desk.fetchChats(ctx)) {
            is DeskResult.Ok -> { chats = r.value; DeskChatsCache.chats = r.value; DeskChatsCache.hidden = false; Store.setDeskChats(ctx, encodeDeskChats(r.value)); hidden = false; error = null }
            is DeskResult.NotConfigured -> { hidden = true; DeskChatsCache.hidden = true; DeskChatsCache.chats = null; Store.setDeskChats(ctx, "") }
            is DeskResult.Unauthorized -> error = "The login has expired. Log in again in Settings."
            is DeskResult.Offline -> if (chats != null) error = r.message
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

    if (hidden) return
    val all = chats.orEmpty()
    StatStrip(listOf(
        workingCount(all.map { it.state }).toString() to "working",
        needsBadge().toString() to "needs",
        all.size.toString() to "sessions",
        (weekPct?.let { "$it%" } ?: "—") to "week",
    ))
    Label("Recent · last used first")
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
        rows.isEmpty() -> Text("No mc-desk chats yet. Start one with New chat.", color = Mc.Muted, fontSize = 14.sp)
        else -> rows.forEach { chat ->
            McCard(onClick = { onOpen(chat) }) {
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
                        Text(chat.title.ifBlank { chat.engine.ifBlank { chat.id } }, color = Mc.Text, fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = listOf(chat.model.ifBlank { chat.engine }, chat.state,
                            NeedsLogic.relTime(chat.lastActivity),
                            chat.queueCount?.takeIf { it > 0 }?.let { "queued $it" } ?: "")
                            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        if (sub.isNotBlank()) Text(sub, color = Mc.Muted, fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    chat.contextPct?.let { pct ->
                        Spacer(Modifier.width(8.dp))
                        Text("ctx $pct%", color = if (pct >= 85) Mc.Bad else if (pct >= 65) Mc.Warn else Mc.Accent,
                            fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                            modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(Mc.AccentBg)
                                .padding(horizontal = 7.dp, vertical = 4.dp))
                    }
                    if (chat.auto) {
                        Spacer(Modifier.width(8.dp))
                        val working = chat.state.lowercase() in setOf("working", "running", "busy")
                        Text("AUTO", color = if (working) Mc.OnAccent else Mc.Accent, fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                            modifier = Modifier.clip(RoundedCornerShape(5.dp))
                                .background(if (working) Mc.Accent else Mc.AccentBg)
                                .padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("›", color = Mc.Muted, fontSize = 18.sp, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * AUTO pill inside an open mc-desk chat header (Variant A, compact). AUTO on means the chat auto-allows its tool approvals
 * and answers its own questions, so it can run overnight without babysitting. Turning AUTO on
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
                .clickable(enabled = target == null) { toggle(!shownAuto) }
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
