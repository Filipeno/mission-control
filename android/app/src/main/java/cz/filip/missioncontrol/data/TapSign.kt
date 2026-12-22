package cz.filip.missioncontrol.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** A P-256 signing key: the phone's approval key, or a software key in tests. */
interface TapSigner {
    /** X.509 SubjectPublicKeyInfo. */
    fun publicKeyDer(): ByteArray
    /** SHA256withECDSA, DER. */
    fun sign(message: ByteArray): ByteArray
}

/**
 * The approval ("tap") key in the Android KeyStore. It signs without a prompt, so Run stays one tap; it cannot leave
 * the phone, so a stolen login token signs nothing. mc-pi takes app writes, and the PC's admin helper takes admin
 * commands, only with this key's signature (once the owner has allowed it on the Pi and at the PC install).
 */
object AndroidTapKey : TapSigner {
    private const val ALIAS = "mc_tap_key"
    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    private fun ensure(): KeyStore {
        val ks = ks()
        if (!ks.containsAlias(ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }
                .generateKeyPair()
        }
        return ks
    }

    override fun publicKeyDer(): ByteArray = ensure().getCertificate(ALIAS).publicKey.encoded

    override fun sign(message: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(ensure().getKey(ALIAS, null) as PrivateKey)
        update(message)
        sign()
    }
}

/** The signed messages. The Pi (tapkeys.py) and the PC helper (mc-desk internal/admin) build the same bytes;
 * testdata/sign-vector.json is shared by all three. */
object TapSign {
    private val random = SecureRandom()

    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)

    private fun sha256Hex(b: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** 80 bits of SHA-256 over the key: what Filip compares on the phone, the Pi and the PC. */
    fun fingerprint(der: ByteArray): String = sha256Hex(der).take(20).uppercase().chunked(4).joinToString("-")

    fun isWrite(method: String) = method !in listOf("GET", "HEAD", "OPTIONS")

    private const val PLAIN = "-._~!$&()*+,;=:@/?%"

    /** Percent-encodes what the HTTP stack would rewrite on the way, so what is signed is what is sent. */
    fun encodePath(path: String): String = buildString {
        for (b in path.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xff).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in PLAIN) append(c)
            else append('%').append("%02X".format(b.toInt() and 0xff))
        }
    }

    fun requestMessage(method: String, target: String, body: ByteArray, ts: Long, nonce: String): ByteArray =
        "mc-req-v1\n$method\n$target\n${sha256Hex(body)}\n$ts\n$nonce".toByteArray(Charsets.UTF_8)

    fun requestHeaders(signer: TapSigner, method: String, target: String, body: ByteArray,
                       ts: Long = System.currentTimeMillis() / 1000, nonce: String = newNonce()): Map<String, String> = mapOf(
        "X-MC-Key" to fingerprint(signer.publicKeyDer()),
        "X-MC-Ts" to ts.toString(),
        "X-MC-Nonce" to nonce,
        "X-MC-Sig" to b64(signer.sign(requestMessage(method, target, body, ts, nonce))),
    )

    private fun newNonce(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also { random.nextBytes(it) })

    /** First autofill per site: signed with the every-time fingerprint key (Signer), not the tap key. */
    fun browserMessage(site: String, ts: Long) = "browser-approve|$site|$ts"
}

/**
 * An admin command waiting for a tap, exactly as the PC wrote it. The phone shows [command] in full and signs its
 * hash; [problem] says why Run must be off when it cannot be shown in full and faithfully.
 */
class AdminCard(val pc: String, val challenge: String, val expiry: Long, val timeout: Int, val command: String,
                private val commandBytes: Int, val reason: String) {

    fun problem(): String? = when {
        pc.isEmpty() || challenge.isEmpty() || command.isEmpty() || timeout <= 0 || expiry <= 0 ->
            "This request is damaged and cannot be run."
        command.toByteArray(Charsets.UTF_8).size != commandBytes ->
            "The command arrived incomplete and cannot be run."
        !command.all(::shown) ->
            "The command holds hidden or look-alike characters and cannot be run."
        else -> null
    }

    /** Everything the card shows about the command: any difference is a different card to [RunArm]. */
    fun shown(title: String) = listOf(title, pc, challenge, expiry, timeout, command, reason).joinToString("\u0000")

    fun message(): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256").digest(command.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "mc-admin-v1\n$pc\n$challenge\n$expiry\n$timeout\n$hash".toByteArray(Charsets.UTF_8)
    }

    /** The signature to send as admin_sig; refuses a card with a [problem]. */
    fun sign(signer: TapSigner): String {
        check(problem() == null) { problem() ?: "" }
        return TapSign.b64(signer.sign(message()))
    }

    companion object {
        /** Printable ASCII, newline, tab and accented Latin letters: the same set the PC helper accepts. */
        private fun shown(c: Char) = c == '\n' || c == '\t' || c in ' '..'~' || (c in '\u00c0'..'\u017f' && c.isLetter())

        /** Null when the approval is not an admin command; a damaged one gets a [problem]. */
        fun of(approval: JSONObject): AdminCard? {
            if (!approval.has("admin")) return null
            val o = approval.optJSONObject("admin") ?: JSONObject()
            return AdminCard(o.optString("pc"), o.optString("challenge"), o.optLong("expiry"), o.optInt("timeout"),
                o.optString("command"), o.optInt("command_bytes", -1), o.optString("reason"))
        }
    }
}

/**
 * Run stays off for a moment after an admin card appears, changes or moves, so a tap already on its way (aimed at
 * something else, or at what the card said a moment ago) cannot run it.
 */
class RunArm(val delayMs: Long = 1000) {
    private var content: String? = null
    private var top = Int.MIN_VALUE
    private var since = 0L

    /** Notes what the card says now; true when that restarted the wait. */
    fun shows(now: Long, content: String): Boolean {
        if (content == this.content) return false
        this.content = content
        since = now
        return true
    }

    /** Notes where its buttons are on the screen; true when that restarted the wait. */
    fun at(now: Long, top: Int): Boolean {
        if (top == this.top) return false
        this.top = top
        since = now
        return true
    }

    fun armed(now: Long) = content != null && now - since >= delayMs
}

/** Tells the Pi about this phone's approval key and reports what the Pi thinks of it. */
object TapEnrol {
    /** [status]: enrolled, pending (waits for the owner's command on the Pi) or unknown. */
    class State(val fingerprint: String, val publicKey: String, val status: String, val mode: String)

    /** Blocking. Throws ApiError (404 on an older Pi). */
    fun sync(c: Context, signer: TapSigner = AndroidTapKey): State {
        val der = signer.publicKeyDer()
        val fp = TapSign.fingerprint(der)
        var r = Api.get(c, "/api/tap-keys?fp=$fp")
        if (r.optString("status") == "unknown") {
            r = Api.post(c, "/api/tap-keys", JSONObject().put("public_key", TapSign.b64(der)).put("name", Build.MODEL ?: "phone"))
        }
        return State(fp, TapSign.b64(der), r.optString("status"), r.optString("mode"))
    }
}
