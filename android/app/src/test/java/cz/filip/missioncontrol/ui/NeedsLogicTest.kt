package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.NeedsParse
import cz.filip.missioncontrol.data.QuestionNeed
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeedsLogicTest {
    private val snap = NeedsParse.snapshot(JSONObject("""{"items":[
      {"id":"approval:a1","kind":"approval","approval_id":"a1","version":2,"tool":"Bash","folder":"D:\\p","chat_title":"One","created_at":"2026-12-15T10:00:00Z","input":"ls",
       "tiers":{"allow":"0","deny":"0","deny_text":"0","always":"0"}},
      {"id":"approval:a2","kind":"approval","approval_id":"a2","version":1,"tool":"Edit","folder":"D:\\p","chat_title":"Two","created_at":"2026-12-15T11:00:00Z","input":"x",
       "tiers":{"allow":"0","deny":"0","deny_text":"0","always":"0"}},
      {"id":"approval:q1","kind":"question","approval_id":"q1","version":1,"tool":"AskUserQuestion","chat_title":"Q","created_at":"2026-12-15T09:00:00Z",
       "questions":[{"question":"Which?","header":"H","multiSelect":false,"options":[{"label":"A","description":"a"},{"label":"B","description":"b"}]},
                    {"question":"Many?","header":"H2","multiSelect":true,"options":[{"label":"X","description":""},{"label":"Y","description":""}]}],
       "tiers":{"answer":"0","other":"0","skip":"0"}},
      {"id":"gate:g1","kind":"approval","approval_id":"g1","tool":"Bash","informational":true,"created_at":"2026-12-15T08:00:00Z"}
    ],"total":9,"mc_online":false,"age_s":420,"cached":true,"error":"mc_offline","counts":{"approval":3,"question":1}}"""))

    @Test fun groupsByKindNewestFirstWithCounts() {
        val g = NeedsLogic.groups(snap.items)
        assertEquals(listOf("approval", "question", "info"), g.map { it.kind })
        assertEquals(listOf("a2", "a1"), g[0].items.map { it.approvalId })          // newest first
        assertEquals(1, g[1].items.size); assertEquals(1, g[2].items.size)
        assertEquals(listOf("a1", "a2"), NeedsLogic.groups(snap.items, wantedId = "approval:a1")[0].items.map { it.approvalId })   // tapped one first
    }

    @Test fun badgeUsesTotalNotListLength() {
        assertEquals(9, NeedsLogic.total(snap)); assertEquals(0, NeedsLogic.total(null))
    }

    @Test fun badgeUsesBadgeTotalWhenPresent() {
        // Round 6m: badge_total (still decidable) wins over total; absent, total is the fallback.
        val withBadge = NeedsParse.snapshot(JSONObject(
            """{"items":[],"total":9,"badge_total":2,"mc_online":true}"""))
        assertEquals(2, NeedsLogic.total(withBadge))
        val zero = NeedsParse.snapshot(JSONObject(
            """{"items":[],"total":9,"badge_total":0,"mc_online":true}"""))
        assertEquals(0, NeedsLogic.total(zero))
        assertNull(snap.badgeTotal)
    }

    @Test fun expiredAndNonDecidableGoToInfoGroup() {
        val s = NeedsParse.snapshot(JSONObject("""{"items":[
          {"id":"approval:a1","kind":"approval","approval_id":"a1","tool":"Bash","created_at":"2026-12-18T10:00:00Z",
           "decidable":true,"expires_at":"2026-12-18T21:00:00Z","expired":false,
           "tiers":{"allow":"0","deny":"0","deny_text":"0","always":null}},
          {"id":"approval:a2","kind":"approval","approval_id":"a2","tool":"Bash","created_at":"2026-12-18T11:00:00Z",
           "decidable":false,"expires_at":"2026-12-18T19:00:00Z","expired":true}
        ],"total":2,"badge_total":1,"mc_online":true}"""))
        val g = NeedsLogic.groups(s.items)
        assertEquals(listOf("a1"), g[0].items.map { it.approvalId })
        assertEquals(listOf("a2"), g[1].items.map { it.approvalId })
        assertTrue(s.items[1].expired); assertFalse(s.items[1].decidable)
        assertEquals("2026-12-18T21:00:00Z", s.items[0].expiresAt)
    }

    @Test fun offlineBanner() {
        assertEquals("mc-desk offline, last seen 7 min", NeedsLogic.banner(snap))
        assertNull(NeedsLogic.banner(null))
        assertNull(NeedsLogic.banner(NeedsParse.snapshot(JSONObject("""{"items":[],"mc_online":true}"""))))
        assertTrue(NeedsLogic.banner(NeedsParse.snapshot(JSONObject("""{"items":[],"mc_online":false,"error":"relay_auth"}""")))!!.contains("relay_auth"))
        assertEquals("mc-desk offline", NeedsLogic.banner(NeedsParse.snapshot(JSONObject("""{"items":[],"mc_online":false}"""))))
    }

    @Test fun alwaysOnlyWhenAllowed() {
        val a1 = snap.items[0] as ApprovalNeed
        assertTrue(a1.canAlways)
        val q = snap.items[2] as QuestionNeed
        assertEquals(2, q.questions.size)
        val ask = NeedsParse.need(JSONObject("""{"id":"approval:z","kind":"approval","tool":"AskUserQuestion","folder":"D:\\p","tiers":{"allow":"0","deny":"0","deny_text":"0","always":"0"}}""")) as ApprovalNeed
        assertFalse(ask.canAlways)
        val nofolder = NeedsParse.need(JSONObject("""{"id":"approval:y","kind":"approval","tool":"Bash","tiers":{"allow":"0","deny":"0","deny_text":"0","always":"0"}}""")) as ApprovalNeed
        assertFalse(nofolder.canAlways)
    }

    @Test fun questionSendDisabledUntilValid() {
        val q = snap.items[2] as QuestionNeed
        assertFalse(NeedsLogic.questionReady(q, emptyMap(), emptyMap()))
        assertFalse(NeedsLogic.questionReady(q, mapOf("Which?" to setOf("A")), emptyMap()))                  // second question open
        assertTrue(NeedsLogic.questionReady(q, mapOf("Which?" to setOf("A"), "Many?" to setOf("X", "Y")), emptyMap()))
        assertTrue(NeedsLogic.questionReady(q, mapOf("Which?" to setOf("A")), mapOf("Many?" to "my own")))   // Other counts
        assertFalse(NeedsLogic.questionReady(q, mapOf("Which?" to setOf("A")), mapOf("Many?" to "   ")))
    }

    @Test fun singleReplacesMultiToggles() {
        assertEquals(setOf("B"), NeedsLogic.toggle(setOf("A"), "B", multi = false))
        assertEquals(setOf("A", "B"), NeedsLogic.toggle(setOf("A"), "B", multi = true))
        assertEquals(emptySet<String>(), NeedsLogic.toggle(setOf("A"), "A", multi = true))
        val q = snap.items[2] as QuestionNeed
        assertEquals(mapOf("Which?" to listOf("A")), NeedsLogic.answersFor(q, mapOf("Which?" to setOf("A"), "Many?" to emptySet())))
        assertEquals(mapOf("Many?" to "hello"), NeedsLogic.otherFor(q, mapOf("Many?" to " hello ", "Which?" to "")))
    }

    @Test fun relativeTime() {
        val now = java.time.Instant.parse("2026-12-15T12:00:00Z").epochSecond
        assertEquals("1 h ago", NeedsLogic.relTime("2026-12-15T11:00:00Z", now))
        assertEquals("just now", NeedsLogic.relTime("2026-12-15T11:59:50Z", now))
        assertEquals("", NeedsLogic.relTime("nonsense", now)); assertEquals("", NeedsLogic.relTime(null, now))
    }

    @Test fun ruleKindParsed() {
        val r = NeedsParse.rules(JSONObject("""{"rules":[{"id":"d-1","source":"desktop","kind":"appcard","tool":"mcp__x__y","folder":"D:\\p","use_count":2}]}""")).rules[0]
        assertEquals("appcard", r.kind); assertEquals("desktop", r.source)
    }
}
