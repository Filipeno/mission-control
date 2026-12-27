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

/** Last fetched chat list, kept across chat open/back so returning never flashes a loading/old list. */
object DeskChatsCache { var chats: List<DeskChatSummary>? = null; var hidden: Boolean = false }

/** The context chip: every number mc-desk reports, not only a high one. */
internal fun ctxLabel(pct: Int): String = "ctx $pct%"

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
