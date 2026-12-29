package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/*
 * Stage11 advisor + Stage15 extensions through mc-pi (tier 0).
 * Parsing is pure and tolerant: unknown rows are dropped, missing
 * fields read as empty, numbers where text is expected are shown
 * as text. Generic rows (panels/connectors/checks/promotions/
 * whatsnew items/applied) arrive as strings or small objects and
 * are flattened to one display label each.
 */
class AdvisorProject(val name: String, val path: String, val hasExtension: Boolean)
class AdvisorSuggestion(val id: String, val project: String, val kind: String,
                        val title: String, val reason: String, val expectedSaving: String,
                        val status: String, val source: String,
                        /** False when mc-desk has no files for it, so "Do it" would be refused. */
                        val canApply: Boolean = true)
class WhatsNew(val due: Boolean, val lastScan: String, val items: List<String>)
class AdvisorData(val projects: List<AdvisorProject>, val suggestions: List<AdvisorSuggestion>,
                  val whatsnew: WhatsNew, val applied: List<String>)
class ExtensionTool(val name: String, val description: String, val command: String = "")
class ExtensionPanel(val title: String, val lines: List<String>)
class ExtensionRun(val tool: String, val exitCode: Int, val timedOut: Boolean, val at: String, val output: String)
class McExtension(val project: String, val name: String, val version: String,
                  val tools: List<ExtensionTool>, val panels: List<String>,
                  val connectors: List<String>, val checks: List<String>, val error: String,
                  val cards: List<ExtensionPanel> = emptyList(), val last: List<ExtensionRun> = emptyList())
class ExtensionsData(val extensions: List<McExtension>, val promotions: List<String>)

object Stage1115Parse {
    private fun label(o: JSONObject, key: String): String {
        val v = o.opt(key) ?: return ""
        return if (v is Number || v is Boolean) v.toString() else (v as? String)?.take(500) ?: ""
    }

    private fun rowLabel(v: Any?): String = when (v) {
        is String -> v.take(300)
        is JSONObject -> listOf("title", "name", "label", "id", "text")
            .firstNotNullOfOrNull { k -> label(v, k).takeIf { it.isNotBlank() } }
            ?.let { main ->
                val extra = listOf("status", "version", "detail")
                    .firstNotNullOfOrNull { k -> label(v, k).takeIf { it.isNotBlank() } }
                if (extra == null) main else "$main · $extra"
            } ?: ""
        else -> ""
    }

    private fun rows(o: JSONObject, key: String): List<String> {
        val out = mutableListOf<String>()
        o.optJSONArray(key)?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                rowLabel(a.opt(i)).takeIf { it.isNotBlank() }?.let { out += it }
            }
        }
        return out
    }

    private fun suggestion(s: JSONObject): AdvisorSuggestion? {
        val id = s.optString("id")
        val title = s.optString("title"); val kind = s.optString("kind")
        if (id.isBlank() || (title.isBlank() && kind.isBlank())) return null
        return AdvisorSuggestion(id, s.optString("project"), kind, title,
            s.optString("reason"), label(s, "expected_saving"),
            s.optString("status").ifBlank { "open" }, s.optString("source"), s.optBoolean("can_apply", true))
    }

    fun advisor(o: JSONObject): AdvisorData {
        val projects = mutableListOf<AdvisorProject>()
        o.optJSONArray("projects")?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                val p = a.optJSONObject(i) ?: continue
                if (p.optString("name").isBlank()) continue
                projects += AdvisorProject(p.optString("name"), p.optString("path"),
                    p.optBoolean("has_extension"))
            }
        }
        val suggestions = mutableListOf<AdvisorSuggestion>()
        o.optJSONArray("suggestions")?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                a.optJSONObject(i)?.let { suggestion(it) }?.let { suggestions += it }
            }
        }
        val w = o.optJSONObject("whatsnew") ?: JSONObject()
        val due = w.optBoolean("due") || label(w, "due") == "true"
        return AdvisorData(projects, suggestions,
            WhatsNew(due, w.optString("last_scan"), rows(w, "items")), rows(o, "applied"))
    }

    private fun <T> objects(o: JSONObject, key: String, make: (JSONObject) -> T?): List<T> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until minOf(a.length(), 50)).mapNotNull { a.optJSONObject(it)?.let(make) }
    }

    fun extensions(o: JSONObject): ExtensionsData {
        val out = mutableListOf<McExtension>()
        o.optJSONArray("extensions")?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) {
                val e = a.optJSONObject(i) ?: continue
                if (e.optString("name").isBlank()) continue
                val tools = mutableListOf<ExtensionTool>()
                e.optJSONArray("tools")?.let { t ->
                    for (j in 0 until minOf(t.length(), 100)) {
                        val tool = t.optJSONObject(j) ?: continue
                        if (tool.optString("name").isBlank()) continue
                        tools += ExtensionTool(tool.optString("name"),
                            tool.optString("description"), tool.optString("command"))
                    }
                }
                out += McExtension(e.optString("project"), e.optString("name"),
                    e.optString("version"), tools, rows(e, "panels"),
                    rows(e, "connectors"), rows(e, "checks"), e.optString("error"),
                    objects(e, "panels") { n ->
                        n.optString("title").takeIf { it.isNotBlank() }?.let { ExtensionPanel(it, rows(n, "lines")) }
                    },
                    objects(e, "last") { r ->
                        r.optString("tool").takeIf { it.isNotBlank() }?.let {
                            ExtensionRun(it, r.optInt("exit_code", -1), r.optBoolean("timed_out"), r.optString("at"), r.optString("output"))
                        }
                    })
            }
        }
        return ExtensionsData(out, rows(o, "promotions"))
    }
}

object Stage1115 {
    fun advisor(c: Context): AdvisorData = Stage1115Parse.advisor(Api.get(c, "/api/advisor"))
    fun scan(c: Context, project: String): AdvisorData =
        Stage1115Parse.advisor(Api.relayPost(c, "/api/advisor/scan",
            JSONObject().put("project", project)))
    fun apply(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/advisor/apply", JSONObject().put("id", id))
    fun undo(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/advisor/undo", JSONObject().put("id", id))
    fun dismiss(c: Context, id: String): JSONObject =
        Api.relayPost(c, "/api/advisor/dismiss", JSONObject().put("id", id))
    fun extensions(c: Context, project: String = ""): ExtensionsData {
        val path = if (project.isBlank()) "/api/extensions"
            else "/api/extensions?project=" +
                URLEncoder.encode(project, "UTF-8").replace("+", "%20")
        return Stage1115Parse.extensions(Api.get(c, path))
    }
    fun run(c: Context, project: String, tool: String,
            args: List<String> = emptyList()): JSONObject =
        Api.post(c, "/api/extensions/run", JSONObject()
            .put("project", project).put("tool", tool)
            .put("args", JSONArray(args)))
}
