package cz.filip.missioncontrol.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import cz.filip.missioncontrol.MainActivity
import cz.filip.missioncontrol.Tabs
import cz.filip.missioncontrol.R
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.Store
import org.json.JSONObject
import kotlin.concurrent.thread

private const val TAG = "mc-push"

/** Notification channels and how a message from mc-pi becomes a notification. */
object Notifs {
    private val channels = listOf(
        Triple("claude", "Claude", NotificationManager.IMPORTANCE_HIGH),
        Triple("sleep", "PC & sleep", NotificationManager.IMPORTANCE_HIGH),
        Triple("room", "Room", NotificationManager.IMPORTANCE_DEFAULT),
        Triple("system", "System", NotificationManager.IMPORTANCE_DEFAULT),
        Triple("quiet", "Quiet hours (silent)", NotificationManager.IMPORTANCE_LOW),
    )

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        for ((id, name, imp) in channels) {
            nm.createNotificationChannel(NotificationChannel(id, name, imp).apply {
                enableLights(true); lightColor = Color.CYAN
            })
        }
    }

    private fun idFor(group: String) = group.hashCode() and 0x7fffffff

    /** Takes a notification away by its group (a Needs card answered elsewhere: "needs:<id>"). */
    fun cancelGroup(c: Context, group: String) = c.getSystemService(NotificationManager::class.java).cancel(idFor(group))

    fun show(c: Context, m: JSONObject) {
        createChannels(c)
        val nm = c.getSystemService(NotificationManager::class.java)
        val group = m.optString("group").ifBlank { m.optString("id") }
        if (m.optString("kind") == "cancel") {
            nm.cancel(idFor(group)); return
        }
        val channel = if (m.optBoolean("quiet")) "quiet" else when (m.optString("cat")) {
            "claude", "sleep", "room" -> m.optString("cat")
            else -> "system"
        }
        val sid = m.optString("sid")
        val open = PendingIntent.getActivity(
            c, idFor(group) and 0xffff, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply {
                    if (sid.isNotBlank()) putExtra(MainActivity.EXTRA_SESSION, sid)
                    m.optString("doc").takeIf { it.isNotBlank() }?.let { putExtra(MainActivity.EXTRA_DOC, it) }
                    // mc-pi still sends the pre-regroup tab number; Tabs.fromPi names the new tab (and Board/Systems segment).
                    val dest = Tabs.fromPi(m.optInt("tab", -1))
                    if (m.optBoolean("needs")) {
                        // A Needs approval/question: open the Needs tab on that card.
                        putExtra(cz.filip.missioncontrol.widget.McWidget.EXTRA_TAB, cz.filip.missioncontrol.data.Needs.NEEDS_TAB)
                        m.optString("needs_id").takeIf { it.isNotBlank() }?.let { putExtra(cz.filip.missioncontrol.data.Needs.EXTRA_NEEDS_ID, it) }
                    } else if (dest != null) {
                        putExtra(cz.filip.missioncontrol.widget.McWidget.EXTRA_TAB, dest.tab)
                        if (dest.board >= 0) putExtra(MainActivity.EXTRA_BOARD, dest.board)
                        if (dest.systems >= 0) putExtra(MainActivity.EXTRA_SYSTEMS, dest.systems)
                    }
                },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = m.optString("body")
        val b = android.app.Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_stat_mc)
            .setColor(c.getColor(R.color.mc_notif))
            .setContentTitle(m.optString("title"))
            .setContentText(body.lineSequence().firstOrNull() ?: "")
            .setStyle(android.app.Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
        val actions = m.optJSONArray("actions")
        for (i in 0 until (actions?.length() ?: 0)) {
            val a = actions!!.getJSONObject(i)
            val intent = Intent(c, ActionReceiver::class.java)
                .putExtra("post", a.optString("post"))
                .putExtra("body", a.optJSONObject("body")?.toString() ?: "{}")
                .putExtra("notif", idFor(group))
            val pi = PendingIntent.getBroadcast(
                c, idFor(group) * 4 + i, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(android.app.Notification.Action.Builder(null, a.optString("label"), pi).build())
        }
        // A permission request: Allow / Deny right in the notification (fingerprint, strong face or PIN asked first).
        // A Claude app card (stage 11a-1) gets only Deny (one tap): Allow is given in the app, after reading the whole request.
        if (m.optString("kind") == "claude-gate" && m.optString("gkind") !in setOf("question", "plan") && m.optString("gate").isNotBlank()) {
            val card = m.optString("gkind") == "appcard"
            for ((i, d) in (if (card) listOf("deny" to "Deny") else listOf("allow" to "Allow", "deny" to "Deny")).withIndex()) {
                val pi = PendingIntent.getActivity(c, (idFor(group) and 0xfff) * 8 + 4 + i,
                    Intent(c, GateAnswerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
                        .putExtra("gate", m.optString("gate")).putExtra("decision", d.first)
                        .putExtra("summary", m.optString("summary")).putExtra("notif", idFor(group)).putExtra("gkind", m.optString("gkind"))
                        .putExtra("tier", m.optString("tier")),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                b.addAction(android.app.Notification.Action.Builder(null, d.second, pi).build())
            }
        }
        runCatching { nm.notify(idFor(group), b.build()) }   // fails only without notification permission
    }
}

/** A button in a notification: mc-pi forwards it to pc-waker (only allow-listed calls). */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val done = goAsync()
        val app = c.applicationContext
        // The button reacts at once: the notification goes away, the call runs behind it.
        app.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("notif", 0))
        thread {
            try {
                Api.post(app, "/api/action", JSONObject()
                    .put("post", intent.getStringExtra("post"))
                    .put("body", JSONObject(intent.getStringExtra("body") ?: "{}")))
            } catch (e: Exception) {
                android.util.Log.w(TAG, "action failed: ${e.message}")
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(app, "Action failed: ${e.message ?: "no answer"}", android.widget.Toast.LENGTH_LONG).show()
                }
            } finally {
                done.finish()
            }
        }
    }
}
