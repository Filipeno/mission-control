package cz.filip.missioncontrol.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** mc-desk's work queue through mc-pi (/api/desk/work): parsing and the request bodies. */
class WorkAccount(val id: String, val own: Int, val cap: Int, val fiveHourPct: Int?)

class WorkItem(
    val id: String, val title: String, val goal: String, val folder: String, val claims: List<String>,
    val state: String, val reason: String, val account: String, val chatId: String,
) {
    val finished get() = state == "done" || state == "cancelled"
}

class Work(val available: Boolean, val paused: Boolean, val accounts: List<WorkAccount>, val items: List<WorkItem>)

object WorkApi {
    private fun JSONObject.text(k: String) = opt(k) as? String ?: ""
    private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** Null when the answer is not a queue: nothing is made up from a half answer. */
    fun parse(j: JSONObject): Work? {
        val available = j.opt("available") as? Boolean ?: return null
        val paused = j.opt("paused") as? Boolean ?: return null
        return Work(available, paused,
            j.optJSONArray("accounts").objects().map {
                WorkAccount(it.text("id"), it.optInt("own"), it.optInt("cap"), (it.opt("five_hour_pct") as? Number)?.toInt())
            }.filter { it.id.isNotBlank() },
            j.optJSONArray("items").objects().map { i ->
                val claims = i.optJSONArray("claims")
                WorkItem(i.text("id"), i.text("title"), i.text("goal"), i.text("folder"),
                    if (claims == null) emptyList() else (0 until claims.length()).mapNotNull { claims.opt(it) as? String },
                    i.text("state"), i.text("reason"), i.text("account"), i.text("chat_id"))
            }.filter { it.id.isNotBlank() })
    }

    fun stateWord(state: String): String = when (state) {
        "queued" -> "Queued"; "running" -> "Working"; "limited" -> "Waits"; "filip" -> "Needs you"
        "stuck" -> "Stopped"; "done" -> "Done"; "failed" -> "Failed"; "cancelled" -> "Cancelled"; else -> state
    }

    /** Tier 0 (no fingerprint): a mutation id and a time, so a retried tap is applied once. */
    private fun stamped(b: JSONObject, mutationId: String, ts: Long) = b.put("mutation_id", mutationId).put("ts", ts).put("sig", "")

    fun switchBody(on: Boolean, mutationId: String = UUID.randomUUID().toString(), ts: Long = System.currentTimeMillis() / 1000): JSONObject =
        stamped(JSONObject().put("on", on), mutationId, ts)

    fun addBody(title: String, goal: String, folder: String, account: String,
                mutationId: String = UUID.randomUUID().toString(), ts: Long = System.currentTimeMillis() / 1000): JSONObject {
        val b = JSONObject().put("title", title.trim()).put("goal", goal.trim()).put("folder", folder.trim())
        if (account.isNotBlank()) b.put("account", account)
        return stamped(b, mutationId, ts)
    }

    /** What a refused add or switch says to Filip. */
    fun problem(status: Int, j: JSONObject): String =
        listOf(j.text("detail"), j.text("error")).firstOrNull { it.isNotBlank() } ?: "mc-pi answered $status"
}
