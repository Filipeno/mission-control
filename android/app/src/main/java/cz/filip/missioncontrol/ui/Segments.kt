package cz.filip.missioncontrol.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object SegmentLogic {
    /** Rows the bar needs so the longest label is never cut: 1 when it fits, else 2 (a label that still does not fit wraps). */
    fun rows(count: Int, longestLabel: Int, barWidth: Int, segmentPadding: Int): Int =
        if (count < 3 || longestLabel + segmentPadding <= barWidth / count) 1 else 2

    /** Options per row for [rows] rows: the first row takes the extra one (7 -> 4 + 3). */
    fun perRow(count: Int, rows: Int): Int = (count + rows - 1) / rows
}

/**
 * Segmented control inside a tab (Board: Docs | To-do, Systems: Devices | Hardware | Always-allow, More: Usage | Settings).
 * 44 dp targets. When a label would be cut at this width, the bar becomes two rows instead of showing "Rout…".
 */
@Composable
fun SegmentBar(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Surface(color = Mc.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Mc.Border), modifier = modifier.fillMaxWidth()) {
        CapFontScale {
            BoxWithConstraints(Modifier.padding(4.dp)) {
                val size = if (options.size > 5) 12.sp else 14.sp
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                // The drawn text inherits this style too: its letter spacing decides whether a long label fits.
                val style = LocalTextStyle.current.merge(TextStyle(fontSize = size, fontWeight = FontWeight.SemiBold))
                val longest = remember(options, style, density) {
                    options.maxOfOrNull { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width } ?: 0
                }
                val rows = SegmentLogic.rows(options.size, longest, constraints.maxWidth, with(density) { 10.dp.roundToPx() })
                Column {
                    options.withIndex().chunked(SegmentLogic.perRow(options.size, rows)).forEach { part ->
                        Row {
                            part.forEach { (i, t) ->
                                Box(
                                    Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                                        .background(if (i == selected) Mc.ButtonDark else Color.Transparent)
                                        .mcTag(keyedTag("mc-segment", t)).clickable { onSelect(i) }
                                        .semantics { role = Role.Tab; this.selected = i == selected }.padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(t, color = if (i == selected) Mc.Text else Mc.Muted, fontSize = size,
                                        fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = if (rows == 1) 1 else 2, lineHeight = size * 1.2f,
                                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
