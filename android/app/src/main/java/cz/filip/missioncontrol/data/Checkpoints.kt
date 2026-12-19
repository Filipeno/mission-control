package cz.filip.missioncontrol.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/*
 * Chat checkpoints (undo / restore), app side. The phone never talks to mc-desk
 * directly: like the queue (DeskApi.kt) every call goes to mc-pi's desk hub,
 * which forwards to the daemon. BLOCKER (2026-12-18): pi/desk_hub.py has no
 * checkpoint route yet and pi/tiers.py has no checkpoint tier, so until the Pi
 * side lands these calls answer 404 and the sheet says so plainly. The exact
 * Pi forwarding spec the app is written against:
 *
 *   GET  /api/desk/chats/{id}/checkpoints
 *        -> daemon GET /api/chats/{id}/checkpoints (read, app bearer)
 *        -> {id, checkpoints:[{id,label?,created_at,turn?,message_count?,
 *             files_changed?,insertions?,deletions?,summary?}],
 *            undo_checkpoint_id?}
 *        Newest first. A checkpoint is the state BEFORE a turn, so the undo
 *        target is undo_checkpoint_id when sent, else checkpoints[0].
 *   GET  /api/desk/chats/{id}/checkpoints/{cid}/preview?mode=files|conversation|both
 *        -> daemon GET /api/chats/{id}/checkpoints/{cid}/preview?mode=...
 *        -> {id,checkpoint_id,mode,files:[{path,action?,insertions?,deletions?}],
 *            files_changed?,insertions?,deletions?,messages_removed?,summary?}
 *        Read-only: what a restore WOULD change, nothing applied.
 *   POST /api/desk/chats/{id}/checkpoints/{cid}/restore
 *        {mode,mutation_id,ts,sig} -> daemon POST .../checkpoints/{cid}/restore
 *        -> {id,checkpoint_id,mode,restored:true,checkpoints:[...]?}
 *        Tier 0 (everyday, Filip 2026-12-18): sig "" and NO fingerprint; the
 *        in-app preview+confirm is the only gate. Pi side needs
 *        tiers.chat_checkpoint_tier(mode) -> "0" for files|conversation|both,
 *        "H" for anything unknown (fail-closed, like chat_queue_tier), the
 *        prepared/signed envelope check of desk_hub._queue_mutation, unknown
 *        body fields refused, and sanitised answers (caps + control-char strip
 *        like _clean_queue). Signed text:
 *          desk-chat-checkpoint-restore|<mutation_id>|<ts>|<sha256 hex of the
 *            canonical JSON of {chat_id,checkpoint_id,mode}>
 *        (NeedsSigning.contentHash, same canonical JSON as the queue).
 *
 * Parsing is strict like DeskParse: wrong-typed fields are absent, never
 * coerced; a malformed list/preview is an error, never a confirmed empty one.
 * The models/parsing/signing below touch no Android and are unit-tested.
 */

/** Restore scope. [wire] is the exact mode string mc-pi/daemon see. */
enum class CheckpointMode(val wire: String) {
    Files("files"), Conversation("conversation"), Both("both");

    companion object {
        fun fromWire(s: String?): CheckpointMode? = entries.firstOrNull { it.wire == s }
    }
}

/** One checkpoint row. Optional facts are null/"" when the daemon sends none (never invented). */
class DeskCheckpoint(
    val id: String, val label: String, val createdAt: String,
    val turn: Int? = null, val messageCount: Int? = null,
    val filesChanged: Int? = null, val insertions: Int? = null, val deletions: Int? = null,
    val summary: String = "",
)

/** GET checkpoints answer: newest first; [undoCheckpointId] "" when the daemon does not name one. */
class DeskCheckpointList(
    val id: String, val checkpoints: List<DeskCheckpoint>, val undoCheckpointId: String = "",
) {
    /** The checkpoint "Undo last turn" restores: the daemon-named one, else the newest. */
    fun undoTarget(): DeskCheckpoint? =
        checkpoints.firstOrNull { it.id == undoCheckpointId } ?: checkpoints.firstOrNull()
}

/** One file a restore would touch. [action] is restore|delete|create|"" as the daemon words it. */
class DeskCheckpointFile(
    val path: String, val action: String,
    val insertions: Int? = null, val deletions: Int? = null,
)

/** Restore preview (diff summary). Counts null when unsent; [files] may be capped by the daemon. */
class DeskCheckpointPreview(
    val id: String, val checkpointId: String, val mode: CheckpointMode,
    val files: List<DeskCheckpointFile>,
    val filesChanged: Int? = null, val insertions: Int? = null, val deletions: Int? = null,
    val messagesRemoved: Int? = null, val summary: String = "",
)

/** POST restore answer. [checkpoints] is the refreshed list when the daemon sends one, else null. */
class DeskCheckpointRestored(
    val id: String, val checkpointId: String, val mode: CheckpointMode,
    val checkpoints: List<DeskCheckpoint>? = null,
)

private fun JSONObject.cpStr(k: String): String = ((opt(k) as? String) ?: "").take(2000)

/** A whole non-negative count, or null: "3"/3.5/true/-1 are absent, never coerced. */
private fun JSONObject.cpCount(k: String): Int? =
    (opt(k) as? Number)?.toDouble()
        ?.takeIf { it.isFinite() && it % 1.0 == 0.0 && it in 0.0..1_000_000.0 }?.toInt()

object CheckpointParse {
    private fun checkpoint(c: JSONObject) = DeskCheckpoint(
        id = c.cpStr("id"), label = c.cpStr("label"), createdAt = c.cpStr("created_at"),
        turn = c.cpCount("turn"), messageCount = c.cpCount("message_count"),
        filesChanged = c.cpCount("files_changed"), insertions = c.cpCount("insertions"),
        deletions = c.cpCount("deletions"), summary = c.cpStr("summary"),
    )

    private fun checkpointRows(arr: JSONArray): List<DeskCheckpoint> =
        (0 until minOf(arr.length(), 100)).mapNotNull { arr.optJSONObject(it) }
            .filter { it.cpStr("id").isNotBlank() }
            .map { checkpoint(it) }
            .distinctBy { it.id }

    /** Null when malformed (no checkpoints array): never read as a confirmed "no checkpoints". */
    fun list(j: JSONObject): DeskCheckpointList? {
        val arr = j.opt("checkpoints") as? JSONArray ?: return null
        return DeskCheckpointList(j.cpStr("id"), checkpointRows(arr), j.cpStr("undo_checkpoint_id"))
    }

    /** Null when malformed or the mode echo is not a known mode. */
    fun preview(j: JSONObject): DeskCheckpointPreview? {
        val mode = CheckpointMode.fromWire(j.opt("mode") as? String) ?: return null
        val arr = j.opt("files") as? JSONArray ?: return null
        val files = (0 until minOf(arr.length(), 200)).mapNotNull { arr.optJSONObject(it) }
            .filter { it.cpStr("path").isNotBlank() }
            .map { DeskCheckpointFile(it.cpStr("path"), it.cpStr("action"), it.cpCount("insertions"), it.cpCount("deletions")) }
            .distinctBy { it.path }
        return DeskCheckpointPreview(
            id = j.cpStr("id"), checkpointId = j.cpStr("checkpoint_id"), mode = mode, files = files,
            filesChanged = j.cpCount("files_changed"), insertions = j.cpCount("insertions"),
            deletions = j.cpCount("deletions"), messagesRemoved = j.cpCount("messages_removed"),
            summary = j.cpStr("summary"),
        )
    }

    /** Null unless restored is a real true and the mode echo is known: no fake "restored". */
    fun restored(j: JSONObject): DeskCheckpointRestored? {
        if (j.opt("restored") as? Boolean != true) return null
        val mode = CheckpointMode.fromWire(j.opt("mode") as? String) ?: return null
        val arr = j.opt("checkpoints") as? JSONArray
        return DeskCheckpointRestored(
            id = j.cpStr("id"), checkpointId = j.cpStr("checkpoint_id"), mode = mode,
            checkpoints = arr?.let { checkpointRows(it) },
        )
    }
}

/**
 * Restore mutation envelope, mirroring DeskQueue: {mode, mutation_id, ts, sig}.
 * Tier 0 for every known mode (no fingerprint, sig ""); unknown stays H.
 * THE one place this signed text is built.
 */
object DeskCheckpointApi {
    fun tier(mode: String): String = if (CheckpointMode.fromWire(mode) != null) "0" else "H"

    fun content(chatId: String, checkpointId: String, mode: CheckpointMode): Map<String, Any?> =
        mapOf("chat_id" to chatId, "checkpoint_id" to checkpointId, "mode" to mode.wire)

    /** `desk-chat-checkpoint-restore|<mutation_id>|<ts>|<content hash of {chat_id,checkpoint_id,mode}>`. */
    fun signedText(mutationId: String, ts: Long, chatId: String, checkpointId: String, mode: CheckpointMode): String =
        "desk-chat-checkpoint-restore|$mutationId|$ts|${NeedsSigning.contentHash(content(chatId, checkpointId, mode))}"

    fun body(mode: CheckpointMode, mutationId: String, ts: Long, sig: String): JSONObject = JSONObject()
        .put("mode", mode.wire).put("mutation_id", mutationId).put("ts", ts).put("sig", sig)

    /** Percent-encode anything outside the id shape mc-pi accepts, like DeskQueue. */
    private fun enc(segment: String): String {
        val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-~"
        val out = StringBuilder()
        for (b in segment.toByteArray(Charsets.UTF_8)) {
            val u = b.toInt() and 0xFF
            val ch = u.toChar()
            if (ch in safe) out.append(ch) else out.append("%%%02X".format(u))
        }
        return out.toString()
    }

    fun listPath(chatId: String): String = "/api/desk/chats/${enc(chatId)}/checkpoints"

    fun previewPath(chatId: String, checkpointId: String, mode: CheckpointMode): String =
        "/api/desk/chats/${enc(chatId)}/checkpoints/${enc(checkpointId)}/preview?mode=${mode.wire}"

    fun restorePath(chatId: String, checkpointId: String): String =
        "/api/desk/chats/${enc(chatId)}/checkpoints/${enc(checkpointId)}/restore"
}

/** A restore attempt: [body] with sig "" (tier 0) is what is posted. */
class DeskPreparedRestore(
    val chatId: String, val checkpointId: String, val mode: CheckpointMode,
    val mutationId: String, val ts: Long, val signedText: String,
) {
    fun body(sig: String): String = DeskCheckpointApi.body(mode, mutationId, ts, sig).toString()
}

class CheckpointClient(
    private val transport: NeedsTransport,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    /** One chat's checkpoints, newest first. An answer about another chat is an error. */
    fun fetchCheckpoints(chatId: String): DeskResult<DeskCheckpointList> {
        val id = chatId.trim()
        return when (val r = exchange("GET", DeskCheckpointApi.listPath(id), null)) {
            is DeskResult.Ok -> {
                val st = CheckpointParse.list(r.value)
                if (st != null && st.id == id) DeskResult.Ok(st)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the checkpoints for this chat")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskCheckpointList>)
        }
    }

    /** What restoring [checkpointId] in [mode] would change. Read-only; echoes must match. */
    fun fetchPreview(chatId: String, checkpointId: String, mode: CheckpointMode): DeskResult<DeskCheckpointPreview> {
        val id = chatId.trim(); val cid = checkpointId.trim()
        return when (val r = exchange("GET", DeskCheckpointApi.previewPath(id, cid, mode), null)) {
            is DeskResult.Ok -> {
                val st = CheckpointParse.preview(r.value)
                if (st != null && st.id == id && st.checkpointId == cid && st.mode == mode) DeskResult.Ok(st)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the restore preview for this chat")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskCheckpointPreview>)
        }
    }

    /** One fresh mutation_id per restore attempt, exactly like the queue: a retry is a new attempt. */
    fun prepareRestore(chatId: String, checkpointId: String, mode: CheckpointMode): DeskPreparedRestore {
        val id = chatId.trim(); val cid = checkpointId.trim()
        val mid = newId(); val ts = nowSec()
        return DeskPreparedRestore(id, cid, mode, mid, ts, DeskCheckpointApi.signedText(mid, ts, id, cid, mode))
    }

    /** Post one restore (tier 0, sig ""). The echo must name this chat/checkpoint/mode. */
    fun sendRestore(p: DeskPreparedRestore, sig: String): DeskResult<DeskCheckpointRestored> =
        when (val r = exchange("POST", DeskCheckpointApi.restorePath(p.chatId, p.checkpointId), p.body(sig))) {
            is DeskResult.Ok -> {
                val st = CheckpointParse.restored(r.value)
                if (st != null && st.id == p.chatId && st.checkpointId == p.checkpointId && st.mode == p.mode)
                    DeskResult.Ok(st)
                else DeskResult.Error(502, "relay_bad_response", "mc-pi did not confirm the restore for this chat")
            }
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<DeskCheckpointRestored>)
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

/** The checkpoint calls as the UI sees them. Suspend functions are main-safe; no fingerprint (tier 0). */
object Checkpoints {
    private fun client(c: Context): CheckpointClient {
        val app = c.applicationContext
        return CheckpointClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?) = Api.raw(app, method, path, bodyText)
        })
    }

    suspend fun fetch(c: Context, chatId: String): DeskResult<DeskCheckpointList> =
        withContext(Dispatchers.IO) { client(c).fetchCheckpoints(chatId) }

    suspend fun preview(c: Context, chatId: String, checkpointId: String, mode: CheckpointMode): DeskResult<DeskCheckpointPreview> =
        withContext(Dispatchers.IO) { client(c).fetchPreview(chatId, checkpointId, mode) }

    /**
     * Restore one checkpoint in [mode]: posts straight away with sig "" (tier 0,
     * no fingerprint). The caller's preview + Deny/Allow confirm is the gate.
     */
    suspend fun restore(c: Context, chatId: String, checkpointId: String, mode: CheckpointMode): DeskResult<DeskCheckpointRestored> =
        withContext(Dispatchers.IO) {
            val cl = client(c)
            cl.sendRestore(cl.prepareRestore(chatId, checkpointId, mode), "")
        }
}
