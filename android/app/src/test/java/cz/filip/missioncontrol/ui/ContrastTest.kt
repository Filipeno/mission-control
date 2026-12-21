package cz.filip.missioncontrol.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** D33 Android parity: every text/state colour must meet WCAG AA (>=4.5)
 *  on every surface it can sit on, in both palettes. Light values match
 *  the mc-desk web tokens fixed 2026-12-21 (81e9494). */
class ContrastTest {

    private fun lum(c: Color): Double {
        fun f(v: Float): Double {
            val x = v.toDouble()
            return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * f(c.red) + 0.7152 * f(c.green) + 0.0722 * f(c.blue)
    }

    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = max(lum(a), lum(b)) to min(lum(a), lum(b))
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun bothPalettesMeetAA() {
        for (p in listOf(LightPalette, DarkPalette)) {
            val surfaces = listOf(
                "bg" to p.bg, "card" to p.card, "field2" to p.field2,
                "chip" to p.chip, "accentBg" to p.accentBg, "warnBg" to p.warnBg,
                "goodBg" to p.goodBg, "badBg" to p.badBg,
            )
            val inks = listOf(
                "text" to p.text, "muted" to p.muted, "accent" to p.accent,
                "good" to p.good, "warn" to p.warn, "bad" to p.bad, "idle" to p.idle,
            )
            for ((inkName, ink) in inks) for ((surfName, surf) in surfaces) {
                val r = ratio(ink, surf)
                assertTrue(
                    "dark=${p.dark} $inkName on $surfName ratio=$r < 4.5",
                    r >= 4.5,
                )
            }
            assertTrue("dark=${p.dark} onAccent/accent", ratio(p.onAccent, p.accent) >= 4.5)
            assertTrue("dark=${p.dark} onBad/bad", ratio(p.onBad, p.bad) >= 4.5)
        }
    }
}
