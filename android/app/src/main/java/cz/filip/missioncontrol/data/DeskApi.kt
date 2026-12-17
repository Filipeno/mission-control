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
 *   POST /api/desk/chats   {engine,model,folder,title,first_message,effort,mutation_id,ts,sig}
 *                              -> 201 {id,engine,model,effort,folder,title,state}; errors {error,detail}.
 *   POST /api/desk/local/load {model,mutation_id,ts,sig} -> {state,model,loaded_id,error?}
 *   GET  /api/desk/local/load -> {state,model,loaded_id,error?}   (state: idle|loading|loaded|failed)
 * Starting a writer chat and loading a local model are tier H: a fingerprint every time. The signed texts are
 *   desk-chat|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
 *     {engine,model,folder,title,first_message,effort}>
 *   desk-local-load|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {model}>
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
}

/** The answer of POST/GET /api/desk/local/load. [state] is idle|loading|loaded|failed; [error] "" when none. */
class DeskLoadStatus(val state: String, val model: String, val loadedId: String, val error: String)

class DeskEngines(val engines: List<DeskEngine>, val folderRoots: List<String>) {
    fun engine(id: String): DeskEngine? = engines.firstOrNull { it.id == id }
}

/** What the sheet sends. [model] / [effort] / [title] may be "" (engine default / no title); [folder] may be "" only for the local engine. */
class DeskChatRequest(
    val engine: String, val model: String, val folder: String, val title: String,
    val firstMessage: String, val effort: String,
) {
    /** Trimmed once, here, so the signed content and the posted body can never disagree. */
    fun normalized() = DeskChatRequest(engine.trim(), model.trim(), folder.trim(), title.trim(), firstMessage.trim(), effort.trim())
}

/** The 201 answer of POST /api/desk/chats. */
class DeskChatCreated(
    val id: String, val engine: String, val model: String, val effort: String,
    val folder: String, val title: String, val state: String,
)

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

    fun created(j: JSONObject) = DeskChatCreated(
        j.strOr("id"), j.strOr("engine"), j.strOr("model"), j.strOr("effort"),
        j.strOr("folder"), j.strOr("title"), j.strOr("state"),
    )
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

    /** The signed content: exactly the six fields mc-pi hashes again from the posted body. */
    fun content(r: DeskChatRequest): Map<String, Any?> = mapOf(
        "engine" to r.engine, "model" to r.model, "folder" to r.folder,
        "title" to r.title, "first_message" to r.firstMessage, "effort" to r.effort,
    )

    /** `desk-chat|<mutation_id>|<ts>|<content hash>`. THE one place this text is built. */
    fun signedText(mutationId: String, ts: Long, r: DeskChatRequest): String =
        "desk-chat|$mutationId|$ts|${NeedsSigning.contentHash(content(r))}"

    /** The posted body: the signed fields, byte for byte, plus mutation_id / ts / sig. */
    fun body(r: DeskChatRequest, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("engine", r.engine).put("model", r.model).put("folder", r.folder)
        .put("title", r.title).put("first_message", r.firstMessage).put("effort", r.effort)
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

    /** Why this request must not be sent yet, or null when Start may be offered. [engine] is the picked row of the engines list. */
    fun validate(r: DeskChatRequest, engine: DeskEngine?, roots: List<String>): String? = when {
        engine == null || engine.id != r.engine -> "Pick an engine first."
        !engine.available -> engine.reason.ifBlank { "${engine.label} is not available right now." }
        r.firstMessage.isBlank() -> "Write a first message."
        engine.models.isNotEmpty() && engine.models.none { it.id == r.model } -> "Pick one of ${engine.label}'s models."
        localLoadProblem(engine, r.model) != null -> localLoadProblem(engine, r.model)
        r.effort.isNotEmpty() && r.effort !in engine.efforts -> "That effort is not offered by ${engine.label}."
        else -> folderProblem(r.engine, r.folder, roots)
    }
}

/** Loading a local model on the PC (tier H, like starting a chat). THE one place this signed text is built. */
object DeskLoad {
    fun content(model: String): Map<String, Any?> = mapOf("model" to model)

    /** `desk-local-load|<mutation_id>|<ts>|<content hash of {model}>`. */
    fun signedText(mutationId: String, ts: Long, model: String): String =
        "desk-local-load|$mutationId|$ts|${NeedsSigning.contentHash(content(model))}"

    fun body(model: String, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("model", model).put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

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
}

/** A load attempt that still needs its fingerprint: sign [signedText] (tier H), then [body] is what is posted. */
class DeskPreparedLoad(val model: String, val mutationId: String, val ts: Long, val signedText: String) {
    fun body(sig: String): String = DeskLoad.body(model, mutationId, ts, sig).toString()
}

/** A start-chat attempt that still needs its fingerprint: sign [signedText] (tier H), then [body] is what is posted. */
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
     * mutation_id/signature: tapping Start again prepares a new attempt (new mutation_id, new ts, new
     * fingerprint), so mc-pi never sees one mutation_id carrying two different chats.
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

    fun fetchLoadStatus(): DeskResult<DeskLoadStatus> =
        when (val r = exchange("GET", "/api/desk/local/load", null)) {
            is DeskResult.Ok -> DeskResult.Ok(DeskParse.loadStatus(r.value))
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskLoadStatus>)
        }

    fun send(p: DeskPrepared, sig: String): DeskResult<DeskChatCreated> =
        when (val r = exchange("POST", "/api/desk/chats", p.body(sig))) {
            is DeskResult.Ok -> DeskResult.Ok(DeskParse.created(r.value))
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskChatCreated>)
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

// ------------------------------------------------------------------------------------------------ Android glue

/** The new-chat calls as the UI sees them. Suspend functions are main-safe; the fingerprint is tier H, every time. */
object Desk {
    private fun client(c: Context): DeskClient {
        val app = c.applicationContext
        return DeskClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?) = Api.raw(app, method, path, bodyText)
        })
    }

    suspend fun fetchEngines(c: Context): DeskResult<DeskEngines> =
        withContext(Dispatchers.IO) { client(c).fetchEngines() }

    suspend fun fetchLoadStatus(c: Context): DeskResult<DeskLoadStatus> =
        withContext(Dispatchers.IO) { client(c).fetchLoadStatus() }

    /**
     * Fingerprint, then start the chat. [promptTitle] is the prompt's subtitle, e.g. "Start chat · Claude · D:\projekty\x"
     * (the prompt itself is titled "Confirm with fingerprint", like every other signed answer).
     */
    suspend fun createChat(act: FragmentActivity, r: DeskChatRequest, promptTitle: String): DeskResult<DeskChatCreated> {
        val cl = client(act.applicationContext)
        val p = cl.prepare(r)
        return signed(act, p.signedText, promptTitle) { sig -> cl.send(p, sig) }
    }

    /** Fingerprint, then ask the PC to load [model]. Returns as soon as the switch starts; poll [fetchLoadStatus]. */
    suspend fun loadLocalModel(act: FragmentActivity, model: String, promptTitle: String): DeskResult<DeskLoadStatus> {
        val cl = client(act.applicationContext)
        val p = cl.prepareLoad(model)
        return signed(act, p.signedText, promptTitle) { sig -> cl.sendLoad(p, sig) }
    }

    /** Register if needed, tier-H fingerprint over [signedText], then [send] on IO. A refused key is re-registered. */
    private suspend fun <T> signed(
        act: FragmentActivity, signedText: String, promptTitle: String,
        send: (String) -> DeskResult<T>,
    ): DeskResult<T> {
        val c = act.applicationContext
        try {
            if (Signer.needsRegister(c)) withContext(Dispatchers.IO) { Signer.register(c) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DeskResult.Cancelled("Could not register the fingerprint key: ${e.message}")
        }
        val (sig, err) = suspendCancellableCoroutine<Pair<String?, String?>> { cont ->
            Signer.sign(act, promptTitle, signedText, tier = "H") { s, e -> if (cont.isActive) cont.resume(s to e) }
        }
        if (sig == null) return DeskResult.Cancelled(err ?: "cancelled")
        val result = withContext(Dispatchers.IO) { send(sig) }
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
