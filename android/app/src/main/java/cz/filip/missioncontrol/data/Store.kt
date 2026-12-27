package cz.filip.missioncontrol.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import cz.filip.missioncontrol.BuildConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** App settings on the phone. The mc-pi token is encrypted with a key kept in the Android KeyStore. */
object Store {
    private const val KEY_ALIAS = "mc_token_key"
    /** Example only: never used as a default, so no token goes to a host Filip did not set. */
    const val NOTES_URL_HINT = "http://<mc-desk host>:17871"
    /** Public tunnel for /api/events outside home (domlab.cz replaced the expired hlubocepy.site). */
    const val DEFAULT_REMOTE_URL = "https://events.domlab.cz"
    private const val DEAD_REMOTE_DOMAIN = "hlubocepy.site"

    private fun sp(c: Context) = c.getSharedPreferences("mc", Context.MODE_PRIVATE)

    fun baseUrl(c: Context): String = sp(c).getString("base", null) ?: BuildConfig.PI_URL
    fun setBaseUrl(c: Context, url: String) = sp(c).edit().putString("base", url.trim().trimEnd('/')).apply()

    /** mc-desk notes server; "" until Filip sets it (uploads wait until then). */
    fun notesBaseUrl(c: Context): String = sp(c).getString("notes_base", null)?.trim().orEmpty()

    /** mc-desk's own token for notes uploads (separate from the mc-pi token), encrypted like it. */
    fun notesToken(c: Context): String? =
        sp(c).getString("notes_tok", null)?.let { runCatching { decrypt(it) }.getOrNull() }?.takeIf { it.isNotBlank() }

    fun setNotesToken(c: Context, t: String?) {
        val e = sp(c).edit()
        if (t.isNullOrBlank()) e.remove("notes_tok") else e.putString("notes_tok", encrypt(t.trim()))
        e.apply()
    }

    fun setNotesBaseUrl(c: Context, url: String) =
        sp(c).edit().putString("notes_base", url.trim().trimEnd('/')).apply()

    fun token(c: Context): String? = sp(c).getString("tok", null)?.let { runCatching { decrypt(it) }.getOrNull() }
    fun setToken(c: Context, t: String?) {
        sp(c).edit().apply { if (t == null) remove("tok") else putString("tok", encrypt(t)) }.apply()
    }

    /** Look of the app: "system" (follow the phone), "light" or "dark". */
    fun themeMode(c: Context): String = sp(c).getString("theme", "system") ?: "system"
    fun setThemeMode(c: Context, m: String) = sp(c).edit().putString("theme", m).apply()

    /**
     * hlubocepy.site expired 2026-12-21, so any stored/build remote address on it is dead:
     * swap it for the domlab.cz events tunnel. Any other custom value is kept as-is.
     */
    fun migrateRemoteUrl(url: String): String =
        if (url.contains(DEAD_REMOTE_DOMAIN, ignoreCase = true)) DEFAULT_REMOTE_URL else url

    /** Stored value wins, then the build's baked-in address, then the domlab.cz default. */
    fun resolveRemoteUrl(stored: String?, buildConfig: String): String = migrateRemoteUrl(
        stored?.takeIf { it.isNotBlank() }
            ?: buildConfig.takeIf { it.isNotBlank() }
            ?: DEFAULT_REMOTE_URL
    )

    /**
     * Addresses the notification long-poll may try. A loopback base (10.0.2.2 is the PC seen from the emulator) is a
     * test server: it never falls back to the public tunnel, so a test token cannot reach the real events host.
     */
    fun eventBases(base: String, remote: String): List<String> {
        val test = runCatching { java.net.URI(base).host?.lowercase() in setOf("10.0.2.2", "127.0.0.1", "localhost") }.getOrDefault(false)
        return (if (test) listOf(base) else listOf(base, remote)).filter { it.isNotBlank() }.distinct()
    }

    /** Public tunnel address: only /api/events is reachable there (notifications outside home). */
    fun remoteUrl(c: Context): String = resolveRemoteUrl(sp(c).getString("remote", null), BuildConfig.REMOTE_URL)

    /**
     * Release builds from GitHub carry no addresses (the repo is public). A build made on the PC does, so keep
     * them in the app's own settings once: later updates from GitHub then still know where the Pi is.
     */
    fun keepBuildAddresses(c: Context) {
        val e = sp(c).edit()
        if (!sp(c).contains("base") && BuildConfig.PI_URL.isNotBlank()) e.putString("base", BuildConfig.PI_URL)
        // Persist the resolved remote address: this also rewrites a stored dead hlubocepy.site value.
        val remote = resolveRemoteUrl(sp(c).getString("remote", null), BuildConfig.REMOTE_URL)
        if (sp(c).getString("remote", null) != remote) e.putString("remote", remote)
        e.apply()
    }

    /** Short text for the Settings screen ("Registered with ntfy", "ntfy app not installed", ...). */
    fun pushStatus(c: Context): String = sp(c).getString("push_status", "Starting…") ?: ""
    fun setPushStatus(c: Context, s: String) = sp(c).edit().putString("push_status", s).apply()
    fun lastPushAt(c: Context): Long = sp(c).getLong("last_push", 0)

    /** SharedPreferences key of one chat's composer draft (per chat, D03). */
    fun draftKey(sid: String): String = "draft:$sid"

    /** The unsent composer text of one chat, kept across rotation, tab switches and process death. */
    fun draft(c: Context, sid: String): String = sp(c).getString(draftKey(sid), "") ?: ""

    fun setDraft(c: Context, sid: String, text: String) {
        val e = sp(c).edit()
        if (text.isEmpty()) e.remove(draftKey(sid)) else e.putString(draftKey(sid), text)
        e.apply()
    }
    fun setLastPushAt(c: Context, t: Long) = sp(c).edit().putLong("last_push", t).apply()

    /** Last mc-desk chat list (JSON), so Chats shows cards instantly on cold start/back. */
    fun deskChats(c: Context): String = sp(c).getString("desk_chats", "") ?: ""
    fun setDeskChats(c: Context, raw: String) {
        val e = sp(c).edit()
        if (raw.isEmpty()) e.remove("desk_chats") else e.putString("desk_chats", raw)
        e.apply()
    }

    // ------------------------------------------------------------ KeyStore AES-GCM

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val all = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all.copyOfRange(0, 12)))
        return String(cipher.doFinal(all.copyOfRange(12, all.size)))
    }
}
