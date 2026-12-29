package cz.filip.missioncontrol.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.UUID

/*
 * Command palette + artifacts data layer (FEATURE-SPECS #3/#4), through mc-pi
 * (pi/palette_artifacts_hub.py; contract docs/palette-artifacts.md):
 *   GET  /api/palette?q=&limit=          -> {items:[{id,kind,title,subtitle,score?,tier,
 *                                            action:{type,target_id,params}}], query}
 *   POST /api/palette/run                {action,target_id,params,mutation_id,ts,sig}
 *                                            -> {ok,action,target_id,detail?}
 *   GET  /api/artifacts?chat_id=         -> {chat_id, artifacts:[metadata]}
 *   GET  /api/artifacts/{id}?version=&chat_id=    -> {artifact: metadata}
 *   GET  /api/artifacts/{id}/download?version=&chat_id=  -> raw bytes (25 MiB cap)
 * Artifact reads are per-chat scoped end to end: the owning chat_id
 * rides every get/download, and the Pi/daemon refuse another chat's.
 * AUTO on answers pending approvals at once: the daemon refuses with
 * 409 auto_pending_confirm unless params.confirm_pending is true,
 * which the sheet sends only after an explicit confirm showing the
 * count (toggle rows also carry params.pending_count).
 * Kinds: chat, engine, command, needs, plan, graphify, artifact. Navigation actions
 * (open_chat, new_chat, open_needs, open_plan, open_artifacts) are the app's own job;
 * runnable everyday actions (toggle_auto, load_model, run_command, queue_message) are
 * tier 0 - no fingerprint, sig "" (Filip 2026-12-18). Tier-H actions (key registration,
 * gate-config) are shown locked and refused Pi-side; the app never offers to run them.
 * The daemon does the server fuzzy search; [PaletteFuzzy] re-ranks/filters client-side
 * on every keystroke so the sheet answers instantly while the server reply is in flight.
 * Models, parsing, fuzzy ranking and the signed text touch no Android and are unit-tested.
 */

// ------------------------------------------------------------------------------------------------ models

class PaletteItem(
    val id: String, val kind: String, val title: String, val subtitle: String,
    val score: Double?, val tier: String,
    val actionType: String, val targetId: String,
    /** Scalar params only: String or Boolean values (chat_id, engine, model, args, auto, ...). */
    val params: Map<String, Any?>,
) {
    fun param(key: String): String = params[key] as? String ?: ""
    val locked: Boolean get() = tier == "H" || actionType in PaletteActions.H
    val runnable: Boolean get() = !locked && actionType in PaletteActions.RUN
}

object PaletteActions {
    val NAV = setOf("open_chat", "new_chat", "open_needs", "open_plan", "open_artifacts", "open_graphify",
        "open_capture", "open_extras", "open_timeline", "open_digest", "open_verify", "open_brainstorm", "open_devicelab",
        "open_advisor", "open_extensions", "open_agentbrowser", "open_habits", "open_ideas", "open_stage18", "open_final23")
    val RUN = setOf("toggle_auto", "load_model", "run_command", "queue_message")
    val H = setOf("register_key", "key_registration", "gate_config", "set_gate_config",
        "auto_approve_config", "gate-config", "register-key")
    val KINDS = setOf("chat", "engine", "command", "needs", "plan", "graphify", "artifact", "action")

    /** Tier mirror of pi/tiers.py palette_action_tier: everyday runs "0", H/unknown "H". */
    fun tier(action: String, command: String = ""): String = when {
        action in H -> "H"
        action == "run_command" && command.trim().lowercase().removePrefix("/") in
            setOf("gate-config", "gate_config", "register-key", "register_key",
                "key-registration", "auto-approve-config", "auto_approve_config") -> "H"
        action in RUN -> "0"
        else -> "H"
    }
}

class ArtifactVersion(val version: Int, val size: Long, val createdAt: String, val sha256: String)

class ArtifactMeta(
    val id: String, val chatId: String, val title: String, val kind: String, val mime: String,
    val filename: String, val size: Long, val version: Int, val versions: List<ArtifactVersion>,
    val networkAllowed: Boolean, val createdAt: String, val updatedAt: String,
) {
    /** Version numbers newest first, for the picker; always includes [version]. */
    fun versionNumbers(): List<Int> =
        (versions.map { it.version } + version).distinct().sortedDescending()
}

private fun JSONObject.strStrict(k: String, cap: Int = 2000): String =
    ((opt(k) as? String) ?: "").take(cap)

private fun JSONObject.longStrict(k: String): Long? =
    (opt(k) as? Number)?.toDouble()?.takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= 0 }?.toLong()

object PaletteParse {
    fun items(j: JSONObject): List<PaletteItem>? {
        val arr = j.opt("items") as? JSONArray ?: return null
        return (0 until minOf(arr.length(), 50)).mapNotNull { arr.optJSONObject(it) }
            .mapNotNull { o ->
                val kind = o.strStrict("kind", 40)
                val action = o.optJSONObject("action") ?: return@mapNotNull null
                val type = action.strStrict("type", 60)
                val id = o.strStrict("id", 128); val title = o.strStrict("title", 200)
                if (id.isBlank() || title.isBlank() || kind !in PaletteActions.KINDS ||
                    (type !in PaletteActions.NAV && type !in PaletteActions.RUN && type !in PaletteActions.H)
                ) return@mapNotNull null
                val rawParams = action.optJSONObject("params")
                val params = mutableMapOf<String, Any?>()
                if (rawParams != null) {
                    val keys = rawParams.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        when (val v = rawParams.opt(k)) {
                            is String -> params[k] = v.take(65536)
                            is Boolean -> params[k] = v
                            // pending_count on toggle_auto rows (-1 = unknown).
                            is Number -> if (k == "pending_count") params[k] = v.toInt()
                        }
                    }
                }
                PaletteItem(
                    id = id, kind = kind, title = title, subtitle = o.strStrict("subtitle", 300),
                    score = (o.opt("score") as? Number)?.toDouble()?.takeIf { it.isFinite() },
                    tier = if (o.strStrict("tier", 4) == "H" || type in PaletteActions.H) "H" else "0",
                    actionType = type, targetId = action.strStrict("target_id", 128), params = params,
                )
            }
            .distinctBy { it.id }
    }

    fun artifact(o: JSONObject): ArtifactMeta? {
        val id = o.strStrict("id", 128); val chatId = o.strStrict("chat_id", 128)
        if (id.isBlank() || chatId.isBlank()) return null
        val va = o.optJSONArray("versions")
        val versions = if (va == null) emptyList() else (0 until minOf(va.length(), 50))
            .mapNotNull { va.optJSONObject(it) }
            .mapNotNull { v ->
                val num = v.longStrict("version")?.takeIf { it in 1..100_000 }?.toInt()
                    ?: return@mapNotNull null
                ArtifactVersion(num, v.longStrict("size") ?: 0,
                    v.strStrict("created_at", 40), v.strStrict("sha256", 64))
            }
            .distinctBy { it.version }.sortedBy { it.version }
        val version = o.longStrict("version")?.takeIf { it in 1..100_000 }?.toInt()
            ?: versions.lastOrNull()?.version ?: 1
        val kind = o.strStrict("kind", 20)
        return ArtifactMeta(
            id = id, chatId = chatId,
            title = o.strStrict("title", 200).ifBlank { id },
            kind = if (kind in setOf("md", "html", "code", "image", "diff", "table", "pdf", "text"))
                kind else "other",
            mime = o.strStrict("mime", 100).ifBlank { "application/octet-stream" },
            filename = o.strStrict("filename", 120),
            size = o.longStrict("size") ?: 0,
            version = version, versions = versions,
            networkAllowed = o.opt("network_allowed") as? Boolean == true,
            createdAt = o.strStrict("created_at", 40), updatedAt = o.strStrict("updated_at", 40),
        )
    }

    /** Null when malformed (no artifacts array): never read as a confirmed empty list. */
    fun artifacts(j: JSONObject, chatId: String): List<ArtifactMeta>? {
        val arr = j.opt("artifacts") as? JSONArray ?: return null
        return (0 until minOf(arr.length(), 100)).mapNotNull { arr.optJSONObject(it) }
            .mapNotNull { artifact(it) }
            .filter { it.chatId == chatId }
            .distinctBy { it.id }
    }
}

// ------------------------------------------------------------------------------------------------ fuzzy (client)

/**
 * Client fuzzy ranking over the server's items: subsequence match with bonuses for a
 * prefix, word starts and consecutive letters; diacritics folded (Škola ~ skola).
 * Deterministic: equal scores keep the server's order. An empty query keeps server order.
 */
object PaletteFuzzy {
    fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").lowercase()

    /** Score of [query] against [text], or null when it is not a subsequence match. */
    fun score(query: String, text: String): Int? {
        val q = fold(query.trim()); val t = fold(text)
        if (q.isEmpty()) return 0
        var qi = 0; var total = 0; var prevHit = -2
        for (ti in t.indices) {
            if (qi >= q.length) break
            if (t[ti] == q[qi]) {
                total += 10
                if (ti == prevHit + 1) total += 15                       // consecutive run
                if (ti == 0 || t[ti - 1] in " /-_·:") total += 20       // word start
                if (qi == 0 && ti == 0) total += 25                      // title prefix
                total -= minOf(ti - prevHit - 1, 10)                     // gap penalty, capped
                prevHit = ti; qi++
            }
        }
        if (qi < q.length) return null
        if (t.contains(q)) total += 40                                   // exact substring
        return total
    }

    private fun sounds(s: String) = s.replace("ph", "f").replace("ck", "k")

    /** Edit distance where swapping two neighbours costs one. */
    private fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    /** A mistyped word of [text] ("grafity"), the same measure as the PC's internal/palette/close.go. */
    fun near(token: String, text: String): Boolean {
        val q = sounds(fold(token))
        val allowed = if (q.length >= 6) 2 else if (q.length >= 4) 1 else 0
        if (allowed == 0) return false
        return fold(text).split(Regex("[ \\-_/:.,·]+")).map(::sounds)
            .any { it.isNotEmpty() && it[0] == q[0] && distance(q, it) <= allowed }
    }

    /** One token against one text: substring/prefix only (no subsequence here). */
    private fun tokenScore(token: String, text: String): Int? {
        val t = fold(text)
        val at = t.indexOf(token)
        if (at < 0) return null
        var total = 50
        if (at == 0) total += 40                                        // prefix
        else if (t[at - 1] in " /-_·:") total += 25                     // word start
        total -= minOf(at, 20)
        return total
    }

    /**
     * Tokenized ranking: every whitespace token must substring/prefix-match title,
     * subtitle or kind; subsequence matching is only for a single token of 3+ chars
     * against the title. Items the server already matched are never dropped - an
     * unmatched token just sinks the item below every full match.
     */
    fun rank(items: List<PaletteItem>, query: String): List<PaletteItem> {
        val tokens = fold(query.trim()).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return items
        return items.mapIndexed { index, item ->
            var total = 0
            for (token in tokens) {
                val best = maxOf(
                    tokenScore(token, item.title) ?: Int.MIN_VALUE,
                    (tokenScore(token, item.subtitle) ?: Int.MIN_VALUE).let { if (it == Int.MIN_VALUE) it else it - 30 },
                    (tokenScore(token, item.kind) ?: Int.MIN_VALUE).let { if (it == Int.MIN_VALUE) it else it - 60 },
                    if (near(token, item.title)) 10 else Int.MIN_VALUE,
                    if (tokens.size == 1 && token.length >= 3)
                        score(token, item.title) ?: Int.MIN_VALUE else Int.MIN_VALUE,
                )
                total += if (best == Int.MIN_VALUE) -1000 else best
            }
            Triple(item, total, index)
        }.sortedWith(compareByDescending<Triple<PaletteItem, Int, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
    }
}

// ------------------------------------------------------------------------------------------------ run envelope

/** THE one place the palette-run signed text and body are built (tier 0, sig ""). */
object PaletteRun {
    fun content(action: String, targetId: String, params: Map<String, Any?>): Map<String, Any?> =
        mapOf("action" to action, "target_id" to targetId, "params" to params)

    fun signedText(mutationId: String, ts: Long, action: String, targetId: String,
                   params: Map<String, Any?>): String =
        "palette-run|$mutationId|$ts|${NeedsSigning.contentHash(content(action, targetId, params))}"

    fun body(action: String, targetId: String, params: Map<String, Any?>,
             mutationId: String, ts: Long, sig: String): JSONObject {
        val p = JSONObject()
        for ((k, v) in params) p.put(k, v)
        return JSONObject().put("action", action).put("target_id", targetId).put("params", p)
            .put("mutation_id", mutationId).put("ts", ts).put("sig", sig)
    }

    fun palettePath(query: String, limit: Int = 30): String =
        "/api/palette?q=${enc(query)}&limit=$limit"

    fun artifactsPath(chatId: String): String = "/api/artifacts?chat_id=${enc(chatId)}"

    fun artifactPath(id: String, version: Int?, chatId: String): String =
        "/api/artifacts/${enc(id)}?chat_id=${enc(chatId)}" +
            (version?.let { "&version=$it" } ?: "")

    fun downloadPath(id: String, version: Int?, chatId: String): String =
        "/api/artifacts/${enc(id)}/download?chat_id=${enc(chatId)}" +
            (version?.let { "&version=$it" } ?: "")

    private fun enc(segment: String): String {
        val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-~"
        val out = StringBuilder()
        for (b in segment.toByteArray(Charsets.UTF_8)) {
            val u = b.toInt() and 0xFF; val ch = u.toChar()
            if (ch in safe) out.append(ch) else out.append("%%%02X".format(u))
        }
        return out.toString()
    }
}

class PaletteRunOk(val action: String, val targetId: String, val detail: String)

class PaletteClient(
    private val transport: NeedsTransport,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    fun search(query: String, limit: Int = 30): DeskResult<List<PaletteItem>> =
        when (val r = exchange("GET", PaletteRun.palettePath(query, limit), null)) {
            is DeskResult.Ok -> PaletteParse.items(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no palette items")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<PaletteItem>>)
        }

    /** One fresh mutation_id per attempt, like DeskClient: a retry is a new attempt. Tier 0. */
    fun run(action: String, targetId: String, params: Map<String, Any?>): DeskResult<PaletteRunOk> {
        if (PaletteActions.tier(action, targetId) != "0")
            return DeskResult.Error(403, "tier_h_refused",
                "Key registration and gate-config need a fingerprint; the palette cannot run them.")
        val mid = newId(); val ts = nowSec()
        val body = PaletteRun.body(action, targetId, params, mid, ts, "").toString()
        return when (val r = exchange("POST", "/api/palette/run", body)) {
            is DeskResult.Ok -> {
                val ok = r.value.opt("ok") as? Boolean == true &&
                    r.value.optString("action") == action && r.value.optString("target_id") == targetId
                if (ok) DeskResult.Ok(PaletteRunOk(action, targetId, r.value.optString("detail")))
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the palette action")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<PaletteRunOk>)
        }
    }

    fun artifacts(chatId: String): DeskResult<List<ArtifactMeta>> =
        when (val r = exchange("GET", PaletteRun.artifactsPath(chatId), null)) {
            is DeskResult.Ok -> PaletteParse.artifacts(r.value, chatId)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no artifact list")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<List<ArtifactMeta>>)
        }

    fun artifact(id: String, version: Int?, chatId: String): DeskResult<ArtifactMeta> =
        when (val r = exchange("GET", PaletteRun.artifactPath(id, version, chatId), null)) {
            is DeskResult.Ok -> {
                val meta = (r.value.optJSONObject("artifact") ?: r.value)
                    .let { PaletteParse.artifact(it) }
                if (meta != null && meta.id == id && meta.chatId == chatId &&
                    (version == null || meta.version == version))
                    DeskResult.Ok(meta)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not return the artifact asked for")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<ArtifactMeta>)
        }

    private fun exchange(method: String, path: String, body: String?): DeskResult<JSONObject> = try {
        val r = transport.send(method, path, body)
        DeskErrors.map(r.status, r.json)
    } catch (e: IOException) {
        DeskResult.Offline("Pi not reachable (home Wi-Fi or VPN?)")
    } catch (e: ApiError) {
        if (e.code == 0) DeskResult.Offline(e.message ?: "Pi not reachable")
        else DeskResult.Error(e.code, "", e.message ?: "")
    }
}

// ------------------------------------------------------------------------------------------------ Android glue

/** Palette + artifacts calls as the UI sees them. Suspend functions are main-safe; no fingerprint. */
object Palette {
    /** Spec cap per artifact (FEATURE-SPECS #4); mc-pi enforces the same cap on its relay. */
    const val MAX_DOWNLOAD_BYTES: Long = 25L * 1024 * 1024

    private fun client(c: Context): PaletteClient {
        val app = c.applicationContext
        return PaletteClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?) =
                Api.raw(app, method, path, bodyText)
        })
    }

    suspend fun search(c: Context, query: String): DeskResult<List<PaletteItem>> =
        withContext(Dispatchers.IO) { client(c).search(query) }

    suspend fun run(c: Context, action: String, targetId: String,
                    params: Map<String, Any?>): DeskResult<PaletteRunOk> =
        withContext(Dispatchers.IO) { client(c).run(action, targetId, params) }

    suspend fun artifacts(c: Context, chatId: String): DeskResult<List<ArtifactMeta>> =
        withContext(Dispatchers.IO) { client(c).artifacts(chatId) }

    suspend fun artifact(c: Context, id: String, version: Int?, chatId: String): DeskResult<ArtifactMeta> =
        withContext(Dispatchers.IO) { client(c).artifact(id, version, chatId) }

    /** The artifact's bytes, capped at [MAX_DOWNLOAD_BYTES] on this end too. */
    suspend fun download(c: Context, id: String, version: Int?, chatId: String): DeskResult<ByteArray> =
        withContext(Dispatchers.IO) {
            try {
                DeskResult.Ok(Api.bytesCapped(c.applicationContext,
                    PaletteRun.downloadPath(id, version, chatId), MAX_DOWNLOAD_BYTES))
            } catch (e: ApiError) {
                when {
                    e.code == 0 -> DeskResult.Offline(e.message ?: "Pi not reachable")
                    e.code == 401 -> DeskResult.Unauthorized
                    e.code == 404 && e.message == "not_configured" -> DeskResult.NotConfigured
                    else -> DeskResult.Error(e.code, e.message ?: "", "")
                }
            }
        }
}
