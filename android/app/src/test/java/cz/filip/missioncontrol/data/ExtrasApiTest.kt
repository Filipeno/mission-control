package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtrasApiTest {
    @Test fun parseDropsUnknownAndKeepsUnknownCost() {
        val d = ExtrasParse.parse(JSONObject("""{"captures":[
          {"id":"cap-1","ts":"t","source":"share","text":"idea","status":"inbox"},
          {"id":"cap-2","status":"bogus","text":"drop"}],
          "events":[{"id":"ev-1","kind":"helper","title":"synthetic","side_effect":true},
                    {"id":"ev-2","kind":"chat","title":"turn","cost_usd":0.42}],
          "verifies":[{"ts":"t","pass":true,"exit_code":0,"argv":["go","test"]}],
          "known_cost_usd":0.42,"unknown_cost_rows":1}"""))
        assertEquals(1, d.captures.size)
        assertEquals(2, d.events.size)
        assertNull(d.events[0].costUsd)
        assertEquals(0.42, d.events[1].costUsd!!, 0.001)
        assertTrue(d.verifies[0].pass)
        assertEquals(1, d.unknownCostRows)
    }

    @Test fun paletteNavIncludesExtras() {
        for (a in listOf("open_capture", "open_extras", "open_timeline", "open_digest", "open_verify"))
            assertTrue(a, a in PaletteActions.NAV)
    }
}
