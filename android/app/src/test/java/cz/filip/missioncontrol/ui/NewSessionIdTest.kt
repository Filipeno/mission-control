package cz.filip.missioncontrol.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NewSessionIdTest {
    @Test fun sameRequestKeepsItsIdAndAChangedOneDoesNot() {
        var n = 0
        val id = { "id-${++n}" }
        val first = startId("a", emptyList(), id)
        assertEquals("id-1", first[1])
        assertEquals("id-1", startId("a", first, id)[1])       // tried again after a lost reply
        assertEquals("id-2", startId("b", first, id)[1])
    }
}
