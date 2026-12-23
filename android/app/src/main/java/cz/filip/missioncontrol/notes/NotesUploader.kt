package cz.filip.missioncontrol.notes

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class UploadResult(
    val code: Int,
    val body: String,
    val isSuccess: Boolean,
    val isPermanentError: Boolean,
    val errorMessage: String? = null,
)

/**
 * Streams a multipart/form-data POST to `<mc-desk base URL>/api/notes/upload`.
 * Fields: `recorded_at`, optional `subject`, `transcribe_mode`, and `file`.
 */
object NotesUploader {
    fun uploadMultipart(
        urlString: String,
        token: String?,
        file: File,
        fileName: String,
        mimeType: String,
        recordedAt: String,
        subject: String,
        transcribeMode: TranscribeMode = TranscribeMode.Auto,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 120_000,
    ): UploadResult {
        if (!file.exists()) {
            return UploadResult(0, "", isSuccess = false, isPermanentError = true, errorMessage = "Local file missing")
        }
        val boundary = "----McNotes${UUID.randomUUID().toString().replace("-", "")}"
        val safeName = fileName.replace("\"", "_").replace("\r", "").replace("\n", "")
        val safeMime = mimeType.ifBlank { "application/octet-stream" }

        val preamble = buildString {
            appendTextField(boundary, "recorded_at", recordedAt)
            if (subject.isNotBlank()) {
                appendTextField(boundary, "subject", subject.trim())
            }
            appendTextField(boundary, "transcribe_mode", transcribeMode.id)
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"file\"; filename=\"").append(safeName).append("\"\r\n")
            append("Content-Type: ").append(safeMime).append("\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)

        val epilogue = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val totalLength = preamble.size.toLong() + file.length() + epilogue.size.toLong()

        val conn = try {
            URL(urlString).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return UploadResult(0, "", isSuccess = false, isPermanentError = true, errorMessage = "Bad URL: ${e.message}")
        }

        return try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.useCaches = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setFixedLengthStreamingMode(totalLength)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (!token.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }

            conn.outputStream.use { out ->
                out.write(preamble)
                file.inputStream().use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.write(epilogue)
                out.flush()
            }

            val code = conn.responseCode
            val body = (if (code < 400) conn.inputStream else conn.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()

            when {
                code in 200..299 -> UploadResult(code, body, isSuccess = true, isPermanentError = false)
                code == 408 || code == 429 || code >= 500 -> UploadResult(
                    code, body, isSuccess = false, isPermanentError = false,
                    errorMessage = "HTTP $code${body.take(100).let { if (it.isNotBlank()) ": $it" else "" }}"
                )
                else -> UploadResult(
                    code, body, isSuccess = false, isPermanentError = true,
                    errorMessage = "HTTP $code${body.take(100).let { if (it.isNotBlank()) ": $it" else "" }}"
                )
            }
        } catch (e: IOException) {
            UploadResult(0, "", isSuccess = false, isPermanentError = false, errorMessage = e.message ?: "Network error")
        } finally {
            conn.disconnect()
        }
    }

    private fun StringBuilder.appendTextField(boundary: String, name: String, value: String) {
        append("--").append(boundary).append("\r\n")
        append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
        append(value).append("\r\n")
    }
}
