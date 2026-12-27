package cz.filip.missioncontrol.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.Work
import cz.filip.missioncontrol.data.WorkApi
import cz.filip.missioncontrol.data.WorkItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The work Mission Control starts by itself: the switch, the accounts, the tasks. */
@Composable
fun WorkScreen(onOpenChat: (String) -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Work?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var doneOpen by rememberSaveable { mutableStateOf(false) }

    /** One call to mc-pi; the queue it answers with, if any, is shown. True when it went through. */
    suspend fun call(method: String, path: String, body: JSONObject?): Boolean {
        val r = runCatching { withContext(Dispatchers.IO) { Api.raw(ctx, method, path, body?.toString(), 20_000) } }
            .getOrElse { error = it.message ?: "mc-pi is not reachable"; return false }
        if (r.status == 401) { onLoggedOut(); return false }
        if (r.status !in 200..299) { error = WorkApi.problem(r.status, r.json); return false }
        WorkApi.parse(r.json)?.let { work = it }
        error = ""
        return true
    }

    val wantAdd = cz.filip.missioncontrol.MainActivity.wantAddTask.value
    LaunchedEffect(wantAdd) { if (wantAdd) { adding = true; cz.filip.missioncontrol.MainActivity.wantAddTask.value = false } }

    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) {
        while (resumed) {
            if (!busy) call("GET", "/api/desk/work", null)
            delay(10_000)
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (error.isNotBlank()) McCard { Text(error, color = Mc.Warn, fontSize = 14.sp) }
        val w = work
        if (w == null) { if (error.isBlank()) Text("Loading the queue…", color = Mc.Muted, fontSize = 14.sp); return@Column }
        if (!w.available) { Text("This mc-desk has no work queue yet.", color = Mc.Muted, fontSize = 14.sp); return@Column }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = !w.paused, enabled = !busy, modifier = Modifier.mcTag("mc-work-switch"), onCheckedChange = { on ->
                busy = true
                scope.launch { call("POST", "/api/desk/work/switch", WorkApi.switchBody(on)); busy = false }
            })
            Spacer(Modifier.width(10.dp))
            Text("Queue starts chats by itself", color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        w.accounts.forEach { a ->
            Text(listOf(a.id.replaceFirstChar { it.uppercase() }, "${a.own} of ${a.cap} running", a.fiveHourPct?.let { "5 h $it%" }.orEmpty())
                .filter { it.isNotEmpty() }.joinToString(" · "), color = Mc.Muted, fontSize = 13.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Tasks")
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-work-add")) { Text("Add task", color = Mc.Text) }
        }
        val open = w.items.filter { !it.finished }
        val done = w.items.filter { it.finished }
        if (open.isEmpty()) Text("Nothing in the queue.", color = Mc.Muted, fontSize = 14.sp)
        open.forEach { WorkCard(it, onOpenChat) }
        if (done.isNotEmpty()) {
            TextButton(onClick = { doneOpen = !doneOpen }, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-work-done")) {
                Text("${if (doneOpen) "Hide" else "Show"} done · ${done.size}", color = Mc.Accent)
            }
            if (doneOpen) done.forEach { WorkCard(it, onOpenChat) }
        }
    }

    if (adding) AddTask(work?.accounts?.map { it.id }.orEmpty(), busy, error, onDismiss = { adding = false }) { body ->
        busy = true
        scope.launch {
            if (call("POST", "/api/desk/work/add", body)) { adding = false; call("GET", "/api/desk/work", null) }
            busy = false
        }
    }
}

@Composable
private fun WorkCard(i: WorkItem, onOpenChat: (String) -> Unit) {
    val tone = when (i.state) { "running" -> Mc.Accent; "stuck", "failed" -> Mc.Bad; "done" -> Mc.Good; else -> Mc.Warn }
    McCard(modifier = Modifier.mcTag(keyedTag("mc-work-item", i.id))) {
        Text(i.title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (i.goal.isNotBlank()) Text("Goal: ${i.goal}", color = Mc.Muted, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(WorkApi.stateWord(i.state), color = tone, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (i.account.isNotBlank()) Text(" · ${i.account} account", color = Mc.Muted, fontSize = 13.sp)
        }
        val holds = (listOf(i.folder) + i.claims).filter { it.isNotBlank() }.joinToString(", ")
        Text(listOf(if (holds.isEmpty()) "" else "Holds: ${wholeDrive(holds)}", i.reason).filter { it.isNotBlank() }.joinToString(" · "),
            color = Mc.Muted, fontSize = 12.5.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (i.chatId.isNotBlank() && !i.finished) OutlinedButton(onClick = { onOpenChat(i.chatId) },
            modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp).mcTag(keyedTag("mc-work-open", i.id))) { Text("Open chat", color = Mc.Text) }
    }
}

@Composable
private fun AddTask(accounts: List<String>, busy: Boolean, error: String, onDismiss: () -> Unit, onAdd: (JSONObject) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var goal by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf("") }
    // One body per set of values: a second tap after a lost answer is the same request.
    val body = remember(title, goal, folder, account) { WorkApi.addBody(title, goal, folder, account) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Mc.Card,
        title = { Text("Add task") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(200) }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth().mcTag("mc-work-title"))
                OutlinedTextField(goal, { goal = it.take(2000) }, label = { Text("Goal and how to prove it") }, minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth().mcTag("mc-work-goal"))
                OutlinedTextField(folder, { folder = it.take(1024) }, label = { Text("Folder on the PC (full path)") }, singleLine = true, modifier = Modifier.fillMaxWidth().mcTag("mc-work-folder"))
                if (accounts.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (listOf("") + accounts).forEach { a -> FilterChip(selected = account == a, onClick = { account = a }, label = { Text(a.ifEmpty { "Any" }) }) }
                }
                Text("The chat starts with AUTO on: it does not ask before it works.", color = Mc.Warn, fontSize = 13.sp)
                if (error.isNotBlank()) Text(error, color = Mc.Warn, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank() && goal.isNotBlank() && folder.isNotBlank(),
                onClick = { onAdd(body) }, modifier = Modifier.mcTag("mc-work-save")) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
