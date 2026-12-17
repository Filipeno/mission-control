package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Fake mc-pi: scripted replies, records every body. */
private class FakeDeskTransport : NeedsTransport {
    val sent = ArrayList<Triple<String, String, String?>>()
    var script = ArrayDeque<Any>()          // RawReply or IOException
    override fun send(method: String, path: String, bodyText: String?): RawReply {
        sent += Triple(method, path, bodyText)
        val n = script.removeFirstOrNull() ?: RawReply(201, JSONObject("""{"id":"c1","engine":"claude","state":"working"}"""))
        if (n is IOException) throw n
        if (n is ApiError) throw n
        return n as RawReply
    }
}

private const val ENGINES = """{"engines":[
 {"id":"claude","label":"Claude","good_for":"Hard coding","available":true,"reason":"",
  "models":[{"id":"sonnet","label":"Sonnet"},{"id":"opus","label":"Opus","loaded":null}],
  "efforts":["low","medium","high"],"default_model":"sonnet"},
 {"id":"local","label":"Local","available":true,
  "models":[{"id":"qwen","label":"Qwen","loaded":true},{"id":"llama","label":"Llama","loaded":false}],
  "efforts":[],"default_model":"qwen"},
 {"id":"codex","label":"Codex","good_for":"Second opinion","available":false,"reason":"codex is not signed in",
  "models":[],"efforts":["low"],"default_model":""},
 {"label":"no id, dropped"}],
 "folder_roots":["D:\\projekty","D:\\Škola"]}"""

private fun engines() = DeskParse.engines(JSONObject(ENGINES))

class DeskApiTest {
    @Test fun parsesEngines() {
        val d = engines()
        assertEquals(listOf("claude", "local", "codex"), d.engines.map { it.id })
        assertEquals(listOf("D:\\projekty", "D:\\Škola"), d.folderRoots)
        val claude = d.engine("claude")!!
        assertTrue(claude.available); assertEquals("Hard coding", claude.goodFor); assertEquals("", claude.reason)
        assertEquals(listOf("low", "medium", "high"), claude.efforts)
        assertEquals("sonnet", claude.preselectedModel())
        assertNull(claude.models[0].loaded)                 // missing loaded = unknown, not false
        assertNull(claude.models[1].loaded)                 // explicit null too
        val local = d.engine("local")!!
        assertEquals("", local.goodFor); assertEquals("", local.reason)   // missing fields default, no crash
        assertEquals(true, local.models[0].loaded); assertEquals(false, local.models[1].loaded)
        val codex = d.engine("codex")!!
        assertFalse(codex.available); assertEquals("codex is not signed in", codex.reason)
        assertEquals("", codex.preselectedModel())          // no models, no default
        assertNull(d.engine("gemini"))
        // A default_model that is not offered falls back to the first offered model.
        val odd = DeskParse.engines(JSONObject("""{"engines":[{"id":"x","available":true,
            "models":[{"id":"a"}],"default_model":"gone"}]}""")).engines[0]
        assertEquals("a", odd.label); assertEquals("a", odd.models[0].label); assertEquals("a", odd.preselectedModel())
        assertEquals(emptyList<String>(), DeskParse.engines(JSONObject("{}")).folderRoots)
    }

    // Vectors computed with Python json.dumps(sort_keys, (",",":"), ensure_ascii=False) + sha256, as in NeedsApiTest.
    @Test fun signedTextAndCanonicalHash() {
        val r = DeskChatRequest("claude", "sonnet", "D:\\projekty\\mc-desk", "", "Ahoj, oprav \"x\"\nprosím", "")
        assertEquals(
            "9e85f86047123d11d1dfc81ab3b9ca72f254ba9077e7b728254e555275607690",
            NeedsSigning.contentHash(DeskChat.content(r)),
        )
        assertEquals(
            "desk-chat|mid-12345678|1700000000|9e85f86047123d11d1dfc81ab3b9ca72f254ba9077e7b728254e555275607690",
            DeskChat.signedText("mid-12345678", 1700000000, r),
        )
        val local = DeskChatRequest("local", "qwen", "", "Test", "hi", "high")
        assertEquals(
            "desk-chat|mid-87654321|1700000001|7bac5f92ff46dca1d50eb8665913a1593ac8d730e2d17990eb72293fcaed20e8",
            DeskChat.signedText("mid-87654321", 1700000001, local),
        )
    }

    @Test fun bodyMatchesSignedContent() {
        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val p = c.prepare(DeskChatRequest(" claude ", "sonnet", " D:\\projekty\\x ", " T ", " hi ", ""))
        assertEquals("mutation-1", p.mutationId)
        // Trimmed once in prepare: the signed text hashes the trimmed fields the body carries.
        assertEquals(DeskChat.signedText("mutation-1", 1_700_000_000L, p.request), p.signedText)
        val b = JSONObject(p.body("SIG"))
        assertEquals("claude", b.getString("engine")); assertEquals("D:\\projekty\\x", b.getString("folder"))
        assertEquals("T", b.getString("title")); assertEquals("hi", b.getString("first_message"))
        assertEquals("", b.getString("effort")); assertEquals("mutation-1", b.getString("mutation_id"))
        assertEquals(1_700_000_000L, b.getLong("ts")); assertEquals("SIG", b.getString("sig"))
        assertEquals(9, b.length())
        // A new attempt is a new mutation_id (never reuse one after a failure/cancel).
        assertEquals("mutation-2", c.prepare(p.request).mutationId)
        assertTrue(Regex("[A-Za-z0-9_-]{8,128}").matches(java.util.UUID.randomUUID().toString()))
    }

    @Test fun folderRules() {
        val roots = listOf("D:\\projekty", "D:\\Škola")
        assertTrue(DeskChat.folderUnderRoots("D:\\projekty", roots))            // the root itself (the prefill)
        assertTrue(DeskChat.folderUnderRoots("D:\\projekty\\mc-desk", roots))
        assertTrue(DeskChat.folderUnderRoots("d:/projekty/mc-desk/", roots))    // case, slashes, trailing slash
        assertTrue(DeskChat.folderUnderRoots("D:\\škola\\MAT", roots))
        assertFalse(DeskChat.folderUnderRoots("D:\\projektyevil", roots))       // prefix is not inside
        assertFalse(DeskChat.folderUnderRoots("D:\\ai-hub\\files", roots))
        assertFalse(DeskChat.folderUnderRoots("D:\\projekty\\..\\ai-hub", roots))      // ".." walks out of the root
        assertFalse(DeskChat.folderUnderRoots("d:/projekty/sub/../../evil", roots))
        assertTrue(DeskChat.folderUnderRoots("D:\\projekty\\..foo", roots))           // only a whole ".." segment walks out
        assertFalse(DeskChat.folderUnderRoots("", roots))
        assertFalse(DeskChat.folderUnderRoots("D:\\projekty", emptyList()))
        assertNull(DeskChat.folderProblem("local", "", roots))                  // local: empty = fixed folder
        assertNotNull(DeskChat.folderProblem("claude", "", roots))
        assertNotNull(DeskChat.folderProblem("local", "C:\\Windows", roots))    // a given folder must still be allowed
        assertNull(DeskChat.folderProblem("local", "D:\\projekty\\x", roots))
    }

    @Test fun validation() {
        val d = engines()
        fun req(engine: String, model: String, folder: String, msg: String = "hi", effort: String = "") =
            DeskChatRequest(engine, model, folder, "", msg, effort)
        assertNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x"), d.engine("claude"), d.folderRoots))
        assertNull(DeskChat.validate(req("local", "qwen", ""), d.engine("local"), d.folderRoots))
        assertNull(DeskChat.validate(req("claude", "opus", "D:\\projekty", effort = "high"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("codex", "", "D:\\projekty\\x"), d.engine("codex"), d.folderRoots))  // unavailable
        assertEquals("codex is not signed in",
            DeskChat.validate(req("codex", "", "D:\\projekty\\x"), d.engine("codex"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x", msg = "  "), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "nope", "D:\\projekty\\x"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x", effort = "max"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "C:\\x"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x"), null, d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x"), d.engine("local"), d.folderRoots))
    }

    @Test fun clientCallsAndErrorMapping() {
        val t = FakeDeskTransport()
        val c = DeskClient(t, { "mutation-1" }, { 1_700_000_000L })
        t.script.add(RawReply(200, JSONObject(ENGINES)))
        val got = c.fetchEngines()
        assertTrue(got is DeskResult.Ok); assertEquals(3, (got as DeskResult.Ok).value.engines.size)
        assertEquals(Triple("GET", "/api/desk/engines", null), t.sent[0])

        t.script.add(RawReply(404, JSONObject("""{"error":"not_configured"}""")))
        assertTrue(c.fetchEngines() is DeskResult.NotConfigured)

        val p = c.prepare(DeskChatRequest("claude", "sonnet", "D:\\projekty\\x", "", "hi", ""))
        t.script.add(RawReply(201, JSONObject(
            """{"id":"c9","engine":"claude","model":"sonnet","effort":"","folder":"D:\\projekty\\x","title":"hi","state":"working"}""")))
        val made = c.send(p, "SIG")
        assertTrue(made is DeskResult.Ok)
        val created = (made as DeskResult.Ok).value
        assertEquals("c9", created.id); assertEquals("working", created.state)
        assertEquals("POST", t.sent.last().first); assertEquals("/api/desk/chats", t.sent.last().second)
        assertEquals("SIG", JSONObject(t.sent.last().third!!).getString("sig"))

        // Server detail is carried through for the sheet to show (400 / 403 fingerprint / 409).
        for ((status, code) in listOf(400 to "bad_folder", 403 to "fingerprint", 409 to "engine_unavailable")) {
            t.script.add(RawReply(status, JSONObject("""{"error":"$code","detail":"why $code"}""")))
            val r = c.send(p, "SIG")
            assertTrue(r is DeskResult.Error)
            val err = r as DeskResult.Error
            assertEquals(status, err.status); assertEquals(code, err.code); assertEquals("why $code", err.detail)
        }
        t.script.add(RawReply(401, JSONObject("""{"error":"unauthorized"}""")))
        assertTrue(c.fetchEngines() is DeskResult.Unauthorized)
        t.script.add(IOException("down"))
        assertTrue(c.fetchEngines() is DeskResult.Offline)
        t.script.add(ApiError(0, "Pi not reachable (home Wi-Fi or VPN?)"))
        assertTrue(c.send(p, "SIG") is DeskResult.Offline)
    }
}
