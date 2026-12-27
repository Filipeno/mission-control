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
import androidx.compose.ui.platform.LocalDensity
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
fun NeedRow(n: Need, st: CardState, onOpen: () -> Unit, onAllow: () -> Unit, onDeny: () -> Unit, onStartAgain: () -> Unit = {},
            onDismiss: () -> Unit = {}) {
    val stopped = NeedsLogic.isStopped(n)
    val approval = (n as? ApprovalNeed)?.takeIf { NeedsLogic.answerable(it) }
    val question = (n as? QuestionNeed)?.takeIf { NeedsLogic.answerable(it) }
    val preview = approval?.let { remember(it.input) { NeedsLogic.inputSummary(it.input) } }.orEmpty()
    // Allow sits on the row only when the row shows the whole request; otherwise the card has to be opened.
    var cut by remember(n.id, preview) { mutableStateOf(true) }
    val tool = if (question != null) "" else toolShort(n.tool)
    val pad = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp)
    McCard(onClick = onOpen, modifier = Modifier.mcTag(keyedTag("mc-home-row", n.id))) {
        Label(listOf(NeedsLogic.cardLabel(n), tool, NeedsLogic.relTime(n.createdAt)).filter { it.isNotBlank() }.joinToString(" · "), if (stopped) Mc.Bad else Mc.Warn)
        val decided = DecidedCards.label(decidedKey("need", n.approvalId))
        val open = !st.waiting && decided == null
        // Large system text: the two buttons would squeeze the command into a column that breaks words.
        val buttonsBelow = chipsBelow(LocalDensity.current.fontScale)
        val buttons: @Composable () -> Unit = {
            if (open && approval != null) {
                val whole = !cut && NeedsLogic.rowOffer(approval.input).allow
                OutlinedButton(onClick = onDeny, enabled = st.busy == null, contentPadding = pad,
                    modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-deny", n.approvalId))) { Text("Deny", color = Mc.Text) }
                Spacer(Modifier.width(6.dp))
                Button(onClick = if (whole) onAllow else onOpen, enabled = st.busy == null, contentPadding = pad,
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-allow", n.approvalId))) {
                    Text(st.busy ?: if (whole) "Allow" else "Read")
                }
            }
        }
        // The text on the left, what one tap can do on the right (below it with large text). The chat's name is the heading above.
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val title = if (stopped) NeedsLogic.STOPPED_TITLE else question?.questions?.firstOrNull()?.question ?: (n as? UnknownNeed)?.subject.orEmpty()
                if (title.isNotBlank()) Text(title, color = Mc.Text, fontSize = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (preview.isNotEmpty()) Text(wholeDrive(preview), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                    maxLines = 4, overflow = TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow })
                (n as? UnknownNeed)?.let { if (stopped) it.note else it.detail }?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = Mc.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (approval != null && NeedsLogic.rowOffer(approval.input).more) Text("More in the request: tap to read", color = Mc.Warn, fontSize = 12.sp)
                if (approval != null && n.folder.isNotBlank()) Text(wholeDrive(n.folder), color = Mc.Muted, fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (title.isBlank() && preview.isEmpty() && (n as? UnknownNeed)?.detail.isNullOrBlank()) Text("Tap to read it.", color = Mc.Muted, fontSize = 14.sp)
            }
            if (!buttonsBelow) { Spacer(Modifier.width(8.dp)); buttons() }
            // A sent one stays without its button until the list no longer has the row.
            if (stopped && (st.note == null || st.noteIsError)) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onStartAgain, enabled = st.busy == null, contentPadding = pad,
                    modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-start-again", n.chatId))) {
                    Text(st.busy ?: "Start again", color = Mc.Text)
                }
            }
            if (NeedsLogic.dismissible(n)) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onDismiss, enabled = st.busy == null, contentPadding = pad,
                    modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-dismiss", n.id))) {
                    Text(st.busy ?: "Dismiss", color = Mc.Text)
                }
            }
            if (open && question != null) {
                Spacer(Modifier.width(8.dp))
                Button(onClick = onOpen, contentPadding = pad, colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-home-answer", n.approvalId))) { Text("Answer") }
            }
        }
        if (buttonsBelow && open && approval != null) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) { buttons() }
        }
        st.note?.let { Text(it, color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
        if (st.waiting) Text("Waiting to send: open to retry.", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        else if (decided != null) Text(decided, color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

private val runningStates = setOf("working", "running", "busy")

/** Under what waits: the mc-desk chats that are working now. */
@Composable
fun RunningNow(onOpen: (DeskChatSummary) -> Unit) {
    val ctx = LocalContext.current
    var chats by remember { mutableStateOf(DeskChatsCache.chats) }
    var unreachable by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) {
        while (resumed) {
            when (val r = Desk.fetchChats(ctx)) {
                is DeskResult.Ok -> { chats = r.value; unreachable = false }
                is DeskResult.NotConfigured -> chats = null
                else -> unreachable = true
            }
            delay(10_000)
        }
    }
    if (unreachable) {   // an old list, or none, says nothing about now
        Label("Chats working now · unknown")
        Text("Mission Control on the PC is not answering.", color = Mc.Muted, fontSize = 14.sp)
        return
    }
    val all = chats ?: return
    val running = all.filter { !it.archived && it.state.lowercase() in runningStates }
    // Only mc-desk's own chats are known here (not headless jobs or other apps' agents): say exactly that.
    Label("Chats working now · ${running.size}")
    if (running.isEmpty()) Text("No Mission Control chat is working.", color = Mc.Muted, fontSize = 14.sp)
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
