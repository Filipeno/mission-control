package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONObject

/*
 * Stage10 extras through mc-pi: capture inbox, timeline+cost,
 * digest, verification-gate results (read-only from the phone;
 * running a gate is main/session only on the daemon).
 * Parsing is pure and unit-tested; unknown rows are dropped.
 */
class CaptureItem(val id: String, val ts: String, val source: String, val text: String, val status: String)
class TimelineEvent(val id: String, val ts: String, val kind: String, val title: String,
                    val costUsd: Double?, val sideEffect: Boolean)
class VerifyRow(val ts: String, val pass: Boolean, val exitCode: Int?, val argv: List<String>)
class ExtrasData(val captures: List<CaptureItem>, val events: List<TimelineEvent>,
                 val verifies: List<VerifyRow>, val knownCostUsd: Double, val unknownCostRows: Int)

object ExtrasParse {
    fun parse(o: JSONObject): ExtrasData {
        val caps = mutableListOf<CaptureItem>()
        o.optJSONArray("captures")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                val id = c.optString("id"); val status = c.optString("status")
                if (id.isBlank() || status !in setOf("inbox", "brainstorm", "done", "skipped")) continue
                caps += CaptureItem(id, c.optString("ts"), c.optString("source"),
                    c.optString("text"), status)
            }
        }
        val events = mutableListOf<TimelineEvent>()
        o.optJSONArray("events")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.optJSONObject(i) ?: continue
                if (e.optString("kind") !in setOf("capture", "verify", "chat", "helper", "digest", "firewall", "task")) continue
                events += TimelineEvent(e.optString("id"), e.optString("ts"), e.optString("kind"),
                    e.optString("title"),
                    if (e.has("cost_usd") && !e.isNull("cost_usd")) e.optDouble("cost_usd") else null,
                    e.optBoolean("side_effect"))
            }
        }
        val verifies = mutableListOf<VerifyRow>()
        o.optJSONArray("verifies")?.let { a ->
            for (i in 0 until a.length()) {
                val v = a.optJSONObject(i) ?: continue
                val argv = mutableListOf<String>()
                v.optJSONArray("argv")?.let { arr -> for (j in 0 until arr.length()) argv += arr.optString(j) }
                verifies += VerifyRow(v.optString("ts"), v.optBoolean("pass"),
                    if (v.has("exit_code") && !v.isNull("exit_code")) v.optInt("exit_code") else null, argv)
            }
        }
        return ExtrasData(caps, events, verifies, o.optDouble("known_cost_usd", 0.0),
            o.optInt("unknown_cost_rows", 0))
    }
}

object Extras {
    fun load(c: Context): ExtrasData = ExtrasParse.parse(Api.get(c, "/api/extras"))
    fun capture(c: Context, text: String, source: String = "phone"): JSONObject =
        Api.post(c, "/api/extras/capture", JSONObject().put("text", text).put("source", source))
    fun route(c: Context, id: String, to: String): JSONObject =
        Api.post(c, "/api/extras/route", JSONObject().put("id", id).put("to", to))
    fun digest(c: Context, kind: String): String =
        Api.get(c, "/api/extras/digest?kind=$kind").optJSONObject("digest")?.optString("text") ?: ""
}
