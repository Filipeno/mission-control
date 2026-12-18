package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.fragment.app.FragmentActivity
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The mc-desk chats in the Chats tab, each with its AUTO state and toggle. AUTO on means the chat
 * auto-allows its tool approvals and answers its own questions, so it can run overnight without
 * babysitting. Turning AUTO on asks for one fingerprint (tier H); turning it off needs none (tier 0),
 * so disarming is one tap. The list refreshes itself while the tab is open; a pending toggle keeps
 * showing its target state (instant feedback) until mc-pi confirms or refuses it.
 * Hidden entirely when the Pi has no mc-desk relay configured (the New chat sheet explains that case).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeskChatsSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var chats by remember { mutableStateOf<List<DeskChatSummary>?>(null) }
    var hidden by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // chat id -> the AUTO state being switched to right now; the row shows it at once, switch disabled.
    var pending by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    suspend fun refresh() {
        when (val r = Desk.fetchChats(ctx)) {
            is DeskResult.Ok -> { chats = r.value; hidden = false; error = null }
            is DeskResult.NotConfigured -> hidden = true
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

    fun toggle(chat: DeskChatSummary, auto: Boolean) {
        if (chat.id in pending) return
        val act = ctx as? FragmentActivity
        if (act == null) { error = "No activity to ask for a fingerprint."; return }
        pending = pending + (chat.id to auto)   // instant pending feedback, before prompt + request
        error = null
        val title = chat.title.ifBlank { chat.engine.ifBlank { chat.id } }
        scope.launch {
            try {
                when (val r = Desk.setChatAuto(act, chat.id, auto, "AUTO ${if (auto) "on" else "off"} · $title".take(60))) {
                    is DeskResult.Ok -> {
                        chats = chats?.map { if (it.id == chat.id) it.withAuto(r.value.auto) else it }
                        Toast.makeText(ctx, "AUTO ${if (r.value.auto) "on" else "off"}: $title", Toast.LENGTH_SHORT).show()
                    }
                    is DeskResult.Cancelled -> error = r.reason
                    is DeskResult.NotConfigured -> hidden = true
                    is DeskResult.Unauthorized -> error = "The login has expired. Log in again in Settings."
                    // A lost answer may still have landed: refresh shows the real state instead of guessing.
                    is DeskResult.Offline -> { error = "${r.message} AUTO may still have switched; the list shows the real state."; refresh() }
                    is DeskResult.Error -> { error = r.detail.ifBlank { "AUTO not switched: ${r.code} (${r.status})" }; refresh() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "AUTO not switched: ${e.message}"
            } finally {
                pending = pending - chat.id
            }
        }
    }

    if (hidden) return
    Label("mc-desk chats")
    error?.let { Text(it, color = Mc.Bad, fontSize = 13.sp) }
    val rows = chats
    when {
        rows == null -> if (error == null) Text("Loading mc-desk chats…", color = Mc.Muted, fontSize = 14.sp)
        rows.isEmpty() -> Text("No mc-desk chats yet. Start one with New chat.", color = Mc.Muted, fontSize = 14.sp)
        else -> rows.forEach { chat ->
            val target = pending[chat.id]
            val shownAuto = target ?: chat.auto
            McCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(chat.title.ifBlank { chat.engine.ifBlank { chat.id } }, color = Mc.Text, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = listOf(chat.engine, chat.model, chat.state, chat.folder)
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        if (sub.isNotBlank()) Text(sub, color = Mc.Muted, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (shownAuto && target == null) {
                        Spacer(Modifier.width(8.dp))
                        Text("AUTO", color = Mc.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Mc.Accent)
                                .padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (target != null) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            when {
                                target == true -> "Turning AUTO on…"
                                target == false -> "Turning AUTO off…"
                                shownAuto -> "AUTO on: approvals allowed automatically"
                                else -> "AUTO off"
                            },
                            color = if (shownAuto) Mc.Text else Mc.Muted, fontSize = 13.sp,
                            fontWeight = if (shownAuto) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = shownAuto,
                            onCheckedChange = { toggle(chat, it) },
                            enabled = target == null,
                            colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent),
                        )
                    }
                }
            }
        }
    }
}
