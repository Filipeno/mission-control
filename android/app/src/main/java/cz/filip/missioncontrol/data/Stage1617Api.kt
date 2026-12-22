package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONObject

/*
 * Stage16 agent browser + Stage17 habit miner through mc-pi
 * (tier 0). Parsing is pure/tolerant and whitelisted: password or
 * draft/path fields a daemon might send are never read here.
 * Login returns only logged_in|failed|needs_fingerprint.
 * First-fill approve is the really-important class: the UI signs
 * "browser-approve|site|ts" with the fingerprint key and mc-pi
 * checks it (S4).
 */
class BrowserTab(val id: String, val title: String, val url: String, val filled: Boolean)
class FillLogRow(val site: String, val result: String, val at: String)
class BrowserData(val running: Boolean, val chromeFound: Boolean, val vaultReady: Boolean,
                  val takeover: Boolean, val tabs: List<BrowserTab>,
                  val trusted: List<String>, val pending: List<String>,
                  val log: List<FillLogRow>, val note: String)
class HabitCandidate(val id: String, val kind: String, val become: String,
                     val steps: List<String>, val count: Int, val status: String,
                     val uses: Int, val tokensSaved: Int, val toolCallsSaved: Int,
                     val estWeekly: Int)
class HabitsData(val candidates: List<HabitCandidate>, val built: Int,
                 val tokensSaved: Int, val toolCallsSaved: Int, val report: String)

object Stage1617Parse {
    private fun strings(o: JSONObject, key: String): List<String> {
        val out = mutableListOf<String>()
        o.optJSONArray(key)?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                a.optString(i).takeIf { it.isNotBlank() }?.let { out += it.take(300) }
            }
        }
        return out
    }

    fun browser(o: JSONObject): BrowserData {
        val b = o.optJSONObject("browser") ?: o
        val tabs = mutableListOf<BrowserTab>()
        b.optJSONArray("tabs")?.let { a ->
            for (i in 0 until minOf(a.length(), 50)) {
                val t = a.optJSONObject(i) ?: continue
                if (t.optString("id").isBlank()) continue
                tabs += BrowserTab(t.optString("id"), t.optString("title").take(300),
                    t.optString("url").take(512), t.optBoolean("filled"))
            }
        }
        val log = mutableListOf<FillLogRow>()
        b.optJSONArray("fill_log")?.let { a ->
            for (i in 0 until minOf(a.length(), 50)) {
                val l = a.optJSONObject(i) ?: continue
                log += FillLogRow(l.optString("site"), l.optString("result"),
                    l.optString("at"))
            }
        }
        return BrowserData(b.optBoolean("running"), b.optBoolean("chrome_found"),
            b.optBoolean("vault_ready"), b.optBoolean("takeover"), tabs,
            strings(b, "trusted_sites"), strings(b, "pending_fingerprint"),
            log, b.optString("note").take(500))
    }

    fun habits(o: JSONObject): HabitsData {
        val out = mutableListOf<HabitCandidate>()
        o.optJSONArray("candidates")?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                val c = a.optJSONObject(i) ?: continue
                if (c.optString("id").isBlank()) continue
                out += HabitCandidate(c.optString("id"), c.optString("kind"),
                    c.optString("become"), strings(c, "steps"), c.optInt("count"),
                    c.optString("status").ifBlank { "candidate" }, c.optInt("uses"),
                    c.optInt("tokens_saved"), c.optInt("tool_calls_saved"),
                    c.optInt("est_weekly_tokens_saved"))
            }
        }
        val r = o.optJSONObject("report") ?: JSONObject()
        return HabitsData(out, r.optInt("built"), r.optInt("tokens_saved"),
            r.optInt("tool_calls_saved"),
            r.optString("report").ifBlank { r.optString("text") }.take(8000))
    }
}

object Stage1617 {
    fun browser(c: Context): BrowserData =
        Stage1617Parse.browser(Api.get(c, "/api/agentbrowser"))
    fun start(c: Context, url: String): BrowserData =
        Stage1617Parse.browser(Api.post(c, "/api/agentbrowser/start",
            JSONObject().put("url", url)))
    fun login(c: Context, site: String): String =
        Api.post(c, "/api/agentbrowser/login", JSONObject().put("site", site))
            .optString("status").ifBlank { "failed" }
    /** [sig] is the fingerprint key's signature of TapSign.browserMessage(site, ts). */
    fun approve(c: Context, site: String, ts: Long, sig: String): JSONObject =
        Api.post(c, "/api/agentbrowser/approve", JSONObject()
            .put("site", site).put("ts", ts).put("sig", sig))
    fun revoke(c: Context, site: String): JSONObject =
        Api.post(c, "/api/agentbrowser/revoke", JSONObject().put("site", site))
    fun takeover(c: Context, on: Boolean): BrowserData =
        Stage1617Parse.browser(Api.post(c, "/api/agentbrowser/takeover",
            JSONObject().put("on", on)))
    fun habits(c: Context): HabitsData =
        Stage1617Parse.habits(Api.get(c, "/api/habits"))
    fun build(c: Context, id: String): JSONObject =
        Api.post(c, "/api/habits/build", JSONObject().put("id", id))
    fun dismiss(c: Context, id: String): JSONObject =
        Api.post(c, "/api/habits/dismiss", JSONObject().put("id", id))
    fun use(c: Context, id: String): JSONObject =
        Api.post(c, "/api/habits/use", JSONObject().put("id", id))
}
