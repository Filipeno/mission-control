package cz.filip.missioncontrol.ui

import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.Store
import cz.filip.missioncontrol.data.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.foundation.text.selection.SelectionContainer
import cz.filip.missioncontrol.data.TapEnrol
import android.content.ClipData
import android.content.ClipboardManager

@Composable
fun SettingsScreen(onBack: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier, showBack: Boolean = true) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }   // bump to re-read local push status

    suspend fun load() {
        try {
            s = withContext(Dispatchers.IO) { Api.get(ctx, "/api/settings") }.getJSONObject("settings"); error = null
        } catch (e: ApiError) {
            if (e.code == 401) onLoggedOut() else error = e.message
        }
    }

    var saving by remember { mutableStateOf(0) }
    var testing by remember { mutableStateOf(false) }

    /** Shows the new value at once; the Pi's answer replaces it when it arrives, and a failure reloads the old one. */
    fun save(change: JSONObject) {
        s?.let { cur ->
            val c = JSONObject(cur.toString())
            for (k in change.keys()) {
                val v = change.get(k)
                if (v is JSONObject && c.optJSONObject(k) != null) { val sub = c.getJSONObject(k); for (kk in v.keys()) sub.put(kk, v.get(kk)) }
                else c.put(k, v)
            }
            s = c
        }
        saving++
        scope.launch {
            var failed = false
            try {
                val r = withContext(Dispatchers.IO) { Api.post(ctx, "/api/settings", change) }.getJSONObject("settings")
                if (saving == 1) s = r
            } catch (e: ApiError) {
                failed = true
                Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show()
            } finally { saving-- }
            if (failed) load()
        }
    }

    fun pickTime(key: String, current: String) {
        val (h, m) = current.split(":").map { it.toInt() }
        TimePickerDialog(ctx, { _, hh, mm -> save(JSONObject().put(key, "%02d:%02d".format(hh, mm))) }, h, m, true).show()
    }

    LaunchedEffect(Unit) { load() }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showBack) IconButton(onClick = onBack, modifier = Modifier.mcTag("mc-settings-back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Mc.Text) }
            Header("Settings")
        }
        error?.let { McCard { Text(it, color = Mc.Bad) } }
        McCard {
            Label("Appearance")
            Spacer(Modifier.height(8.dp))
            Choice("Theme", ThemeMode.entries.map { it.id to it.label }, currentThemeMode(ctx).id) { setThemeMode(ctx, ThemeMode.of(it)) }
        }
        val st = s
        if (st != null) {
            McCard {
                Label("Notifications")
                ToggleRow("Mute everything", st.optBoolean("muted"), "mc-settings-muted") { save(JSONObject().put("muted", it)) }
                ToggleRow("Quiet hours (silent)", st.optBoolean("quiet_on"), "mc-settings-quiet") { save(JSONObject().put("quiet_on", it)) }
                if (st.optBoolean("quiet_on")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("From", color = Mc.Muted, modifier = Modifier.weight(1f))
                        TextButton(modifier = Modifier.mcTag("mc-settings-quiet-from"), onClick = { pickTime("quiet_from", st.getString("quiet_from")) }) {
                            Text(st.getString("quiet_from"), fontFamily = FontFamily.Monospace, color = Mc.Accent)
                        }
                        Text("to", color = Mc.Muted)
                        TextButton(modifier = Modifier.mcTag("mc-settings-quiet-to"), onClick = { pickTime("quiet_to", st.getString("quiet_to")) }) {
                            Text(st.getString("quiet_to"), fontFamily = FontFamily.Monospace, color = Mc.Accent)
                        }
                    }
                }
                Text("Which notifications", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                val kinds = st.getJSONObject("kinds")
                for ((key, label) in listOf("claude" to "Claude (finished, waiting, errors)", "sleep" to "PC sleep warnings",
                    "room" to "Room sensor", "system" to "System (backups, other)", "host" to "Laptop (battery, streams, backup)")) {
                    ToggleRow(label, kinds.optBoolean(key, true), keyedTag("mc-settings-kind", key)) { save(JSONObject().put("kinds", JSONObject().put(key, it))) }
                }
            }
            McCard {
                Label("Daily digest")
                ToggleRow("Evening digest", st.optBoolean("digest_on"), "mc-settings-digest") { save(JSONObject().put("digest_on", it)) }
                if (st.optBoolean("digest_on")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Sent at", color = Mc.Muted, modifier = Modifier.weight(1f))
                        TextButton(modifier = Modifier.mcTag("mc-settings-digest-time"), onClick = { pickTime("digest_time", st.getString("digest_time")) }) {
                            Text(st.getString("digest_time"), fontFamily = FontFamily.Monospace, color = Mc.Accent)
                        }
                    }
                }
                Text("Tasks done, commits, releases, usage left and what waits for you. Also saved in Docs. Quiet hours make it silent.", color = Mc.Muted, fontSize = 13.sp)
                TextButton(modifier = Modifier.mcTag("mc-settings-digest-now"), onClick = {
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { Api.post(ctx, "/api/digest/now") }
                            Toast.makeText(ctx, "Digest requested: it arrives in a minute", Toast.LENGTH_SHORT).show()
                        } catch (e: ApiError) { Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Send digest now", color = Mc.Accent) }
            }
            McCard {
                Label("Approvals")
                ToggleRow("Wake PC when I approve", st.optBoolean("wake_on_approve"), "mc-settings-wake-on-approve") { save(JSONObject().put("wake_on_approve", it)) }
                Text("When you answer an approval while the PC sleeps, the Pi wakes it.", color = Mc.Muted, fontSize = 13.sp)
            }
            McCard {
                Label("Ideas")
                ToggleRow("Send audio instead of speech-to-text", st.optBoolean("ideas_audio"), "mc-settings-ideas-audio") { save(JSONObject().put("ideas_audio", it)) }
                Text("Audio is saved next to the inbox message; Whisper transcription is not set up yet.", color = Mc.Muted, fontSize = 13.sp)
            }
        }
        McCard {
            Label("Class notes (mc-desk)")
            var notesUrl by remember { mutableStateOf(Store.notesBaseUrl(ctx)) }
            var notesTok by remember { mutableStateOf("") }
            FieldLabel("Notes server URL")
            OutlinedTextField(
                value = notesUrl,
                onValueChange = { notesUrl = it },
                placeholder = { Text(Store.NOTES_URL_HINT) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().mcTag("mc-settings-notes-url"),
            )
            FieldLabel(if (Store.notesToken(ctx) != null) "mc-desk token (set; type to replace)" else "mc-desk token (optional: the Pi key is used)")
            OutlinedTextField(
                value = notesTok,
                onValueChange = { notesTok = it },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().mcTag("mc-settings-notes-token"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(modifier = Modifier.mcTag("mc-settings-notes-save"), onClick = {
                    val cleaned = notesUrl.trim().trimEnd('/')
                    notesUrl = cleaned
                    Store.setNotesBaseUrl(ctx, cleaned)
                    if (notesTok.isNotBlank()) { Store.setNotesToken(ctx, notesTok); notesTok = "" }
                    cz.filip.missioncontrol.notes.NotesUploadWorker.schedule(ctx)
                    Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
                }) { Text("Save", color = Mc.Accent) }
            }
        }
        McCard {
            Label("Notifications connection")
            tick.let { }
            Text("Status: ${Store.pushStatus(ctx)}", color = Mc.Text, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            Text("Outside home: ${Store.remoteUrl(ctx).ifBlank { "not set" }}", color = Mc.Muted, fontSize = 13.sp)
            val last = Store.lastPushAt(ctx)
            if (last > 0) Text("Last notification: ${clock(last / 1000.0)}", color = Mc.Muted, fontSize = 14.sp)
            TextButton(modifier = Modifier.mcTag("mc-settings-push-test"), enabled = !testing, onClick = {
                testing = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { Api.post(ctx, "/api/push/test") }
                        Toast.makeText(ctx, "Test sent", Toast.LENGTH_SHORT).show()
                    } catch (e: ApiError) {
                        Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show()
                    }
                    testing = false
                    tick++
                }
            }) { Text("Send test notification", color = Mc.Accent) }
        }
        McCard {
            Label("About & updates")
            Text("Mission Control ${Updater.installedName}", color = Mc.Text, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp))
            Text("Build ${Updater.installedCode}", color = Mc.Muted, fontSize = 13.sp)
            if (Updater.status.isNotBlank()) Text(Updater.status, color = if (Updater.updateAvailable) Mc.Warn else Mc.Muted, fontSize = 14.sp,
                modifier = Modifier.padding(top = 6.dp))
            Updater.latest?.takeIf { Updater.updateAvailable && it.notes.isNotBlank() }?.let { Text(it.notes, color = Mc.Text, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
            Row {
                TextButton(modifier = Modifier.mcTag("mc-settings-update-check"), enabled = !Updater.busy, onClick = { kotlin.concurrent.thread { Updater.check(ctx.applicationContext, force = true) } }) {
                    Text("Check for updates", color = Mc.Accent)
                }
                if (Updater.updateAvailable) TextButton(modifier = Modifier.mcTag("mc-settings-update-install"), enabled = !Updater.busy, onClick = {
                    kotlin.concurrent.thread {
                        val err = Updater.downloadAndInstall(ctx.applicationContext)
                        if (err != null) android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(ctx, err, Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Install ${Updater.latest?.name}", color = Mc.Warn) }
            }
        }
        TapKeyCard()
        McCard {
            Label("Account")
            Text("Pi: ${Store.baseUrl(ctx)}", color = Mc.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            TextButton(modifier = Modifier.mcTag("mc-settings-logout"), onClick = {
                // Leave at once; the Pi is told in the background with the token we still hold.
                val token = Store.token(ctx)
                val app = ctx.applicationContext
                kotlin.concurrent.thread { runCatching { Api.call(app, "POST", "/api/logout", JSONObject(), token = token) } }
                Store.setToken(ctx, null)
                onLoggedOut()
            }) { Text("Log out", color = Mc.Bad) }
        }
    }
}

/** The key that signs writes and admin commands: its fingerprint, and whether the Pi takes it yet. */
@Composable
private fun TapKeyCard() {
    val ctx = LocalContext.current
    var round by remember { mutableStateOf(0) }
    var state by remember { mutableStateOf<TapEnrol.State?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(round) {
        runCatching { withContext(Dispatchers.IO) { TapEnrol.sync(ctx.applicationContext) } }
            .onSuccess { state = it; error = null }
            .onFailure { error = if (it is ApiError && it.code == 404) "The Pi is older than this app." else it.message }
    }
    McCard {
        Label("Admin approval key")
        state?.let { s ->
            Text(s.fingerprint, color = Mc.Text, fontSize = 17.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(top = 6.dp).mcTag("mc-settings-tapkey-fingerprint"))
            val pc = "ssh pi \"cd mission-control && .venv/bin/python mcpi.py tap-key-allow ${s.fingerprint}\""
            Text(when (s.status) {
                "enrolled" -> "Allowed on the Pi." + if (s.mode == "enforce") " Unsigned writes are refused." else " Unsigned writes still pass."
                "pending" -> "Waiting. Allow it from the PC:"
                else -> "The Pi does not know this key."
            }, color = if (s.status == "enrolled") Mc.Good else Mc.Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            if (s.status == "pending") SelectionContainer {
                Text(pc, color = Mc.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 4.dp))
            }
        }
        error?.let { Text(it, color = Mc.Bad, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp)) }
        TextButton(modifier = Modifier.mcTag("mc-settings-tapkey-refresh"), onClick = { round++ }) { Text("Check again", color = Mc.Accent) }
        // The PC's admin helper pins this key when it is installed (-PhoneKey).
        state?.let { s ->
            TextButton(modifier = Modifier.mcTag("mc-settings-tapkey-copy"), onClick = {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("approval key", s.publicKey))
                Toast.makeText(ctx, "Public key copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy public key (for the PC)", color = Mc.Accent) }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Mc.Text, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.mcTag(tag), colors = SwitchDefaults.colors(checkedTrackColor = Mc.Accent))
    }
}
