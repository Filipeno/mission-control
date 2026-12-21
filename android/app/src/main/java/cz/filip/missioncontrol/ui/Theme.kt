package cz.filip.missioncontrol.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import cz.filip.missioncontrol.data.Store

/**
 * B Cockpit look (Filip pick 2026-12-19, same tokens as mc-desk web app.css): blue-grey dense.
 * Accent blue = working/AUTO/stats; green/amber/red only for state.
 */
class McPalette(
    val dark: Boolean,
    val bg: Color, val card: Color, val field2: Color, val chip: Color,
    val border: Color, val border2: Color,
    val text: Color, val muted: Color,
    val accent: Color, val onAccent: Color,
    val good: Color, val warn: Color, val bad: Color, val onBad: Color,
    val goodBg: Color, val badBg: Color, val warnBg: Color, val warnBorder: Color,
    val idle: Color, val accentBg: Color,
)

val LightPalette = McPalette(
    dark = false,
    bg = Color(0xFFEEF1F4), card = Color(0xFFFFFFFF), field2 = Color(0xFFE3E8EE), chip = Color(0xFFE3E8EE),
    border = Color(0xFFD3DAE2), border2 = Color(0xFFB9C6D4),
    text = Color(0xFF111827), muted = Color(0xFF546475),
    accent = Color(0xFF1D4ED8), onAccent = Color(0xFFFFFFFF),
    good = Color(0xFF276B43), warn = Color(0xFF8A5A00), bad = Color(0xFFB3402E), onBad = Color(0xFFFFFFFF),
    goodBg = Color(0xFFE3E8EE), badBg = Color(0xFFE3E8EE), warnBg = Color(0xFFFDF0CC), warnBorder = Color(0xFFE0B64A),
    idle = Color(0xFF546475), accentBg = Color(0xFFDBEAFE),
)

val DarkPalette = McPalette(
    dark = true,
    bg = Color(0xFF0B1017), card = Color(0xFF121A26), field2 = Color(0xFF1A2536), chip = Color(0xFF1A2536),
    border = Color(0xFF223248), border2 = Color(0xFF2E4258),
    text = Color(0xFFE6EEF8), muted = Color(0xFF8BA3BD),
    accent = Color(0xFF5EA2FF), onAccent = Color(0xFF0B1017),
    good = Color(0xFF5CB885), warn = Color(0xFFE0AA4E), bad = Color(0xFFE07A63), onBad = Color(0xFF1A0707),
    goodBg = Color(0xFF1A2536), badBg = Color(0xFF1A2536), warnBg = Color(0xFF2A2211), warnBorder = Color(0xFF7A5A1A),
    idle = Color(0xFF8BA3BD), accentBg = Color(0xFF17293F),
)

val LocalMcPalette = staticCompositionLocalOf { DarkPalette }

/** The palette McTheme last applied. Snapshot state, so every `Mc.X` read (also outside composables) recomposes on a switch. */
private var active by mutableStateOf(DarkPalette)

/** The ~500 call sites keep using `Mc.Bg`, `Mc.Text`, ...; each one now reads the active palette. */
object Mc {
    val Bg get() = active.bg
    val Card get() = active.card
    val Border get() = active.border
    val Text get() = active.text
    val Muted get() = active.muted
    val Accent get() = active.accent
    val AccentBg get() = active.accentBg
    val OnAccent get() = active.onAccent
    val Warn get() = active.warn
    val Good get() = active.good
    val GoodBg get() = active.goodBg
    val Bad get() = active.bad
    val OnBad get() = active.onBad
    val BadBg get() = active.badBg
    val WarnBg get() = active.warnBg
    val WarnBorder get() = active.warnBorder
    val Idle get() = active.idle
    val ButtonDark get() = active.field2
    val Nav get() = active.card
    val NavSelected get() = active.card // B cockpit: active nav = text+weight, no pill bg
    val NavIdle get() = active.muted
    val Field get() = active.border2
    /** Selected row / user bubble / skip chip: one step above the card. */
    val Chip get() = active.chip
    val IsDark get() = active.dark
}

enum class ThemeMode(val id: String, val label: String) {
    System("system", "System"), Light("light", "Light"), Dark("dark", "Dark");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: System }
}

/** The user's choice (Settings). Process-wide, so the main screen and the share screen agree. */
private var themeMode by mutableStateOf<ThemeMode?>(null)

fun currentThemeMode(c: android.content.Context): ThemeMode = themeMode ?: ThemeMode.of(Store.themeMode(c)).also { themeMode = it }

fun setThemeMode(c: android.content.Context, m: ThemeMode) {
    Store.setThemeMode(c, m.id)
    themeMode = m
}

@Composable
fun McTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val mode = currentThemeMode(ctx)
    val dark = when (mode) { ThemeMode.System -> isSystemInDarkTheme(); ThemeMode.Light -> false; ThemeMode.Dark -> true }
    val p = if (dark) DarkPalette else LightPalette
    if (active !== p) active = p
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val w = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        w.decorView.setBackgroundColor(p.bg.toArgb())
    }
    val scheme = if (dark) darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent, background = p.bg, onBackground = p.text,
        surface = p.card, onSurface = p.text, surfaceVariant = p.card, onSurfaceVariant = p.muted,
        outline = p.border2, tertiary = p.warn, error = p.bad,
    ) else lightColorScheme(
        primary = p.accent, onPrimary = p.onAccent, background = p.bg, onBackground = p.text,
        surface = p.card, onSurface = p.text, surfaceVariant = p.card, onSurfaceVariant = p.muted,
        outline = p.border2, tertiary = p.warn, error = p.bad,
    )
    CompositionLocalProvider(LocalMcPalette provides p) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/**
 * Automation tag for Maestro/UIAutomator (queue 6j). Sheets and dialogs live in their
 * own windows, so the root testTagsAsResourceId in MainActivity does not reach them:
 * each sheet/dialog root carries its own via this helper. No visual effect.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.mcTag(tag: String): Modifier =
    this.semantics { testTagsAsResourceId = true }.testTag(tag)

/** Keyed automation id for repeated rows (routine, setting kind, question option):
 *  prefix plus a sanitised [a-z0-9-] key, so rows on screen never share an id. */
internal fun keyedTag(prefix: String, key: String?): String {
    val clean = key?.lowercase()?.replace(Regex("[^a-z0-9]+"), "-")?.trim('-').orEmpty()
    return if (clean.isEmpty()) prefix else "$prefix-$clean"
}
