package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.RunArm
import org.junit.Assert.assertEquals
import org.junit.Test

/** One tap must not answer a request that has just slid under the finger. */
class TapGuardTest {
    private var now = 0L
    private var taps = 0
    private fun guard(content: String, top: Int) = TapGuard(RunArm(ANSWER_ARM_MS)) { now }.also { it.shows(content); it.at(top) }
    private fun TapGuard.press() = tap { taps++ }

    @Test fun theNextRowMovingUpIgnoresTheSecondTapOfADoubleTap() {
        val b = guard("b", top = 500)
        now = 5_000; b.at(300)          // the row above was answered and left
        now = 5_150; b.press()
        assertEquals(0, taps)
        now = 5_700; b.press()
        assertEquals(1, taps)
    }

    @Test fun aRowThatHasJustAppearedWaits() {
        val g = guard("new", top = 300)
        g.press(); assertEquals(0, taps)
        now = ANSWER_ARM_MS; g.press(); assertEquals(1, taps)
    }

    @Test fun aChangedRequestUnderTheSameIdWaitsAgain() {
        val g = guard("a|ls", top = 300)
        now = 5_000; g.shows("a|rm -r build"); g.press()
        assertEquals(0, taps)
        now = 5_600; g.press(); assertEquals(1, taps)
    }

    @Test fun standingStillKeepsItReady() {
        val g = guard("a", top = 300)
        now = 5_000; g.at(300); g.shows("a"); g.press()
        assertEquals(1, taps)
    }
}
