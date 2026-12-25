package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design-S0 pure logic: per-card pending (D09), queue collapse/caps (D02), saveable
 *  encodings + per-chat draft key (D03), decided-card keys (D01). */
class DesignS0LogicTest {

    @Test fun pendingIsPerCardAndDoubleTapGuarded() {
        val empty = emptyMap<String, CardPending>()
        val one = beginPending(empty, "gate:g1", CardPending("Allowing…", PendingSide.Allow))!!
        // A second tap on the same card sends nothing (null), whatever the verb.
        assertNull(beginPending(one, "gate:g1", CardPending("Denying…", PendingSide.Deny)))
        // Another card (and the composer, which has no key here) is untouched.
        val two = beginPending(one, "gate:g2", CardPending("Denying…", PendingSide.Deny))!!
        assertEquals(setOf("gate:g1", "gate:g2"), two.keys)
        assertEquals("Allowing…", two["gate:g1"]?.verb)
        // Ending one leaves the other pending.
        assertEquals(setOf("gate:g2"), endPending(two, "gate:g1").keys)
        assertEquals(empty, endPending(empty, "gate:nope"))
    }

    @Test fun queueCollapsesUnderKeyboardUnlessExpanded() {
        assertTrue(queueCollapsed(imeOpen = true, userExpandedIme = false, manualCollapsed = false))
        assertFalse(queueCollapsed(imeOpen = true, userExpandedIme = true, manualCollapsed = true))
        assertFalse(queueCollapsed(imeOpen = false, userExpandedIme = false, manualCollapsed = false))
        assertTrue(queueCollapsed(imeOpen = false, userExpandedIme = true, manualCollapsed = true))
    }

    @Test fun panelCapsKeepTranscriptRoomUnderKeyboard() {
        assertEquals(132, panelMaxDp(imeOpen = true, slash = true))
        assertEquals(232, panelMaxDp(imeOpen = false, slash = true))
        assertEquals(160, panelMaxDp(imeOpen = true, slash = false))
        assertEquals(264, panelMaxDp(imeOpen = false, slash = false))
        // 360x740 phone, keyboard ~300 + header ~70 + composer ~66 + slash cap: the
        // transcript (the weight-1f remainder) stays above the 120dp floor (D02).
        assertTrue(740 - 300 - 70 - 66 - panelMaxDp(imeOpen = true, slash = true) >= 120)
        assertTrue(740 - 300 - 70 - 66 - 48 >= 120)   // collapsed queue header
    }

    @Test fun draftKeyIsPerChat() {
        assertEquals("draft:chat-1", Store.draftKey("chat-1"))
        assertTrue(Store.draftKey("chat-1") != Store.draftKey("chat-2"))
    }

    @Test fun decidedKeyNamesTheCardKind() {
        assertEquals("gate:g1", decidedKey("gate", "g1"))
        assertEquals("need:a1", decidedKey("need", "a1"))
        assertTrue(decidedKey("gate", "x") != decidedKey("legacy", "x"))
    }

    @Test fun picksAndOtherSurviveEncoding() {
        val picked = mapOf("Which?" to setOf("A", "B"), "Many?" to emptySet())
        assertEquals(picked, decodePicks(encodePicks(picked)))
        val other = mapOf("Which?" to "my own \"quoted\" answer\nsecond line")
        assertEquals(other, decodeOther(encodeOther(other)))
        assertEquals(emptyMap<String, Set<String>>(), decodePicks(""))
        assertEquals(emptyMap<String, String>(), decodeOther("not json"))
    }

    @Test fun deskSummarySurvivesEncoding() {
        val d = DeskChatSummary(
            id = "c1", engine = "local", model = "qwen36", effort = "", folder = "D:\\projekty\\mc",
            title = "Fix \"quotes\"", state = "working", auto = true, lastActivity = "2026-12-18",
            contextPct = 42, agent = "local", queueCount = 3,
        )
        val back = decodeDeskSummary(encodeDeskSummary(d))!!
        assertEquals(d.id, back.id); assertEquals(d.engine, back.engine); assertEquals(d.model, back.model)
        assertEquals(d.folder, back.folder); assertEquals(d.title, back.title); assertEquals(d.state, back.state)
        assertEquals(d.auto, back.auto); assertEquals(d.contextPct, back.contextPct)
        assertEquals(d.agent, back.agent); assertEquals(d.queueCount, back.queueCount)
        val bare = DeskChatSummary("c2", "claude", "", "", "", "", "idle", false)
        val bareBack = decodeDeskSummary(encodeDeskSummary(bare))!!
        assertNull(bareBack.contextPct); assertNull(bareBack.queueCount)
        assertNull(decodeDeskSummary(""))
        assertNull(decodeDeskSummary(encodeDeskSummary(null)))
        assertNull(decodeDeskSummary("not json"))
    }

    @Test fun cockpitWeekPctAndWorking() {
        val usage = org.json.JSONObject("""{"claude":{"windows":[
            {"seconds":18000,"used_pct":10},
            {"seconds":604800,"used_pct":99.6,"name":"opus"},
            {"seconds":604800,"used_pct":42.4,"name":"all"}]}}""")
        assertEquals(42, weekPct(usage))
        assertNull(weekPct(null))
        assertNull(weekPct(org.json.JSONObject("{}")))
        assertEquals(2, workingCount(listOf("working", "idle", "Busy", "sleeping")))
    }

    @Test fun aShortWindowKeepsTheComposerOnScreen() {
        // phone on its side: 360 high, keyboard ~200, bars ~24, composer ~66; the header is hidden while typing
        assertTrue(360 - 200 - 24 - 66 - panelMaxDp(imeOpen = true, slash = true, windowDp = 360) >= 0)
        assertTrue(360 - 48 - 75 - 66 - 48 - panelMaxDp(imeOpen = false, slash = false, windowDp = 360) >= 48)
        assertFalse(shortWindow(640)); assertTrue(shortWindow(360))
    }

    @Test fun modelNamesAndPathsStayReadable() {
        assertEquals("sonnet-5-6", shortModel("claude-sonnet-5-6"))
        assertEquals("gpt-5.4-codex", shortModel("gpt-5.4-codex"))
        assertEquals("Bash in D:\u2060\\a\\b", wholeDrive("Bash in D:\\a\\b"))
        assertEquals("http://x", wholeDrive("http://x"))
    }
}
