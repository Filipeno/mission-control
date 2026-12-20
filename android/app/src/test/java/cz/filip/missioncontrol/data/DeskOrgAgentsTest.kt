package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Fake mc-pi for the round-2 org/agents routes: scripted replies, records every body. */
private class FakeOrgAgentsTransport : NeedsTransport {
    val sent = ArrayList<Triple<String, String, String?>>()
    var script = ArrayDeque<Any>()          // RawReply or IOException
    override fun send(method: String, path: String, bodyText: String?): RawReply {
        sent += Triple(method, path, bodyText)
        val n = script.removeFirstOrNull() ?: RawReply(200, JSONObject("""{"ok":true}"""))
        if (n is IOException) throw n
        if (n is ApiError) throw n
        return n as RawReply
    }
}

private fun summary(
    id: String, title: String = id, folder: String = "", engine: String = "claude",
    pinned: Boolean = false, archived: Boolean = false,
) = DeskChatSummary(id, engine, "sonnet", "", folder, title, "idle", false,
    pinned = pinned, archived = archived)

class DeskOrgTest {
    // Vectors computed with Python json.dumps(sort_keys, (",",":"), ensure_ascii=False) + sha256.
    @Test fun orgSigningContentAndBody() {
        assertEquals("0", DeskOrg.tier())
        assertEquals(
            "desk-chat-org|m1|1700000000|3beaa5b73832f01073eb4b8cc5b73938b12f048812ffa8875d3606457cca5933",
            DeskOrg.signedText("m1", 1700000000, "c1", pinned = true, archived = null, title = null),
        )
        assertEquals(
            "desk-chat-org|m2|1700000000|51963abcf0f8444732ebf939c0505816e540fccba4f12fee0139c82f843189d7",
            DeskOrg.signedText("m2", 1700000000, "c1", pinned = null, archived = true, title = "Nový název"),
        )
        // Only present fields are signed and posted; absent ones never appear as null/false.
        assertEquals(mapOf<String, Any?>("chat_id" to "c1", "pinned" to true),
            DeskOrg.content("c1", true, null, null))
        val body = DeskOrg.body(true, null, null, "m1", 1700000000, "")
        assertEquals(true, body.opt("pinned"))
        assertFalse(body.has("archived")); assertFalse(body.has("title"))
        assertEquals("m1", body.optString("mutation_id")); assertEquals("", body.optString("sig"))
        assertEquals("/api/desk/chats/c1/org", DeskOrg.path("c1"))
        assertEquals("/api/desk/chats/a%20b/org", DeskOrg.path("a b"))
        assertNotNull(DeskOrg.problem(null, null, null))
        assertNotNull(DeskOrg.problem(null, null, "  "))
        assertNull(DeskOrg.problem(false, null, null))
        assertNull(DeskOrg.problem(null, null, "Name"))
    }

    @Test fun summaryParsePinnedArchived() {
        val chats = DeskParse.chats(JSONObject("""{"chats":[
            {"id":"a","title":"A","pinned":true,"archived":false},
            {"id":"b","title":"B"},
            {"id":"c","title":"C","pinned":"true","archived":1}
        ]}"""))
        val byId = chats.associateBy { it.id }
        assertTrue(byId.getValue("a").pinned); assertFalse(byId.getValue("a").archived)
        assertFalse(byId.getValue("b").pinned); assertFalse(byId.getValue("b").archived)   // absent = false
        assertFalse(byId.getValue("c").pinned); assertFalse(byId.getValue("c").archived)   // wrong-typed = false
        // withOrg replaces only the named fields; withAuto keeps org state.
        val moved = byId.getValue("a").withOrg(archived = true)
        assertTrue(moved.pinned); assertTrue(moved.archived); assertEquals("A", moved.title)
        assertTrue(byId.getValue("a").withAuto(true).pinned)
        assertEquals("Renamed", byId.getValue("a").withOrg(title = "Renamed").title)
    }

    @Test fun sectionsAndSearch() {
        val rows = listOf(
            summary("p1", "Press cell", "D:\\projekty\\rob-fanuc", pinned = true),
            summary("r1", "MC Android", "D:\\projekty\\mission-control"),
            summary("r2", "Local model", "", engine = "local"),
            summary("a1", "Old press notes", "D:\\projekty\\rob-fanuc", pinned = true, archived = true),
            summary("a2", "Done thing", archived = true),
        )
        val all = DeskChatSections.sections(rows, "")
        assertEquals(listOf("p1"), all.pinned.map { it.id })
        assertEquals(listOf("r1", "r2"), all.recent.map { it.id })
        assertEquals(listOf("a1", "a2"), all.archived.map { it.id })   // archived wins over pinned
        // Search covers title, folder and engine, archived included and still sectioned.
        assertEquals(listOf("p1"), DeskChatSections.sections(rows, "press").pinned.map { it.id })
        assertEquals(listOf("a1"), DeskChatSections.sections(rows, "press").archived.map { it.id })
        assertEquals(listOf("r1"), DeskChatSections.sections(rows, "mission-control").recent.map { it.id })
        assertEquals(listOf("r2"), DeskChatSections.sections(rows, "local").recent.map { it.id })
        assertEquals(0, DeskChatSections.sections(rows, "press local").total)   // every word must match
        assertEquals(5, DeskChatSections.sections(rows, "  ").total)
    }

    @Test fun orgClientPostsAndChecksEcho() {
        val t = FakeOrgAgentsTransport()
        val client = DeskClient(t, newId = { "m1" }, nowSec = { 1700000000 })
        t.script.add(RawReply(200, JSONObject("""{"id":"c1","pinned":true}""")))
        val p = client.prepareOrg("c1", pinned = true)
        val ok = client.sendOrg(p, "")
        assertTrue(ok is DeskResult.Ok)
        assertEquals(Triple("POST", "/api/desk/chats/c1/org", p.body("")), t.sent[0])
        assertFalse(JSONObject(t.sent[0].third).has("archived"))
        // An echo contradicting the request is an error, never a shown state.
        t.script.add(RawReply(200, JSONObject("""{"id":"c1","pinned":false}""")))
        assertTrue(client.sendOrg(client.prepareOrg("c1", pinned = true), "") is DeskResult.Error)
        t.script.add(RawReply(200, JSONObject("""{"id":"other","archived":true}""")))
        assertTrue(client.sendOrg(client.prepareOrg("c1", archived = true), "") is DeskResult.Error)
        // Title is trimmed once, in prepare, so signed content and body agree.
        assertEquals("Name", client.prepareOrg("c1", title = "  Name  ").title)
    }
}

class DeskAgentsTest {
    @Test fun agentsParseFull() {
        val st = DeskAgentsParse.agents(JSONObject("""{
            "queue":[
              {"id":"j1","agent":"gemini","title":"Research X","state":"queued",
               "reason":"daily_cap","reason_detail":"Daily cap reached for gemini",
               "blocked_by":["claude"],"created_at":"2026-12-20T05:00:00Z"},
              {"id":"j2","agent":"claude","task":"Fix queue","reason":"waiting_on_chat",
               "blocked_by":{"name":"chat c9"}}
            ],
            "running":[{"id":"j0","agent":"claude","title":"Build MC","state":"working",
                        "started_at":"2026-12-20T04:55:00Z"}],
            "sessions":[
              {"agent":"claude","running":1,"queued":1,"used_today":42,"daily_cap":100},
              {"agent":"gemini","state":"queued"}
            ],
            "counts":{"running":1,"queued":2,"used_today":57,"gemini":15},
            "caps":{"daily_cap":500,"gemini":20},
            "kill_switch":{"on":false},
            "generated_at":"2026-12-20T05:01:00Z"
        }"""))!!
        assertEquals(2, st.queue.size)
        assertEquals("Daily cap reached for gemini", st.queue[0].reasonDetail)
        assertEquals("claude", st.queue[0].blockedBy)
        assertEquals("chat c9", st.queue[1].blockedBy)
        assertEquals("Fix queue", st.queue[1].title)
        assertEquals(1, st.running.size); assertEquals("claude", st.running[0].agent)
        assertEquals(false, st.killSwitch)
        assertEquals(57, st.usedToday); assertEquals(500, st.dailyCap)
        assertEquals(2, st.queueTotal); assertEquals(1, st.runningTotal)
        val cards = st.cards.associateBy { it.name }
        assertEquals(1, cards.getValue("claude").running)
        assertEquals(1, cards.getValue("claude").queued)
        assertEquals(42, cards.getValue("claude").usedToday)
        assertEquals(100, cards.getValue("claude").dailyCap)
        // Gemini: queued from its session row + queue list, usage/cap from the per-agent maps.
        assertEquals(1, cards.getValue("gemini").queued)
        assertEquals(15, cards.getValue("gemini").usedToday)
        assertEquals(20, cards.getValue("gemini").dailyCap)
        assertEquals("Why: Daily cap reached for gemini · blocked by claude",
            "Why: " + DeskAgents.whyText(st.queue[0]))
    }

    @Test fun agentsParseMalformedAndUnknowns() {
        assertNull(DeskAgentsParse.agents(JSONObject("{}")))
        assertNull(DeskAgentsParse.agents(JSONObject("""{"queue":{}}""")))
        assertNull(DeskAgentsParse.agents(JSONObject("""{"error":"not_found"}""")))
        val st = DeskAgentsParse.agents(JSONObject("""{"queue":[],"running":[],"sessions":[]}"""))!!
        assertNull(st.killSwitch)          // absent is unknown, never off
        assertNull(st.usedToday); assertNull(st.dailyCap)
        assertTrue(st.cards.isEmpty())
        assertEquals("usage not reported", DeskAgents.usageText(null, null))
        assertEquals("12 / 100 today", DeskAgents.usageText(12, 100))
        assertEquals("12 today · daily cap not reported", DeskAgents.usageText(12, null))
        // Why-line fallbacks: reason code in words, then an honest no-reason line.
        val bare = DeskAgentQueueItem("j", "claude", "T", "", "queued", "daily_cap", "", "", "")
        assertEquals("daily cap", DeskAgents.whyText(bare))
        val none = DeskAgentQueueItem("j", "claude", "T", "", "queued", "", "", "", "")
        assertEquals("waiting — mc-pi gave no reason", DeskAgents.whyText(none))
        // kill_switch spellings.
        assertEquals(true, DeskAgentsParse.killSwitch(JSONObject("""{"kill_switch":true}""")))
        assertEquals(true, DeskAgentsParse.killSwitch(JSONObject("""{"on":true}""")))
        assertNull(DeskAgentsParse.killSwitch(JSONObject("""{"kill_switch":"on"}""")))
    }

    @Test fun killSwitchSigningAndClient() {
        assertEquals("H", DeskAgents.tier())
        assertEquals(
            "desk-kill-switch|m9|1700000000|5e39d588e5c38ea7dbb55361e6fcb0465fa613e7c504bef60a09c53909104702",
            DeskAgents.signedText("m9", 1700000000, true),
        )
        assertEquals(
            "desk-kill-switch|m9|1700000000|fae7a2b3bc0705d7bd4244a41859c820fe95c6371507ed460d1f9d81fcc2a967",
            DeskAgents.signedText("m9", 1700000000, false),
        )
        val t = FakeOrgAgentsTransport()
        val client = DeskClient(t, newId = { "m9" }, nowSec = { 1700000000 })
        t.script.add(RawReply(200, JSONObject("""{"queue":[],"running":[],"sessions":[],"kill_switch":true}""")))
        val fetched = client.fetchAgents()
        assertTrue(fetched is DeskResult.Ok)
        assertEquals(true, (fetched as DeskResult.Ok).value.killSwitch)
        assertEquals(Triple("GET", "/api/desk/agents", null), t.sent[0])

        t.script.add(RawReply(200, JSONObject("""{"kill_switch":true}""")))
        val p = client.prepareKillSwitch(true)
        val ok = client.sendKillSwitch(p, "sig-abc")
        assertTrue(ok is DeskResult.Ok); assertEquals(true, (ok as DeskResult.Ok).value)
        val posted = JSONObject(t.sent[1].third)
        assertEquals("/api/desk/agents/kill-switch", t.sent[1].second)
        assertEquals(true, posted.opt("on")); assertEquals("sig-abc", posted.optString("sig"))
        assertEquals("m9", posted.optString("mutation_id"))
        // Opposite echo and silence are errors; ok=true confirms.
        t.script.add(RawReply(200, JSONObject("""{"kill_switch":false}""")))
        assertTrue(client.sendKillSwitch(client.prepareKillSwitch(true), "s") is DeskResult.Error)
        t.script.add(RawReply(200, JSONObject("""{}""")))
        assertTrue(client.sendKillSwitch(client.prepareKillSwitch(true), "s") is DeskResult.Error)
        t.script.add(RawReply(200, JSONObject("""{"ok":true}""")))
        assertTrue(client.sendKillSwitch(client.prepareKillSwitch(false), "s") is DeskResult.Ok)
        // Malformed agents answer is an error, never an empty overview.
        t.script.add(RawReply(200, JSONObject("""{}""")))
        assertTrue(client.fetchAgents() is DeskResult.Error)
    }
}
