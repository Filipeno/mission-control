package cz.filip.missioncontrol.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the shared parts change with the window: tab bars, content width, the floating search button. */
class SizeLogicTest {
    @Test fun aBarThatFitsStaysOneRow() {
        assertEquals(1, SegmentLogic.rows(count = 3, longestLabel = 80, barWidth = 330, segmentPadding = 10))
        assertEquals(1, SegmentLogic.rows(count = 5, longestLabel = 56, barWidth = 330, segmentPadding = 10))   // exactly fits
    }

    @Test fun aLabelThatWouldBeCutMakesTwoRows() {
        assertEquals(2, SegmentLogic.rows(count = 5, longestLabel = 57, barWidth = 330, segmentPadding = 10))
        assertEquals(2, SegmentLogic.rows(count = 7, longestLabel = 50, barWidth = 330, segmentPadding = 10))
        assertEquals(1, SegmentLogic.rows(count = 2, longestLabel = 400, barWidth = 330, segmentPadding = 10))
    }

    @Test fun everyOptionKeepsAPlaceInTwoRows() {
        assertEquals(4, SegmentLogic.perRow(7, 2))
        assertEquals(3, SegmentLogic.perRow(5, 2))
        assertEquals(7, SegmentLogic.perRow(7, 1))
        for (n in 1..9) for (r in 1..2) assertTrue((0 until n).chunked(SegmentLogic.perRow(n, r)).size <= r)
    }

    @Test fun phonesUseTheFullWidthAndWideWindowsAreCapped() {
        assertEquals(360, WidthLogic.cap(360))
        assertEquals(599, WidthLogic.cap(599))
        assertEquals(720, WidthLogic.cap(600))
        assertEquals(720, WidthLogic.cap(800))
        assertEquals(1100, WidthLogic.cap(1280))
        assertEquals(1280, WidthLogic.cap(1920))
    }

    @Test fun theSearchButtonLeavesOnReadingDownAndReturnsOnScrollingUp() {
        assertTrue(FabLogic.hidden(now = false, dy = -20f))
        assertFalse(FabLogic.hidden(now = true, dy = 20f))
        assertTrue(FabLogic.hidden(now = true, dy = 1f))
        assertFalse(FabLogic.hidden(now = false, dy = -1f))
    }

    @Test fun chipsGoUnderTheTitleOnlyWithLargeText() {
        assertFalse(chipsBelow(1.0f))
        assertFalse(chipsBelow(1.15f))
        assertTrue(chipsBelow(1.3f))
        assertTrue(chipsBelow(2.0f))
    }

    @Test fun onlyA320DpWindowIsNarrow() {
        assertTrue(narrowWindow(320))
        assertFalse(narrowWindow(360))
        assertFalse(narrowWindow(411))
    }
}
