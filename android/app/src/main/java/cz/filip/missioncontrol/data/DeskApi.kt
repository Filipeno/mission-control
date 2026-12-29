package cz.filip.missioncontrol.data

import android.content.Context
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import kotlin.coroutines.resume

/*
 * New-chat data layer: the mc-pi proxy to mc-desk (the phone never holds a daemon token).
 *   GET  /api/desk/engines -> {engines:[{id,label,good_for,available,reason,loaded_id,
 *                              models:[{id,label,loaded,note,tok_s,ctx,spec,tuned,bench}],
 *                              efforts:[],default_model}], folder_roots:["D:\\projekty", ...]}
 *                              404 {error:"not_configured"} when the relay is off. The local engine
 *                              lists every registry model; only the loaded one has loaded=true.
 *   GET  /api/desk/chats   -> {chats:[{id,engine,model,effort,folder,title,state,auto,last_activity?,
 *                              context_pct?,agent?}]}   (round 6h header fields, absent on an old daemon)
 *                              most recently used first (last_activity RFC3339 UTC)
 *   POST /api/desk/chats   {engine,model,folder,title,first_message,effort,auto,mutation_id,ts,sig}
 *                              -> 201 {id,engine,model,effort,folder,title,state,auto}; errors {error,detail}.
 *   POST /api/desk/chats/{id}/auto {auto,mutation_id,ts,sig} -> {id,auto}
 *   POST /api/desk/chats/{id}/org  {pinned?,archived?,title?,mutation_id,ts,sig} (tier 0, see DeskOrg)
 *   POST /api/desk/chats/{id}/fork {at_turn,expect,prompt,mutation_id,ts,sig} (tier 0, see DeskFork)
 *                              -> {id,fork_of,at_turn} (a NEW chat branched before user turn at_turn)
 *   GET  /api/desk/agents -> {queue,running,sessions,counts,caps,kill_switch,generated_at}
 *   POST /api/desk/agents/kill-switch {on,mutation_id,ts,sig} (tier H fingerprint, see DeskAgents)
 *   GET  /api/desk/offload          -> hosts card: profile, per-host RAM/chats, RAM freed (read)
 *   POST /api/desk/offload/apply    {profile,reason,execute,mutation_id,ts,sig} (tier 0, dry-run default)
 *   POST /api/desk/local/load {model,mutation_id,ts,sig} -> {state,model,loaded_id,error?}
 *   DELETE /api/desk/local/load {mutation_id,ts,sig} -> same status (cancel a running load; idle = no-op)
 *   GET  /api/desk/local/load -> {state,model,loaded_id,error?}
 *                              (state: idle|loading|loaded|failed|cancelled)
 *   GET  /api/desk/commands?engine=<id> -> {commands:[{name,args,description,engines}]}
 *   GET  /api/desk/chats/{id}/queue -> {id,state,queue:[{qid,text,origin,created_at}]}
 *   POST /api/desk/chats/{id}/queue {text,mutation_id,ts,sig} -> {id,queued,qid?,queue:[...]}
 *                              (send-or-queue: queued=false when it went straight into an idle chat)
 *   POST /api/desk/chats/{id}/queue/{qid} {action,text?,to?,mutation_id,ts,sig} -> {id,queue:[...]}
 *                              (action: edit|remove|move|send_now; to = 0-based target index for move)
 *   GET/POST /api/desk/routines, GET/PUT/DELETE /api/desk/routines/{id},
 *   POST /api/desk/routines/{id}/run|dry-run|enable|disable, GET /api/desk/routines/{id}/runs,
 *   GET /api/desk/routines/templates, POST /api/desk/routines/from-template
 *                              (routines: scheduled script/AI steps; every mutation tier 0, see DeskRoutines)
 * Starting a writer chat, loading a local model and toggling per-chat AUTO are tier 0: no fingerprint
 * (Filip 2026-12-18; sig ""). Per-chat AUTO mode (the chat auto-allows its tool approvals;
 * its questions still wait for Filip): arming and disarming are both tier 0.
 * The signed texts stay as the mutation envelope:
 *   desk-chat|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
 *     {engine,model,folder,title,first_message,effort,auto}>
 *   desk-chat-auto|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {chat_id,auto}>
 *   desk-chat-org|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
 *     {chat_id} plus only the present pinned/archived/title fields>
 *   desk-kill-switch|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {on}> (tier H)
 *   desk-offload-apply|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
 *                              {profile,reason,execute}> (tier 0: everyday, app confirm is the gate)
 *   desk-local-load|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {model}>
 *   desk-local-load-cancel|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {cancel:true}>
 *   desk-chat-fork|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
 *     {chat_id,at_turn,expect,prompt}> (expect/prompt always present, "" when unused)
 * Queue mutations follow the same prepared/signed envelope as sendAuto (mutation_id/ts/sig in the
 * body, unknown fields refused by mc-pi; tiers.chat_queue_tier in pi/tiers.py): add/edit/send_now
 * are all tier 0 — no fingerprint, like sending a message. Their signed texts are
 *   desk-chat-queue-add|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {chat_id,text}>
 *   desk-chat-queue|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
 *     {chat_id,qid,action} plus text only when present (edit) and to only when present (move)>
 * with the same canonical JSON as the Needs answers (NeedsSigning.contentHash).
 * The models, parsing, signing text and validation below touch no Android and are unit-tested on the JVM;
 * only [Desk] (bottom) talks to the Pi and the fingerprint prompt, like Needs.kt does for NeedsApi.kt.
 */

// ------------------------------------------------------------------------------------------------ models

/** One bench test of a local model, from the PC's models-bench.json (read-only there, passed through by mc-pi). */
class DeskBenchTest(val name: String, val result: String, val note: String, val date: String)

/** What Filip's helpers recorded about a local model. Any part may be empty; nothing here is invented by the app. */
class DeskBench(val tests: List<DeskBenchTest>, val speedNotes: String, val goodFor: String)

/**
 * One model of an engine. [loaded] is null when mc-pi does not say (only the local engine reports it).
 * [note] / [tokS] (short/mid/long context, tok/s) / [ctx] / [spec] / [tuned] / [bench] are the local
 * registry's facts; absent or wrong-typed fields parse to "" / empty / null, never a crash.
 */
class DeskModel(
    val id: String, val label: String, val loaded: Boolean?,
    val note: String = "", val tokS: List<Double> = emptyList(), val ctx: Int? = null,
    val spec: Boolean? = null, val tuned: Boolean? = null, val bench: DeskBench? = null,
)

class DeskEngine(
    val id: String, val label: String, val goodFor: String, val available: Boolean, val reason: String,
    val models: List<DeskModel>, val efforts: List<String>, val defaultModel: String,
    /** The local model loaded on the PC right now; "" when none / not the local engine. */
    val loadedId: String = "",
) {
    /** The model to preselect: the loaded one (local), else the engine's default when offered, else the first offered. */
    fun preselectedModel(): String = when {
        models.isEmpty() -> defaultModel
        models.any { it.loaded == true } -> models.first { it.loaded == true }.id
        models.any { it.id == defaultModel } -> defaultModel
        else -> models.first().id
    }

    /**
     * The effort to preselect: routing default (2026-12-21) is a new Claude
     * chat on Sonnet/low, visibly preselected with manual override. Other
     * engines keep "" (their own default).
     */
    fun preselectedEffort(): String =
        if (id == "claude" && efforts.contains("low")) "low" else ""
}

/** The answer of POST/DELETE/GET /api/desk/local/load. [state] is idle|loading|loaded|failed|cancelled. */
class DeskLoadStatus(val state: String, val model: String, val loadedId: String, val error: String)

/** The answer of POST /api/desk/chats/{id}/fork: the NEW branch chat, its source and the turn. */
class DeskForkResult(val id: String, val forkOf: String, val atTurn: Int)

class DeskEngines(val engines: List<DeskEngine>, val folderRoots: List<String>) {
    fun engine(id: String): DeskEngine? = engines.firstOrNull { it.id == id }
}

/**
 * What the sheet sends. [model] / [effort] / [title] may be "" (engine default / no title); [folder] may be
 * "" only for the local engine. [auto] arms AUTO mode from the first message.
 */
class DeskChatRequest(
    val engine: String, val model: String, val folder: String, val title: String,
    val firstMessage: String, val effort: String, val auto: Boolean = false,
    /** "Ask me before changes"; sent (and signed) only when true. */
    val ask: Boolean = false,
) {
    /**
     * Trimmed once, here, so the signed content and the posted body can never disagree. A blank
     * first message therefore posts as "" exactly — mc-pi accepts "" (empty chat) but refuses
     * whitespace-only, so the trim is what makes the optional first message work.
     */
    fun normalized() = DeskChatRequest(engine.trim(), model.trim(), folder.trim(), title.trim(), firstMessage.trim(), effort.trim(), auto, ask)
}

/** The 201 answer of POST /api/desk/chats. */
class DeskChatCreated(
    val id: String, val engine: String, val model: String, val effort: String,
    val folder: String, val title: String, val state: String, val auto: Boolean = false,
    val ask: Boolean = false,
)

/** One row of GET /api/desk/chats: a chat summary as the Chats tab shows it, AUTO state included.
 *  [lastActivity] is when the chat was last used (RFC3339 UTC, "" when the daemon sent none). */
class DeskChatSummary(
    val id: String, val engine: String, val model: String, val effort: String,
    val folder: String, val title: String, val state: String, val auto: Boolean,
    val lastActivity: String = "",
    /** Round 6h header facts; null / "" when the daemon/Pi does not send them (never invented). */
    val contextPct: Int? = null, val agent: String = "",
    /** Round 6i queued-message count; null when the daemon/Pi does not send it (never invented). */
    val queueCount: Int? = null,
    /** Round 2 organisation: absent on an old Pi/daemon parses as false (never invented as on). */
    val pinned: Boolean = false, val archived: Boolean = false,
    /** The peer a chat runs on ("laptop"); "" = the PC's own chat (or an old Pi/daemon). */
    val host: String = "",
) {
    /** Same row with a new AUTO state (the toggle's confirmed answer, before the next list refresh). */
    fun withAuto(a: Boolean) = DeskChatSummary(id, engine, model, effort, folder, title, state, a, lastActivity, contextPct, agent, queueCount, pinned, archived, host)

    /** Same row with org fields replaced; a null argument keeps the current value (optimistic row). */
    fun withOrg(pinned: Boolean? = null, archived: Boolean? = null, title: String? = null) = DeskChatSummary(
        id, engine, model, effort, folder, title ?: this.title, state, auto, lastActivity,
        contextPct, agent, queueCount, pinned ?: this.pinned, archived ?: this.archived, host,
    )
}

/** The echoed fields of POST /api/desk/chats/{id}/org; a null field was not echoed by mc-pi. */
class DeskOrgState(val id: String, val pinned: Boolean?, val archived: Boolean?, val title: String?)

/** The answer of POST /api/desk/chats/{id}/auto. */
class DeskAutoState(val id: String, val auto: Boolean)

/** One queued message of a chat (round 6i). [origin] is web|phone|hub|""; [createdAt] RFC3339 or "". */
class DeskQueuedItem(val qid: String, val text: String, val origin: String, val createdAt: String) {
    /** Same row with edited text (the edit dialog's optimistic row, before mc-pi confirms). */
    fun withText(t: String) = DeskQueuedItem(qid, t, origin, createdAt)
}

/**
 * A chat's queue as GET/POST queue routes answer it: {id,state,queue}. [queued] / [qid] are
 * only on the POST-add
 * answer: queued=false means the text went straight into an idle chat instead of queueing;
 * null when absent or wrong-typed (never read as a confirmed false).
 */
class DeskQueueState(
    val id: String, val state: String, val queue: List<DeskQueuedItem>,
    val queued: Boolean? = null, val qid: String = "",
)

/** One slash command of GET /api/desk/commands. [args] is "" for an arg-less command. */
class DeskCommand(val name: String, val args: String, val description: String, val engines: List<String>)

private fun JSONObject.str(k: String): String? = if (!has(k) || isNull(k)) null else optString(k)
private fun JSONObject.strOr(k: String, d: String = ""): String = str(k) ?: d
/** Strict variants for the new fields: a wrong-typed value is absent, never coerced ("true" is not a bool). */
private fun JSONObject.strStrict(k: String): String = ((opt(k) as? String) ?: "").take(2000)
private fun JSONObject.boolStrict(k: String): Boolean? = opt(k) as? Boolean
private fun JSONObject.tokS(): List<Double> {
    val a = opt("tok_s") as? JSONArray ?: return emptyList()
    // Position means short/mid/long: one bad entry makes the whole list absent, never shifted.
    val raw = (0 until minOf(a.length(), 8)).map { (a.opt(it) as? Number)?.toDouble() }
    return if (raw.any { it == null || !it.isFinite() || it <= 0 || it >= 10000 }) emptyList()
    else raw.filterNotNull()
}
private fun JSONObject.ctxStrict(): Int? {
    val n = (opt("ctx") as? Number)?.toDouble() ?: return null
    // Whole tokens only: 0.5 must not truncate to a displayed "0 tokens", 16384.5 is not a ctx.
    return if (n.isFinite() && n >= 1 && n <= 10_000_000 && n % 1.0 == 0.0) n.toInt() else null
}
private fun JSONObject.bench(): DeskBench? {
    val b = opt("bench") as? JSONObject ?: return null
    val ta = b.opt("tests") as? JSONArray
    val tests = if (ta == null) emptyList() else (0 until minOf(ta.length(), 20)).mapNotNull { ta.optJSONObject(it) }
        .map { DeskBenchTest(it.strStrict("name"), it.strStrict("result"), it.strStrict("note"), it.strStrict("date")) }
        .filter { it.name.isNotBlank() || it.result.isNotBlank() }
    val bench = DeskBench(tests, b.strStrict("speed_notes"), b.strStrict("good_for"))
    return if (bench.tests.isEmpty() && bench.speedNotes.isBlank() && bench.goodFor.isBlank()) null else bench
}
private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList()
    else (0 until minOf(length(), 64)).map { optString(it) }.filter { it.isNotBlank() }
/** Strict variant: only real strings survive, numbers/objects are dropped, never coerced. */
private fun JSONArray?.stringsStrict(): List<String> =
    if (this == null) emptyList()
    else (0 until minOf(length(), 64)).mapNotNull { opt(it) as? String }
        .map { it.take(200) }.filter { it.isNotBlank() }

object DeskParse {
    fun engines(j: JSONObject): DeskEngines {
        val arr = j.optJSONArray("engines") ?: JSONArray()
        // Caps mirror the daemon's registry cap (128 models): a hostile/broken payload must not
        // turn into thousands of chips. Duplicate ids keep the first row only.
        val engines = (0 until minOf(arr.length(), 64)).mapNotNull { arr.optJSONObject(it) }
            .filter { it.strOr("id").isNotBlank() }
            .map { e ->
                val loadedId = e.strStrict("loaded_id")
                val ma = e.optJSONArray("models") ?: JSONArray()
                val models = (0 until minOf(ma.length(), 128)).mapNotNull { ma.optJSONObject(it) }
                    .filter { it.strOr("id").isNotBlank() }
                    .map { m ->
                        DeskModel(
                            id = m.strOr("id"),
                            label = m.strOr("label").ifBlank { m.strOr("id") },
                            // loaded_id, when sent, is the one truth about what is loaded: per-model
                            // flags that disagree with it must not preselect or ungate the wrong model.
                            loaded = if (loadedId.isNotBlank()) m.strOr("id") == loadedId
                            else m.boolStrict("loaded"),
                            note = m.strStrict("note"),
                            tokS = m.tokS(),
                            ctx = m.ctxStrict(),
                            spec = m.boolStrict("spec"),
                            tuned = m.boolStrict("tuned"),
                            bench = m.bench(),
                        )
                    }
                DeskEngine(
                    id = e.strOr("id"),
                    label = e.strOr("label").ifBlank { e.strOr("id") },
                    goodFor = e.strOr("good_for"),
                    available = e.optBoolean("available"),
                    reason = e.strOr("reason"),
                    models = models.distinctBy { it.id },
                    efforts = e.optJSONArray("efforts").strings(),
                    defaultModel = e.strOr("default_model"),
                    loadedId = loadedId,
                )
            }
        return DeskEngines(engines.distinctBy { it.id }, j.optJSONArray("folder_roots").strings())
    }

    fun loadStatus(j: JSONObject) = DeskLoadStatus(
        j.strStrict("state"), j.strStrict("model"), j.strStrict("loaded_id"), j.strStrict("error"),
    )

    fun fork(j: JSONObject) = DeskForkResult(
        j.strStrict("id"), j.strStrict("fork_of"),
        if (j.opt("at_turn") is Number) j.optInt("at_turn", -1) else -1,
    )

    fun created(j: JSONObject) = DeskChatCreated(
        j.strOr("id"), j.strOr("engine"), j.strOr("model"), j.strOr("effort"),
        j.strOr("folder"), j.strOr("title"), j.strOr("state"),
        auto = j.boolStrict("auto") == true,   // "true"/1 is not a bool: reads as off
        ask = j.boolStrict("ask") == true,
    )

    fun chats(j: JSONObject): List<DeskChatSummary> {
        val arr = j.optJSONArray("chats") ?: JSONArray()
        // Capped like the Pi caps it; a row without an id cannot be toggled, duplicate ids keep the first.
        return (0 until minOf(arr.length(), 100)).mapNotNull { arr.optJSONObject(it) }
            .filter { it.strStrict("id").isNotBlank() }
            .map { c ->
                DeskChatSummary(
                    id = c.strStrict("id"), engine = c.strStrict("engine"), model = c.strStrict("model"),
                    effort = c.strStrict("effort"), folder = c.strStrict("folder"), title = c.strStrict("title"),
                    state = c.strStrict("state"), auto = c.boolStrict("auto") == true,
                    lastActivity = c.strStrict("last_activity"),
                    contextPct = (c.opt("context_pct") as? Number)?.toDouble()
                        ?.takeIf { it.isFinite() && it in 0.0..100.0 }?.let { kotlin.math.round(it).toInt() },
                    agent = c.strStrict("agent").ifBlank { c.strStrict("engine") },
                    // A real whole number within the daemon's 20/chat cap; "2"/2.5/true/absent stay null.
                    queueCount = (c.opt("queue_count") as? Number)?.toDouble()
                        ?.takeIf { it.isFinite() && it % 1.0 == 0.0 && it in 0.0..20.0 }?.toInt(),
                    // Absent/wrong-typed ("true"/1) reads as false, like auto: never a phantom pin.
                    pinned = c.boolStrict("pinned") == true,
                    archived = c.boolStrict("archived") == true,
                    host = c.strStrict("host"),
                )
            }
            .distinctBy { it.id }
            // Most recently used first. The daemon/Pi already send that
            // order; sorting here too means an older relay can never bury
            // the chat Filip just used. Rows without a stamp sink last,
            // keeping their relative order (stable sort).
            .sortedWith(compareByDescending<DeskChatSummary> { it.lastActivity })
    }

    /** Null unless id is a string and auto a real bool: a missing/"false" auto must never read as a confirmed OFF. */
    fun autoState(j: JSONObject): DeskAutoState? =
        j.boolStrict("auto")?.let { DeskAutoState(j.strStrict("id"), it) }

    /** Org echo: only real bools / a real string count; absent fields stay null (not echoed). */
    fun orgState(j: JSONObject): DeskOrgState = DeskOrgState(
        id = j.strStrict("id"), pinned = j.boolStrict("pinned"),
        archived = j.boolStrict("archived"), title = j.opt("title") as? String,
    )

    /**
     * A queue answer, or null when it is malformed (no queue array): a missing queue must never
     * read as a confirmed empty queue. Rows without a qid cannot be acted on and are dropped,
     * duplicate qids keep the first, the list is capped well above the daemon's 20/chat cap.
     * Text keeps the daemon's 64 KiB cap (not the 2000-char display cap): the edit dialog saves
     * this text back, so truncating it here would silently cut the queued message.
     */
    fun queueState(j: JSONObject): DeskQueueState? {
        val arr = j.opt("queue") as? JSONArray ?: return null
        val items = (0 until minOf(arr.length(), 64)).mapNotNull { arr.optJSONObject(it) }
            .filter { it.strStrict("qid").isNotBlank() }
            .map { q ->
                DeskQueuedItem(
                    qid = q.strStrict("qid"),
                    text = ((q.opt("text") as? String) ?: "").take(65536),
                    origin = q.strStrict("origin"),
                    createdAt = q.strStrict("created_at"),
                )
            }
            .distinctBy { it.qid }
        return DeskQueueState(
            id = j.strStrict("id"), state = j.strStrict("state"), queue = items,
            queued = j.boolStrict("queued"), qid = j.strStrict("qid"),
        )
    }

    /**
     * The slash-command registry, or null when malformed (no commands array). Rows without a
     * name are dropped, duplicate names keep the first; wrong-typed fields parse to "" / empty.
     */
    fun commands(j: JSONObject): List<DeskCommand>? {
        val arr = j.opt("commands") as? JSONArray ?: return null
        return (0 until minOf(arr.length(), 64)).mapNotNull { arr.optJSONObject(it) }
            .filter { it.strStrict("name").isNotBlank() }
            .map { c ->
                DeskCommand(
                    name = c.strStrict("name"), args = c.strStrict("args"),
                    description = c.strStrict("description"),
                    engines = (c.opt("engines") as? JSONArray).stringsStrict(),
                )
            }
            .distinctBy { it.name }
    }
}

// ------------------------------------------------------------------------------------------------ results

sealed interface DeskResult<out T> {
    class Ok<T>(val value: T) : DeskResult<T>
    /** 404 not_configured: mc-pi has no mc-desk relay set up. Not a logout, not a retry. */
    object NotConfigured : DeskResult<Nothing>
    /** The app's own 401: the login is gone (the caller decides about logging out). */
    object Unauthorized : DeskResult<Nothing>
    /** Pi unreachable or the answer was lost: for a POST the chat may still have started. A new attempt gets a new mutation_id. */
    class Offline(val message: String) : DeskResult<Nothing>
    /** The user cancelled the fingerprint prompt (no request was made). */
    class Cancelled(val reason: String) : DeskResult<Nothing>
    /** Any other refusal (400/403 fingerprint/409/...): [detail] is mc-pi's own words, shown as-is. */
    class Error(val status: Int, val code: String, val detail: String = "") : DeskResult<Nothing>
}

object DeskErrors {
    fun map(status: Int, j: JSONObject): DeskResult<JSONObject> {
        val code = j.optString("error"); val detail = j.optString("detail")
        return when {
            status in 200..299 -> DeskResult.Ok(j)
            status == 401 -> DeskResult.Unauthorized
            status == 404 && code == "not_configured" -> DeskResult.NotConfigured
            else -> DeskResult.Error(status, code.ifBlank { "http_$status" }, detail)
        }
    }
}

// ------------------------------------------------------------------------------------------------ signing + validation

/** Pure display helpers for the local model chips. No Android, unit-tested. */
object DeskModels {
    /** Chip order: the loaded model first, then tuned before untuned, faster (short-context tok/s) first, then label. */
    fun sortedModels(models: List<DeskModel>): List<DeskModel> = models.sortedWith(
        compareByDescending<DeskModel> { it.loaded == true }
            .thenByDescending { it.tuned == true }
            .thenByDescending { it.tokS.firstOrNull() ?: -1.0 }
            .thenBy { it.label.lowercase() }
            .thenBy { it.id },
    )

    /** One speed without a trailing ".0": 32.0 -> "32", 8.5 -> "8.5". */
    fun tokSText(v: Double): String =
        if (v.isFinite()) BigDecimal.valueOf(v).stripTrailingZeros().toPlainString() else ""

    /** "32/26/20 tok/s" (short/mid/long), or "" when the registry has no speeds for this model. */
    fun speedText(m: DeskModel): String =
        if (m.tokS.isEmpty()) "" else m.tokS.joinToString("/") { tokSText(it) } + " tok/s"
}

object DeskChat {
    /** The one engine whose folder is optional: empty means mc-desk's fixed local folder. */
    const val LOCAL_ENGINE = "local"

    /** The signed content: exactly the fields mc-pi hashes again from the posted body, AUTO included. */
    fun content(r: DeskChatRequest): Map<String, Any?> = mapOf(
        "engine" to r.engine, "model" to r.model, "folder" to r.folder,
        "title" to r.title, "first_message" to r.firstMessage, "effort" to r.effort, "auto" to r.auto,
    ) + if (r.ask) mapOf("ask" to true) else emptyMap()

    /** `desk-chat|<mutation_id>|<ts>|<content hash>`. THE one place this text is built. */
    fun signedText(mutationId: String, ts: Long, r: DeskChatRequest): String =
        "desk-chat|$mutationId|$ts|${NeedsSigning.contentHash(content(r))}"

    /** The posted body: the signed fields, byte for byte, plus mutation_id / ts / sig. */
    fun body(r: DeskChatRequest, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("engine", r.engine).put("model", r.model).put("folder", r.folder)
        .put("title", r.title).put("first_message", r.firstMessage).put("effort", r.effort)
        .put("auto", r.auto)
        .apply { if (r.ask) put("ask", true) }
        .put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /**
     * Is [folder] one of [roots] or inside one? Windows paths: case-insensitive, `/` counts as `\`,
     * a trailing `\` does not matter, and `D:\projektyevil` is NOT inside `D:\projekty`.
     * The daemon enforces this again; the app checks so Start is never offered for a folder it will refuse.
     */
    fun folderUnderRoots(folder: String, roots: List<String>): Boolean {
        val f = normPath(folder)
        if (f.isEmpty()) return false
        // A ".." segment walks out of the root on Windows (D:\projekty\..\ai-hub), however it is spelled.
        if (f.split('\\').any { it == ".." }) return false
        return roots.any { root ->
            val r = normPath(root)
            r.isNotEmpty() && (f == r || f.startsWith("$r\\"))
        }
    }

    private fun normPath(p: String): String = p.trim().replace('/', '\\').trimEnd('\\').lowercase()

    /** Why [folder] will not do for [engineId], or null when it is fine. Empty is fine only for the local engine. */
    fun folderProblem(engineId: String, folder: String, roots: List<String>): String? = when {
        folder.isBlank() && engineId == LOCAL_ENGINE -> null
        folder.isBlank() -> "Pick a folder for the chat."
        roots.isEmpty() -> "mc-pi sent no allowed folders, so no folder can be checked here."
        folderUnderRoots(folder, roots) -> null
        else -> "The folder must be inside ${roots.joinToString(" or ")}."
    }

    /**
     * Why the picked local model cannot start yet, or null. Only the local engine, only a model that
     * exists in its list, and only when it is not the loaded one (loaded unknown counts as not loaded:
     * the sheet must offer the explicit Load step instead of a Start that silently switches models).
     */
    fun localLoadProblem(engine: DeskEngine?, modelId: String): String? {
        if (engine == null || engine.id != LOCAL_ENGINE) return null
        val m = engine.models.firstOrNull { it.id == modelId } ?: return null
        return if (m.loaded == true) null else "Load ${m.label} first."
    }

    /**
     * Why this request must not be sent yet, or null when Start may be offered. [engine] is the
     * picked row of the engines list. The first message is optional (round 6i): an empty one
     * starts a ready, preloaded chat that waits for the first message in the session view.
     */
    fun validate(r: DeskChatRequest, engine: DeskEngine?, roots: List<String>): String? = when {
        engine == null || engine.id != r.engine -> "Pick an engine first."
        !engine.available -> engine.reason.ifBlank { "${engine.label} is not available right now." }
        engine.models.isNotEmpty() && engine.models.none { it.id == r.model } -> "Pick one of ${engine.label}'s models."
        localLoadProblem(engine, r.model) != null -> localLoadProblem(engine, r.model)
        r.effort.isNotEmpty() && r.effort !in engine.efforts -> "That effort is not offered by ${engine.label}."
        else -> folderProblem(r.engine, r.folder, roots)
    }
}

/** Loading a local model on the PC (tier 0, like starting a chat). THE one place this signed text is built. */
object DeskLoad {
    fun content(model: String): Map<String, Any?> = mapOf("model" to model)

    /** `desk-local-load|<mutation_id>|<ts>|<content hash of {model}>`. */
    fun signedText(mutationId: String, ts: Long, model: String): String =
        "desk-local-load|$mutationId|$ts|${NeedsSigning.contentHash(content(model))}"

    fun body(model: String, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("model", model).put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /** Cancelling a running load (tier 0, like the load). Content is fixed: {cancel:true}. */
    fun cancelContent(): Map<String, Any?> = mapOf("cancel" to true)

    /** `desk-local-load-cancel|<mutation_id>|<ts>|<content hash of {cancel:true}>`. */
    fun cancelSignedText(mutationId: String, ts: Long): String =
        "desk-local-load-cancel|$mutationId|$ts|${NeedsSigning.contentHash(cancelContent())}"

    fun cancelBody(mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /**
     * Is [modelId] the loaded model, per this status? A bare state "loaded" is not enough: it may be
     * the previous load of a different model. loaded_id naming our model counts even while another
     * switch is running (ours is loaded right now).
     */
    fun isLoadedFor(s: DeskLoadStatus, modelId: String): Boolean =
        s.loadedId == modelId || (s.state == "loaded" && s.model == modelId)

    /** Did loading [modelId] fail? Another model's failure is not ours; an unnamed failure counts. */
    fun isFailedFor(s: DeskLoadStatus, modelId: String): Boolean =
        s.state == "failed" && (s.model == modelId || s.model.isBlank())

    /** Was loading [modelId] cancelled? Another model's cancel is not ours; an unnamed one counts. */
    fun isCancelledFor(s: DeskLoadStatus, modelId: String): Boolean =
        s.state == "cancelled" && (s.model == modelId || s.model.isBlank())
}

/**
 * Forking one chat at a message (6l1, web Fork parity): branches a NEW chat before user
 * turn [atTurn] (1-based among user messages; 1 = a fresh chat), re-sending that message
 * as the fork's first prompt. Tier 0 (no fingerprint, sig ""), like sending a message;
 * mc-pi's tiers.chat_fork_tier decides the same way. [expect] is the text the caller saw
 * (first 160 chars, like the web) so a transcript that moved refuses daemon-side instead
 * of branching at the wrong message. THE one place this signed text is built.
 */
object DeskFork {
    fun tier(): String = "0"   // fork at a message: no fingerprint, like a message send

    /** Why this fork must not be sent, or null. Caps mirror mc-pi (expect 4 KiB, prompt 64 KiB UTF-8). */
    fun problem(chatId: String, atTurn: Int, expect: String, prompt: String): String? = when {
        chatId.isBlank() -> "No chat to fork."
        atTurn !in 1..100000 -> "That message cannot be forked."
        expect.toByteArray(Charsets.UTF_8).size > 4 * 1024 -> "That message is too long to fork."
        prompt.toByteArray(Charsets.UTF_8).size > 64 * 1024 -> "That message is too long to fork."
        else -> null
    }

    fun content(chatId: String, atTurn: Int, expect: String, prompt: String): Map<String, Any?> =
        mapOf("chat_id" to chatId, "at_turn" to atTurn, "expect" to expect, "prompt" to prompt)

    /** `desk-chat-fork|<mutation_id>|<ts>|<content hash of {chat_id,at_turn,expect,prompt}>`. */
    fun signedText(mutationId: String, ts: Long, chatId: String, atTurn: Int, expect: String, prompt: String): String =
        "desk-chat-fork|$mutationId|$ts|${NeedsSigning.contentHash(content(chatId, atTurn, expect, prompt))}"

    fun body(atTurn: Int, expect: String, prompt: String, mutationId: String, ts: Long, sig: String): JSONObject =
        JSONObject().put("at_turn", atTurn).put("expect", expect).put("prompt", prompt)
            .put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /** The fork route for [chatId], percent-encoded like [DeskAuto.path]. */
    fun path(chatId: String): String = DeskAuto.path(chatId).removeSuffix("/auto") + "/fork"
}

/**
 * Toggling one chat's AUTO mode. Arm and disarm are tier 0 (no fingerprint,
 * sig ""); mc-pi's tiers.chat_auto_tier decides the same way. THE one place this signed text is built.
 */
object DeskAuto {
    fun tier(auto: Boolean): String = "0"   // arm and disarm: no fingerprint (Filip 2026-12-18)

    fun content(chatId: String, auto: Boolean): Map<String, Any?> = mapOf("chat_id" to chatId, "auto" to auto)

    /** `desk-chat-auto|<mutation_id>|<ts>|<content hash of {chat_id,auto}>`. */
    fun signedText(mutationId: String, ts: Long, chatId: String, auto: Boolean): String =
        "desk-chat-auto|$mutationId|$ts|${NeedsSigning.contentHash(content(chatId, auto))}"

    fun body(auto: Boolean, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("auto", auto).put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /** The toggle route for [chatId], percent-encoding anything outside the id shape mc-pi accepts. */
    fun path(chatId: String): String {
        val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-~"
        val enc = StringBuilder()
        for (b in chatId.toByteArray(Charsets.UTF_8)) {
            val u = b.toInt() and 0xFF
            val ch = u.toChar()
            if (ch in safe) enc.append(ch) else enc.append("%%%02X".format(u))
        }
        return "/api/desk/chats/$enc/auto"
    }
}

/**
 * Organising one chat (round 2): pin / archive / rename. Tier 0 (no fingerprint, sig ""),
 * like AUTO. Only the fields being changed are present: the signed content is {chat_id}
 * plus exactly those fields, and the body carries exactly those fields, so mc-pi hashing
 * the posted fields gets the same content. THE one place this signed text is built.
 */
object DeskOrg {
    fun tier(): String = "0"   // pin/archive/rename: no fingerprint, like AUTO

    /** Why this org change must not be sent, or null. A rename must say something. */
    fun problem(pinned: Boolean?, archived: Boolean?, title: String?): String? = when {
        pinned == null && archived == null && title == null -> "Nothing to change."
        title != null && title.isBlank() -> "The name cannot be empty."
        title != null && title.trim().length > 200 -> "The name is too long (200 characters at most)."
        else -> null
    }

    fun content(chatId: String, pinned: Boolean?, archived: Boolean?, title: String?): Map<String, Any?> {
        val m = mutableMapOf<String, Any?>("chat_id" to chatId)
        if (pinned != null) m["pinned"] = pinned
        if (archived != null) m["archived"] = archived
        if (title != null) m["title"] = title
        return m
    }

    /** `desk-chat-org|<mutation_id>|<ts>|<content hash of {chat_id,pinned?,archived?,title?}>`. */
    fun signedText(mutationId: String, ts: Long, chatId: String, pinned: Boolean?, archived: Boolean?, title: String?): String =
        "desk-chat-org|$mutationId|$ts|${NeedsSigning.contentHash(content(chatId, pinned, archived, title))}"

    fun body(pinned: Boolean?, archived: Boolean?, title: String?, mutationId: String, ts: Long, sig: String): JSONObject {
        val b = JSONObject()
        if (pinned != null) b.put("pinned", pinned)
        if (archived != null) b.put("archived", archived)
        if (title != null) b.put("title", title)
        return b.put("mutation_id", mutationId).put("ts", ts).put("sig", sig)
    }

    /** The org route for [chatId], percent-encoded like [DeskAuto.path]. */
    fun path(chatId: String): String = DeskAuto.path(chatId).removeSuffix("/auto") + "/org"
}

/**
 * Pure list logic for the Chats tab (round 2): Pinned / Recent / Archived sections and the
 * search filter. Archived wins over pinned (an archived chat never sits in Pinned), order
 * inside a section is the incoming last-used-first order, and search covers archived too
 * (the UI labels them). No Android, unit-tested.
 */
object DeskChatSections {
    class Sections(val pinned: List<DeskChatSummary>, val recent: List<DeskChatSummary>, val archived: List<DeskChatSummary>) {
        val total: Int get() = pinned.size + recent.size + archived.size
    }

    /** Every whitespace-separated word must appear in title, folder or engine (case-insensitive). */
    fun matches(chat: DeskChatSummary, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = listOf(chat.title, chat.folder, chat.engine, chat.agent).joinToString(" ").lowercase()
        return words.all { it in hay }
    }

    fun sections(chats: List<DeskChatSummary>, query: String): Sections {
        val shown = chats.filter { matches(it, query) }
        return Sections(
            pinned = shown.filter { it.pinned && !it.archived },
            recent = shown.filter { !it.pinned && !it.archived },
            archived = shown.filter { it.archived },
        )
    }
}

/**
 * Queue mutations of one chat (round 6i): add (send-or-queue) and edit/remove/move/send_now on a
 * queued row. Same prepared/signed envelope as [DeskAuto] — {fields, mutation_id, ts, sig}.
 * Tiers mirror pi/tiers.py chat_queue_tier exactly: every known op is tier 0 (sig "",
 * no fingerprint); anything unknown is H, never a lower tier by accident.
 *
 * THE one place these signed texts are built.
 */
object DeskQueue {
    val ACTIONS = listOf("edit", "remove", "move", "send_now")

    fun tier(action: String): String = when (action) {
        "add", "edit", "send_now", "move", "remove" -> "0"
        else -> "H"
    }

    fun contentAdd(chatId: String, text: String): Map<String, Any?> =
        mapOf("chat_id" to chatId, "text" to text)

    /** `desk-chat-queue-add|<mutation_id>|<ts>|<content hash of {chat_id,text}>`. */
    fun signedTextAdd(mutationId: String, ts: Long, chatId: String, text: String): String =
        "desk-chat-queue-add|$mutationId|$ts|${NeedsSigning.contentHash(contentAdd(chatId, text))}"

    fun bodyAdd(text: String, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("text", text).put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /**
     * The signed content of a row action: {chat_id,qid,action}, plus text only when present
     * (edit) and to only when present (move) — exactly the optional fields the body carries,
     * so mc-pi hashing the posted fields gets the same content.
     */
    fun contentAction(chatId: String, qid: String, action: String, text: String?, to: Int?): Map<String, Any?> {
        val m = mutableMapOf<String, Any?>("chat_id" to chatId, "qid" to qid, "action" to action)
        if (text != null) m["text"] = text
        if (to != null) m["to"] = to
        return m
    }

    /** `desk-chat-queue|<mutation_id>|<ts>|<content hash of {chat_id,qid,action,text?,to?}>`. */
    fun signedTextAction(
        mutationId: String, ts: Long, chatId: String, qid: String, action: String, text: String?, to: Int?,
    ): String =
        "desk-chat-queue|$mutationId|$ts|${NeedsSigning.contentHash(contentAction(chatId, qid, action, text, to))}"

    fun bodyAction(action: String, text: String?, to: Int?, mutationId: String, ts: Long, sig: String): JSONObject {
        val b = JSONObject().put("action", action)
        if (text != null) b.put("text", text)
        if (to != null) b.put("to", to)
        return b.put("mutation_id", mutationId).put("ts", ts).put("sig", sig)
    }

    /** Percent-encode anything outside the id shape mc-pi accepts, like [DeskAuto.path]. */
    private fun enc(segment: String): String {
        val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-~"
        val out = StringBuilder()
        for (b in segment.toByteArray(Charsets.UTF_8)) {
            val u = b.toInt() and 0xFF
            val ch = u.toChar()
            if (ch in safe) out.append(ch) else out.append("%%%02X".format(java.util.Locale.ROOT, u))
        }
        return out.toString()
    }

    fun queuePath(chatId: String): String = "/api/desk/chats/${enc(chatId)}/queue"

    fun actionPath(chatId: String, qid: String): String = "/api/desk/chats/${enc(chatId)}/queue/${enc(qid)}"

    /** The commands route; an empty [engine] asks for every engine's commands (no query at all). */
    fun commandsPath(engine: String): String =
        if (engine.isBlank()) "/api/desk/commands" else "/api/desk/commands?engine=${enc(engine.trim())}"
}

/** Pure slash-menu logic for the composer. No Android, unit-tested. */
object DeskCommands {
    /** The menu shows while the composer holds "/name" being typed: a leading slash, no space or newline yet. */
    fun shouldShow(text: String): Boolean =
        text.startsWith("/") && text.drop(1).all { it.isLetterOrDigit() || it == '-' || it == '_' }

    /** Commands whose name starts with what was typed after the slash (case-insensitive), registry order kept. */
    fun filter(commands: List<DeskCommand>, text: String): List<DeskCommand> {
        if (!shouldShow(text)) return emptyList()
        val q = text.drop(1).lowercase()
        return commands.filter { it.name.lowercase().startsWith(q) }
    }

    /** What tapping a command puts in the composer: "/name " when it takes args, else "/name". */
    fun insertText(c: DeskCommand): String = if (c.args.isBlank()) "/${c.name}" else "/${c.name} "

    /** Cursor offset after tapping a command: the end of the inserted text, never after the "/". */
    fun insertCursor(c: DeskCommand): Int = insertText(c).length

    /**
     * True when [text] is a slash command the daemon executes itself (so no user row ever
     * appears for it and a "sending…" pill must not wait for one). With the registry loaded
     * the name must be in it; before it loads, any "/word" shape counts, matching the daemon.
     */
    fun isCommand(commands: List<DeskCommand>, text: String): Boolean {
        val m = Regex("^/([A-Za-z][A-Za-z0-9_-]*)(\\s|$)").find(text.trim()) ?: return false
        val name = m.groupValues[1]
        return commands.isEmpty() || commands.any { it.name.equals(name, ignoreCase = true) }
    }

    /** Composer text after a speech result is appended; the cursor lands at the end. */
    fun appended(current: String, spoken: String): String = when {
        spoken.isBlank() -> current.trimEnd()
        current.isBlank() -> spoken.trim()
        else -> current.trimEnd() + " " + spoken.trim()
    }
}

/** An AUTO toggle attempt: posts [body] with sig "" (tier 0). */
class DeskPreparedAuto(
    val chatId: String, val auto: Boolean, val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskAuto.body(auto, mutationId, ts, sig).toString()
}

/** An org attempt (pin/archive/rename): posts [body] with sig "" (tier 0). */
class DeskPreparedOrg(
    val chatId: String, val pinned: Boolean?, val archived: Boolean?, val title: String?,
    val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskOrg.body(pinned, archived, title, mutationId, ts, sig).toString()
}

/** A queue-add attempt: [body] with sig "" (tier 0) is what is posted. */
class DeskPreparedQueueAdd(
    val chatId: String, val text: String, val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskQueue.bodyAdd(text, mutationId, ts, sig).toString()
}

/** A queue-row action attempt: [body] with sig "" (tier 0) is what is posted. */
class DeskPreparedQueueAction(
    val chatId: String, val qid: String, val action: String, val text: String?, val to: Int?,
    val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskQueue.bodyAction(action, text, to, mutationId, ts, sig).toString()
}

/** A load attempt: [body] with sig "" (tier 0) is what is posted. */
class DeskPreparedLoad(val model: String, val mutationId: String, val ts: Long, val signedText: String) {
    fun body(sig: String): String = DeskLoad.body(model, mutationId, ts, sig).toString()
}

/** A cancel-load attempt: [body] with sig "" (tier 0) is what is sent as DELETE. */
class DeskPreparedCancelLoad(val mutationId: String, val ts: Long, val signedText: String) {
    fun body(sig: String): String = DeskLoad.cancelBody(mutationId, ts, sig).toString()
}

/** A start-chat attempt: [body] with sig "" (tier 0) is what is posted. */
class DeskPreparedFork(
    val chatId: String, val atTurn: Int, val expect: String, val prompt: String,
    val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskFork.body(atTurn, expect, prompt, mutationId, ts, sig).toString()
}

class DeskPrepared(val request: DeskChatRequest, val mutationId: String, val ts: Long, val signedText: String) {
    fun body(sig: String): String = DeskChat.body(request, mutationId, ts, sig).toString()
}

class DeskClient(
    private val transport: NeedsTransport,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    fun fetchEngines(): DeskResult<DeskEngines> = when (val r = exchange("GET", "/api/desk/engines", null)) {
        is DeskResult.Ok -> DeskResult.Ok(DeskParse.engines(r.value))
        else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskEngines>)
    }

    /**
     * One fresh mutation_id per attempt. A failed or cancelled attempt is NOT retried with the same
     * mutation_id: tapping Start again prepares a new attempt (new mutation_id, new ts),
     * so mc-pi never sees one mutation_id carrying two different chats.
     */
    fun prepare(r: DeskChatRequest): DeskPrepared {
        val req = r.normalized()
        val mid = newId(); val ts = nowSec()
        return DeskPrepared(req, mid, ts, DeskChat.signedText(mid, ts, req))
    }

    /** One fresh mutation_id per load attempt, exactly like [prepare]: a retry is a new attempt. */
    fun prepareLoad(model: String): DeskPreparedLoad {
        val m = model.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedLoad(m, mid, ts, DeskLoad.signedText(mid, ts, m))
    }

    fun sendLoad(p: DeskPreparedLoad, sig: String): DeskResult<DeskLoadStatus> =
        when (val r = exchange("POST", "/api/desk/local/load", p.body(sig))) {
            is DeskResult.Ok -> DeskResult.Ok(DeskParse.loadStatus(r.value))
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskLoadStatus>)
        }

    /** One fresh mutation_id per cancel attempt; load and cancel share mc-pi's replay cache. */
    fun prepareCancelLoad(): DeskPreparedCancelLoad {
        val mid = newId(); val ts = nowSec()
        return DeskPreparedCancelLoad(mid, ts, DeskLoad.cancelSignedText(mid, ts))
    }

    fun sendCancelLoad(p: DeskPreparedCancelLoad, sig: String): DeskResult<DeskLoadStatus> =
        when (val r = exchange("DELETE", "/api/desk/local/load", p.body(sig))) {
            is DeskResult.Ok -> DeskResult.Ok(DeskParse.loadStatus(r.value))
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskLoadStatus>)
        }

    fun fetchLoadStatus(): DeskResult<DeskLoadStatus> =
        when (val r = exchange("GET", "/api/desk/local/load", null)) {
            is DeskResult.Ok -> DeskResult.Ok(DeskParse.loadStatus(r.value))
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskLoadStatus>)
        }

    /** One fresh mutation_id per fork attempt; mc-pi's replay cache makes a lost-response retry safe. */
    fun prepareFork(chatId: String, atTurn: Int, expect: String, prompt: String): DeskPreparedFork {
        val id = chatId.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedFork(id, atTurn, expect, prompt, mid, ts,
            DeskFork.signedText(mid, ts, id, atTurn, expect, prompt))
    }

    /**
     * Post one fork. mc-pi already validates the daemon's echo; the app checks it again, so an
     * answer naming the source chat itself (or another turn) is an error, never a shown branch.
     */
    fun sendFork(p: DeskPreparedFork, sig: String): DeskResult<DeskForkResult> =
        when (val r = exchange("POST", DeskFork.path(p.chatId), p.body(sig))) {
            is DeskResult.Ok -> {
                val f = DeskParse.fork(r.value)
                if (f.id.isBlank() || f.id == p.chatId || f.forkOf != p.chatId || f.atTurn != p.atTurn)
                    DeskResult.Error(502, "relay_bad_response", "The PC did not confirm the fork of this chat.")
                else DeskResult.Ok(f)
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskForkResult>)
        }

    fun send(p: DeskPrepared, sig: String): DeskResult<DeskChatCreated> =
        when (val r = exchange("POST", "/api/desk/chats", p.body(sig))) {
            is DeskResult.Ok -> DeskResult.Ok(DeskParse.created(r.value))
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskChatCreated>)
        }

    fun fetchChats(): DeskResult<List<DeskChatSummary>> = when (val r = exchange("GET", "/api/desk/chats", null)) {
        is DeskResult.Ok -> DeskResult.Ok(DeskParse.chats(r.value))
        else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<DeskChatSummary>>)
    }

    /** One fresh mutation_id per toggle attempt, exactly like [prepare]: a retry is a new attempt. */
    fun prepareAuto(chatId: String, auto: Boolean): DeskPreparedAuto {
        val id = chatId.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedAuto(id, auto, mid, ts, DeskAuto.signedText(mid, ts, id, auto))
    }

    /**
     * Post one toggle. mc-pi already validates the daemon's echo; the app checks it again, so a reply
     * about another chat (or the opposite state) is an error, never a shown AUTO state.
     */
    fun sendAuto(p: DeskPreparedAuto, sig: String): DeskResult<DeskAutoState> =
        when (val r = exchange("POST", DeskAuto.path(p.chatId), p.body(sig))) {
            is DeskResult.Ok -> {
                val st = DeskParse.autoState(r.value)
                if (st != null && st.id == p.chatId && st.auto == p.auto) DeskResult.Ok(st)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the requested AUTO state for this chat")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskAutoState>)
        }

    /** One fresh mutation_id per org attempt, exactly like [prepare]: a retry is a new attempt. Title trimmed once, here. */
    fun prepareOrg(chatId: String, pinned: Boolean? = null, archived: Boolean? = null, title: String? = null): DeskPreparedOrg {
        val id = chatId.trim(); val t = title?.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedOrg(id, pinned, archived, t, mid, ts, DeskOrg.signedText(mid, ts, id, pinned, archived, t))
    }

    /**
     * Post one org change. A 2xx whose echo contradicts the request (another chat, the opposite
     * pin/archive, a different title) is an error, never a shown state; fields mc-pi does not
     * echo are reconciled by the next list refresh.
     */
    fun sendOrg(p: DeskPreparedOrg, sig: String): DeskResult<DeskOrgState> =
        when (val r = exchange("POST", DeskOrg.path(p.chatId), p.body(sig))) {
            is DeskResult.Ok -> {
                val st = DeskParse.orgState(r.value)
                val clash = (st.id.isNotBlank() && st.id != p.chatId) ||
                    (p.pinned != null && st.pinned != null && st.pinned != p.pinned) ||
                    (p.archived != null && st.archived != null && st.archived != p.archived) ||
                    (p.title != null && st.title != null && st.title != p.title)
                if (clash) DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the requested change for this chat")
                else DeskResult.Ok(st)
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskOrgState>)
        }

    /** The slash commands for [engine] ("" = all engines). A malformed answer is an error, never an empty menu. */
    fun fetchCommands(engine: String): DeskResult<List<DeskCommand>> =
        when (val r = exchange("GET", DeskQueue.commandsPath(engine), null)) {
            is DeskResult.Ok -> DeskParse.commands(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no command list")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<DeskCommand>>)
        }

    /** One chat's queue. An answer about another chat, or with no queue array, is an error. */
    fun fetchQueue(chatId: String): DeskResult<DeskQueueState> =
        when (val r = exchange("GET", DeskQueue.queuePath(chatId.trim()), null)) {
            is DeskResult.Ok -> queueAnswer(r.value, chatId.trim())
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskQueueState>)
        }

    /** One fresh mutation_id per queue attempt, exactly like [prepare]: a retry is a new attempt. */
    fun prepareQueueAdd(chatId: String, text: String): DeskPreparedQueueAdd {
        val id = chatId.trim(); val t = text.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedQueueAdd(id, t, mid, ts, DeskQueue.signedTextAdd(mid, ts, id, t))
    }

    /** Post one send-or-queue. The answer's queue is the confirmed list; queued=false = it sent at once. */
    fun sendQueueAdd(p: DeskPreparedQueueAdd, sig: String): DeskResult<DeskQueueState> =
        when (val r = exchange("POST", DeskQueue.queuePath(p.chatId), p.body(sig))) {
            is DeskResult.Ok -> queueAnswer(r.value, p.chatId)
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskQueueState>)
        }

    /** One fresh mutation_id per row action, exactly like [prepare]. [text] is trimmed once, here. */
    fun prepareQueueAction(chatId: String, qid: String, action: String, text: String? = null, to: Int? = null): DeskPreparedQueueAction {
        val id = chatId.trim(); val q = qid.trim(); val a = action.trim(); val t = text?.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedQueueAction(id, q, a, t, to, mid, ts, DeskQueue.signedTextAction(mid, ts, id, q, a, t, to))
    }

    /** Post one edit/remove/move/send_now. The answer's queue is the confirmed list after the action. */
    fun sendQueueAction(p: DeskPreparedQueueAction, sig: String): DeskResult<DeskQueueState> =
        when (val r = exchange("POST", DeskQueue.actionPath(p.chatId, p.qid), p.body(sig))) {
            is DeskResult.Ok -> queueAnswer(r.value, p.chatId)
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskQueueState>)
        }

    /** A queue answer is only trusted when it names the chat asked about and carries a queue array. */
    private fun queueAnswer(j: JSONObject, chatId: String): DeskResult<DeskQueueState> {
        val st = DeskParse.queueState(j)
        return if (st != null && st.id == chatId) DeskResult.Ok(st)
        else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the queue for this chat")
    }

    // ------------------------------------------------------------ routines

    fun fetchRoutines(): DeskResult<List<DeskRoutine>> =
        when (val r = exchange("GET", "/api/desk/routines", null)) {
            is DeskResult.Ok -> DeskRoutineParse.routines(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no routine list")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<DeskRoutine>>)
        }

    fun fetchRoutineTemplates(): DeskResult<List<DeskRoutine>> =
        when (val r = exchange("GET", "/api/desk/routines/templates", null)) {
            is DeskResult.Ok -> DeskRoutineParse.templates(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no template list")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<DeskRoutine>>)
        }

    /** One routine's run history; an answer with no runs array is an error, never "no runs yet". */
    fun fetchRoutineRuns(id: String): DeskResult<List<DeskRoutineRun>> =
        when (val r = exchange("GET", DeskRoutines.runsPath(id.trim()), null)) {
            is DeskResult.Ok -> DeskRoutineParse.runs(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no run list")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<DeskRoutineRun>>)
        }

    /** One fresh mutation_id per routine attempt, exactly like [prepare]: a retry is a new attempt. */
    fun prepareRoutine(action: String, path: String, method: String, content: Map<String, Any?>,
                       bodyContent: Map<String, Any?> = content): DeskPreparedRoutine {
        val mid = newId(); val ts = nowSec()
        return DeskPreparedRoutine(action, path, method, content, mid, ts,
            DeskRoutines.signedText(action, mid, ts, content), bodyContent)
    }

    fun prepareRoutineCreate(r: DeskRoutineRequest): DeskPreparedRoutine =
        prepareRoutine("create", "/api/desk/routines", "POST", DeskRoutines.contentCreate(r.normalized()))

    /** Partial update (PUT): signs the fields plus routine_id, posts only the fields. */
    fun prepareRoutineUpdate(id: String, fields: Map<String, Any?>): DeskPreparedRoutine {
        val rid = id.trim()
        return prepareRoutine("update", DeskRoutines.routinePath(rid), "PUT",
            fields + ("routine_id" to rid), bodyContent = fields)
    }

    fun prepareRoutineFromTemplate(template: String): DeskPreparedRoutine =
        prepareRoutine("from-template", "/api/desk/routines/from-template", "POST",
            mapOf("template" to template.trim()))

    /** enable/disable/run/dry-run/delete: no content fields are posted, routine_id (+action) is signed. */
    fun prepareRoutineAction(id: String, action: String): DeskPreparedRoutine {
        val rid = id.trim()
        return when (action) {
            "delete" -> prepareRoutine(action, DeskRoutines.routinePath(rid), "DELETE",
                mapOf("routine_id" to rid), bodyContent = emptyMap())
            else -> prepareRoutine(action, DeskRoutines.actionPath(rid, action), "POST",
                mapOf("routine_id" to rid, "action" to action), bodyContent = emptyMap())
        }
    }

    /** Post a create/from-template/enable/disable: the answer must be the routine itself. */
    fun sendRoutine(p: DeskPreparedRoutine, sig: String): DeskResult<DeskRoutine> =
        when (val r = exchange(p.method, p.path, p.body(sig))) {
            is DeskResult.Ok -> DeskRoutineParse.routine(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi did not return the routine")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskRoutine>)
        }

    /** Post a run/dry-run: the answer must name this routine (started and/or the run). */
    fun sendRoutineRun(p: DeskPreparedRoutine, id: String, sig: String): DeskResult<DeskRoutineStarted> =
        when (val r = exchange(p.method, p.path, p.body(sig))) {
            is DeskResult.Ok -> DeskRoutineParse.started(r.value, id.trim())?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the run for this routine")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskRoutineStarted>)
        }

    /** Post a delete: the answer must confirm this routine is deleted. */
    fun sendRoutineDelete(p: DeskPreparedRoutine, id: String, sig: String): DeskResult<Boolean> =
        when (val r = exchange(p.method, p.path, p.body(sig))) {
            is DeskResult.Ok ->
                if (((r.value.opt("id") as? String) ?: "") == id.trim() && r.value.opt("deleted") == true)
                    DeskResult.Ok(true)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the delete")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<Boolean>)
        }

    /** The agents overview. A malformed answer is an error, never "no agents". */
    fun fetchAgents(): DeskResult<DeskAgentsState> =
        when (val r = exchange("GET", "/api/desk/agents", null)) {
            is DeskResult.Ok -> DeskAgentsParse.agents(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no agents overview")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskAgentsState>)
        }

    /** One fresh mutation_id per kill-switch attempt, exactly like [prepare]. */
    fun prepareKillSwitch(on: Boolean): DeskPreparedKillSwitch {
        val mid = newId(); val ts = nowSec()
        return DeskPreparedKillSwitch(on, mid, ts, DeskAgents.signedText(mid, ts, on))
    }

    /**
     * Post one kill-switch flip (tier H: [sig] is the fingerprint signature). The answer must
     * confirm the requested state (kill_switch/on echo, or ok=true); the opposite state, or
     * silence, is an error, never a shown switch position.
     */
    fun sendKillSwitch(p: DeskPreparedKillSwitch, sig: String): DeskResult<Boolean> =
        when (val r = exchange("POST", "/api/desk/agents/kill-switch", p.body(sig))) {
            is DeskResult.Ok -> {
                val echoed = DeskAgentsParse.killSwitch(r.value)
                if (echoed == p.on || (echoed == null && r.value.opt("ok") == true)) DeskResult.Ok(p.on)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the kill switch state")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<Boolean>)
        }

    /** The offload hosts card. A malformed answer is an error, never "seamless, no hosts". */
    fun fetchOffload(): DeskResult<DeskOffloadState> =
        when (val r = exchange("GET", "/api/desk/offload", null)) {
            is DeskResult.Ok -> DeskOffloadParse.state(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no offload visibility")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskOffloadState>)
        }

    /** One fresh mutation_id per apply attempt, exactly like [prepare]. Reason trimmed once, here. */
    fun prepareOffload(profile: String, execute: Boolean, reason: String = "from phone"): DeskPreparedOffload {
        val p = profile.trim(); val r = reason.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedOffload(p, r, execute, mid, ts, DeskOffload.signedText(mid, ts, p, r, execute))
    }

    /**
     * Post one apply (dry-run unless [DeskPreparedOffload.execute]). mc-pi already
     * validates the daemon's echo; the app checks it again, so an answer about
     * another profile (or a flipped dry_run) is an error, never a shown state.
     */
    fun sendOffload(p: DeskPreparedOffload, sig: String): DeskResult<DeskOffloadExecution> =
        when (val r = exchange("POST", "/api/desk/offload/apply", p.body(sig))) {
            is DeskResult.Ok -> DeskOffloadParse.execution(r.value, p.profile, p.execute)
                ?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the offload profile")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskOffloadExecution>)
        }

    private fun exchange(method: String, path: String, body: String?): DeskResult<JSONObject> = try {
        val r = transport.send(method, path, body)
        DeskErrors.map(r.status, r.json)
    } catch (e: IOException) {
        DeskResult.Offline("Pi not reachable (home Wi-Fi or VPN?)")
    } catch (e: ApiError) {
        if (e.code == 0) DeskResult.Offline(e.message ?: "Pi not reachable") else DeskResult.Error(e.code, "", e.message ?: "")
    }
}

// ------------------------------------------------------------------------------------------------ routines

/**
 * One routine step as the daemon reports it. [type] is e.g. "script" / "ai"; [command] is set for a
 * script step, [prompt] for an AI step (the other stays ""). Unknown daemon fields never reach here:
 * mc-pi whitelists step keys, and this parse reads only these.
 */
class DeskRoutineStep(val type: String, val name: String, val command: String, val prompt: String) {
    /** The one line the UI shows for the step: its command, else its prompt, else its name/type. */
    fun label(): String = command.ifBlank { prompt }.ifBlank { name }.ifBlank { type }
}

/**
 * One routine (also a template row: same shape plus [description], shipped disabled).
 * [lastRun]/[nextRun] are RFC3339 or "" when the daemon sent none; [lastStatus] "" = never ran.
 * [notify] is the daemon's raw value as text ("true"/"false"/a mode word, "" when absent).
 */
class DeskRoutine(
    val id: String, val name: String, val schedule: String, val timezone: String,
    val steps: List<DeskRoutineStep>, val enabled: Boolean, val overlap: String, val missed: String,
    val notify: String, val lastRun: String, val nextRun: String, val lastStatus: String,
    val description: String = "",
    /** Secret-scan warnings from the daemon on create/update (stored as given, never silent). */
    val warnings: List<String> = emptyList(),
) {
    fun withEnabled(e: Boolean) = DeskRoutine(id, name, schedule, timezone, steps, e, overlap, missed,
        notify, lastRun, nextRun, lastStatus, description, warnings)
    /** True when the last run failed (the same set mc-pi's routine_alerts uses). */
    fun failed(): Boolean = lastStatus.lowercase() in DeskRoutines.FAILED
}

/** One step result inside a run. */
class DeskRoutineRunStep(val name: String, val status: String, val summary: String, val error: String)

/** One routine run from the history. [started]/[finished] RFC3339 or "". */
class DeskRoutineRun(
    val id: String, val routineId: String, val started: String, val finished: String,
    val status: String, val summary: String, val steps: List<DeskRoutineRunStep>,
)

/** The answer of POST run/dry-run: the run when the daemon returned one, else just started=true. */
class DeskRoutineStarted(val id: String, val started: Boolean, val run: DeskRoutineRun?)

/**
 * What the create form sends: one step, either a script [command] or an AI [prompt] (exactly one
 * non-blank). [schedule] is a cron string (a preset from [DeskRoutines.PRESETS] or typed).
 */
class DeskRoutineRequest(
    val name: String, val schedule: String, val timezone: String,
    val command: String, val prompt: String, val enabled: Boolean = true,
) {
    fun normalized() = DeskRoutineRequest(name.trim(), schedule.trim(), timezone.trim(),
        command.trim(), prompt.trim(), enabled)
}

/**
 * Routines over the mc-pi relay (pi/desk_hub.py): reads are app-bearer only; every mutation is
 * tier 0 (no fingerprint, sig "" — create/update/delete included, never H; tiers.routine_tier).
 * Signed texts (the mutation envelope, like the queue ops):
 *   desk-routine-<action>|<mutation_id>|<ts>|<content hash>
 * action: create|update|delete|run|dry-run|enable|disable|from-template; content is exactly the
 * forwarded fields (update/delete/run/... also carry routine_id, run/... also action), so mc-pi
 * hashing the posted fields gets the same content. THE one place these texts are built.
 */
object DeskRoutines {
    val ACTIONS = listOf("create", "update", "delete", "run", "dry-run", "enable", "disable", "from-template")
    val FAILED = setOf("failed", "error", "timeout", "timed_out", "parked", "interrupted")

    /** Schedule presets for the create form: label key -> cron. The form also allows a typed cron. */
    val PRESETS = listOf(
        "daily-7" to "0 7 * * *",
        "weekdays-7" to "0 7 * * 1-5",
        "daily-22" to "0 22 * * *",
        "hourly" to "0 * * * *",
        "weekly-mon-7" to "0 7 * * 1",
    )

    fun tier(action: String): String = if (action in ACTIONS) "0" else "H"

    /** The step the create form forwards: script+command or ai+prompt, never both, never neither. */
    fun stepOf(r: DeskRoutineRequest): Map<String, Any?> =
        if (r.command.isNotBlank()) mapOf("type" to "script", "command" to r.command)
        else mapOf("type" to "ai", "prompt" to r.prompt)

    /** The signed/forwarded content of a create. */
    fun contentCreate(r: DeskRoutineRequest): Map<String, Any?> = mapOf(
        "name" to r.name, "schedule" to r.schedule, "timezone" to r.timezone,
        "steps" to listOf(stepOf(r)), "enabled" to r.enabled,
    )

    fun signedText(action: String, mutationId: String, ts: Long, content: Map<String, Any?>): String =
        "desk-routine-$action|$mutationId|$ts|${NeedsSigning.contentHash(content)}"

    /** The posted body: the content fields, byte for byte, plus mutation_id / ts / sig. */
    fun body(content: Map<String, Any?>, mutationId: String, ts: Long, sig: String): JSONObject {
        val b = JSONObject()
        for ((k, v) in content) b.put(k, jsonOf(v))
        return b.put("mutation_id", mutationId).put("ts", ts).put("sig", sig)
    }

    private fun jsonOf(v: Any?): Any = when (v) {
        is Map<*, *> -> JSONObject().also { o -> for ((k, x) in v) o.put(k as String, jsonOf(x)) }
        is List<*> -> JSONArray().also { a -> for (x in v) a.put(jsonOf(x)) }
        else -> v ?: JSONObject.NULL
    }

    /** Percent-encode anything outside the id shape mc-pi accepts, like [DeskAuto.path]. */
    private fun enc(segment: String): String {
        val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-~"
        val out = StringBuilder()
        for (b in segment.toByteArray(Charsets.UTF_8)) {
            val u = b.toInt() and 0xFF
            val ch = u.toChar()
            if (ch in safe) out.append(ch) else out.append("%%%02X".format(java.util.Locale.ROOT, u))
        }
        return out.toString()
    }

    fun routinePath(id: String): String = "/api/desk/routines/${enc(id)}"
    fun actionPath(id: String, action: String): String = "/api/desk/routines/${enc(id)}/$action"
    fun runsPath(id: String): String = "/api/desk/routines/${enc(id)}/runs"

    /** Why this create request must not be sent yet, or null. mc-pi re-validates everything. */
    fun validate(r: DeskRoutineRequest): String? = when {
        r.name.isBlank() -> "name"
        r.schedule.isBlank() -> "schedule"
        r.command.isBlank() == r.prompt.isBlank() -> "step"   // exactly one of command/prompt
        else -> null
    }
}

object DeskRoutineParse {
    private fun step(j: JSONObject): DeskRoutineStep = DeskRoutineStep(
        type = ((j.opt("type") as? String) ?: (j.opt("kind") as? String) ?: "").take(40),
        name = ((j.opt("name") as? String) ?: "").take(200),
        command = ((j.opt("command") as? String) ?: (j.opt("cmd") as? String)
            ?: (j.opt("script") as? String) ?: "").take(4000),
        prompt = ((j.opt("prompt") as? String) ?: (j.opt("prompt_template") as? String)
            ?: (j.opt("text") as? String) ?: "").take(4000),
    )

    /** One routine/template row, or null without a usable id. Wrong-typed fields parse to ""/false. */
    fun routine(j: JSONObject): DeskRoutine? {
        val id = ((j.opt("id") as? String) ?: "").take(200)
        if (id.isBlank()) return null
        val steps = (j.opt("steps") as? JSONArray)?.let { a ->
            (0 until minOf(a.length(), 20)).mapNotNull { a.optJSONObject(it) }.map { step(it) }
        } ?: emptyList()
        val notify = when (val n = j.opt("notify")) {
            is Boolean -> n.toString()
            is String -> n.take(40)
            else -> ""
        }
        fun s(k: String, cap: Int = 200) = ((j.opt(k) as? String) ?: "").take(cap)
        return DeskRoutine(
            id = id, name = s("name"), schedule = s("schedule"), timezone = s("timezone", 80),
            steps = steps, enabled = j.opt("enabled") == true,
            overlap = s("overlap", 40), missed = s("missed", 40), notify = notify,
            lastRun = s("last_run", 40), nextRun = s("next_run", 40), lastStatus = s("last_status", 40),
            description = s("description", 400),
            warnings = (j.opt("warnings") as? JSONArray)?.let { a ->
                (0 until minOf(a.length(), 5)).mapNotNull { a.opt(it) as? String }
                    .map { it.take(300) }.filter { it.isNotBlank() }
            } ?: emptyList(),
        )
    }

    /** The list answer, or null when malformed (no routines array): never a confirmed empty list. */
    fun routines(j: JSONObject): List<DeskRoutine>? {
        val arr = j.opt("routines") as? JSONArray ?: return null
        return (0 until minOf(arr.length(), 100)).mapNotNull { arr.optJSONObject(it) }
            .mapNotNull { routine(it) }.distinctBy { it.id }
    }

    fun templates(j: JSONObject): List<DeskRoutine>? {
        val arr = j.opt("templates") as? JSONArray ?: return null
        return (0 until minOf(arr.length(), 32)).mapNotNull { arr.optJSONObject(it) }
            .mapNotNull { routine(it) }.distinctBy { it.id }
    }

    fun run(j: JSONObject): DeskRoutineRun {
        fun s(k: String, cap: Int = 200) = ((j.opt(k) as? String) ?: "").take(cap)
        val steps = (j.opt("steps") as? JSONArray)?.let { a ->
            (0 until minOf(a.length(), 20)).mapNotNull { a.optJSONObject(it) }.map { st ->
                DeskRoutineRunStep(
                    name = ((st.opt("name") as? String) ?: "").take(200),
                    status = ((st.opt("status") as? String) ?: "").take(40),
                    summary = ((st.opt("summary") as? String) ?: "").take(4000),
                    error = ((st.opt("error") as? String) ?: "").take(1000),
                )
            }
        } ?: emptyList()
        return DeskRoutineRun(s("id"), s("routine_id"), s("started", 40), s("finished", 40),
            s("status", 40), s("summary", 4000), steps)
    }

    /** The runs answer, or null when malformed (no runs array). */
    fun runs(j: JSONObject): List<DeskRoutineRun>? {
        val arr = j.opt("runs") as? JSONArray ?: return null
        return (0 until minOf(arr.length(), 50)).mapNotNull { arr.optJSONObject(it) }.map { run(it) }
    }

    /** The run/dry-run answer: {id, started} or {id, run}; null when it names another routine. */
    fun started(j: JSONObject, id: String): DeskRoutineStarted? {
        if (((j.opt("id") as? String) ?: "") != id) return null
        val run = (j.opt("run") as? JSONObject)?.let { run(it) }
        return DeskRoutineStarted(id, started = run != null || j.opt("started") == true, run = run)
    }
}

/** A routine mutation attempt: [body] with sig "" (tier 0) is what is posted. */
class DeskPreparedRoutine(
    val action: String, val path: String, val method: String,
    val content: Map<String, Any?>, val mutationId: String, val ts: Long, val signedText: String,
    /** What is actually posted (without the envelope). Action/delete sign routine_id (+action)
     *  but post no content fields: mc-pi refuses unknown body fields there. */
    val bodyContent: Map<String, Any?> = content,
) {
    fun body(sig: String): String = DeskRoutines.body(bodyContent, mutationId, ts, sig).toString()
}

// ------------------------------------------------------------------------------------------------ agents (round 2)

/** One queued agent job. [reasonDetail] is mc-pi's own why-line; [blockedBy] names what it waits on. */
class DeskAgentQueueItem(
    val id: String, val agent: String, val title: String, val chatId: String, val state: String,
    val reason: String, val reasonDetail: String, val blockedBy: String, val createdAt: String,
)

/** One running agent job/session. */
class DeskAgentRunning(
    val id: String, val agent: String, val title: String, val chatId: String,
    val state: String, val startedAt: String,
)

/**
 * One agent card: running/queued counts and today's usage against its daily cap.
 * A null count/usage/cap means mc-pi did not report it (shown as not reported, never 0).
 */
class DeskAgentCard(
    val name: String, val running: Int?, val queued: Int?,
    val usedToday: Int?, val dailyCap: Int?,
)

/**
 * GET /api/desk/agents as the Agents screen shows it. [killSwitch] null = mc-pi did not say
 * (never read as off). [usedToday]/[dailyCap] are the fleet totals when reported.
 */
class DeskAgentsState(
    val queue: List<DeskAgentQueueItem>, val running: List<DeskAgentRunning>,
    val cards: List<DeskAgentCard>, val sessionsCount: Int,
    val killSwitch: Boolean?, val generatedAt: String,
    val usedToday: Int?, val dailyCap: Int?,
    val queueTotal: Int?, val runningTotal: Int?,
)

private fun JSONObject.firstStr(vararg keys: String): String {
    for (k in keys) {
        val v = strStrict(k)
        if (v.isNotBlank()) return v
    }
    return ""
}

/** First whole, non-negative number among [keys]; "3"/3.5/true/absent stay null (never invented). */
private fun JSONObject.agentInt(vararg keys: String): Int? {
    for (k in keys) {
        val n = (opt(k) as? Number)?.toDouble() ?: continue
        if (n.isFinite() && n % 1.0 == 0.0 && n in 0.0..1_000_000.0) return n.toInt()
    }
    return null
}

/** blocked_by as text: a string, a list of names/objects, or one object; anything else is "". */
private fun JSONObject.blockedByText(): String = when (val v = opt("blocked_by")) {
    is String -> v.take(300)
    is JSONArray -> (0 until minOf(v.length(), 8)).mapNotNull { i ->
        when (val e = v.opt(i)) {
            is String -> e
            is JSONObject -> e.firstStr("name", "agent", "id", "title")
            else -> null
        }?.takeIf { it.isNotBlank() }
    }.joinToString(", ")
    is JSONObject -> v.firstStr("name", "agent", "id", "title")
    else -> ""
}

/**
 * Agents over the mc-pi relay (round 2). Reads are app-bearer only; the kill switch is
 * tier H (fingerprint, like key registration): stopping every agent is exactly the kind
 * of switch Filip kept the fingerprint for. Signed text:
 *   desk-kill-switch|<mutation_id>|<ts>|<content hash of {on}>
 * THE one place this text is built.
 */
object DeskAgents {
    fun tier(): String = "H"

    fun content(on: Boolean): Map<String, Any?> = mapOf("on" to on)

    fun signedText(mutationId: String, ts: Long, on: Boolean): String =
        "desk-kill-switch|$mutationId|$ts|${NeedsSigning.contentHash(content(on))}"

    fun body(on: Boolean, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("on", on).put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /** "12 / 100 today", or honest not-reported wording; never a made-up 0 or cap. */
    fun usageText(usedToday: Int?, dailyCap: Int?): String = when {
        usedToday != null && dailyCap != null -> "$usedToday / $dailyCap today"
        usedToday != null -> "$usedToday today · daily cap not reported"
        dailyCap != null -> "usage not reported · daily cap $dailyCap"
        else -> "usage not reported"
    }

    /** The queue row's why-line: mc-pi's detail first, else its reason code in words, plus the blocker. */
    fun whyText(item: DeskAgentQueueItem): String {
        val why = item.reasonDetail.ifBlank { item.reason.replace('_', ' ').trim() }
        return listOf(why, if (item.blockedBy.isBlank()) "" else "blocked by ${item.blockedBy}")
            .filter { it.isNotBlank() }.joinToString(" · ")
            .ifBlank { "waiting — mc-pi gave no reason" }
    }
}

object DeskAgentsParse {
    /** kill_switch as a bool or {on:bool}, or a bare on:bool; anything else is null (unknown). */
    fun killSwitch(j: JSONObject): Boolean? = when (val v = j.opt("kill_switch")) {
        is Boolean -> v
        is JSONObject -> v.opt("on") as? Boolean
        else -> j.opt("on") as? Boolean
    }

    /**
     * The agents answer, or null when it is not one (no queue/running/sessions array and no
     * counts/caps/kill_switch): an old Pi's 404 body or a malformed answer must never read
     * as "no agents, kill switch off". Present-but-wrong-typed arrays are malformed too.
     * Field aliases are read strictly (real strings/whole numbers only), lists capped.
     */
    fun agents(j: JSONObject): DeskAgentsState? {
        for (k in listOf("queue", "running", "sessions")) {
            if (j.has(k) && !j.isNull(k) && j.opt(k) !is JSONArray) return null
        }
        val hasShape = listOf("queue", "running", "sessions").any { j.opt(it) is JSONArray } ||
            j.opt("counts") is JSONObject || j.opt("caps") is JSONObject || killSwitch(j) != null
        if (!hasShape) return null

        val queue = rows(j.optJSONArray("queue")).map { q ->
            DeskAgentQueueItem(
                id = q.firstStr("id", "job_id", "qid", "mutation_id"),
                agent = q.firstStr("agent", "bot", "engine", "name", "target"),
                title = q.firstStr("title", "task", "label", "summary", "prompt", "kind", "type"),
                chatId = q.firstStr("chat_id", "session_id"),
                state = q.firstStr("state", "status"),
                reason = q.firstStr("reason"),
                reasonDetail = q.firstStr("reason_detail", "detail", "why"),
                blockedBy = q.blockedByText(),
                createdAt = q.firstStr("created_at", "queued_at", "enqueued_at", "since"),
            )
        }
        val running = rows(j.optJSONArray("running")).map { r ->
            DeskAgentRunning(
                id = r.firstStr("id", "job_id", "session_id", "chat_id"),
                agent = r.firstStr("agent", "bot", "engine", "name", "target"),
                title = r.firstStr("title", "task", "label", "summary", "prompt", "kind", "type"),
                chatId = r.firstStr("chat_id", "session_id"),
                state = r.firstStr("state", "status"),
                startedAt = r.firstStr("started_at", "started", "since", "created_at"),
            )
        }
        val sessions = rows(j.optJSONArray("sessions"))
        val counts = j.opt("counts") as? JSONObject
        val caps = j.opt("caps") as? JSONObject
        // Per-agent usage/cap maps: numeric entries whose key is not a fleet-total word.
        val totalKeys = setOf("running", "queued", "waiting", "queue", "used_today", "daily_used",
            "usage_today", "used", "usage", "daily_cap", "daily", "daily_limit", "cap", "limit", "sessions", "total")
        fun perAgent(o: JSONObject?): Map<String, Int> {
            if (o == null) return emptyMap()
            val out = mutableMapOf<String, Int>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.lowercase() in totalKeys) continue
                o.agentInt(k)?.let { out[k] = it }
            }
            return out
        }
        val usedByAgent = perAgent(counts)
        val capByAgent = perAgent(caps)

        // Cards: one per agent named by sessions, the queue, the running list, or usage/cap maps.
        val names = LinkedHashSet<String>()
        sessions.forEach { it.firstStr("agent", "bot", "engine", "name").takeIf { n -> n.isNotBlank() }?.let(names::add) }
        queue.forEach { it.agent.takeIf { n -> n.isNotBlank() }?.let(names::add) }
        running.forEach { it.agent.takeIf { n -> n.isNotBlank() }?.let(names::add) }
        names.addAll(usedByAgent.keys); names.addAll(capByAgent.keys)

        val cards = names.map { name ->
            val mine = sessions.filter { it.firstStr("agent", "bot", "engine", "name") == name }
            // A summary row carries counts; a plain session row counts as one running/queued.
            val sessRunning = mine.mapNotNull { it.agentInt("running", "running_count") }.maxOrNull()
                ?: mine.count { it.firstStr("state", "status").lowercase() in setOf("working", "running", "busy") }
                    .takeIf { mine.isNotEmpty() }
            val sessQueued = mine.mapNotNull { it.agentInt("queued", "queued_count", "waiting") }.maxOrNull()
                ?: mine.count { it.firstStr("state", "status").lowercase() in setOf("queued", "waiting") }
                    .takeIf { mine.isNotEmpty() }
            val listRunning = running.count { it.agent == name }.takeIf { running.isNotEmpty() }
            val listQueued = queue.count { it.agent == name }.takeIf { queue.isNotEmpty() }
            DeskAgentCard(
                name = name,
                running = listOfNotNull(sessRunning, listRunning).maxOrNull(),
                queued = listOfNotNull(sessQueued, listQueued).maxOrNull(),
                usedToday = mine.mapNotNull { it.agentInt("used_today", "usage_today", "daily_used", "used", "usage") }.maxOrNull()
                    ?: usedByAgent[name],
                dailyCap = mine.mapNotNull { it.agentInt("daily_cap", "cap", "limit", "daily_limit") }.maxOrNull()
                    ?: capByAgent[name],
            )
        }.sortedWith(
            compareByDescending<DeskAgentCard> { it.running ?: -1 }
                .thenByDescending { it.queued ?: -1 }
                .thenBy { it.name.lowercase() },
        )

        val generated = when (val g = j.opt("generated_at")) {
            is String -> g.take(64)
            is Number -> g.toString()
            else -> ""
        }
        return DeskAgentsState(
            queue = queue, running = running, cards = cards, sessionsCount = sessions.size,
            killSwitch = killSwitch(j), generatedAt = generated,
            usedToday = counts?.agentInt("used_today", "daily_used", "usage_today", "used", "usage"),
            dailyCap = caps?.agentInt("daily_cap", "daily", "daily_limit", "cap", "limit"),
            queueTotal = counts?.agentInt("queued", "queue", "waiting"),
            runningTotal = counts?.agentInt("running"),
        )
    }

    private fun rows(a: JSONArray?): List<JSONObject> =
        if (a == null) emptyList()
        else (0 until minOf(a.length(), 100)).mapNotNull { a.optJSONObject(it) }
}

/** One host on the Offload card. RAM/chats are only shown when [ramKnown]/[chatsKnown]. */
class DeskOffloadHost(
    val name: String, val online: Boolean,
    val ramTotalMb: Int, val ramFreeMb: Int, val ramKnown: Boolean,
    val chatsTotal: Int, val chatsWorking: Int, val chatsKnown: Boolean,
    val aiMode: Boolean, val error: String,
)

/** One essential/pausable catalog row. */
class DeskOffloadService(
    val name: String, val tier: String, val reason: String,
    val inGaming: String, val inEssential: String,
)

/** One plan/execution step. Plan steps carry [order]/[target], execution steps [status]. */
class DeskOffloadStep(
    val order: Int, val action: String, val target: String,
    val detail: String, val status: String,
)

/** GET /api/desk/offload as the hosts card shows it. */
class DeskOffloadState(
    val profile: String, val offloadMode: String,
    val decidedHost: String, val decidedReason: String,
    val hosts: List<DeskOffloadHost>,
    val ramFreedMb: Int, val ramFreedKnown: Boolean,
    val services: List<DeskOffloadService>,
    val planToSeamless: List<DeskOffloadStep>,
    val runningWhere: Map<String, String> = emptyMap(),
) {
    fun host(name: String): DeskOffloadHost? = hosts.firstOrNull { it.name == name }
}

/**
 * The answer of POST /api/desk/offload/apply. [phase] dry_run|done|partial|
 * failed_rolled_back|rollback_incomplete; [error] "" when none. A failed
 * execution still arrives here (200 + phase/error), never as a fake ok.
 */
class DeskOffloadExecution(
    val profile: String, val fromProfile: String, val phase: String,
    val dryRun: Boolean, val executed: Boolean,
    val movedCount: Int, val queuedCount: Int,
    val pausedServices: List<String>, val skipped: List<String>,
    val notes: List<String> = emptyList(),
    val topRam: List<Pair<String, Int>> = emptyList(),
    val estRamFreedMb: Int = 0, val hibernatedCount: Int = 0,
    val movedByAgent: Map<String, Int> = emptyMap(),
    val stoppedLocalModel: String,
    val ramBeforeMb: Int, val ramAfterMb: Int, val ramKnown: Boolean, val ramFreedMb: Int,
    val steps: List<DeskOffloadStep>, val error: String,
) {
    val failed: Boolean get() = phase == "failed_rolled_back" || phase == "rollback_incomplete"
}

/**
 * Offload over the mc-pi relay (hosts card, variant A). The read is app-bearer
 * only; applying a profile is tier 0 (no fingerprint, sig "" — a profile change
 * is everyday like a PC mode change, reversible with daemon rollback, and the
 * app's dry-run preview + confirm is the gate; the bots kill switch stays tier
 * H because it pauses/resumes every bot at once). Dry-run is the default:
 * execute is explicit in the signed content. Signed text:
 *   desk-offload-apply|<mutation_id>|<ts>|<content hash of {profile,reason,execute}>
 * THE one place this text is built.
 */
object DeskOffload {
    val PROFILES = listOf("seamless", "essential", "gaming")
    val PHASES = listOf("dry_run", "running", "done", "partial", "failed_rolled_back", "rollback_incomplete")

    fun tier(profile: String, execute: Boolean): String =
        if (profile in PROFILES) "0" else "H"

    fun profileLabel(profile: String): String = when (profile) {
        "seamless" -> "Seamless"
        "essential" -> "Full performance — local model"
        "gaming" -> "Gaming"
        else -> profile
    }

    /** What the confirm dialog promises, per profile. Restore is one tap back to Seamless. */
    fun profileBlurb(profile: String): String = when (profile) {
        "essential" -> "Everything to laptop, max RAM for local model. Paused work runs on the laptop or queues; nothing breaks."
        "gaming" -> "Everything to laptop, local AI stopped for the game. Paused work runs on the laptop or queues."
        else -> "Offloads to laptop, you notice nothing. Resumes everything Full performance/Gaming paused."
    }

    fun content(profile: String, reason: String, execute: Boolean): Map<String, Any?> =
        mapOf("profile" to profile, "reason" to reason, "execute" to execute)

    fun signedText(mutationId: String, ts: Long, profile: String, reason: String, execute: Boolean): String =
        "desk-offload-apply|$mutationId|$ts|${NeedsSigning.contentHash(content(profile, reason, execute))}"

    fun body(profile: String, reason: String, execute: Boolean, mutationId: String, ts: Long, sig: String): JSONObject =
        JSONObject().put("profile", profile).put("reason", reason).put("execute", execute)
            .put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /** 6348 -> "6.2", 32768 -> "32". */
    fun gbText(mb: Int): String {
        val gb = mb / 1024.0
        val s = String.format(java.util.Locale.US, "%.1f", gb)
        return if (s.endsWith(".0")) s.dropLast(2) else s
    }

    /** "RAM free 6.2 / 32 GB", or honest not-reported wording; never a made-up 0. */
    fun ramText(h: DeskOffloadHost): String = when {
        !h.ramKnown -> "RAM not reported"
        h.ramTotalMb > 0 -> "RAM free ${gbText(h.ramFreeMb)} / ${gbText(h.ramTotalMb)} GB"
        else -> "RAM free ${gbText(h.ramFreeMb)} GB"
    }

    /** Used fraction for the RAM bar, or null when total/free were not both reported. */
    fun ramUsedFraction(h: DeskOffloadHost): Float? =
        if (h.ramKnown && h.ramTotalMb > 0)
            (1f - h.ramFreeMb.toFloat() / h.ramTotalMb.toFloat()).coerceIn(0f, 1f)
        else null

    /** "Chats here: 3 working · 12 idle", or not-reported wording. */
    fun chatsText(h: DeskOffloadHost): String =
        if (!h.chatsKnown) "Chats not reported"
        else "Chats here: ${h.chatsWorking} working · ${maxOf(0, h.chatsTotal - h.chatsWorking)} idle"

    /** "RAM freed since Essential-only started: 1.8 GB (measured)", or "" when unknown/seamless. */
    fun freedText(s: DeskOffloadState): String = when {
        !s.ramFreedKnown || s.profile == "seamless" -> ""
        s.ramFreedMb >= 0 ->
            "RAM freed since ${profileLabel(s.profile)} started: ${gbText(s.ramFreedMb)} GB (measured)"
        else ->
            "RAM free change since ${profileLabel(s.profile)} started: -${gbText(-s.ramFreedMb)} GB (measured)"
    }

    /** The execution's RAM line: estimate in preview, measured + 0-explanation in result. */
    fun executionRamText(e: DeskOffloadExecution): String = when {
        e.dryRun && e.estRamFreedMb > 0 ->
            "Estimated RAM freed: at least ~${e.estRamFreedMb} MB from build daemons, plus pausing/moving (measured after)"
        e.dryRun || !e.ramKnown -> ""
        e.ramFreedMb > 0 -> "PC RAM freed ${gbText(e.ramFreedMb)} GB (measured, " +
            "${gbText(e.ramBeforeMb)} → ${gbText(e.ramAfterMb)} GB free)"
        e.ramFreedMb == 0 -> "PC RAM freed 0 GB (measured, ${gbText(e.ramBeforeMb)} → " +
            "${gbText(e.ramAfterMb)} GB free) — kill switches/gates stop future work and " +
            "nothing heavy was running, so 0 now is expected; the RAM stays free for the local model"
        else -> "PC RAM free ${gbText(e.ramBeforeMb)} → ${gbText(e.ramAfterMb)} GB (measured)"
    }
}

object DeskOffloadParse {
    /** A whole number in [lo, hi]; "3"/3.5/true/absent stay 0 (mc-pi already bounded it). */
    private fun JSONObject.intIn(k: String, lo: Int, hi: Int): Int {
        val n = (opt(k) as? Number)?.toDouble() ?: return 0
        return if (n.isFinite() && n % 1.0 == 0.0 && n in lo.toDouble()..hi.toDouble()) n.toInt() else 0
    }

    private fun steps(a: JSONArray?): List<DeskOffloadStep> =
        if (a == null) emptyList()
        else (0 until minOf(a.length(), 16)).mapNotNull { a.optJSONObject(it) }
            .filter { it.strStrict("action").isNotBlank() }
            .map {
                DeskOffloadStep(it.intIn("order", 0, 1000), it.strStrict("action"),
                    it.strStrict("target"), it.strStrict("detail"), it.strStrict("status"))
            }

    /**
     * The visibility answer, or null when it is not one (unknown profile, no hosts
     * array): an old Pi's 404 body must never read as "seamless, no hosts".
     */
    fun state(j: JSONObject): DeskOffloadState? {
        val profile = j.strStrict("profile")
        val hostsArr = j.opt("hosts") as? JSONArray ?: return null
        if (profile !in DeskOffload.PROFILES) return null
        val hosts = (0 until minOf(hostsArr.length(), 8)).mapNotNull { hostsArr.optJSONObject(it) }
            .filter { it.strStrict("name").isNotBlank() }
            .map {
                DeskOffloadHost(
                    name = it.strStrict("name"), online = it.boolStrict("online") == true,
                    ramTotalMb = it.intIn("ram_total_mb", 0, 10_000_000),
                    ramFreeMb = it.intIn("ram_free_mb", 0, 10_000_000),
                    ramKnown = it.boolStrict("ram_known") == true,
                    chatsTotal = it.intIn("chats_total", 0, 100_000),
                    chatsWorking = it.intIn("chats_working", 0, 100_000),
                    chatsKnown = it.boolStrict("chats_known") == true,
                    aiMode = it.boolStrict("ai_mode") == true,
                    error = it.strStrict("error"),
                )
            }
        val svcArr = j.optJSONArray("services")
        val services = if (svcArr == null) emptyList()
            else (0 until minOf(svcArr.length(), 32)).mapNotNull { svcArr.optJSONObject(it) }
                .filter { it.strStrict("name").isNotBlank() }
                .map {
                    DeskOffloadService(it.strStrict("name"), it.strStrict("tier"),
                        it.strStrict("reason"), it.strStrict("in_gaming"), it.strStrict("in_essential"))
                }
        return DeskOffloadState(
            profile = profile, offloadMode = j.strStrict("offload_mode"),
            decidedHost = j.strStrict("decided_host"), decidedReason = j.strStrict("decided_reason"),
            hosts = hosts,
            ramFreedMb = j.intIn("ram_freed_mb", -10_000_000, 10_000_000),
            ramFreedKnown = j.boolStrict("ram_freed_known") == true,
            services = services,
            planToSeamless = steps(j.optJSONArray("plan_to_seamless")),
            runningWhere = (j.optJSONObject("running_where")?.let { o ->
                o.keys().asSequence().take(16)
                    .map { it to o.strStrict(it) }
                    .filter { it.first.isNotBlank() && it.second.isNotBlank() }
                    .toMap()
            } ?: emptyMap()),
        )
    }

    /**
     * The apply answer, or null when mc-pi did not confirm the requested profile
     * and dry_run flag: silence is an error, never a shown profile.
     */
    fun execution(j: JSONObject, profile: String, execute: Boolean): DeskOffloadExecution? {
        val e = j.optJSONObject("execution") ?: return null
        if (e.strStrict("profile") != profile || e.boolStrict("dry_run") != !execute) return null
        val phase = e.strStrict("phase")
        if (phase !in DeskOffload.PHASES) return null
        fun count(k: String): Int = (e.optJSONArray(k)?.length() ?: 0).coerceAtMost(100)
        return DeskOffloadExecution(
            profile = profile, fromProfile = e.strStrict("from_profile"), phase = phase,
            dryRun = !execute, executed = e.boolStrict("executed") == true,
            movedCount = count("moved_chats"), queuedCount = count("queued_local_chats"),
            pausedServices = e.optJSONArray("paused_services").stringsStrict(),
            skipped = e.optJSONArray("skipped").stringsStrict(),
            notes = e.optJSONArray("notes").stringsStrict(),
            topRam = (e.optJSONArray("top_ram")?.let { a ->
                (0 until minOf(a.length(), 8)).mapNotNull { a.optJSONObject(it) }
                    .map { it.strStrict("name") to it.intIn("ram_mb", 0, 10_000_000) }
                    .filter { it.first.isNotBlank() }
            } ?: emptyList()),
            estRamFreedMb = e.intIn("est_ram_freed_mb", 0, 10_000_000),
            hibernatedCount = count("hibernated_chats"),
            movedByAgent = (e.optJSONArray("moved_chats")?.let { a ->
                (0 until minOf(a.length(), 100)).mapNotNull { a.optJSONObject(it) }
                    .groupingBy { it.strStrict("agent").ifBlank { "claude" } }.eachCount()
            } ?: emptyMap()),
            stoppedLocalModel = e.strStrict("stopped_local_model"),
            ramBeforeMb = e.intIn("ram_free_before_mb", 0, 10_000_000),
            ramAfterMb = e.intIn("ram_free_after_mb", 0, 10_000_000),
            ramKnown = e.boolStrict("ram_known") == true,
            ramFreedMb = e.intIn("ram_freed_mb", -10_000_000, 10_000_000),
            steps = steps(e.optJSONArray("steps")),
            error = j.strStrict("error").ifBlank { e.strStrict("error") },
        )
    }
}

/** An offload apply attempt: [body] is posted with sig "" (tier 0). */
class DeskPreparedOffload(
    val profile: String, val reason: String, val execute: Boolean,
    val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskOffload.body(profile, reason, execute, mutationId, ts, sig).toString()
}

/** A kill-switch attempt: [body] is posted after the tier-H fingerprint signs [signedText]. */
class DeskPreparedKillSwitch(val on: Boolean, val mutationId: String, val ts: Long, val signedText: String) {
    fun body(sig: String): String = DeskAgents.body(on, mutationId, ts, sig).toString()
}

// ------------------------------------------------------------------------------------------------ Android glue

/** The new-chat calls as the UI sees them. Suspend functions are main-safe; no fingerprint (tier 0). */
object Desk {
    private fun client(c: Context, timeoutMs: Int = 8000): DeskClient {
        val app = c.applicationContext
        return DeskClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?) =
                Api.raw(app, method, path, bodyText, timeoutMs)
        })
    }

    suspend fun fetchEngines(c: Context): DeskResult<DeskEngines> =
        withContext(Dispatchers.IO) { client(c).fetchEngines() }

    suspend fun fetchLoadStatus(c: Context): DeskResult<DeskLoadStatus> =
        withContext(Dispatchers.IO) { client(c).fetchLoadStatus() }

    suspend fun fetchChats(c: Context): DeskResult<List<DeskChatSummary>> =
        withContext(Dispatchers.IO) { client(c).fetchChats() }

    /** The slash commands for [engine] ("" = all engines), for the composer's slash menu. */
    suspend fun fetchCommands(c: Context, engine: String): DeskResult<List<DeskCommand>> =
        withContext(Dispatchers.IO) { client(c).fetchCommands(engine) }

    /** One chat's queued messages, in send order. */
    suspend fun fetchQueue(c: Context, chatId: String): DeskResult<DeskQueueState> =
        withContext(Dispatchers.IO) { client(c).fetchQueue(chatId) }

    /**
     * Send-or-queue one message in a chat (tier 0, no fingerprint):
     * it queues while the chat is working and sends at once when the chat is idle.
     */
    suspend fun queueAdd(act: FragmentActivity, chatId: String, text: String, promptTitle: String): DeskResult<DeskQueueState> {
        val cl = client(act.applicationContext)
        val p = cl.prepareQueueAdd(chatId, text)
        return signed(act, p.signedText, promptTitle, tier = DeskQueue.tier("add")) { sig -> cl.sendQueueAdd(p, sig) }
    }

    /**
     * Edit/remove/move/send_now one queued row: posts straight away with sig "" (tier 0).
     *
     */
    suspend fun queueAction(
        act: FragmentActivity, chatId: String, qid: String, action: String,
        text: String? = null, to: Int? = null, promptTitle: String,
    ): DeskResult<DeskQueueState> {
        val cl = client(act.applicationContext)
        val p = cl.prepareQueueAction(chatId, qid, action, text, to)
        val tier = DeskQueue.tier(p.action)
        if (tier == "0") return withContext(Dispatchers.IO) { cl.sendQueueAction(p, "") }
        return signed(act, p.signedText, promptTitle, tier = tier) { sig -> cl.sendQueueAction(p, sig) }
    }

    /**
     * Toggle one chat's AUTO mode: posts straight away with no signature (tier 0, arm and disarm).
     *
     */
    suspend fun setChatAuto(act: FragmentActivity, chatId: String, auto: Boolean, promptTitle: String): DeskResult<DeskAutoState> {
        val cl = client(act.applicationContext)
        val p = cl.prepareAuto(chatId, auto)
        if (DeskAuto.tier(auto) == "0") return withContext(Dispatchers.IO) { cl.sendAuto(p, "") }
        return signed(act, p.signedText, promptTitle) { sig -> cl.sendAuto(p, sig) }
    }

    /** Pin / archive / rename one chat: posts straight away with no signature (tier 0). */
    suspend fun setChatOrg(
        act: FragmentActivity, chatId: String, pinned: Boolean? = null,
        archived: Boolean? = null, title: String? = null, promptTitle: String,
    ): DeskResult<DeskOrgState> {
        val cl = client(act.applicationContext)
        val p = cl.prepareOrg(chatId, pinned, archived, title)
        if (DeskOrg.tier() == "0") return withContext(Dispatchers.IO) { cl.sendOrg(p, "") }
        return signed(act, p.signedText, promptTitle) { sig -> cl.sendOrg(p, sig) }
    }

    /** Start the chat (tier 0, no fingerprint). With "Ask me before changes" it is signed (window
     *  key), so the switch cannot be dropped on the way. */
    suspend fun createChat(act: FragmentActivity, r: DeskChatRequest, promptTitle: String): DeskResult<DeskChatCreated> {
        val cl = client(act.applicationContext)
        val p = cl.prepare(r)
        val res = signed(act, p.signedText, promptTitle, tier = if (r.ask) "M" else "0") { sig -> cl.send(p, sig) }
        return when {
            r.ask && res is DeskResult.Ok && !res.value.ask -> DeskResult.Cancelled(
                "The PC did not confirm \"Ask me before changes\". A chat may have started without it: stop it in Chats.")
            r.ask && res is DeskResult.Error && res.status == 400 && "unknown field" in res.detail ->
                DeskResult.Cancelled("Not started: the Pi is too old for \"Ask me before changes\". Update it first.")
            else -> res
        }
    }

    /** Ask the PC to load [model] (tier 0). Returns as soon as the switch starts; poll [fetchLoadStatus]. */
    suspend fun loadLocalModel(act: FragmentActivity, model: String, promptTitle: String): DeskResult<DeskLoadStatus> {
        val cl = client(act.applicationContext)
        val p = cl.prepareLoad(model)
        return signed(act, p.signedText, promptTitle, tier = "0") { sig -> cl.sendLoad(p, sig) }
    }

    /** Cancel a running local-model load (tier 0). Idle on the PC is a no-op answer, never an error. */
    suspend fun cancelLocalLoad(act: FragmentActivity, promptTitle: String): DeskResult<DeskLoadStatus> {
        val cl = client(act.applicationContext)
        val p = cl.prepareCancelLoad()
        return signed(act, p.signedText, promptTitle, tier = "0") { sig -> cl.sendCancelLoad(p, sig) }
    }

    /** Fork [chatId] before user turn [atTurn], re-sending [prompt] there (tier 0, no fingerprint). */
    suspend fun forkChat(
        act: FragmentActivity, chatId: String, atTurn: Int, expect: String, prompt: String,
        promptTitle: String,
    ): DeskResult<DeskForkResult> {
        val cl = client(act.applicationContext)
        val p = cl.prepareFork(chatId, atTurn, expect, prompt)
        return signed(act, p.signedText, promptTitle, tier = DeskFork.tier()) { sig -> cl.sendFork(p, sig) }
    }

    // ------------------------------------------------------------ routines (all tier 0, no fingerprint)

    suspend fun fetchRoutines(c: Context): DeskResult<List<DeskRoutine>> =
        withContext(Dispatchers.IO) { client(c).fetchRoutines() }

    suspend fun fetchRoutineTemplates(c: Context): DeskResult<List<DeskRoutine>> =
        withContext(Dispatchers.IO) { client(c).fetchRoutineTemplates() }

    suspend fun fetchRoutineRuns(c: Context, id: String): DeskResult<List<DeskRoutineRun>> =
        withContext(Dispatchers.IO) { client(c).fetchRoutineRuns(id) }

    /** Create a routine from the form (tier 0): posts straight away with sig "". */
    suspend fun createRoutine(act: FragmentActivity, r: DeskRoutineRequest): DeskResult<DeskRoutine> {
        val cl = client(act.applicationContext)
        val p = cl.prepareRoutineCreate(r)
        return withContext(Dispatchers.IO) { cl.sendRoutine(p, "") }
    }

    /** Partially update one routine (tier 0); the answer is the confirmed routine. */
    suspend fun updateRoutine(act: FragmentActivity, id: String, fields: Map<String, Any?>): DeskResult<DeskRoutine> {
        val cl = client(act.applicationContext)
        val p = cl.prepareRoutineUpdate(id, fields)
        return withContext(Dispatchers.IO) { cl.sendRoutine(p, "") }
    }

    /** Instantiate a template (tier 0); it lands disabled unless the daemon says otherwise. */
    suspend fun routineFromTemplate(act: FragmentActivity, template: String): DeskResult<DeskRoutine> {
        val cl = client(act.applicationContext)
        val p = cl.prepareRoutineFromTemplate(template)
        return withContext(Dispatchers.IO) { cl.sendRoutine(p, "") }
    }

    /** Enable/disable one routine (tier 0); the answer is the confirmed routine. */
    suspend fun setRoutineEnabled(act: FragmentActivity, id: String, enabled: Boolean): DeskResult<DeskRoutine> {
        val cl = client(act.applicationContext)
        val p = cl.prepareRoutineAction(id, if (enabled) "enable" else "disable")
        return withContext(Dispatchers.IO) { cl.sendRoutine(p, "") }
    }

    /** Run now / dry-run one routine (tier 0). */
    suspend fun runRoutine(act: FragmentActivity, id: String, dryRun: Boolean): DeskResult<DeskRoutineStarted> {
        val cl = client(act.applicationContext)
        val p = cl.prepareRoutineAction(id, if (dryRun) "dry-run" else "run")
        return withContext(Dispatchers.IO) { cl.sendRoutineRun(p, id, "") }
    }

    /** Delete one routine (tier 0). */
    suspend fun deleteRoutine(act: FragmentActivity, id: String): DeskResult<Boolean> {
        val cl = client(act.applicationContext)
        val p = cl.prepareRoutineAction(id, "delete")
        return withContext(Dispatchers.IO) { cl.sendRoutineDelete(p, id, "") }
    }

    /** The agents overview (read; no fingerprint). */
    suspend fun fetchAgents(c: Context): DeskResult<DeskAgentsState> =
        withContext(Dispatchers.IO) { client(c).fetchAgents() }

    /**
     * Flip the agents kill switch: tier H, so [signed] registers if needed and asks for the
     * fingerprint over the prepared text before anything is posted.
     */
    suspend fun setKillSwitch(act: FragmentActivity, on: Boolean, promptTitle: String): DeskResult<Boolean> {
        val cl = client(act.applicationContext)
        val p = cl.prepareKillSwitch(on)
        return signed(act, p.signedText, promptTitle, tier = DeskAgents.tier()) { sig -> cl.sendKillSwitch(p, sig) }
    }

    /** The offload hosts card (read; no fingerprint). */
    suspend fun fetchOffload(c: Context): DeskResult<DeskOffloadState> =
        withContext(Dispatchers.IO) { client(c).fetchOffload() }

    /**
     * Apply an offload profile (tier 0, posts straight away with sig ""): dry-run
     * preview unless [execute] — the screen shows the preview and only a confirm
     * tap sends execute=true. Execute moves chats / stops local AI daemon-side,
     * so it gets a long read timeout instead of the usual 8 s.
     */
    suspend fun applyOffload(act: FragmentActivity, profile: String, execute: Boolean): DeskResult<DeskOffloadExecution> {
        val cl = client(act.applicationContext, timeoutMs = if (execute) 125_000 else 30_000)
        val p = cl.prepareOffload(profile, execute)
        return withContext(Dispatchers.IO) { cl.sendOffload(p, "") }
    }

    /**
     * Tier "0" (every everyday call): [send] straight away with sig "", no prompt. Otherwise
     * register if needed, fingerprint over [signedText] at [tier], then [send] on IO.
     */
    private suspend fun <T> signed(
        act: FragmentActivity, signedText: String, promptTitle: String, tier: String = "H",
        send: (String) -> DeskResult<T>,
    ): DeskResult<T> {
        if (tier == "0") return withContext(Dispatchers.IO) { send("") }   // everyday: no prompt, no key registration
        val c = act.applicationContext
        try {
            if (Signer.needsRegister(c)) withContext(Dispatchers.IO) { Signer.register(c) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DeskResult.Cancelled("Could not register the fingerprint key: ${e.message}")
        }
        val (sig, err) = suspendCancellableCoroutine<Pair<String?, String?>> { cont ->
            Signer.sign(act, promptTitle, signedText, tier = tier) { s, e -> if (cont.isActive) cont.resume(s to e) }
        }
        if (sig == null) return DeskResult.Cancelled(err ?: "cancelled")
        val result = withContext(Dispatchers.IO) { send(sig) }
        // A refused window signature re-vouches the window key next time, as in signedPostEx.
        if (result is DeskResult.Error && result.status == 403 && tier == "M") Signer.forgetWindowKey(c)
        // A refused key (new fingerprints enrolled) is re-registered so the next attempt can succeed, as in Needs.run.
        if (result is DeskResult.Error && result.status == 403 && (result.code + " " + result.detail).contains("key", ignoreCase = true)) {
            try {
                withContext(Dispatchers.IO) { Signer.register(c) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Re-registering is best-effort; the next attempt registers again if it still needs to.
            }
        }
        return result
    }
}
