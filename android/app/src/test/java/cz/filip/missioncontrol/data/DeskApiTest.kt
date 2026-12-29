package cz.filip.missioncontrol.data

import org.json.JSONArray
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
 {"id":"local","label":"Local","available":true,"loaded_id":"qwen",
  "models":[{"id":"qwen","label":"Qwen3.6-35B abliterated","loaded":true,"note":"best coder/agent",
             "tok_s":[32,40,36],"ctx":32768,"spec":false,"tuned":true,
             "bench":{"tests":[{"name":"coding","result":"pass","note":"fast","date":"2026-12-17"}],
                      "speed_notes":"steady","good_for":"coding"}},
            {"id":"llama","label":"Llama","loaded":false}],
  "efforts":[],"default_model":"qwen"},
 {"id":"codex","label":"Codex","good_for":"Second opinion","available":false,"reason":"codex is not signed in",
  "models":[],"efforts":["low"],"default_model":""},
 {"label":"no id, dropped"}],
 "folder_roots":["D:\\projekty","D:\\Škola"]}"""

private fun engines() = DeskParse.engines(JSONObject(ENGINES))

class DeskApiTest {
    @Test fun askIsSignedAndPostedOnlyWhenOn() {
        val off = DeskChatRequest("claude", "sonnet", "D:\\projekty", "", "hi", "")
        val on = DeskChatRequest("claude", "sonnet", "D:\\projekty", "", "hi", "", ask = true)
        assertTrue(!DeskChat.content(off).containsKey("ask"))
        assertTrue(!DeskChat.body(off, "m-123456", 1L, "").has("ask"))
        assertTrue(DeskChat.content(on)["ask"] == true)
        assertTrue(DeskChat.body(on, "m-123456", 1L, "s").getBoolean("ask"))
        assertTrue(DeskChat.signedText("m-123456", 1L, off) != DeskChat.signedText("m-123456", 1L, on))
        assertTrue(on.normalized().ask)
    }

    @Test fun parsesEngines() {
        val d = engines()
        assertEquals(listOf("claude", "local", "codex"), d.engines.map { it.id })
        assertEquals(listOf("D:\\projekty", "D:\\Škola"), d.folderRoots)
        val claude = d.engine("claude")!!
        assertTrue(claude.available); assertEquals("Hard coding", claude.goodFor); assertEquals("", claude.reason)
        assertEquals(listOf("low", "medium", "high"), claude.efforts)
        assertEquals("sonnet", claude.preselectedModel())
        assertEquals("low", claude.preselectedEffort()) // routing default: Sonnet/low
        assertNull(claude.models[0].loaded)                 // missing loaded = unknown, not false
        assertNull(claude.models[1].loaded)                 // explicit null too
        val local = d.engine("local")!!
        assertEquals("", local.goodFor); assertEquals("", local.reason)   // missing fields default, no crash
        assertEquals(true, local.models[0].loaded); assertEquals(false, local.models[1].loaded)
        assertEquals("qwen", local.loadedId); assertEquals("", claude.loadedId)
        val qwen = local.models[0]
        assertEquals("best coder/agent", qwen.note)
        assertEquals(listOf(32.0, 40.0, 36.0), qwen.tokS)
        assertEquals(32768, qwen.ctx); assertEquals(false, qwen.spec); assertEquals(true, qwen.tuned)
        assertEquals("coding", qwen.bench!!.goodFor); assertEquals("steady", qwen.bench!!.speedNotes)
        assertEquals(1, qwen.bench!!.tests.size)
        assertEquals("coding", qwen.bench!!.tests[0].name); assertEquals("pass", qwen.bench!!.tests[0].result)
        assertEquals("fast", qwen.bench!!.tests[0].note); assertEquals("2026-12-17", qwen.bench!!.tests[0].date)
        val llama = local.models[1]                                        // bare model: every new field defaults
        assertEquals("", llama.note); assertEquals(emptyList<Double>(), llama.tokS)
        assertNull(llama.ctx); assertNull(llama.spec); assertNull(llama.tuned); assertNull(llama.bench)
        val codex = d.engine("codex")!!
        assertFalse(codex.available); assertEquals("codex is not signed in", codex.reason)
        assertEquals("", codex.preselectedModel())          // no models, no default
        assertNull(d.engine("gemini"))
        // A default_model that is not offered falls back to the first offered model.
        val odd = DeskParse.engines(JSONObject("""{"engines":[{"id":"x","available":true,
            "models":[{"id":"a"}],"default_model":"gone"}]}""")).engines[0]
        assertEquals("x", odd.label); assertEquals("a", odd.models[0].label); assertEquals("a", odd.preselectedModel())
        assertEquals(emptyList<String>(), DeskParse.engines(JSONObject("{}")).folderRoots)
    }

    // Vectors computed with Python json.dumps(sort_keys, (",",":"), ensure_ascii=False) + sha256, as in NeedsApiTest.
    @Test fun signedTextAndCanonicalHash() {
        val r = DeskChatRequest("claude", "sonnet", "D:\\projekty\\mc-desk", "", "Ahoj, oprav \"x\"\nprosím", "")
        assertEquals(
            "15cdc11f9d97799f98f90d27e90f24ed6e81baf4a3f9f7472b2474780c586828",
            NeedsSigning.contentHash(DeskChat.content(r)),
        )
        assertEquals(
            "desk-chat|mid-12345678|1700000000|15cdc11f9d97799f98f90d27e90f24ed6e81baf4a3f9f7472b2474780c586828",
            DeskChat.signedText("mid-12345678", 1700000000, r),
        )
        val local = DeskChatRequest("local", "qwen", "", "Test", "hi", "high")
        assertEquals(
            "desk-chat|mid-87654321|1700000001|0f6158f8735acc527307c313a01e91afb2c7505aa09903ea37d806d0590a1493",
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
        assertEquals(false, b.getBoolean("auto"))           // AUTO off is sent explicitly, and signed
        assertEquals(1_700_000_000L, b.getLong("ts")); assertEquals("SIG", b.getString("sig"))
        assertEquals(10, b.length())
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
        assertNull(DeskChat.validate(req("local", "qwen", ""), d.engine("local"), d.folderRoots))   // qwen is loaded
        // A not-loaded local model cannot start: the sheet must offer the explicit Load step first.
        assertEquals("Load Llama first.", DeskChat.validate(req("local", "llama", ""), d.engine("local"), d.folderRoots))
        assertEquals("Load Llama first.", DeskChat.localLoadProblem(d.engine("local"), "llama"))
        assertNull(DeskChat.localLoadProblem(d.engine("local"), "qwen"))        // loaded
        assertNull(DeskChat.localLoadProblem(d.engine("local"), "gone"))        // unknown model: validate's model check speaks
        assertNull(DeskChat.localLoadProblem(d.engine("claude"), "sonnet"))     // only the local engine
        assertNull(DeskChat.localLoadProblem(null, "llama"))
        assertNull(DeskChat.validate(req("claude", "opus", "D:\\projekty", effort = "high"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("codex", "", "D:\\projekty\\x"), d.engine("codex"), d.folderRoots))  // unavailable
        assertEquals("codex is not signed in",
            DeskChat.validate(req("codex", "", "D:\\projekty\\x"), d.engine("codex"), d.folderRoots))
        // Round 6i: the first message is optional; an empty/blank one starts a ready chat.
        assertNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x", msg = ""), d.engine("claude"), d.folderRoots))
        assertNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x", msg = "  "), d.engine("claude"), d.folderRoots))
        assertNull(DeskChat.validate(req("local", "qwen", "", msg = ""), d.engine("local"), d.folderRoots))
        // A blank first message posts as "" exactly (mc-pi accepts "", refuses whitespace-only).
        val blankReq = DeskChatRequest("claude", "sonnet", "D:\\projekty\\x", "", "  \n ", "").normalized()
        assertEquals("", blankReq.firstMessage)
        assertEquals("", JSONObject(DeskChat.body(blankReq, "mutation-1", 1L, "SIG").toString()).getString("first_message"))
        assertNotNull(DeskChat.validate(req("claude", "nope", "D:\\projekty\\x"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x", effort = "max"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "C:\\x"), d.engine("claude"), d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x"), null, d.folderRoots))
        assertNotNull(DeskChat.validate(req("claude", "sonnet", "D:\\projekty\\x"), d.engine("local"), d.folderRoots))
    }

    @Test fun parsesWrongTypedModelFieldsSafely() {
        val e = DeskParse.engines(JSONObject("""{"engines":[{"id":"local","available":true,"loaded_id":42,
            "models":[
             {"id":"a","label":"A","loaded":"true","note":123,"tok_s":"fast","ctx":"32768","spec":"yes","tuned":1,"bench":"no"},
             {"id":"b","label":"B","loaded":false,"tok_s":[32,"x",null,26.5,-1,0],"ctx":16384.0,"spec":true,
              "bench":{"tests":"no","speed_notes":7,"good_for":"chat"}},
             {"id":"c","label":"C","bench":{"tests":[{"name":"t"}],"speed_notes":"","good_for":""}},
             {"id":"d","label":"D","bench":{}}]}]}""")).engines[0]
        assertEquals("", e.loadedId)                       // wrong-typed loaded_id is absent, not "42"
        val a = e.models[0]
        assertNull(a.loaded); assertEquals("", a.note); assertEquals(emptyList<Double>(), a.tokS)
        assertNull(a.ctx); assertNull(a.spec); assertNull(a.tuned); assertNull(a.bench)
        val b = e.models[1]
        assertEquals(emptyList<Double>(), b.tokS)          // one bad entry: whole list absent, positions never shift
        assertEquals(16384, b.ctx); assertEquals(true, b.spec)
        assertEquals("chat", b.bench!!.goodFor); assertEquals("", b.bench!!.speedNotes)
        assertEquals(emptyList<DeskBenchTest>(), b.bench!!.tests)
        assertEquals(1, e.models[2].bench!!.tests.size)    // a test with only a name still counts
        assertEquals("", e.models[2].bench!!.tests[0].result)
        assertNull(e.models[3].bench)                      // an empty bench object is no bench
        // Loaded unknown (old mc-pi) still gates Start: the Load step is offered instead.
        assertEquals("Load A first.", DeskChat.localLoadProblem(e, "a"))
    }

    @Test fun modelSortAndSpeedText() {
        fun m(id: String, label: String, loaded: Boolean? = false, tuned: Boolean? = null, tokS: List<Double> = emptyList()) =
            DeskModel(id, label, loaded, tokS = tokS, tuned = tuned)
        val sorted = DeskModels.sortedModels(listOf(
            m("slow", "Slow", tuned = true, tokS = listOf(8.5, 7.3, 5.4)),
            m("untuned-fast", "Untuned", tuned = false, tokS = listOf(99.0)),
            m("loaded", "Loaded", loaded = true, tuned = true, tokS = listOf(10.0)),
            m("fast", "Fast", tuned = true, tokS = listOf(47.0, 45.0, 43.0)),
            m("unknown", "Unknown", tuned = null),
            m("beta", "Beta", tuned = true, tokS = listOf(32.0)),
            m("alpha", "Alpha", tuned = true, tokS = listOf(32.0)),
        ))
        // Loaded first; then tuned by speed (label breaks the 32 tie); untuned/unknown last by speed.
        assertEquals(listOf("loaded", "fast", "alpha", "beta", "slow", "untuned-fast", "unknown"), sorted.map { it.id })
        assertEquals("32/26/20 tok/s", DeskModels.speedText(m("x", "X", tokS = listOf(32.0, 26.0, 20.0))))
        assertEquals("8.5/7.3/5.4 tok/s", DeskModels.speedText(m("x", "X", tokS = listOf(8.5, 7.3, 5.4))))
        assertEquals("47 tok/s", DeskModels.speedText(m("x", "X", tokS = listOf(47.0))))
        assertEquals("", DeskModels.speedText(m("x", "X")))
    }

    @Test fun localLoadSigningBodyAndClient() {
        // Vector: sha256 of canonical {"model":"qwen36"}, computed with Python like the desk-chat vectors.
        assertEquals(
            "98e7bb5d16ec7c2a3f75e8034b4a5c43afbce0b162f6cb6350ad3952e49e0326",
            NeedsSigning.contentHash(DeskLoad.content("qwen36")),
        )
        assertEquals(
            "desk-local-load|mid-12345678|1700000000|98e7bb5d16ec7c2a3f75e8034b4a5c43afbce0b162f6cb6350ad3952e49e0326",
            DeskLoad.signedText("mid-12345678", 1700000000, "qwen36"),
        )
        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val p = c.prepareLoad(" qwen36 ")
        assertEquals("qwen36", p.model)                    // trimmed once, signed == posted
        assertEquals(DeskLoad.signedText("mutation-1", 1_700_000_000L, "qwen36"), p.signedText)
        val b = JSONObject(p.body("SIG"))
        assertEquals("qwen36", b.getString("model")); assertEquals("mutation-1", b.getString("mutation_id"))
        assertEquals(1_700_000_000L, b.getLong("ts")); assertEquals("SIG", b.getString("sig"))
        assertEquals(4, b.length())
        assertEquals("mutation-2", c.prepareLoad("qwen36").mutationId)   // a retry is a new attempt

        t.script.add(RawReply(202, JSONObject("""{"state":"loading","model":"qwen36","loaded_id":"qwen"}""")))
        val started = c.sendLoad(p, "SIG")
        assertTrue(started is DeskResult.Ok)
        val st = (started as DeskResult.Ok).value
        assertEquals("loading", st.state); assertEquals("qwen36", st.model)
        assertEquals("qwen", st.loadedId); assertEquals("", st.error)
        assertEquals("POST", t.sent.last().first); assertEquals("/api/desk/local/load", t.sent.last().second)
        assertEquals("SIG", JSONObject(t.sent.last().third!!).getString("sig"))

        t.script.add(RawReply(200, JSONObject(
            """{"state":"failed","model":"qwen36","loaded_id":"qwen","error":"pc-mode failed"}""")))
        val failed = c.fetchLoadStatus()
        assertTrue(failed is DeskResult.Ok)
        val fv = (failed as DeskResult.Ok).value
        assertEquals("failed", fv.state); assertEquals("pc-mode failed", fv.error)
        assertEquals(Triple("GET", "/api/desk/local/load", null), t.sent.last())

        // Refusals keep mc-pi's words: 409 another load running, 400 unknown model, 403 fingerprint.
        for ((status, code) in listOf(409 to "load_in_progress", 400 to "bad_args", 403 to "fingerprint")) {
            t.script.add(RawReply(status, JSONObject("""{"error":"$code","detail":"why $code"}""")))
            val r = c.sendLoad(p, "SIG")
            assertTrue(r is DeskResult.Error)
            assertEquals(status, (r as DeskResult.Error).status); assertEquals(code, r.code)
        }
        t.script.add(IOException("down"))
        assertTrue(c.fetchLoadStatus() is DeskResult.Offline)
        // A status with wrong-typed fields parses to defaults, no crash.
        val odd = DeskParse.loadStatus(JSONObject("""{"state":1,"model":null,"error":{"x":1}}"""))
        assertEquals("", odd.state); assertEquals("", odd.model); assertEquals("", odd.loadedId); assertEquals("", odd.error)
    }

    @Test fun loadedIdWinsCapsAndLoadStatusOwnership() {
        // loaded_id disagrees with the per-model flags: loaded_id is the truth for preselect + gating.
        val e = DeskParse.engines(JSONObject("""{"engines":[{"id":"local","available":true,"loaded_id":"qwen",
            "models":[{"id":"qwen","label":"Qwen","loaded":false},{"id":"llama","label":"Llama","loaded":true},
                      {"id":"qwen","label":"Duplicate"}]},
            {"id":"local","available":true,"models":[]}]}""")).engines
        assertEquals(1, e.size)                            // duplicate engine id dropped
        assertEquals(listOf("qwen", "llama"), e[0].models.map { it.id })   // duplicate model id dropped
        assertEquals(true, e[0].models[0].loaded); assertEquals(false, e[0].models[1].loaded)
        assertEquals("qwen", e[0].preselectedModel())
        assertNull(DeskChat.localLoadProblem(e[0], "qwen"))
        assertEquals("Load Llama first.", DeskChat.localLoadProblem(e[0], "llama"))
        // loaded_id naming no listed model: nothing is loaded, every model is gated.
        val none = DeskParse.engines(JSONObject("""{"engines":[{"id":"local","available":true,"loaded_id":"gone",
            "models":[{"id":"qwen","label":"Qwen","loaded":true}]}]}""")).engines[0]
        assertEquals(false, none.models[0].loaded)
        assertEquals("Load Qwen first.", DeskChat.localLoadProblem(none, "qwen"))

        // Hostile sizes: model list capped at the registry cap, long strings capped, fractional ctx absent.
        val many = JSONArray()
        repeat(200) { i -> many.put(JSONObject().put("id", "m$i").put("label", "M$i")) }
        val capped = DeskParse.engines(JSONObject().put("engines", JSONArray().put(
            JSONObject().put("id", "local").put("available", true).put("models", many)))).engines[0]
        assertEquals(128, capped.models.size)
        val odd = DeskParse.engines(JSONObject().put("engines", JSONArray().put(
            JSONObject().put("id", "local").put("available", true).put("models", JSONArray()
                .put(JSONObject().put("id", "a").put("ctx", 0.5).put("note", "x".repeat(5000)))
                .put(JSONObject().put("id", "b").put("ctx", 16384.5))
                .put(JSONObject().put("id", "c").put("tok_s", JSONArray(listOf(32, 26.5, 20)))))))).engines[0]
        assertNull(odd.models[0].ctx); assertEquals(2000, odd.models[0].note.length)
        assertNull(odd.models[1].ctx)
        assertEquals(listOf(32.0, 26.5, 20.0), odd.models[2].tokS)   // a clean list is kept as-is

        // A status about another model is neither our success nor our failure.
        fun st(state: String, model: String, loadedId: String) = DeskLoadStatus(state, model, loadedId, "")
        assertTrue(DeskLoad.isLoadedFor(st("loaded", "qwen36", "qwen36"), "qwen36"))
        assertFalse(DeskLoad.isLoadedFor(st("loaded", "qwen", "qwen"), "qwen36"))     // previous load
        assertTrue(DeskLoad.isLoadedFor(st("loading", "llama", "qwen36"), "qwen36"))  // ours still loaded
        assertFalse(DeskLoad.isLoadedFor(st("loading", "qwen36", "qwen"), "qwen36"))
        assertTrue(DeskLoad.isFailedFor(st("failed", "qwen36", "qwen"), "qwen36"))
        assertTrue(DeskLoad.isFailedFor(st("failed", "", "qwen"), "qwen36"))
        assertFalse(DeskLoad.isFailedFor(st("failed", "llama", "qwen"), "qwen36"))
        assertFalse(DeskLoad.isFailedFor(st("loading", "qwen36", "qwen"), "qwen36"))
        assertTrue(DeskLoad.isCancelledFor(st("cancelled", "qwen36", "qwen"), "qwen36"))
        assertTrue(DeskLoad.isCancelledFor(st("cancelled", "", "qwen"), "qwen36"))
        assertFalse(DeskLoad.isCancelledFor(st("cancelled", "llama", "qwen"), "qwen36"))
        assertFalse(DeskLoad.isCancelledFor(st("loading", "qwen36", "qwen"), "qwen36"))
    }

    @Test fun cancelLoadSigningBodyAndClient() {
        // Vector: sha256 of canonical {"cancel":true}, computed with Python like the load vector.
        assertEquals(
            "516aa58b51b960ab88af9ab53f43e0bd314b857ee15ba92dfc242756ad71436e",
            NeedsSigning.contentHash(DeskLoad.cancelContent()),
        )
        assertEquals(
            "desk-local-load-cancel|mid-12345678|1700000000|516aa58b51b960ab88af9ab53f43e0bd314b857ee15ba92dfc242756ad71436e",
            DeskLoad.cancelSignedText("mid-12345678", 1700000000),
        )
        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val p = c.prepareCancelLoad()
        assertEquals(DeskLoad.cancelSignedText("mutation-1", 1_700_000_000L), p.signedText)
        val b = JSONObject(p.body(""))
        assertEquals("mutation-1", b.getString("mutation_id"))
        assertEquals(1_700_000_000L, b.getLong("ts")); assertEquals("", b.getString("sig"))
        assertEquals(3, b.length())                       // exactly mc-pi's CANCEL_LOAD_FIELDS
        assertEquals("mutation-2", c.prepareCancelLoad().mutationId)   // a retry is a new attempt

        t.script.add(RawReply(200, JSONObject(
            """{"state":"cancelled","model":"qwen36","loaded_id":"qwen"}""")))
        val r = c.sendCancelLoad(p, "")
        assertTrue(r is DeskResult.Ok)
        val st = (r as DeskResult.Ok).value
        assertEquals("cancelled", st.state); assertEquals("qwen36", st.model); assertEquals("qwen", st.loadedId)
        assertEquals("DELETE", t.sent.last().first); assertEquals("/api/desk/local/load", t.sent.last().second)
        assertEquals("mutation-1", JSONObject(t.sent.last().third!!).getString("mutation_id"))

        // Idle no-op and refusals keep mc-pi's words.
        t.script.add(RawReply(200, JSONObject("""{"state":"idle","model":"","loaded_id":"qwen"}""")))
        assertEquals("idle", (c.sendCancelLoad(p, "") as DeskResult.Ok).value.state)
        t.script.add(RawReply(409, JSONObject("""{"error":"mutation_id_reused","detail":"used"}""")))
        val refused = c.sendCancelLoad(p, "")
        assertTrue(refused is DeskResult.Error); assertEquals(409, (refused as DeskResult.Error).status)
        t.script.add(IOException("down"))
        assertTrue(c.sendCancelLoad(p, "") is DeskResult.Offline)
    }

    @Test fun forkSigningBodyAndClient() {
        // Vector: sha256 of canonical {"at_turn":2,"chat_id":"chat-1","expect":"hello wor",
        // "prompt":"hello world"}, computed with Python like the load vector.
        assertEquals(
            "93baef2eea5f5ec71750972a1614c9402ddea90518994672f9fee19f05faf3ce",
            NeedsSigning.contentHash(DeskFork.content("chat-1", 2, "hello wor", "hello world")),
        )
        assertEquals("0", DeskFork.tier())
        assertEquals("/api/desk/chats/chat-1/fork", DeskFork.path("chat-1"))
        assertNull(DeskFork.problem("chat-1", 2, "hello wor", "hello world"))
        assertTrue(DeskFork.problem("chat-1", 0, "", "") != null)
        assertTrue(DeskFork.problem("", 1, "", "") != null)
        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val p = c.prepareFork("chat-1", 2, "hello wor", "hello world")
        assertEquals(
            "desk-chat-fork|mutation-1|1700000000|93baef2eea5f5ec71750972a1614c9402ddea90518994672f9fee19f05faf3ce",
            p.signedText,
        )
        val b = JSONObject(p.body(""))
        assertEquals(2, b.getInt("at_turn")); assertEquals("hello wor", b.getString("expect"))
        assertEquals("hello world", b.getString("prompt"))
        assertEquals(6, b.length())                       // exactly mc-pi's FORK_FIELDS

        t.script.add(RawReply(201, JSONObject(
            """{"id":"chat-2","fork_of":"chat-1","at_turn":2}""")))
        val r = c.sendFork(p, "")
        assertTrue(r is DeskResult.Ok)
        val f = (r as DeskResult.Ok).value
        assertEquals("chat-2", f.id); assertEquals("chat-1", f.forkOf); assertEquals(2, f.atTurn)
        assertEquals("POST", t.sent.last().first)
        assertEquals("/api/desk/chats/chat-1/fork", t.sent.last().second)

        // An echo naming the source itself, or another turn, is an error, never a branch.
        t.script.add(RawReply(201, JSONObject(
            """{"id":"chat-1","fork_of":"chat-1","at_turn":2}""")))
        assertTrue(c.sendFork(p, "") is DeskResult.Error)
        t.script.add(RawReply(201, JSONObject(
            """{"id":"chat-3","fork_of":"chat-1","at_turn":3}""")))
        assertTrue(c.sendFork(p, "") is DeskResult.Error)
        t.script.add(RawReply(404, JSONObject("""{"error":"not_found","detail":"no chat"}""")))
        val refused = c.sendFork(p, "")
        assertTrue(refused is DeskResult.Error); assertEquals(404, (refused as DeskResult.Error).status)
        t.script.add(IOException("down"))
        assertTrue(c.sendFork(p, "") is DeskResult.Offline)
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

    @Test fun autoModeSigningBodyListAndClient() {
        // Tiers: arm and disarm need no fingerprint (Filip 2026-12-18; mc-pi tiers.chat_auto_tier agrees).
        assertEquals("0", DeskAuto.tier(true)); assertEquals("0", DeskAuto.tier(false))
        // Vectors: sha256 of canonical {"auto":true,"chat_id":"c-1"} / {"auto":false,...}, computed with Python.
        assertEquals(
            "a7cb023e1b57b87d808cd21df975858e001b0d69adca4a6cfec7441aa911efa6",
            NeedsSigning.contentHash(DeskAuto.content("c-1", true)),
        )
        assertEquals(
            "desk-chat-auto|mid-12345678|1700000000|a7cb023e1b57b87d808cd21df975858e001b0d69adca4a6cfec7441aa911efa6",
            DeskAuto.signedText("mid-12345678", 1700000000, "c-1", true),
        )
        assertEquals(
            "desk-chat-auto|mid-12345678|1700000000|d9afba182a13516aa7fce2533d1ef0944c9aa8acf352bfebbe87dde40fcd5c6a",
            DeskAuto.signedText("mid-12345678", 1700000000, "c-1", false),
        )
        assertEquals("/api/desk/chats/c-1/auto", DeskAuto.path("c-1"))
        assertEquals("/api/desk/chats/a%2Fb%20c/auto", DeskAuto.path("a/b c"))   // never a path escape

        // A new chat with AUTO on: auto is in the signed content and the posted body, byte for byte.
        val autoReq = DeskChatRequest("claude", "sonnet", "D:\\projekty\\x", "", "hi", "", auto = true)
        assertEquals(
            "fa4b5c71f6aba06235840d803948c95ea3bdc4fe42451abfcc29c6134528b5d1",
            NeedsSigning.contentHash(DeskChat.content(autoReq)),
        )
        assertTrue(JSONObject(DeskChat.body(autoReq, "mutation-1", 1L, "SIG").toString()).getBoolean("auto"))
        assertTrue(autoReq.normalized().auto)

        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val p = c.prepareAuto(" c-1 ", true)
        assertEquals("c-1", p.chatId)                       // trimmed once, signed == posted
        assertEquals(DeskAuto.signedText("mutation-1", 1_700_000_000L, "c-1", true), p.signedText)
        val b = JSONObject(p.body("SIG"))
        assertEquals(true, b.getBoolean("auto")); assertEquals("mutation-1", b.getString("mutation_id"))
        assertEquals(1_700_000_000L, b.getLong("ts")); assertEquals("SIG", b.getString("sig"))
        assertEquals(4, b.length())
        assertEquals("mutation-2", c.prepareAuto("c-1", false).mutationId)   // a retry is a new attempt

        t.script.add(RawReply(200, JSONObject("""{"id":"c-1","auto":true}""")))
        val on = c.sendAuto(p, "SIG")
        assertTrue(on is DeskResult.Ok)
        val onVal = (on as DeskResult.Ok).value
        assertEquals("c-1", onVal.id); assertTrue(onVal.auto)
        assertEquals("POST", t.sent.last().first); assertEquals("/api/desk/chats/c-1/auto", t.sent.last().second)

        // A reply about another chat, or the opposite state, is an error - never a shown AUTO state.
        for (reply in listOf("""{"id":"c-2","auto":true}""", """{"id":"c-1","auto":false}""", """{"id":"c-1","auto":"true"}""")) {
            t.script.add(RawReply(200, JSONObject(reply)))
            val r = c.sendAuto(p, "SIG")
            assertTrue(r is DeskResult.Error)
            assertEquals("relay_bad_response", (r as DeskResult.Error).code)
        }
        // OFF posts with sig "" (tier 0); refusals keep mc-pi's words.
        val off = c.prepareAuto("c-1", false)
        t.script.add(RawReply(200, JSONObject("""{"id":"c-1","auto":false}""")))
        assertTrue(c.sendAuto(off, "") is DeskResult.Ok)
        assertEquals("", JSONObject(t.sent.last().third!!).getString("sig"))
        // An OFF answer with a missing or string auto is not a confirmed OFF.
        for (reply in listOf("""{"id":"c-1"}""", """{"id":"c-1","auto":"false"}""", """{"id":"c-1","auto":0}""")) {
            t.script.add(RawReply(200, JSONObject(reply)))
            val r = c.sendAuto(off, "")
            assertTrue(r is DeskResult.Error)
            assertEquals("relay_bad_response", (r as DeskResult.Error).code)
        }
        t.script.add(RawReply(403, JSONObject("""{"error":"fingerprint","detail":"needs a fresh fingerprint","tier":"H"}""")))
        val refused = c.sendAuto(p, "")
        assertTrue(refused is DeskResult.Error)
        assertEquals(403, (refused as DeskResult.Error).status); assertEquals("fingerprint", refused.code)

        // Chat list: AUTO state per chat, wrong-typed auto reads off, junk/duplicate rows dropped,
        // most recently used first (c-2's last_activity is newer, so it leads despite arriving second).
        t.script.add(RawReply(200, JSONObject("""{"chats":[
            {"id":"c-1","engine":"claude","model":"sonnet","folder":"D:\\projekty\\x","title":"Fix it","state":"working","auto":true,"last_activity":"2026-12-17T09:00:00Z"},
            {"id":"c-2","engine":"local","title":"Night","state":"idle","auto":"true","last_activity":"2026-12-18T11:00:00Z"},
            {"id":"c-1","title":"duplicate"},{"title":"no id"},"junk"]}""")))
        val chats = c.fetchChats()
        assertTrue(chats is DeskResult.Ok)
        val rows = (chats as DeskResult.Ok).value
        assertEquals(listOf("c-2", "c-1"), rows.map { it.id })
        assertFalse(rows[0].auto); assertTrue(rows[1].auto)
        assertEquals("2026-12-18T11:00:00Z", rows[0].lastActivity)
        assertEquals("Fix it", rows[1].title); assertEquals("working", rows[1].state)
        assertFalse(rows[1].withAuto(false).auto); assertEquals("c-1", rows[1].withAuto(false).id)
        assertEquals("2026-12-17T09:00:00Z", rows[1].withAuto(false).lastActivity)
        assertEquals(Triple("GET", "/api/desk/chats", null), t.sent.last())
        assertEquals(emptyList<DeskChatSummary>(), DeskParse.chats(JSONObject("{}")))
        // Round 6h header fields: context_pct/agent parse when sent, absent/junk stay null/"".
        val hdr = DeskParse.chats(JSONObject("""{"chats":[
            {"id":"c-1","engine":"local","model":"qwen36","context_pct":13,"agent":"local"},
            {"id":"c-2","engine":"codex","context_pct":"13"},
            {"id":"c-3","engine":"claude","context_pct":140}]}"""))
        assertEquals(13, hdr[0].contextPct); assertEquals("local", hdr[0].agent)
        assertEquals(null, hdr[1].contextPct); assertEquals("codex", hdr[1].agent)
        assertEquals(null, hdr[2].contextPct)
        assertEquals(13, hdr[0].withAuto(true).contextPct)
        // Created echo: auto parsed strictly.
        assertTrue(DeskParse.created(JSONObject("""{"id":"c9","auto":true}""")).auto)
        assertFalse(DeskParse.created(JSONObject("""{"id":"c9","auto":"true"}""")).auto)
        assertFalse(DeskParse.created(JSONObject("""{"id":"c9"}""")).auto)
    }

    @Test fun queueParsingValidAndMalformed() {
        val st = DeskParse.queueState(JSONObject("""{"id":"c-1","state":"working","queue":[
            {"qid":"q-1","text":"first\nline","origin":"phone","created_at":"2026-12-18T18:00:00Z"},
            {"qid":"q-2","text":"second","origin":"web","created_at":"2026-12-18T18:01:00Z"},
            {"qid":"q-1","text":"duplicate dropped"},{"text":"no qid dropped"},"junk",
            {"qid":"q-3","text":42,"origin":7,"created_at":null}]}"""))!!
        assertEquals("c-1", st.id); assertEquals("working", st.state)
        assertEquals(listOf("q-1", "q-2", "q-3"), st.queue.map { it.qid })
        assertEquals("first\nline", st.queue[0].text); assertEquals("phone", st.queue[0].origin)
        assertEquals("2026-12-18T18:00:00Z", st.queue[0].createdAt)
        assertEquals("", st.queue[2].text); assertEquals("", st.queue[2].origin); assertEquals("", st.queue[2].createdAt)
        assertNull(st.queued); assertEquals("", st.qid)          // GET answer: no queued/qid
        assertEquals("edited", st.queue[0].withText("edited").text)
        assertEquals("q-1", st.queue[0].withText("edited").qid)
        // Add answer: queued/qid parsed strictly ("true" is not a bool).
        val added = DeskParse.queueState(JSONObject(
            """{"id":"c-1","state":"working","queued":true,"qid":"q-9","queue":[]}"""))!!
        assertEquals(true, added.queued); assertEquals("q-9", added.qid); assertTrue(added.queue.isEmpty())
        assertEquals(false, DeskParse.queueState(JSONObject(
            """{"id":"c-1","queued":false,"queue":[]}"""))!!.queued)
        assertNull(DeskParse.queueState(JSONObject(
            """{"id":"c-1","queued":"true","queue":[]}"""))!!.queued)
        // Malformed: no queue array is null, never a confirmed empty queue.
        assertNull(DeskParse.queueState(JSONObject("""{"id":"c-1","state":"idle"}""")))
        assertNull(DeskParse.queueState(JSONObject("""{"id":"c-1","queue":"none"}""")))
        assertNull(DeskParse.queueState(JSONObject("{}")))
        // Long queued text is kept whole (the edit dialog saves it back; 64 KiB cap, not 2000).
        val long = DeskParse.queueState(JSONObject().put("id", "c-1").put("queue", JSONArray().put(
            JSONObject().put("qid", "q-1").put("text", "x".repeat(5000)))))!!
        assertEquals(5000, long.queue[0].text.length)
        // Hostile size: capped.
        val many = JSONArray()
        repeat(100) { i -> many.put(JSONObject().put("qid", "q$i").put("text", "t$i")) }
        assertEquals(64, DeskParse.queueState(
            JSONObject().put("id", "c-1").put("queue", many))!!.queue.size)
    }

    @Test fun commandsParsingAndSlashLogic() {
        val cmds = DeskParse.commands(JSONObject("""{"commands":[
            {"name":"think","args":"off|on|auto|deep","description":"Thinking depth","engines":["local"]},
            {"name":"help","args":"","description":"List commands","engines":["local","claude"]},
            {"name":"stop","description":"Interrupt","engines":"local"},
            {"name":"think","args":"duplicate dropped"},{"args":"no name dropped"},"junk",
            {"name":"model","args":42,"description":null,"engines":["claude",7,null,""]}]}"""))!!
        assertEquals(listOf("think", "help", "stop", "model"), cmds.map { it.name })
        assertEquals("off|on|auto|deep", cmds[0].args); assertEquals(listOf("local"), cmds[0].engines)
        assertEquals("", cmds[2].args); assertEquals(emptyList<String>(), cmds[2].engines)   // wrong-typed engines
        assertEquals("", cmds[3].args); assertEquals("", cmds[3].description)
        assertEquals(listOf("claude"), cmds[3].engines)      // only real strings survive
        assertNull(DeskParse.commands(JSONObject("{}")))
        assertNull(DeskParse.commands(JSONObject("""{"commands":"none"}""")))
        assertTrue(DeskParse.commands(JSONObject("""{"commands":[]}"""))!!.isEmpty())

        // Slash menu: shows only while "/name" is being typed; filter is a case-insensitive prefix.
        assertTrue(DeskCommands.shouldShow("/"))
        assertTrue(DeskCommands.shouldShow("/th"))
        assertFalse(DeskCommands.shouldShow(""))
        assertFalse(DeskCommands.shouldShow("hi /th"))
        assertFalse(DeskCommands.shouldShow("/think deep"))
        assertFalse(DeskCommands.shouldShow("/think\n"))
        assertEquals(listOf("think", "help", "stop", "model"), DeskCommands.filter(cmds, "/").map { it.name })
        assertEquals(listOf("think"), DeskCommands.filter(cmds, "/th").map { it.name })
        assertEquals(listOf("think"), DeskCommands.filter(cmds, "/TH").map { it.name })
        assertTrue(DeskCommands.filter(cmds, "/zz").isEmpty())
        assertTrue(DeskCommands.filter(cmds, "/think deep").isEmpty())
        // Tap inserts "/name " with args, "/name" without.
        assertEquals("/think ", DeskCommands.insertText(cmds[0]))
        assertEquals("/help", DeskCommands.insertText(cmds[1]))
        // Cursor lands after the whole inserted command, not after "/".
        assertEquals(7, DeskCommands.insertCursor(cmds[0]))
        assertEquals(5, DeskCommands.insertCursor(cmds[1]))
        // Known commands execute without a user row: the composer clears their pill on success.
        assertTrue(DeskCommands.isCommand(cmds, "/think deep"))
        assertTrue(DeskCommands.isCommand(cmds, "/help"))
        assertTrue(DeskCommands.isCommand(cmds, "  /THINK deep"))
        assertFalse(DeskCommands.isCommand(cmds, "/bogus deep"))
        assertFalse(DeskCommands.isCommand(cmds, "hello /think"))
        assertFalse(DeskCommands.isCommand(cmds, "/"))
        assertFalse(DeskCommands.isCommand(cmds, "plain message"))
        // No registry yet (offline): any /word shape still counts, so no pill sticks.
        assertTrue(DeskCommands.isCommand(emptyList(), "/rename new name"))
        assertFalse(DeskCommands.isCommand(emptyList(), "plain message"))
        // Speech append: one space between, nothing for empty speech.
        assertEquals("hello world", DeskCommands.appended("hello", "world"))
        assertEquals("hello world", DeskCommands.appended("hello ", "world"))
        assertEquals("world", DeskCommands.appended("", "world"))
        assertEquals("hello", DeskCommands.appended("hello", "  "))
        assertEquals("/api/desk/commands", DeskQueue.commandsPath(""))
        assertEquals("/api/desk/commands?engine=local", DeskQueue.commandsPath("local"))
        assertEquals("/api/desk/commands?engine=a%2Fb", DeskQueue.commandsPath("a/b"))
    }

    @Test fun queueSigningBodiesTiersAndClient() {
        // Tiers mirror pi/tiers.py chat_queue_tier: every known op 0, unknown H.
        assertEquals("0", DeskQueue.tier("add")); assertEquals("0", DeskQueue.tier("edit"))
        assertEquals("0", DeskQueue.tier("send_now"))
        assertEquals("0", DeskQueue.tier("move")); assertEquals("0", DeskQueue.tier("remove"))
        assertEquals("H", DeskQueue.tier("bogus"))
        // Vectors: sha256 of the canonical JSON, computed with Python like the desk-chat vectors.
        assertEquals(
            "95a8cd017b46ba9fd7f05ba7999dfc90587937e5ada405fb46a3fe9069a7c397",
            NeedsSigning.contentHash(DeskQueue.contentAdd("c-1", "hi there")),
        )
        assertEquals(
            "desk-chat-queue-add|mid-12345678|1700000000|95a8cd017b46ba9fd7f05ba7999dfc90587937e5ada405fb46a3fe9069a7c397",
            DeskQueue.signedTextAdd("mid-12345678", 1700000000, "c-1", "hi there"),
        )
        assertEquals(
            "desk-chat-queue|mid-12345678|1700000000|257a58b21f687e93a16c55618f1c20d030b229165a89a15f99e3f90e676d8e32",
            DeskQueue.signedTextAction("mid-12345678", 1700000000, "c-1", "q-1", "edit", "new text", null),
        )
        assertEquals(
            "desk-chat-queue|mid-12345678|1700000000|f61fafb1c98b504078bc8ca91779fd1fb79ae6ebc70cf0ac511fa5279d1cb49d",
            DeskQueue.signedTextAction("mid-12345678", 1700000000, "c-1", "q-1", "move", null, 0),
        )
        assertEquals(
            "desk-chat-queue|mid-12345678|1700000000|877d4b505a26dda3d4c00f63af237df0feae4908eafd555418c6994c329270c2",
            DeskQueue.signedTextAction("mid-12345678", 1700000000, "c-1", "q-1", "remove", null, null),
        )
        assertEquals(
            "desk-chat-queue|mid-12345678|1700000000|674bd04a4e9e1d86572ff71952d4ac265cb43a6c5f6f88c23808f9a791bc6183",
            DeskQueue.signedTextAction("mid-12345678", 1700000000, "c-1", "q-1", "send_now", null, null),
        )
        assertEquals("/api/desk/chats/c-1/queue", DeskQueue.queuePath("c-1"))
        assertEquals("/api/desk/chats/c-1/queue/q-1", DeskQueue.actionPath("c-1", "q-1"))
        assertEquals("/api/desk/chats/a%2Fb/queue/q%201", DeskQueue.actionPath("a/b", "q 1"))

        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val add = c.prepareQueueAdd(" c-1 ", " hi there ")
        assertEquals("c-1", add.chatId); assertEquals("hi there", add.text)   // trimmed once, signed == posted
        assertEquals(DeskQueue.signedTextAdd("mutation-1", 1_700_000_000L, "c-1", "hi there"), add.signedText)
        val ab = JSONObject(add.body("SIG"))
        assertEquals("hi there", ab.getString("text")); assertEquals("mutation-1", ab.getString("mutation_id"))
        assertEquals(1_700_000_000L, ab.getLong("ts")); assertEquals("SIG", ab.getString("sig"))
        assertEquals(4, ab.length())

        t.script.add(RawReply(200, JSONObject(
            """{"id":"c-1","state":"working","queued":true,"qid":"q-9","queue":[{"qid":"q-9","text":"hi there","origin":"phone","created_at":"2026-12-18T18:00:00Z"}]}""")))
        val queued = c.sendQueueAdd(add, "SIG")
        assertTrue(queued is DeskResult.Ok)
        val qv = (queued as DeskResult.Ok).value
        assertEquals(true, qv.queued); assertEquals("q-9", qv.qid); assertEquals(1, qv.queue.size)
        assertEquals("POST", t.sent.last().first); assertEquals("/api/desk/chats/c-1/queue", t.sent.last().second)

        // Action bodies carry text only for edit and to only for move, exactly as signed.
        val edit = c.prepareQueueAction("c-1", "q-1", "edit", text = " new text ")
        val eb = JSONObject(edit.body("SIG"))
        assertEquals("edit", eb.getString("action")); assertEquals("new text", eb.getString("text"))
        assertFalse(eb.has("to")); assertEquals(5, eb.length())
        val move = c.prepareQueueAction("c-1", "q-1", "move", to = 0)
        val mb = JSONObject(move.body(""))
        assertEquals(0, mb.getInt("to")); assertFalse(mb.has("text")); assertEquals("", mb.getString("sig"))
        assertEquals(5, mb.length())
        val remove = c.prepareQueueAction("c-1", "q-1", "remove")
        val rb = JSONObject(remove.body(""))
        assertFalse(rb.has("text")); assertFalse(rb.has("to")); assertEquals(4, rb.length())

        t.script.add(RawReply(200, JSONObject("""{"id":"c-1","state":"working","queue":[]}""")))
        assertTrue(c.sendQueueAction(move, "") is DeskResult.Ok)
        assertEquals("/api/desk/chats/c-1/queue/q-1", t.sent.last().second)
        assertEquals("", JSONObject(t.sent.last().third!!).getString("sig"))   // tier 0 posts sig ""

        // Queue list + commands reads.
        t.script.add(RawReply(200, JSONObject("""{"id":"c-1","state":"idle","queue":[]}""")))
        val list = c.fetchQueue("c-1")
        assertTrue(list is DeskResult.Ok); assertEquals("idle", (list as DeskResult.Ok).value.state)
        assertEquals(Triple("GET", "/api/desk/chats/c-1/queue", null), t.sent.last())
        t.script.add(RawReply(200, JSONObject(
            """{"commands":[{"name":"help","args":"","description":"List","engines":["local"]}]}""")))
        val cmds = c.fetchCommands("local")
        assertTrue(cmds is DeskResult.Ok); assertEquals("help", (cmds as DeskResult.Ok).value[0].name)
        assertEquals(Triple("GET", "/api/desk/commands?engine=local", null), t.sent.last())

        // An answer about another chat, or with no queue/commands array, is an error.
        for (reply in listOf("""{"id":"c-2","queue":[]}""", """{"id":"c-1"}""", """{"id":"c-1","queue":"x"}""")) {
            t.script.add(RawReply(200, JSONObject(reply)))
            val r = c.fetchQueue("c-1")
            assertTrue(r is DeskResult.Error)
            assertEquals("relay_bad_response", (r as DeskResult.Error).code)
        }
        t.script.add(RawReply(200, JSONObject("{}")))
        assertTrue(c.fetchCommands("") is DeskResult.Error)
        // Refusals keep mc-pi's words; 404 not_configured and offline map like the other calls.
        t.script.add(RawReply(400, JSONObject("""{"error":"bad_args","detail":"queue is full"}""")))
        val refused = c.sendQueueAdd(add, "SIG")
        assertTrue(refused is DeskResult.Error)
        assertEquals("queue is full", (refused as DeskResult.Error).detail)
        t.script.add(RawReply(404, JSONObject("""{"error":"not_configured"}""")))
        assertTrue(c.fetchQueue("c-1") is DeskResult.NotConfigured)
        t.script.add(IOException("down"))
        assertTrue(c.fetchCommands("local") is DeskResult.Offline)

        // Chat summaries: queue_count parses strictly, absent stays null, withAuto keeps it.
        val rows = DeskParse.chats(JSONObject("""{"chats":[
            {"id":"c-1","engine":"local","queue_count":3},
            {"id":"c-2","engine":"local","queue_count":"3"},
            {"id":"c-3","engine":"local","queue_count":2.5},
            {"id":"c-4","engine":"local","queue_count":99},
            {"id":"c-5","engine":"local"}]}"""))
        assertEquals(3, rows.first { it.id == "c-1" }.queueCount)
        assertNull(rows.first { it.id == "c-2" }.queueCount)
        assertNull(rows.first { it.id == "c-3" }.queueCount)
        assertNull(rows.first { it.id == "c-4" }.queueCount)
        assertNull(rows.first { it.id == "c-5" }.queueCount)
        assertEquals(3, rows.first { it.id == "c-1" }.withAuto(true).queueCount)
    }
}

class DeskRoutinesTest {
    @Test fun tiersAreAllZeroNeverH() {
        for (a in DeskRoutines.ACTIONS) assertEquals("0", DeskRoutines.tier(a))
        assertEquals("H", DeskRoutines.tier("wipe"))
        assertEquals("H", DeskRoutines.tier(""))
    }

    @Test fun parsesRoutinesTemplatesRuns() {
        val rows = DeskRoutineParse.routines(JSONObject("""{"routines":[
            {"id":"r-1","name":"Disk","schedule":"0 7 * * *","timezone":"Europe/Prague",
             "steps":[{"type":"script","command":"df -h"}],
             "enabled":true,"overlap":"skip","missed":"run","notify":true,
             "last_run":"2026-12-18T07:00:00+01:00","next_run":"2026-12-19T07:00:00+01:00",
             "last_status":"failed","warnings":["step 0 cmd looks like a secret"]},
            {"id":"r-1","name":"dup"},{"name":"no id"}]}"""))!!
        assertEquals(1, rows.size)
        val r = rows[0]
        assertEquals("Disk", r.name); assertTrue(r.enabled); assertTrue(r.failed())
        assertEquals("df -h", r.steps[0].label())
        assertEquals("true", r.notify)
        assertFalse(r.withEnabled(false).enabled)
        assertEquals(listOf("step 0 cmd looks like a secret"), r.warnings)
        assertNull(DeskRoutineParse.routines(JSONObject("""{"nope":[]}""")))
        val templates = DeskRoutineParse.templates(JSONObject("""{"templates":[
            {"id":"morning-brief","name":"Morning brief","description":"d","enabled":false,
             "steps":[{"type":"ai","prompt":"summarize"}]}]}"""))!!
        assertEquals("morning-brief", templates[0].id)
        assertFalse(templates[0].enabled)
        assertEquals("summarize", templates[0].steps[0].label())
        val runs = DeskRoutineParse.runs(JSONObject("""{"id":"r-1","runs":[
            {"id":"run-1","routine_id":"r-1","started":"2026-12-18T07:00:00+01:00",
             "status":"ok","summary":"fine","steps":[{"name":"disk","status":"ok","summary":"12 GB"}]}]}"""))!!
        assertEquals("ok", runs[0].status)
        assertEquals("12 GB", runs[0].steps[0].summary)
        assertNull(DeskRoutineParse.runs(JSONObject("""{}""")))
    }

    @Test fun createBodyAndActionBodyShapes() {
        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        val req = DeskRoutineRequest(" Disk ", "0 7 * * *", "Europe/Prague", "df -h", "", true)
        assertNull(DeskRoutines.validate(req.normalized()))
        assertEquals("step", DeskRoutines.validate(req.copy2(command = "x", prompt = "y")))
        val p = c.prepareRoutineCreate(req)
        assertTrue(p.signedText.startsWith("desk-routine-create|mutation-1|1700000000|"))
        val body = JSONObject(p.body(""))
        assertEquals("Disk", body.getString("name"))
        assertEquals("script", body.getJSONArray("steps").getJSONObject(0).getString("type"))
        assertEquals("df -h", body.getJSONArray("steps").getJSONObject(0).getString("command"))
        // Action ops sign routine_id+action but post only the envelope (mc-pi refuses extra fields).
        val a = c.prepareRoutineAction("r-1", "dry-run")
        assertEquals("/api/desk/routines/r-1/dry-run", a.path)
        val ab = JSONObject(a.body(""))
        assertFalse(ab.has("routine_id")); assertFalse(ab.has("action"))
        assertTrue(ab.has("mutation_id"))
        val d = c.prepareRoutineAction("r-1", "delete")
        assertEquals("DELETE", d.method)
        assertEquals("/api/desk/routines/r-1", d.path)
    }

    @Test fun clientCallsRoutinesRoutes() {
        val t = FakeDeskTransport()
        var ids = 0
        val c = DeskClient(t, { "mutation-${++ids}" }, { 1_700_000_000L })
        t.script.add(RawReply(200, JSONObject("""{"routines":[{"id":"r-1","name":"Disk","enabled":true}]}""")))
        val rows = (c.fetchRoutines() as DeskResult.Ok).value
        assertEquals("r-1", rows[0].id)
        assertEquals(Triple("GET", "/api/desk/routines", null), t.sent.last())
        t.script.add(RawReply(202, JSONObject("""{"id":"r-1","started":true}""")))
        val started = (c.sendRoutineRun(c.prepareRoutineAction("r-1", "run"), "r-1", "") as DeskResult.Ok).value
        assertTrue(started.started)
        assertEquals("POST", t.sent.last().first)
        assertEquals("/api/desk/routines/r-1/run", t.sent.last().second)
        t.script.add(RawReply(200, JSONObject("""{"id":"other","started":true}""")))
        assertTrue(c.sendRoutineRun(c.prepareRoutineAction("r-1", "run"), "r-1", "") is DeskResult.Error)
        t.script.add(RawReply(404, JSONObject("""{"error":"not_found","detail":"no routine"}""")))
        val e = c.fetchRoutineRuns("r-9") as DeskResult.Error
        assertEquals(404, e.status); assertEquals("not_found", e.code)
    }
}

/** Test-only copy helper (DeskRoutineRequest is a plain class). */
private fun DeskRoutineRequest.copy2(command: String, prompt: String) =
    DeskRoutineRequest(name, schedule, timezone, command, prompt, enabled)
