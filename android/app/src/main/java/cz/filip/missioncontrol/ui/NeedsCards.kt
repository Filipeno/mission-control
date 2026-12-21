package cz.filip.missioncontrol.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.Need
import cz.filip.missioncontrol.data.QuestionNeed

/**
 * What a card shows besides its content: the pending tap (verb + side, shown in its button,
 * D09), whether a decided tap waits for a retry, and a note line. [busy] is the verb.
 */
class CardState(val busy: String? = null, val pendingSide: PendingSide? = null,
                val waiting: Boolean = false, val note: String? = null, val noteIsError: Boolean = true) {
    val pending: CardPending? get() = busy?.let { CardPending(it, pendingSide ?: PendingSide.Allow) }
}

@Composable
private fun CardFrame(highlight: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    McCard(modifier = Modifier.border(if (highlight) 2.dp else 1.dp, if (highlight) Mc.Accent else Mc.WarnBorder, RoundedCornerShape(18.dp)), content = content)
}

@Composable
private fun Where(n: Need) {
    val age = NeedsLogic.relTime(n.createdAt)
    Text(n.chatTitle.ifBlank { "Chat" } + if (age.isNotEmpty()) " · $age" else "", color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    if (n.folder.isNotBlank()) Text(n.folder, color = Mc.Muted, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun StateLine(st: CardState, onRetry: () -> Unit) {
    st.note?.let { Text(it, color = if (st.noteIsError) Mc.Warn else Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
    if (st.waiting) {
        Text("Waiting to send: kept on this phone, sent once only.", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        OutlinedButton(onClick = onRetry, enabled = st.busy == null, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Mc.NavIdle),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Mc.Text), modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp).mcTag("mc-needs-retry")) {
            if (st.busy != null) {
                androidx.compose.material3.CircularProgressIndicator(
                    Modifier.padding(end = 8.dp).size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
            }
            Text(st.busy ?: "Retry", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** An approval: Allow once and Deny at opposite ends, "Always for this folder" alone below (only when canAlways). */
@Composable
fun NeedApprovalCard(n: ApprovalNeed, st: CardState, highlight: Boolean,
                     onAllow: () -> Unit, onDeny: (String) -> Unit, onAlways: () -> Unit, onRetry: () -> Unit) {
    var reasonOpen by rememberSaveable(n.id) { mutableStateOf(false) }
    var reason by rememberSaveable(n.id) { mutableStateOf("") }
    val locked = st.busy != null || st.waiting
    val decided = DecidedCards.label(decidedKey("need", n.approvalId))
    CardFrame(highlight) {
        Label("Approval · ${cz.filip.missioncontrol.ui.toolShort(n.tool)}", Mc.Warn)
        Where(n)
        if (n.input.isNotBlank()) CodeBox(n.input)
        StateLine(st, onRetry)
        if (st.waiting) return@CardFrame   // decided, kept on the phone: Retry above is the action
        if (reasonOpen) {
            OutlinedTextField(value = reason, onValueChange = { reason = it.take(1000) }, enabled = !locked,
                label = { Text("Reason for Claude (optional)") },
                minLines = 2, maxLines = 4, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 10.dp).mcTag("mc-needs-reason"))
        } else TextButton(onClick = { reasonOpen = true }, enabled = !locked && decided == null,
            modifier = Modifier.heightIn(min = 48.dp).padding(top = 4.dp).mcTag("mc-needs-add-reason")) {
            Text("Add a reason to deny", color = Mc.Muted, fontSize = 14.sp)
        }
        Spacer(Modifier.padding(top = 6.dp))
        // Deny left outlined / Allow right primary, Always alone below (D01); pending shows
        // spinner + verb in the tapped button, both sides disabled (D09).
        ApprovalFooter(
            tagKey = n.approvalId,
            denyLabel = "Deny", allowLabel = "Allow once",
            pending = st.pending,
            decidedLabel = decided,
            onDeny = { onDeny(reason.trim()) }, onAllow = onAllow,
            alwaysLabel = if (n.canAlways) "Always for this folder" else null,
            onAlways = onAlways,
        )
        if (n.canAlways && decided == null) {
            Text("${cz.filip.missioncontrol.ui.toolShort(n.tool)} in ${n.folder}", color = Mc.Muted, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** A question: radio (single) or checkboxes (multi) with descriptions, an Other text, Send and Skip. */
@Composable
fun NeedQuestionCard(n: QuestionNeed, st: CardState, highlight: Boolean,
                     onSend: (Map<String, List<String>>, Map<String, String>) -> Unit, onSkip: () -> Unit, onRetry: () -> Unit) {
    var pickedRaw by rememberSaveable(n.id) { mutableStateOf("") }
    var otherRaw by rememberSaveable(n.id) { mutableStateOf("") }
    val picked = decodePicks(pickedRaw)
    val other = decodeOther(otherRaw)
    fun setPicked(q: String, labels: Set<String>?) {
        pickedRaw = encodePicks(if (labels == null) picked - q else picked + (q to labels))
    }
    fun setOther(q: String, text: String?) {
        otherRaw = encodeOther(if (text == null) other - q else other + (q to text))
    }
    val locked = st.busy != null || st.waiting
    val decided = DecidedCards.label(decidedKey("need", n.approvalId))
    CardFrame(highlight) {
        Label("Question", Mc.Warn)
        Where(n)
        n.questions.forEach { q ->
            if (q.header.isNotBlank()) Text(q.header.uppercase(), color = Mc.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            Text(q.question, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            if (q.multiSelect) Text("Pick any", color = Mc.Muted, fontSize = 12.sp)
            q.options.forEach { o ->
                val sel = o.label in (picked[q.question] ?: emptySet())
                val change = {
                    if (!locked && decided == null) {
                        setPicked(q.question, NeedsLogic.toggle(picked[q.question] ?: emptySet(), o.label, q.multiSelect))
                        if (!q.multiSelect) setOther(q.question, null)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).then(
                        if (q.multiSelect) Modifier.toggleable(value = sel, enabled = !locked && decided == null, role = Role.Checkbox, onValueChange = { change() })
                        else Modifier.selectable(selected = sel, enabled = !locked && decided == null, role = Role.RadioButton, onClick = { change() })
                    ).padding(vertical = 2.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (q.multiSelect) Checkbox(checked = sel, onCheckedChange = null, modifier = Modifier.padding(top = 10.dp, end = 10.dp).mcTag(keyedTag("mc-needs-option", n.id + "-" + o.label)),
                        colors = CheckboxDefaults.colors(checkedColor = Mc.Accent, checkmarkColor = Mc.OnAccent, uncheckedColor = Mc.Muted))
                    else RadioButton(selected = sel, onClick = null, modifier = Modifier.padding(top = 10.dp, end = 10.dp).mcTag(keyedTag("mc-needs-option", n.id + "-" + o.label)),
                        colors = RadioButtonDefaults.colors(selectedColor = Mc.Accent, unselectedColor = Mc.Muted))
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(o.label, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (o.description.isNotBlank()) Text(o.description, color = Mc.Muted, fontSize = 13.sp)
                    }
                }
            }
            OutlinedTextField(value = other[q.question] ?: "", enabled = !locked && decided == null,
                onValueChange = { setOther(q.question, it.take(1000)); if (!q.multiSelect && it.isNotBlank()) setPicked(q.question, null) },
                label = { Text("Other…") }, maxLines = 4, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp).mcTag("mc-needs-other"))
        }
        StateLine(st, onRetry)
        if (st.waiting) return@CardFrame
        Spacer(Modifier.padding(top = 10.dp))
        val ready = NeedsLogic.questionReady(n, picked, other)
        // Skip left outlined / Send right primary (D01), pending verb in the tapped button (D09).
        ApprovalFooter(
            tagKey = n.approvalId,
            denyLabel = "Skip", allowLabel = "Send",
            pending = st.pending,
            decidedLabel = decided,
            allowEnabled = ready,
            onDeny = onSkip,
            onAllow = { onSend(NeedsLogic.answersFor(n, picked), NeedsLogic.otherFor(n, other)) },
        )
    }
}

/** A row this phone cannot answer (a PC/desktop gate shown for the count, or a kind the app does not know). */
@Composable
fun NeedInfoCard(n: Need) {
    McCard {
        Label("${n.kind.replaceFirstChar { it.uppercase() }} · ${cz.filip.missioncontrol.ui.toolShort(n.tool)}", Mc.Muted)
        Where(n)
        Text(if (n.expired) "Expired: it can no longer be answered." else "Answer this one on the PC.", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
