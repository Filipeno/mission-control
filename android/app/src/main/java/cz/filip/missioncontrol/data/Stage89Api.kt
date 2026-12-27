package cz.filip.missioncontrol.data

import android.content.Context
import org.json.JSONObject

/*
 * Stage8 brainstorm + Stage9 device lab through mc-pi (tier 0).
 * Kill release / gateway are main-only on the daemon; the phone
 * can engage the kill switch, never release it. Parsing is pure;
 * unknown rows are dropped.
 */
class BrainstormSession(val id: String, val title: String, val stage: String,
                        val participants: List<String>, val entries: Int, val plan: String)
class LabDevice(val serial: String, val state: String, val transport: String, val model: String)
class LabStatus(val killed: Boolean, val devices: List<LabDevice>,
                val emulatorAvd: String, val companion: String,
                /** The PC could really list its devices: an empty list then means nothing is plugged in. */
                val devicesKnown: Boolean = false)

enum class MyPhone { Connected, NotConnected, Unknown }

/** The "My phone" row. [lab] null = no answer that may still be believed (none yet, failed, or from before a pause). */
fun myPhone(lab: LabStatus?): MyPhone = when {
    lab == null -> MyPhone.Unknown
    lab.devices.any { it.state == "device" && (it.transport == "usb" || it.transport == "wifi") } -> MyPhone.Connected
    lab.devicesKnown -> MyPhone.NotConnected
    else -> MyPhone.Unknown
}

object Stage89Parse {
    fun sessions(o: JSONObject): List<BrainstormSession> {
        val out = mutableListOf<BrainstormSession>()
        o.optJSONArray("sessions")?.let { a ->
            for (i in 0 until a.length()) {
                val s = a.optJSONObject(i) ?: continue
                val id = s.optString("id"); val stage = s.optString("stage")
                if (id.isBlank() || stage !in setOf("intake", "drafting", "critique", "merge", "sent", "done")) continue
                val parts = mutableListOf<String>()
                s.optJSONArray("participants")?.let { p -> for (j in 0 until p.length()) parts += p.optString(j) }
                out += BrainstormSession(id, s.optString("title"), stage, parts,
                    s.optInt("entries", 0), s.optString("plan"))
            }
        }
        return out
    }

    fun lab(o: JSONObject): LabStatus {
        val devs = mutableListOf<LabDevice>()
        o.optJSONArray("devices")?.let { a ->
            for (i in 0 until a.length()) {
                val d = a.optJSONObject(i) ?: continue
                if (d.optString("serial").isBlank()) continue
                devs += LabDevice(d.optString("serial"), d.optString("state"),
                    d.optString("transport"), d.optString("model"))
            }
        }
        return LabStatus(o.optBoolean("killed"), devs,
            o.optString("emulator_avd"), o.optString("companion"), o.optBoolean("devices_known"))
    }

    fun nextStage(stage: String): String? = when (stage) {
        "intake" -> "drafting"; "drafting" -> "critique"; "critique" -> "merge"
        "merge" -> "sent"; "sent" -> "done"; else -> null
    }
}

object Stage89 {
    fun sessions(c: Context): List<BrainstormSession> =
        Stage89Parse.sessions(Api.get(c, "/api/brainstorm"))
    fun create(c: Context, idea: String): JSONObject =
        Api.relayPost(c, "/api/brainstorm/create", JSONObject().put("idea", idea))
    fun advance(c: Context, id: String, to: String): JSONObject =
        Api.relayPost(c, "/api/brainstorm/advance", JSONObject().put("id", id).put("to", to))
    fun lab(c: Context): LabStatus = Stage89Parse.lab(Api.get(c, "/api/devicelab"))
    fun kill(c: Context, on: Boolean): JSONObject =
        Api.post(c, "/api/devicelab/kill", JSONObject().put("on", on))
    fun emulator(c: Context, action: String): JSONObject =
        Api.post(c, "/api/devicelab/emulator", JSONObject().put("action", action))
    fun screenshot(c: Context): JSONObject =
        Api.post(c, "/api/devicelab/act", JSONObject().put("verb", "screenshot"))
}
