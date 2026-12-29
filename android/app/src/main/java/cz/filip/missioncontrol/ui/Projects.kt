package cz.filip.missioncontrol.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.Pages
import cz.filip.missioncontrol.data.AdvisorSuggestion
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.IdeaRow
import cz.filip.missioncontrol.data.MyPhone
import cz.filip.missioncontrol.data.Needs
import cz.filip.missioncontrol.data.Stage1115
import cz.filip.missioncontrol.data.ExtensionTool
import androidx.compose.ui.text.font.FontFamily
import cz.filip.missioncontrol.data.Stage12184
import cz.filip.missioncontrol.data.Stage89
import cz.filip.missioncontrol.data.myPhone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Ideas first, then the advisor's project folders, then what belongs to no single project. */
@Composable
fun ProjectsScreen(onOpenPage: (String) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val advisor = polled(30_000, "advisor") { Stage1115.advisor(ctx) }
    val ideas = polled(30_000, "ideas") { Stage12184.ideas(ctx) }.first
    val chats = polled(10_000, "chats") { (Desk.fetchChats(ctx) as? DeskResult.Ok)?.value }.first ?: DeskChatsCache.chats.orEmpty()
    val snap by Needs.snapshot.collectAsState()
    var all by rememberSaveable { mutableStateOf(false) }
    PageColumn(modifier) {
        Group {
            val fresh = ideas?.ideas?.count { it.state == "new" } ?: 0
            LinkRow("Ideas", "mc-projects-ideas", if (ideas == null) "" else if (fresh == 0) "Nothing new" else "$fresh new", first = true) { onOpenPage(Pages.IDEAS) }
        }
        Label("My projects")
        advisor.second?.let { McCard { Text(it, color = Mc.Warn, fontSize = 14.sp) } }
        val data = advisor.first
        if (data == null) { if (advisor.second == null) SkeletonCards() }
        else {
            val rows = ProjectList.rows(data.projects.map { it.name }, data.suggestions.filter { ServerRules.waiting(it.status) }.map { it.project },
                chats, needsByChat(snap).keys, System.currentTimeMillis() / 1000)
            // Nothing active: show them all rather than an empty list.
            val shown = if (all || rows.none { it.active }) rows else rows.filter { it.active }
            if (rows.isEmpty()) Text("The PC lists no projects.", color = Mc.Muted, fontSize = 14.sp)
            else Group {
                shown.forEachIndexed { i, r ->
                    key(r.name) {
                        LinkRow(r.name, keyedTag("mc-project", r.name), r.line, first = i == 0,
                            subColor = if (r.needs > 0) Mc.Warn else if (r.suggestions > 0) Mc.Accent else if (r.working > 0) Mc.Good else Mc.Muted) { onOpenPage(Pages.PROJECT + r.name) }
                    }
                }
            }
            if (shown.size < rows.size) TextButton(onClick = { all = true }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-projects-all")) {
                Text("Show all · ${rows.size}", color = Mc.Accent)
            }
        }
        Label("For all projects")
        Group {
            LinkRow("Documents", "mc-projects-docs", "Checklists, documents, plans, school", first = true) { onOpenPage(Pages.DOCS) }
            LinkRow("Plans", "mc-projects-plan") { onOpenPage(Pages.PLAN) }
            LinkRow("School", "mc-projects-school", "Homework, record a class") { onOpenPage(Pages.SCHOOL) }
        }
    }
}

/** One project: its suggestions ("Do it" / "No thanks" / "Undo") and a new look for more. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectPage(name: String, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val advisor = polled(30_000, "advisor-$reload") { Stage1115.advisor(ctx) }
    var busy by remember { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf<AdvisorSuggestion?>(null) }
    // The project's own buttons and panels (.mc-desk in its folder).
    val extensions = polled(30_000, "extensions-$name-$reload") { Stage1115.extensions(ctx, name) }
    val own = extensions.first?.extensions?.firstOrNull { it.project.equals(name, ignoreCase = true) }
    var run by remember { mutableStateOf<ExtensionTool?>(null) }

    fun act(key: String, done: String, call: () -> JSONObject) {
        if (busy.isNotEmpty()) return
        busy = key; notice = ""
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { call() }
                notice = r.optString("output").ifBlank { r.optString("detail") }.ifBlank { done }
            } catch (e: ApiError) { if (e.code == 401) onLoggedOut(); notice = e.plain }
            catch (e: Exception) { notice = e.message ?: "Failed" }
            busy = ""; reload++
        }
    }

    PageColumn(modifier) {
        if (notice.isNotBlank()) McCard { Text(notice, color = Mc.Text, fontSize = 14.sp) }
        advisor.second?.let { McCard { Text(it, color = Mc.Warn, fontSize = 14.sp) } }
        own?.error?.takeIf { it.isNotBlank() }?.let { Text("Its own buttons could not be read: $it", color = Mc.Warn, fontSize = 14.sp) }
        own?.tools.orEmpty().forEach { t ->
            OutlinedButton(enabled = busy.isEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).mcTag(keyedTag("mc-project-run", t.name)),
                onClick = { run = t }) {
                Column(Modifier.fillMaxWidth()) {
                    Text(if (busy == t.name) "Running…" else "Run " + t.name.substringAfter('.'), color = Mc.Text, fontSize = 15.sp)
                    if (t.command.isNotBlank()) Text(t.command, color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
        own?.last?.maxByOrNull { it.at }?.let { r ->
            Label("Last run")
            McCard {
                Text("${r.tool}: exit ${r.exitCode}${if (r.timedOut) " (timed out)" else ""}", color = Mc.Text, fontSize = 14.sp)
                if (r.output.isNotBlank()) Text(r.output.trim(), color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
        own?.cards.orEmpty().forEach { panel ->
            McCard {
                Text(panel.title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                panel.lines.forEach { Text(it, color = Mc.Muted, fontSize = 13.sp) }
            }
        }
        Label("Suggestions")
        val data = advisor.first
        val mine = data?.suggestions.orEmpty().filter { it.project.equals(name, ignoreCase = true) && it.status != "dismissed" }
        if (data == null) { if (advisor.second == null) SkeletonCards(1) }
        else if (mine.isEmpty()) Text("No suggestions.", color = Mc.Muted, fontSize = 14.sp)
        mine.forEach { s ->
            key(s.id) {
                McCard {
                    Text(s.title.ifBlank { s.kind }, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (s.reason.isNotBlank()) Text(s.reason, color = Mc.Muted, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        if (s.status == "applied") {
                            Text("Done", color = Mc.Good, fontSize = 14.sp, modifier = Modifier.padding(top = 14.dp))
                            OutlinedButton(enabled = busy.isEmpty(), modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-suggestion-undo", s.id)),
                                onClick = { act(s.id, "Undone.") { Stage1115.undo(ctx, s.id) } }) { Text("Undo", color = Mc.Text) }
                        } else {
                            OutlinedButton(enabled = busy.isEmpty(), modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-suggestion-dismiss", s.id)),
                                onClick = { act(s.id, "Dismissed.") { Stage1115.dismiss(ctx, s.id) } }) { Text("No thanks", color = Mc.Text) }
                            if (s.canApply) Button(enabled = busy.isEmpty(), modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-suggestion-do", s.id)),
                                colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                                onClick = { confirm = s }) { Text(if (busy == s.id) "Working…" else "Do it") }
                            else Text("Nothing to write; do it on the PC.", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
                        }
                    }
                }
            }
        }
        OutlinedButton(enabled = busy.isEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).mcTag("mc-project-scan"),
            onClick = { act("scan", "Looked for suggestions.") { Stage1115.scan(ctx, name); JSONObject() } }) {
            Text(if (busy == "scan") "Looking…" else "Look for suggestions", color = Mc.Text)
        }
    }

    run?.let { t ->
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-run"), onDismissRequest = { run = null }, containerColor = Mc.Card,
            title = { Text("Run " + t.name.substringAfter('.') + "?") },
            text = { Text("The PC runs this in $name:\n\n${t.command}") },
            confirmButton = { TextButton(modifier = Modifier.mcTag("mc-run-yes"), onClick = { run = null; act(t.name, "Done.") { Stage1115.run(ctx, name, t.name) } }) { Text("Run") } },
            dismissButton = { TextButton(modifier = Modifier.mcTag("mc-run-cancel"), onClick = { run = null }) { Text("Cancel") } })
    }

    confirm?.let { s ->
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-do-it"), onDismissRequest = { confirm = null }, containerColor = Mc.Card,
            title = { Text(s.title.ifBlank { s.kind }) },
            text = {
                Text(listOf(s.reason, s.expectedSaving.takeIf { it.isNotBlank() }?.let { "Saves: $it" }.orEmpty(),
                    "The PC writes the change into $name. The phone cannot list the files; on the PC you can read them first.")
                    .filter { it.isNotBlank() }.joinToString("\n\n"))
            },
            confirmButton = { TextButton(modifier = Modifier.mcTag("mc-do-it-yes"), onClick = { confirm = null; act(s.id, "Done.") { Stage1115.apply(ctx, s.id) } }) { Text("Yes, write it") } },
            dismissButton = { TextButton(modifier = Modifier.mcTag("mc-do-it-cancel"), onClick = { confirm = null }) { Text("Cancel") } })
    }
}

/** Ideas whose talk is made but not yet marked (the second call failed): kept while the app runs. */
internal object TalkMade { val ids: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf<String>()) }

/** The two calls of "Talk it through". After a failed [route], the next try does not [create] the talk again. */
internal fun talkItThrough(id: String, made: MutableSet<String>, create: () -> Unit, route: () -> Unit) {
    if (id !in made) { create(); made += id }
    route()
    made -= id
}

/** One box and one list; "Talk it through" makes a Brainstorm talk and marks the idea, no AI runs until a step is pressed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdeasPage(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val ideas = polled(15_000, "ideas-$reload") { Stage12184.ideas(ctx) }
    val talks = polled(15_000, "talks-$reload") { Stage89.sessions(ctx) }
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf("") }

    fun act(key: String, after: () -> Unit = {}, call: () -> Unit) {
        if (busy.isNotEmpty()) return
        busy = key
        scope.launch {
            try { withContext(Dispatchers.IO) { call() }; after() }
            catch (e: ApiError) { if (e.code == 401) onLoggedOut(); Toast.makeText(ctx, e.plain, Toast.LENGTH_LONG).show() }
            busy = ""; reload++
        }
    }

    PageColumn(modifier) {
        OutlinedTextField(text, { text = it.take(4000) }, placeholder = { Text("Paste a link or type an idea") }, maxLines = 4,
            modifier = Modifier.fillMaxWidth().mcTag("mc-ideas-input"))
        Button(enabled = busy.isEmpty() && text.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-ideas-save"),
            colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
            onClick = {
                val t = text.trim()
                val link = ServerRules.isLink(t)
                act("add", after = { text = "" }) { Api.relayPost(ctx, "/api/ideas/add", JSONObject().put(if (link) "url" else "text", t).put("source", "share")) }
            }) { Text(if (busy == "add") "Saving…" else "Save") }
        ideas.second?.let { McCard { Text(it, color = Mc.Warn, fontSize = 14.sp) } }
        val list = ideas.first?.ideas?.filter { it.state != "skipped" }
        if (list == null) { if (ideas.second == null) SkeletonCards(1) }
        else if (list.isEmpty()) Text("No ideas yet.", color = Mc.Muted, fontSize = 14.sp)
        list.orEmpty().forEach { i -> key(i.id) { IdeaCard(i, busy.isEmpty(), ::act) } }
        val open = talks.first.orEmpty().filter { it.stage != "done" }
        if (open.isNotEmpty()) {
            Label("Talking it through")
            open.forEach { s ->
                key(s.id) {
                    McCard {
                        Text(s.title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text("${s.stage} · ${s.entries} entries", color = Mc.Muted, fontSize = 13.sp)
                        ServerRules.nextStep(s.stage, s.entries)?.let { next ->
                            OutlinedButton(enabled = busy.isEmpty(), modifier = Modifier.padding(top = 6.dp).heightIn(min = 48.dp).mcTag(keyedTag("mc-ideas-next", s.id)),
                                onClick = { act("next-${s.id}") { Stage89.advance(ctx, s.id, next) } }) { Text("Next step: $next", color = Mc.Text) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IdeaCard(i: IdeaRow, free: Boolean, act: (String, () -> Unit, () -> Unit) -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    McCard {
        val title = i.title.ifBlank { i.url.ifBlank { i.id } }
        Text(title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        val note = listOf(i.state.replace('_', ' '), i.toolReason, i.routeTarget.takeIf { it.isNotBlank() }?.let { "sent to $it" }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" · ")
        Text(note, color = Mc.Muted, fontSize = 13.sp)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            if (ServerRules.canTalk(i.state)) OutlinedButton(enabled = free, modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-ideas-talk", i.id)),
                onClick = { act("talk-${i.id}", {}) { talkItThrough(i.id, TalkMade.ids, { Stage89.create(ctx, listOf(title, i.url).filter { it.isNotBlank() }.distinct().joinToString(" ")) }, { Stage12184.route(ctx, i.id) }) } }) { Text("Talk it through", color = Mc.Text) }
            if (ServerRules.canTriage(i.state)) Box {
                TextButton(enabled = free, modifier = Modifier.heightIn(min = 48.dp).mcTag(keyedTag("mc-ideas-more", i.id)), onClick = { menu = true }) { Text("⋯", color = Mc.Text, fontSize = 18.sp) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    listOf<Pair<String, () -> Unit>>(
                        "Keep" to { Stage12184.keep(ctx, i.id) }, "Skip" to { Stage12184.skip(ctx, i.id) },
                        "Needs me" to { Stage12184.needsFilip(ctx, i.id) }, "Process" to { Stage12184.process(ctx, i.id) },
                    ).forEach { (label, call) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; act("$label-${i.id}", {}) { call() } })
                    }
                }
            }
        }
    }
}

@Composable
fun SchoolPage(onOpenPage: (String) -> Unit, onRecord: () -> Unit, modifier: Modifier = Modifier) {
    PageColumn(modifier) {
        RecordClassCard(onOpen = onRecord)
        Group { LinkRow("Homework and school documents", "mc-school-docs", "In Documents, under School", first = true) { onOpenPage(Pages.DOCS) } }
    }
}

/** A note to Claude's inbox (the box that used to sit under the chat list). */
@Composable
fun InboxPage(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var audio by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { withContext(Dispatchers.IO) { Api.get(ctx, "/api/claude") } }.onSuccess { audio = it.optBoolean("ideas_audio") } }
    PageColumn(modifier) {
        Text("A quick note for Claude. Type it, or press the microphone.", color = Mc.Muted, fontSize = 14.sp)
        IdeaDock(audioMode = audio)
    }
}

/** Under the Devices place: the PC's page, and the test phones and emulator the PC lists. */
@Composable
fun DevicesExtra(onOpenPage: (String) -> Unit, onLoggedOut: () -> Unit) {
    val ctx = LocalContext.current
    // Only an answer asked for since the screen last came back may say the phone is connected.
    var since by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    LifecycleResumeEffect(Unit) { since = SystemClock.elapsedRealtime(); onPauseOrDispose {} }
    val (answer, error) = polled(30_000, "lab") { SystemClock.elapsedRealtime() to Stage89.lab(ctx) }
    val lab = answer?.second
    val phone = myPhone(if (error == null && answer != null && answer.first >= since) lab else null)
    Group {
        LinkRow("My phone", "mc-devices-myphone", when (phone) {
            MyPhone.Connected -> "Connected"
            MyPhone.NotConnected -> "Not connected"
            MyPhone.Unknown -> "Unknown"
        }, first = true, dot = if (phone == MyPhone.Connected) Mc.Good else Mc.Idle) { onOpenPage(Pages.EXTRAS) }
    }
    if (lab == null) return
    Label("Test phones and emulator")
    Group {
        lab.devices.forEachIndexed { i, d ->
            LinkRow(d.model.ifBlank { d.serial }, keyedTag("mc-devices-phone", d.serial), d.state, first = i == 0) { onOpenPage(Pages.EXTRAS) }
        }
        LinkRow("Device lab", "mc-devices-lab", if (lab.devices.isEmpty()) "No device connected" else "Screenshot, emulator, stop switch",
            first = lab.devices.isEmpty()) { onOpenPage(Pages.EXTRAS) }
    }
}
