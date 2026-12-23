package cz.filip.missioncontrol.notes

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

enum class UploadState {
    QUEUED,
    UPLOADING,
    SENT,
    FAILED,
}

data class NoteUploadItem(
    val id: String,
    val filePath: String,
    val fileName: String,
    val mimeType: String,
    val recordedAt: String,
    val subject: String,
    val state: UploadState,
    val attempts: Int,
    val lastError: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val transcribeMode: TranscribeMode = TranscribeMode.Auto,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("filePath", filePath)
        .put("fileName", fileName)
        .put("mimeType", mimeType)
        .put("recordedAt", recordedAt)
        .put("subject", subject)
        .put("state", state.name)
        .put("attempts", attempts)
        .put("lastError", lastError ?: JSONObject.NULL)
        .put("createdAtMs", createdAtMs)
        .put("updatedAtMs", updatedAtMs)
        .put("transcribeMode", transcribeMode.id)

    companion object {
        fun fromJson(o: JSONObject): NoteUploadItem = NoteUploadItem(
            id = o.getString("id"),
            filePath = o.getString("filePath"),
            fileName = o.optString("fileName", File(o.getString("filePath")).name),
            mimeType = o.optString("mimeType", "audio/mp4"),
            recordedAt = o.optString("recordedAt", ""),
            subject = o.optString("subject", ""),
            state = runCatching { UploadState.valueOf(o.optString("state", "QUEUED")) }.getOrDefault(UploadState.QUEUED),
            attempts = o.optInt("attempts", 0),
            lastError = if (o.isNull("lastError")) null else o.optString("lastError").takeIf { it.isNotBlank() },
            createdAtMs = o.optLong("createdAtMs", 0L),
            updatedAtMs = o.optLong("updatedAtMs", 0L),
            transcribeMode = TranscribeMode.of(o.optString("transcribeMode")),
        )
    }
}

object NotesTime {
    fun nowIsoLocal(zone: ZoneId = ZoneId.systemDefault()): String =
        OffsetDateTime.now(zone).truncatedTo(ChronoUnit.SECONDS).toString()

    fun millisToIsoLocal(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS).toString()
}

/**
 * Persistent JSON-backed upload queue for class recordings and shared media.
 * Kept free of Android Context so it can be unit-tested on the JVM.
 */
class NotesQueueStore(
    private val queueFile: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val onChanged: ((List<NoteUploadItem>) -> Unit)? = null,
) {
    private val lock = Any()

    fun list(): List<NoteUploadItem> = synchronized(lock) {
        readLocked().sortedByDescending { it.createdAtMs }
    }

    fun pendingIds(): List<String> = synchronized(lock) {
        readLocked().filter { it.state == UploadState.QUEUED }.sortedBy { it.createdAtMs }.map { it.id }
    }

    fun get(id: String): NoteUploadItem? = synchronized(lock) {
        readLocked().firstOrNull { it.id == id }
    }

    fun enqueue(
        filePath: String,
        fileName: String,
        mimeType: String,
        recordedAt: String,
        subject: String = "",
        transcribeMode: TranscribeMode = TranscribeMode.Auto,
    ): NoteUploadItem = synchronized(lock) {
        val now = nowMs()
        val item = NoteUploadItem(
            id = UUID.randomUUID().toString(),
            filePath = filePath,
            fileName = fileName,
            mimeType = mimeType,
            recordedAt = recordedAt,
            subject = subject.trim(),
            state = UploadState.QUEUED,
            attempts = 0,
            lastError = null,
            createdAtMs = now,
            updatedAtMs = now,
            transcribeMode = transcribeMode,
        )
        val items = readLocked().toMutableList()
        items.add(item)
        writeLocked(items)
        item
    }

    fun markUploading(id: String): NoteUploadItem? = update(id) {
        it.copy(state = UploadState.UPLOADING, updatedAtMs = nowMs())
    }

    fun markSent(id: String, deleteFile: Boolean = true): NoteUploadItem? {
        val updated = update(id) {
            it.copy(state = UploadState.SENT, lastError = null, updatedAtMs = nowMs())
        }
        if (deleteFile && updated != null) {
            runCatching { File(updated.filePath).delete() }
        }
        return updated
    }

    fun markRetryPending(id: String, error: String): NoteUploadItem? = update(id) {
        it.copy(
            state = UploadState.QUEUED,
            attempts = it.attempts + 1,
            lastError = error.take(300),
            updatedAtMs = nowMs(),
        )
    }

    fun markFailed(id: String, error: String, incrementAttempts: Boolean = true): NoteUploadItem? = update(id) {
        it.copy(
            state = UploadState.FAILED,
            attempts = if (incrementAttempts) it.attempts + 1 else it.attempts,
            lastError = error.take(300),
            updatedAtMs = nowMs(),
        )
    }

    fun retry(id: String): NoteUploadItem? = update(id) {
        it.copy(state = UploadState.QUEUED, attempts = 0, lastError = null, updatedAtMs = nowMs())
    }

    fun remove(id: String, deleteFile: Boolean = true): Boolean = synchronized(lock) {
        val items = readLocked().toMutableList()
        val removed = items.firstOrNull { it.id == id } ?: return false
        items.removeAll { it.id == id }
        writeLocked(items)
        if (deleteFile) runCatching { File(removed.filePath).delete() }
        true
    }

    fun recoverStaleUploading(): Int = synchronized(lock) {
        val items = readLocked()
        var count = 0
        val next = items.map {
            if (it.state == UploadState.UPLOADING) {
                count++
                it.copy(state = UploadState.QUEUED, updatedAtMs = nowMs())
            } else {
                it
            }
        }
        if (count > 0) writeLocked(next)
        count
    }

    private fun update(id: String, transform: (NoteUploadItem) -> NoteUploadItem): NoteUploadItem? = synchronized(lock) {
        val items = readLocked()
        var result: NoteUploadItem? = null
        val next = items.map {
            if (it.id == id) {
                transform(it).also { u -> result = u }
            } else {
                it
            }
        }
        if (result != null) writeLocked(next)
        result
    }

    private fun readLocked(): List<NoteUploadItem> {
        if (!queueFile.exists()) return emptyList()
        val text = runCatching { queueFile.readText() }.getOrNull().orEmpty()
        if (text.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            (0 until arr.length()).map { NoteUploadItem.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun writeLocked(items: List<NoteUploadItem>) {
        queueFile.parentFile?.mkdirs()
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        val tmp = File(queueFile.parentFile, "${queueFile.name}.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(queueFile)) {
            queueFile.writeText(arr.toString())
            tmp.delete()
        }
        onChanged?.invoke(items.sortedByDescending { it.createdAtMs })
    }
}

/** App-wide queue accessor with Compose-observable snapshot. */
object NotesQueue {
    var items by mutableStateOf<List<NoteUploadItem>>(emptyList())
        private set

    @Volatile
    private var instance: NotesQueueStore? = null

    fun recordingsDir(c: Context): File = File(c.applicationContext.filesDir, "notes_recordings").apply { mkdirs() }

    fun store(c: Context): NotesQueueStore {
        instance?.let { return it }
        synchronized(this) {
            instance?.let { return it }
            val app = c.applicationContext
            val s = NotesQueueStore(File(app.filesDir, "notes_queue.json")) { updated ->
                items = updated
            }
            s.recoverStaleUploading()
            items = s.list()
            instance = s
            return s
        }
    }

    fun refresh(c: Context) {
        items = store(c).list()
    }

    fun enqueueAndUpload(
        c: Context,
        file: File,
        fileName: String,
        mimeType: String,
        recordedAt: String,
        subject: String = "",
        transcribeMode: TranscribeMode = TranscribeMode.Auto,
    ): NoteUploadItem {
        val item = store(c).enqueue(
            filePath = file.absolutePath,
            fileName = fileName,
            mimeType = mimeType,
            recordedAt = recordedAt,
            subject = subject,
            transcribeMode = transcribeMode,
        )
        NotesUploadWorker.schedule(c)
        return item
    }

    fun retryAndUpload(c: Context, id: String) {
        store(c).retry(id)
        NotesUploadWorker.schedule(c)
    }
}
