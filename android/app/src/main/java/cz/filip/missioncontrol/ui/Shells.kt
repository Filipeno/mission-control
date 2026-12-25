package cz.filip.missioncontrol.ui

import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cz.filip.missioncontrol.MainActivity
import cz.filip.missioncontrol.Tabs

/** Board = Docs | To-do | Plan. A doc waiting to open (notification, plan card) forces the Docs segment, because only Docs can open it. */
@Composable
fun BoardScreen(seg: Int, onSeg: (Int) -> Unit, onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val docWaiting = MainActivity.wantDoc.value.isNotBlank()
    val shown = if (docWaiting) Tabs.BOARD_DOCS else seg
    Column(modifier) {
        SegmentBar(listOf("Docs", if (TodoCount.open > 0) "To-do · ${TodoCount.open}" else "To-do", "Plan"), shown, onSeg, Modifier.padding(horizontal = 16.dp).padding(top = 12.dp))
        val m = Modifier.weight(1f)
        when (shown) {
            Tabs.BOARD_PLAN -> PlanScreen(onSettings, onLoggedOut, m)
            Tabs.BOARD_TODO -> TodoScreen(onSettings, onLoggedOut, m)
            else -> DocsScreen(onSettings, onLoggedOut, m)
        }
    }
}

/** Systems = Devices | Hardware | Rules (always-allow) | Usage (guard) | Quota (daemon usage dashboard). Five segments: labels stay short so 360 dp does not clip. */
@Composable
fun SystemsScreen(seg: Int, onSeg: (Int) -> Unit, onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        SegmentBar(listOf("Devices", "Hardware", "Rules", "Usage", "Quota"), seg, onSeg, Modifier.padding(horizontal = 16.dp).padding(top = 12.dp))
        val m = Modifier.weight(1f)
        when (seg) {
            Tabs.SYS_HARDWARE -> SystemScreen(onSettings, onLoggedOut, m)
            Tabs.SYS_RULES -> RulesScreen(onLoggedOut, m)
            Tabs.SYS_USAGE -> UsageScreen(onLoggedOut, m)
            Tabs.SYS_QUOTA -> QuotaScreen(onLoggedOut, m)
            else -> HomeScreen(onSettings = onSettings, onLoggedOut = onLoggedOut, modifier = m, section = HomeSection.Devices)
        }
    }
}

/** More = Usage | Routines | Extras | Settings | Graphify (files and how they connect) | Agents (queue, running, kill switch) | Offload (hosts card, profile). */
@Composable
fun MoreScreen(seg: Int, onSeg: (Int) -> Unit, onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier,
               onOpenOverview: () -> Unit = {}, onOpenBoard: () -> Unit = {}) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.cockpitWidth().padding(horizontal = 16.dp).padding(top = 8.dp)) {
            TextButton(onClick = onOpenOverview, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-more-overview")) { Text("Overview", color = Mc.Accent) }
            TextButton(onClick = onOpenBoard, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-more-board")) {
                Text(if (TodoCount.open > 0) "Board · ${TodoCount.open} to do" else "Board", color = Mc.Accent)
            }
        }
        SegmentBar(listOf("Usage", "Routines", "Extras", "Settings", "Graphify", "Agents", "Offload"), seg, onSeg, Modifier.cockpitWidth().padding(horizontal = 16.dp).padding(top = 12.dp))
        val m = if (seg == 4) Modifier.weight(1f) else Modifier.weight(1f).cockpitWidth()   // the graph uses the whole window
        when (seg) {
            1 -> RoutinesScreen(onLoggedOut = onLoggedOut, modifier = m)
            2 -> ExtrasScreen(onLoggedOut = onLoggedOut, modifier = m)
            3 -> SettingsScreen(onBack = {}, onLoggedOut = onLoggedOut, modifier = m, showBack = false)
            4 -> GraphifyScreen(onLoggedOut = onLoggedOut, modifier = m)
            5 -> AgentsScreen(onLoggedOut = onLoggedOut, modifier = m)
            6 -> OffloadScreen(onLoggedOut = onLoggedOut, modifier = m)
            else -> ClaudeScreen(onSettings = onSettings, onLoggedOut = onLoggedOut, modifier = m, section = ClaudeSection.Usage)
        }
    }
}
