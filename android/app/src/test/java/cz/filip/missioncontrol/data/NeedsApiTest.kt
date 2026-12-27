package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Fake mc-pi: scripted replies, records every body. */
private class FakeTransport : NeedsTransport {
    val sent = ArrayList<Triple<String, String, String?>>()
    var script = ArrayDeque<Any>()          // RawReply or IOException
    override fun send(method: String, path: String, bodyText: String?): RawReply {
        sent += Triple(method, path, bodyText)
        val n = script.removeFirstOrNull() ?: RawReply(200, JSONObject("""{"ok":true,"id":"a1","action":"allow","version":2,"tier":"H"}"""))
        if (n is IOException) throw n
        return n as RawReply
    }
}

private fun reply(status: Int, json: String) = RawReply(status, JSONObject(json))

private const val SAMPLE = """{"items":[
 {"id":"approval:a1","approval_id":"a1","kind":"approval","version":1,"tool":"Bash","folder":"D:\\proj","chat_id":"c1","chat_title":"Chat 1",
  "input":"{\"command\":\"ls\"}","informational":false,"source":"daemon","created_at":"2026-12-15T12:00:00Z","risk_tier":null,
  "tiers":{"allow":"0","deny":"0","deny_text":"0","always":"0"}},
 {"id":"approval:p1","approval_id":"p1","kind":"approval","version":3,"tool":"ExitPlanMode","folder":"D:\\proj","informational":false,"source":"daemon",
  "tiers":{"allow":"0","deny":"0","deny_text":"0","always":null}},
 {"id":"approval:g1","approval_id":"g1","kind":"approval","version":1,"tool":"Bash","informational":true,"source":"gate"},
 {"id":"approval:q1","approval_id":"q1","kind":"question","version":1,"tool":"AskUserQuestion","folder":"D:\\proj","informational":false,"source":"daemon",
  "questions":[{"question":"Colour?","header":"c","multiSelect":false,"options":[{"label":"Red","description":""},{"label":"Blue","description":"b"}]},
               {"question":"Extras?","header":"e","multiSelect":true,"options":[{"label":"A","description":""},{"label":"B","description":""}]}],
  "tiers":{"answer":"0","other":"0","skip":"0"}}],
 "seq":5,"epoch":1000,"needs_seq":7,"mc_online":false,"age_s":42,"cached":true,"counts":{"approval":3,"question":1},"total":4,"truncated":false,
 "sources":{"daemon":3},"error":"relay_auth"}"""

private fun snapshot() = NeedsParse.snapshot(JSONObject(SAMPLE))
private fun approval(i: Int = 0) = snapshot().items[i] as ApprovalNeed
private fun question() = snapshot().items[3] as QuestionNeed

private class Env(var ids: Int = 0, var now: Long = 1_700_000_000L) {
    val t = FakeTransport()
    var raw: String? = null
    fun store() = PendingStore({ raw }, { raw = it })
    fun client() = NeedsClient(t, store(), { "mutation-id-${++ids}" }, { now })
}

class NeedsApiTest {
    @Test fun parsesSampleReply() {
        val s = snapshot()
        assertEquals(7L, s.needsSeq); assertFalse(s.mcOnline); assertTrue(s.cached); assertEquals(42, s.ageS)
        assertEquals(4, s.total); assertEquals(3, s.counts["approval"]); assertEquals("relay_auth", s.error)
        assertEquals(4, s.items.size)
        val a = s.items[0] as ApprovalNeed
        assertEquals("a1", a.approvalId); assertEquals("D:\\proj", a.folder); assertEquals("0", a.tiers!!.allow)
        assertEquals("0", a.tiers!!.deny); assertEquals("0", a.tiers!!.always); assertTrue(a.canAlways)
        assertFalse((s.items[1] as ApprovalNeed).canAlways)
        assertTrue(s.items[2].informational); assertNull((s.items[2] as ApprovalNeed).tiers)
        val q = s.items[3] as QuestionNeed
        assertEquals(2, q.questions.size); assertTrue(q.questions[1].multiSelect); assertEquals("Blue", q.questions[0].options[1].label)
        assertEquals("0", q.tiers!!.other)
        val r = NeedsParse.rules(JSONObject("""{"rules":[{"id":"ab12","source":"mc-desk","tool":"Bash","folder":"D:\\p","created_at":"x","created_by":"phone","last_used_at":null,"use_count":3},
            {"id":"d-9","source":"desktop","tool":"Read","folder":"D:\\p"}],"mc_online":true,"cached":false,"age_s":1}"""))
        assertEquals(listOf("mc-desk", "desktop"), r.rules.map { it.source }); assertNull(r.rules[0].lastUsedAt); assertEquals(3, r.rules[0].useCount)
    }

    @Test fun dismissOnlyWhenTheDaemonAllowsIt() {
        val yes = NeedsParse.need(JSONObject("""{"id":"job:x","kind":"job_failed","dismissible":true,"dismiss_key":"k1"}""")) as UnknownNeed
        assertEquals("k1", yes.dismissKey)
        // An old daemon (no flag) or a kind it does not mark: no Dismiss.
        assertEquals("", (NeedsParse.need(JSONObject("""{"id":"job:y","kind":"job_failed","dismiss_key":"k"}""")) as UnknownNeed).dismissKey)
        val e = Env()
        e.client().dismiss(yes.id, yes.dismissKey)
        val (method, path, body) = e.t.sent.single()
        assertEquals("POST", method); assertEquals("/api/needs/dismiss", path)
        assertEquals("job:x", JSONObject(body!!).getString("id")); assertEquals("k1", JSONObject(body).getString("key"))
        assertNull(e.raw)   // never queued for a later retry
    }

    @Test fun capsProbe() {
        assertTrue(NeedsParse.needsAvailable(JSONObject("""{"ok":true,"caps":["needs"]}""")))
        assertFalse(NeedsParse.needsAvailable(JSONObject("""{"ok":true,"caps":[]}""")))
        assertFalse(NeedsParse.needsAvailable(JSONObject("""{"ok":true,"service":"mc-pi"}""")))
    }

    // ---- signed text; vectors computed with Python json.dumps(sort_keys, (",",":"), ensure_ascii=False) + sha256
    @Test fun signedTextEveryAction() {
        val h0 = "63be7e41e020bc00ee1c7926929730c6f0a0b9c0c3d83427c76eb5acfba8dc67"            // {"text":""}
        assertEquals("needs|a1|allow|0|1|mid-12345678|1700000000|$h0",
            NeedsSigning.needsText("a1", "allow", false, 1, "mid-12345678", 1700000000, NeedsSigning.approvalContent("")))
        assertEquals("needs|a1|allow|1|1|mid-12345678|1700000000|$h0",
            NeedsSigning.needsText("a1", "allow", true, 1, "mid-12345678", 1700000000, NeedsSigning.approvalContent("")))
        assertEquals("needs|a1|deny|0|1|mid-12345678|1700000000|$h0",
            NeedsSigning.needsText("a1", "deny", false, 1, "mid-12345678", 1700000000, NeedsSigning.approvalContent("")))
        assertEquals("b967ebcc4ab4796f99829dc839335c3ae29aa1f3280903dd9909159df563aa0c",
            NeedsSigning.contentHash(NeedsSigning.approvalContent("pro\u010d \"x\"\n\\ \u00e9 \u4e2d / \u0001")))
        assertEquals("c5d577e5337a692d555e3825c6c71dea3638f60ba29dd7155c8fd9abbbd2d46a",
            NeedsSigning.contentHash(NeedsSigning.questionContent(mapOf("Extras?" to listOf("A", "B"), "Colour?" to "Red"), emptyMap(), false)))
        assertEquals("67e510b7e6b539828ffce3a69240d67471d173971ce626a3b606c0ffd47dcb19",
            NeedsSigning.contentHash(NeedsSigning.questionContent(emptyMap(), mapOf("Extras?" to "mine"), false)))
        assertEquals("2bf61dbcf52984c0aef77f466b9dcc7108bb9f2c13b5c84bf2c481052c315018",
            NeedsSigning.contentHash(NeedsSigning.questionContent(emptyMap(), emptyMap(), true)))
        assertEquals("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a", NeedsSigning.contentHash(NeedsSigning.removeContent))
        assertEquals("needs|ab12|remove|0|0|mid-12345678|1700000000|44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a",
            NeedsSigning.needsText("ab12", "remove", false, 0, "mid-12345678", 1700000000, NeedsSigning.removeContent))
        assertEquals("gate|g9|allow||always|1700000000", NeedsSigning.gateAlwaysText("g9", 1700000000))
    }

    @Test fun preparedTextsUseTheRightActionsAndTiers() {
        val e = Env(); val c = e.client()
        val allow = (c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value
        assertEquals("0", allow.tier); assertFalse(allow.needsSignature); assertTrue(allow.signedText.startsWith("needs|a1|allow|0|1|mutation-id-1|1700000000|"))
        val deny = (c.prepareApproval(approval(), "deny") as NeedsResult.Ok).value
        assertEquals("0", deny.tier); assertFalse(deny.needsSignature)
        assertEquals("0", (c.prepareApproval(approval(), "deny", text = "no") as NeedsResult.Ok).value.tier)
        val always = (c.prepareApproval(approval(), "allow", always = true) as NeedsResult.Ok).value
        assertEquals("0", always.tier); assertFalse(always.needsSignature); assertTrue(always.signedText.startsWith("needs|a1|allow|1|1|"))
        val ans = (c.prepareQuestion(question(), mapOf("Colour?" to listOf("Red"))) as NeedsResult.Ok).value
        assertEquals("0", ans.tier); assertTrue(ans.signedText.startsWith("needs|q1|answer|0|1|"))
        assertEquals("0", (c.prepareQuestion(question(), emptyMap(), mapOf("Extras?" to "x")) as NeedsResult.Ok).value.tier)
        val skip = (c.prepareQuestion(question(), emptyMap(), skip = true) as NeedsResult.Ok).value
        assertEquals("0", skip.tier); assertTrue(skip.signedText.startsWith("needs|q1|skip|0|1|"))
        val rm = c.prepareRemoveRule("d-9"); assertEquals("0", rm.tier); assertFalse(rm.needsSignature); assertTrue(rm.signedText.startsWith("needs|d-9|remove|0|0|"))
        val g = c.prepareGateAlways("g9"); assertEquals("0", g.tier); assertFalse(g.needsSignature); assertEquals("gate|g9|allow||always|1700000000", g.signedText)
    }

    @Test fun bodiesMatchSignedContent() {
        val e = Env(); val c = e.client()
        val q = (c.prepareQuestion(question(), mapOf("Colour?" to listOf("Red"), "Extras?" to listOf("A", "B"))) as NeedsResult.Ok).value
        val b = JSONObject(q.finish(null).body)
        assertEquals("Red", b.getJSONObject("answers").getString("Colour?"))      // single select = a string
        assertEquals(2, b.getJSONObject("answers").getJSONArray("Extras?").length()) // multi select = a list
        assertEquals(1, b.getInt("expected_version")); assertEquals("mutation-id-1", b.getString("mutation_id"))
        assertTrue(q.signedText.endsWith(NeedsSigning.contentHash(NeedsSigning.questionContent(
            mapOf("Colour?" to "Red", "Extras?" to listOf("A", "B")), emptyMap(), false))))
        val a = (c.prepareApproval(approval(), "deny", text = "nope") as NeedsResult.Ok).value
        assertEquals("nope", JSONObject(a.finish("SIG").body).getString("text"))
        assertTrue(a.signedText.endsWith(NeedsSigning.contentHash(NeedsSigning.approvalContent("nope"))))
    }

    // ---- Always refused client-side
    @Test fun alwaysRefusedForQuestionAndPlanTools() {
        val c = Env().client()
        val plan = c.prepareApproval(approval(1), "allow", always = true)
        assertEquals("always_not_allowed", (plan as NeedsResult.Invalid).code)
        val askTool = ApprovalNeed("approval:x", "x", 1, "AskUserQuestion", "D:\\p", "", "", "", false, "", "", ApprovalTiers("0", "0", "0", "0"))
        assertEquals("always_not_allowed", (c.prepareApproval(askTool, "allow", always = true) as NeedsResult.Invalid).code)
        val noFolder = ApprovalNeed("approval:x", "x", 1, "Bash", "", "", "", "", false, "", "", ApprovalTiers("0", "0", "0", "0"))
        assertEquals("always_needs_folder", (c.prepareApproval(noFolder, "allow", always = true) as NeedsResult.Invalid).code)
        assertEquals("bad_args", (c.prepareApproval(approval(), "deny", always = true) as NeedsResult.Invalid).code)
        assertTrue(c.prepareApproval(approval(2), "allow") is NeedsResult.Invalid)     // informational gate row
    }

    // ---- decided once
    @Test fun freshMutationIdPerTap() {
        val c = Env().client()
        val ids = (1..3).map { JSONObject((c.prepareApproval(approval(), "deny") as NeedsResult.Ok).value.finish(null).body).getString("mutation_id") }
        assertEquals(3, ids.toSet().size)
        assertTrue(ids.all { Regex("[A-Za-z0-9_-]{8,128}").matches(it) })
        assertTrue(Regex("[A-Za-z0-9_-]{36}").matches(java.util.UUID.randomUUID().toString()))   // the default id source
    }

    @Test fun networkErrorKeepsTapAndRetryReusesBodyAndId() {
        val e = Env(); val c = e.client()
        val tap = (c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish(null)   // tier 0: no fingerprint, no sig
        e.t.script.addLast(IOException("down")); e.t.script.addLast(reply(503, """{"error":"mc_offline"}"""))
        assertTrue(c.send(tap) is NeedsResult.Offline)
        assertEquals(1, e.store().all().size)                      // persisted before/through the failure
        assertTrue(c.retryPending()[0].second is NeedsResult.Offline)
        e.now += 600                                               // time moves on; the retry repeats the same bytes
        assertTrue(c.retryPending()[0].second is NeedsResult.Ok)
        assertEquals(0, e.store().all().size)                      // cleared on success
        assertEquals(3, e.t.sent.size); assertEquals(1, e.t.sent.map { it.third }.toSet().size)   // identical bytes each time
        assertFalse(e.t.sent[0].third!!.contains("\"sig\""))
    }

    @Test fun persistedBeforeSendAndSurvivesRestart() {
        val e = Env()
        val c1 = e.client()
        val tap = (c1.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish(null)   // tier 0: no fingerprint, no sig
        var seenBeforeRequest = -1
        val probing = object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?): RawReply { seenBeforeRequest = e.store().all().size; throw IOException("killed") }
        }
        NeedsClient(probing, e.store()).send(tap)
        assertEquals(1, seenBeforeRequest)                          // already on disk when the request went out
        // "restart": a brand-new client + store object over the same saved text
        val c2 = e.client()
        assertEquals(1, c2.pending.all().size)
        val before = c2.pending.all()[0]
        assertEquals(tap.body, before.body); assertNull(before.sig); assertEquals(tap.mutationId, before.mutationId); assertEquals(tap.ts, before.ts)
        e.t.script.addLast(reply(200, """{"ok":true,"id":"a1","action":"allow","version":2,"tier":"M"}"""))
        assertTrue(c2.retryPending()[0].second is NeedsResult.Ok)
        assertEquals(tap.body, e.t.sent.single().third); assertEquals(0, c2.pending.all().size)
        assertEquals(1, e.t.sent.size)
    }

    @Test fun aKeptAnswerRefusedLaterReopensItsCard() {
        val e = Env(); val c = e.client()
        val tap = (c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish(null)
        e.t.script.addLast(IOException("down")); e.t.script.addLast(reply(400, """{"error":"bad_answer"}"""))
        assertFalse(c.send(tap).refused)                            // offline: kept, stays decided
        val (kept, r) = c.retryPending().single()
        assertTrue(r.refused); assertEquals(tap.needId, kept.needId)   // refused: answerable again, and nothing left to send
        assertEquals(0, e.store().all().size)
        assertFalse(NeedsResult.Ok(JSONObject()).refused)
    }

    @Test fun finalAnswersClearTheTap() {
        for ((status, body) in listOf(400 to """{"error":"bad_answer"}""", 409 to """{"error":"already_decided","gone":true}""",
            409 to """{"error":"mutation_id_reused"}""", 403 to """{"error":"fingerprint","detail":"stale"}""", 200 to """{"ok":true}""")) {
            val e = Env(); val c = e.client()
            e.t.script.addLast(reply(status, body))
            val r = c.send((c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish("S"))
            assertFalse("$status", r.keepsPending); assertEquals("$status", 0, e.store().all().size)
        }
        for ((status, body) in listOf(502 to """{"error":"relay_auth"}""", 502 to """{"error":"relay_error"}""", 503 to """{"error":"mc_offline"}""")) {
            val e = Env(); val c = e.client()
            e.t.script.addLast(reply(status, body))
            assertTrue(c.send((c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish("S")).keepsPending)
            assertEquals(1, e.store().all().size)
        }
    }

    @Test fun freshTapAfterFailureGetsNewIdAndSupersedesNothing() {
        val e = Env(); val c = e.client()
        e.t.script.addLast(IOException("x"))
        val r1 = c.send((c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish("S1"))
        assertTrue(r1 is NeedsResult.Offline)
        val tap2 = (c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish("S2")
        assertNotEquals(e.store().all()[0].mutationId, tap2.mutationId)
    }

    @Test fun gateAlwaysIsSentOnceAndNotQueued() {
        val e = Env(); val c = e.client()
        e.t.script.addLast(IOException("x"))
        val r = c.send(c.prepareGateAlways("g9").finish("SIG"))
        assertTrue(r is NeedsResult.Offline); assertEquals(0, e.store().all().size)
        assertEquals("/api/gate/g9/answer", e.t.sent[0].second)
        val b = JSONObject(e.t.sent[0].third!!)
        assertEquals("allow", b.getString("decision")); assertTrue(b.getBoolean("always")); assertEquals(1700000000L, b.getLong("ts"))
    }

    // ---- errors
    @Test fun errorMapping() {
        fun m(s: Int, j: String) = NeedsErrors.map(s, JSONObject(j))
        assertTrue(m(200, "{}") is NeedsResult.Ok)
        val ad = m(409, """{"error":"already_decided","desk_status":"allowed","gone":false}""") as NeedsResult.AlreadyDecided
        assertEquals("allowed", ad.deskStatus); assertFalse(ad.gone)
        assertTrue((m(409, """{"error":"already_decided","gone":true}""") as NeedsResult.AlreadyDecided).gone)
        assertEquals("mutation_id_reused", (m(409, """{"error":"mutation_id_reused"}""") as NeedsResult.Invalid).code)
        for (c in listOf("bad_answer", "answer_required", "always_not_allowed", "always_needs_folder", "bad_args", "wrong_kind", "informational"))
            assertEquals(c, (m(400, """{"error":"$c"}""") as NeedsResult.Invalid).code)
        assertTrue(m(503, """{"error":"mc_offline"}""") is NeedsResult.Offline)
        assertTrue(m(502, """{"error":"relay_error"}""") is NeedsResult.Offline)
        assertTrue(m(502, """{"error":"relay_auth"}""") === NeedsResult.RelayAuth)
        assertTrue(m(403, """{"error":"fingerprint","detail":"d"}""") is NeedsResult.Fingerprint)
        assertEquals("not_configured", (m(404, """{"error":"not_configured"}""") as NeedsResult.Error).code)
        assertTrue(m(500, "{}") is NeedsResult.Error)
        assertTrue(m(401, "{}") === NeedsResult.Unauthorized)
    }

    @Test fun relayAuthIsNotALogoutButOwn401Is() {
        assertFalse(NeedsErrors.map(502, JSONObject("""{"error":"relay_auth"}""")).shouldLogOut)
        assertFalse(NeedsErrors.map(403, JSONObject("""{"error":"forbidden"}""")).shouldLogOut)
        assertTrue(NeedsErrors.map(401, JSONObject("""{"error":"unauthorized"}""")).shouldLogOut)
        // also through the client's read path
        val e = Env(); e.t.script.addLast(reply(502, """{"error":"relay_auth"}"""))
        val r = e.client().fetchNeeds()
        assertFalse(r.shouldLogOut); assertTrue(r === NeedsResult.RelayAuth)
    }

    @Test fun fetchNeedsAndRulesRoundTrip() {
        val e = Env(); val c = e.client()
        e.t.script.addLast(reply(200, SAMPLE))
        val r = c.fetchNeeds() as NeedsResult.Ok
        assertEquals(4, r.value.items.size); assertEquals("GET", e.t.sent[0].first); assertEquals("/api/needs", e.t.sent[0].second)
        e.t.script.addLast(IOException("x"))
        assertTrue(c.listRules() is NeedsResult.Offline)
    }
}

/** A slow mc-pi: callers that queued up behind a tap still in flight must not store or send it again. */
class NeedsRetryRaceTest {
    @Test fun waitingRetriesDoNotBringAFinishedTapBack() {
        val posts = java.util.concurrent.atomic.AtomicInteger()
        val inFlight = java.util.concurrent.CountDownLatch(1)
        val answer = java.util.concurrent.CountDownLatch(1)
        var raw: String? = null
        val client = NeedsClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?): RawReply {
                posts.incrementAndGet(); inFlight.countDown(); answer.await()
                return reply(200, """{"ok":true}""")
            }
        }, PendingStore({ raw }, { raw = it }))
        val tap = (client.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish(null)
        val first = Thread { client.send(tap) }.apply { start() }
        inFlight.await()
        val callers = (1..8).map { Thread { client.retryPending() }.apply { start() } }
        Thread.sleep(200)                       // they all read the queue while the answer is still on its way
        answer.countDown()
        (callers + first).forEach { it.join(5_000) }
        client.retryPending()
        assertEquals(1, posts.get())
        assertTrue(client.pending.all().isEmpty())
    }

    @Test fun aSecondTapIsStoredWhileTheFirstIsStillInFlightAndSentOnce() {
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        val inFlight = java.util.concurrent.CountDownLatch(1)
        val answer = java.util.concurrent.CountDownLatch(1)
        var raw: String? = null
        val client = NeedsClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?): RawReply {
                sent.add(bodyText!!); inFlight.countDown(); answer.await()
                return reply(200, """{"ok":true}""")
            }
        }, PendingStore({ raw }, { raw = it }))
        fun tap() = (client.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish(null)
        val one = tap(); val two = tap()
        val first = Thread { client.send(one) }.apply { start() }
        inFlight.await()
        var second: NeedsResult<JSONObject>? = null
        val waiting = Thread { second = client.send(two) }.apply { start() }
        val until = System.currentTimeMillis() + 3_000
        while (client.pending.all().size < 2 && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals("on disk before its turn to send", 2, client.pending.all().size)
        val repeaters = (1..4).map { Thread { client.retryPending() }.apply { start() } }
        Thread.sleep(200)
        answer.countDown()
        (repeaters + first + waiting).forEach { it.join(5_000) }
        assertEquals(listOf(one.body, two.body), sent.toList())
        assertTrue(second is NeedsResult.Ok)
        assertTrue(client.pending.all().isEmpty())
    }

    @Test fun anUnansweredTapStaysAndIsRepeatedUnchanged() {
        val e = Env(); val c = e.client()
        e.t.script.addLast(IOException("timeout"))
        val tap = (c.prepareApproval(approval(), "allow") as NeedsResult.Ok).value.finish(null)
        assertTrue(c.send(tap) is NeedsResult.Offline)
        assertEquals(1, c.retryPending().size)
        assertEquals(listOf(tap.body, tap.body), e.t.sent.map { it.third })
        assertTrue(c.pending.all().isEmpty())
    }
}
