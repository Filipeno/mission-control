package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

private class FakePaletteTransport : NeedsTransport {
    val sent = ArrayList<Triple<String, String, String?>>()
    var script = ArrayDeque<Any>()
    override fun send(method: String, path: String, bodyText: String?): RawReply {
        sent += Triple(method, path, bodyText)
        val n = script.removeFirstOrNull()
            ?: RawReply(200, JSONObject("""{"ok":true,"action":"toggle_auto","target_id":"c-1"}"""))
        if (n is IOException) throw n
        if (n is ApiError) throw n
        return n as RawReply
    }
}

private const val ITEMS = """{"items":[
 {"id":"chat:c-1","kind":"chat","title":"Fix Škola sync","subtitle":"codex · running","score":90,
  "action":{"type":"open_chat","target_id":"c-1","params":{"chat_id":"c-1"}}},
 {"id":"cmd:think","kind":"command","title":"/think","subtitle":"thinking depth",
  "action":{"type":"run_command","target_id":"think","params":{"args_required":"true"}}},
 {"id":"cmd:gate","kind":"command","title":"/gate-config","tier":"H",
  "action":{"type":"gate_config","target_id":"gate-config","params":{}}},
 {"id":"auto:c-1","kind":"chat","title":"AUTO on · Fix Škola sync",
  "action":{"type":"toggle_auto","target_id":"c-1","params":{"auto":true}}},
 {"id":"x","kind":"bogus","title":"drop","action":{"type":"open_chat","target_id":"c-2"}},
 {"id":"chat:c-1","kind":"chat","title":"dup","action":{"type":"open_chat","target_id":"c-1"}}],
 "query":""}"""

private const val ARTIFACTS = """{"chat_id":"c-1","artifacts":[
 {"id":"a-1","chat_id":"c-1","title":"Report","kind":"html","mime":"text/html",
  "filename":"report.html","size":1234,"version":2,"network_allowed":false,
  "versions":[{"version":1,"size":10,"created_at":"2026-12-18T19:00:00Z"},
              {"version":2,"size":1234,"created_at":"2026-12-18T20:00:00Z"}],
  "created_at":"2026-12-18T19:00:00Z","updated_at":"2026-12-18T20:00:00Z"},
 {"id":"a-2","chat_id":"c-9","title":"Other chat","kind":"md","mime":"text/markdown",
  "filename":"x.md","size":5,"version":1,"versions":[]}]}"""

class PaletteApiTest {
    @Test fun parsesItemsAndLocksTierH() {
        val items = PaletteParse.items(JSONObject(ITEMS))!!
        assertEquals(listOf("chat:c-1", "cmd:think", "cmd:gate", "auto:c-1"), items.map { it.id })
        assertTrue(items[2].locked); assertFalse(items[2].runnable)
        assertTrue(items[3].runnable)
        assertEquals(true, items[3].params["auto"])
        assertNull(PaletteParse.items(JSONObject("""{"nope":[]}""")))
    }

    @Test fun fuzzyFoldsDiacriticsAndRanksPrefixFirst() {
        val items = PaletteParse.items(JSONObject(ITEMS))!!
        assertEquals("chat:c-1", PaletteFuzzy.rank(items, "skola").first().id)
        assertEquals("cmd:think", PaletteFuzzy.rank(items, "thnk").first().id)   // subsequence
        assertEquals(items.size, PaletteFuzzy.rank(items, "zzzz").size)   // server matches never dropped
        assertEquals(items.map { it.id }, PaletteFuzzy.rank(items, "").map { it.id })
        assertNotNull(PaletteFuzzy.score("fix", "Fix Škola sync"))
        // Multi-word: every token must match somewhere; order in the query does not matter.
        assertEquals("chat:c-1", PaletteFuzzy.rank(items, "sync skola").first().id)
        assertEquals("chat:c-1", PaletteFuzzy.rank(items, "skola sync").first().id)
        // A token that matches nothing sinks, never drops, the server-matched item.
        assertEquals(items.size, PaletteFuzzy.rank(items, "skola zzzz").size)
        assertEquals("chat:c-1", PaletteFuzzy.rank(items, "skola zzzz").first().id)
        assertNull(PaletteFuzzy.score("fixx", "Fix Škola sync"))
    }

    @Test fun tierMirrorMatchesPi() {
        assertEquals("0", PaletteActions.tier("toggle_auto"))
        assertEquals("0", PaletteActions.tier("run_command", "think"))
        assertEquals("H", PaletteActions.tier("run_command", "gate-config"))
        assertEquals("H", PaletteActions.tier("gate_config"))
        assertEquals("H", PaletteActions.tier("whatever"))
    }

    @Test fun runPostsTier0EnvelopeAndChecksEcho() {
        val t = FakePaletteTransport()
        val client = PaletteClient(t, newId = { "mut-0001" }, nowSec = { 123L })
        val r = client.run("toggle_auto", "c-1", mapOf("auto" to true))
        assertTrue(r is DeskResult.Ok)
        val (method, path, body) = t.sent.single()
        assertEquals("POST", method); assertEquals("/api/palette/run", path)
        val j = JSONObject(body!!)
        assertEquals("toggle_auto", j.getString("action"))
        assertEquals("mut-0001", j.getString("mutation_id"))
        assertEquals(123L, j.getLong("ts"))
        assertEquals("", j.getString("sig"))                       // tier 0: no fingerprint
        assertEquals(true, j.getJSONObject("params").getBoolean("auto"))
        // A reply about another action is an error, never a shown success.
        t.script.add(RawReply(200, JSONObject("""{"ok":true,"action":"load_model","target_id":"x"}""")))
        assertTrue(client.run("toggle_auto", "c-1", mapOf("auto" to true)) is DeskResult.Error)
    }

    @Test fun tierHRunNeverLeavesThePhone() {
        val t = FakePaletteTransport()
        val client = PaletteClient(t)
        val r = client.run("gate_config", "gate-config", emptyMap())
        assertTrue(r is DeskResult.Error)
        assertEquals("tier_h_refused", (r as DeskResult.Error).code)
        assertTrue(t.sent.isEmpty())
        assertTrue(client.run("run_command", "register-key",
            mapOf("chat_id" to "c-1")) is DeskResult.Error)
        assertTrue(t.sent.isEmpty())
    }

    @Test fun searchAndArtifactsPathsAndParsing() {
        val t = FakePaletteTransport()
        t.script.add(RawReply(200, JSONObject(ITEMS)))
        t.script.add(RawReply(200, JSONObject(ARTIFACTS)))
        val client = PaletteClient(t)
        assertTrue(client.search("škola sync") is DeskResult.Ok)
        assertEquals("/api/palette?q=%C5%A1kola%20sync&limit=30", t.sent[0].second)
        val arts = (client.artifacts("c-1") as DeskResult.Ok).value
        assertEquals(listOf("a-1"), arts.map { it.id })            // other chat filtered
        assertEquals(listOf(2, 1), arts[0].versionNumbers())
        assertFalse(arts[0].networkAllowed)                        // no network by default
        assertEquals("/api/artifacts?chat_id=c-1", t.sent[1].second)
        assertEquals("/api/artifacts/a-1/download?chat_id=c-1&version=2",
            PaletteRun.downloadPath("a-1", 2, "c-1"))
        assertEquals("/api/artifacts/a-1?chat_id=c-1&version=2",
            PaletteRun.artifactPath("a-1", 2, "c-1"))
        assertNull(PaletteParse.artifacts(JSONObject("{}"), "c-1"))
    }

    @Test fun signedTextShape() {
        val text = PaletteRun.signedText("mut-0001", 123L, "toggle_auto", "c-1",
            mapOf("auto" to true))
        assertTrue(text.startsWith("palette-run|mut-0001|123|"))
        assertEquals(64, text.substringAfterLast('|').length)
    }

    @Test
    fun aMistypedWordStillMatches() {
        for (typed in listOf("grafify", "grafity", "graphfy", "graphifi")) {
            org.junit.Assert.assertTrue(typed, PaletteFuzzy.near(typed, "Search Graphify"))
        }
        org.junit.Assert.assertTrue(PaletteFuzzy.near("brainstrom", "Brainstorm"))
        for (other in listOf("zzzz", "gra", "plane tickets")) {
            org.junit.Assert.assertFalse(other, PaletteFuzzy.near(other, "Search Graphify"))
        }
    }
}
