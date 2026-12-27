package cz.filip.missioncontrol.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.Need
import cz.filip.missioncontrol.data.QuestionNeed
import cz.filip.missioncontrol.data.UnknownNeed

/** The space between two answer buttons, side by side or stacked. */
internal val ANSWER_GAP = 8.dp

/** One row of the "Needs you" card: a title with its age, what is asked, and its buttons. A tap opens the full card. */
@Composable
fun AskRow(title: String, age: String, tag: String, onOpen: () -> Unit, titleLines: Int = 1, onTitleCut: (Boolean) -> Unit = {},
           content: @Composable ColumnScope.() -> Unit) {
    HorizontalDivider(color = Mc.Border)
    Column(Modifier.fillMaxWidth().mcTag(tag).clickable(onClickLabel = "Open", onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = titleLines, overflow = TextOverflow.Ellipsis,
                onTextLayout = { onTitleCut(it.hasVisualOverflow) }, modifier = Modifier.weight(1f))
            if (age.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Text(age, color = Mc.Muted, fontSize = 12.sp, maxLines = 1) }
        }
        content()
    }
}

/** The hint on the left, the buttons on the right; large text puts the buttons under the hint. */
@Composable
fun AskFooter(hint: String, hintColor: androidx.compose.ui.graphics.Color = Mc.Muted, buttons: @Composable () -> Unit) {
    val below = chipsBelow(LocalDensity.current.fontScale)
    val words: @Composable (Modifier) -> Unit = { m -> Text(hint, color = hintColor, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = m) }
    val row: @Composable () -> Unit = { Row(horizontalArrangement = Arrangement.spacedBy(ANSWER_GAP), verticalAlignment = Alignment.CenterVertically) { buttons() } }
    if (below) {
        words(Modifier.padding(top = 4.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) { row() }
    } else Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        words(Modifier.weight(1f)); Spacer(Modifier.width(8.dp)); row()
    }
}

@Composable
fun AskNo(text: String, tag: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = modifier.heightIn(min = 48.dp).mcTag(tag)) { Text(text, color = Mc.Text) }

@Composable
fun AskYes(text: String, tag: String, enabled: Boolean, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
        modifier = Modifier.heightIn(min = 48.dp).mcTag(tag)) { Text(text) }

/** A question a row can answer with one tap: one question, one choice, few options. */
internal fun rowChoices(q: QuestionNeed): List<String> {
    val one = q.questions.singleOrNull() ?: return emptyList()
    return if (one.multiSelect || one.options.size !in 1..4) emptyList() else one.options.map { it.label }
}

/** "3 min", "2 h": the age beside a row's title. */
internal fun shortAge(created: String?, nowSec: Long = System.currentTimeMillis() / 1000): String =
    NeedsLogic.relTime(created, nowSec).removeSuffix(" ago").let { if (it == "just now") "now" else it }

/** One thing that waits, short. [live] false: a remembered list, shown without working buttons until a fresh answer arrives. */
@Composable
fun NeedRow(n: Need, st: CardState, onOpen: () -> Unit, onAllow: () -> Unit, onDeny: () -> Unit, onStartAgain: () -> Unit = {},
            onDismiss: () -> Unit = {}, onPick: (String) -> Unit = {}, live: Boolean = true) {
    val stopped = NeedsLogic.isStopped(n)
    val approval = (n as? ApprovalNeed)?.takeIf { NeedsLogic.answerable(it) }
    val question = (n as? QuestionNeed)?.takeIf { NeedsLogic.answerable(it) }
    val unknown = n as? UnknownNeed
    val preview = approval?.let { remember(it.input) { NeedsLogic.inputSummary(it.input) } }.orEmpty()
    // Allow and the options sit on the row only when the row shows the whole request; unmeasured counts as cut.
    var cut by remember(n.id, preview) { mutableStateOf(true) }
    val decided = DecidedCards.label(decidedKey("need", n.approvalId))
    val open = !st.waiting && decided == null
    val enabled = live && st.busy == null
    val title = n.chatTitle.ifBlank { NeedsLogic.cardLabel(n) }
    AskRow(title, shortAge(n.createdAt), keyedTag("mc-home-row", n.id), onOpen) {
        if (approval != null) {
            val offer = NeedsLogic.rowOffer(approval.input)
            val whole = !cut && offer.allow
            if (preview.isNotEmpty()) Text(wholeDrive(preview), color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                maxLines = 2, overflow = TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow }, modifier = Modifier.padding(top = 2.dp))
            val hint = when {
                !whole -> "Too long to show: read it first"
                offer.more -> "${toolShort(n.tool)}: more in the request, tap to read"
                else -> listOf(toolShort(n.tool), wholeDrive(n.folder)).filter { it.isNotBlank() }.joinToString(" · ")
            }
            AskFooter(hint, if (whole && !offer.more) Mc.Muted else Mc.Warn) {
                if (open) {
                    AskNo("Deny", keyedTag("mc-home-deny", n.approvalId), enabled, onClick = onDeny)
                    AskYes(st.busy ?: if (whole) "Allow" else "Read", keyedTag("mc-home-allow", n.approvalId), enabled || !whole,
                        if (whole) onAllow else onOpen)
                }
            }
        } else if (question != null) {
            var questionCut by remember(n.id) { mutableStateOf(true) }
            Text(question.questions.firstOrNull()?.question.orEmpty(), color = Mc.Text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { questionCut = it.hasVisualOverflow }, modifier = Modifier.padding(top = 2.dp))
            val choices = rowChoices(question)
            if (open && choices.isNotEmpty() && !questionCut) {
                Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(ANSWER_GAP)) {
                    choices.forEach { c -> AskNo(c, keyedTag("mc-home-choice", n.approvalId + "-" + c), enabled, Modifier.fillMaxWidth()) { onPick(c) } }
                }
            } else if (open) AskFooter(if (question.questions.size > 1) "${question.questions.size} questions" else "") {
                AskYes(st.busy ?: "Answer", keyedTag("mc-home-answer", n.approvalId), true, onOpen)
            }
        } else {
            val words = if (stopped) NeedsLogic.STOPPED_TITLE else unknown?.subject.orEmpty()
            val more = unknown?.let { if (stopped) it.note else it.detail }.orEmpty()
            val kind = if (n.expired) "Expired" else NeedsLogic.cardLabel(n)
            Text(kind, color = if (n.expired) Mc.Muted else Mc.Bad, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))
            val hint = listOf(words, more).filter { it.isNotBlank() }.joinToString(": ").ifBlank { "Tap to read it." }
            AskFooter(hint) {
                // A sent one stays without its button until the list no longer has the row.
                if (stopped && (st.note == null || st.noteIsError)) AskNo(st.busy ?: "Start again", keyedTag("mc-home-start-again", n.chatId), enabled, onClick = onStartAgain)
                if (NeedsLogic.dismissible(n)) AskNo(st.busy ?: "Dismiss", keyedTag("mc-home-dismiss", n.id), enabled, onClick = onDismiss)
            }
        }
        st.note?.let { Text(it, color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
        if (st.waiting) Text("Waiting to send: open to retry.", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        else if (decided != null) Text(decided, color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
