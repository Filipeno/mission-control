package cz.filip.missioncontrol

import cz.filip.missioncontrol.ui.NeedsLogic
import org.junit.Assert.assertEquals
import org.junit.Test

class RowOfferTest {
    private fun offer(input: String) = NeedsLogic.rowOffer(input).let { it.allow to it.more }

    @Test fun whatARowMayAllow() {
        assertEquals(true to false, offer("go test ./..."))
        assertEquals(true to false, offer("""{"command":"ls"}"""))
        assertEquals(true to true, offer("""{"command":"ls","run_in_background":true}"""))
        assertEquals(true to true, offer("""{"file_path":"D:/a","old_string":"x","new_string":"y"}"""))
        assertEquals(true to false, offer("""{"path":"D:/a"}"""))
        assertEquals(false to true, offer("""{"path":"D:/a","recursive":true}"""))
        assertEquals(false to true, offer("""{"description":"tidy","prompt":"delete everything"}"""))
        assertEquals(false to true, offer("""{"foo":1}"""))
        assertEquals(false to true, offer("abc truncated: full input not shown"))
    }
}
