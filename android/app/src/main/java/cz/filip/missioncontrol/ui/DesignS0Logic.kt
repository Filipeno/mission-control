package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskChatSummary
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure logic for the design-S0 round (D01/D02/D03/D09), kept out of the composables so unit
 * tests can pin it: per-card pending (one card's tap never blocks another card or the
 * composer), the decided-card registry key, queue collapse under the keyboard, and the
 * saveable encodings for question picks / the open desk-chat summary.
 */

/** Which side of an [ApprovalFooter] a pending tap belongs to (spinner + verb go there). */
enum class PendingSide { Deny, Allow, Always, Secondary }

/** One in-flight tap on one card: the verb shown in the button ("Allowing…") and its side. */
data class CardPending(val verb: String, val side: PendingSide)

/**
 * Start a pending tap for [key]. Returns the new map, or null when [key] is already pending
 * (the synchronous double-tap guard: a second tap before recomposition sends nothing).
 * Other keys are untouched, so answering one gate never blocks another gate or the composer.
 */
fun beginPending(map: Map<String, CardPending>, key: String, pending: CardPending): Map<String, CardPending>? =
    if (key in map) null else map + (key to pending)

/** End the pending tap for [key]; other cards' pending state is untouched. */
fun endPending(map: Map<String, CardPending>, key: String): Map<String, CardPending> = map - key

/** Registry key for one decidable thing, shared by every copy of its card (D01). */
fun decidedKey(kind: String, id: String): String = "$kind:$id"

/**
 * Queue panel collapse (D02): under the keyboard it collapses to "Queued · N" unless Filip
 * expanded it while the keyboard is open; without the keyboard only his manual collapse counts.
 */
fun queueCollapsed(imeOpen: Boolean, userExpandedIme: Boolean, manualCollapsed: Boolean): Boolean =
    if (imeOpen) !userExpandedIme else manualCollapsed

/** A phone on its side or half of a split screen: too low for header, panel, composer and keyboard at once. */
fun shortWindow(windowDp: Int): Boolean = windowDp < 480

/** "claude-sonnet-5-6" -> "sonnet-5-6": the part that says which model stays readable in a narrow row. */
fun shortModel(model: String): String = model.removePrefix("claude-")

/** Keeps "D:\\" together: without the invisible joiner a line may end after "D:". For text that is only shown, never copied. */
fun wholeDrive(text: String): String = text.replace(DRIVE, "$1:\u2060\\\\")
private val DRIVE = Regex("""\b([A-Za-z]):\\""")

/**
 * Height cap (dp) for the panel above the composer (D02): with the keyboard open the slash
 * menu / expanded queue stay short so the transcript keeps at least ~120dp on a 360x740 phone
 * (header ~70 + panel cap + composer ~66 + keyboard ~300 leaves the rest to the transcript).
 */
fun panelMaxDp(imeOpen: Boolean, slash: Boolean, windowDp: Int = 740): Int = when {
    shortWindow(windowDp) -> if (imeOpen) 64 else 110
    slash && imeOpen -> 132
    slash -> 232
    imeOpen -> 160
    else -> 264
}

/** Question picks as saveable text (rotation / process death, D03). */
fun encodePicks(picked: Map<String, Set<String>>): String {
    val o = JSONObject()
    picked.forEach { (q, labels) -> o.put(q, JSONArray(labels.toList())) }
    return o.toString()
}

fun decodePicks(raw: String): Map<String, Set<String>> = runCatching {
    val o = JSONObject(raw)
    o.keys().asSequence().associateWith { q ->
        val a = o.optJSONArray(q) ?: JSONArray()
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet()
    }
}.getOrDefault(emptyMap())

/** "Other…" texts as saveable text (D03). */
fun encodeOther(other: Map<String, String>): String {
    val o = JSONObject()
    other.forEach { (q, text) -> o.put(q, text) }
    return o.toString()
}

fun decodeOther(raw: String): Map<String, String> = runCatching {
    val o = JSONObject(raw)
    o.keys().asSequence().associateWith { o.optString(it) }
}.getOrDefault(emptyMap())

/** The open mc-desk chat summary as saveable text, so rotation keeps the header/AUTO state (D03). */
fun encodeDeskSummary(d: DeskChatSummary?): String {
    if (d == null) return ""
    return JSONObject()
        .put("id", d.id).put("engine", d.engine).put("model", d.model).put("effort", d.effort)
        .put("folder", d.folder).put("title", d.title).put("state", d.state).put("auto", d.auto)
        .put("lastActivity", d.lastActivity)
        .put("contextPct", d.contextPct ?: JSONObject.NULL)
        .put("agent", d.agent)
        .put("queueCount", d.queueCount ?: JSONObject.NULL)
        .put("pinned", d.pinned).put("archived", d.archived)
        .put("host", d.host)
        .toString()
}

fun decodeDeskSummary(raw: String): DeskChatSummary? {
    if (raw.isBlank()) return null
    return runCatching {
        val o = JSONObject(raw)
        DeskChatSummary(
            id = o.optString("id"), engine = o.optString("engine"), model = o.optString("model"),
            effort = o.optString("effort"), folder = o.optString("folder"), title = o.optString("title"),
            state = o.optString("state"), auto = o.optBoolean("auto"),
            lastActivity = o.optString("lastActivity"),
            contextPct = if (o.isNull("contextPct")) null else o.optInt("contextPct"),
            agent = o.optString("agent"),
            queueCount = if (o.isNull("queueCount")) null else o.optInt("queueCount"),
            // Absent in an older cache: false, like the wire parse.
            pinned = o.opt("pinned") as? Boolean == true,
            archived = o.opt("archived") as? Boolean == true,
            host = o.optString("host"),
        ).takeIf { it.id.isNotBlank() }
    }.getOrNull()
}

/** The cached chat list as saveable text (cap 100, the parse cap). */
fun encodeDeskChats(list: List<DeskChatSummary>): String {
    val a = org.json.JSONArray()
    list.take(100).forEach { a.put(JSONObject(encodeDeskSummary(it))) }
    return a.toString()
}

fun decodeDeskChats(raw: String): List<DeskChatSummary>? {
    if (raw.isBlank()) return null
    return runCatching {
        val a = org.json.JSONArray(raw)
        (0 until a.length()).mapNotNull { decodeDeskSummary(a.optJSONObject(it)?.toString() ?: "") }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

/** B Cockpit stats: Claude week % from /api/claude usage windows; null = unknown (show —, never invent). */
fun weekPct(usage: JSONObject?): Int? {
    val wins = usage?.optJSONObject("claude")?.optJSONArray("windows") ?: return null
    var fallback: Int? = null
    for (i in 0 until wins.length()) {
        val w = wins.optJSONObject(i) ?: continue
        if (w.optLong("seconds") != 604800L) continue
        val pct = (w.opt("used_pct") as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: continue
        val v = kotlin.math.round(pct).toInt().coerceIn(0, 100)
        val name = w.optString("name").lowercase()
        if (name.isBlank() || name == "all" || name == "claude") return v
        if (fallback == null) fallback = v
    }
    return fallback
}

/** Working desk chats for the stats strip (same state set as the session header chip). */
fun workingCount(states: List<String>): Int =
    states.count { it.lowercase() in setOf("working", "running", "busy") }
