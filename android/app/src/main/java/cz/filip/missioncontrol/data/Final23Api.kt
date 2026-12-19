package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONObject

/*
 * Final23 (0.27.23) through mc-pi (tier 0): Stage5 parity
 * gaps, Stage6 watchdog, Stage13 proposals, backups.
 * Parsing is pure/tolerant and whitelisted: archive paths
 * and proposal detail are never read here. Decide/create/
 * restore are main-token only and not relayed to the phone.
 */
class ParityGapRow(val engine: String, val feature: String,
                   val state: String, val note: String)
class WatchdogRow(val serviceId: String, val state: String,
                  val action: String, val lastAt: String)
class ProposalRow(val id: String, val project: String, val kind: String,
                  val title: String, val state: String, val canary: String)
class BackupRow(val id: String, val createdAt: String, val files: Int,
                val totalBytes: Long, val verified: Boolean, val restoreTest: String)
class Final23Data(val gaps: List<ParityGapRow>, val watchdog: List<WatchdogRow>,
                  val proposals: List<ProposalRow>, val backups: List<BackupRow>,
                  val stuckCount: Int)

object Final23Parse {
    fun data(o: JSONObject): Final23Data {
        val gaps = mutableListOf<ParityGapRow>()
        o.optJSONArray("parity_gaps")?.let { a ->
            for (i in 0 until minOf(a.length(), 80)) {
                val r = a.optJSONObject(i) ?: continue
                gaps += ParityGapRow(r.optString("engine"), r.optString("feature"),
                    r.optString("state"), r.optString("note").take(200))
            }
        }
        val watchdog = mutableListOf<WatchdogRow>()
        o.optJSONArray("watchdog")?.let { a ->
            for (i in 0 until minOf(a.length(), 30)) {
                val r = a.optJSONObject(i) ?: continue
                watchdog += WatchdogRow(r.optString("service_id"), r.optString("state"),
                    r.optString("action"), r.optString("last_at"))
            }
        }
        val proposals = mutableListOf<ProposalRow>()
        o.optJSONArray("proposals")?.let { a ->
            for (i in 0 until minOf(a.length(), 50)) {
                val r = a.optJSONObject(i) ?: continue
                if (r.optString("id").isBlank()) continue
                proposals += ProposalRow(r.optString("id"),
                    r.optString("project").take(120), r.optString("kind"),
                    r.optString("title").take(200), r.optString("state"),
                    r.optString("canary"))
            }
        }
        val backups = mutableListOf<BackupRow>()
        o.optJSONArray("backups")?.let { a ->
            for (i in 0 until minOf(a.length(), 30)) {
                val r = a.optJSONObject(i) ?: continue
                if (r.optString("id").isBlank()) continue
                backups += BackupRow(r.optString("id"), r.optString("created_at"),
                    r.optInt("files"), r.optLong("total_bytes"),
                    r.optBoolean("verified"), r.optString("restore_test").take(60))
            }
        }
        return Final23Data(gaps, watchdog, proposals, backups,
            o.optJSONArray("stuck")?.length() ?: 0)
    }
}

object Final23 {
    fun load(c: Context): Final23Data =
        Final23Parse.data(Api.get(c, "/api/final23"))
    fun probe(c: Context): String =
        Api.post(c, "/api/final23/probe", JSONObject())
            .optString("gemini_route").ifBlank { "unavailable" }
    fun proposalAdd(c: Context, project: String, title: String): JSONObject =
        Api.post(c, "/api/final23/proposal/add", JSONObject()
            .put("project", project).put("kind", "fix").put("title", title))
    fun backupVerify(c: Context, id: String): Boolean =
        Api.post(c, "/api/final23/backup/verify", JSONObject().put("id", id))
            .optBoolean("verified")
}
