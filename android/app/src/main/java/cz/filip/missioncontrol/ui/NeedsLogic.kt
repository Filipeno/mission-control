package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.ApprovalNeed
import cz.filip.missioncontrol.data.Need
import cz.filip.missioncontrol.data.NeedsSnapshot
import cz.filip.missioncontrol.data.QuestionNeed
import java.time.Instant

/** Pure decisions behind the Needs screen (no Android), so they are unit-tested on the JVM. */
object NeedsLogic {
    class Group(val kind: String, val label: String, val items: List<Need>)

    const val KIND_APPROVAL = "approval"
    const val KIND_QUESTION = "question"
    const val KIND_INFO = "info"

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

    /**
     * Approvals, then questions, then rows this phone cannot answer (informational / unknown kind). Newest first inside a group;
     * [wantedId] (a notification tap) goes to the top of its group.
     */
    fun groups(items: List<Need>, wantedId: String = ""): List<Group> {
        fun order(l: List<Need>) = l.sortedByDescending { it.createdAt }.let { s ->
            val w = s.firstOrNull { wantedId.isNotBlank() && (it.id == wantedId || it.approvalId == wantedId) }
            if (w == null) s else listOf(w) + s.filter { it !== w }
        }
        val approvals = items.filter { it is ApprovalNeed && !it.informational && it.decidable && !it.expired }
        val questions = items.filter { it is QuestionNeed && !it.informational && it.decidable && !it.expired }
        val info = items.filter { it !in approvals && it !in questions }
        return listOf(
            Group(KIND_APPROVAL, "Approvals", order(approvals)),
            Group(KIND_QUESTION, "Questions", order(questions)),
            Group(KIND_INFO, "Answer on the PC", order(info)),
        ).filter { it.items.isNotEmpty() }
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

    /** Desk part of the Needs badge: badge_total when the daemon sends it, else total (never below the list shown). */
    fun total(s: NeedsSnapshot?): Int = s?.let { it.badgeTotal ?: maxOf(it.total, it.items.size) } ?: 0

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
