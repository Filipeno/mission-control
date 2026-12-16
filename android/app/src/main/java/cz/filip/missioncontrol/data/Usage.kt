package cz.filip.missioncontrol.data

import org.json.JSONArray
import org.json.JSONObject

/** Parsing and small rules of the Usage view (GET /api/usage). Pure Kotlin + org.json, so it is unit tested without a phone. */

class UsageLimits(val fivePct: Double?, val sevenPct: Double?, val fiveResets: Double?, val sevenResets: Double?)

class UsageChat(
    val id: String, val title: String, val model: String, val ctxPct: Double?, val turns: Int, val opus: Boolean,
    val flags: List<String>, val suggest: String, val canMessage: Boolean, val opusAllowed: Boolean,
)

class UsageSettings(val autoHandoff: Boolean, val ctxWarnPct: Int, val opusBlock: Boolean, val limit5h: Int, val limit7d: Int)

class UsageConnector(val name: String, val tools: Int, val group: String, val blurb: String, val on: Boolean, val heavy: Boolean)

class UsageEvent(val at: Double, val session: String, val kind: String, val text: String)

class UsageView(
    val exists: Boolean, val live: Boolean, val pcOnline: Boolean, val hasKey: Boolean, val detail: String,
    val limits: UsageLimits?, val chats: List<UsageChat>, val settings: UsageSettings,
    val connectors: List<UsageConnector>, val events: List<UsageEvent>, val handoffsToday: Int, val blockedToday: Int,
    /** "none" / "requested" / "done" / "failed" for the last settings change. */
    val changeState: String, val changeDetail: String,
)

private fun JSONObject.dbl(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null
private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
private fun JSONArray?.strs(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }

object UsageLogic {
    /** Context bar colour band: under 30 green, 30 through 40 amber (both ends), over 40 red. */
    enum class Band { Good, Warn, Bad }

    fun ctxBand(pct: Double?): Band = when {
        pct == null -> Band.Good
        pct < 30.0 -> Band.Good
        pct <= 40.0 -> Band.Warn
        else -> Band.Bad
    }

    /** A limit gauge: red from the warn threshold, amber from 20 points below it, else green. */
    fun gaugeBand(pct: Double?, warn: Int): Band = when {
        pct == null -> Band.Good
        pct >= warn -> Band.Bad
        pct >= warn - 20 -> Band.Warn
        else -> Band.Good
    }

    fun parse(j: JSONObject): UsageView {
        val lim = j.optJSONObject("limits")
        val st = j.optJSONObject("settings")
        val conns = j.optJSONObject("connectors")
        val saved = j.optJSONObject("saved_today")
        val change = j.optJSONObject("change")
        return UsageView(
            exists = j.optBoolean("exists"), live = j.optBoolean("live"), pcOnline = j.optBoolean("pc_online", true),
            hasKey = j.optBoolean("has_key"), detail = j.optString("detail"),
            limits = lim?.let { UsageLimits(it.dbl("five_hour_pct"), it.dbl("seven_day_pct"), it.dbl("five_hour_resets"), it.dbl("seven_day_resets")) },
            chats = j.optJSONArray("sessions").objs().map {
                UsageChat(it.optString("id"), it.optString("title").ifBlank { "Claude chat" }, it.optString("model"), it.dbl("context_pct"),
                    it.optInt("turns"), it.optBoolean("opus") || isOpus(it.optString("model")), it.optJSONArray("flags").strs(),
                    it.optString("suggest", "none"), it.optBoolean("can_message"), it.optBoolean("opus_allowed"))
            },
            settings = UsageSettings(st?.optBoolean("auto_handoff") ?: false, st?.optInt("ctx_warn_pct", 40) ?: 40, st?.optBoolean("opus_block") ?: false,
                st?.optInt("limit_warn_5h", 70) ?: 70, st?.optInt("limit_warn_7d", 80) ?: 80),
            connectors = conns?.optJSONArray("catalog").objs().map {
                UsageConnector(it.optString("name"), it.optInt("tools"), it.optString("group"), it.optString("blurb"), it.optBoolean("on"), it.optBoolean("heavy"))
            },
            events = j.optJSONArray("events").objs().map { UsageEvent(it.optDouble("at", 0.0), it.optString("session"), it.optString("kind"), it.optString("text")) },
            handoffsToday = saved?.optInt("handoffs") ?: 0, blockedToday = saved?.optInt("blocked") ?: 0,
            changeState = change?.optString("state", "none") ?: "none", changeDetail = change?.optString("detail") ?: "",
        )
    }

    fun isOpus(model: String) = model.contains("opus", ignoreCase = true)

    /** "claude-opus-4-7" -> "Opus 4.7", "claude-sonnet-5-5" -> "Sonnet 5.5", anything else as it is (shortened). */
    fun modelLabel(model: String): String {
        val m = Regex("(opus|sonnet|haiku|fable)[-_ ]?(\\d+)?[-_.]?(\\d+)?", RegexOption.IGNORE_CASE).find(model) ?: return model.take(14).ifBlank { "model ?" }
        val name = m.groupValues[1].replaceFirstChar { it.uppercase() }
        val ver = listOf(m.groupValues[2], m.groupValues[3]).filter { it.isNotEmpty() }.joinToString(".")
        return if (ver.isEmpty()) name else "$name $ver"
    }

    /** "1 h 05 min", "3 d 4 h", "12 min", "now" (also for a time in the past). */
    fun countdown(resetsEpoch: Double?, nowEpoch: Double): String {
        if (resetsEpoch == null) return "reset time unknown"
        val s = (resetsEpoch - nowEpoch).toLong()
        return when {
            s <= 0 -> "now"
            s < 3600 -> "${maxOf(1, s / 60)} min"
            s < 86400 -> "${s / 3600} h ${"%02d".format((s % 3600) / 60)} min"
            else -> "${s / 86400} d ${(s % 86400) / 3600} h"
        }
    }

    /** Which chats can switch to Sonnet: any chat not already on a Sonnet / Haiku model. */
    fun canSwitch(c: UsageChat) = !c.model.contains("sonnet", true) && !c.model.contains("haiku", true)

    /** The signed string of a chat action; mc-pi checks the same one ("usage|<action>|<chat>|<connector>"). */
    fun signedString(action: String, session: String, connector: String = "") = "usage|$action|$session|$connector"
}
