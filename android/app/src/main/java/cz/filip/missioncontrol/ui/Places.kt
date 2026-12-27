package cz.filip.missioncontrol.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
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
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.Pages
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.NeedsSnapshot
import cz.filip.missioncontrol.data.QuestionNeed
import cz.filip.missioncontrol.data.UsageLogic
import cz.filip.missioncontrol.data.UsageView
import cz.filip.missioncontrol.data.Work
import cz.filip.missioncontrol.data.WorkApi
import cz.filip.missioncontrol.data.WorkItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The entries of "+ New". */
enum class NewItem(val label: String) {
    Chat("New chat"), Session("New session"), Task("Add task"), Idea("Idea"), Inbox("Note to Claude's inbox"), Record("Record a class")
}

/** The one header of every place and page: the title, then Search, + New and the gear, always in the same corner. */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, gearLit: Boolean, onSearch: () -> Unit, onNew: (NewItem) -> Unit, onGear: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.cockpitWidth().padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack, modifier = Modifier.mcTag("mc-top-back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Mc.Text)
        }
        Box(Modifier.weight(1f)) {
            CapFontScale(ROW_FONT_SCALE) {
                Text(title, color = Mc.Text, fontSize = if (onBack == null) 22.sp else 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.mcTag("mc-top-title"))
            }
        }
        IconButton(onClick = onSearch, modifier = Modifier.testTag("mc-palette-fab").semantics { contentDescription = "Search, command palette" }) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = Mc.Muted)
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.mcTag("mc-top-new")) { Icon(Icons.Filled.Add, contentDescription = "New", tint = Mc.Muted) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                NewItem.entries.forEach { item ->
                    DropdownMenuItem(text = { Text(item.label) }, modifier = Modifier.mcTag("mc-new-${item.name.lowercase()}"),
                        onClick = { menu = false; onNew(item) })
                }
            }
        }
        IconButton(onClick = onGear, modifier = Modifier.mcTag("mc-top-gear")) {
            Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = if (gearLit) Mc.Accent else Mc.Muted)
        }
    }
}

/** One card holding several rows, split by lines. */
@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = Mc.Card, shape = McCardShape, border = BorderStroke(1.dp, Mc.Border), modifier = Modifier.fillMaxWidth()) {
        Column(content = content)
    }
}

/** Long to-do, project and task names are cut, so one of them cannot fill the screen. */
internal const val ROW_TITLE_LINES = 2

/** A row in a [Group]: a title, maybe one plain line under it, and a chevron. */
@Composable
fun LinkRow(title: String, tag: String, sub: String = "", subColor: androidx.compose.ui.graphics.Color = Mc.Muted, first: Boolean = false,
            dot: androidx.compose.ui.graphics.Color? = null, onClick: () -> Unit) {
    if (!first) HorizontalDivider(color = Mc.Border)
    Row(Modifier.fillMaxWidth().mcTag(tag).clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = ROW_TITLE_LINES, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, color = subColor, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Mc.Muted)
    }
}

/** A switch row in a [Group]; [checked] null = not known, so it cannot be flipped. */
@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean?, tag: String, first: Boolean = false, onChange: (Boolean) -> Unit) {
    if (!first) HorizontalDivider(color = Mc.Border)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Mc.Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked == true, enabled = checked != null, onCheckedChange = onChange, modifier = Modifier.mcTag(tag),
            colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent))
    }
}

@Composable
fun PageColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/** A GET that repeats while the screen is on; keeps the last good answer. */
@Composable
fun <T> polled(everyMs: Long, key: Any?, fetch: suspend () -> T): Pair<T?, String?> {
    var value by remember(key) { mutableStateOf<T?>(null) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed, key) {
        while (resumed) {
            try { value = withContext(Dispatchers.IO) { fetch() }; error = null }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "mc-pi is not reachable" }
            delay(everyMs)
        }
    }
    return value to error
}

/** Home's first line: is the PC on, and how much of Claude is used. Says nothing it does not know. */
@Composable
fun HomeStatus(onOpenPage: (String) -> Unit) {
    val ctx = LocalContext.current
    val home = polled(10_000, "home") { Api.get(ctx, "/api/home") }
    val usage = polled(30_000, "usage") { UsageLogic.parse(Api.get(ctx, "/api/usage")) }.first
    val pc = home.first?.optJSONObject("pc")
    val online = pc?.optBoolean("online") == true
    Row(Modifier.fillMaxWidth().mcTag("mc-home-status").clickable { onOpenPage(Pages.LIMITS) }.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (online && home.second == null) Mc.Good else Mc.Idle))
        Spacer(Modifier.width(8.dp))
        val pcText = if (home.second != null) "Pi not answering" else if (pc == null) "PC ?" else if (online) "PC is on" else "PC is asleep"
        val used = usage?.limits?.fivePct?.let { "Claude ${it.toInt()}% used" }
        Text(listOfNotNull(pcText, used).joinToString("  ·  "), color = Mc.Muted, fontSize = 15.sp)
    }
}

/** The first open to-dos under what waits; a tap opens the list, where they are closed. */
@Composable
fun HomeTodo(onOpenPage: (String) -> Unit) {
    val ctx = LocalContext.current
    val d = polled(10_000, "todos") { Api.get(ctx, "/api/todos") }.first ?: return
    TodoCount.open = d.optInt("open_count")
    val open = d.optJSONArray("open")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    Label("To-do")
    Group {
        open.take(3).forEachIndexed { i, t -> LinkRow(t.optString("title"), "mc-home-todo", first = i == 0) { onOpenPage(Pages.TODO) } }
        LinkRow(if (open.isEmpty()) "Nothing to do" else "All to-dos · ${d.optInt("open_count")}", "mc-home-todos", first = open.isEmpty()) { onOpenPage(Pages.TODO) }
    }
}

@Composable
fun HomeActivity(onOpenPage: (String) -> Unit) {
    Group { LinkRow("Everything that happened", "mc-home-activity", first = true) { onOpenPage(Pages.ACTIVITY) } }
}

/** The work queue's tasks, for the Chats place ([LaterTasks] picks the ones that start later). */
@Composable
fun workItems(): List<WorkItem> {
    val ctx = LocalContext.current
    val work = polled(10_000, "work") { WorkApi.parse(Api.get(ctx, "/api/desk/work")) }.first
    return work?.items.orEmpty()
}

/** Chat id -> what it asks, from the Needs snapshot (only requests that can still be answered). */
fun needsByChat(s: NeedsSnapshot?): Map<String, String> =
    s?.items.orEmpty().filter { it.chatId.isNotBlank() && NeedsLogic.answerable(it) }.associate { n ->
        n.chatId to when (n) {
            is ApprovalNeed -> "Asks to use ${toolShort(n.tool)}"
            is QuestionNeed -> "Asks you a question"
            else -> "Needs you"
        }
    }

/** The gear: every switch and every page that is not one of the four places. */
@Composable
fun GearScreen(onOpenPage: (String) -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var guard by remember { mutableStateOf<UsageView?>(null) }
    var work by remember { mutableStateOf<Work?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }

    suspend fun load() {
        try { guard = UsageLogic.parse(withContext(Dispatchers.IO) { Api.get(ctx, "/api/usage") }); error = "" }
        catch (e: ApiError) { if (e.code == 401) onLoggedOut() else error = e.message ?: "" }
        try { work = WorkApi.parse(withContext(Dispatchers.IO) { Api.get(ctx, "/api/desk/work") }) }
        catch (e: ApiError) { if (e.code == 401) onLoggedOut() }
    }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) { while (resumed) { if (!busy) load(); delay(5000) } }

    fun post(path: String, body: JSONObject) {
        busy = true
        scope.launch {
            try { withContext(Dispatchers.IO) { Api.post(ctx, path, body) } }
            catch (e: ApiError) { Toast.makeText(ctx, e.plain, Toast.LENGTH_LONG).show() }
            load(); busy = false
        }
    }

    PageColumn(modifier) {
        if (error.isNotBlank()) McCard { Text(error, color = Mc.Warn, fontSize = 14.sp) }
        val g = guard?.takeIf { it.exists }
        val w = work?.takeIf { it.available }
        Label("Claude")
        Group {
            val lim = g?.limits
            val used = listOfNotNull(lim?.fivePct?.let { "${it.toInt()}% now" }, lim?.sevenPct?.let { "${it.toInt()}% this week" }).joinToString(", ")
            LinkRow("Limits", "mc-gear-limits", used, first = true) { onOpenPage(Pages.LIMITS) }
            ToggleRow("Block Opus", "Saves your limit", g?.settings?.opusBlock, "mc-gear-block-opus") { post("/api/usage/settings", JSONObject().put("opus_block", it)) }
            ToggleRow("Start waiting chats", "The queue starts chats by itself", w?.let { !it.paused }, "mc-gear-work") { post("/api/desk/work/switch", WorkApi.switchBody(it)) }
            ToggleRow("Move long chats", "Continues in a fresh chat", g?.settings?.autoHandoff, "mc-gear-handoff") { post("/api/usage/settings", JSONObject().put("auto_handoff", it)) }
            LinkRow("Allowed without asking", "mc-gear-rules") { onOpenPage(Pages.RULES) }
        }
        Label("App")
        Group {
            LinkRow("Notifications and app", "mc-gear-settings", "Alerts, updates, this phone", first = true) { onOpenPage(Pages.SETTINGS) }
            LinkRow("Repeating jobs", "mc-gear-routines") { onOpenPage(Pages.ROUTINES) }
            LinkRow("Where new chats run", "mc-gear-offload") { onOpenPage(Pages.OFFLOAD) }
        }
        Label("Tools")
        Group {
            LinkRow("Extras", "mc-gear-extras", "Inbox, digest, agent browser", first = true) { onOpenPage(Pages.EXTRAS) }
            LinkRow("Graphify", "mc-gear-graphify", "Files and how they connect") { onOpenPage(Pages.GRAPHIFY) }
            LinkRow("Helper jobs", "mc-gear-agents") { onOpenPage(Pages.AGENTS) }
        }
        Label("All pages")
        Group {
            LinkRow("To-do", "mc-gear-todo", first = true) { onOpenPage(Pages.TODO) }
            LinkRow("Queue", "mc-gear-queue") { onOpenPage(Pages.QUEUE) }
            LinkRow("Documents", "mc-gear-docs") { onOpenPage(Pages.DOCS) }
            LinkRow("Plans", "mc-gear-plan") { onOpenPage(Pages.PLAN) }
            LinkRow("Activity", "mc-gear-activity") { onOpenPage(Pages.ACTIVITY) }
            LinkRow("PC and services", "mc-gear-hardware") { onOpenPage(Pages.HARDWARE) }
        }
    }
}

/** The three usage pages the app has, in one place. */
@Composable
fun LimitsScreen(onOpenPage: (String) -> Unit, modifier: Modifier = Modifier) {
    PageColumn(modifier) {
        Group {
            LinkRow("Usage guard", "mc-limits-guard", "Limits, running chats, switches, connectors", first = true) { onOpenPage(Pages.USAGE) }
            LinkRow("Quota", "mc-limits-quota", "Usage over time and costs") { onOpenPage(Pages.QUOTA) }
            LinkRow("Usage and helpers", "mc-limits-helpers", "Helper jobs left and the hub log") { onOpenPage(Pages.HELPERS) }
        }
    }
}
