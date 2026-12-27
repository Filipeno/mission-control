package cz.filip.missioncontrol.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/*
 * Needs data layer (S2): models, signed-text builder, error mapping and the "decide once" tap queue for the mc-pi
 * Needs API (D:\ai-hub\files\android-port-20261215\S1-APP-API.md). Nothing here touches Android, so it is unit-tested on the JVM.
 */

/** Tools that always need an answer every time: no Always for them (mc-pi refuses too). */
val NEVER_ALWAYS_TOOLS = setOf("AskUserQuestion", "ExitPlanMode")

// ------------------------------------------------------------------------------------------------ models

class ApprovalTiers(val allow: String?, val deny: String?, val denyText: String?, val always: String?)
class QuestionTiers(val answer: String?, val other: String?, val skip: String?)
class QuestionOption(val label: String, val description: String)
class Question(val question: String, val header: String, val options: List<QuestionOption>, val multiSelect: Boolean)

/** One row of GET /api/needs. [id] is the row id ("approval:<approvalId>"); answers use [approvalId]. */
sealed class Need {
    abstract val kind: String
    abstract val id: String
    abstract val approvalId: String
    abstract val version: Int
    abstract val tool: String
    abstract val folder: String
    abstract val chatId: String
    abstract val chatTitle: String
    abstract val createdAt: String
    abstract val informational: Boolean
    abstract val source: String
    /** Round 6m: can the phone still answer it (daemon decidable, false once expired). */
    abstract val decidable: Boolean
    abstract val expiresAt: String?
    abstract val expired: Boolean
}

class ApprovalNeed(
    override val id: String, override val approvalId: String, override val version: Int, override val tool: String,
    override val folder: String, override val chatId: String, override val chatTitle: String, override val createdAt: String,
    override val informational: Boolean, override val source: String,
    val input: String, val tiers: ApprovalTiers?,
    override val decidable: Boolean = true, override val expiresAt: String? = null, override val expired: Boolean = false,
) : Need() {
    override val kind get() = "approval"
    /** Always is offered only when mc-pi says so and it makes sense (never for question/plan tools, never without a folder). */
    val canAlways: Boolean get() = !informational && decidable && !expired && tiers?.always != null && tool !in NEVER_ALWAYS_TOOLS && folder.isNotBlank()
}

class QuestionNeed(
    override val id: String, override val approvalId: String, override val version: Int, override val tool: String,
    override val folder: String, override val chatId: String, override val chatTitle: String, override val createdAt: String,
    override val informational: Boolean, override val source: String,
    val questions: List<Question>, val tiers: QuestionTiers?,
    override val decidable: Boolean = true, override val expiresAt: String? = null, override val expired: Boolean = false,
) : Need() {
    override val kind get() = "question"
}

/** A row of a kind this app does not know: shown read-only (S3), never answered. */
class UnknownNeed(
    override val kind: String, override val id: String, override val approvalId: String, override val version: Int,
    override val tool: String, override val folder: String, override val chatId: String, override val chatTitle: String,
    override val createdAt: String, override val informational: Boolean, override val source: String,
    override val decidable: Boolean = false, override val expiresAt: String? = null, override val expired: Boolean = false,
    /** What the row is about (note subject, helper name) and what went wrong, as the daemon sent it. */
    val subject: String = "", val detail: String = "",
    /** A chat row's own state and note ("exited" and why), empty elsewhere. */
    val state: String = "", val note: String = "",
    /** Set when the daemon lets this card be dismissed (failed jobs, notes); sent back with the dismiss. */
    val dismissKey: String = "",
) : Need()

class NeedsSnapshot(
    val items: List<Need>, val seq: Long?, val epoch: Long?, val needsSeq: Long, val mcOnline: Boolean, val cached: Boolean,
    val ageS: Int?, val counts: Map<String, Int>, val total: Int, val truncated: Boolean, val error: String?,
    /** Round 6m: the daemon's badge count (still-decidable items). Null on an old Pi/daemon: fall back to [total]. */
    val badgeTotal: Int? = null,
) {
    /** "mc_offline" | "relay_auth" | null. */
    val relayAuthProblem get() = error == "relay_auth"
}

/** source is "mc-desk" or "desktop" (desktop ids start "d-"). */
class Rule(
    val id: String, val source: String, val tool: String, val folder: String, val createdAt: String,
    val createdBy: String, val lastUsedAt: String?, val useCount: Int,
    /** Desktop rules only: "permission" (session tool gate) or "appcard". */
    val kind: String = "",
)

class RulesSnapshot(val rules: List<Rule>, val mcOnline: Boolean, val cached: Boolean, val ageS: Int?)

class AnswerOk(val id: String, val action: String, val version: Int?, val tier: String, val always: Boolean,
               val ruleId: String?, val ruleCreated: Boolean?, val deduped: Boolean)

private fun JSONObject.str(k: String): String? = if (!has(k) || isNull(k)) null else optString(k)
private fun JSONObject.strOr(k: String, d: String = ""): String = str(k) ?: d
private fun JSONObject.longOrNull(k: String): Long? = if (!has(k) || isNull(k)) null else optLong(k)

object NeedsParse {
    fun snapshot(j: JSONObject): NeedsSnapshot {
        val arr = j.optJSONArray("items") ?: JSONArray()
        val counts = HashMap<String, Int>()
        j.optJSONObject("counts")?.let { o -> o.keys().forEach { k -> counts[k] = o.optInt(k) } }
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::need) }
        return NeedsSnapshot(
            items = items, seq = j.longOrNull("seq"), epoch = j.longOrNull("epoch"), needsSeq = j.optLong("needs_seq", 0),
            mcOnline = j.optBoolean("mc_online", true), cached = j.optBoolean("cached", false),
            ageS = if (j.isNull("age_s") || !j.has("age_s")) null else j.optInt("age_s"),
            counts = counts, total = j.optInt("total", items.size), truncated = j.optBoolean("truncated"),
            error = j.str("error"),
            badgeTotal = if (j.has("badge_total") && !j.isNull("badge_total")) maxOf(0, j.optInt("badge_total")) else null,
        )
    }

    fun need(o: JSONObject): Need {
        val id = o.strOr("id")
        val aid = o.str("approval_id") ?: id.removePrefix("approval:")
        val ver = o.optInt("version", 1)
        val tool = o.strOr("tool"); val folder = o.strOr("folder")
        val chatId = o.strOr("chat_id"); val chatTitle = o.strOr("chat_title"); val created = o.strOr("created_at")
        val info = o.optBoolean("informational"); val source = o.strOr("source")
        val expired = o.optBoolean("expired")
        val kind0 = o.strOr("kind")
        val decidable = !expired && (if (o.has("decidable") && !o.isNull("decidable")) o.optBoolean("decidable")
            else !info && (kind0 == "approval" || kind0 == "question"))
        val expiresAt = o.str("expires_at")
        val t = o.optJSONObject("tiers")
        return when (val kind = kind0) {
            "approval" -> ApprovalNeed(id, aid, ver, tool, folder, chatId, chatTitle, created, info, source,
                input = o.strOr("input"),
                tiers = t?.let { ApprovalTiers(it.str("allow"), it.str("deny"), it.str("deny_text"), it.str("always")) },
                decidable = decidable, expiresAt = expiresAt, expired = expired)
            "question" -> {
                val qa = o.optJSONArray("questions") ?: JSONArray()
                val qs = (0 until qa.length()).mapNotNull { qa.optJSONObject(it) }.map { q ->
                    val oa = q.optJSONArray("options") ?: JSONArray()
                    Question(q.strOr("question"), q.strOr("header"),
                        (0 until oa.length()).mapNotNull { oa.optJSONObject(it) }.map { QuestionOption(it.strOr("label"), it.strOr("description")) },
                        q.optBoolean("multiSelect"))
                }
                QuestionNeed(id, aid, ver, tool, folder, chatId, chatTitle, created, info, source, qs,
                    t?.let { QuestionTiers(it.str("answer"), it.str("other"), it.str("skip")) },
                    decidable = decidable, expiresAt = expiresAt, expired = expired)
            }
            else -> UnknownNeed(kind, id, aid, ver, tool, folder, chatId, chatTitle, created, info, source,
                decidable = false, expiresAt = expiresAt, expired = expired,
                subject = listOf("subject", "topic", "helper", "job_kind").firstNotNullOfOrNull { k -> o.str(k)?.takeIf { it.isNotBlank() } } ?: "",
                detail = listOf("state", "reason", "error", "note", "line").mapNotNull { k -> o.str(k)?.takeIf { it.isNotBlank() } }.distinct().joinToString(" · "),
                state = o.strOr("state"), note = o.strOr("note"),
                dismissKey = if (o.optBoolean("dismissible")) o.strOr("dismiss_key") else "")
        }
    }

    fun rules(j: JSONObject): RulesSnapshot {
        val arr = j.optJSONArray("rules") ?: JSONArray()
        val rules = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            Rule(it.strOr("id"), it.strOr("source", "mc-desk"), it.strOr("tool"), it.strOr("folder"), it.strOr("created_at"),
                it.strOr("created_by"), it.str("last_used_at"), it.optInt("use_count"), it.strOr("kind"))
        }
        return RulesSnapshot(rules, j.optBoolean("mc_online", true), j.optBoolean("cached"),
            if (j.isNull("age_s") || !j.has("age_s")) null else j.optInt("age_s"))
    }

    fun answerOk(j: JSONObject) = AnswerOk(j.strOr("id"), j.strOr("action"), if (j.has("version") && !j.isNull("version")) j.optInt("version") else null,
        j.strOr("tier"), j.optBoolean("always"), j.str("rule_id"), if (j.has("rule_created")) j.optBoolean("rule_created") else null, j.optBoolean("deduped"))

    /** GET /api/health: does this Pi offer the Needs API? (old Pi: no "caps"; not configured: caps is empty.) */
    fun needsAvailable(health: JSONObject): Boolean {
        val caps = health.optJSONArray("caps") ?: return false
        return (0 until caps.length()).any { caps.optString(it) == "needs" }
    }
}

// ------------------------------------------------------------------------------------------------ results

sealed interface NeedsResult<out T> {
    class Ok<T>(val value: T) : NeedsResult<T>
    /** 409 already_decided: someone else answered (web, PC). [gone] = the request has vanished. */
    class AlreadyDecided(val gone: Boolean, val deskStatus: String?) : NeedsResult<Nothing>
    /** 400 (bad_answer, always_not_allowed, ...) or 409 mutation_id_reused: nothing was done and a retry would not help. */
    class Invalid(val code: String, val detail: String = "") : NeedsResult<Nothing>
    /** Pi unreachable, 503 mc_offline, 502 relay_error: the tap stays queued and is retried. */
    class Offline(val code: String) : NeedsResult<Nothing>
    /** 502 relay_auth: mc-pi's own credentials to mc-desk are wrong. NOT a logout. The tap stays queued. */
    object RelayAuth : NeedsResult<Nothing>
    /** 403 fingerprint: the signature was refused (wrong tier, stale, unknown key). */
    class Fingerprint(val detail: String) : NeedsResult<Nothing>
    /** The app's own 401: the only result that logs out. */
    object Unauthorized : NeedsResult<Nothing>
    /** The user cancelled the fingerprint prompt (no request was made). */
    class Cancelled(val reason: String) : NeedsResult<Nothing>
    class Error(val status: Int, val code: String, val detail: String = "") : NeedsResult<Nothing>
}

val NeedsResult<*>.shouldLogOut: Boolean get() = this is NeedsResult.Unauthorized
/** Retry the SAME body + sig + mutation_id later (network error, 502, 503); every other result consumes the tap. */
val NeedsResult<*>.keepsPending: Boolean get() = this is NeedsResult.Offline || this is NeedsResult.RelayAuth
/** Not accepted and not kept for later either: the card must become answerable again. */
val NeedsResult<*>.refused: Boolean get() = !keepsPending && this !is NeedsResult.Ok && this !is NeedsResult.AlreadyDecided

object NeedsErrors {
    fun map(status: Int, j: JSONObject): NeedsResult<JSONObject> {
        val code = j.optString("error"); val detail = j.optString("detail")
        return when {
            status in 200..299 -> NeedsResult.Ok(j)
            status == 401 -> NeedsResult.Unauthorized
            status == 502 && code == "relay_auth" -> NeedsResult.RelayAuth
            status == 502 || status == 503 -> NeedsResult.Offline(code.ifBlank { "http_$status" })
            status == 409 && (code == "already_decided" || code.isBlank()) ->
                NeedsResult.AlreadyDecided(j.optBoolean("gone"), if (j.isNull("desk_status")) null else j.optString("desk_status").ifBlank { null })
            status == 409 || status == 400 -> NeedsResult.Invalid(code.ifBlank { "bad_request" }, detail)
            status == 403 && code == "fingerprint" -> NeedsResult.Fingerprint(detail)
            else -> NeedsResult.Error(status, code, detail)
        }
    }
}

// ------------------------------------------------------------------------------------------------ signed text

/** Everything that must match mc-pi's needs_hub.py byte for byte lives here. */
object NeedsSigning {
    /** Canonical JSON like Python json.dumps(sort_keys=True, separators=(",", ":"), ensure_ascii=False). Values: Map, List, String, Boolean, Number, null. */
    fun canonicalJson(v: Any?): String = StringBuilder().also { canon(v, it) }.toString()

    private fun canon(v: Any?, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is Number -> sb.append(v.toString())
            is String -> str(v, sb)
            is Map<*, *> -> {
                sb.append('{'); var first = true
                for (k in v.keys.map { it as String }.sorted()) {   // Python sorts by code point; String.compareTo is by UTF-16 unit (same for BMP)
                    if (!first) sb.append(','); first = false
                    str(k, sb); sb.append(':'); canon(v[k], sb)
                }
                sb.append('}')
            }
            is List<*> -> { sb.append('['); v.forEachIndexed { i, x -> if (i > 0) sb.append(','); canon(x, sb) }; sb.append(']') }
            else -> throw IllegalArgumentException("unsupported ${v::class}")
        }
    }

    private fun str(s: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in s) when {
            ch == '"' -> sb.append("\\\"")
            ch == '\\' -> sb.append("\\\\")
            ch == '\n' -> sb.append("\\n")
            ch == '\r' -> sb.append("\\r")
            ch == '\t' -> sb.append("\\t")
            ch == '\b' -> sb.append("\\b")
            ch == '\u000c' -> sb.append("\\f")
            ch < ' ' -> sb.append("\\u%04x".format(ch.code))
            else -> sb.append(ch)
        }
        sb.append('"')
    }

    fun contentHash(content: Map<String, Any?>): String =
        MessageDigest.getInstance("SHA-256").digest(canonicalJson(content).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Content signed for approve/deny: {"text": ...} ("" when no text). */
    fun approvalContent(text: String): Map<String, Any?> = mapOf("text" to text)
    /** Content signed for a question answer: {"answers", "other", "skip"} (empty maps, skip false when unused). */
    fun questionContent(answers: Map<String, Any?>, other: Map<String, String>, skip: Boolean): Map<String, Any?> =
        mapOf("answers" to answers, "other" to other, "skip" to skip)
    val removeContent: Map<String, Any?> = emptyMap()

    /** `needs|<id>|<action>|<always 0/1>|<expected_version>|<mutation_id>|<ts>|<content hash>`. THE one place this text is built. */
    fun needsText(id: String, action: String, always: Boolean, expectedVersion: Int, mutationId: String, ts: Long, content: Map<String, Any?>): String =
        "needs|$id|$action|${if (always) 1 else 0}|$expectedVersion|$mutationId|$ts|${contentHash(content)}"

    /** `gate|<gid>|allow||always|<ts>` (desktop gate Always, no fingerprint). */
    fun gateAlwaysText(gid: String, ts: Long): String = "gate|$gid|allow||always|$ts"
}

// ------------------------------------------------------------------------------------------------ transport + queue

interface NeedsTransport {
    /** Sends [bodyText] byte for byte; returns every HTTP status. Throws IOException or ApiError(code 0) when unreachable. */
    fun send(method: String, path: String, bodyText: String?): RawReply
}

/** A decided tap, kept until mc-pi answers for good. Retried with exactly this body. */
class PendingTap(
    val endpoint: String, val body: String, val sig: String?, val ts: Long, val mutationId: String,
    val needId: String, val action: String, val persist: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("endpoint", endpoint).put("body", body).put("sig", sig ?: JSONObject.NULL)
        .put("ts", ts).put("mutation_id", mutationId).put("need_id", needId).put("action", action)

    companion object {
        fun fromJson(o: JSONObject) = PendingTap(o.getString("endpoint"), o.getString("body"), if (o.isNull("sig")) null else o.getString("sig"),
            o.getLong("ts"), o.getString("mutation_id"), o.optString("need_id"), o.optString("action"))
    }
}

/** The taps waiting for an answer, as JSON text in [read]/[write] (SharedPreferences on the phone, a string in tests). */
class PendingStore(private val read: () -> String?, private val write: (String) -> Unit) {
    @Synchronized fun all(): List<PendingTap> {
        val arr = runCatching { JSONArray(read() ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { runCatching { PendingTap.fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }
    @Synchronized fun put(t: PendingTap) {
        val rest = all().filter { it.mutationId != t.mutationId } + t
        write(JSONArray().also { a -> rest.forEach { a.put(it.toJson()) } }.toString())
    }
    @Synchronized fun remove(mutationId: String) {
        write(JSONArray().also { a -> all().filter { it.mutationId != mutationId }.forEach { a.put(it.toJson()) } }.toString())
    }
}

/** A tap that still needs its signature: sign [signedText] with [tier] ("0" = no signature), then [finish]. */
class Prepared(val tier: String, val signedText: String, val title: String, private val build: (String?) -> PendingTap) {
    val needsSignature get() = tier != "0"
    fun finish(sig: String?): PendingTap {
        require(!needsSignature || !sig.isNullOrBlank()) { "tier $tier needs a signature" }
        return build(if (needsSignature) sig else null)
    }
}

class NeedsClient(
    private val transport: NeedsTransport,
    val pending: PendingStore,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    // ---- reads

    fun fetchNeeds(): NeedsResult<NeedsSnapshot> = read("/api/needs", NeedsParse::snapshot)
    fun listRules(): NeedsResult<RulesSnapshot> = read("/api/needs/rules", NeedsParse::rules)

    private fun <T> read(path: String, parse: (JSONObject) -> T): NeedsResult<T> = when (val r = exchange("GET", path, null)) {
        is NeedsResult.Ok -> NeedsResult.Ok(parse(r.value))
        else -> @Suppress("UNCHECKED_CAST") (r as NeedsResult<T>)
    }

    private fun exchange(method: String, path: String, body: String?): NeedsResult<JSONObject> = try {
        val r = transport.send(method, path, body)
        NeedsErrors.map(r.status, r.json)
    } catch (e: IOException) {
        NeedsResult.Offline("network")
    } catch (e: ApiError) {
        if (e.code == 0) NeedsResult.Offline("network") else NeedsResult.Error(e.code, "", e.message ?: "")
    }

    /** Hides one failed-job / notes card for good. Not queued: the card stays until mc-pi has said yes. */
    fun dismiss(id: String, key: String): NeedsResult<JSONObject> =
        exchange("POST", "/api/needs/dismiss", JSONObject().put("id", id).put("key", key).toString())

    // ---- taps. One fresh mutation_id per prepare* call (= per tap).

    /** Allow / deny (with optional [text]) / always-allow. No fingerprint for any of them (Filip 2026-12-17). */
    fun prepareApproval(need: ApprovalNeed, decision: String, always: Boolean = false, text: String = ""): NeedsResult<Prepared> {
        if (decision != "allow" && decision != "deny") return NeedsResult.Invalid("bad_args", "decision must be allow or deny")
        if (need.informational || !need.decidable || need.tiers == null) return NeedsResult.Invalid("informational", "answered on the PC / phone gate")
        if (always) {
            if (decision != "allow") return NeedsResult.Invalid("bad_args", "always needs decision allow")
            if (need.tool in NEVER_ALWAYS_TOOLS) return NeedsResult.Invalid("always_not_allowed", "always-allow is not available for ${need.tool}")
            if (need.folder.isBlank()) return NeedsResult.Invalid("always_needs_folder", "the project folder is unknown")
            if (need.tiers.always == null) return NeedsResult.Invalid("always_not_allowed", "mc-pi does not offer always for this request")
        }
        val t = text.codePointLimit(1000)
        val tier = "0"                                      // approval answers need no fingerprint, Always included
        val ts = nowSec(); val mid = newId()
        val signed = NeedsSigning.needsText(need.approvalId, decision, always, need.version, mid, ts, NeedsSigning.approvalContent(t))
        val title = (if (always) "Always allow " else if (decision == "allow") "Allow " else "Deny ") + need.tool
        return NeedsResult.Ok(Prepared(tier, signed, title) { sig ->
            val b = JSONObject().put("decision", decision)
            if (always) b.put("always", true)
            if (t.isNotEmpty()) b.put("text", t)
            b.put("expected_version", need.version).put("mutation_id", mid).put("ts", ts)
            if (sig != null) b.put("sig", sig)
            PendingTap("/api/needs/approvals/${need.approvalId}/answer", b.toString(), sig, ts, mid, need.approvalId, decision)
        })
    }

    /**
     * Answer a question card. [answers]: question text -> chosen labels (one for single select; several for multi select).
     * [other]: question text -> free text. [skip]: skip the whole card (answers/other are then ignored).
     */
    fun prepareQuestion(need: QuestionNeed, answers: Map<String, List<String>>, other: Map<String, String> = emptyMap(), skip: Boolean = false): NeedsResult<Prepared> {
        if (need.informational || !need.decidable || need.tiers == null) return NeedsResult.Invalid("informational", "answered on the PC / phone gate")
        val multi = need.questions.filter { it.multiSelect }.map { it.question }.toSet()
        val ans: Map<String, Any?> = if (skip) emptyMap() else answers.filterValues { it.isNotEmpty() }
            .mapValues { (q, v) -> if (q in multi) v else v.first() }
        val oth = if (skip) emptyMap() else other.filterValues { it.isNotEmpty() }
        if (!skip && ans.isEmpty() && oth.isEmpty()) return NeedsResult.Invalid("bad_answer", "no answers")
        val action = if (skip) "skip" else "answer"
        val tier = "0"                                      // question answers need no fingerprint either
        val ts = nowSec(); val mid = newId()
        val signed = NeedsSigning.needsText(need.approvalId, action, false, need.version, mid, ts, NeedsSigning.questionContent(ans, oth, skip))
        return NeedsResult.Ok(Prepared(tier, signed, if (skip) "Skip question" else "Answer question") { sig ->
            val b = JSONObject()
            if (skip) b.put("skip", true) else {
                b.put("answers", JSONObject().also { o -> ans.forEach { (k, v) -> o.put(k, if (v is List<*>) JSONArray(v) else v) } })
                b.put("other", JSONObject().also { o -> oth.forEach { (k, v) -> o.put(k, v) } })
            }
            b.put("expected_version", need.version).put("mutation_id", mid).put("ts", ts)
            if (sig != null) b.put("sig", sig)
            PendingTap("/api/needs/questions/${need.approvalId}/answer", b.toString(), sig, ts, mid, need.approvalId, action)
        })
    }

    /** Remove an always-allow rule (no fingerprint, expected_version 0). */
    fun prepareRemoveRule(rid: String): Prepared {
        val ts = nowSec(); val mid = newId()
        val signed = NeedsSigning.needsText(rid, "remove", false, 0, mid, ts, NeedsSigning.removeContent)
        return Prepared("0", signed, "Remove always-allow rule") { sig ->
            val b = JSONObject().put("mutation_id", mid).put("ts", ts).put("sig", sig)
            PendingTap("/api/needs/rules/$rid/remove", b.toString(), sig, ts, mid, rid, "remove")
        }
    }

    /** Always-allow for a Claude Desktop app gate (no fingerprint). No mutation_id exists for gates, so it is sent once and not queued. */
    fun prepareGateAlways(gid: String): Prepared {
        val ts = nowSec()
        return Prepared("0", NeedsSigning.gateAlwaysText(gid, ts), "Always allow") { sig ->
            val b = JSONObject().put("decision", "allow").put("always", true).put("ts", ts).put("sig", sig)
            PendingTap("/api/gate/$gid/answer", b.toString(), sig, ts, "", gid, "gate-always", persist = false)
        }
    }

    /**
     * Sends a finished tap. A queued tap is written to the store BEFORE the request. It leaves the store on success,
     * 400 and 409 (and any other final answer); on a network error / 502 / 503 it stays and [retryPending] repeats it unchanged.
     */
    fun send(tap: PendingTap): NeedsResult<JSONObject> {
        if (!tap.persist) return deliver(tap)
        // Stored before waiting for the lock, so a tap queued behind a slow one survives the app being killed.
        sending.add(tap.mutationId)
        return try { pending.put(tap); deliver(tap) } finally { sending.remove(tap.mutationId) }
    }

    /** Taps whose [send] is still running or waiting: [retryPending] leaves them to it. */
    private val sending: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @Synchronized private fun deliver(tap: PendingTap): NeedsResult<JSONObject> {
        val r = exchange("POST", tap.endpoint, tap.body)
        if (tap.persist && !r.keepsPending) pending.remove(tap.mutationId)
        return r
    }

    /** Repeats every queued tap (after a restart, or when the network is back). Returns what each one got. */
    fun retryPending(): List<Pair<PendingTap, NeedsResult<JSONObject>>> {
        if (!retrying.compareAndSet(false, true)) return emptyList()      // one repeater at a time: others add nothing
        return try { pending.all().mapNotNull { t -> resend(t)?.let { t to it } } } finally { retrying.set(false) }
    }

    private val retrying = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Looks again under [deliver]'s lock: a tap answered while this thread waited is not stored or sent again. */
    @Synchronized private fun resend(tap: PendingTap): NeedsResult<JSONObject>? =
        if (pending.all().none { it.mutationId == tap.mutationId } || tap.mutationId in sending) null else deliver(tap)


    private fun String.codePointLimit(n: Int): String =
        if (codePointCount(0, length) <= n) this else substring(0, offsetByCodePoints(0, n))
}
