package cz.filip.missioncontrol

import cz.filip.missioncontrol.ui.NeedsLogic
import cz.filip.missioncontrol.ui.approvalHint
import cz.filip.missioncontrol.ui.rowPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Allow sits on every approval row; these decide what the row shows beside it. */
class RowOfferTest {
    @Test fun theRowNeverShowsNothingBesideAllow() {
        assertEquals("go test ./...", rowPreview("go test ./..."))
        assertEquals("ls", rowPreview("""{"command":"ls"}"""))
        assertEquals("""{"foo":1}""", rowPreview("""{"foo":1}"""))
        assertEquals("""{"prompt":"x"}""", rowPreview("""{"prompt":"x"} [mc-desk: note]"""))
    }

    @Test fun aCutOrPartlyShownRequestSaysToTap() {
        assertEquals("Tap for the full command", approvalHint("Bash", "", "git push && ./deploy.sh", cut = true))
        assertEquals("Tap for the full command", approvalHint("Bash", "", """{"command":"ls","run_in_background":true}""", cut = false))
        assertEquals("Tap for the full request", approvalHint("Edit", "", """{"file_path":"D:/a","new_string":"y"}""", cut = false))
        assertEquals("Shortened: the full input is on the PC", approvalHint("Bash", "", "abc truncated: full input not shown", cut = true))
        assertFalse(NeedsLogic.rowHidesPart("""{"command":"ls"}"""))
        assertTrue(NeedsLogic.rowHidesPart("""{"a":1,"b":2}"""))
    }
}
