package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.MainActivity
import cz.filip.missioncontrol.Tabs
import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.Needs
import cz.filip.missioncontrol.data.NeedsResult
import cz.filip.missioncontrol.data.QuestionNeed
import cz.filip.missioncontrol.data.refused
import cz.filip.missioncontrol.data.shouldLogOut
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Everything that waits for Filip: mc-desk's approvals and questions (top), then what the Pi itself holds. */
@Composable
fun needsBadge(): Int {
    val snap by Needs.snapshot.collectAsState()
    return Tabs.badge(NeedsLogic.total(snap), LegacyNeeds.count)
}

/** Overview card: one line, taps through to Needs. */
@Composable
fun NeedsStrip(onOpen: () -> Unit) {
    val n = needsBadge()
    McCard(onClick = onOpen) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Needs you")
                Text(if (n == 0) "Nothing is waiting." else "$n waiting: tap to review", color = if (n == 0) Mc.Muted else Mc.Text, fontSize = 15.sp,
                    modifier = Modifier.padding(top = 4.dp))
            }
            Text("$n", color = if (n > 0) Mc.Warn else Mc.Muted, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
    }
}

@Composable
fun NeedsScreen(onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier,
                onSessionOpenChanged: (Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    val snap by Needs.snapshot.collectAsState()
    ClaudeScreen(onSettings = onSettings, onLoggedOut = onLoggedOut, modifier = modifier, section = ClaudeSection.Needs,
        onSessionOpenChanged = onSessionOpenChanged,
        newNeedsCount = NeedsLogic.total(snap),
        onRefreshExtra = { Needs.refresh(ctx); Needs.retryPending(ctx) },
        top = { NeedsSection(onLoggedOut) },
        bottom = { open -> RunningNow(open) })
}

/** The open chat's waiting requests, above its composer. Takes no room when there is none. */
@Composable
fun ChatNeeds(chatId: String, maxHeight: androidx.compose.ui.unit.Dp, onLoggedOut: () -> Unit) {
    Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) { NeedsSection(onLoggedOut, only = chatId) }
}

/** The taps on their way and what came back, by request id. Kept outside the screen, so they are still there after a look at another tab. */
private object NeedAnswers {
    val busy = mutableStateMapOf<String, CardPending>()
    val notes = mutableStateMapOf<String, String>()
    val notices = mutableStateListOf<String>()
}

@Composable
private fun ColumnScope.NeedsSection(onLoggedOut: () -> Unit, only: String? = null) {
    val ctx = LocalContext.current
    val snap by Needs.snapshot.collectAsState()
    val pending by Needs.pending.collectAsState()
    val available by Needs.needsAvailable.collectAsState()
    // Per-card pending (D09): approval id -> verb/side; one card never blocks another.
    val busy = NeedAnswers.busy
    val notes = NeedAnswers.notes
    val notices = NeedAnswers.notices
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) {
        while (resumed) {
            if (Needs.refresh(ctx).shouldLogOut) { onLoggedOut(); break }
            delay(5000)
        }
    }
    val wanted = MainActivity.wantNeedsId.value
    // The one row opened into its full card. A notification's request starts open.
    var openId by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(wanted) { if (wanted.isNotBlank()) openId = wanted }

    fun handle(id: String, label: String, r: NeedsResult<*>) {
        busy.remove(id)
        // Ok / AlreadyDecided / offline-kept stay decided (every copy disabled, D01); a refusal
        // or cancellation makes the card answerable again.
        if (r.refused) {
            DecidedCards.unmark(decidedKey("need", id))
        }
        when (r) {
            is NeedsResult.Ok -> Toast.makeText(ctx, "Sent", Toast.LENGTH_SHORT).show()
            is NeedsResult.AlreadyDecided -> {
                notices.add("Decided elsewhere: $label")
                Toast.makeText(ctx, "Decided elsewhere", Toast.LENGTH_SHORT).show()
                DecidedCards.scope.launch { Needs.refresh(ctx) }
            }
            is NeedsResult.Offline -> notes[id] = "Offline: your answer is kept on this phone. Tap Retry when mc-pi is reachable."
            is NeedsResult.RelayAuth -> notes[id] = "mc-pi cannot sign in to mc-desk right now. Your answer is kept; tap Retry later."
            is NeedsResult.Fingerprint -> notes[id] = "Refused by the Pi. ${r.detail}".trim()
            is NeedsResult.Invalid -> { notes[id] = "Not sent: ${r.code.replace('_', ' ')} ${r.detail}".trim(); DecidedCards.scope.launch { Needs.refresh(ctx) } }
            is NeedsResult.Cancelled -> {}
            is NeedsResult.Unauthorized -> onLoggedOut()
            is NeedsResult.Error -> notes[id] = "Error ${r.status} ${r.code} ${r.detail}".trim()
        }
    }

    fun stateOf(id: String): CardState {
        val waiting = pending.any { it.needId == id }
        return CardState(busy = busy[id]?.verb, pendingSide = busy[id]?.side, waiting = waiting, note = notes[id])
    }

    fun approve(n: ApprovalNeed, decision: String, always: Boolean, text: String) {
        val act = ctx as? FragmentActivity ?: return
        val id = n.approvalId
        if (id in busy) return   // synchronous double-tap guard (D09)
        notes.remove(id)
        busy[id] = when {
            always -> CardPending("Always allowing…", PendingSide.Always)
            decision == "allow" -> CardPending("Allowing…", PendingSide.Allow)
            else -> CardPending("Denying…", PendingSide.Deny)
        }
        DecidedCards.mark(decidedKey("need", id), if (decision == "allow") "Allowed" else "Denied")
        DecidedCards.scope.launch { handle(id, "${toolShort(n.tool)} · ${n.chatTitle}".trim(), Needs.answerApproval(act, n, decision, always, text)) }
    }

    fun answer(n: QuestionNeed, answers: Map<String, List<String>>, other: Map<String, String>, skip: Boolean) {
        val act = ctx as? FragmentActivity ?: return
        val id = n.approvalId
        if (id in busy) return
        notes.remove(id)
        busy[id] = if (skip) CardPending("Skipping…", PendingSide.Deny) else CardPending("Sending answer…", PendingSide.Allow)
        DecidedCards.mark(decidedKey("need", id), if (skip) "Skipped" else "Answered")
        DecidedCards.scope.launch { handle(id, "question ${n.chatTitle}".trim(), Needs.answerQuestion(act, n, answers, other, skip)) }
    }

    fun retry(id: String) {
        if (id in busy) return
        notes.remove(id)
        busy[id] = CardPending("Retrying…", PendingSide.Allow)
        DecidedCards.scope.launch {
            Needs.retryPending(ctx)   // a refusal arrives through Needs.refused below
            busy.remove(id)
        }
    }

    val refused by Needs.refused.collectAsState()
    LaunchedEffect(refused) {
        if (refused.isEmpty()) return@LaunchedEffect
        refused.forEach { (id, r) -> handle(id, "request", r) }
        Needs.refusalShown(refused.keys)
    }

    val s = snap
    // Inside an open chat: only that chat's requests, as full cards.
    if (only != null) {
        s?.items.orEmpty().filter { it.chatId == only && NeedsLogic.answerable(it) }.forEach { n -> key(n.id) {
            when (n) {
                is ApprovalNeed -> NeedApprovalCard(n, stateOf(n.approvalId), false,
                    onAllow = { approve(n, "allow", false, "") }, onDeny = { t -> approve(n, "deny", false, t) },
                    onAlways = { approve(n, "allow", true, "") }, onRetry = { retry(n.approvalId) })
                is QuestionNeed -> NeedQuestionCard(n, stateOf(n.approvalId), false,
                    onSend = { a, o -> answer(n, a, o, false) }, onSkip = { answer(n, emptyMap(), emptyMap(), true) }, onRetry = { retry(n.approvalId) })
                else -> {}
            }
        } }
        return
    }
    NeedsLogic.banner(s)?.let { text ->
        McCard { Text(text, color = Mc.Warn, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    }
    notices.toList().forEach { t ->
        McCard {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(t, color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { notices.remove(t) }, modifier = Modifier.mcTag("mc-needs-notice-ok")) { Text("OK", color = Mc.Accent) }
            }
        }
    }
    if (!available && s == null) {
        Text("mc-desk chat requests are not available on this Pi. Claude app cards and helper questions are below.", color = Mc.Muted, fontSize = 13.sp)
        return
    }
    if (s == null) return
    val old = s.items.filter { NeedsLogic.isOldFailure(it) }
    val groups = NeedsLogic.groups(s.items - old.toSet(), wanted)
    if (s.truncated) Text("Showing ${s.items.size} of ${s.total}.", color = Mc.Muted, fontSize = 13.sp)
    if (groups.isNotEmpty()) Label("Needs you · ${groups.sumOf { it.items.size }}")
    groups.forEach { g ->
        key(g.key) { Text(g.title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2) }
        // Keyed per request: a typed reason or a picked option must stay with its card when a card above goes away.
        g.items.forEach { n -> key(n.id) {
            if (openId.isEmpty() || (n.id != openId && n.approvalId != openId)) {
                NeedRow(n, stateOf(n.approvalId), onOpen = { openId = n.id },
                    onAllow = { if (n is ApprovalNeed) approve(n, "allow", false, "") },
                    onDeny = { if (n is ApprovalNeed) approve(n, "deny", false, "") })
            } else when {
                n is ApprovalNeed && NeedsLogic.answerable(n) -> NeedApprovalCard(n, stateOf(n.approvalId), n.id == wanted || n.approvalId == wanted,
                    onAllow = { approve(n, "allow", false, "") }, onDeny = { t -> approve(n, "deny", false, t) },
                    onAlways = { approve(n, "allow", true, "") }, onRetry = { retry(n.approvalId) })
                n is QuestionNeed && NeedsLogic.answerable(n) -> NeedQuestionCard(n, stateOf(n.approvalId), n.id == wanted || n.approvalId == wanted,
                    onSend = { a, o -> answer(n, a, o, false) }, onSkip = { answer(n, emptyMap(), emptyMap(), true) }, onRetry = { retry(n.approvalId) })
                else -> NeedInfoCard(n)
            }
        } }
    }
    if (old.isNotEmpty()) {
        var oldOpen by rememberSaveable { mutableStateOf(false) }
        McCard(onClick = { oldOpen = !oldOpen }, modifier = Modifier.mcTag("mc-needs-old-failures")) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("${old.size} older failed ${if (old.size == 1) "job" else "jobs"}", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(if (oldOpen) "Hide" else "Show", color = Mc.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (oldOpen) old.forEach { n -> key(n.id) { NeedInfoCard(n) } }
    }
    if (groups.isEmpty() && old.isEmpty() && s.error == null) Text("No chat requests waiting.", color = Mc.Muted, fontSize = 14.sp)
}
