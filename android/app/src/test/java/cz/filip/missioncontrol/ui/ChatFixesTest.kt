package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskParse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** fix/chats: laptop chats are marked, the admin notice has no buttons, hub cards lead Needs. */
class ChatFixesTest {

    @Test fun laptopHostSurvivesParseUpdatesAndSavedState() {
        val rows = DeskParse.chats(JSONObject("""{"chats":[{"id":"lap1","host":"laptop"},{"id":"pc1"}]}"""))
        val lap = rows.first { it.id == "lap1" }
        assertEquals("laptop", lap.host)
        assertEquals("", rows.first { it.id == "pc1" }.host)
        assertEquals("laptop", lap.withAuto(true).host)
        assertEquals("laptop", lap.withOrg(pinned = true).host)
        assertEquals("laptop", decodeDeskSummary(encodeDeskSummary(lap))?.host)
    }

    @Test fun informationalGateHasNoButtons() {
        assertFalse(NeedsLogic.gateHasButtons(JSONObject("""{"kind":"permission","tool":"hub_admin_run","informational":true}""")))
        assertTrue(NeedsLogic.gateHasButtons(JSONObject("""{"kind":"permission","tool":"Bash"}""")))
    }

    @Test fun noticeGateIsNotListedOrCounted() {
        val live = JSONObject("""{"gates":[{"id":"a","tool":"hub_admin_run","informational":true},{"id":"b","tool":"Bash"}]}""")
        assertEquals(listOf("b"), NeedsLogic.actionableGates(live).map { it.getString("id") })
        assertEquals(1, LegacyNeeds.countOf(null, live))
    }

    @Test fun hubApprovalCardsComeFirstInNeeds() {
        assertEquals(listOf(NeedsLogic.Block.HubApprovals, NeedsLogic.Block.ChatRequests), NeedsLogic.blocks)
    }
}
