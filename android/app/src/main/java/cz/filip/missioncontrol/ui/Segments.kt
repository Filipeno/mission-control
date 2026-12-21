package cz.filip.missioncontrol.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Segmented control inside a tab (Board: Docs | To-do, Systems: Devices | Hardware | Always-allow, More: Usage | Settings). 44 dp targets. */
@Composable
fun SegmentBar(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Surface(color = Mc.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Mc.Border), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(4.dp)) {
            options.forEachIndexed { i, t ->
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (i == selected) Mc.ButtonDark else Color.Transparent)
                        .mcTag(keyedTag("mc-segment", t)).clickable { onSelect(i) }
                        .semantics { role = Role.Tab; this.selected = i == selected }.padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CapFontScale {
                        Text(t, color = if (i == selected) Mc.Text else Mc.Muted, fontSize = if (options.size > 5) 12.sp else 14.sp,
                            fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1,
                            softWrap = false, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
