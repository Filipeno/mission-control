package cz.filip.missioncontrol.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** D40 automation ids: approval actions are keyed per card so several cards
 *  on screen never share an id, and ids stay in the [a-z0-9-] alphabet
 *  Maestro/UIAutomator resource ids expect. */
class TestTagsTest {

    @Test fun unkeyedApprovalTagsArePlainSideIds() {
        assertEquals("mc-approval-deny", approvalTag("deny", null))
        assertEquals("mc-approval-allow", approvalTag("allow", null))
        assertEquals("mc-approval-always", approvalTag("always", ""))
        assertEquals("mc-approval-secondary", approvalTag("secondary", "  "))
    }

    @Test fun keyedApprovalTagsAreUniquePerCard() {
        assertEquals("mc-approval-allow-abc123", approvalTag("allow", "abc123"))
        assertNotEquals(approvalTag("allow", "card-1"), approvalTag("allow", "card-2"))
        assertNotEquals(approvalTag("deny", "card-1"), approvalTag("allow", "card-1"))
    }

    @Test fun approvalTagSanitisesKeys() {
        assertEquals("mc-approval-deny-a-b-c", approvalTag("deny", "A/B:C"))
        assertEquals("mc-approval-deny-x", approvalTag("deny", "--x--"))
        assertEquals("mc-approval-deny", approvalTag("deny", "///"))
    }
}
