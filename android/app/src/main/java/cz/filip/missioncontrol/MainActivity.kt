package cz.filip.missioncontrol

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.DateRange
import cz.filip.missioncontrol.ui.*
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.Store
import cz.filip.missioncontrol.data.Updater
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import cz.filip.missioncontrol.push.Notifs
import cz.filip.missioncontrol.push.EventService
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.testTag
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.Needs
import cz.filip.missioncontrol.data.shouldLogOut
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cz.filip.missioncontrol.widget.McWidget

internal data class Tab(val title: String, val icon: ImageVector)

internal val tabs = listOf(
    Tab(Tabs.titles[Tabs.OVERVIEW], Icons.Filled.Info),
    Tab(Tabs.titles[Tabs.NEEDS], Icons.Filled.Home),
    Tab(Tabs.titles[Tabs.CHATS], Icons.Filled.Email),
    Tab(Tabs.titles[Tabs.BOARD], Icons.Filled.DateRange),
    Tab(Tabs.titles[Tabs.SYSTEMS], Icons.Filled.Build),
    Tab(Tabs.titles[Tabs.MORE], Icons.Filled.Settings),
    Tab(Tabs.titles[Tabs.QUEUE], Icons.Filled.Menu),
    Tab(Tabs.titles[Tabs.PROJECTS], Icons.Filled.List),
)

class MainActivity : FragmentActivity() {
    companion object {
        /** Set by "+ New": open the New session sheet (Chats), or the Add task form (Queue). */
        val wantNewSession = mutableStateOf(false)
        val wantAddTask = mutableStateOf(false)
        /** Set by the widget / a notification / a deep link: which tab to open (a Tabs constant), and whether to ask "Put the PC to sleep?". */
        val wantTab = mutableIntStateOf(-1)
        val wantSleep = mutableStateOf(false)
        const val EXTRA_SESSION = "mc_session"
        const val EXTRA_DOC = "mc_doc"
        /** Board / Systems segment to show with the tab (Tabs.BOARD_* / Tabs.SYS_*). */
        const val EXTRA_BOARD = "mc_board"
        const val EXTRA_SYSTEMS = "mc_systems"
        /** Set by a notification tap or a plan card: open this doc in the Board tab, Docs segment. */
        val wantDoc = mutableStateOf("")
        /** Set by a notification tap: open this Claude session (Chats tab). */
        val wantSession = mutableStateOf("")
        /** Set by a Needs notification tap: highlight this need on the Needs tab. */
        val wantNeedsId = mutableStateOf("")
        /** Set by the palette: open the New chat sheet with this engine preselected. */
        val wantNewChatEngine = mutableStateOf("")
        /** Set by the palette: open Graphify (More tab) seeded with this query/path. */
        val wantGraphify = mutableStateOf("")
        val wantBoard = mutableIntStateOf(-1)
        val wantSystems = mutableIntStateOf(-1)
    }

    private fun readIntent(i: android.content.Intent?) {
        if (i == null) return
        // The explicit tab first; then the more specific extras (a session, a doc, a need) win over it.
        val t = i.getIntExtra(McWidget.EXTRA_TAB, -1)
        if (Tabs.valid(t)) { wantTab.intValue = t }
        i.removeExtra(McWidget.EXTRA_TAB)
        i.getIntExtra(EXTRA_BOARD, -1).takeIf { it >= 0 }?.let { wantBoard.intValue = it }
        i.removeExtra(EXTRA_BOARD)
        i.getIntExtra(EXTRA_SYSTEMS, -1).takeIf { it >= 0 }?.let { wantSystems.intValue = it }
        i.removeExtra(EXTRA_SYSTEMS)
        i.getStringExtra(Needs.EXTRA_NEEDS_ID)?.takeIf { it.isNotBlank() }?.let { wantNeedsId.value = it; wantTab.intValue = Tabs.NEEDS; i.removeExtra(Needs.EXTRA_NEEDS_ID) }
        i.getStringExtra(EXTRA_SESSION)?.takeIf { it.isNotBlank() }?.let { wantSession.value = it; wantTab.intValue = Tabs.CHATS; i.removeExtra(EXTRA_SESSION) }
        i.getStringExtra(EXTRA_DOC)?.takeIf { it.isNotBlank() }?.let { wantDoc.value = it; wantTab.intValue = Tabs.BOARD; wantBoard.intValue = Tabs.BOARD_DOCS; i.removeExtra(EXTRA_DOC) }
        if (i.getBooleanExtra(McWidget.EXTRA_SLEEP, false)) { wantSleep.value = true; wantTab.intValue = Tabs.SYSTEMS; wantSystems.intValue = Tabs.SYS_DEVICES; i.removeExtra(McWidget.EXTRA_SLEEP) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readIntent(intent)
        enableEdgeToEdge()
        Notifs.createChannels(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        EventService.start(this)
        Store.keepBuildAddresses(this)
        kotlin.concurrent.thread { Updater.check(applicationContext) }   // at most every 12 h
        if (Store.token(this) != null) kotlin.concurrent.thread {
            runCatching { if (cz.filip.missioncontrol.data.Signer.needsRegister(this)) cz.filip.missioncontrol.data.Signer.register(this) }
            runCatching { cz.filip.missioncontrol.data.TapEnrol.sync(this) }   // files this phone's approval key on the Pi
        }
        val act = this
        setContent { McTheme { Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { App(onLoggedIn = { EventService.start(act); askBatteryExemption(); kotlin.concurrent.thread { runCatching { cz.filip.missioncontrol.data.Signer.register(act) }; runCatching { cz.filip.missioncontrol.data.TapEnrol.sync(act) } } }) } } }
    }

    /** Without it, Doze cuts the connection and notifications arrive late (same as the PC Waker app). */
    private fun askBatteryExemption() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) runCatching {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName")))
        }
    }
}

private fun prefs(c: android.content.Context) = c.applicationContext.getSharedPreferences("mc", android.content.Context.MODE_PRIVATE)

@Composable
private fun App(onLoggedIn: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var loggedIn by remember { mutableStateOf(Store.token(ctx) != null) }
    // A deep link (widget, notification) names its tab; otherwise Home when something waited last time, else the place left last.
    fun wanted() = Tabs.route(MainActivity.wantTab.intValue, MainActivity.wantBoard.intValue, MainActivity.wantSystems.intValue)
    var selected by rememberSaveable {
        val target = MainActivity.wantTab.intValue
        mutableIntStateOf(if (Tabs.valid(target)) wanted().place
            else Tabs.startTab(-1, prefs(ctx).getInt("last_needs", 0), prefs(ctx).getInt("last_tab", Tabs.NEEDS)))
    }
    var page by rememberSaveable { mutableStateOf(if (Tabs.valid(MainActivity.wantTab.intValue)) wanted().page else "") }
    // The place the gear was opened from: it stays lit and Back returns to it.
    var origin by rememberSaveable { mutableIntStateOf(if (selected in Tabs.bar) selected else Tabs.NEEDS) }
    var recordClass by rememberSaveable { mutableStateOf(false) }
    var paletteOpen by rememberSaveable { mutableStateOf(false) }
    var artifactsFor by remember { mutableStateOf<Pair<String, String>?>(null) }   // chatId to title
    fun go(place: Int, to: String = "") {
        if (place in Tabs.bar) origin = place
        selected = place; page = to; recordClass = false; artifactsFor = null
    }
    // Which tab has an open session (Chats/Needs), -1 = none. The bottom nav hides inside an
    // open session (D02: keyboard + composer need the height; back arrow is in the header),
    // and only for that tab, so a deep link to another tab still shows the nav.
    var sessionOpenTab by remember { mutableIntStateOf(-1) }
    // Tab switch must not dispose session/tab state (D03): each tab's saveable state is held
    // here and restored when the tab comes back.
    val tabHolder = rememberSaveableStateHolder()
    var userChose by rememberSaveable { mutableStateOf(MainActivity.wantTab.intValue >= 0) }
    val logout = { Store.setToken(ctx, null); Store.setDeskChats(ctx, ""); DeskChatsCache.chats = null; EventService.stop(ctx); loggedIn = false; recordClass = false }
    val openSettings = { userChose = true; go(Tabs.MORE, Pages.SETTINGS) }
    val openPage: (String) -> Unit = { to -> userChose = true; page = to }

    // The top arrow does what system Back does, so an open document or to-do closes to its list first.
    val backPresses = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    BackHandler(enabled = (page.isNotEmpty() || selected == Tabs.MORE) && !recordClass && artifactsFor == null) {
        if (page.isNotEmpty()) page = Pages.parent(page) else go(origin)
    }
    BackHandler(enabled = recordClass) { recordClass = false }
    BackHandler(enabled = artifactsFor != null) { artifactsFor = null }
    val want = MainActivity.wantTab.intValue
    LaunchedEffect(want) {
        if (want >= 0) {
            val r = wanted()
            go(r.place, r.page); userChose = true
            MainActivity.wantTab.intValue = -1; MainActivity.wantBoard.intValue = -1; MainActivity.wantSystems.intValue = -1
        }
    }

    // The Needs data layer lives here, not in the Needs screen, so the badge is right on every tab.
    val snap by Needs.snapshot.collectAsState()
    val needsSeq by Needs.needsSeq.collectAsState()
    val badge = needsBadge()
    LaunchedEffect(loggedIn) {
        if (!loggedIn) return@LaunchedEffect
        Needs.probeCaps(ctx); Needs.retryPending(ctx)
        if (Needs.refresh(ctx).shouldLogOut) logout()
    }
    LaunchedEffect(needsSeq) { if (loggedIn && needsSeq >= 0 && Needs.refresh(ctx).shouldLogOut) logout() }
    val onHome = selected == Tabs.NEEDS && page.isEmpty()
    val onChats = selected == Tabs.CHATS && page.isEmpty()
    androidx.lifecycle.compose.LifecycleResumeEffect(loggedIn, onHome, onChats) {
        var on = loggedIn
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            while (on) {
                delay(20_000)
                if (!onHome) {
                    if (Needs.needsAvailable.value && Needs.refresh(ctx).shouldLogOut) { logout(); break }
                    Needs.retryPending(ctx)
                }
                if (!onHome && !onChats) runCatching {
                    val d = withContext(kotlinx.coroutines.Dispatchers.IO) { Api.get(ctx, "/api/claude") }
                    val l = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Api.get(ctx, "/api/sessions") }.getOrNull() }
                    LegacyNeeds.count = LegacyNeeds.countOf(d, l)
                }
            }
        }
        onPauseOrDispose { on = false; job.cancel() }
    }
    // First answer of a cold start: if something waits and the user has not chosen a tab, land on Needs.
    LaunchedEffect(snap != null) { if (snap != null && !userChose && badge > 0) { go(Tabs.NEEDS); userChose = true } }
    LaunchedEffect(selected) { prefs(ctx).edit().putInt("last_tab", selected).apply() }
    LaunchedEffect(badge) { prefs(ctx).edit().putInt("last_needs", badge).apply() }

    // Inside an open chat both bars go: the keyboard and the composer need the height.
    val inChat = page.isEmpty() && sessionOpenTab == selected
    val bars = loggedIn && !recordClass && artifactsFor == null && !inChat
    Scaffold(
        containerColor = Mc.Bg,
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        topBar = {
            if (bars) Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)), contentAlignment = Alignment.TopCenter) {
                TopBar(
                    title = when { page.isNotEmpty() -> Pages.title(page); else -> Tabs.titles[selected] },
                    onBack = if (page.isNotEmpty()) ({ backPresses?.onBackPressed() ?: run { page = Pages.parent(page) } }) else null,
                    gearLit = selected == Tabs.MORE,
                    onSearch = { paletteOpen = true },
                    onNew = { item ->
                        userChose = true
                        when (item) {
                            NewItem.Chat -> { go(Tabs.CHATS); MainActivity.wantNewChatEngine.value = " " }
                            NewItem.Session -> { go(Tabs.CHATS); MainActivity.wantNewSession.value = true }
                            NewItem.Task -> { go(Tabs.CHATS, Pages.QUEUE); MainActivity.wantAddTask.value = true }
                            NewItem.Idea -> go(Tabs.PROJECTS, Pages.IDEAS)
                            NewItem.Inbox -> go(selected, Pages.INBOX)
                            NewItem.Record -> recordClass = true
                        }
                    },
                    onGear = { userChose = true; go(Tabs.MORE) },
                )
            }
        },
        bottomBar = {
            if (bars) NavigationBar(containerColor = Mc.Nav) {
                Tabs.bar.forEach { i ->
                    val tab = tabs[i]
                    val count = if (i == Tabs.NEEDS) badge else 0
                    NavigationBarItem(
                        selected = i == if (selected in Tabs.bar) selected else origin,
                        onClick = { go(i); userChose = true },
                        icon = {
                            if (count > 0) BadgedBox(badge = { Badge { Text("$count") } }) { Icon(tab.icon, contentDescription = null) }
                            else Icon(tab.icon, contentDescription = null)
                        },
                        label = { CapFontScale { val narrow = narrowWindow(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp)
                            Text(tab.title, fontSize = if (narrow) 10.sp else 11.sp, letterSpacing = if (narrow) 0.sp else androidx.compose.ui.unit.TextUnit.Unspecified, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) } },
                        modifier = Modifier.testTag("mc-tab-" + tab.title.lowercase()).semantics { if (count > 0) contentDescription = "${tab.title}, $count waiting" },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Mc.Accent, selectedTextColor = Mc.Accent,
                            indicatorColor = Mc.NavSelected,
                            unselectedIconColor = Mc.NavIdle, unselectedTextColor = Mc.NavIdle,
                        ),
                    )
                }
            }
        },
    ) { inner ->
        // consumeWindowInsets: the screens' own imePadding must not add the bottom bar's height a second time.
        Column(Modifier.padding(inner).consumeWindowInsets(inner).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (loggedIn && Updater.updateAvailable && page != Pages.SETTINGS) {
                Text("Update ${Updater.latest?.name} available · tap to install", color = Mc.OnAccent, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth().background(Mc.Warn).mcTag("mc-main-open-settings").clickable { openSettings() }
                        .padding(horizontal = 16.dp, vertical = 12.dp))
            }
            val full = loggedIn && artifactsFor == null && !recordClass && page == Pages.GRAPHIFY   // the graph uses the whole window
            val m = if (full) Modifier.weight(1f) else Modifier.weight(1f).cockpitWidth()
            val holderKey = when {
                !loggedIn -> "login"
                artifactsFor != null -> "artifacts"
                recordClass -> "record"
                else -> "tab:$selected:$page"
            }
            tabHolder.SaveableStateProvider(holderKey) {
                when {
                    !loggedIn -> LoginScreen(onDone = { loggedIn = true; onLoggedIn() }, modifier = m)
                    artifactsFor != null -> ArtifactsScreen(
                        chatId = artifactsFor!!.first, chatTitle = artifactsFor!!.second,
                        onBack = { artifactsFor = null }, onLoggedOut = logout, modifier = m)
                    recordClass -> RecordClassScreen(onBack = { recordClass = false }, modifier = m)
                    page.startsWith(Pages.PROJECT) -> ProjectPage(page.removePrefix(Pages.PROJECT), logout, m)
                    page == Pages.QUEUE -> WorkScreen(onLoggedOut = logout, modifier = m,
                        onOpenChat = { id -> MainActivity.wantSession.value = id; userChose = true; go(Tabs.CHATS) })
                    page == Pages.AGENTS -> AgentsScreen(onLoggedOut = logout, modifier = m)
                    page == Pages.TODO -> TodoScreen(openSettings, logout, m)
                    page == Pages.ACTIVITY -> HomeScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m,
                        onOpenTodos = { openPage(Pages.TODO) }, onOpenRecord = { recordClass = true },
                        section = HomeSection.Overview, onOpenNeeds = { go(Tabs.NEEDS); userChose = true })
                    page == Pages.INBOX -> InboxPage(m)
                    page == Pages.DOCS -> DocsScreen(openSettings, logout, m)
                    page == Pages.PLAN -> PlanScreen(openSettings, logout, m)
                    page == Pages.IDEAS -> IdeasPage(logout, m)
                    page == Pages.SCHOOL -> SchoolPage(openPage, onRecord = { recordClass = true }, modifier = m)
                    page == Pages.HARDWARE -> SystemScreen(openSettings, logout, m)
                    page == Pages.LIMITS -> LimitsScreen(openPage, m)
                    page == Pages.USAGE -> UsageScreen(logout, m)
                    page == Pages.QUOTA -> QuotaScreen(logout, m)
                    page == Pages.HELPERS -> ClaudeScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m, section = ClaudeSection.Usage)
                    page == Pages.RULES -> RulesScreen(logout, m)
                    page == Pages.SETTINGS -> SettingsScreen(onBack = {}, onLoggedOut = logout, modifier = m, showBack = false)
                    page == Pages.ROUTINES -> RoutinesScreen(onLoggedOut = logout, modifier = m)
                    page == Pages.OFFLOAD -> OffloadScreen(onLoggedOut = logout, modifier = m)
                    page == Pages.GRAPHIFY -> GraphifyScreen(onLoggedOut = logout, modifier = m)
                    page == Pages.EXTRAS -> ExtrasScreen(onLoggedOut = logout, modifier = m)
                    selected == Tabs.CHATS -> ClaudeScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m, section = ClaudeSection.Chats,
                        onOpenPage = openPage,
                        onSessionOpenChanged = { open -> sessionOpenTab = if (open) Tabs.CHATS else if (sessionOpenTab == Tabs.CHATS) -1 else sessionOpenTab })
                    selected == Tabs.PROJECTS -> ProjectsScreen(openPage, m)
                    selected == Tabs.SYSTEMS -> HomeScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m, section = HomeSection.Devices,
                        sleepAsk = MainActivity.wantSleep.value, onSleepAsked = { MainActivity.wantSleep.value = false },
                        extra = { DevicesExtra(openPage, logout) })
                    selected == Tabs.MORE -> GearScreen(openPage, logout, m)
                    else -> NeedsScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m,
                        onSessionOpenChanged = { open -> sessionOpenTab = if (open) Tabs.NEEDS else if (sessionOpenTab == Tabs.NEEDS) -1 else sessionOpenTab },
                        onOpenPage = openPage)
                }
            }
        }
    }
    if (loggedIn && paletteOpen) PaletteSheet(
        nav = PaletteNav(
            onOpenChat = { chatId, _ ->
                go(Tabs.CHATS); userChose = true
                MainActivity.wantSession.value = chatId
            },
            onOpenNeeds = { needsId ->
                go(Tabs.NEEDS); userChose = true
                if (needsId.isNotBlank()) MainActivity.wantNeedsId.value = needsId
            },
            onOpenPlan = { needsId, _ ->
                go(Tabs.NEEDS); userChose = true
                if (needsId.isNotBlank()) MainActivity.wantNeedsId.value = needsId
            },
            onNewChat = { engine, _ ->
                go(Tabs.CHATS); userChose = true
                MainActivity.wantNewChatEngine.value = engine.ifBlank { " " }
            },
            onOpenArtifacts = { chatId, title -> artifactsFor = chatId to title },
            onLoggedOut = logout,
            onOpenExtras = { go(Tabs.MORE, Pages.EXTRAS); userChose = true },
            onOpenGraphify = { q ->
                go(Tabs.MORE, Pages.GRAPHIFY); userChose = true
                MainActivity.wantGraphify.value = q
            },
        ),
        onClose = { paletteOpen = false },
    )
}
