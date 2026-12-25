package cz.filip.missioncontrol

import cz.filip.missioncontrol.data.WorkApi
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkApiTest {
    @Test fun parsesTheQueue() {
        val w = WorkApi.parse(JSONObject("""{"available":true,"paused":false,
            "accounts":[{"id":"main","own":2,"cap":3,"five_hour_pct":64},{"id":"second","own":0,"cap":3}],
            "items":[{"id":"q-1","title":"T","goal":"G","folder":"D:\\x","claims":["D:\\y"],"state":"running","chat_id":"c"},{"title":"no id"}]}"""))!!
        assertFalse(w.paused)
        assertEquals(listOf(64, null), w.accounts.map { it.fiveHourPct })
        assertEquals(1, w.items.size)
        assertEquals("Working", WorkApi.stateWord(w.items[0].state))
        assertFalse(w.items[0].finished)
    }

    @Test fun halfAnswersAreNotAQueue() {
        assertNull(WorkApi.parse(JSONObject("{}")))
        assertNull(WorkApi.parse(JSONObject("""{"error":"mc_offline"}""")))
    }

    @Test fun bodiesCarryOnlyWhatThePiAccepts() {
        assertEquals(setOf("on", "mutation_id", "ts", "sig"), WorkApi.switchBody(true).keys().asSequence().toSet())
        val add = WorkApi.addBody(" a ", "b", "c", "")
        assertEquals(setOf("title", "goal", "folder", "mutation_id", "ts", "sig"), add.keys().asSequence().toSet())
        assertEquals("a", add.getString("title"))
        assertTrue(WorkApi.addBody("a", "b", "c", "second").has("account"))
    }
}
