package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Stage12184ApiTest {
    @Test fun parseStage18SubagentsAndMemory() {
        val d = Stage12184Parse.stage18(JSONObject("""{
          "needs_count":2,
          "doctor":{"ok":true,"runtime_ram_mb":128,"checks":[]},
          "subagents":{"counts":{"running":1,"done":3,"failed":1,"stale_running":1},
            "tree":[{"id":"sa-1","label":"root","kind":"chat","status":"running",
              "children":[{"id":"sa-2","label":"child","kind":"subagent",
                "status":"done","note":"ok","orphan":true}]}]},
          "memory":{"stats":{"total":2,"pinned":1},
            "entries":[{"id":"m1","title":"pref","scope":"global",
              "body":"short","pinned":true},
             {"id":"m2","title":"proj","scope":"project","project":"mc-desk",
              "body":"note"}]}}"""))
        assertEquals(2, d.needsCount)
        assertEquals(1, d.subRunning); assertEquals(3, d.subDone)
        assertEquals(1, d.subFailed); assertEquals(1, d.subStale)
        assertEquals(2, d.subagents.size)
        assertEquals(0, d.subagents[0].depth)
        assertEquals(1, d.subagents[1].depth)
        assertEquals("child", d.subagents[1].label)
        assertTrue(d.subagents[1].orphan)
        assertEquals(2, d.memoryTotal); assertEquals(1, d.memoryPinned)
        assertEquals(2, d.memory.size)
        assertEquals("mc-desk", d.memory[1].project)
    }

    @Test fun parseStage18WithoutNewSections() {
        val d = Stage12184Parse.stage18(JSONObject("""{"needs_count":0}"""))
        assertTrue(d.subagents.isEmpty())
        assertTrue(d.memory.isEmpty())
        assertEquals(0, d.memoryTotal)
    }
}
