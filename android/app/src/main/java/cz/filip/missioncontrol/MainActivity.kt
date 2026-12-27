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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import cz.filip.missioncontrol.ui.SearchFab
import cz.filip.missioncontrol.ui.cockpitWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Menu
import cz.filip.missioncontrol.ui.WorkScreen
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.FloatingActionButton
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
import cz.filip.missioncontrol.ui.BoardScreen
import cz.filip.missioncontrol.ui.ClaudeScreen
import cz.filip.missioncontrol.ui.ClaudeSection
import cz.filip.missioncontrol.ui.HomeSection
import cz.filip.missioncontrol.ui.LegacyNeeds
import cz.filip.missioncontrol.ui.MoreScreen
import cz.filip.missioncontrol.ui.NeedsScreen
import cz.filip.missioncontrol.ui.SystemsScreen
import cz.filip.missioncontrol.ui.needsBadge
import cz.filip.missioncontrol.ui.ArtifactsScreen
import cz.filip.missioncontrol.ui.PaletteNav
import cz.filip.missioncontrol.ui.PaletteSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cz.filip.missioncontrol.ui.HomeScreen
import cz.filip.missioncontrol.ui.LoginScreen
import cz.filip.missioncontrol.ui.Mc
import cz.filip.missioncontrol.ui.McTheme
import cz.filip.missioncontrol.ui.RecordClassScreen
import cz.filip.missioncontrol.ui.TodoCount
import cz.filip.missioncontrol.ui.mcTag
import cz.filip.missioncontrol.widget.McWidget

internal data class Tab(val title: String, val icon: ImageVector)

internal val tabs = listOf(
    Tab(Tabs.titles[Tabs.OVERVIEW], Icons.Filled.Info),
    Tab(Tabs.titles[Tabs.NEEDS], Icons.Filled.Home),
    Tab(Tabs.titles[Tabs.CHATS], Icons.Filled.Email),
    Tab(Tabs.titles[Tabs.BOARD], Icons.Filled.List),
    Tab(Tabs.titles[Tabs.SYSTEMS], Icons.Filled.Build),
    Tab(Tabs.titles[Tabs.MORE], Icons.Filled.MoreVert),
    Tab(Tabs.titles[Tabs.QUEUE], Icons.Filled.Menu),
)

private const val MORE_USAGE = 0
private const val MORE_ROUTINES = 1
private const val MORE_EXTRAS = 2
private const val MORE_SETTINGS = 3
private const val MORE_GRAPHIFY = 4

class MainActivity : FragmentActivity() {
    companion object {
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
        if (i.getBooleanExtra(McWidget.EXTRA_SLEEP, false)) { wantSleep.value = true; wantTab.intValue = Tabs.OVERVIEW; i.removeExtra(McWidget.EXTRA_SLEEP) }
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
    // A deep link (widget, notification) names its tab; otherwise Needs when something waited last time, else the tab left last.
    var selected by rememberSaveable {
        val target = MainActivity.wantTab.intValue
        mutableIntStateOf(Tabs.startTab(target, prefs(ctx).getInt("last_needs", 0), prefs(ctx).getInt("last_tab", Tabs.NEEDS)))
    }
    var boardSeg by rememberSaveable { mutableIntStateOf(Tabs.BOARD_DOCS) }
    var sysSeg by rememberSaveable { mutableIntStateOf(Tabs.SYS_DEVICES) }
    var moreSeg by rememberSaveable { mutableIntStateOf(MORE_USAGE) }
    var recordClass by rememberSaveable { mutableStateOf(false) }
    var paletteOpen by rememberSaveable { mutableStateOf(false) }
    var artifactsFor by remember { mutableStateOf<Pair<String, String>?>(null) }   // chatId to title
    // Which tab has an open session (Chats/Needs), -1 = none. The bottom nav hides inside an
    // open session (D02: keyboard + composer need the height; back arrow is in the header),
    // and only for that tab, so a deep link to another tab still shows the nav.
    var sessionOpenTab by remember { mutableIntStateOf(-1) }
    // Tab switch must not dispose session/tab state (D03): each tab's saveable state is held
    // here and restored when the tab comes back.
    val tabHolder = rememberSaveableStateHolder()
    var userChose by rememberSaveable { mutableStateOf(MainActivity.wantTab.intValue >= 0) }
    val logout = { Store.setToken(ctx, null); Store.setDeskChats(ctx, ""); cz.filip.missioncontrol.ui.DeskChatsCache.chats = null; EventService.stop(ctx); loggedIn = false; recordClass = false }
    val openSettings = { selected = Tabs.MORE; moreSeg = MORE_SETTINGS; recordClass = false }

    BackHandler(enabled = selected !in Tabs.bar && !recordClass && artifactsFor == null) { selected = Tabs.MORE }
    BackHandler(enabled = recordClass) { recordClass = false }
    BackHandler(enabled = artifactsFor != null) { artifactsFor = null }
    val want = MainActivity.wantTab.intValue
    LaunchedEffect(want) { if (want >= 0) { selected = want; userChose = true; recordClass = false; MainActivity.wantTab.intValue = -1 } }
    val wb = MainActivity.wantBoard.intValue
    LaunchedEffect(wb) { if (wb >= 0) { boardSeg = wb; MainActivity.wantBoard.intValue = -1 } }
    val ws = MainActivity.wantSystems.intValue
    LaunchedEffect(ws) { if (ws >= 0) { sysSeg = ws; MainActivity.wantSystems.intValue = -1 } }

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
    androidx.lifecycle.compose.LifecycleResumeEffect(loggedIn, selected) {
        var on = loggedIn
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            while (on) {
                delay(20_000)
                if (selected != Tabs.NEEDS) {
                    if (Needs.needsAvailable.value && Needs.refresh(ctx).shouldLogOut) { logout(); break }
                    Needs.retryPending(ctx)
                }
                if (selected != Tabs.NEEDS && selected != Tabs.CHATS) runCatching {
                    val d = withContext(kotlinx.coroutines.Dispatchers.IO) { Api.get(ctx, "/api/claude") }
                    val l = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Api.get(ctx, "/api/sessions") }.getOrNull() }
                    LegacyNeeds.count = LegacyNeeds.countOf(d, l)
                }
            }
        }
        onPauseOrDispose { on = false; job.cancel() }
    }
    // First answer of a cold start: if something waits and the user has not chosen a tab, land on Needs.
    LaunchedEffect(snap != null) { if (snap != null && !userChose && badge > 0) { selected = Tabs.NEEDS; userChose = true } }
    LaunchedEffect(selected) { prefs(ctx).edit().putInt("last_tab", selected).apply() }
    LaunchedEffect(badge) { prefs(ctx).edit().putInt("last_needs", badge).apply() }

    LaunchedEffect(selected, boardSeg, sysSeg, moreSeg, sessionOpenTab) { SearchFab.hidden = false }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(ime, density) { androidx.compose.runtime.derivedStateOf { ime.getBottom(density) > 0 } }
    Scaffold(
        containerColor = Mc.Bg,
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        floatingActionButton = {
            // Hidden inside an open session like the bottom nav: there it overlapped the composer's mic/send.
            // Also away while typing or reading further down, and above the idea box: it covered that box's Send.
            // Home has none: its search button sits in the header, where it covers no answer button.
            if (loggedIn && !recordClass && artifactsFor == null && sessionOpenTab != selected && !typing && !SearchFab.hidden &&
                selected != Tabs.NEEDS) FloatingActionButton(
                onClick = { paletteOpen = true },
                containerColor = Mc.Accent, contentColor = Mc.OnAccent,
                modifier = Modifier.padding(bottom = if (selected == Tabs.CHATS) SearchFab.dock else 0.dp).testTag("mc-palette-fab").semantics { contentDescription = "Search, command palette" },
            ) { Icon(Icons.Filled.Search, contentDescription = null) }
        },
        bottomBar = {
            if (loggedIn && !recordClass && artifactsFor == null && sessionOpenTab != selected) NavigationBar(containerColor = Mc.Nav) {
                Tabs.bar.forEach { i ->
                    val tab = tabs[i]
                    val count = if (i == Tabs.NEEDS) badge else 0
                    NavigationBarItem(
                        selected = i == Tabs.barFor(selected),
                        onClick = { selected = i; userChose = true },
                        icon = {
                            if (count > 0) BadgedBox(badge = { Badge { Text("$count") } }) { Icon(tab.icon, contentDescription = null) }
                            else Icon(tab.icon, contentDescription = null)
                        },
                        label = { cz.filip.missioncontrol.ui.CapFontScale { val narrow = cz.filip.missioncontrol.ui.narrowWindow(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp)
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
        Column(Modifier.padding(inner).consumeWindowInsets(inner).fillMaxSize().nestedScroll(SearchFab.scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            if (loggedIn && Updater.updateAvailable && !(selected == Tabs.MORE && moreSeg == MORE_SETTINGS)) {
                Text("Update ${Updater.latest?.name} available · tap to install", color = Mc.OnAccent, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth().background(Mc.Warn).mcTag("mc-main-open-settings").clickable { openSettings() }
                        .padding(horizontal = 16.dp, vertical = 12.dp))
            }
            val wide = loggedIn && artifactsFor == null && !recordClass && selected == Tabs.MORE   // More caps itself: its graph is full width
            val m = if (wide) Modifier.weight(1f) else Modifier.weight(1f).cockpitWidth()
            val holderKey = when {
                !loggedIn -> "login"
                artifactsFor != null -> "artifacts"
                recordClass -> "record"
                else -> "tab:$selected"
            }
            tabHolder.SaveableStateProvider(holderKey) {
                when {
                    !loggedIn -> LoginScreen(onDone = { loggedIn = true; onLoggedIn() }, modifier = m)
                    artifactsFor != null -> ArtifactsScreen(
                        chatId = artifactsFor!!.first, chatTitle = artifactsFor!!.second,
                        onBack = { artifactsFor = null }, onLoggedOut = logout, modifier = m)
                    recordClass -> RecordClassScreen(onBack = { recordClass = false }, modifier = m)
                    selected == Tabs.OVERVIEW -> HomeScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m,
                        onOpenTodos = { selected = Tabs.BOARD; boardSeg = Tabs.BOARD_TODO }, onOpenRecord = { recordClass = true },
                        sleepAsk = MainActivity.wantSleep.value, onSleepAsked = { MainActivity.wantSleep.value = false },
                        section = HomeSection.Overview, onOpenNeeds = { selected = Tabs.NEEDS; userChose = true })
                    selected == Tabs.NEEDS -> NeedsScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m,
                        onSessionOpenChanged = { open -> sessionOpenTab = if (open) Tabs.NEEDS else if (sessionOpenTab == Tabs.NEEDS) -1 else sessionOpenTab },
                        onSearch = { paletteOpen = true })
                    selected == Tabs.CHATS -> ClaudeScreen(onSettings = openSettings, onLoggedOut = logout, modifier = m, section = ClaudeSection.Chats,
                        onSessionOpenChanged = { open -> sessionOpenTab = if (open) Tabs.CHATS else if (sessionOpenTab == Tabs.CHATS) -1 else sessionOpenTab })
                    selected == Tabs.QUEUE -> WorkScreen(onLoggedOut = logout, modifier = m,
                        onOpenChat = { id -> MainActivity.wantSession.value = id; selected = Tabs.CHATS; userChose = true })
                    selected == Tabs.BOARD -> BoardScreen(seg = boardSeg, onSeg = { boardSeg = it }, onSettings = openSettings, onLoggedOut = logout, modifier = m)
                    selected == Tabs.SYSTEMS -> SystemsScreen(seg = sysSeg, onSeg = { sysSeg = it }, onSettings = openSettings, onLoggedOut = logout, modifier = m)
                    else -> MoreScreen(seg = moreSeg, onSeg = { moreSeg = it }, onSettings = openSettings, onLoggedOut = logout, modifier = m,
                        onOpenOverview = { selected = Tabs.OVERVIEW; userChose = true },
                        onOpenBoard = { selected = Tabs.BOARD; userChose = true })
                }
            }
        }
    }
    if (loggedIn && paletteOpen) PaletteSheet(
        nav = PaletteNav(
            onOpenChat = { chatId, _ ->
                selected = Tabs.CHATS; userChose = true
                MainActivity.wantSession.value = chatId
            },
            onOpenNeeds = { needsId ->
                selected = Tabs.NEEDS; userChose = true
                if (needsId.isNotBlank()) MainActivity.wantNeedsId.value = needsId
            },
            onOpenPlan = { needsId, _ ->
                selected = Tabs.NEEDS; userChose = true
                if (needsId.isNotBlank()) MainActivity.wantNeedsId.value = needsId
            },
            onNewChat = { engine, _ ->
                selected = Tabs.CHATS; userChose = true
                MainActivity.wantNewChatEngine.value = engine.ifBlank { " " }
            },
            onOpenArtifacts = { chatId, title -> artifactsFor = chatId to title },
            onLoggedOut = logout,
            onOpenExtras = { selected = Tabs.MORE; moreSeg = MORE_EXTRAS; userChose = true },
            onOpenGraphify = { q ->
                selected = Tabs.MORE; moreSeg = MORE_GRAPHIFY; userChose = true
                MainActivity.wantGraphify.value = q
            },
        ),
        onClose = { paletteOpen = false },
    )
}
