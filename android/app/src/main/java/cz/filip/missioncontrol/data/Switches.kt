package cz.filip.missioncontrol.data

import org.json.JSONArray
import org.json.JSONObject

/** Per-chat tool switches (GET /api/switches), shown in the Usage screen. Pure Kotlin + org.json, unit tested without a phone. */

class SwitchServer(val name: String, val blurb: String, val tools: Int, val permanent: Boolean, val leaseEnds: Double?)

class SwitchChat(val id: String, val title: String, val servers: List<SwitchServer>)

class SwitchChange(val at: Double, val who: String, val chat: String, val server: String, val action: String, val leaseMin: Int, val permanent: Boolean)

class SwitchesView(
    val known: Boolean, val live: Boolean, val pcOnline: Boolean,
    val chats: List<SwitchChat>, val log: List<SwitchChange>,
    /** "none" / "requested" / "done" / "failed" for the last Off request. */
    val changeState: String, val changeDetail: String,
)

object SwitchesLogic {
    private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    fun parse(j: JSONObject): SwitchesView {
        val change = j.optJSONObject("change")
        return SwitchesView(
            known = j.optBoolean("known"), live = j.optBoolean("live"), pcOnline = j.optBoolean("pc_online", true),
            chats = j.optJSONArray("chats").objs().map { c ->
                SwitchChat(c.optString("id"), c.optString("title").ifBlank { "Claude chat" }, c.optJSONArray("servers").objs().map {
                    SwitchServer(it.optString("name"), it.optString("blurb"), it.optInt("tools"), it.optBoolean("permanent", true),
                        if (it.has("lease_ends") && !it.isNull("lease_ends")) it.optDouble("lease_ends").takeIf { v -> !v.isNaN() } else null)
                })
            },
            log = j.optJSONArray("log").objs().map {
                SwitchChange(it.optDouble("at", 0.0), it.optString("who"), it.optString("chat"), it.optString("server"), it.optString("action"),
                    it.optInt("lease_min"), it.optBoolean("permanent"))
            },
            changeState = change?.optString("state", "none") ?: "none", changeDetail = change?.optString("detail") ?: "",
        )
    }

    /** "permanent", "ends in 1 h 05 min", "ending" (lease over, the daemon drops it soon). */
    fun lease(s: SwitchServer, nowEpoch: Double): String {
        if (s.permanent || s.leaseEnds == null) return "permanent"
        val left = UsageLogic.countdown(s.leaseEnds, nowEpoch)
        return if (left == "now") "ending" else "ends in $left"
    }

    /** One log line: "web on for 30 min (chat)", "web off (phone)", "docs expired". */
    fun describe(c: SwitchChange): String {
        val what = when (c.action) {
            "on" -> "on " + if (c.permanent) "permanently" else "for ${c.leaseMin} min"
            "off" -> "off"
            "expire" -> "lease ended"
            "revert" -> "reverted (chat ended)"
            "undo" -> "switched off"
            else -> c.action
        }
        val who = c.who.substringAfter(':').ifBlank { c.who }
        return "${c.server} $what" + if (who.isNotBlank() && c.action != "expire" && c.action != "revert") " ($who)" else ""
    }
}
