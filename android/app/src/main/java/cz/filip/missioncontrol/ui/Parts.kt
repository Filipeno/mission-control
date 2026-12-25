package cz.filip.missioncontrol.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Corner of every card; an extra border drawn around a card must use the same shape or two corners show. */
val McCardShape = RoundedCornerShape(10.dp)

@Composable
fun McCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = McCardShape
    val border = BorderStroke(1.dp, Mc.Border)
    if (onClick != null) {
        Surface(onClick = onClick, color = Mc.Card, shape = shape, border = border, modifier = modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), content = content)
        }
    } else {
        Surface(color = Mc.Card, shape = shape, border = border, modifier = modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), content = content)
        }
    }
}

/**
 * Bars with a fixed-size layout (bottom tabs, segment bars) cannot grow with the user's font size, so their text follows the
 * system font scale only up to [max]. Everything else in the app scales fully.
 */
@Composable
fun CapFontScale(max: Float = 1.0f, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, max)), content = content)
}

/** Largest text scale in rows that hold a title, chips and buttons side by side; beyond it they would push each other out. */
const val ROW_FONT_SCALE = 1.3f

/** A small phone set to "large display" is only about 320 dp wide: six tabs and a full chat header need every dp there. */
fun narrowWindow(windowDp: Int): Boolean = windowDp < 340

/** Large system text: a list row puts its chips under the title, so the title keeps the whole width. */
fun chipsBelow(fontScale: Float): Boolean = fontScale >= ROW_FONT_SCALE

@Composable
fun Label(text: String, color: Color = Mc.Muted) =
    Text(text.uppercase(), color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.em)

/** Label above a text field: the placeholder inside is only an example. */
@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = modifier.padding(top = 10.dp, bottom = 4.dp))

/** Loading placeholder: pulsing grey cards, shown only if loading takes more than about a second. */
@Composable
fun SkeletonCards(count: Int = 3) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(1000); show = true }
    if (!show) return
    val a by rememberInfiniteTransition(label = "sk").animateFloat(0.4f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "sk")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.alpha(a)) {
        repeat(count) { i ->
            McCard {
                for (w in if (i % 2 == 0) listOf(0.4f, 0.7f, 0.5f) else listOf(0.5f, 0.6f)) {
                    Box(Modifier.padding(vertical = 5.dp).fillMaxWidth(w).height(10.dp).clip(RoundedCornerShape(5.dp)).background(Mc.ButtonDark))
                }
            }
        }
    }
}

@Composable
fun Header(title: String) {
    Column {
        CapFontScale { Text("MISSION CONTROL", color = Mc.Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.22.em, maxLines = 1, softWrap = false) }
        CapFontScale(ROW_FONT_SCALE) { Text(title, color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

private val hm = SimpleDateFormat("HH:mm", Locale.ROOT)
private val dhm = SimpleDateFormat("d.M. HH:mm", Locale.ROOT)

/** Unix seconds -> "07:52" today, "8.11. 07:52" otherwise. */
fun clock(unixS: Double): String {
    val d = Date((unixS * 1000).toLong())
    val today = SimpleDateFormat("yyyyMMdd", Locale.ROOT)
    return if (today.format(d) == today.format(Date())) hm.format(d) else dhm.format(d)
}

fun duration(s: Long): String = when {
    s < 3600 -> "${s / 60} min"
    s < 86400 -> "${s / 3600} h"
    else -> "${s / 86400} d"
}

/** Material "power settings new" icon (not in material-icons-core). */
val PowerIcon: ImageVector = ImageVector.Builder("power", 24.dp, 24.dp, 24f, 24f).addPath(
    pathData = addPathNodes(
        "M13,3h-2v10h2L13,3zM17.83,5.17l-1.42,1.42C17.99,7.86 19,9.81 19,12c0,3.87 -3.13,7 -7,7s-7,-3.13 -7,-7" +
            "c0,-2.19 1.01,-4.14 2.58,-5.42L6.17,5.17C4.23,6.82 3,9.26 3,12c0,4.97 4.03,9 9,9s9,-4.03 9,-9c0,-2.74 -1.23,-5.18 -3.17,-6.83z"
    ),
    fill = SolidColor(Color.Black),
).build()

/** B Cockpit stats strip: 4 cells, wraps to 2x2 on screens under 360dp (or with large text) so nothing clips at any aspect/DPI. */
@Composable
fun StatStrip(cells: List<Pair<String, String>>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // maxWidth is the content inside the screen padding (a 360 dp phone leaves 336 dp); larger text needs more room.
        val perRow = if (maxWidth / LocalDensity.current.fontScale < 320.dp) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            cells.chunked(perRow).forEach { rowCells ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    rowCells.forEach { (value, label) ->
                        Surface(color = Mc.Card, shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Mc.Border), modifier = Modifier.weight(1f)) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(value, color = Mc.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(label.uppercase(), color = Mc.Muted, fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold, letterSpacing = 0.06.em,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    repeat(perRow - rowCells.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

object WidthLogic {
    /** Content width cap in dp for a window this wide: phone = full width, fold/tablet/laptop/PC capped so rows never stretch. */
    fun cap(windowDp: Int): Int = when {
        windowDp < 600 -> windowDp
        windowDp < 1000 -> 720
        windowDp < 1600 -> 1100
        else -> 1280
    }
}

/** Caps a screen to the Cockpit content width; the parent centres it. A half-screen window counts as a phone. */
@Composable
fun Modifier.cockpitWidth(): Modifier =
    this.widthIn(max = WidthLogic.cap(LocalConfiguration.current.screenWidthDp).dp).fillMaxWidth()

/**
 * The floating search button. It leaves while the finger scrolls down (so it never sits on the last row) and comes back on
 * scrolling up; [dock] is the height of a bar fixed at the bottom of the tab (the idea box), which the button stays above.
 */
object SearchFab {
    var hidden by mutableStateOf(false)
    var dock by mutableStateOf(0.dp)
    val scroll = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            hidden = FabLogic.hidden(hidden, available.y)
            return Offset.Zero
        }
    }
}

object FabLogic {
    /** [dy] is the finger movement in px: negative = reading further down. Tiny movements change nothing. */
    fun hidden(now: Boolean, dy: Float): Boolean = if (dy < -4f) true else if (dy > 4f) false else now
}
