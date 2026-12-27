package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONObject

/*
 * Stage12 Ideas + Stage18 hardening through mc-pi (tier 0).
 * Parsing is pure/tolerant and whitelisted: transcript/canonical/
 * state-dir fields a daemon might send are never read here.
 * Git commit/push and routing edits are not relayed to the phone.
 */
class IdeaRow(val id: String, val kind: String, val state: String,
              val title: String, val url: String, val toolStatus: String,
              val toolReason: String, val routeTarget: String)
class IdeasData(val ideas: List<IdeaRow>, val total: Int, val needsTool: Int)
class LedgerRow(val provider: String, val entries: Int, val totalTokens: Int,
                val costKnown: Double?, val costComplete: Boolean)
class InboxRow(val id: String, val title: String, val result: String, val acked: Boolean)
class DoctorCheckRow(val name: String, val status: String, val detail: String)
class SubagentRow(val label: String, val kind: String, val status: String,
                  val note: String, val orphan: Boolean, val depth: Int)
class MemoryRow(val title: String, val scope: String, val project: String,
                val body: String, val pinned: Boolean)
class Stage18Data(val ledger: List<LedgerRow>, val inbox: List<InboxRow>,
                  val checks: List<DoctorCheckRow>, val doctorOk: Boolean,
                  val ramMb: Int, val needsCount: Int,
                  val subagents: List<SubagentRow> = emptyList(),
                  val subRunning: Int = 0, val subDone: Int = 0,
                  val subFailed: Int = 0, val subStale: Int = 0,
                  val memory: List<MemoryRow> = emptyList(),
                  val memoryTotal: Int = 0, val memoryPinned: Int = 0)

object Stage12184Parse {
    fun ideas(o: JSONObject): IdeasData {
        val out = mutableListOf<IdeaRow>()
        o.optJSONArray("ideas")?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                val r = a.optJSONObject(i) ?: continue
                if (r.optString("id").isBlank()) continue
                out += IdeaRow(r.optString("id"), r.optString("kind"),
                    r.optString("state"),
                    r.optString("title").ifBlank { r.optString("text") }.take(300),
                    r.optString("url").take(512), r.optString("tool_status"),
                    r.optString("tool_reason").take(300),
                    r.optString("route_target").take(300))
            }
        }
        val s = o.optJSONObject("stats") ?: JSONObject()
        return IdeasData(out, s.optInt("total"), s.optInt("needs_tool"))
    }

    fun stage18(o: JSONObject): Stage18Data {
        val ledger = mutableListOf<LedgerRow>()
        o.optJSONArray("ledger_summary")?.let { a ->
            for (i in 0 until minOf(a.length(), 30)) {
                val r = a.optJSONObject(i) ?: continue
                ledger += LedgerRow(r.optString("provider"), r.optInt("entries"),
                    r.optInt("total_tokens"),
                    if (r.isNull("cost_known_total")) null else r.optDouble("cost_known_total"),
                    r.optBoolean("cost_complete"))
            }
        }
        val inbox = mutableListOf<InboxRow>()
        o.optJSONArray("inbox")?.let { a ->
            for (i in 0 until minOf(a.length(), 50)) {
                val r = a.optJSONObject(i) ?: continue
                if (r.optString("id").isBlank()) continue
                inbox += InboxRow(r.optString("id"), r.optString("title").take(300),
                    r.optString("result").take(1000), r.optBoolean("acked"))
            }
        }
        val doc = o.optJSONObject("doctor") ?: JSONObject()
        val checks = mutableListOf<DoctorCheckRow>()
        doc.optJSONArray("checks")?.let { a ->
            for (i in 0 until minOf(a.length(), 30)) {
                val r = a.optJSONObject(i) ?: continue
                checks += DoctorCheckRow(r.optString("name"), r.optString("status"),
                    r.optString("detail").take(300))
            }
        }
        val subs = mutableListOf<SubagentRow>()
        val subObj = o.optJSONObject("subagents") ?: JSONObject()
        fun walk(a: org.json.JSONArray?, depth: Int) {
            if (a == null || depth > 8) return
            for (i in 0 until a.length()) {
                if (subs.size >= 50) return
                val r = a.optJSONObject(i) ?: continue
                subs += SubagentRow(
                    r.optString("label").ifBlank { r.optString("kind") }.take(200),
                    r.optString("kind"), r.optString("status", "unknown"),
                    r.optString("note").take(200), r.optBoolean("orphan"), depth)
                walk(r.optJSONArray("children"), depth + 1)
            }
        }
        walk(subObj.optJSONArray("tree"), 0)
        val sc = subObj.optJSONObject("counts") ?: JSONObject()
        val mem = mutableListOf<MemoryRow>()
        val memObj = o.optJSONObject("memory") ?: JSONObject()
        memObj.optJSONArray("entries")?.let { a ->
            for (i in 0 until minOf(a.length(), 50)) {
                val r = a.optJSONObject(i) ?: continue
                mem += MemoryRow(r.optString("title").take(200),
                    r.optString("scope"), r.optString("project").take(100),
                    r.optString("body").take(300), r.optBoolean("pinned"))
            }
        }
        val ms = memObj.optJSONObject("stats") ?: JSONObject()
        return Stage18Data(ledger, inbox, checks, doc.optBoolean("ok"),
            doc.optInt("runtime_ram_mb"), o.optInt("needs_count"),
            subs, sc.optInt("running"), sc.optInt("done"),
            sc.optInt("failed"), sc.optInt("stale_running"),
            mem, ms.optInt("total", mem.size), ms.optInt("pinned"))
    }
}

object Stage12184 {
    /** A shared text or link for the Ideas inbox; mc-desk picks the link out of the text. */
    fun shareBody(text: String): JSONObject = JSONObject().put("text", text.trim()).put("source", "share")
    fun addShared(c: Context, text: String): JSONObject = Api.relayPost(c, "/api/ideas/add", shareBody(text))
    fun ideas(c: Context): IdeasData =
        Stage12184Parse.ideas(Api.get(c, "/api/ideas"))
    fun add(c: Context, url: String): JSONObject =
        Api.relayPost(c, "/api/ideas/add", JSONObject().put("url", url).put("source", "share"))
    fun keep(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/ideas/keep", JSONObject().put("id", id))
    fun skip(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/ideas/skip", JSONObject().put("id", id))
    fun needsFilip(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/ideas/needs-filip", JSONObject().put("id", id))
    fun process(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/ideas/process", JSONObject().put("id", id))
    fun route(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/ideas/route", JSONObject().put("id", id)
            .put("target_kind", "brainstorm").put("target", "brainstorm"))
    fun stage18(c: Context): Stage18Data =
        Stage12184Parse.stage18(Api.get(c, "/api/stage18"))
    fun ack(c: Context, id: String): JSONObject =
        Api.post(c, "/api/stage18/inbox/ack", JSONObject().put("id", id))
    fun reask(c: Context, id: String): JSONObject =
        Api.post(c, "/api/stage18/inbox/reask", JSONObject().put("id", id))
    fun testPing(c: Context, task: String): String =
        Api.post(c, "/api/stage18/test-ping", JSONObject().put("task", task))
            .optJSONObject("ping")?.optString("status")?.ifBlank { "unconfigured" }
            ?: "unconfigured"
}
