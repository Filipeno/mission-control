package cz.filip.missioncontrol.notes

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.time.ZoneOffset

class NotesQueueTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun enqueuePersistAndMarkSentDeletesLocalFile() {
        val queueFile = File(tmp.root, "notes_queue.json")
        val audio = tmp.newFile("lecture1.m4a").apply { writeText("audio-bytes") }
        var t = 1000L
        val store = NotesQueueStore(queueFile, nowMs = { t })

        val item = store.enqueue(
            filePath = audio.absolutePath,
            fileName = "lecture1.m4a",
            mimeType = "audio/mp4",
            recordedAt = "2026-12-10T13:20:10+01:00",
            subject = "Math",
        )
        assertEquals(UploadState.QUEUED, item.state)
        assertEquals(listOf(item.id), store.pendingIds())

        // Reload from disk to verify JSON persistence.
        val reloaded = NotesQueueStore(queueFile, nowMs = { t })
        assertEquals(1, reloaded.list().size)
        assertEquals("Math", reloaded.get(item.id)?.subject)

        t = 2000L
        reloaded.markUploading(item.id)
        assertEquals(UploadState.UPLOADING, reloaded.get(item.id)?.state)
        assertTrue(audio.exists())

        t = 3000L
        reloaded.markSent(item.id, deleteFile = true)
        assertEquals(UploadState.SENT, reloaded.get(item.id)?.state)
        assertFalse("Local file must be deleted after 2xx", audio.exists())
    }

    @Test
    fun transientErrorsRetryUntilMaxAttemptsThenFailPreservingFile() {
        val queueFile = File(tmp.root, "notes_queue.json")
        val audio = tmp.newFile("lecture2.m4a").apply { writeText("keep-me") }
        val store = NotesQueueStore(queueFile)
        val item = store.enqueue(audio.absolutePath, "lecture2.m4a", "audio/mp4", "2026-12-10T14:00:00+01:00")

        // Attempt 1 & 2: 503 -> stay QUEUED, needRetry = true
        repeat(2) {
            val needRetry = NotesUploadWorker.processPendingQueue(store, maxAttempts = 3) {
                UploadResult(503, "busy", isSuccess = false, isPermanentError = false, errorMessage = "HTTP 503")
            }
            assertTrue(needRetry)
            assertEquals(UploadState.QUEUED, store.get(item.id)?.state)
            assertTrue(audio.exists())
        }

        // Attempt 3: reaches maxAttempts -> FAILED, needRetry = false, file still preserved
        val needRetryFinal = NotesUploadWorker.processPendingQueue(store, maxAttempts = 3) {
            UploadResult(503, "busy", isSuccess = false, isPermanentError = false, errorMessage = "HTTP 503")
        }
        assertFalse(needRetryFinal)
        val failed = store.get(item.id)!!
        assertEquals(UploadState.FAILED, failed.state)
        assertEquals(3, failed.attempts)
        assertEquals("HTTP 503", failed.lastError)
        assertTrue("Local file must not be deleted on failure", audio.exists())

        // Manual retry resets to QUEUED and succeeds on 200
        store.retry(item.id)
        assertEquals(UploadState.QUEUED, store.get(item.id)?.state)
        assertNull(store.get(item.id)?.lastError)

        val needRetryAfter = NotesUploadWorker.processPendingQueue(store, maxAttempts = 3) {
            UploadResult(200, """{"ok":true}""", isSuccess = true, isPermanentError = false)
        }
        assertFalse(needRetryAfter)
        assertEquals(UploadState.SENT, store.get(item.id)?.state)
        assertFalse(audio.exists())
    }

    @Test
    fun permanent4xxFailsImmediatelyWithoutRetry() {
        val queueFile = File(tmp.root, "notes_queue.json")
        val audio = tmp.newFile("lecture3.m4a").apply { writeText("data") }
        val store = NotesQueueStore(queueFile)
        val item = store.enqueue(audio.absolutePath, "lecture3.m4a", "audio/mp4", "2026-12-10T15:00:00+01:00")

        val needRetry = NotesUploadWorker.processPendingQueue(store, maxAttempts = 5) {
            UploadResult(401, "unauthorized", isSuccess = false, isPermanentError = true, errorMessage = "HTTP 401")
        }
        assertFalse(needRetry)
        assertEquals(UploadState.FAILED, store.get(item.id)?.state)
        assertTrue(audio.exists())
    }

    @Test
    fun recoverStaleUploadingResetsToQueued() {
        val queueFile = File(tmp.root, "notes_queue.json")
        val store = NotesQueueStore(queueFile)
        val item = store.enqueue("/tmp/a.m4a", "a.m4a", "audio/mp4", "2026-12-10T10:00:00+01:00")
        store.markUploading(item.id)
        assertEquals(1, store.recoverStaleUploading())
        assertEquals(UploadState.QUEUED, store.get(item.id)?.state)
    }

    @Test
    fun multipartUploadSendsExpectedFieldsAndAuthHeader() {
        val audio = tmp.newFile("sample.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        var receivedMethod = ""
        var receivedAuth = ""
        var receivedContentType = ""
        var receivedBody = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/notes/upload") { ex ->
            receivedMethod = ex.requestMethod
            receivedAuth = ex.requestHeaders.getFirst("Authorization").orEmpty()
            receivedContentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
            receivedBody = ex.requestBody.readBytes().toString(Charsets.ISO_8859_1)
            val resp = """{"ok":true}""".toByteArray()
            ex.sendResponseHeaders(201, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val port = server.address.port
            val res = NotesUploader.uploadMultipart(
                urlString = "http://127.0.0.1:$port/api/notes/upload",
                token = "secret-device-token",
                file = audio,
                fileName = "sample.m4a",
                mimeType = "audio/mp4",
                recordedAt = "2026-12-10T13:20:10+01:00",
                subject = "Physics",
                transcribeMode = TranscribeMode.Best,
            )
            assertTrue(res.isSuccess)
            assertEquals(201, res.code)
            assertEquals("POST", receivedMethod)
            assertEquals("Bearer secret-device-token", receivedAuth)
            assertTrue(receivedContentType.startsWith("multipart/form-data; boundary="))
            assertTrue(receivedBody.contains("name=\"recorded_at\""))
            assertTrue(receivedBody.contains("2026-12-10T13:20:10+01:00"))
            assertTrue(receivedBody.contains("name=\"subject\""))
            assertTrue(receivedBody.contains("Physics"))
            assertTrue(receivedBody.contains("name=\"transcribe_mode\"\r\n\r\nbig\r\n"))
            assertTrue(receivedBody.contains("name=\"file\"; filename=\"sample.m4a\""))
            assertNotNull(receivedBody)
        } finally {
            server.stop(0)
        }
    }

    /** mc-desk refuses any other value with 400, which the queue treats as a permanent failure. */
    @Test
    fun transcribeModeIdsAreTheOnesTheServerAccepts() {
        assertEquals(listOf("auto", "laptop", "pc", "big", "ram"), TranscribeMode.entries.map { it.id })
        assertEquals(TranscribeMode.Auto, TranscribeMode.of("cloud"))
        assertEquals(TranscribeMode.Auto, TranscribeMode.of(null))
    }

    @Test
    fun transcribeModeSurvivesRestartRetryAndReachesTheUploader() {
        val queueFile = File(tmp.root, "notes_queue.json")
        val audio = tmp.newFile("lecture5.m4a").apply { writeText("x") }
        val item = NotesQueueStore(queueFile).enqueue(
            audio.absolutePath, "lecture5.m4a", "audio/mp4", "2026-12-23T10:00:00+01:00", transcribeMode = TranscribeMode.Laptop,
        )
        val store = NotesQueueStore(queueFile)
        store.markFailed(item.id, "HTTP 503")
        store.retry(item.id)
        val seen = mutableListOf<TranscribeMode>()
        NotesUploadWorker.processPendingQueue(store) { seen += it.transcribeMode; UploadResult(201, "", isSuccess = true, isPermanentError = false) }
        assertEquals(listOf(TranscribeMode.Laptop), seen)
    }

    @Test
    fun queueFileFromAnOlderVersionLoadsAsAuto() {
        val queueFile = File(tmp.root, "notes_queue.json")
        queueFile.writeText("""[{"id":"a","filePath":"/x/a.m4a","fileName":"a.m4a","recordedAt":"","subject":"","state":"QUEUED","createdAtMs":1}]""")
        assertEquals(TranscribeMode.Auto, NotesQueueStore(queueFile).get("a")?.transcribeMode)
    }

    @Test
    fun millisToIsoLocalFormatsOffset() {
        val iso = NotesTime.millisToIsoLocal(0L, ZoneOffset.ofHours(1))
        assertEquals("1970-01-01T01:00+01:00", iso.take(22).let {
            // OffsetDateTime.toString() omits :00 seconds when seconds == 0
            iso
        })
        assertTrue(iso.endsWith("+01:00"))
    }
}
