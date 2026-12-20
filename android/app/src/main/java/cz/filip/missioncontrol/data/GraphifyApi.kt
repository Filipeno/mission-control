package cz.filip.missioncontrol.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Graphify on the phone: the mc-pi relay to mc-desk's graph (the phone never holds a daemon token).
 *   GET  /api/desk/graphify/status -> {docs,nodes,edges,terms,projects:[{name,on,docs}]}
 *   POST /api/desk/graphify/graph  {project,q,node,depth,limit_nodes,limit_edges}
 *        -> {center,nodes:[{id,kind,label,project,path,degree}],edges:[{from,to,type}],
 *            hits:[{project,path,kind,title,snippet,score,symbols}],truncated,
 *            total_nodes,total_edges,took_ms}
 * Reads only, app bearer via mc-pi; caps are clamped here and again on the Pi, so the phone
 * can never ask for an unbounded graph. Parsing/layout below touch no Android and are unit-tested.
 */

class GraphifyProject(val name: String, val on: Boolean, val docs: Int)

class GraphifyStatus(
    val docs: Int, val nodes: Int, val edges: Int, val terms: Int,
    val projects: List<GraphifyProject>,
)

class GraphifyNode(
    val id: String, val kind: String, val label: String,
    val project: String, val path: String, val degree: Int,
) {
    /** Folder the file lives in ("" for symbols/concepts): the organise-by group on the phone. */
    val folder: String get() = if (kind == "symbol" || kind == "concept") "" else path.substringBeforeLast('/', "")
}

class GraphifyEdge(val from: String, val to: String, val type: String)

class GraphifyHit(
    val project: String, val path: String, val kind: String,
    val title: String, val snippet: String, val score: Double, val symbols: List<String>,
) {
    fun nodeId(): String = (kind.ifBlank { "file" }) + ":" + project + ":" + path
}

class GraphifyGraph(
    val center: String, val nodes: List<GraphifyNode>, val edges: List<GraphifyEdge>,
    val hits: List<GraphifyHit>, val truncated: Boolean,
    val totalNodes: Int, val totalEdges: Int, val tookMs: Double,
) {
    fun node(id: String): GraphifyNode? = nodes.firstOrNull { it.id == id }
    /** Most-connected first, stable tie-break: the results list order. */
    fun ranked(): List<GraphifyNode> =
        nodes.sortedWith(compareByDescending<GraphifyNode> { it.degree }.thenBy { it.label.lowercase() }.thenBy { it.id })
    /** Connections of one node grouped by edge type, for the detail section. */
    fun connections(id: String): Map<String, List<Pair<GraphifyEdge, GraphifyNode>>> {
        val byId = nodes.associateBy { it.id }
        val out = sortedMapOf<String, MutableList<Pair<GraphifyEdge, GraphifyNode>>>()
        for (e in edges) {
            val other = when (id) { e.from -> byId[e.to]; e.to -> byId[e.from]; else -> null } ?: continue
            out.getOrPut(e.type) { mutableListOf() }.add(e to other)
        }
        return out
    }
}

private fun JSONObject.gStr(k: String, cap: Int = 400): String =
    ((opt(k) as? String) ?: "").take(cap)

private fun JSONObject.gInt(k: String, cap: Int = 10_000_000): Int {
    val n = (opt(k) as? Number)?.toDouble() ?: return 0
    return if (n.isFinite() && n >= 0 && n <= cap && n % 1.0 == 0.0) n.toInt() else 0
}

object GraphifyParse {
    fun status(j: JSONObject): GraphifyStatus? {
        val raw = j.optJSONArray("projects") ?: return null
        val projects = (0 until minOf(raw.length(), 32)).mapNotNull { raw.optJSONObject(it) }
            .map { GraphifyProject(it.gStr("name", 80), it.opt("on") as? Boolean == true, it.gInt("docs")) }
            .filter { it.name.isNotBlank() }
        return GraphifyStatus(j.gInt("docs"), j.gInt("nodes"), j.gInt("edges"), j.gInt("terms"), projects)
    }

    fun graph(j: JSONObject): GraphifyGraph? {
        val rawNodes = j.optJSONArray("nodes") ?: return null
        val nodes = (0 until minOf(rawNodes.length(), GraphifyRequest.PHONE_NODES)).mapNotNull { rawNodes.optJSONObject(it) }
            .map {
                GraphifyNode(
                    it.gStr("id"), it.gStr("kind", 40), it.gStr("label", 160).ifBlank { it.gStr("id") },
                    it.gStr("project", 80), it.gStr("path"), it.gInt("degree", 100_000),
                )
            }
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
        val ids = nodes.map { it.id }.toSet()
        val rawEdges = j.optJSONArray("edges") ?: JSONArray()
        val edges = (0 until minOf(rawEdges.length(), GraphifyRequest.PHONE_EDGES)).mapNotNull { rawEdges.optJSONObject(it) }
            .map { GraphifyEdge(it.gStr("from"), it.gStr("to"), it.gStr("type", 40)) }
            .filter { it.from in ids && it.to in ids && it.type in EDGE_TYPES }
            .distinctBy { Triple(it.from, it.to, it.type) }
        val rawHits = j.optJSONArray("hits") ?: JSONArray()
        val hits = (0 until minOf(rawHits.length(), 12)).mapNotNull { rawHits.optJSONObject(it) }
            .map {
                val syms = it.optJSONArray("symbols")
                GraphifyHit(
                    it.gStr("project", 80), it.gStr("path"), it.gStr("kind", 40),
                    it.gStr("title", 200), it.gStr("snippet"), (it.opt("score") as? Number)?.toDouble()
                        ?.takeIf { s -> s.isFinite() } ?: 0.0,
                    if (syms == null) emptyList()
                    else (0 until minOf(syms.length(), 8)).mapNotNull { i -> (syms.opt(i) as? String)?.take(120) }
                        .filter { s -> s.isNotBlank() },
                )
            }
            .filter { it.path.isNotBlank() }
        val took = (j.opt("took_ms") as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
        return GraphifyGraph(
            j.gStr("center"), nodes, edges, hits, j.opt("truncated") as? Boolean == true,
            j.gInt("total_nodes"), j.gInt("total_edges"), took,
        )
    }

    val EDGE_TYPES = setOf("contains", "defines", "imports", "refs", "mentions")
}

/** The capped request the phone sends; clamping lives here so every caller agrees. */
object GraphifyRequest {
    const val PHONE_NODES = 160
    const val PHONE_EDGES = 400

    fun body(project: String, q: String, node: String, depth: Int,
             limitNodes: Int = PHONE_NODES, limitEdges: Int = PHONE_EDGES): JSONObject =
        JSONObject()
            .put("project", project.trim().take(80))
            .put("q", q.trim().take(300))
            .put("node", node.trim().take(300))
            .put("depth", depth.coerceIn(1, 3))
            .put("limit_nodes", limitNodes.coerceIn(10, 300))
            .put("limit_edges", limitEdges.coerceIn(10, 800))
}

/**
 * Deterministic 3D layout: golden-sphere seeding grouped by folder, then force iterations
 * (repulsion + edge springs + centre gravity). Same graph -> same picture, no jitter between
 * visits. Coordinates are unit-ish; the screen projects with orbit rotation + perspective.
 */
object GraphifyLayout {
    class P(val id: String, var x: Double, var y: Double, var z: Double)

    fun layout(graph: GraphifyGraph, iterations: Int = 60): Map<String, P> {
        val nodes = graph.ranked()
        if (nodes.isEmpty()) return emptyMap()
        // Folder cluster centres on a ring, so files from one folder start together.
        val folders = nodes.map { it.folder }.distinct().sorted()
        val centre = folders.mapIndexed { i, f ->
            val a = 2 * Math.PI * i / maxOf(1, folders.size)
            f to doubleArrayOf(cos(a) * 0.9, sin(a) * 0.9, ((i % 3) - 1) * 0.45)
        }.toMap()
        val pts = nodes.mapIndexed { i, n ->
            val c = centre[n.folder] ?: doubleArrayOf(0.0, 0.0, 0.0)
            val a = i * 2.399963
            val y = 1 - 2.0 * (i + 0.5) / nodes.size
            val r = sqrt(maxOf(0.0, 1 - y * y)) * (0.35 + 0.05 * sqrt(i.toDouble()))
            P(n.id, c[0] + cos(a) * r, c[1] + y * 0.55, c[2] + sin(a) * r)
        }
        val byId = pts.associateBy { it.id }
        val vel = pts.associate { it.id to DoubleArray(3) }
        repeat(iterations) {
            for (i in pts.indices) {
                for (j in i + 1 until pts.size) {
                    val a = pts[i]; val b = pts[j]
                    var dx = a.x - b.x; var dy = a.y - b.y; var dz = a.z - b.z
                    val d2 = dx * dx + dy * dy + dz * dz + 0.02
                    val f = 0.012 / d2
                    dx *= f; dy *= f; dz *= f
                    val va = vel.getValue(a.id); val vb = vel.getValue(b.id)
                    va[0] += dx; va[1] += dy; va[2] += dz
                    vb[0] -= dx; vb[1] -= dy; vb[2] -= dz
                }
            }
            for (e in graph.edges) {
                val a = byId[e.from] ?: continue
                val b = byId[e.to] ?: continue
                val dx = b.x - a.x; val dy = b.y - a.y; val dz = b.z - a.z
                val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.01)
                val f = (d - 0.55) * 0.02 / d
                val va = vel.getValue(a.id); val vb = vel.getValue(b.id)
                va[0] += dx * f; va[1] += dy * f; va[2] += dz * f
                vb[0] -= dx * f; vb[1] -= dy * f; vb[2] -= dz * f
            }
            for (p in pts) {
                val v = vel.getValue(p.id)
                v[0] += -p.x * 0.004; v[1] += -p.y * 0.004; v[2] += -p.z * 0.004
                p.x = (p.x + v[0].coerceIn(-0.08, 0.08)).let { if (it.isFinite()) it.coerceIn(-1.5, 1.5) else 0.0 }
                p.y = (p.y + v[1].coerceIn(-0.08, 0.08)).let { if (it.isFinite()) it.coerceIn(-1.5, 1.5) else 0.0 }
                p.z = (p.z + v[2].coerceIn(-0.08, 0.08)).let { if (it.isFinite()) it.coerceIn(-1.5, 1.5) else 0.0 }
                v[0] *= 0.72; v[1] *= 0.72; v[2] *= 0.72
            }
        }
        return byId
    }

    /** Orbit projection: yaw around Y, pitch around X, perspective divide. Returns (x, y, scale). */
    fun project(p: P, yaw: Double, pitch: Double): Triple<Double, Double, Double> {
        fun sane(v: Double) = if (v.isFinite()) v.coerceIn(-1.5, 1.5) else 0.0
        val px = sane(p.x); val py = sane(p.y); val pz = sane(p.z)
        val yw = if (yaw.isFinite()) yaw else 0.0
        val pt = if (pitch.isFinite()) pitch.coerceIn(-1.4, 1.4) else 0.0
        val cy = cos(yw); val sy = sin(yw)
        val x1 = px * cy + pz * sy
        val z1 = -px * sy + pz * cy
        val cp = cos(pt); val sp = sin(pt)
        val y2 = py * cp - z1 * sp
        val z2 = py * sp + z1 * cp
        // Denominator clamped away from 0: scale stays finite and positive even
        // for a node at/behind the camera plane (the 0.27.27 crash).
        val scale = (2.6 / (2.6 + z2).coerceAtLeast(1.1)).coerceIn(0.45, 1.9)
        fun out(v: Double) = if (v.isFinite()) v.coerceIn(-2.4, 2.4) else 0.0
        return Triple(out(x1 * scale), out(y2 * scale), scale)
    }
}

class GraphifyClient(private val transport: NeedsTransport) {
    fun fetchStatus(): DeskResult<GraphifyStatus> =
        when (val r = exchange("GET", "/api/desk/graphify/status", null)) {
            is DeskResult.Ok -> GraphifyParse.status(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no Graphify status")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<GraphifyStatus>)
        }

    fun fetchGraph(project: String, q: String, node: String, depth: Int): DeskResult<GraphifyGraph> =
        when (val r = exchange("POST", "/api/desk/graphify/graph",
            GraphifyRequest.body(project, q, node, depth).toString())) {
            is DeskResult.Ok -> GraphifyParse.graph(r.value)?.let { DeskResult.Ok(it) }
                ?: DeskResult.Error(502, "relay_bad_response", "mc-pi sent no Graphify graph")
            else -> @Suppress("UNCHECKED_CAST") (r as DeskResult<GraphifyGraph>)
        }

    private fun exchange(method: String, path: String, body: String?): DeskResult<JSONObject> = try {
        val r = transport.send(method, path, body)
        DeskErrors.map(r.status, r.json)
    } catch (e: IOException) {
        DeskResult.Offline("Pi not reachable (home Wi-Fi or VPN?)")
    } catch (e: ApiError) {
        if (e.code == 0) DeskResult.Offline(e.message ?: "Pi not reachable")
        else DeskResult.Error(e.code, "", e.message ?: "")
    }
}

/** Graphify reads as the UI sees them. Suspend functions are main-safe; no fingerprint (reads). */
object Graphify {
    private fun client(c: Context): GraphifyClient {
        val app = c.applicationContext
        return GraphifyClient(object : NeedsTransport {
            override fun send(method: String, path: String, bodyText: String?) =
                Api.raw(app, method, path, bodyText, timeoutMs = 20_000)
        })
    }

    suspend fun fetchStatus(c: Context): DeskResult<GraphifyStatus> =
        withContext(Dispatchers.IO) { client(c).fetchStatus() }

    suspend fun fetchGraph(c: Context, project: String, q: String, node: String, depth: Int): DeskResult<GraphifyGraph> =
        withContext(Dispatchers.IO) { client(c).fetchGraph(project, q, node, depth) }
}
