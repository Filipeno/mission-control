package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.Question
import cz.filip.missioncontrol.data.QuestionNeed
import cz.filip.missioncontrol.data.QuestionOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatsFirstTest {
    private val now = 2_000_000L
    private fun chat(id: String, ago: Long = 60, state: String = "idle", pinned: Boolean = false, archived: Boolean = false) =
        DeskChatSummary(id, "claude", "", "", "C:\\demo\\x", id, state, false, lastActivity = (now - ago).toString(), pinned = pinned, archived = archived)

    @Test fun everyChatIsListedExactlyOnce() {
        val chats = listOf(chat("needs"), chat("new"), chat("pinned-old", ago = 200_000, pinned = true), chat("working-old", ago = 200_000, state = "working"),
            chat("old", ago = 90_000), chat("later", ago = 200_000), chat("gone", archived = true))
        val s = ChatSplit.split(chats, waiting = setOf("needs"), laterIds = setOf("later"), nowS = now)
        assertEquals(listOf("pinned-old", "needs", "new", "working-old"), s.main.map { it.id })   // pinned first, the waiting one listed and marked
        assertEquals(listOf("old"), s.older.map { it.id })
        assertEquals(listOf("later"), s.later.map { it.id })
        assertEquals(listOf("gone"), s.archived.map { it.id })
        assertEquals(3, s.behind)
    }

    @Test fun aWaitingChatStaysOnTheFirstScreenHoweverOld() {
        val s = ChatSplit.split(listOf(chat("old", ago = 200_000)), waiting = setOf("old"), laterIds = emptySet(), nowS = now)
        assertEquals(listOf("old"), s.main.map { it.id })
    }

    @Test fun usageReachesTheTopLineFromEightyPercent() {
        assertNull(usageTopLabel(79.9, 50.0))
        assertNull(usageTopLabel(null, null))
        assertEquals("5 h 80%", usageTopLabel(80.0, 41.0))
        assertEquals("week 92%", usageTopLabel(null, 92.0))
        assertEquals("5 h 85% · week 90%", usageTopLabel(85.0, 90.0))
    }

    private fun q(multi: Boolean, options: Int, questions: Int = 1) = QuestionNeed("i", "a", 1, "AskUserQuestion", "", "c", "t", "", false, "mc-desk",
        List(questions) { n -> Question("q$n", "", List(options) { QuestionOption("o$it", "") }, multi) }, null)

    @Test fun onlyASingleShortChoiceIsAnsweredFromTheRow() {
        assertEquals(listOf("o0", "o1"), rowChoices(q(multi = false, options = 2)))
        assertEquals(emptyList<String>(), rowChoices(q(multi = true, options = 2)))
        assertEquals(emptyList<String>(), rowChoices(q(multi = false, options = 5)))
        assertEquals(emptyList<String>(), rowChoices(q(multi = false, options = 2, questions = 2)))
    }

    private fun need(chat: String, expired: Boolean) = QuestionNeed("i$chat", "a$chat", 1, "AskUserQuestion", "", chat, "t", "", false, "mc-desk",
        emptyList(), null, decidable = !expired, expired = expired)

    @Test fun aChatWithOnlyAnExpiredRequestStaysUnderChats() {
        val chats = listOf(chat("hub"))
        assertEquals(setOf("live", "gate", "hub"), ChatSplit.inNeeds(listOf(need("live", false), need("gone", true)), listOf("gate"), listOf("hub"), chats))
    }

    @Test fun errorsAreSentences() {
        assertEquals("The Pi or the PC had a problem (error 500).", plainError(500, "boom"))
        assertEquals("The PC is asleep.", plainError(503, "offline", "The PC is asleep."))
        assertEquals("Pi not reachable (home Wi-Fi or VPN?)", plainError(0, "Pi not reachable (home Wi-Fi or VPN?)"))
        assertEquals("The login has expired. Log in again.", plainError(401, "Error 401"))
    }
}
