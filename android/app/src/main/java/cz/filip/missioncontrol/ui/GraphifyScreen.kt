package cz.filip.missioncontrol.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.MainActivity
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Graphify
import cz.filip.missioncontrol.data.GraphifyGraph
import cz.filip.missioncontrol.data.GraphifyLayout
import cz.filip.missioncontrol.data.GraphifyNode
import cz.filip.missioncontrol.data.GraphifyStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.sqrt

/*
 * Graphify on the phone (More > Graphify): the same capped subgraph the web explorer and
 * the AIs (graphify_graph) see, as a 3D orbit graph. Drag rotates, tap selects, pinch
 * buttons zoom. Results + detail below the canvas; Expand recentres on a node.
 * Data rides the mc-pi relay graphify routes; an old Pi/daemon answers honestly.
 */

private fun kindColor(kind: String): Color = when (kind) {
    "symbol" -> Mc.Good
    "concept", "memory", "decision", "chat" -> Mc.Warn
    else -> Mc.Accent
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GraphifyScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<GraphifyStatus?>(null) }
    var graph by remember { mutableStateOf<GraphifyGraph?>(null) }
    var selected by remember { mutableStateOf<GraphifyNode?>(null) }
    var project by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var depth by remember { mutableIntStateOf(2) }
    var busy by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var yaw by remember { mutableDoubleStateOf(0.6) }
    var pitch by remember { mutableDoubleStateOf(0.35) }
    var zoom by remember { mutableDoubleStateOf(1.0) }
    var spin by remember { mutableStateOf(true) }
    var layout by remember { mutableStateOf<Map<String, GraphifyLayout.P>>(emptyMap()) }

    fun explore(nodeId: String = "", q: String = query, proj: String = project) {
        if (busy.isNotEmpty()) return
        busy = if (nodeId.isBlank()) "explore" else "expand"
        msg = null
        scope.launch {
          try {
            when (val r = Graphify.fetchGraph(ctx, proj, if (nodeId.isBlank()) q else "", nodeId, depth)) {
                is DeskResult.Ok -> {
                    graph = r.value
                    layout = withContext(Dispatchers.Default) {
                        runCatching { GraphifyLayout.layout(r.value) }.getOrDefault(emptyMap())
                    }
                    selected = r.value.node(r.value.center) ?: r.value.ranked().firstOrNull()
                    msg = "${r.value.nodes.size} nodes · ${r.value.edges.size} edges" +
                        if (r.value.tookMs > 0) " · ${r.value.tookMs.toInt()} ms" else ""
                }
                is DeskResult.NotConfigured ->
                    msg = "Graphify relay is not set up on the Pi yet (mc-pi needs the desk relay)."
                is DeskResult.Unauthorized -> onLoggedOut()
                is DeskResult.Offline -> msg = r.message
                is DeskResult.Error -> msg = when {
                    r.status == 404 -> "This Pi/daemon does not offer Graphify yet — update mc-pi and mc-desk."
                    r.detail.isNotBlank() -> r.detail
                    else -> "Graphify failed: ${r.code} (${r.status})"
                }
                is DeskResult.Cancelled -> msg = r.reason
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            msg = "Graphify could not draw this graph; the list below still works. (${e.javaClass.simpleName})"
          } finally {
            busy = ""
          }
        }
    }

    // Palette deep link: open seeded with the hit's path/query, once.
    val want = MainActivity.wantGraphify.value
    LaunchedEffect(want) {
        if (want.isNotBlank()) {
            query = want
            MainActivity.wantGraphify.value = ""
            explore(q = want)
        }
    }
    LaunchedEffect(Unit) {
        when (val r = Graphify.fetchStatus(ctx)) {
            is DeskResult.Ok -> {
                status = r.value
                if (project.isBlank() && r.value.projects.any { it.name == "mc-desk" && it.on }) {
                    project = "mc-desk"
                }
                if (graph == null && busy.isEmpty() && MainActivity.wantGraphify.value.isBlank()) {
                    explore(proj = project)
                }
            }
            is DeskResult.Unauthorized -> onLoggedOut()
            is DeskResult.NotConfigured -> msg = "Graphify relay is not set up on the Pi yet."
            is DeskResult.Offline -> msg = r.message
            is DeskResult.Error -> msg = if (r.status == 404)
                "This Pi does not offer Graphify yet — update mc-pi." else "Graphify status failed: ${r.code} (${r.status})"
            is DeskResult.Cancelled -> msg = r.reason
        }
    }
    // Slow auto-rotate until Filip drags or turns it off.
    LaunchedEffect(spin, graph) {
        while (spin && graph != null) {
            delay(80)
            yaw += 0.01
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Graphify", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(10.dp))
            Text(status?.let { "${it.docs} docs · ${it.nodes} nodes · ${it.edges} edges" } ?: "loading…",
                color = Mc.Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = query, onValueChange = { query = it },
                placeholder = { Text("Search files, symbols…", maxLines = 1) },
                singleLine = true, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).mcTag("mc-graphify-search"))
            Button(onClick = { explore() }, enabled = busy.isEmpty(),
                modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-graphify-explore")) {
                if (busy == "explore") {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(7.dp))
                }
                Text(if (busy == "explore") "Exploring…" else "Explore", maxLines = 1)
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("All projects", project.isBlank()) { project = ""; explore(proj = "") }
            status?.projects?.filter { it.on }?.forEach { p ->
                Chip(p.name, project == p.name) { project = p.name; explore(proj = p.name) }
            }
            listOf(1, 2, 3).forEach { d ->
                Chip("Depth $d", depth == d) { depth = d }
            }
        }
        msg?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Mc.Muted, fontSize = 13.sp)
        }
        graph?.let { g ->
            if (g.truncated) {
                Spacer(Modifier.height(4.dp))
                Text("Showing ${g.nodes.size} of ${g.totalNodes} nodes and ${g.edges.size} of ${g.totalEdges} edges — search or expand a node to narrow it.",
                    color = Mc.Muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))

        // 3D orbit canvas: drag rotates, tap selects the nearest projected node.
        val measurer = rememberTextMeasurer()
        val yawState = rememberUpdatedState(yaw)
        val pitchState = rememberUpdatedState(pitch)
        val zoomState = rememberUpdatedState(zoom)
        val g = graph
        Box(Modifier.fillMaxWidth().height(430.dp).clip(RoundedCornerShape(14.dp))
            .background(Mc.Card).border(1.dp, Mc.Border, RoundedCornerShape(14.dp))) {
            if (g == null) {
                Text(if (busy.isNotEmpty()) "Loading graph…" else "Explore loads the most-connected files.",
                    color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center).padding(20.dp))
            } else {
                Canvas(Modifier.matchParentSize()
                    .pointerInput(g) {
                        detectDragGestures(
                            onDragStart = { spin = false },
                        ) { change, drag ->
                            change.consume()
                            yaw += drag.x * 0.008
                            pitch = (pitch + drag.y * 0.008).coerceIn(-1.4, 1.4)
                        }
                    }
                    .pointerInput(g) {
                        detectTapGestures { tap ->
                            val cx = size.width / 2f; val cy = size.height / 2f
                            val unit = minOf(size.width, size.height) * 0.34f * zoomState.value.toFloat()
                            var best: GraphifyNode? = null; var bd = 48f
                            for (n in g.nodes) {
                                val p = layout[n.id] ?: continue
                                val (px, py, _) = GraphifyLayout.project(p, yawState.value, pitchState.value)
                                val d = hypot(cx + px.toFloat() * unit - tap.x, cy + py.toFloat() * unit - tap.y)
                                if (d < bd) { bd = d; best = n }
                            }
                            if (best != null) selected = best
                        }
                    }) {
                    val cx = size.width / 2f; val cy = size.height / 2f
                    val unit = minOf(size.width, size.height) * 0.34f * zoom.toFloat()
                    val projected = g.nodes.mapNotNull { n ->
                        val p = layout[n.id] ?: return@mapNotNull null
                        val (px, py, scale) = GraphifyLayout.project(p, yaw, pitch)
                        Triple(n, Offset(cx + px.toFloat() * unit, cy + py.toFloat() * unit), scale)
                    }
                    val pos = projected.associate { it.first.id to it }
                    for (e in g.edges) {
                        val a = pos[e.from] ?: continue
                        val b = pos[e.to] ?: continue
                        val selId = selected?.id
                        val hot = selId != null && (e.from == selId || e.to == selId)
                        drawLine(
                            color = Mc.Border.copy(alpha = if (hot) 0.95f else 0.45f),
                            start = a.second, end = b.second,
                            strokeWidth = if (hot) 2.2f else 1f,
                        )
                    }
                    // Far nodes first so near ones draw on top. Labels capped:
                    // text measuring is the expensive part on a phone GPU/CPU.
                    var labelsDrawn = 0
                    for ((n, off, scale) in projected.sortedBy { it.third }) {
                        if (!off.x.isFinite() || !off.y.isFinite()) continue
                        val r = ((5 + sqrt(n.degree.toDouble()) * 1.5) * scale).toFloat().coerceIn(3f, 22f)
                        drawCircle(kindColor(n.kind).copy(alpha = (0.45 + 0.55 * scale).toFloat().coerceIn(0f, 1f)), r, off)
                        if (selected?.id == n.id) {
                            drawCircle(Mc.Text, r + 4f, off, style = androidx.compose.ui.graphics.drawscope.Stroke(2.5f))
                        }
                        if ((r >= 10f || selected?.id == n.id) && labelsDrawn < 24) {
                            labelsDrawn++
                            runCatching {
                                drawText(measurer, n.label.take(40),
                                    topLeft = Offset(off.x + r + 4f, off.y - 8f),
                                    style = TextStyle(color = Mc.Text, fontSize = 11.sp))
                            }
                        }
                    }
                }
            }
            Row(Modifier.align(Alignment.BottomStart).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendDot(kindColor("file"), "file")
                LegendDot(kindColor("symbol"), "symbol")
                LegendDot(kindColor("concept"), "doc / note")
            }
            Row(Modifier.align(Alignment.BottomEnd).padding(6.dp)) {
                TextButton(onClick = { zoom = (zoom * 1.25).coerceAtMost(3.0) }, modifier = Modifier.mcTag("mc-graphify-zoom-in")) { Text("+", fontSize = 18.sp) }
                TextButton(onClick = { zoom = (zoom / 1.25).coerceAtLeast(0.4) }, modifier = Modifier.mcTag("mc-graphify-zoom-out")) { Text("−", fontSize = 18.sp) }
                TextButton(onClick = { spin = !spin }, modifier = Modifier.mcTag("mc-graphify-spin")) { Text(if (spin) "Stop" else "Spin", maxLines = 1) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Drag to rotate in 3D · tap a node to select it", color = Mc.Muted, fontSize = 12.sp)

        selected?.let { sel ->
            Spacer(Modifier.height(14.dp))
            Text(sel.path.ifBlank { sel.label }, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("${sel.kind}${if (sel.project.isNotBlank()) " · ${sel.project}" else ""} · ${sel.degree} links in this view",
                color = Mc.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { explore(nodeId = sel.id) }, enabled = busy.isEmpty(),
                    modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-graphify-expand")) {
                    if (busy == "expand") {
                        CircularProgressIndicator(Modifier.size(15.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(if (busy == "expand") "Expanding…" else "Expand neighbours", maxLines = 1)
                }
            }
            graph?.connections(sel.id)?.forEach { (type, rows) ->
                Spacer(Modifier.height(10.dp))
                Label("$type · ${rows.size}")
                rows.take(20).forEach { (_, other) ->
                    NodeRow(other, selected = false) { selected = other }
                }
            }
        }

        graph?.let { g2 ->
            if (g2.hits.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Label("Search hits")
                g2.hits.forEach { h ->
                    val n = g2.node(h.nodeId())
                    NodeRow(
                        GraphifyNode(h.nodeId(), h.kind, h.path.substringAfterLast('/'), h.project, h.path, n?.degree ?: 0),
                        selected = selected?.id == h.nodeId(),
                    ) { if (n != null) selected = n else explore(nodeId = h.nodeId()) }
                }
            }
            Spacer(Modifier.height(16.dp))
            Label("Most connected")
            g2.ranked().take(40).forEach { n ->
                NodeRow(n, selected = selected?.id == n.id) { selected = n }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(999.dp))
        .background(if (selected) Mc.Accent else Mc.ButtonDark)
        .mcTag(keyedTag("mc-graphify-chip", text)).clickable { onClick() }
        .heightIn(min = 40.dp)
        .padding(horizontal = 13.dp, vertical = 9.dp)) {
        Text(text, color = if (selected) Mc.OnAccent else Mc.Text, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(text, color = Mc.Muted, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun NodeRow(n: GraphifyNode, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
        .background(if (selected) Mc.AccentBg else Mc.Card)
        .border(1.dp, if (selected) Mc.Accent else Mc.Border, RoundedCornerShape(12.dp))
        .mcTag(keyedTag("mc-graphify-node", n.id)).clickable { onClick() }
        .heightIn(min = 48.dp)
        .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(kindColor(n.kind)))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(n.label, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(listOf(n.kind, n.project, n.path).filter { it.isNotBlank() }.joinToString(" · "),
                color = Mc.Muted, fontSize = 12.sp, maxLines = 1)
        }
        if (n.degree > 0) Text("${n.degree} links", color = Mc.Muted, fontSize = 12.sp, maxLines = 1)
    }
}
