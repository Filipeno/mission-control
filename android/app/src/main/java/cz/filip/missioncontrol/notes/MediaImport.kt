package cz.filip.missioncontrol.notes

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

/** Turns an audio/video Uri (share target or in-app picker) into a queued upload. Shared by both entry points. */
object MediaImport {
    private val exts = mapOf(
        "m4a" to "audio/mp4", "mp3" to "audio/mpeg", "wav" to "audio/wav", "ogg" to "audio/ogg", "oga" to "audio/ogg",
        "aac" to "audio/aac", "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
    )

    fun displayName(c: Context, u: Uri): String =
        runCatching {
            c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "shared.m4a"

    fun mimeOf(c: Context, u: Uri, name: String): String {
        c.contentResolver.getType(u)?.takeIf { it.startsWith("audio/") || it.startsWith("video/") }?.let { return it }
        return exts[name.substringAfterLast('.', "").lowercase()] ?: "audio/mp4"
    }

    fun recordedAt(c: Context, u: Uri): String {
        val ms = runCatching {
            if (u.scheme == "file" && u.path != null) {
                File(u.path!!).lastModified().takeIf { it > 0L }
            } else {
                c.contentResolver.query(
                    u,
                    arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED, MediaStore.MediaColumns.DATE_MODIFIED),
                    null, null, null,
                )?.use { cur ->
                    if (!cur.moveToFirst()) null
                    else {
                        val docIdx = cur.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        val mediaIdx = cur.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        val raw = when {
                            docIdx >= 0 && !cur.isNull(docIdx) -> cur.getLong(docIdx)
                            mediaIdx >= 0 && !cur.isNull(mediaIdx) -> cur.getLong(mediaIdx)
                            else -> 0L
                        }
                        when {
                            raw <= 0L -> null
                            raw < 10_000_000_000L -> raw * 1000L   // seconds -> millis
                            else -> raw
                        }
                    }
                }
            }
        }.getOrNull()
        return if (ms != null && ms > 0L) NotesTime.millisToIsoLocal(ms) else NotesTime.nowIsoLocal()
    }

    fun copyToStorage(c: Context, u: Uri, displayName: String): File {
        val cleanName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "shared_audio.m4a" }
        val dst = File(NotesQueue.recordingsDir(c), "${System.currentTimeMillis()}_$cleanName")
        c.contentResolver.openInputStream(u)?.use { ins ->
            dst.outputStream().use { ins.copyTo(it, 64 * 1024) }
        } ?: throw IllegalStateException("Cannot read shared file")
        return dst
    }

    /** Blocking (copies the file): call off the main thread. */
    fun enqueue(c: Context, u: Uri, subject: String = "", transcribeMode: TranscribeMode = TranscribeMode.Auto) {
        val name = displayName(c, u)
        NotesQueue.enqueueAndUpload(c, copyToStorage(c, u, name), name, mimeOf(c, u, name), recordedAt(c, u), subject, transcribeMode)
    }
}
