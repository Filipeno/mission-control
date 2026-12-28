package cz.filip.missioncontrol.ui

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeLogicTest {
    @Test fun answerableRowsComeFirstAndOnlyThreeShow() {
        assertEquals(setOf("a", "b", "c"), HomeLogic.pick(listOf("a", "b", "c", "d"), listOf("x"), null))
        assertEquals(setOf("a", "x", "y"), HomeLogic.pick(listOf("a"), listOf("x", "y", "z"), null))
    }

    @Test fun aTappedRequestIsNeverBehindMore() {
        assertEquals(setOf("d", "a", "b"), HomeLogic.pick(listOf("a", "b", "c", "d"), emptyList(), "d"))
        assertEquals(setOf("x", "a", "b"), HomeLogic.pick(listOf("a", "b", "c"), listOf("x"), "x"))
        assertEquals(setOf("a", "b", "c"), HomeLogic.pick(listOf("a", "b", "c"), emptyList(), "not-there"))
    }

    @Test fun usageLineNamesTheResetOfTheFullerLimit() {
        val utc = ZoneId.of("UTC")
        val now = 1_800_000_000_000L                       // Fri 15 Jan 2027 08:00 UTC
        val at = 1_800_000_000.0
        assertEquals("5 h 64% · week 38% · 2nd 5 h 12% · resets 10:00", HomeLogic.usageWords(64.0, 38.0, at + 7200, at + 90000, 12, now, utc))
        assertEquals("5 h 10% · week 80% · resets Sat 09:00", HomeLogic.usageWords(10.0, 80.0, at + 7200, at + 90000, null, now, utc))
        assertEquals("5 h 10%", HomeLogic.usageWords(10.0, null, at - 1, null, null, now, utc))
        assertNull(HomeLogic.usageWords(null, null, null, null, null, now, utc))
    }

    @Test fun pcWords() {
        assertEquals("Offline", pcWord(true, 0, true, true, ""))
        assertEquals("PC unreachable", pcWord(true, 502, true, true, ""))
        assertEquals("PC waking…", pcWord(false, 0, true, false, "wake"))
        assertEquals("PC on", pcWord(false, 0, true, true, ""))
        assertEquals("PC asleep", pcWord(false, 0, true, false, ""))
    }
}
