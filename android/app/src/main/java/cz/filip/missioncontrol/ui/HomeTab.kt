package cz.filip.missioncontrol.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.Pages
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.Desk
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Store
import cz.filip.missioncontrol.data.UsageLogic
import cz.filip.missioncontrol.data.WorkApi

/** One tappable line of a Home card. */
@Composable
internal fun HomeLine(text: String, tag: String, onClick: () -> Unit, trailing: String = "", color: androidx.compose.ui.graphics.Color = Mc.Text,
                      size: Int = 14, weight: FontWeight = FontWeight.SemiBold) {
    Row(Modifier.fillMaxWidth().mcTag(tag).clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = color, fontSize = size.sp, lineHeight = (size + 4).sp, fontWeight = weight, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (trailing.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Text(trailing, color = Mc.Muted, fontSize = 12.sp, maxLines = 1) }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Mc.Muted)
    }
}

/** Claude usage, one line. The second account's 5-hour figure comes with the work queue; the app gets no more of it. */
@Composable
fun HomeUsage(onOpenPage: (String) -> Unit) {
    val ctx = LocalContext.current
    val limits = polled(30_000, "home-usage") { UsageLogic.parse(Api.get(ctx, "/api/usage")) }.first?.limits
    val second = polled(30_000, "home-accounts") { WorkApi.parse(Api.get(ctx, "/api/desk/work")) }.first
        ?.accounts?.firstOrNull { it.id != "main" && it.fiveHourPct != null }?.fiveHourPct
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(5_000); asked = true }
    val known = HomeLogic.usageWords(limits?.fivePct, limits?.sevenPct, limits?.fiveResets, limits?.sevenResets, second)
    // Its place is held while it loads, so the rows under it do not move under a finger.
    val words = known ?: if (asked) return else "usage …"
    val high = maxOf(limits?.fivePct ?: 0.0, limits?.sevenPct ?: 0.0) >= USAGE_IN_TOP_FROM
    Box(Modifier.padding(horizontal = 12.dp)) {
        Group { HomeLine("Claude $words", "mc-home-usage", { onOpenPage(Pages.USAGE) }, color = if (high) Mc.Warn else Mc.Muted, size = 12, weight = FontWeight.Normal) }
    }
}

/** Up to 3 working chats; one line when [waiting] requests leave no room. Hidden when none works. */
@Composable
fun HomeWorking(skip: Set<String>, waiting: Int, onOpen: (DeskChatSummary) -> Unit, onAll: () -> Unit) {
    val ctx = LocalContext.current
    val chats = polled(8_000, "home-chats") {
        (Desk.fetchChats(ctx) as? DeskResult.Ok)?.value?.also { DeskChatsCache.chats = it; Store.setDeskChats(ctx, encodeDeskChats(it)) }
            ?: throw IllegalStateException("no chats")
    }.let { (rows, error) -> rows.takeIf { error == null } }
    val working = chats.orEmpty().filter { !it.archived && it.id !in skip && ChatGroups.isWorking(it) }.sortedByDescending { it.lastActivity }
    if (working.isEmpty()) return
    // One line when the requests leave no room for the list.
    val short = waiting >= HomeLogic.ROWS || (waiting == 2 && working.size > 2)
    if (!short) Box(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) { Label("Working now") }
    Box(Modifier.padding(horizontal = 12.dp).padding(top = if (short) 4.dp else 0.dp)) {
        Group {
            if (short) HomeLine("${working.size} ${if (working.size == 1) "chat" else "chats"} working", "mc-home-working-all", onAll)
            else {
                working.take(HomeLogic.ROWS).forEachIndexed { i, c ->
                    if (i > 0) HorizontalDivider(color = Mc.Border)
                    HomeLine(c.title.ifBlank { c.engine.ifBlank { c.id } }, keyedTag("mc-home-working", c.id), { onOpen(c) }, shortAge(c.lastActivity))
                }
                if (working.size > HomeLogic.ROWS) {
                    HorizontalDivider(color = Mc.Border)
                    HomeLine("${working.size - HomeLogic.ROWS} more", "mc-home-working-more", onAll, color = Mc.Accent)
                }
            }
        }
    }
}

/** To-dos, failed jobs and problems the Pi already reports. A zero line is hidden, and so is an empty card. */
@Composable
fun HomeToday(failed: Int, oldFailed: Int, onOpenPage: (String) -> Unit) {
    val ctx = LocalContext.current
    val todos = polled(30_000, "home-todos") { Api.get(ctx, "/api/todos") }.first
    val problems = polled(30_000, "home-system") { Api.get(ctx, "/api/system").optJSONArray("problems") }.first
        ?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
    val open = todos?.optInt("open_count") ?: 0
    val first = todos?.optJSONArray("open")?.optJSONObject(0)?.optString("title").orEmpty()
    val lines = buildList<@Composable () -> Unit> {
        if (open > 0) add { HomeLine(listOf("$open ${if (open == 1) "to-do" else "to-dos"}", first).filter { it.isNotBlank() }.joinToString(": "), "mc-home-todos", { onOpenPage(Pages.TODO) }) }
        if (failed > 0) add { HomeLine("$failed failed ${if (failed == 1) "job" else "jobs"}", "mc-home-failed", { onOpenPage(Pages.NEEDS) }, color = Mc.Bad) }
        else if (oldFailed > 0) add { HomeLine("$oldFailed older ${if (oldFailed == 1) "failure" else "failures"}", "mc-home-failed", { onOpenPage(Pages.NEEDS) }, color = Mc.Muted) }
        if (problems.isNotEmpty()) add { HomeLine("Problem: ${problems.joinToString(", ")}", "mc-home-problem", { onOpenPage(Pages.HARDWARE) }, color = Mc.Bad) }
    }
    if (lines.isEmpty()) return
    Box(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) { Label("Today") }
    Box(Modifier.padding(horizontal = 12.dp)) {
        Group { lines.forEachIndexed { i, line -> if (i > 0) HorizontalDivider(color = Mc.Border); line() } }
    }
}
