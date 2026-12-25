package cz.filip.missioncontrol.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Need
import cz.filip.missioncontrol.data.QuestionNeed
import cz.filip.missioncontrol.data.UnknownNeed
import kotlinx.coroutines.delay

/** One thing that waits, short: kind and age, what it is, and its buttons. Tapping it opens the full card. */
@Composable
fun NeedRow(n: Need, st: CardState, onOpen: () -> Unit, onAllow: () -> Unit, onDeny: () -> Unit) {
    val approval = (n as? ApprovalNeed)?.takeIf { NeedsLogic.answerable(it) }
    val question = (n as? QuestionNeed)?.takeIf { NeedsLogic.answerable(it) }
    val preview = approval?.let { remember(it.input) { NeedsLogic.inputSummary(it.input) } }.orEmpty()
    // Allow sits on the row only when the row shows the whole request; otherwise the card has to be opened.
    var cut by remember(n.id, preview) { mutableStateOf(true) }
    val tool = toolShort(n.tool)
    McCard(onClick = onOpen, modifier = Modifier.mcTag(keyedTag("mc-home-row", n.id))) {
        Label(listOf(NeedsLogic.cardLabel(n.kind), tool, NeedsLogic.relTime(n.createdAt)).filter { it.isNotBlank() }.joinToString(" · "), Mc.Warn)
        val title = question?.questions?.firstOrNull()?.question
            ?: (n as? UnknownNeed)?.subject?.takeIf { it.isNotBlank() } ?: n.chatTitle
        if (title.isNotBlank()) Text(title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (preview.isNotEmpty()) Text(wholeDrive(preview), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
            maxLines = 4, overflow = TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow }, modifier = Modifier.padding(top = 4.dp))
        if (approval != null && n.folder.isNotBlank()) Text(wholeDrive(n.folder), color = Mc.Muted, fontSize = 12.sp,
            fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (title != n.chatTitle && n.chatTitle.isNotBlank()) Text("in ${n.chatTitle}", color = Mc.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        st.note?.let { Text(it, color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
        val decided = DecidedCards.label(decidedKey("need", n.approvalId))
        when {
            st.waiting -> Text("Waiting to send: open to retry.", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            decided != null -> Text(decided, color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            approval != null -> {
                val whole = preview.isNotEmpty() && !cut && "truncated: full input not shown" !in approval.input
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onDeny, enabled = st.busy == null, modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-deny", n.approvalId))) {
                        Text("Deny", color = Mc.Text)
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = if (whole) onAllow else onOpen, enabled = st.busy == null,
                        colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                        modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-allow", n.approvalId))) {
                        Text(st.busy ?: if (whole) "Allow once" else "Read all")
                    }
                }
            }
            question != null -> Button(onClick = onOpen, colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp).mcTag(keyedTag("mc-home-answer", n.approvalId))) { Text("Answer") }
        }
    }
}

private val runningStates = setOf("working", "running", "busy")

/** Under what waits: the mc-desk chats that are working now. */
@Composable
fun RunningNow(onOpen: (DeskChatSummary) -> Unit) {
    val ctx = LocalContext.current
    var chats by remember { mutableStateOf(DeskChatsCache.chats) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) {
        while (resumed) {
            when (val r = Desk.fetchChats(ctx)) {
                is DeskResult.Ok -> chats = r.value
                is DeskResult.NotConfigured -> chats = null
                else -> {}
            }
            delay(10_000)
        }
    }
    val all = chats ?: return
    val running = all.filter { !it.archived && it.state.lowercase() in runningStates }
    Label("Running now · ${running.size}")
    if (running.isEmpty()) Text("Nothing is running.", color = Mc.Muted, fontSize = 14.sp)
    running.forEach { c ->
        McCard(onClick = { onOpen(c) }, modifier = Modifier.mcTag(keyedTag("mc-home-running", c.id))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.title.ifBlank { c.folder }, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(shortModel(c.model).ifBlank { c.engine }, c.contextPct?.let { "$it% context" }.orEmpty(), if (c.auto) "AUTO" else "")
                        .filter { it.isNotBlank() }.joinToString(" · "), color = Mc.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Text("●", color = Mc.Good, fontSize = 14.sp)
            }
        }
    }
}
