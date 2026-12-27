package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.WorkItem
import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutFixesTest {
    @Test fun networkChipNamesHowThePiIsReached() {
        assertEquals("Offline" to false, netName(reachable = false, vpn = true, wifi = true))
        assertEquals("Checking…" to null, netName(reachable = null, vpn = false, wifi = true))   // first load: not Offline
        assertEquals("VPN" to true, netName(reachable = true, vpn = true, wifi = true))
        assertEquals("Home Wi-Fi" to true, netName(reachable = true, vpn = false, wifi = true))
        assertEquals("Connected" to true, netName(reachable = true, vpn = false, wifi = false))
    }

    @Test fun contextChipShowsLowNumbersToo() = assertEquals("ctx 12%", ctxLabel(12))

    @Test fun aChatWithQueuedTasksStaysAChat() {
        fun chat(id: String, state: String = "idle", archived: Boolean = false) =
            DeskChatSummary(id = id, engine = "claude", model = "", effort = "", folder = "", title = "Chat $id", state = state,
                auto = false, lastActivity = "", archived = archived)
        fun task(id: String, chatId: String) = WorkItem(id, "Task $id", "", "", emptyList(), "queued", "", "", chatId)
        val (moved, loose) = LaterTasks.split(
            listOf(task("1", "a"), task("2", "a"), task("3", ""), task("4", "busy"), task("5", "old")),
            listOf(chat("a"), chat("busy", state = "working"), chat("old", archived = true)), emptySet())
        assertEquals(listOf("Chat a"), moved.map { it.first.title })
        assertEquals(listOf("1", "2"), moved.single().second.map { it.id })
        assertEquals(listOf("3", "4", "5"), loose.map { it.id })
    }

    @Test fun talkIsMadeOnceWhenMarkingFails() {
        val made = mutableSetOf<String>()
        var created = 0
        var fail = true
        val tap = { runCatching { talkItThrough("i1", made, { created++ }, { if (fail) error("offline") }) } }
        tap()
        fail = false
        tap()
        assertEquals(1, created)
        assertEquals(emptySet<String>(), made)
    }
}
