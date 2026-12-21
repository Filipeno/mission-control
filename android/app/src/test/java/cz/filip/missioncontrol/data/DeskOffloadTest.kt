package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Fake mc-pi for the offload routes: scripted replies, records every body. */
private class FakeOffloadTransport : NeedsTransport {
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

private const val VISIBILITY = """{
  "profile":"essential","offload_mode":"laptop","decided_host":"laptop",
  "decided_reason":"essential profile: cloud chats on laptop",
  "hosts":[
    {"name":"laptop","online":true,"ram_free_mb":9318,"ram_known":true,
     "chats_total":25,"chats_working":5,"chats_known":true,"ai_mode":false,"error":""},
    {"name":"pc","online":true,"ram_total_mb":32768,"ram_free_mb":6348,"ram_known":true,
     "chats_total":15,"chats_working":3,"chats_known":true,"ai_mode":true,"error":""},
    {"name":"","online":true},"junk",
    {"name":"bad","online":"yes","ram_free_mb":-1,"chats_total":"3"}],
  "ram_freed_mb":1843,"ram_freed_known":true,
  "services":[
    {"name":"mc-desk daemon","tier":"essential","reason":"control plane","in_gaming":"keep","in_essential":"keep"},
    {"name":"app bots (gemini/perplexity)","tier":"pausable","reason":"browser bots","in_gaming":"pause","in_essential":"pause"}],
  "plan_to_seamless":[{"order":1,"action":"resume_services","target":"pc","detail":"resume","status":"planned"}],
  "running_where":{"app bots (gemini/perplexity)":"laptop"}
}"""

private fun executionJson(profile: String = "gaming", execute: Boolean = false, phase: String? = null) = JSONObject(
    """{"execution":{"profile":"$profile","from_profile":"seamless",
      "phase":"${phase ?: if (execute) "done" else "dry_run"}","dry_run":${!execute},"executed":$execute,
      "moved_chats":${if (execute) """[{"id":"c-1","new_id":"c-9","agent":"claude"}]""" else "[]"},
      "queued_local_chats":${if (execute) """["c-2"]""" else "[]"},
      "paused_services":${if (execute) """["app bots (gemini/perplexity)"]""" else "[]"},
      "skipped":["working claude chat \"busy\" finishes on PC, then moves"],
      "notes":["routine extras: none defined — nothing to pause"],
      "top_ram":[{"name":"Android Studio (java)","ram_mb":1073,"count":1}],
      "est_ram_freed_mb":1115,"hibernated_chats":["x-1"],
      "stopped_local_model":"${if (execute) "qwen36" else ""}",
      "ram_free_before_mb":6348,"ram_free_after_mb":${if (execute) 8192 else 6348},
      "ram_known":true,"ram_freed_mb":${if (execute) 1844 else 0},
      "steps":[{"action":"move_cloud_chats","status":"${if (execute) "done" else "dry_run"}",
                "detail":"moved 1 claude chats to laptop"}],
      "error":""}}""",
)

class DeskOffloadTest {
    // Vectors computed with Python json.dumps(sort_keys, (",",":"), ensure_ascii=False) + sha256.
    @Test fun signingContentBodyAndTier() {
        assertEquals("0", DeskOffload.tier("gaming", execute = false))   // dry-run preview
        assertEquals("0", DeskOffload.tier("gaming", execute = true))    // everyday, app confirm gates
        assertEquals("0", DeskOffload.tier("seamless", execute = true))
        assertEquals("H", DeskOffload.tier("turbo", execute = true))     // unknown stays fail-closed
        assertEquals(
            "desk-offload-apply|m1|1700000000|97729b6198eb6aec11276acc5223a9a53d2e1a34ca41b3e196ebe86ad7884d6e",
            DeskOffload.signedText("m1", 1700000000, "gaming", "from phone", execute = false),
        )
        assertEquals(
            "desk-offload-apply|m2|1700000000|68f429ede789fbac2c287e39b489fce12c8d66239c9e4395ed01fa817cd60fd4",
            DeskOffload.signedText("m2", 1700000000, "essential", "from phone", execute = true),
        )
        assertEquals(
            mapOf<String, Any?>("profile" to "gaming", "reason" to "from phone", "execute" to false),
            DeskOffload.content("gaming", "from phone", execute = false),
        )
        val body = DeskOffload.body("gaming", "from phone", execute = false, "m1", 1700000000, "")
        assertEquals(false, body.opt("execute"))                          // dry-run is explicit, never absent
        assertEquals("", body.optString("sig"))
    }

    @Test fun visibilityParseAndCardText() {
        val s = DeskOffloadParse.state(JSONObject(VISIBILITY))!!
        assertEquals("essential", s.profile)
        assertEquals("laptop", s.decidedHost)
        assertEquals(listOf("laptop", "pc", "bad"), s.hosts.map { it.name })
        val pc = s.host("pc")!!
        assertTrue(pc.online); assertTrue(pc.aiMode)
        assertEquals("RAM free 6.2 / 32 GB", DeskOffload.ramText(pc))
        assertEquals("Chats here: 3 working · 12 idle", DeskOffload.chatsText(pc))
        assertEquals(0.806f, DeskOffload.ramUsedFraction(pc)!!, 0.001f)
        val laptop = s.host("laptop")!!
        assertEquals("RAM free 9.1 GB", DeskOffload.ramText(laptop))     // no total reported
        assertNull(DeskOffload.ramUsedFraction(laptop))
        val bad = s.host("bad")!!                                         // malformed reads as offline/unknown
        assertFalse(bad.online); assertFalse(bad.ramKnown)
        assertEquals("RAM not reported", DeskOffload.ramText(bad))
        assertEquals("Chats not reported", DeskOffload.chatsText(bad))
        assertEquals("RAM freed since Full performance — local model started: 1.8 GB (measured)", DeskOffload.freedText(s))
        assertEquals(2, s.services.size)
        assertEquals("resume_services", s.planToSeamless[0].action)
        assertEquals("laptop", s.runningWhere["app bots (gemini/perplexity)"])
    }

    @Test fun visibilityMalformedIsNullNeverSeamless() {
        assertNull(DeskOffloadParse.state(JSONObject("""{"error":"not_configured"}""")))
        assertNull(DeskOffloadParse.state(JSONObject("""{"profile":"turbo","hosts":[]}""")))
        assertNull(DeskOffloadParse.state(JSONObject("""{"profile":"seamless"}""")))
        assertNull(DeskOffloadParse.state(JSONObject("""{"profile":"seamless","hosts":{}}""")))
        val seamless = DeskOffloadParse.state(
            JSONObject("""{"profile":"seamless","hosts":[],"ram_freed_mb":999,"ram_freed_known":true}"""))!!
        assertEquals("", DeskOffload.freedText(seamless))                 // no freed claim in seamless
    }

    @Test fun fetchOffloadAndMalformedAnswer() {
        val t = FakeOffloadTransport()
        t.script += RawReply(200, JSONObject(VISIBILITY))
        val r = DeskClient(t).fetchOffload()
        assertTrue(r is DeskResult.Ok)
        assertEquals("essential", (r as DeskResult.Ok).value.profile)
        assertEquals(Triple("GET", "/api/desk/offload", null), t.sent[0])

        val t2 = FakeOffloadTransport()
        t2.script += RawReply(200, JSONObject("""{"ok":true}"""))
        val bad = DeskClient(t2).fetchOffload()
        assertTrue(bad is DeskResult.Error)
        assertEquals(502, (bad as DeskResult.Error).status)
    }

    @Test fun dryRunThenExecuteBodiesAndEcho() {
        val t = FakeOffloadTransport()
        t.script += RawReply(200, executionJson(execute = false))
        t.script += RawReply(200, executionJson(execute = true))
        var n = 0
        val client = DeskClient(t, newId = { "mid-${++n}-abcdefgh" }, nowSec = { 1700000000 })

        val dry = client.sendOffload(client.prepareOffload("gaming", execute = false), "")
        assertTrue(dry is DeskResult.Ok)
        val dryEx = (dry as DeskResult.Ok).value
        assertTrue(dryEx.dryRun); assertFalse(dryEx.executed)
        assertEquals("dry_run", dryEx.phase)
        assertTrue(DeskOffload.executionRamText(dryEx).startsWith("Estimated")) // estimate only on dry-run
        var body = JSONObject(t.sent[0].third!!)
        assertEquals("POST", t.sent[0].first)
        assertEquals("/api/desk/offload/apply", t.sent[0].second)
        assertEquals(false, body.opt("execute"))
        assertEquals("gaming", body.optString("profile"))

        val done = client.sendOffload(client.prepareOffload("gaming", execute = true), "")
        assertTrue(done is DeskResult.Ok)
        val ex = (done as DeskResult.Ok).value
        assertEquals("done", ex.phase)
        assertEquals(1, ex.movedCount); assertEquals(1, ex.queuedCount)
        assertEquals(mapOf("claude" to 1), ex.movedByAgent)
        assertEquals(1, ex.hibernatedCount)
        assertEquals(listOf("routine extras: none defined — nothing to pause"), ex.notes)
        assertEquals(listOf("Android Studio (java)" to 1073), ex.topRam)
        assertEquals(1115, ex.estRamFreedMb)
        assertTrue(DeskOffload.executionRamText(dryEx).contains("Estimated RAM freed"))
        assertEquals("qwen36", ex.stoppedLocalModel)
        assertEquals("PC RAM freed 1.8 GB (measured, 6.2 → 8 GB free)", DeskOffload.executionRamText(ex))
        body = JSONObject(t.sent[1].third!!)
        assertEquals(true, body.opt("execute"))
        assertNotEquals(JSONObject(t.sent[0].third!!).optString("mutation_id"),
            body.optString("mutation_id"))                                // fresh id per attempt
    }

    @Test fun echoMismatchAndFailedExecution() {
        // Wrong profile / flipped dry_run / unknown phase: error, never a shown state.
        for (reply in listOf(
            executionJson(profile = "essential", execute = false),
            executionJson(execute = true),                                // asked dry-run, got executed
            executionJson(phase = "exploded"),
            JSONObject("""{"ok":true}"""),
        )) {
            val t = FakeOffloadTransport()
            t.script += RawReply(200, reply)
            val r = DeskClient(t).sendOffload(
                DeskClient(t).prepareOffload("gaming", execute = false), "")
            assertTrue(r is DeskResult.Error)
            assertEquals(502, (r as DeskResult.Error).status)
        }
        // Failed-and-rolled-back is a real answer with phase/error, not a transport error.
        val failed = executionJson(execute = true, phase = "failed_rolled_back")
        failed.put("error", "move_cloud_chats: laptop offline")
        val t = FakeOffloadTransport()
        t.script += RawReply(200, failed)
        val client = DeskClient(t)
        val r = client.sendOffload(client.prepareOffload("gaming", execute = true), "")
        assertTrue(r is DeskResult.Ok)
        val ex = (r as DeskResult.Ok).value
        assertTrue(ex.failed)
        assertEquals("move_cloud_chats: laptop offline", ex.error)
    }

    @Test fun offlineAndNotConfigured() {
        val t = FakeOffloadTransport()
        t.script += IOException("no route")
        assertTrue(DeskClient(t).fetchOffload() is DeskResult.Offline)
        val t2 = FakeOffloadTransport()
        t2.script += RawReply(404, JSONObject("""{"error":"not_configured"}"""))
        assertTrue(DeskClient(t2).fetchOffload() is DeskResult.NotConfigured)
    }
}
