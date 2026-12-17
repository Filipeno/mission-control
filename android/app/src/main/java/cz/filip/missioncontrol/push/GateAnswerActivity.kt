package cz.filip.missioncontrol.push

import android.app.NotificationManager
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import cz.filip.missioncontrol.data.Api
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Invisible screen behind the Allow / Deny buttons of a permission notification: posts the answer
 * (no fingerprint for approvals, Filip 2026-12-17; mc-pi tiers.py agrees), then closes.
 */
class GateAnswerActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gate = intent.getStringExtra("gate") ?: return finish()
        val decision = intent.getStringExtra("decision") ?: return finish()
        if (decision != "allow" && decision != "deny") return finish()
        val notif = intent.getIntExtra("notif", 0)
        val app = applicationContext
        if (intent.getStringExtra("gkind") == "appcard" && decision != "deny" && !intent.getBooleanExtra("tap", false)) return finish()  // notification: no Allow for app cards
        app.getSystemService(NotificationManager::class.java).cancel(notif)
        toast(if (decision == "allow") "Allowed" else "Deny sent to the PC")
        thread {
            try {
                Api.post(app, "/api/gate/$gate/answer", JSONObject().put("decision", decision).put("payload", ""))
                cz.filip.missioncontrol.widget.SessionWidget.refresh(app)
            } catch (e: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(app, "Not sent: ${e.message ?: "failed"}. Answer it in the app.", Toast.LENGTH_LONG).show()
                }
            }
        }
        return finish()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
