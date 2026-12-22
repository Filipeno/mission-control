package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.concurrent.thread

private class SoftKey : TapSigner {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    override fun publicKeyDer(): ByteArray = pair.public.encoded
    override fun sign(message: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private); update(message); sign()
    }
}

private fun publicKey(der: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))

private fun verifies(key: PublicKey, message: ByteArray, sigB64: String) = Signature.getInstance("SHA256withECDSA").run {
    initVerify(key); update(message); verify(Base64.getDecoder().decode(sigB64))
}

/** One request as it went over the wire. */
private class Wire(val method: String, val target: String, val headers: Map<String, String>, val body: ByteArray)

private fun capture(send: (base: String) -> HttpURLConnection): Wire {
    ServerSocket(0).use { server ->
        var wire: Wire? = null
        val t = thread {
            server.accept().use { s ->
                val input = s.getInputStream().buffered()
                fun line(): String = buildString {
                    while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) append(c.toChar()) }
                }
                val (method, target) = line().split(" ")
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val l = line(); if (l.isEmpty()) break
                    headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim()
                }
                val n = headers["content-length"]?.toInt() ?: 0
                val body = ByteArray(n)
                var got = 0
                while (got < n) { val r = input.read(body, got, n - got); if (r < 0) break; got += r }
                wire = Wire(method, target, headers, body)
                s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
            }
        }
        send("http://127.0.0.1:${server.localPort}").run { responseCode; disconnect() }
        t.join(10_000)
        return wire!!
    }
}

class TapSignTest {
    private val vector = JSONObject(javaClass.classLoader!!.getResource("sign-vector.json")!!.readText())
    private val vectorKey = publicKey(Base64.getDecoder().decode(vector.getString("public_key")))

    private fun vectorCard(): AdminCard {
        val a = vector.getJSONObject("admin")
        val command = a.getString("command")
        val card = JSONObject().put("pc", a.getString("pc")).put("challenge", a.getString("challenge"))
            .put("expiry", a.getLong("expiry")).put("timeout", a.getInt("timeout")).put("command", command)
            .put("command_bytes", command.toByteArray(Charsets.UTF_8).size)
        return AdminCard.of(JSONObject().put("admin", card))!!
    }

    @Test fun messagesMatchThePcAndThePi() {
        assertEquals(vector.getString("fingerprint"), TapSign.fingerprint(Base64.getDecoder().decode(vector.getString("public_key"))))
        val a = vector.getJSONObject("admin")
        assertEquals(a.getString("message"), vectorCard().message().toString(Charsets.UTF_8))
        assertTrue(verifies(vectorKey, vectorCard().message(), a.getString("signature")))
        val r = vector.getJSONObject("request")
        val msg = TapSign.requestMessage(r.getString("method"), r.getString("path"), r.getString("body").toByteArray(Charsets.UTF_8),
            r.getLong("ts"), r.getString("nonce"))
        assertEquals(r.getString("message"), msg.toString(Charsets.UTF_8))
        assertTrue(verifies(vectorKey, msg, r.getString("signature")))
        val b = vector.getJSONObject("browser")
        assertEquals(b.getString("message"), TapSign.browserMessage(b.getString("site"), b.getLong("ts")))
    }

    @Test fun everyWriteIsSignedAsSent() {
        val key = SoftKey()
        val cases = listOf(
            Triple("POST", "/api/approvals/x/answer", "{\"a\":\"č\"}".toByteArray(Charsets.UTF_8)),
            Triple("POST", "/api/launch/upload?name=a+b%C4%8D.txt", ByteArray(200_000) { (it % 251).toByte() }),
            Triple("POST", "/api/ideas?text=it's here č", ByteArray(3)),
            Triple("DELETE", "/api/desk/local/load", null),
        )
        for ((method, path, body) in cases) {
            val w = capture { base ->
                Api.open(base, method, path).also { Api.send(it, method, path, "tok", body, "application/json", key) }
            }
            assertEquals(method, w.method)
            assertEquals("Bearer tok", w.headers["authorization"])
            assertEquals(TapSign.fingerprint(key.publicKeyDer()), w.headers["x-mc-key"])
            val msg = TapSign.requestMessage(w.method, w.target, w.body, w.headers["x-mc-ts"]!!.toLong(), w.headers["x-mc-nonce"]!!)
            assertTrue("$method $path sent as ${w.target}", verifies(publicKey(key.publicKeyDer()), msg, w.headers["x-mc-sig"]!!))
            assertTrue(w.headers["x-mc-nonce"]!!.matches(Regex("[A-Za-z0-9_-]{16,64}")))
        }
    }

    @Test fun readsAndLoginAreNotSigned() {
        val key = SoftKey()
        val get = capture { base -> Api.open(base, "GET", "/api/home").also { Api.send(it, "GET", "/api/home", "tok", null, "application/json", key) } }
        assertNull(get.headers["x-mc-sig"])
        val login = capture { base -> Api.open(base, "POST", "/api/login").also { Api.send(it, "POST", "/api/login", null, "{}".toByteArray(), "application/json", key) } }
        assertNull(login.headers["x-mc-sig"])
    }

    @Test fun aKeyThatCannotSignSendsNoSignature() {
        val broken = object : TapSigner {
            override fun publicKeyDer(): ByteArray = throw IllegalStateException("no KeyStore")
            override fun sign(message: ByteArray): ByteArray = throw IllegalStateException("no KeyStore")
        }
        val w = capture { base -> Api.open(base, "POST", "/api/x").also { Api.send(it, "POST", "/api/x", "tok", "{}".toByteArray(), "application/json", broken) } }
        assertNull(w.headers["x-mc-sig"])
    }

    private fun card(command: String, bytes: Int = command.toByteArray(Charsets.UTF_8).size) =
        AdminCard("PC", "0".repeat(32), 1900000000, 120, command, bytes, "")

    @Test fun runArmsOnlyOnACardThatHasStoodStill() {
        val arm = RunArm(1000)
        assertFalse("nothing shown yet", arm.armed(10_000))
        assertTrue(arm.shows(10_000, card("Get-Date").shown("t")))
        assertFalse("just appeared", arm.armed(10_999))
        assertTrue(arm.armed(11_000))
        assertFalse("the same card again", arm.shows(12_000, card("Get-Date").shown("t")))
        assertTrue(arm.armed(12_000))
        for ((n, changed) in listOf(card("net user x y /add").shown("t"), card("net user x y /add").shown("Harmless"),
                AdminCard("PC", "1".repeat(32), 1900000000, 120, "net user x y /add", 17, "").shown("Harmless")).withIndex()) {
            val now = 20_000L + n * 5_000
            assertTrue(arm.shows(now, changed))
            assertFalse("just changed", arm.armed(now + 999))
            assertTrue(arm.armed(now + 1000))
        }
        assertTrue(arm.at(50_000, 700))
        assertTrue(arm.armed(51_000))
        assertFalse("did not move", arm.at(52_000, 700))
        assertTrue(arm.at(53_000, 300))
        assertFalse("just moved under the finger", arm.armed(53_500))
        assertTrue(arm.armed(54_000))
    }

    @Test fun commandThatCannotBeShownIsNotSigned() {
        val key = SoftKey()
        assertNull(card("Restart-Service spooler\n\tWrite-Output 'Škola'").problem())
        val bad = listOf(
            card("calc\u202eexe"), card("ca\u200blc"), card("calc\u00a0x"), card("calc\rdel"), card("ca\u0455c"),
            card("calc\u001b[2J"), card("calc", bytes = 9000), card(""),
            AdminCard.of(JSONObject().put("admin", JSONObject()))!!,
            AdminCard.of(JSONObject().put("admin", "text"))!!,
        )
        for (c in bad) {
            assertNotNull(c.command, c.problem())
            assertThrows(IllegalStateException::class.java) { c.sign(key) }
        }
        assertNull(AdminCard.of(JSONObject()))
        val good = card("Get-Date")
        assertTrue(verifies(publicKey(key.publicKeyDer()), good.message(), good.sign(key)))
    }
}
