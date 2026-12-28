package cz.filip.missioncontrol.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import cz.filip.missioncontrol.data.RunArm

/** How long answer buttons ignore taps after they appear, move or change what they answer. */
internal const val ANSWER_ARM_MS = 600L

/**
 * A row that goes away pulls the next one under the finger: the second tap of a double tap, or a tap already on
 * its way, would answer another request. So an answer button acts only when it has stood still for a moment.
 * The tap is swallowed, not disabled: a disabled button would let it through to the row behind it.
 */
internal class TapGuard(private val arm: RunArm = RunArm(ANSWER_ARM_MS), private val now: () -> Long = SystemClock::elapsedRealtime) {
    /** Goes on the box that holds the buttons. */
    val watch: Modifier = Modifier.onGloballyPositioned { at(it.positionInRoot().y.toInt()) }
    fun shows(content: String) { arm.shows(now(), content) }
    fun at(top: Int) { arm.at(now(), top) }
    fun tap(act: () -> Unit) { if (arm.armed(now())) act() }
}

/** [content]: everything that says which request this is and what it asks. */
@Composable
internal fun rememberTapGuard(content: String): TapGuard = remember { TapGuard() }.also { it.shows(content) }
