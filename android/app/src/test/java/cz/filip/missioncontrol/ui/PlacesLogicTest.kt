package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.WorkItem
import org.junit.Assert.assertEquals
import org.junit.Test

class PlacesLogicTest {
    private fun chat(id: String, state: String = "idle", folder: String = "", pinned: Boolean = false, archived: Boolean = false, at: String = "") =
        DeskChatSummary(id, "claude", "", "", folder, "Title $id", state, false, lastActivity = at, pinned = pinned, archived = archived)

    private fun ids(l: List<DeskChatSummary>) = l.map { it.id }

    @Test fun everyChatIsInOneGroup() {
        val chats = listOf(chat("ask", "working", pinned = true), chat("work", "running", pinned = true), chat("pin", pinned = true),
            chat("old"), chat("gone", "working", archived = true), chat("later"), chat("wait", "waiting"))
        val g = ChatGroups.group(chats, "", needIds = setOf("ask", "gone"), laterIds = setOf("later"))
        assertEquals(listOf("ask", "wait"), ids(g.needs))
        assertEquals(listOf("work"), ids(g.working))
        assertEquals(listOf("pin"), ids(g.pinned))
        assertEquals(listOf("old"), ids(g.earlier))
        assertEquals(listOf("gone"), ids(g.archived))
        assertEquals(6, g.total)
    }

    private fun task(state: String, title: String = "Task $state", chat: String = state) =
        WorkItem(state, title, "", "", emptyList(), state, "", "", chat)

    @Test fun onlyTasksThatHaveNotStartedStartLater() {
        val all = listOf("queued", "limited", "running", "filip", "stuck", "failed", "done", "cancelled").map { task(it) }
        assertEquals(listOf("queued", "limited"), LaterTasks.startsLater(all, "").map { it.state })
    }

    @Test fun aChatStaysFindableWhenOnlyItsOwnTitleMatches() {
        val later = LaterTasks.startsLater(listOf(task("queued", "Nightly check", chat = "a")), "title a")
        assertEquals(emptyList<String>(), later.map { it.id })
        val g = ChatGroups.group(listOf(chat("a")), "title a", emptySet(), later.map { it.chatId }.toSet())
        assertEquals(listOf("a"), ids(g.earlier))
    }

    @Test fun searchFiltersEveryGroup() {
        val g = ChatGroups.group(listOf(chat("a"), chat("b", "working")), "title b", emptySet())
        assertEquals(1, g.total)
        assertEquals(listOf("b"), ids(g.working))
    }

    @Test fun projectsThatNeedYouComeFirst() {
        val now = 2_000_000_000L
        val chats = listOf(
            chat("1", "working", folder = "D:\\sample\\busy"), chat("2", folder = "/sample/Asks/"),
            chat("3", folder = "/sample/fresh", at = (now - 86_400).toString()), chat("4", folder = "/sample/stale", at = (now - 40 * 86_400).toString()),
        )
        val rows = ProjectList.rows(listOf("stale", "fresh", "busy", "ideas", "asks"), listOf("ideas", "ideas"), chats, setOf("2"), now)
        assertEquals(listOf("asks", "ideas", "busy", "fresh", "stale"), rows.map { it.name })
        assertEquals(listOf("1 chat needs you", "2 suggestions", "1 chat working", "Nothing new", "Nothing new"), rows.map { it.line })
        assertEquals(listOf(true, true, true, true, false), rows.map { it.active })
    }

    @Test fun onlyButtonsTheServerCanDo() {
        assertEquals(listOf(true, false, false), listOf("open", "applied", "dismissed").map(ServerRules::waiting))
        assertEquals(listOf("new", "kept"), listOf("new", "kept", "routed", "queued", "processing").filter(ServerRules::canTalk))
        assertEquals(listOf("new", "queued"), listOf("new", "queued", "routed", "processing", "skipped").filter(ServerRules::canTriage))
        assertEquals("drafting", ServerRules.nextStep("intake", 0))
        assertEquals(null, ServerRules.nextStep("drafting", 0))
        assertEquals("critique", ServerRules.nextStep("drafting", 1))
        assertEquals(null, ServerRules.nextStep("merge", 3))   // "sent" is set only when its chat starts
        assertEquals("done", ServerRules.nextStep("sent", 0))
        assertEquals(listOf(true, false, false), listOf("https://example.com/a", "https://example.com/a read this", "a note").map(ServerRules::isLink))
    }
}
