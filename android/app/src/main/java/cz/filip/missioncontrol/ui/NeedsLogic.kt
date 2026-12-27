package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.Need
import cz.filip.missioncontrol.data.NeedsSnapshot
import cz.filip.missioncontrol.data.QuestionNeed
import cz.filip.missioncontrol.data.UnknownNeed
import java.time.Instant

/** Pure decisions behind the Needs screen (no Android), so they are unit-tested on the JVM. */
object NeedsLogic {
    /** One chat's requests, oldest first. [key] is stable across refreshes. */
    class Group(val key: String, val title: String, val items: List<Need>)

    /** Headings for rows that belong to no chat (same words as the web). */
    private val kindLabels = mapOf(
        "question" to "Questions", "approval" to "Approvals", "note_needs_filip" to "Notes need you",
        "chat_escalate" to "Escalate to Opus", "chat_blocked" to "Blocked chats", "chat_stale" to "Stale chats",
        "job_failed" to "Failed jobs", "note_failed" to "Failed notes",
    )
    fun kindLabel(kind: String): String = kindLabels[kind] ?: kind.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** One card is one thing: "Approval", as on a card that can still be answered. */
    fun cardLabel(kind: String): String = when (kind) { "approval" -> "Approval"; "question" -> "Question"; "job_failed" -> "Failed job"; "note_failed" -> "Failed note"; else -> kindLabel(kind) }

    /**
     * A chat whose process is gone. A silent but still working one ("chat_stale") is not:
     * a message would only queue behind its turn.
     */
    fun isStopped(n: Need): Boolean = n is UnknownNeed && n.kind == "chat_blocked" && n.state == "exited" && n.chatId.isNotBlank()

    fun cardLabel(n: Need): String = when {
        isStopped(n) -> "Stopped"
        n.kind == "chat_stale" -> "No activity"
        else -> cardLabel(n.kind)
    }

    const val STOPPED_TITLE = "This chat stopped"
    /** What "Start again" sends: any message resumes a stopped chat. */
    const val START_AGAIN_TEXT = "Continue where you stopped."

    /** Only cards the daemon marks: failed jobs and notes, never approvals or questions. */
    fun dismissible(n: Need): Boolean = n is UnknownNeed && n.dismissKey.isNotBlank()

    /** The helper questions to list: answered ones go at the next refresh (an older mc-pi still sends them). */
    fun openQuestions(d: org.json.JSONObject?): List<org.json.JSONObject> {
        val all = d?.optJSONArray("questions") ?: return emptyList()
        return (0 until all.length()).mapNotNull { all.optJSONObject(it) }.filter { it.optString("state") != "answered" }
    }

    /** When [key]'s helper is parked into the future: that time (epoch seconds), else null. */
    fun parkedUntil(parked: org.json.JSONObject, key: String, nowSec: Long = System.currentTimeMillis() / 1000): Double? =
        parked.optDouble(key, 0.0).takeIf { it > nowSec }

    /** The only rows that get buttons: decided per row, never by the group it sits in. */
    fun answerable(n: Need): Boolean = (n is ApprovalNeed || n is QuestionNeed) && !n.informational && n.decidable && !n.expired

    /** The Needs tab's card blocks, top first: the signed hub cards (admin commands), then chat requests. */
    enum class Block { HubApprovals, ChatRequests }
    val blocks = listOf(Block.HubApprovals, Block.ChatRequests)

    /** The gates that ask for something: what Needs lists and counts (a notice is not a second request). */
    fun actionableGates(live: org.json.JSONObject?): List<org.json.JSONObject> {
        val gates = live?.optJSONArray("gates") ?: return emptyList()
        return (0 until gates.length()).mapNotNull { gates.optJSONObject(it) }.filter(::gateHasButtons)
    }

    /** A gate marked informational is a notice only; its real card is in Needs. */
    fun gateHasButtons(g: org.json.JSONObject): Boolean = g.opt("informational") != true

    private fun createdMs(n: Need): Long? = runCatching { Instant.parse(n.createdAt).toEpochMilli() }.getOrNull()

    /** Failed jobs and notes older than a day: listed under one closed line, not as cards. */
    fun isOldFailure(n: Need, nowMs: Long = System.currentTimeMillis()): Boolean =
        (n.kind == "job_failed" || n.kind == "note_failed") && (createdMs(n)?.let { nowMs - it > 24 * 3600_000L } ?: false)

    /**
     * Needs grouped by chat (Filip's pick R6k A, same rule as the web): oldest request first inside a chat, the chat that
     * waits longest on top; rows without a time go last. [wantedId] (a notification tap) brings its chat and its card to the top.
     */
    fun groups(items: List<Need>, wantedId: String = ""): List<Group> {
        fun wanted(n: Need) = wantedId.isNotBlank() && (n.id == wantedId || n.approvalId == wantedId)
        val order = compareBy<Need>({ !wanted(it) }, { createdMs(it) ?: Long.MAX_VALUE })
        return items.groupBy { n -> n.chatId.ifBlank { n.chatTitle }.ifBlank { "kind:${n.kind}" } }
            .map { (key, l) -> Group(key, l.firstNotNullOfOrNull { n -> n.chatTitle.takeIf { it.isNotBlank() } } ?: kindLabel(l[0].kind), l.sortedWith(order)) }
            .sortedWith(compareBy(order) { it.items[0] })
    }

    /** "3 waiting · oldest 48 min ago" under a chat's name. */
    fun groupSub(g: Group, nowSec: Long = System.currentTimeMillis() / 1000): String {
        val oldest = g.items.filter { createdMs(it) != null }.minByOrNull { createdMs(it)!! }?.let { relTime(it.createdAt, nowSec) }.orEmpty()
        return "${g.items.size} waiting" + if (oldest.isNotEmpty()) " · oldest $oldest" else ""
    }

    /** What a request does in readable words (the command, the file), never raw JSON; the raw input is behind Details. */
    fun inputSummary(input: String): String {
        val raw = input.replace(Regex("""\s*\[mc-desk:[^\]]*]\s*$"""), "").trim()
        val o = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return raw
        return listOf("command", "file_path", "path", "pattern", "description", "url")
            .firstNotNullOfOrNull { k -> (o.opt(k) as? String)?.trim()?.takeIf { it.isNotEmpty() } } ?: ""
    }

    /** What a short row may offer: [allow] without opening the card, and whether to say there is [more] in the input. */
    class RowOffer(val allow: Boolean, val more: Boolean)

    /**
     * A row shows one field of the request. Allow sits on it for plain text, for a command or a file path (with a
     * "more" hint when the input has other fields), or when that one field is the whole input; else it must be read.
     */
    fun rowOffer(input: String): RowOffer {
        val raw = input.replace(Regex("""\s*\[mc-desk:[^\]]*]\s*$"""), "").trim()
        val summary = inputSummary(input)
        if (summary.isEmpty() || "truncated: full input not shown" in input) return RowOffer(false, true)
        val o = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return RowOffer(true, false)
        val one = o.length() == 1
        val named = listOf("command", "file_path").any { (o.opt(it) as? String)?.trim()?.isNotEmpty() == true }
        return RowOffer(one || named, !one)
    }

    /** "mc-desk offline, last seen 4 min" / relay problem / null when all is well. */
    fun banner(s: NeedsSnapshot?): String? {
        if (s == null) return null
        if (s.relayAuthProblem) return "mc-pi cannot sign in to mc-desk (relay_auth). Answers are kept and retried."
        if (!s.mcOnline || s.error == "mc_offline") {
            val a = s.ageS
            return if (a == null) "mc-desk offline" else "mc-desk offline, last seen ${ageMinutes(a)}"
        }
        return null
    }

    fun ageMinutes(ageS: Int): String = if (ageS < 60) "under 1 min" else if (ageS < 3600) "${ageS / 60} min" else "${ageS / 3600} h"

    /** Desk part of the Needs badge: badge_total when the daemon sends it, else total (never below the list shown),
     *  less the older failures folded away under one line (the PC page's badge leaves them out too). */
    fun total(s: NeedsSnapshot?): Int =
        s?.let { maxOf(0, (it.badgeTotal ?: maxOf(it.total, it.items.size)) - it.items.count { n -> isOldFailure(n) }) } ?: 0

    fun relTime(created: String?, nowSec: Long = System.currentTimeMillis() / 1000): String {
        if (created.isNullOrBlank()) return ""
        val t = runCatching { Instant.parse(created).epochSecond }.getOrNull() ?: created.toDoubleOrNull()?.toLong() ?: return ""
        val d = nowSec - t
        return when { d < 60 -> "just now"; d < 3600 -> "${d / 60} min ago"; d < 86400 -> "${d / 3600} h ago"; else -> "${d / 86400} d ago" }
    }

    /** Send is enabled once every question has a pick or an Other text. */
    fun questionReady(q: QuestionNeed, picked: Map<String, Set<String>>, other: Map<String, String>): Boolean =
        q.questions.isNotEmpty() && q.questions.all { (picked[it.question]?.isNotEmpty() == true) || other[it.question]?.isNotBlank() == true }

    /** Choice for [Question]: single select replaces, multi select toggles. */
    fun toggle(cur: Set<String>, label: String, multi: Boolean): Set<String> =
        if (!multi) setOf(label) else if (label in cur) cur - label else cur + label

    fun answersFor(q: QuestionNeed, picked: Map<String, Set<String>>): Map<String, List<String>> =
        q.questions.associate { it.question to (picked[it.question] ?: emptySet()).toList() }.filterValues { it.isNotEmpty() }

    fun otherFor(q: QuestionNeed, other: Map<String, String>): Map<String, String> =
        q.questions.associate { it.question to (other[it.question]?.trim() ?: "") }.filterValues { it.isNotEmpty() }
}
