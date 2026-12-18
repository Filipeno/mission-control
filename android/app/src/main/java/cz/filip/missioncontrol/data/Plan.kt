package cz.filip.missioncontrol.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/*
 * Plan data layer (round 6m): models + API for the mc-pi Plan routes (pi/plan_hub.py), which relay
 * to mc-desk's plan_projects / plan_items / plan_item_create / plan_item_update / plan_item_delete /
 * plan_timeline tools. Writes are tier 0 (no fingerprint): the body carries a fresh mutation_id
 * (mc-pi and mc-desk both dedupe it) and, for update/delete, expected_version (CAS). Parsing and
 * the status cycle are pure, so they are unit-tested on the JVM; only [Plan] touches Android.
 */

val PLAN_STATUSES = listOf("todo", "doing", "done", "blocked")

class PlanProject(
    val id: String, val title: String, val goal: String, val status: String,
    val chatId: String, val createdAt: String, val updatedAt: String, val version: Int,
)

class PlanItem(
    val id: String, val title: String, val status: String, val projectId: String, val chatId: String,
    val goal: String, val notes: String, val createdAt: String, val updatedAt: String, val version: Int,
) {
    fun withStatus(s: String) = PlanItem(id, title, s, projectId, chatId, goal, notes, createdAt, updatedAt, version)
}

/** Projects + items as one screen load. [mcOnline] false = the Pi served its last good lists ([ageS] old). */
class PlanSnapshot(
    val projects: List<PlanProject>, val items: List<PlanItem>,
    val mcOnline: Boolean, val cached: Boolean, val ageS: Int?, val error: String?,
)

class PlanTimelineEntry(
    val id: String, val at: String, val kind: String, val title: String, val text: String,
    val itemId: String, val projectId: String, val chatId: String, val status: String,
)

sealed interface PlanResult<out T> {
    class Ok<T>(val value: T) : PlanResult<T>
    /** 409 version_conflict / mutation_id_reused: it changed elsewhere; reload before retrying. */
    class Conflict(val code: String, val detail: String = "", val item: PlanItem? = null) : PlanResult<Nothing>
    /** Pi unreachable, 503 mc_offline, 502 relay_*: nothing was written. */
    class Offline(val code: String) : PlanResult<Nothing>
    /** The app's own 401: the only result that logs out (like Needs). */
    object Unauthorized : PlanResult<Nothing>
    /** 400/404 (bad_args, item_not_found, not_configured on an old Pi): a retry as-is would not help. */
    class Invalid(val code: String, val detail: String = "") : PlanResult<Nothing>
    class Error(val status: Int, val code: String, val detail: String = "") : PlanResult<Nothing>
}

val PlanResult<*>.shouldLogOut: Boolean get() = this is PlanResult.Unauthorized

/** Tap cycle on a status chip: todo -> doing -> done -> todo; blocked -> doing (unblock it). */
fun planNextStatus(status: String): String = when (status) {
    "todo" -> "doing"
    "doing" -> "done"
    "done" -> "todo"
    "blocked" -> "doing"
    else -> "todo"
}

private fun JSONObject.str(k: String): String? = if (!has(k) || isNull(k)) null else optString(k)
private fun JSONObject.strOr(k: String, d: String = ""): String = str(k) ?: d
private fun JSONObject.ageOrNull(): Int? = if (!has("age_s") || isNull("age_s")) null else optInt("age_s")

object PlanParse {
    fun project(o: JSONObject) = PlanProject(
        id = o.strOr("id"), title = o.strOr("title").ifBlank { o.strOr("name") }, goal = o.strOr("goal"),
        status = o.strOr("status"), chatId = o.strOr("chat_id"), createdAt = o.strOr("created_at"),
        updatedAt = o.strOr("updated_at"), version = o.optInt("version"),
    )

    fun item(o: JSONObject): PlanItem {
        val status = o.strOr("status")
        return PlanItem(
            id = o.strOr("id"), title = o.strOr("title"), status = if (status in PLAN_STATUSES) status else "todo",
            projectId = o.strOr("project_id"), chatId = o.strOr("chat_id"), goal = o.strOr("goal"),
            notes = o.strOr("notes"), createdAt = o.strOr("created_at"), updatedAt = o.strOr("updated_at"),
            version = o.optInt("version"),
        )
    }

    private fun <T> rows(j: JSONObject, key: String, parse: (JSONObject) -> T): List<T> {
        val arr = j.optJSONArray(key) ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(parse) }.filter {
            (it as? PlanItem)?.id?.isNotBlank() ?: (it as? PlanProject)?.id?.isNotBlank() ?: true
        }
    }

    fun projects(j: JSONObject): List<PlanProject> = rows(j, "projects", ::project)
    fun items(j: JSONObject): List<PlanItem> = rows(j, "items", ::item)

    fun timeline(j: JSONObject): List<PlanTimelineEntry> {
        val arr = j.optJSONArray("timeline") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o ->
            PlanTimelineEntry(
                id = o.strOr("id"), at = o.strOr("at").ifBlank { o.strOr("created_at") },
                kind = o.strOr("kind").ifBlank { o.strOr("type") }, title = o.strOr("title"), text = o.strOr("text"),
                itemId = o.strOr("item_id"), projectId = o.strOr("project_id"), chatId = o.strOr("chat_id"),
                status = o.strOr("status"),
            )
        }
    }

    /** One screen load from the two read replies; offline if either one is. */
    fun snapshot(projects: JSONObject, items: JSONObject) = PlanSnapshot(
        projects = projects(projects), items = items(items),
        mcOnline = projects.optBoolean("mc_online", true) && items.optBoolean("mc_online", true),
        cached = projects.optBoolean("cached") || items.optBoolean("cached"),
        ageS = listOfNotNull(projects.ageOrNull(), items.ageOrNull()).maxOrNull(),
        error = items.str("error") ?: projects.str("error"),
    )

    /** The item a create/update reply carries, if it carries one. */
    fun replyItem(j: JSONObject): PlanItem? = j.optJSONObject("item")?.let(::item)
}

object PlanErrors {
    fun map(status: Int, j: JSONObject): PlanResult<JSONObject> {
        val code = j.optString("error"); val detail = j.optString("detail")
        return when {
            status in 200..299 -> PlanResult.Ok(j)
            status == 401 -> PlanResult.Unauthorized
            status == 502 || status == 503 -> PlanResult.Offline(code.ifBlank { "http_$status" })
            status == 409 -> PlanResult.Conflict(code.ifBlank { "conflict" }, detail, PlanParse.replyItem(j))
            status == 400 || status == 404 -> PlanResult.Invalid(code.ifBlank { "bad_request" }, detail)
            else -> PlanResult.Error(status, code, detail)
        }
    }
}

/** The Plan API as the screen sees it. Suspend functions are main-safe. */
object Plan {
    private fun exchange(c: Context, method: String, path: String, body: JSONObject? = null): PlanResult<JSONObject> = try {
        val r = Api.raw(c, method, path, body?.toString())
        PlanErrors.map(r.status, r.json)
    } catch (e: IOException) {
        PlanResult.Offline("network")
    } catch (e: ApiError) {
        if (e.code == 0) PlanResult.Offline("network") else PlanResult.Error(e.code, "", e.message ?: "")
    }

    private fun <T> map(r: PlanResult<JSONObject>, f: (JSONObject) -> T): PlanResult<T> =
        if (r is PlanResult.Ok) PlanResult.Ok(f(r.value)) else @Suppress("UNCHECKED_CAST") (r as PlanResult<T>)

    /** GET /api/plan/projects + /api/plan/items. An old Pi (404 not_configured) is [PlanResult.Invalid]. */
    suspend fun load(c: Context): PlanResult<PlanSnapshot> = withContext(Dispatchers.IO) {
        val projects = exchange(c, "GET", "/api/plan/projects")
        if (projects !is PlanResult.Ok) return@withContext map(projects) { PlanSnapshot(emptyList(), emptyList(), false, false, null, null) }
        val items = exchange(c, "GET", "/api/plan/items")
        map(items) { PlanParse.snapshot(projects.value, it) }
    }

    suspend fun timeline(c: Context, limit: Int = 50): PlanResult<List<PlanTimelineEntry>> = withContext(Dispatchers.IO) {
        map(exchange(c, "GET", "/api/plan/timeline?limit=$limit")) { PlanParse.timeline(it) }
    }

    /** Create in [projectId] ("" = no project). Returns the created item when mc-pi sends it back. */
    suspend fun create(c: Context, title: String, projectId: String = "", status: String = "todo"): PlanResult<PlanItem?> =
        withContext(Dispatchers.IO) {
            val b = JSONObject().put("title", title.trim()).put("status", status)
                .put("mutation_id", UUID.randomUUID().toString()).put("ts", System.currentTimeMillis() / 1000)
            if (projectId.isNotBlank()) b.put("project_id", projectId)
            map(exchange(c, "POST", "/api/plan/items", b)) { PlanParse.replyItem(it) }
        }

    /** Status and/or title update with CAS on the item's version. */
    suspend fun update(c: Context, item: PlanItem, status: String? = null, title: String? = null): PlanResult<PlanItem?> =
        withContext(Dispatchers.IO) {
            val b = JSONObject().put("expected_version", item.version)
                .put("mutation_id", UUID.randomUUID().toString()).put("ts", System.currentTimeMillis() / 1000)
            if (status != null) b.put("status", status)
            if (title != null) b.put("title", title.trim())
            map(exchange(c, "POST", "/api/plan/items/${item.id}", b)) { PlanParse.replyItem(it) }
        }

    suspend fun delete(c: Context, item: PlanItem): PlanResult<Boolean> = withContext(Dispatchers.IO) {
        val b = JSONObject().put("expected_version", item.version)
            .put("mutation_id", UUID.randomUUID().toString()).put("ts", System.currentTimeMillis() / 1000)
        map(exchange(c, "POST", "/api/plan/items/${item.id}/delete", b)) { true }
    }
}
