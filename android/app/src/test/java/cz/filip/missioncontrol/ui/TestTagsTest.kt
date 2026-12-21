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

    @Test fun keyedTagKeysRepeatedRows() {
        assertEquals("mc-routine-toggle-morning-brief", keyedTag("mc-routine-toggle", "Morning Brief"))
        assertEquals("mc-settings-kind-claude", keyedTag("mc-settings-kind", "claude"))
        assertEquals("mc-needs-option-q1-yes-please", keyedTag("mc-needs-option", "q1-Yes, please!"))
        assertEquals("mc-routine-toggle", keyedTag("mc-routine-toggle", "///"))
        assertEquals("mc-routine-toggle", keyedTag("mc-routine-toggle", null))
        assertNotEquals(keyedTag("mc-routine-toggle", "a"), keyedTag("mc-routine-toggle", "b"))
    }

    @Test fun approvalTagSanitisesKeys() {
        assertEquals("mc-approval-deny-a-b-c", approvalTag("deny", "A/B:C"))
        assertEquals("mc-approval-deny-x", approvalTag("deny", "--x--"))
        assertEquals("mc-approval-deny", approvalTag("deny", "///"))
    }
}
