package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTest {
    @Test fun parseProjectsAndItems() {
        val projects = PlanParse.projects(JSONObject(
            """{"projects":[{"id":"p1","title":"Mission Control","goal":"ship","version":2},{"id":"p2","name":"School"},{"title":"no id"}]}"""))
        assertEquals(listOf("p1", "p2"), projects.map { it.id })          // a row without an id is dropped
        assertEquals("School", projects[1].title)                          // name falls back to title
        val items = PlanParse.items(JSONObject(
            """{"items":[{"id":"i1","title":"Ship","status":"doing","project_id":"p1","chat_id":"c1","goal":"g","version":3},
                         {"id":"i2","title":"Odd","status":"later"}]}"""))
        assertEquals("doing", items[0].status)
        assertEquals(3, items[0].version)
        assertEquals("todo", items[1].status)                              // unknown status reads as todo
    }

    @Test fun snapshotOfflineIfEitherReadIs() {
        val ok = JSONObject("""{"projects":[],"mc_online":true,"age_s":0}""")
        val off = JSONObject("""{"items":[],"mc_online":false,"cached":true,"age_s":420,"error":"mc_offline"}""")
        val s = PlanParse.snapshot(ok, off)
        assertFalse(s.mcOnline); assertTrue(s.cached); assertEquals(420, s.ageS); assertEquals("mc_offline", s.error)
        val fresh = PlanParse.snapshot(ok, JSONObject("""{"items":[],"mc_online":true}"""))
        assertTrue(fresh.mcOnline); assertNull(fresh.error)
    }

    @Test fun statusCycle() {
        assertEquals("doing", planNextStatus("todo"))
        assertEquals("done", planNextStatus("doing"))
        assertEquals("todo", planNextStatus("done"))
        assertEquals("doing", planNextStatus("blocked"))
        assertEquals("todo", planNextStatus("bogus"))
    }

    @Test fun errorMapping() {
        assertTrue(PlanErrors.map(200, JSONObject("{}")) is PlanResult.Ok)
        assertTrue(PlanErrors.map(401, JSONObject("{}")) is PlanResult.Unauthorized)
        assertTrue(PlanErrors.map(401, JSONObject("{}")).shouldLogOut)
        assertTrue(PlanErrors.map(503, JSONObject("""{"error":"mc_offline"}""")) is PlanResult.Offline)
        assertTrue(PlanErrors.map(502, JSONObject("""{"error":"relay_auth"}""")) is PlanResult.Offline)
        val conflict = PlanErrors.map(409, JSONObject(
            """{"error":"version_conflict","item":{"id":"i1","title":"Ship","status":"done","version":4}}"""))
        assertTrue(conflict is PlanResult.Conflict)
        assertEquals("done", (conflict as PlanResult.Conflict).item?.status)
        assertTrue(PlanErrors.map(404, JSONObject("""{"error":"not_configured"}""")) is PlanResult.Invalid)
        assertFalse(PlanErrors.map(503, JSONObject("{}")).shouldLogOut)
    }

    @Test fun timelineParse() {
        val rows = PlanParse.timeline(JSONObject(
            """{"timeline":[{"id":"t1","at":"2026-12-18T10:00:00Z","kind":"created","title":"Ship","item_id":"i1"}]}"""))
        assertEquals(1, rows.size)
        assertEquals("created", rows[0].kind)
        assertEquals("i1", rows[0].itemId)
    }
}
