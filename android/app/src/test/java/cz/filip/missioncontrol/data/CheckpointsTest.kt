package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

private class FakeCheckpointTransport : NeedsTransport {
    val sent = ArrayList<Triple<String, String, String?>>()
    var script = ArrayDeque<Any>()
    override fun send(method: String, path: String, bodyText: String?): RawReply {
        sent += Triple(method, path, bodyText)
        val n = script.removeFirstOrNull() ?: RawReply(200, JSONObject("""{"id":"c1","checkpoints":[]}"""))
        if (n is IOException) throw n
        if (n is ApiError) throw n
        return n as RawReply
    }
}

private const val LIST = """{"id":"c1","undo_checkpoint_id":"cp2","checkpoints":[
 {"id":"cp2","label":"before fix","created_at":"2026-12-18T20:31:00Z","turn":4,"message_count":9,
  "files_changed":3,"insertions":40,"deletions":5,"summary":"edits in SessionScreen"},
 {"id":"cp1","created_at":"2026-12-18T20:10:00Z","turn":"3","files_changed":2.5},
 {"id":"cp2","label":"dupe dropped"},
 {"label":"no id dropped"}]}"""

class CheckpointsTest {
    @Test fun parsesListStrictly() {
        val l = CheckpointParse.list(JSONObject(LIST))!!
        assertEquals(listOf("cp2", "cp1"), l.checkpoints.map { it.id })
        assertEquals(4, l.checkpoints[0].turn)
        assertEquals(40, l.checkpoints[0].insertions)
        assertNull(l.checkpoints[1].turn)          // "3" is not a number
        assertNull(l.checkpoints[1].filesChanged)  // 2.5 is not a count
        assertEquals("cp2", l.undoTarget()!!.id)   // daemon-named undo target wins
    }

    @Test fun undoTargetFallsBackToNewest() {
        val l = CheckpointParse.list(JSONObject(
            """{"id":"c1","checkpoints":[{"id":"a"},{"id":"b"}]}"""))!!
        assertEquals("a", l.undoTarget()!!.id)
        val empty = CheckpointParse.list(JSONObject("""{"id":"c1","checkpoints":[]}"""))!!
        assertNull(empty.undoTarget())
    }

    @Test fun malformedListIsNullNotEmpty() {
        assertNull(CheckpointParse.list(JSONObject("""{"id":"c1"}""")))
        assertNull(CheckpointParse.list(JSONObject("""{"id":"c1","checkpoints":{}}""")))
    }

    @Test fun parsesPreviewAndRejectsBadMode() {
        val p = CheckpointParse.preview(JSONObject("""{"id":"c1","checkpoint_id":"cp2","mode":"both",
            "files":[{"path":"a.kt","action":"restore","insertions":3,"deletions":1},{"path":"a.kt"}],
            "files_changed":1,"insertions":3,"deletions":1,"messages_removed":2}"""))!!
        assertEquals(CheckpointMode.Both, p.mode)
        assertEquals(1, p.files.size)
        assertEquals(2, p.messagesRemoved)
        assertNull(CheckpointParse.preview(JSONObject(
            """{"id":"c1","checkpoint_id":"cp2","mode":"everything","files":[]}""")))
        assertNull(CheckpointParse.preview(JSONObject(
            """{"id":"c1","checkpoint_id":"cp2","mode":"files"}""")))  // no files array
    }

    @Test fun restoredNeedsRealTrue() {
        assertNull(CheckpointParse.restored(JSONObject(
            """{"id":"c1","checkpoint_id":"cp2","mode":"files","restored":"true"}""")))
        val r = CheckpointParse.restored(JSONObject(
            """{"id":"c1","checkpoint_id":"cp2","mode":"files","restored":true,
                "checkpoints":[{"id":"cp1"}]}"""))!!
        assertEquals(listOf("cp1"), r.checkpoints!!.map { it.id })
    }

    @Test fun tiersAreZeroForKnownModesOnly() {
        assertEquals("0", DeskCheckpointApi.tier("files"))
        assertEquals("0", DeskCheckpointApi.tier("conversation"))
        assertEquals("0", DeskCheckpointApi.tier("both"))
        assertEquals("H", DeskCheckpointApi.tier("everything"))
        assertEquals("H", DeskCheckpointApi.tier(""))
    }

    @Test fun pathsEncodeIds() {
        assertEquals("/api/desk/chats/c%201/checkpoints", DeskCheckpointApi.listPath("c 1"))
        assertEquals("/api/desk/chats/c1/checkpoints/cp%2F2/preview?mode=files",
            DeskCheckpointApi.previewPath("c1", "cp/2", CheckpointMode.Files))
        assertEquals("/api/desk/chats/c1/checkpoints/cp2/restore",
            DeskCheckpointApi.restorePath("c1", "cp2"))
    }

    @Test fun restorePostsTier0Envelope() {
        val tr = FakeCheckpointTransport()
        tr.script += RawReply(200, JSONObject(
            """{"id":"c1","checkpoint_id":"cp2","mode":"both","restored":true}"""))
        val cl = CheckpointClient(tr, newId = { "m1" }, nowSec = { 123L })
        val p = cl.prepareRestore("c1", "cp2", CheckpointMode.Both)
        assertTrue(p.signedText.startsWith("desk-chat-checkpoint-restore|m1|123|"))
        val r = cl.sendRestore(p, "")
        assertTrue(r is DeskResult.Ok)
        val (method, path, body) = tr.sent[0]
        assertEquals("POST", method)
        assertEquals("/api/desk/chats/c1/checkpoints/cp2/restore", path)
        val b = JSONObject(body!!)
        assertEquals("both", b.getString("mode"))
        assertEquals("m1", b.getString("mutation_id"))
        assertEquals(123L, b.getLong("ts"))
        assertEquals("", b.getString("sig"))       // tier 0: no fingerprint signature
        assertEquals(4, b.length())                // no unknown fields for mc-pi to refuse
    }

    @Test fun wrongChatEchoIsError() {
        val tr = FakeCheckpointTransport()
        tr.script += RawReply(200, JSONObject("""{"id":"other","checkpoints":[]}"""))
        val r = CheckpointClient(tr).fetchCheckpoints("c1")
        assertTrue(r is DeskResult.Error)
        assertEquals(502, (r as DeskResult.Error).status)
    }

    @Test fun notConfiguredAndOfflineMap() {
        val tr = FakeCheckpointTransport()
        tr.script += RawReply(404, JSONObject("""{"error":"not_configured"}"""))
        assertTrue(CheckpointClient(tr).fetchCheckpoints("c1") is DeskResult.NotConfigured)
        tr.script += IOException("down")
        assertTrue(CheckpointClient(tr).fetchCheckpoints("c1") is DeskResult.Offline)
    }
}
