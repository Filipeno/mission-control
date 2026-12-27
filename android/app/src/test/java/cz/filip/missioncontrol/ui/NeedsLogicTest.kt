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

    private fun row(id: String, kind: String, at: String, chat: String = "", title: String = "", extra: String = "") =
        """{"id":"approval:$id","approval_id":"$id","kind":"$kind","chat_id":"$chat","chat_title":"$title","created_at":"$at"$extra}"""
    private fun needs(vararg rows: String) = NeedsParse.snapshot(JSONObject("""{"items":[${rows.joinToString(",")}]}""")).items

    @Test fun groupsByChatOldestFirst() {
        val l = needs(
            row("a3", "approval", "2026-12-15T11:00:00Z", "c1", "One"),
            row("q1", "question", "2026-12-15T10:30:00Z", "c1", "One"),      // both kinds sit together under their chat
            row("b1", "approval", "2026-12-15T09:00:00Z", "c2", "Two"),
            row("a1", "approval", "2026-12-15T10:00:00Z", "c1", ""))         // a blank title takes the chat's other title
        val g = NeedsLogic.groups(l)
        assertEquals(listOf("Two", "One"), g.map { it.title })               // the chat that waits longest is on top
        assertEquals(listOf("a1", "q1", "a3"), g[1].items.map { it.approvalId })
        val now = java.time.Instant.parse("2026-12-15T12:00:00Z").epochSecond
        assertEquals("3 waiting · oldest 2 h ago", NeedsLogic.groupSub(g[1], now))
    }

    @Test fun tappedNotificationComesFirst() {
        val l = needs(row("b1", "approval", "2026-12-15T09:00:00Z", "c2", "Two"), row("a1", "approval", "2026-12-15T10:00:00Z", "c1", "One"),
            row("a2", "approval", "2026-12-15T11:00:00Z", "c1", "One"))
        for (id in listOf("a2", "approval:a2")) {
            val g = NeedsLogic.groups(l, wantedId = id)
            assertEquals(listOf("One", "Two"), g.map { it.title }); assertEquals(listOf("a2", "a1"), g[0].items.map { it.approvalId })
        }
    }

    @Test fun groupsWithoutChatIdUseTitleThenKind() {
        val g = NeedsLogic.groups(needs(
            row("a1", "approval", "2026-12-15T10:00:00Z", "", "Same"), row("a2", "approval", "2026-12-15T11:00:00Z", "", "Same"),
            row("j1", "job_failed", "2026-12-15T12:00:00Z"), row("j2", "job_failed", "nonsense"), row("z", "new_kind", "")))
        assertEquals(listOf("Same", "Failed jobs", "New kind"), g.map { it.title })
        assertEquals(listOf("j1", "j2"), g[1].items.map { it.approvalId })   // no readable time: last
        assertEquals("1 waiting", NeedsLogic.groupSub(g[2]))
    }

    @Test fun onlyAnswerableRowsGetButtonsInsideAMixedGroup() {
        val at = "2026-12-15T10:00:00Z"
        val l = needs(row("ok", "approval", at, "c", "C"), row("q", "question", at, "c", "C"),
            row("exp", "approval", at, "c", "C", ""","expired":true"""), row("nd", "question", at, "c", "C", ""","decidable":false"""),
            row("inf", "approval", at, "c", "C", ""","informational":true"""), row("infd", "approval", at, "c", "C", ""","informational":true,"decidable":true"""),
            row("job", "job_failed", at, "c", "C", ""","decidable":true"""))
        assertEquals(1, NeedsLogic.groups(l).size)
        assertEquals(listOf("ok", "q"), l.filter { NeedsLogic.answerable(it) }.map { it.approvalId })
    }

    @Test fun inputIsReadableNotJson() {
        assertEquals("git push\nrm x", NeedsLogic.inputSummary("""{"description":"Push","command":"git push\nrm x"} [mc-desk: sha 12ab]"""))
        assertEquals("D:\\a.kt", NeedsLogic.inputSummary("""{"file_path":"D:\\a.kt","content":"x"}"""))
        assertEquals("ls -la", NeedsLogic.inputSummary("ls -la"))
        assertEquals("", NeedsLogic.inputSummary("""{"n":1}"""))
    }

    @Test fun oldFailuresAndTheirText() {
        val now = java.time.Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        val l = needs(row("old", "job_failed", "2026-12-14T11:00:00Z", extra = ""","helper":"gemini","error":"No answer","line":"x""""),
            row("new", "note_failed", "2026-12-15T11:00:00Z"), row("a", "approval", "2026-12-01T11:00:00Z"), row("nodate", "job_failed", ""))
        assertEquals(listOf("old"), l.filter { NeedsLogic.isOldFailure(it, now) }.map { it.approvalId })
        val j = l[0] as cz.filip.missioncontrol.data.UnknownNeed
        assertEquals("gemini", j.subject); assertEquals("No answer · x", j.detail)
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

    @Test fun expiredRowsAreNotAnswerable() {
        val s = NeedsParse.snapshot(JSONObject("""{"items":[
          {"id":"approval:a1","kind":"approval","approval_id":"a1","tool":"Bash","created_at":"2026-12-18T10:00:00Z",
           "decidable":true,"expires_at":"2026-12-18T21:00:00Z","expired":false,
           "tiers":{"allow":"0","deny":"0","deny_text":"0","always":null}},
          {"id":"approval:a2","kind":"approval","approval_id":"a2","tool":"Bash","created_at":"2026-12-18T11:00:00Z",
           "decidable":false,"expires_at":"2026-12-18T19:00:00Z","expired":true}
        ],"total":2,"badge_total":1,"mc_online":true}"""))
        assertEquals(listOf("a1"), s.items.filter { NeedsLogic.answerable(it) }.map { it.approvalId })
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

    @Test fun aCardIsLabelledInTheSingular() {
        assertEquals("Approval", NeedsLogic.cardLabel("approval"))
        assertEquals("Failed job", NeedsLogic.cardLabel("job_failed"))
        assertEquals("Blocked chats", NeedsLogic.cardLabel("chat_blocked"))
    }

    /** Rows as mc-desk's needs.go builds them: a stopped chat is "chat_blocked" with state "exited". */
    @Test fun onlyAnExitedChatIsStoppedAndCanStartAgain() {
        fun chat(kind: String, state: String, chatId: String = "c1") = needs(
            """{"id":"chat:$chatId","kind":"$kind","chat_id":"$chatId","chat_title":"Backup","state":"$state","reason":"$state","note":"claude process exited: exit status 1","created_at":"2026-12-15T10:00:00Z"}""")[0]
        val stopped = chat("chat_blocked", "exited")
        assertTrue(NeedsLogic.isStopped(stopped)); assertEquals("Stopped", NeedsLogic.cardLabel(stopped))
        assertEquals("claude process exited: exit status 1", (stopped as cz.filip.missioncontrol.data.UnknownNeed).note)
        val silent = chat("chat_stale", "working")
        assertFalse(NeedsLogic.isStopped(silent)); assertEquals("No activity", NeedsLogic.cardLabel(silent))
        for (s in listOf("queued", "usage_queued", "waiting")) assertFalse(s, NeedsLogic.isStopped(chat("chat_blocked", s)))
        assertFalse(NeedsLogic.isStopped(chat("chat_blocked", "exited", "")))
    }

    @Test fun answeredHelperQuestionsAreNotListed() {
        val d = org.json.JSONObject("""{"questions":[{"id":"a","state":"answered"},{"id":"b","state":"open"},{"id":"c","state":"sent"}]}""")
        org.junit.Assert.assertEquals(listOf("b", "c"), NeedsLogic.openQuestions(d).map { it.getString("id") })
        org.junit.Assert.assertEquals(0, NeedsLogic.openQuestions(null).size)
    }

    @Test fun parkedOnlyWhileInTheFuture() {
        val parked = org.json.JSONObject("""{"codex":2000,"agy":500}""")
        org.junit.Assert.assertEquals(2000.0, NeedsLogic.parkedUntil(parked, "codex", 1000)!!, 0.0)
        org.junit.Assert.assertNull(NeedsLogic.parkedUntil(parked, "agy", 1000))
        org.junit.Assert.assertNull(NeedsLogic.parkedUntil(parked, "claude", 1000))
    }

    @Test fun badgeLeavesOutOlderFailures() {
        val now = java.time.Instant.now()
        val s = NeedsParse.snapshot(JSONObject("""{"badge_total":2,"total":2,"items":[
            {"id":"job:new","kind":"job_failed","created_at":"$now"},
            {"id":"job:old","kind":"job_failed","created_at":"${now.minusSeconds(3 * 86400)}"}]}"""))
        assertEquals(1, NeedsLogic.total(s))
    }
}
