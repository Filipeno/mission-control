package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class ApiError(val code: Int, message: String, val detail: String = "") : Exception(message) {
    /** The server's sentence when it sent one ([message] is then often only its error code). */
    val plain: String get() = detail.ifBlank { message ?: "Failed" }
}

/** One HTTP answer from mc-pi: status and parsed JSON body ({} when the body was not JSON). */
class RawReply(val status: Int, val json: JSONObject)

/** Blocking calls to mc-pi. Call from Dispatchers.IO or a background thread. */
object Api {
    fun call(c: Context, method: String, path: String, body: JSONObject? = null, timeoutMs: Int = 8000, token: String? = Store.token(c)): JSONObject {
        val r = raw(c, method, path, body?.toString(), timeoutMs, token)
        if (r.status >= 400) throw ApiError(r.status, r.json.optString("error").ifBlank { "Error ${r.status}" }, r.json.optString("detail"))
        return r.json
    }

    /**
     * Like [call] but returns every HTTP status (also 4xx/5xx) with its JSON body, and sends [bodyText] byte for byte
     * (a retried Needs tap must repeat the exact signed body). Throws [ApiError] with code 0 when mc-pi can't be reached.
     */
    fun raw(c: Context, method: String, path: String, bodyText: String? = null, timeoutMs: Int = 8000, token: String? = Store.token(c)): RawReply {
        val base = Store.baseUrl(c)
        if (base.isBlank()) throw ApiError(0, "No Pi address set")
        val conn = open(base, method, path)
        try {
            conn.connectTimeout = 4000
            conn.readTimeout = timeoutMs
            send(conn, method, path, token, bodyText?.toByteArray(Charsets.UTF_8), "application/json", AndroidTapKey)
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return RawReply(code, runCatching { JSONObject(text) }.getOrElse { JSONObject() })
        } catch (e: IOException) {
            throw ApiError(0, "Pi not reachable (home Wi-Fi or VPN?)")
        } finally {
            conn.disconnect()
        }
    }

    /** Raw bytes (pictures) or an upload of raw bytes (audio). Blocking. */
    fun bytes(c: Context, path: String, upload: ByteArray? = null, contentType: String = "application/octet-stream"): ByteArray {
        val method = if (upload != null) "POST" else "GET"
        val conn = open(Store.baseUrl(c), method, path)
        try {
            conn.connectTimeout = 4000
            conn.readTimeout = 30000
            send(conn, method, path, Store.token(c), upload, contentType, AndroidTapKey)
            if (conn.responseCode >= 400) throw ApiError(conn.responseCode, "Error ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } catch (e: IOException) {
            throw ApiError(0, "Pi not reachable (home Wi-Fi or VPN?)")
        } finally {
            conn.disconnect()
        }
    }

    /** The connection for [path]; a write's path is encoded first, so the signed text is the sent one. */
    internal fun open(base: String, method: String, path: String): HttpURLConnection = try {
        URL(base + if (TapSign.isWrite(method)) TapSign.encodePath(path) else path).openConnection() as HttpURLConnection
    } catch (e: Exception) {
        throw ApiError(0, "Bad Pi address")
    }

    /**
     * Method, headers and body. Every write with a login token is signed by the phone's approval key, at send time
     * (a retried body gets a fresh time and nonce). If the key cannot sign, the write goes unsigned and mc-pi,
     * when it enforces, refuses it.
     */
    internal fun send(conn: HttpURLConnection, method: String, path: String, token: String?, body: ByteArray?,
                      contentType: String, signer: TapSigner) {
        conn.requestMethod = method
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        if (token != null && TapSign.isWrite(method)) {
            runCatching { TapSign.requestHeaders(signer, method, TapSign.encodePath(path), body ?: ByteArray(0)) }
                .getOrNull()?.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", contentType)
            conn.outputStream.use { it.write(body) }
        }
    }

    /**
     * GET raw bytes with a hard cap (artifact downloads): refuses before reading when the
     * declared length is over [maxBytes], and while reading when the body grows past it.
     * Throws ApiError(413) over the cap, ApiError(0) when mc-pi can't be reached. Blocking.
     */
    fun bytesCapped(c: Context, path: String, maxBytes: Long, timeoutMs: Int = 60_000): ByteArray {
        val base = Store.baseUrl(c)
        if (base.isBlank()) throw ApiError(0, "No Pi address set")
        val conn = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw ApiError(0, "Bad Pi address")
        }
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 4000
            conn.readTimeout = timeoutMs
            Store.token(c)?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            val code = conn.responseCode
            if (code >= 400) {
                val text = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                val err = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw ApiError(code, err.ifBlank { "Error $code" })
            }
            if (conn.contentLengthLong > maxBytes) throw ApiError(413, "too_large")
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size().toLong() + n > maxBytes) throw ApiError(413, "too_large")
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw ApiError(0, "Pi not reachable (home Wi-Fi or VPN?)")
        } finally {
            conn.disconnect()
        }
    }

    /** A write mc-pi hands on to the PC: mc-pi waits up to 15 s for it, so the phone waits longer than that. */
    fun relayPost(c: Context, path: String, body: JSONObject) = call(c, "POST", path, body, timeoutMs = 20_000)

    fun get(c: Context, path: String) = call(c, "GET", path)
    fun post(c: Context, path: String, body: JSONObject = JSONObject()) = call(c, "POST", path, body)
}
