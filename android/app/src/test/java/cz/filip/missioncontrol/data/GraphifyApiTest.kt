package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

private class FakeGraphifyTransport : NeedsTransport {
    val sent = ArrayList<Triple<String, String, String?>>()
    var script = ArrayDeque<Any>()
    override fun send(method: String, path: String, bodyText: String?): RawReply {
        sent += Triple(method, path, bodyText)
        val n = script.removeFirstOrNull() ?: RawReply(200, JSONObject("{}"))
        if (n is IOException) throw n
        if (n is ApiError) throw n
        return n as RawReply
    }
}

private const val GSTATUS = """{"docs":4241,"nodes":11872,"edges":73194,"terms":63198,
 "projects":[{"name":"mc-desk","on":true,"docs":1095},{"name":"mission-control","on":true,"docs":3145},
             {"name":"","on":true,"docs":1},"junk"]}"""

private const val GGRAPH = """{"center":"file:mc-desk:app.js","truncated":true,
 "total_nodes":812,"total_edges":2400,"took_ms":18,
 "nodes":[{"id":"file:mc-desk:app.js","kind":"file","label":"app.js","project":"mc-desk",
           "path":"internal/web/static/app.js","degree":148},
          {"id":"symbol:mc-desk:renderNeeds","kind":"symbol","label":"renderNeeds",
           "project":"mc-desk","path":"renderNeeds","degree":41},
          {"id":"file:mc-desk:app.js","kind":"file","label":"dup","degree":1},"junk"],
 "edges":[{"from":"file:mc-desk:app.js","to":"symbol:mc-desk:renderNeeds","type":"defines"},
          {"from":"file:mc-desk:app.js","to":"file:mc-desk:gone.js","type":"refs"},
          {"from":"file:mc-desk:app.js","to":"symbol:mc-desk:renderNeeds","type":"bogus"}],
 "hits":[{"project":"mc-desk","path":"internal/web/static/app.js","kind":"file","title":"app.js",
          "snippet":"needs","score":9.5,"symbols":["renderNeeds",42]}]}"""

class GraphifyApiTest {
    @Test fun parsesStatusAndGraph() {
        val st = GraphifyParse.status(JSONObject(GSTATUS))!!
        assertEquals(4241, st.docs); assertEquals(11872, st.nodes)
        assertEquals(listOf("mc-desk", "mission-control"), st.projects.map { it.name })
        assertNull(GraphifyParse.status(JSONObject("{}")))
        assertNull(GraphifyParse.status(JSONObject("""{"projects":"none"}""")))

        val g = GraphifyParse.graph(JSONObject(GGRAPH))!!
        assertEquals(listOf("app.js", "renderNeeds"), g.nodes.map { it.label })
        assertEquals(1, g.edges.size)
        assertEquals("defines", g.edges[0].type)
        assertTrue(g.truncated); assertEquals(812, g.totalNodes)
        assertEquals("internal/web/static", g.nodes[0].folder)
        assertEquals("", g.nodes[1].folder)
        assertEquals(listOf("app.js", "renderNeeds"), g.ranked().map { it.label })
        assertEquals(listOf("defines"), g.connections("file:mc-desk:app.js").keys.toList())
        assertEquals("file:mc-desk:internal/web/static/app.js", g.hits[0].nodeId())
        assertEquals(listOf("renderNeeds"), g.hits[0].symbols)
        assertNull(GraphifyParse.graph(JSONObject("{}")))
    }

    @Test fun requestBodyClampsCaps() {
        val b = GraphifyRequest.body(" mc-desk ", " approval ", "", 99, 99999, 99999)
        assertEquals("mc-desk", b.getString("project"))
        assertEquals("approval", b.getString("q"))
        assertEquals(3, b.getInt("depth"))
        assertEquals(300, b.getInt("limit_nodes"))
        assertEquals(800, b.getInt("limit_edges"))
        val d = GraphifyRequest.body("", "", "file:x:y", 0)
        assertEquals(1, d.getInt("depth"))
        assertEquals(GraphifyRequest.PHONE_NODES, d.getInt("limit_nodes"))
    }

    @Test fun layoutDeterministicAndProjectionFinite() {
        val g = GraphifyParse.graph(JSONObject(GGRAPH))!!
        val a = GraphifyLayout.layout(g)
        val b = GraphifyLayout.layout(g)
        assertEquals(a.keys, b.keys)
        for ((id, p) in a) {
            assertEquals(p.x, b.getValue(id).x, 0.0)
            assertEquals(p.y, b.getValue(id).y, 0.0)
            assertTrue(p.x.isFinite() && p.y.isFinite() && p.z.isFinite())
            val (x, y, scale) = GraphifyLayout.project(p, 0.6, 0.35)
            assertTrue(x.isFinite() && y.isFinite() && scale > 0)
        }
    }

    @Test fun projectionNeverExplodesAtCameraPlane() {
        // 0.27.27 crash: a node at z=-2.6 made scale infinite/negative.
        for (z in listOf(-100.0, -2.6, -1.5, 0.0, 1.5, 100.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val (x, y, scale) = GraphifyLayout.project(GraphifyLayout.P("n", 5.0, -5.0, z), 0.6, 0.35)
            assertTrue("z=$z x=$x y=$y scale=$scale", x.isFinite() && y.isFinite() && scale.isFinite() && scale in 0.45..1.9)
        }
        val nodes = (0 until 300).map { GraphifyNode("file:p:f$it.kt", "file", "f$it.kt", "p", "d${it % 40}/f$it.kt", it) }
        val edges = (0 until 800).map { GraphifyEdge(nodes[it % 300].id, nodes[(it * 7 + 3) % 300].id, "refs") }
        val big = GraphifyGraph("", nodes, edges, emptyList(), true, 300, 800, 0.0)
        for ((_, p) in GraphifyLayout.layout(big)) {
            assertTrue(p.x.isFinite() && p.y.isFinite() && p.z.isFinite())
            assertTrue(p.x in -1.5..1.5 && p.y in -1.5..1.5 && p.z in -1.5..1.5)
        }
    }

    @Test fun clientRoutesAndErrors() {
        val t = FakeGraphifyTransport()
        val c = GraphifyClient(t)
        t.script.add(RawReply(200, JSONObject(GSTATUS)))
        val st = c.fetchStatus()
        assertTrue(st is DeskResult.Ok)
        assertEquals(Triple("GET", "/api/desk/graphify/status", null), t.sent[0])

        t.script.add(RawReply(200, JSONObject(GGRAPH)))
        val g = c.fetchGraph("mc-desk", "approval", "", 2)
        assertTrue(g is DeskResult.Ok)
        assertEquals("POST", t.sent[1].first)
        assertEquals("/api/desk/graphify/graph", t.sent[1].second)
        assertEquals(160, JSONObject(t.sent[1].third!!).getInt("limit_nodes"))

        // Old Pi without the route: honest 404 error, no fake graph.
        t.script.add(RawReply(404, JSONObject("""{"error":"not_found","detail":"no route"}""")))
        val old = c.fetchGraph("", "", "", 2)
        assertTrue(old is DeskResult.Error)
        assertEquals(404, (old as DeskResult.Error).status)

        t.script.add(IOException("down"))
        assertTrue(c.fetchStatus() is DeskResult.Offline)
    }
}
