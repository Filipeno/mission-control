package cz.filip.missioncontrol.ui

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaRecorder
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.DeskChatSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.text.selection.SelectionContainer
import cz.filip.missioncontrol.data.AdminCard
import cz.filip.missioncontrol.data.AndroidTapKey
import android.os.SystemClock
import androidx.compose.runtime.key
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import cz.filip.missioncontrol.data.RunArm
import cz.filip.missioncontrol.data.Needs
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.HorizontalDivider

private val MicIcon: ImageVector = ImageVector.Builder("mic", 24.dp, 24.dp, 24f, 24f).addPath(
    pathData = addPathNodes("M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z"),
    fill = SolidColor(Color.Black),
).build()

private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

/** The old Claude tab is split over three tabs: what waits for you (Needs), the sessions (Chats), usage and hub (More). */
enum class ClaudeSection { Chats, Usage, Home, Needs }

/** Open items the Pi itself holds (PC-inbox approvals, helper questions, desktop gates, session proposals): the part of the Needs badge mc-desk does not count. */
object LegacyNeeds {
    var count by androidx.compose.runtime.mutableIntStateOf(0)

    fun countOf(d: JSONObject?, live: JSONObject?, answered: Set<String> = emptySet()): Int {
        val approvals = d?.optJSONArray("approvals").objects().count { it.optString("id") !in answered }
        val questions = NeedsLogic.openQuestions(d).size
        val asks = NeedsLogic.actionableGates(live).size + (live?.optJSONArray("proposals")?.length() ?: 0)
        return approvals + questions + asks
    }
}

/** Answers to the Pi's own cards that are on their way, by id; they outlive the tab like the ones in NeedsScreen. */
private object PiAnswers {
    val pending = mutableStateMapOf<String, CardPending>()
    val option = mutableStateMapOf<String, String>()
    val helper = mutableStateMapOf<String, String>()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClaudeScreen(onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier,
                 section: ClaudeSection = ClaudeSection.Chats,
                 onSessionOpenChanged: (Boolean) -> Unit = {},
                 onOpenPage: (String) -> Unit = {},
                 older: Boolean = false,
                 onOpenChats: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    // Per-card pending (D09): legacy approval id -> verb/side (+ chosen option), helper id -> verb.
    val legacyPending = PiAnswers.pending
    val legacyOption = PiAnswers.option
    val helperPending = PiAnswers.helper
    var replyId by rememberSaveable { mutableStateOf<String?>(null) }
    var bigPicId by rememberSaveable { mutableStateOf<String?>(null) }
    var bigPicN by rememberSaveable { mutableStateOf(0) }
    var live by remember { mutableStateOf<JSONObject?>(null) }       // /api/sessions
    // Open chat survives rotation / process death / tab switch (D03); the desk summary is
    // kept as saveable text so the header and AUTO toggle restore with it.
    var openSid by rememberSaveable { mutableStateOf<String?>(null) }
    var openDeskRaw by rememberSaveable { mutableStateOf("") }
    val openDesk = decodeDeskSummary(openDeskRaw)
    var newSheet by rememberSaveable { mutableStateOf(false) }
    var newChatSheet by rememberSaveable { mutableStateOf(false) }
    var answeredRaw by rememberSaveable { mutableStateOf("") }       // legacy approvals answered here
    val answered = answeredRaw.split("\n").filter { it.isNotEmpty() }.toSet()
    val sessionHolder = rememberSaveableStateHolder()
    LaunchedEffect(openSid != null) { onSessionOpenChanged(openSid != null) }
    // Held above the open chat, so the list is where you left it when you come back.
    val listScroll = rememberSaveable(section, older, saver = ScrollState.Saver) { ScrollState(0) }
    var openCard by rememberSaveable { mutableStateOf("") }   // the one hub card opened from its row
    // The list can be shorter on its first frame back (rows still filling in), which would pull the position up.
    var keptScroll by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(openSid != null) {
        if (openSid != null) keptScroll = listScroll.value
        else if (keptScroll > 0) {
            repeat(2) { withFrameNanos { } }
            withTimeoutOrNull(3000) { snapshotFlow { listScroll.maxValue }.first { it >= keptScroll && it != Int.MAX_VALUE } }
            listScroll.scrollTo(keptScroll); keptScroll = 0
        }
    }

    suspend fun load() {
        try {
            kotlinx.coroutines.coroutineScope {
                val l = async(Dispatchers.IO) { runCatching { Api.get(ctx, "/api/sessions") }.getOrNull() }
                val d = async(Dispatchers.IO) { Api.get(ctx, "/api/claude") }
                data = d.await(); error = null
                live = l.await()
                LegacyNeeds.count = LegacyNeeds.countOf(data, live, answered)
            }
        } catch (e: ApiError) {
            if (e.code == 401) onLoggedOut() else error = plainError(e)
        }
    }

    // Only the Chats screen takes a link: Home and Helpers are this same screen, and one of them would open the chat hidden under itself.
    val takesLinks = section == ClaudeSection.Chats && !older
    val wantS = if (takesLinks) cz.filip.missioncontrol.MainActivity.wantSession.value else ""
    // A widget or link to Home: a chat left open there is closed.
    val homeAsked = cz.filip.missioncontrol.MainActivity.wantHome.intValue
    var homeSeen by rememberSaveable { mutableStateOf(homeAsked) }
    LaunchedEffect(homeAsked) { if (section != ClaudeSection.Chats && homeAsked != homeSeen) { homeSeen = homeAsked; openSid = null } }
    LaunchedEffect(wantS) { if (wantS.isNotBlank()) { openDeskRaw = ""; openSid = wantS; cz.filip.missioncontrol.MainActivity.wantSession.value = "" } }
    val wantedNeed = if (section == ClaudeSection.Home) cz.filip.missioncontrol.MainActivity.wantNeedsId.value else ""
    // A tapped request closes whatever chat is open and shows the list from the top.
    var topNeed by rememberSaveable { mutableStateOf("") }
    // The tapped request that a fresh answer no longer holds: said in words instead of showing nothing.
    var goneNeed by rememberSaveable { mutableStateOf("") }
    var goneUnchecked by rememberSaveable { mutableStateOf(false) }   // not found, but the PC is asleep
    var checkNeed by remember { mutableStateOf("") }
    LaunchedEffect(wantedNeed) {
        if (wantedNeed.isNotBlank()) {
            topNeed = wantedNeed; checkNeed = wantedNeed; goneNeed = ""; openSid = null; keptScroll = 0
            cz.filip.missioncontrol.MainActivity.wantNeedsId.value = ""
            listScroll.scrollTo(0)
        }
    }
    // The command palette's engine rows land here: open New chat with that engine preselected.
    var paletteEngine by remember { mutableStateOf("") }
    val wantNew = if (takesLinks) cz.filip.missioncontrol.MainActivity.wantNewChatEngine.value else ""
    LaunchedEffect(wantNew) {
        if (wantNew.isNotEmpty()) {
            paletteEngine = wantNew.trim(); openSid = null; openDeskRaw = ""; newChatSheet = true
            cz.filip.missioncontrol.MainActivity.wantNewChatEngine.value = ""
        }
    }
    openSid?.let { sid ->
        // Per-chat saveable state (draft, expansions, picks) is kept by sid (D03).
        sessionHolder.SaveableStateProvider(sid) {
            SessionView(sid, hasKey = live?.optBoolean("has_key") == true || data?.optBoolean("has_key") == true,
                onBack = { openSid = null; openDeskRaw = ""; scope.launch { load() } }, onLoggedOut = onLoggedOut, modifier = modifier,
                desk = openDesk,
                // Fork lands in the branch at once (web parity); the summary carries over
                // (same engine/folder), the header re-reads the branch's own session data.
                onOpenChat = { newId -> openSid = newId },
                autoToggle = { DeskAutoToggle(sid, openDesk) })
        }
        return
    }

    fun answer(a: JSONObject, decision: String, option: String = "", text: String = "") {
        val id = a.getString("id")
        if (id in legacyPending) return   // synchronous double-tap guard (D09)
        val ts = System.currentTimeMillis() / 1000
        // An admin command runs only with this phone's signature over the exact command shown.
        val admin = AdminCard.of(a)?.takeIf { decision == "option" && option == "Run" }
        admin?.problem()?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); return }
        legacyPending[id] = when (decision) {
            "reject" -> CardPending("Rejecting…", PendingSide.Deny)
            "reply" -> CardPending("Sending reply…", PendingSide.Secondary)
            "option" -> CardPending("Sending…", PendingSide.Allow)
            else -> CardPending("Approving…", PendingSide.Allow)
        }
        if (option.isNotEmpty()) legacyOption[id] = option
        DecidedCards.mark(decidedKey("legacy", id), when (decision) {
            "reject" -> "Rejected"; "reply" -> "Replied"; "option" -> "Answered"; else -> "Approved"
        })
        // The card stays on screen with its pending verb until the Pi answers (D09); only a
        // confirmed send hides it, a failure makes it answerable again.
        DecidedCards.scope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    val body = JSONObject().put("decision", decision).put("option", option).put("text", text).put("ts", ts)
                    if (admin != null) body.put("admin_sig", runCatching { admin.sign(AndroidTapKey) }
                        .getOrElse { throw ApiError(0, "The approval key could not sign: ${it.message}") })
                    Api.post(ctx, "/api/approvals/$id/answer", body)
                }
                answeredRaw = (answeredRaw.split("\n").filter { it.isNotEmpty() }.toSet() + id).joinToString("\n")
                Toast.makeText(ctx, if (r.optBoolean("woke_pc")) "Sent. Waking the PC…" else "Sent", Toast.LENGTH_SHORT).show()
            } catch (e: ApiError) {
                DecidedCards.unmark(decidedKey("legacy", id))
                Toast.makeText(ctx, "Not sent: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                legacyPending.remove(id); legacyOption.remove(id); load()
            }
        }
    }

    fun sendAnswer(id: String, text: String, done: (Boolean) -> Unit) {
        if (id in helperPending) { done(false); return }
        helperPending[id] = "Sending answer…"
        DecidedCards.scope.launch {
            var ok = false
            try {
                val r = withContext(Dispatchers.IO) { Api.post(ctx, "/api/claude/questions/$id/answer", JSONObject().put("text", text)) }
                ok = true
                Toast.makeText(ctx, if (r.optBoolean("duplicate")) "Already answered" else "Answer sent", Toast.LENGTH_SHORT).show()
            } catch (e: ApiError) {
                Toast.makeText(ctx, "Not sent: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                helperPending.remove(id); done(ok); load()
            }
        }
    }

    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) { while (resumed) { load(); delay(4000) } }

    val openChat: (String) -> Unit = { id ->
        openDeskRaw = DeskChatsCache.chats?.firstOrNull { it.id == id }?.let(::encodeDeskSummary).orEmpty(); openSid = id
    }

    // Asked again first: the list in memory may be older than the request the notification is about.
    LaunchedEffect(checkNeed, resumed) {
        val id = checkNeed
        if (id.isEmpty() || !resumed) return@LaunchedEffect
        // Only an answer from mc-desk itself can say a request is gone: ask until one arrives.
        while (true) {
            val r = Needs.refresh(ctx)
            load()
            val d = data
            if (r is cz.filip.missioncontrol.data.NeedsResult.Ok && d != null) {
                val asleep = !d.optBoolean("pc_online", true)
                if (asleep || (!r.value.cached && r.value.mcOnline)) {
                    if (r.value.items.none { it.id == id || it.approvalId == id } &&
                        d.optJSONArray("approvals").objects().none { it.optString("id") == id }) { goneNeed = id; goneUnchecked = asleep }
                    checkNeed = ""
                    break
                }
            }
            delay(3000)
        }
    }

    Column(modifier.fillMaxSize().imePadding()) {
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { scope.launch { refreshing = true; load(); Needs.refresh(ctx); Needs.retryPending(ctx); refreshing = false } },
            modifier = Modifier.weight(1f)) {
            Column(Modifier.fillMaxSize().verticalScroll(listScroll).padding(vertical = if (section == ClaudeSection.Home) 4.dp else 8.dp)) {
                val d = data
                if (section == ClaudeSection.Usage) {
                    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        error?.let { ErrorRetry(it) { scope.launch { load() } } }
                        if (d == null) { if (error == null) SkeletonCards(); return@Column }
                        Label("Usage")
                        UsageCard(d.optJSONObject("usage") ?: JSONObject(), d.optJSONObject("parked") ?: JSONObject())
                        d.optJSONObject("helpers")?.let { HelpersCard(it) }
                        HubStatus(d.optJSONObject("logs") ?: JSONObject(), d.optString("handoff"))
                    }
                    return@Column
                }
                error?.let { Box(Modifier.padding(horizontal = 12.dp)) { ErrorRetry(it) { scope.launch { load() } } } }
                if (d != null && d.optBoolean("helper") == false && d.optBoolean("pc_online"))
                    Text("The PC helper is not reporting, so this may be old.", color = Mc.Warn, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))

                val home = section == ClaudeSection.Home
                if (home) HomeUsage(onOpenPage)

                val snap by Needs.snapshot.collectAsState()
                val available by Needs.needsAvailable.collectAsState()
                val known = snap ?: remember { Needs.lastKnown(ctx) }
                val items = known?.items.orEmpty().filterNot { NeedsLogic.isOldFailure(it) }
                val approvals = d?.optJSONArray("approvals").objects().filter { it.optString("id") !in answered }
                val questions = NeedsLogic.openQuestions(d)
                val gates = NeedsLogic.actionableGates(live)
                val proposals = live?.optJSONArray("proposals").objects()
                // A card that expired or was answered at the PC while the phone was away: say so instead of showing nothing.
                val nowS = System.currentTimeMillis() / 1000.0
                val gone = d?.optJSONArray("recent_approvals").objects()
                    .filter { it.optString("type") != "notes-subject" && it.optString("status") == "withdrawn" && nowS - it.optDouble("closed_at", 0.0) < 900 && it.optString("id") !in answered }
                // The heading counts what can be answered; expired, failed and stopped rows sit under it.
                val count = approvals.size + questions.size + gates.size + proposals.size + items.count { NeedsLogic.answerable(it) }
                val any = count > 0 || items.isNotEmpty() || gone.isNotEmpty() || known?.items.orEmpty().isNotEmpty() || NeedsLogic.banner(known) != null

                // A chat that waits is marked in Chats, plans too (their card names the chat).
                val waitingChats = ChatSplit.inNeeds(items.filter { NeedsLogic.answerable(it) || NeedsLogic.isStopped(it) }, gates.map { it.optString("session_id") },
                    approvals.map { it.optString("session") }, DeskChatsCache.chats.orEmpty())
                if (section == ClaudeSection.Chats) {
                    ChatList(older = older, marked = waitingChats, onOpen = { openDeskRaw = encodeDeskSummary(it); openSid = it.id }, onOpenPage = onOpenPage)
                    return@Column
                }

                // Home: the rows a tap can answer, then the dead ones; failed jobs are counted under Today instead.
                val (adminAll, plansAll) = approvals.partition { AdminCard.of(it) != null }
                val (liveNeeds, deadNeeds) = items.filterNot { home && it.kind == "job_failed" }.partition { NeedsLogic.answerable(it) }
                fun hubKey(a: JSONObject) = "a:" + a.optString("id")
                val liveKeys = adminAll.map(::hubKey) + NeedsLogic.groups(liveNeeds).flatMap { it.items }.map { "n:" + it.id } + plansAll.map(::hubKey) +
                    questions.map { "q:" + it.optString("id") } + gates.map { "g:" + it.optString("id") } +
                    proposals.map { "p:" + it.optString("session_id") + it.optString("title") }
                val deadKeys = NeedsLogic.groups(deadNeeds).flatMap { it.items }.map { "n:" + it.id } + gone.map { "x:" + it.optString("id") }
                val wantedKey = items.firstOrNull { it.id == topNeed || it.approvalId == topNeed }?.let { "n:" + it.id } ?: "a:$topNeed"
                val picked = HomeLogic.pick(liveKeys, deadKeys, wantedKey, if (home) HomeLogic.ROWS else Int.MAX_VALUE)
                val total = liveKeys.size + deadKeys.size
                val shownNeeds: Set<String>? = if (home) picked.filter { it.startsWith("n:") }.map { it.removePrefix("n:") }.toSet() else null

                if (goneNeed.isNotEmpty() && goneNeed == topNeed) Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (goneUnchecked) "That request can't be checked until the PC is on." else "That request has expired or was already answered.", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.weight(1f).mcTag("mc-needs-gone"))
                    TextButton(onClick = { goneNeed = ""; topNeed = "" }, modifier = Modifier.mcTag("mc-needs-gone-ok")) { Text("OK", color = Mc.Accent) }
                }
                // Said only on a fresh answer: an old or missing list is not "nothing". A sleeping PC asks for nothing.
                val pcAsleep = d?.optBoolean("pc_online", true) == false
                if ((home || section == ClaudeSection.Needs) && total == 0 && d != null && error == null &&
                    (pcAsleep || (snap != null && NeedsLogic.banner(snap) == null)))
                    Text("Nothing needs you right now.", color = Mc.Muted, fontSize = 15.sp, modifier = Modifier.mcTag("mc-home-nothing").padding(horizontal = 16.dp, vertical = 8.dp))

                if (if (home) total > 0 else any) {
                    if (home) Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) {
                        Label("Needs you · $total", Mc.Warn)
                        if (snap == null && available) { Spacer(Modifier.width(8.dp)); Text("updating…", color = Mc.Muted, fontSize = 11.sp) }
                    }
                    Box(Modifier.padding(horizontal = 12.dp)) {
                        Group { CompactText { androidx.compose.runtime.CompositionLocalProvider(LocalTightRows provides (home && picked.size >= 2)) {
                            val admin = adminAll.filter { hubKey(it) in picked }
                            val plans = plansAll.filter { hubKey(it) in picked }
                            val hub: @Composable (JSONObject) -> Unit = { a ->
                                val id = a.optString("id")
                                key(id) {
                                    val full = openCard == id
                                    if (full) Column(Modifier.padding(8.dp)) {
                                        ApprovalCard(a, legacyPending[id], legacyOption[id],
                                            onAnswer = { dec, opt -> answer(a, dec, opt) }, onReply = { replyId = id },
                                            onPicture = { n -> bigPicId = id; bigPicN = n })
                                        Row {
                                            TextButton(onClick = { openCard = "" }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-needs-less")) { Text("Show less", color = Mc.Muted) }
                                            // Its chat is not listed under Chats while the card waits here.
                                            DeskChatsCache.chats.orEmpty().singleOrNull { it.title == a.optString("session") }?.let { c ->
                                                TextButton(onClick = { openChat(c.id) }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-hub-open-chat")) { Text("Open chat", color = Mc.Accent) }
                                            }
                                        }
                                    } else HubRow(a, legacyPending[id], onOpen = { openCard = id },
                                        onApprove = { answer(a, "approve") }, onReject = { answer(a, "reject") })
                                }
                            }
                            admin.forEach { hub(it) }
                            NeedsSection(onLoggedOut, onOpenChat = openChat, wanted = topNeed, show = shownNeeds)
                            plans.forEach { hub(it) }
                            questions.filter { "q:" + it.optString("id") in picked }.forEach { q ->
                                val id = q.optString("id")
                                key(id) {
                                    if (openCard == id) Column(Modifier.padding(8.dp)) {
                                        HelperQuestionCard(q, helperPending[id]) { text, done -> sendAnswer(id, text, done) }
                                    } else AskRow("${q.optString("helper")} asks", "", keyedTag("mc-helper-row", id), onOpen = { openCard = id }) {
                                        Text(q.optString("question"), color = Mc.Text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        AskFooter("") { AskYes(helperPending[id] ?: "Answer", keyedTag("mc-helper-answer", id), true) { openCard = id } }
                                    }
                                }
                            }
                            // The Claude app's own requests are answered in their chat, where the whole request is.
                            gates.filter { "g:" + it.optString("id") in picked }.forEach { g -> key(g.optString("id")) {
                                val sid = g.optString("session_id").ifBlank { g.optString("id") }
                                AskRow(g.optString("session").ifBlank { "Claude app" }, "", keyedTag("mc-gate-row", g.optString("id")), onOpen = { openDeskRaw = ""; openSid = sid }) {
                                    Text(wholeDrive(g.optString("summary")), color = Mc.Text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    AskFooter(when (g.optString("kind")) { "question" -> "Question"; "plan" -> "Plan"; "appcard" -> "Claude app card · ${toolShort(g.optString("tool"))}"
                                        else -> "Permission · ${toolShort(g.optString("tool"))}" }) { AskYes("Open", keyedTag("mc-gate-read", g.optString("id")), true) { openDeskRaw = ""; openSid = sid } }
                                }
                            } }
                            proposals.filter { "p:" + it.optString("session_id") + it.optString("title") in picked }.forEach { p -> key(p.optString("session_id"), p.optString("title")) {
                                AskRow(p.optString("title"), "", keyedTag("mc-proposal-row", p.optString("session_id")), onOpen = { openDeskRaw = ""; openSid = p.optString("session_id") }, titleLines = 2) {
                                    AskFooter("New session · ${p.optString("session")}") { AskYes("Open", "mc-proposal-read", true) { openDeskRaw = ""; openSid = p.optString("session_id") } }
                                }
                            } }
                            NeedsSection(onLoggedOut, part = NeedsPart.Dead, onOpenChat = openChat, wanted = topNeed, show = shownNeeds)
                            gone.filter { "x:" + it.optString("id") in picked }.forEach { r ->
                                HorizontalDivider(color = Mc.Border)
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text("Expired: ${r.optString("title")}", color = Mc.Muted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("It was answered at the PC or timed out before you opened it.", color = Mc.Muted, fontSize = 12.sp)
                                }
                            }
                            if (total > picked.size) {
                                HorizontalDivider(color = Mc.Border)
                                HomeLine("${total - picked.size} more", "mc-home-more", { onOpenPage(cz.filip.missioncontrol.Pages.NEEDS) }, color = Mc.Accent)
                            }
                        } } }
                    }
                } else Column { NeedsSection(onLoggedOut, onOpenChat = openChat, wanted = topNeed, show = shownNeeds, quiet = pcAsleep) }   // still asks while nothing waits
                if (!available && known == null) Text("This Pi does not offer chat requests.", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
                if (live?.optBoolean("fresh") == false && (gates.isNotEmpty() || proposals.isNotEmpty()))
                    Text("The PC is not reporting sessions right now (asleep or helper off).", color = Mc.Warn, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))

                if (home) {
                    HomeWorking(waitingChats, waiting = picked.size, onOpen = { openDeskRaw = encodeDeskSummary(it); openSid = it.id }, onAll = onOpenChats)
                    val failures = known?.items.orEmpty().filter { it.kind == "job_failed" || it.kind == "note_failed" }
                    HomeToday(items.count { it.kind == "job_failed" }, failures.count { NeedsLogic.isOldFailure(it) }, onOpenPage)
                }
            }
        }
    }

    replyId?.let { rid ->
        val a = data?.optJSONArray("approvals").objects().firstOrNull { it.optString("id") == rid }
        if (a != null) {
            var text by rememberSaveable(rid) { mutableStateOf("") }
            AlertDialog(modifier = Modifier.mcTag("mc-dialog-reply"), 
                onDismissRequest = { replyId = null }, containerColor = Mc.Card,
                title = { Text("Reply: ${a.optString("title")}") },
                text = { OutlinedTextField(value = text, onValueChange = { text = it }, minLines = 3, modifier = Modifier.fillMaxWidth().mcTag("mc-claude-reply")) },
                confirmButton = { TextButton(enabled = text.isNotBlank(), modifier = Modifier.mcTag("mc-claude-reply-send"), onClick = { replyId = null; answer(a, "reply", text = text.trim()) }) { Text("Send") } },
                dismissButton = { TextButton(onClick = { replyId = null }, modifier = Modifier.mcTag("mc-claude-reply-cancel")) { Text("Cancel") } },
            )
        }
    }
    if (newSheet) NewSessionSheet { newSheet = false; scope.launch { load() } }
    if (newChatSheet) NewChatSheet(onClose = { newChatSheet = false }, onStarted = { id -> if (id.isNotBlank()) { openDeskRaw = ""; openSid = id } else scope.launch { load() } },
        initialEngine = paletteEngine, onMore = { newChatSheet = false; newSheet = true })
    bigPicId?.let { id ->
        val n = bigPicN
        Dialog(onDismissRequest = { bigPicId = null }) {
            val img = rememberPicture(id, n)
            Box(Modifier.mcTag("mc-dialog-picture").fillMaxWidth().clickable { bigPicId = null }) {
                if (img != null) Image(img, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth())
                else Text("Loading…", color = Mc.Muted)
            }
        }
    }
}

@Composable
private fun Chip(text: String, fg: Color, bg: Color, modifier: Modifier = Modifier) =
    Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        modifier = modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp))

@Composable
private fun rememberPicture(id: String, n: Int): ImageBitmap? {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, id, n) {
        value = withContext(Dispatchers.IO) {
            runCatching { Api.bytes(ctx, "/api/pictures/$id/$n").let { BitmapFactory.decodeByteArray(it, 0, it.size).asImageBitmap() } }.getOrNull()
        }
    }
    return img
}

/** A question from Gemini or Codex (`QUESTION id=...`). One tap sends the typed answer. */
@Composable
private fun HelperQuestionCard(q: JSONObject, pendingVerb: String?, onSend: (String, (Boolean) -> Unit) -> Unit) {
    val state = q.optString("state")
    var text by rememberSaveable(q.optString("id")) { mutableStateOf("") }
    var showTask by rememberSaveable(q.optString("id")) { mutableStateOf(false) }
    McCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Label("${q.optString("helper")} asks", Mc.Accent) }
            when (state) {
                "sent" -> Text("Sending…", color = Mc.Muted, fontSize = 13.sp)
            }
        }
        Text(q.optString("question"), color = Mc.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        val task = q.optString("task")
        if (task.isNotBlank()) {
            Text(if (showTask) task else task.take(90) + if (task.length > 90) "…" else "", color = Mc.Muted, fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp).mcTag("mc-claude-task-toggle").clickable { showTask = !showTask })
        }
        q.optString("error").takeIf { it.isNotBlank() && state == "open" }?.let {
            Text("Last try failed: $it", color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (state == "open") {
            FieldLabel("Your answer")
            OutlinedTextField(value = text, onValueChange = { if (it.length <= 1000) text = it }, enabled = pendingVerb == null,
                minLines = 2, placeholder = { Text("e.g. yes, go ahead") }, supportingText = { Text("Max 1000 characters") },
                modifier = Modifier.fillMaxWidth().mcTag("mc-claude-answer"))
            // Pending verb + spinner in the button; the typed answer clears only on success,
            // so a failed send never loses it (D09).
            Button(onClick = { onSend(text.trim()) { ok -> if (ok) text = "" } },
                enabled = text.isNotBlank() && pendingVerb == null, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 50.dp).mcTag("mc-claude-answer-send"),
                colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent,
                    disabledContainerColor = if (pendingVerb != null) Mc.Accent else Mc.ButtonDark,
                    disabledContentColor = if (pendingVerb != null) Mc.OnAccent else Mc.Muted)) {
                if (pendingVerb != null) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(pendingVerb ?: "Send answer", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** A hub card (plan, decision, admin command) in the "Needs you" list. One-tap Approve only for a plain approve-or-reject. */
@Composable
private fun HubRow(a: JSONObject, pending: CardPending?, onOpen: () -> Unit, onApprove: () -> Unit, onReject: () -> Unit) {
    val id = a.optString("id")
    val text = a.optString("text")
    val plain = a.optJSONArray("options").strings().isEmpty() && a.optInt("pictures") == 0 && AdminCard.of(a) == null
    var titleCut by remember(id, a.optString("title")) { mutableStateOf(false) }
    var textCut by remember(id, text) { mutableStateOf(false) }
    val guard = rememberTapGuard(listOf(id, a.optString("title"), text).joinToString("|"))
    val decided = DecidedCards.label(decidedKey("legacy", id))
    val session = a.optString("session")
    AskRow(a.optString("title"), "", keyedTag("mc-hub-row", id), onOpen, titleLines = 2, onTitleCut = { titleCut = it }) {
        if (text.isNotBlank()) Text(text, color = Mc.Text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            onTextLayout = { textCut = it.hasVisualOverflow }, modifier = Modifier.padding(top = 2.dp))
        val kind = a.optString("type").replace('-', ' ').replaceFirstChar { it.uppercase() }
        // Approve stays on a plan whose text is cut off (the owner's choice, 27 Dec): a tap on the row reads it all.
        AskFooter(listOf(session.ifBlank { kind }, if (!plain || titleCut || textCut) "tap to read" else "").filter { it.isNotBlank() }.joinToString(" · ")) {
            if (decided != null && pending == null) Text(decided, color = Mc.Muted, fontSize = 14.sp)
            else Row(guard.watch, horizontalArrangement = Arrangement.spacedBy(ANSWER_GAP), verticalAlignment = Alignment.CenterVertically) {
                if (plain) {
                    AskNo("Reject", keyedTag("mc-hub-reject", id), pending == null) { guard.tap(onReject) }
                    AskYes(pending?.verb ?: "Approve", keyedTag("mc-hub-approve", id), pending == null) { guard.tap(onApprove) }
                } else AskYes(pending?.verb ?: "Open", keyedTag("mc-hub-read", id), true, onOpen)   // options, pictures, admin commands
            }
        }
    }
}

@Composable
private fun ApprovalCard(a: JSONObject, pending: CardPending?, pendingOption: String?,
                         onAnswer: (String, String) -> Unit, onReply: () -> Unit, onPicture: (Int) -> Unit) {
    val type = a.optString("type")
    val options = a.optJSONArray("options").strings()
    val pics = a.optInt("pictures")
    McCard {
        Label(type.replace('-', ' '), Mc.Accent)
        var whole by rememberSaveable(a.optString("id")) { mutableStateOf(false) }
        Text(a.optString("title"), color = Mc.Text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = if (whole) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).clickable { whole = !whole })
        val sub = listOfNotNull(a.optString("session").ifBlank { null }, if (pics > 0) "$pics picture${if (pics > 1) "s" else ""}" else null)
        if (sub.isNotEmpty()) Text(sub.joinToString(" · "), color = Mc.Muted, fontSize = 14.sp)
        val admin = AdminCard.of(a)
        if (admin != null) AdminCommand(admin)
        else a.optString("text").takeIf { it.isNotBlank() }?.let { Text(it, color = Mc.Text, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
        if (pics > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                for (n in 0 until pics) {
                    val img = rememberPicture(a.getString("id"), n)
                    Box(Modifier.weight(1f).aspectRatio(1.4f).clip(RoundedCornerShape(12.dp)).background(Mc.ButtonDark).mcTag(keyedTag("mc-claude-picture", "$n")).clickable { onPicture(n) }) {
                        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        if (type == "design-pick" && n < options.size) {
                            Text(options[n], color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(6.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val decided = DecidedCards.label(decidedKey("legacy", a.optString("id")))
        val asked = listOf(a.optString("id"), a.optString("title"), a.optString("text"), options.joinToString()).joinToString("|")
        val guard = rememberTapGuard(asked)
        if (options.isNotEmpty()) {
            if (decided != null && pending == null) {
                Text("✓ $decided", color = Mc.Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            } else {
                @OptIn(ExperimentalLayoutApi::class)
                // Run arms a moment after an admin card appears, changes or moves (RunArm).
                val arm = remember { RunArm() }
                var restarted by remember { mutableStateOf(0) }
                var armed by remember { mutableStateOf(false) }
                val shown = admin?.shown(a.optString("title"))
                if (shown != null && arm.shows(SystemClock.elapsedRealtime(), shown)) restarted++
                LaunchedEffect(restarted) { armed = false; delay(arm.delayMs); armed = true }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = if (admin == null) guard.watch else Modifier.onGloballyPositioned {
                        if (arm.at(SystemClock.elapsedRealtime(), it.positionInRoot().y.toInt())) restarted++
                    }) {
                    options.forEach { o ->
                        val runsAdmin = o == "Run" && admin != null
                        DarkButton(o, enabled = pending == null && !(runsAdmin && (!armed || admin.problem() != null)),
                            pendingVerb = if (pendingOption == o) pending?.verb else null) {
                            // Asked again at the tap: the card may have moved since the button was drawn.
                            if (runsAdmin) { if (arm.armed(SystemClock.elapsedRealtime())) onAnswer("option", o) }
                            else if (admin != null) onAnswer("option", o)   // Deny of an admin command: nothing runs
                            else guard.tap { onAnswer("option", o) }
                        }
                    }
                    DarkButton("Reply", enabled = pending == null,
                        pendingVerb = pending?.takeIf { it.side == PendingSide.Secondary }?.verb, onClick = onReply)
                }
            }
        } else {
            // Reject left outlined / Approve right primary, Reply as the secondary link (D01);
            // pending verb in the tapped button, card stays until the Pi answers (D09).
            ApprovalFooter(
                content = asked,
                denyLabel = "Reject", allowLabel = "Approve",
                pending = pending,
                decidedLabel = if (pending == null) decided else null,
                onDeny = { onAnswer("reject", "") },
                onAllow = { onAnswer("approve", "") },
                secondaryLabel = "Reply", onSecondary = onReply,
            )
        }
    }
}

/** The whole command, never shortened: what is signed on Run is what is read here. */
@Composable
private fun AdminCommand(admin: AdminCard) {
    Text("Runs as administrator on ${admin.pc}, once, for up to ${admin.timeout} s:", color = Mc.Warn, fontSize = 13.sp,
        modifier = Modifier.padding(top = 8.dp))
    SelectionContainer {
        Text(admin.command, color = Mc.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp))
                .background(Mc.ButtonDark).padding(10.dp).mcTag("mc-claude-admin-command"))
    }
    if (admin.reason.isNotBlank()) Text("Reason given: ${admin.reason}", color = Mc.Muted, fontSize = 13.sp,
        modifier = Modifier.padding(top = 6.dp))
    admin.problem()?.let { Text(it, color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
}

@Composable
private fun DarkButton(text: String, modifier: Modifier = Modifier, color: Color = Mc.Text, outlined: Boolean = false,
                       enabled: Boolean = true, pendingVerb: String? = null, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, enabled = enabled && pendingVerb == null,
        modifier = modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (outlined) Color.Transparent else Mc.ButtonDark, contentColor = color,
            disabledContainerColor = if (outlined) Color.Transparent else Mc.ButtonDark,
            disabledContentColor = if (pendingVerb != null) color else Mc.Muted),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (outlined) Mc.NavIdle else Mc.Border)) {
        if (pendingVerb != null) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(pendingVerb ?: text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }

private val day = SimpleDateFormat("d MMM", Locale.ENGLISH)
private fun backAt(t: Double): String = if (t * 1000 - System.currentTimeMillis() > 20 * 3600_000L) day.format(Date((t * 1000).toLong())) else clock(t)

private fun windowLabel(w: JSONObject): String {
    val span = when (w.optInt("seconds")) { 18000 -> "5 hours"; 604800 -> "week"; 2592000 -> "month"; else -> "session" }
    val name = w.optString("name")
    return if (name.endsWith("models")) "$span · ${name.removeSuffix(" models").replaceFirstChar { it.uppercase() }}" else span
}

@Composable
private fun UsageCard(usage: JSONObject, parked: JSONObject) {
    McCard {
        val names = listOf("claude" to "Claude", "codex" to "Codex", "gemini" to "Gemini", "antigravity" to "Antigravity")
        names.forEachIndexed { i, (key, title) ->
            val u = usage.optJSONObject(key)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = if (i == 0) 0.dp else 14.dp)) {
                Text(title, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                u?.optDouble("at")?.takeIf { !it.isNaN() }?.let { CapFontScale(ROW_FONT_SCALE) { Text("updated ${clock(it)}", color = Mc.Muted, fontSize = 13.sp) } }
            }
            NeedsLogic.parkedUntil(parked, if (key == "antigravity") "agy" else key)?.let {
                Text("Parked until ${backAt(it)}", color = Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            if (u == null) { Text("no data yet", color = Mc.Muted, fontSize = 13.sp); return@forEachIndexed }
            val wins = u.optJSONArray("windows").objects()
            wins.forEach { w ->
                val pct = w.optDouble("used_pct").takeIf { !it.isNaN() }
                val reset = w.optDouble("resets_at").takeIf { !it.isNaN() }
                val color = when { (pct ?: 0.0) >= 100 -> Mc.Bad; (pct ?: 0.0) >= 80 -> Mc.Warn; else -> Mc.Accent }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(windowLabel(w), color = Mc.Muted, fontSize = 14.sp, maxLines = 1, softWrap = false)
                    Text(listOfNotNull(pct?.let { "${it.toInt()}%" }, reset?.let { "resets ${backAt(it)}" }).joinToString(" · "),
                        color = if (color == Mc.Accent) Mc.Text else color, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                }
                if (pct != null) LinearProgressIndicator(progress = { (pct / 100).toFloat().coerceIn(0f, 1f) }, color = color,
                    trackColor = Mc.ButtonDark, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp)))
            }
            if (key == "gemini") {
                Text("App jobs today ${u.optInt("app_jobs_today")} / ${u.optInt("app_jobs_max", 25)} · daily reset 09:00",
                    color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                val keys = parked.keys().asSequence().filter { it.startsWith("gemini#") }.toList()
                if (keys.isNotEmpty()) Text("${keys.size} key(s) parked", color = Mc.Warn, fontSize = 13.sp)
            }
            if (key == "codex" && u.optInt("reset_credits") > 0) Text("${u.optInt("reset_credits")} usage resets available", color = Mc.Muted, fontSize = 13.sp)
            u.optString("error").takeIf { it.isNotBlank() }?.let { Text(it, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

@Composable
private fun HelpersCard(helpers: JSONObject) {
    McCard {
        Label("Helpers today")
        fun jobsLeft(key: String): Int? = helpers.optJSONObject(key)?.let {
            (it.optInt("daily_cap") - it.optInt("jobs_today")).coerceAtLeast(0)
        }
        jobsLeft("gemini_app")?.let { Text("Gemini app jobs left: $it", color = Mc.Text, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
        jobsLeft("perplexity")?.let { Text("Perplexity jobs left: $it", color = Mc.Text, fontSize = 14.sp) }
        helpers.optJSONObject("codex")?.let { codex ->
            val used = codex.optDouble("used_percent").takeIf { !it.isNaN() }
            val reset = codex.optDouble("resets_epoch").takeIf { !it.isNaN() && it > 0 }
            used?.let {
                Text("Codex ${it.toInt()}% used - resets ${reset?.let(::backAt) ?: "—"}", color = Mc.Text, fontSize = 14.sp)
            }
        }
        helpers.optJSONArray("parked").strings().takeIf { it.isNotEmpty() }?.let { parked ->
            Text("Parked helpers: ${parked.joinToString(", ")}", color = Mc.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        val health = helpers.optJSONObject("health") ?: helpers.optJSONObject("helper_health")
        health?.keys()?.asSequence()?.forEach { name ->
            val h = health.optJSONObject(name) ?: return@forEach
            val success = h.optDouble("success_percent").takeIf { !it.isNaN() } ?: return@forEach
            Text("$name: ${success.toInt()}% success", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun HubStatus(logs: JSONObject, handoff: String) {
    var open by remember { mutableStateOf(false) }
    McCard(onClick = { open = !open }) {
        Row { Label("Hub status"); Spacer(Modifier.weight(1f)); Text(if (open) "Hide" else "Show", color = Mc.Accent, fontSize = 13.sp) }
        if (!open) return@McCard
        logs.keys().forEach { name ->
            val l = logs.getJSONObject(name)
            Text(name, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            Text(l.optString("text").lines().takeLast(6).joinToString("\n"), color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
        if (handoff.isNotBlank()) {
            Text("HANDOFF", color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            Text(handoff.take(1500), color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

/** An idea on its way to the Pi outlives the Chats tab: the state and a refused text wait here for the box to come back. */
private object IdeaBox {
    val scope = kotlinx.coroutines.MainScope()
    var sending by mutableStateOf(false)
    var returned by mutableStateOf("")
}

/** Draft key of the inbox note: not a chat id. */
internal const val INBOX_DRAFT = "claude-inbox"

@Composable
internal fun IdeaDock(audioMode: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // One draft, wherever the box is open from (kept like a chat's unsent text).
    var text by remember { mutableStateOf(cz.filip.missioncontrol.data.Store.draft(ctx, INBOX_DRAFT)) }
    LaunchedEffect(text) { cz.filip.missioncontrol.data.Store.setDraft(ctx, INBOX_DRAFT, text) }
    val sending = IdeaBox.sending
    LaunchedEffect(IdeaBox.returned) { if (IdeaBox.returned.isNotBlank()) { text = listOf(IdeaBox.returned, text).filter { it.isNotBlank() }.joinToString("\n"); IdeaBox.returned = "" } }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    val audioFile = remember { File(ctx.cacheDir, "idea.m4a") }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            text = if (text.isBlank()) it else "$text $it"
        }
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Toast.makeText(ctx, "Microphone permission is needed for audio ideas", Toast.LENGTH_LONG).show()
    }

    fun send(audio: ByteArray? = null) {
        val sent = text
        IdeaBox.sending = true
        text = ""                       // the box empties at once and says it is sending; the text comes back if the Pi refuses
        IdeaBox.scope.launch {          // not the screen's scope: leaving the tab must not drop an idea on its way
            try {
                withContext(Dispatchers.IO) {
                    if (audio != null) Api.bytes(ctx, "/api/ideas?text=" + java.net.URLEncoder.encode(sent, "UTF-8"), audio, "audio/mp4")
                    else Api.post(ctx, "/api/ideas", JSONObject().put("text", sent.trim()))
                }
                Toast.makeText(ctx, "Sent to Claude's inbox", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                IdeaBox.returned = sent
                Toast.makeText(ctx, "Not sent: ${e.message}", Toast.LENGTH_LONG).show()
            } finally { IdeaBox.sending = false }
        }
    }

    fun mic() {
        if (!audioMode) {
            runCatching {
                speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Idea for Claude"))
            }.onFailure { Toast.makeText(ctx, "No speech recognition on this phone", Toast.LENGTH_LONG).show() }
            return
        }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        val r = recorder
        if (r == null) {
            recorder = (if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64000)
                setOutputFile(audioFile.absolutePath)
                prepare(); start()
            }
        } else {
            runCatching { r.stop() }; r.release(); recorder = null
            send(audioFile.readBytes())
        }
    }

    Row(Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text(if (sending) "Sending…" else "Idea for Claude's inbox…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            maxLines = 4, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).mcTag("mc-claude-inbox-input"))
        val recording = recorder != null
        IconButton(onClick = { mic() }, modifier = Modifier.mcTag("mc-claude-inbox-mic").size(50.dp).clip(RoundedCornerShape(14.dp))
            .background(if (recording) Mc.Bad else Mc.ButtonDark)) {
            Icon(MicIcon, contentDescription = if (recording) "Stop and send" else "Speak", tint = Mc.Text)
        }
        IconButton(onClick = { send() }, enabled = !sending && text.isNotBlank() && recorder == null,
            modifier = Modifier.mcTag("mc-claude-inbox-send").size(50.dp).clip(RoundedCornerShape(14.dp)).background(Mc.Accent)) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Mc.OnAccent)
        }
    }
}
