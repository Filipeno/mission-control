package cz.filip.missioncontrol.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

/** What a card shows besides its content: one line of progress or trouble, and whether a decided tap waits for a retry. */
class CardState(val busy: String? = null, val waiting: Boolean = false, val note: String? = null, val noteIsError: Boolean = true)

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
    st.busy?.let { Text(it, color = Mc.Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp)) }
    st.note?.let { Text(it, color = if (st.noteIsError) Mc.Warn else Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
    if (st.waiting && st.busy == null) {
        Text("Waiting to send: kept on this phone, sent once only.", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Mc.NavIdle),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Mc.Text), modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp)) {
            Text("Retry", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** An approval: Allow once and Deny at opposite ends, "Always for this folder" alone below (only when canAlways). */
@Composable
fun NeedApprovalCard(n: ApprovalNeed, st: CardState, highlight: Boolean,
                     onAllow: () -> Unit, onDeny: (String) -> Unit, onAlways: () -> Unit, onRetry: () -> Unit) {
    var reasonOpen by remember(n.id) { mutableStateOf(false) }
    var reason by remember(n.id) { mutableStateOf("") }
    val locked = st.busy != null || st.waiting
    CardFrame(highlight) {
        Label("Approval · ${cz.filip.missioncontrol.ui.toolShort(n.tool)}", Mc.Warn)
        Where(n)
        if (n.input.isNotBlank()) CodeBox(n.input)
        StateLine(st, onRetry)
        if (locked) return@CardFrame
        if (reasonOpen) {
            OutlinedTextField(value = reason, onValueChange = { reason = it.take(1000) }, label = { Text("Reason for Claude (optional)") },
                minLines = 2, maxLines = 4, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        } else TextButton(onClick = { reasonOpen = true }, modifier = Modifier.heightIn(min = 44.dp).padding(top = 4.dp)) {
            Text("Add a reason to deny", color = Mc.Muted, fontSize = 14.sp)
        }
        Spacer(Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DarkBtn("Deny", Modifier.weight(1f), outlined = true) { onDeny(reason.trim()) }
            Spacer(Modifier.weight(0.12f))
            PrimaryButton("Allow once", Modifier.weight(1f), onClick = onAllow)
        }
        if (n.canAlways) {
            Spacer(Modifier.padding(top = 12.dp))
            DarkBtn("Always for this folder", Modifier.fillMaxWidth(), onClick = onAlways)
            Text("${cz.filip.missioncontrol.ui.toolShort(n.tool)} in ${n.folder}", color = Mc.Muted, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** A question: radio (single) or checkboxes (multi) with descriptions, an Other text, Send and Skip. */
@Composable
fun NeedQuestionCard(n: QuestionNeed, st: CardState, highlight: Boolean,
                     onSend: (Map<String, List<String>>, Map<String, String>) -> Unit, onSkip: () -> Unit, onRetry: () -> Unit) {
    val picked = remember(n.id) { mutableStateMapOf<String, Set<String>>() }
    val other = remember(n.id) { mutableStateMapOf<String, String>() }
    val locked = st.busy != null || st.waiting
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
                    if (!locked) {
                        picked[q.question] = NeedsLogic.toggle(picked[q.question] ?: emptySet(), o.label, q.multiSelect)
                        if (!q.multiSelect) other.remove(q.question)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).then(
                        if (q.multiSelect) Modifier.toggleable(value = sel, role = Role.Checkbox, onValueChange = { change() })
                        else Modifier.selectable(selected = sel, role = Role.RadioButton, onClick = { change() })
                    ).padding(vertical = 2.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (q.multiSelect) Checkbox(checked = sel, onCheckedChange = null, modifier = Modifier.padding(top = 10.dp, end = 10.dp),
                        colors = CheckboxDefaults.colors(checkedColor = Mc.Accent, checkmarkColor = Mc.OnAccent, uncheckedColor = Mc.Muted))
                    else RadioButton(selected = sel, onClick = null, modifier = Modifier.padding(top = 10.dp, end = 10.dp),
                        colors = RadioButtonDefaults.colors(selectedColor = Mc.Accent, unselectedColor = Mc.Muted))
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(o.label, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (o.description.isNotBlank()) Text(o.description, color = Mc.Muted, fontSize = 13.sp)
                    }
                }
            }
            OutlinedTextField(value = other[q.question] ?: "", enabled = !locked,
                onValueChange = { other[q.question] = it.take(1000); if (!q.multiSelect && it.isNotBlank()) picked.remove(q.question) },
                label = { Text("Other…") }, maxLines = 4, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        StateLine(st, onRetry)
        if (locked) return@CardFrame
        Spacer(Modifier.padding(top = 10.dp))
        val ready = NeedsLogic.questionReady(n, picked, other)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DarkBtn("Skip", Modifier.weight(1f), outlined = true, onClick = onSkip)
            Spacer(Modifier.weight(0.12f))
            PrimaryButton("Send", Modifier.weight(1f), enabled = ready) { onSend(NeedsLogic.answersFor(n, picked), NeedsLogic.otherFor(n, other)) }
        }
    }
}

/** A row this phone cannot answer (a PC/desktop gate shown for the count, or a kind the app does not know). */
@Composable
fun NeedInfoCard(n: Need) {
    McCard {
        Label("${n.kind.replaceFirstChar { it.uppercase() }} · ${cz.filip.missioncontrol.ui.toolShort(n.tool)}", Mc.Muted)
        Where(n)
        Text("Answer this one on the PC.", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
