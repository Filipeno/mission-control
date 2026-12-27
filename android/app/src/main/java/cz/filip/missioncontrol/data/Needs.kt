package cz.filip.missioncontrol.data

import android.content.Context
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * The Needs data layer as the UI (S3) sees it. State flows: [snapshot], [rules], [needsAvailable], [needsSeq], [pending].
 * Suspend functions are main-safe. The only result that means "log out" is NeedsResult.Unauthorized (check [shouldLogOut]);
 * a Needs-route 502 relay_auth is NeedsResult.RelayAuth and must not log out.
 */
object Needs {
    /** Tab the Needs screen lives on (see Tabs). */
    const val NEEDS_TAB = cz.filip.missioncontrol.Tabs.NEEDS
    /** Intent extra on the notification tap: the need to show. */
    const val EXTRA_NEEDS_ID = "mc_needs_id"

    private val _snapshot = MutableStateFlow<NeedsSnapshot?>(null)
    private val _rules = MutableStateFlow<RulesSnapshot?>(null)
    private val _available = MutableStateFlow(false)
    private val _needsSeq = MutableStateFlow(-1L)
    private val _pending = MutableStateFlow<List<PendingTap>>(emptyList())

    private val _refused = MutableStateFlow<Map<String, NeedsResult<*>>>(emptyMap())

    /** Kept taps the Pi refused on a later try, by need id: their cards must become answerable again and say why. */
    val refused: StateFlow<Map<String, NeedsResult<*>>> = _refused
    fun refusalShown(ids: Set<String>) = _refused.update { it - ids }

    val snapshot: StateFlow<NeedsSnapshot?> = _snapshot
    val rules: StateFlow<RulesSnapshot?> = _rules
    /** False on an old Pi or when mc-pi has no mc-desk configured: S3 hides the Needs tab. */
    val needsAvailable: StateFlow<Boolean> = _available
    /** Last needs_seq seen from /api/events; collect it and call [refresh] when it changes. */
    val needsSeq: StateFlow<Long> = _needsSeq
    /** Taps decided but not yet answered by mc-pi (show "sending / retry"). */
    val pending: StateFlow<List<PendingTap>> = _pending

    @Volatile private var inited = false
    @Volatile private var client: NeedsClient? = null

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("mc", Context.MODE_PRIVATE)

    fun client(c: Context): NeedsClient {
        client?.let { return it }
        synchronized(this) {
            client?.let { return it }
            val app = c.applicationContext
            val store = PendingStore({ sp(app).getString("needs_pending", null) }, { sp(app).edit().putString("needs_pending", it).apply() })
            val transport = object : NeedsTransport {
                override fun send(method: String, path: String, bodyText: String?): RawReply = Api.raw(app, method, path, bodyText).also {
                    if (path == "/api/needs" && it.status == 200) sp(app).edit().putString("needs_last", it.json.toString()).apply()
                }
            }
            return NeedsClient(transport, store).also { client = it; init(app, it) }
        }
    }

    private fun init(app: Context, cl: NeedsClient) {
        if (inited) return
        inited = true
        _available.value = sp(app).getBoolean("needs_available", false)
        _pending.value = cl.pending.all()
    }

    private fun setAvailable(c: Context, v: Boolean) {
        _available.value = v
        sp(c).edit().putBoolean("needs_available", v).apply()
    }

    /** What waited at the last successful read, kept on the phone: shown (without buttons) until a fresh answer arrives. */
    fun lastKnown(c: Context): NeedsSnapshot? =
        sp(c).getString("needs_last", null)?.let { raw -> runCatching { NeedsParse.snapshot(JSONObject(raw)) }.getOrNull() }

    /** At log out: nothing of this account stays. */
    fun forget(c: Context) { sp(c).edit().remove("needs_last").apply(); _snapshot.value = null }

    /** Called by EventService with the needs_seq of every /api/events reply. */
    fun onNeedsSeq(n: Long) { if (n >= 0 && _needsSeq.value != n) _needsSeq.value = n }

    /** GET /api/health: Needs is available only when caps has "needs". An unreachable Pi keeps the last known answer. */
    fun probeCapsBlocking(c: Context) {
        client(c)
        try {
            val r = Api.raw(c, "GET", "/api/health")
            if (r.status == 401) return
            setAvailable(c, r.status in 200..299 && NeedsParse.needsAvailable(r.json))
        } catch (e: ApiError) { /* offline: keep */ }
    }

    suspend fun probeCaps(c: Context) = withContext(Dispatchers.IO) { probeCapsBlocking(c) }

    fun refreshBlocking(c: Context): NeedsResult<NeedsSnapshot> {
        val cl = client(c)
        val r = cl.fetchNeeds()
        when (r) {
            is NeedsResult.Ok -> { _snapshot.value = r.value; if (!_available.value) setAvailable(c, true) }
            is NeedsResult.Error -> if (r.code == "not_configured") setAvailable(c, false)
            else -> {}
        }
        return r
    }

    suspend fun refresh(c: Context) = withContext(Dispatchers.IO) { refreshBlocking(c) }

    suspend fun refreshRules(c: Context): NeedsResult<RulesSnapshot> = withContext(Dispatchers.IO) {
        client(c).listRules().also { if (it is NeedsResult.Ok) _rules.value = it.value }
    }

    /** Allow once / Deny (+text) / Always (always = true, decision "allow"). No fingerprint (tier 0). */
    suspend fun answerApproval(act: FragmentActivity, need: ApprovalNeed, decision: String, always: Boolean = false, text: String = ""): NeedsResult<AnswerOk> =
        mapOk(run(act, client(act).prepareApproval(need, decision, always, text)), need.approvalId)

    suspend fun answerQuestion(act: FragmentActivity, need: QuestionNeed, answers: Map<String, List<String>>, other: Map<String, String> = emptyMap(), skip: Boolean = false): NeedsResult<AnswerOk> =
        mapOk(run(act, client(act).prepareQuestion(need, answers, other, skip)), need.approvalId)

    /** Dismiss a failed-job / notes card, then re-read the list (also when the card changed meanwhile). */
    suspend fun dismiss(c: Context, n: UnknownNeed): NeedsResult<JSONObject> = withContext(Dispatchers.IO) {
        client(c).dismiss(n.id, n.dismissKey).also { if (it is NeedsResult.Ok || it is NeedsResult.Invalid) refreshBlocking(c) }
    }

    /** Remove an always-allow rule (tier 0, no fingerprint). */
    suspend fun removeRule(act: FragmentActivity, rid: String): NeedsResult<JSONObject> {
        val r = run(act, NeedsResult.Ok(client(act).prepareRemoveRule(rid)))
        if (r is NeedsResult.Ok) refreshRules(act.applicationContext)
        return r
    }

    /** Always-allow for a Claude Desktop app gate (tier 0). Returns mc-pi's {ok, key, rule}. */
    suspend fun gateAlways(act: FragmentActivity, gid: String): NeedsResult<JSONObject> = run(act, NeedsResult.Ok(client(act).prepareGateAlways(gid)))

    /** Repeats taps that were not answered (offline, restart). Call at app start and when the network is back. */
    fun retryPendingBlocking(c: Context) {
        val cl = client(c)
        if (cl.pending.all().isEmpty()) return
        val done = cl.retryPending()
        _pending.value = cl.pending.all()
        val no = done.filter { it.second.refused }.associate { it.first.needId to it.second }
        if (no.isNotEmpty()) _refused.update { it + no }
        if (done.any { it.second is NeedsResult.Ok || it.second is NeedsResult.AlreadyDecided }) {
            done.forEach { (t, r) -> if (r is NeedsResult.Ok || r is NeedsResult.AlreadyDecided) cancelNotification(c, t.needId) }
            refreshBlocking(c)
        }
    }

    suspend fun retryPending(c: Context) = withContext(Dispatchers.IO) { retryPendingBlocking(c) }

    private fun mapOk(r: NeedsResult<JSONObject>, id: String): NeedsResult<AnswerOk> =
        if (r is NeedsResult.Ok) NeedsResult.Ok(NeedsParse.answerOk(r.value)) else @Suppress("UNCHECKED_CAST") (r as NeedsResult<AnswerOk>)

    private fun cancelNotification(c: Context, needId: String) {
        if (needId.isNotBlank()) cz.filip.missioncontrol.push.Notifs.cancelGroup(c, "needs:$needId")
    }

    private suspend fun run(act: FragmentActivity, prep: NeedsResult<Prepared>): NeedsResult<JSONObject> {
        if (prep !is NeedsResult.Ok) @Suppress("UNCHECKED_CAST") return prep as NeedsResult<JSONObject>
        val p = prep.value
        val c = act.applicationContext
        val cl = client(c)
        var sig: String? = null
        if (p.needsSignature) {
            try {
                if (Signer.needsRegister(c)) withContext(Dispatchers.IO) { Signer.register(c) }
            } catch (e: Exception) { return NeedsResult.Cancelled("Could not register the fingerprint key: ${e.message}") }
            val (s, err) = suspendCancellableCoroutine<Pair<String?, String?>> { cont ->
                Signer.sign(act, p.title, p.signedText, p.tier) { s, e -> if (cont.isActive) cont.resume(s to e) }
            }
            if (s == null) return NeedsResult.Cancelled(err ?: "cancelled")
            sig = s
        }
        val tap = p.finish(sig)
        _pending.value = (_pending.value.filter { it.mutationId != tap.mutationId } + tap).takeIf { tap.persist } ?: _pending.value
        val r = withContext(Dispatchers.IO) { cl.send(tap) }
        _pending.value = cl.pending.all()
        if (r is NeedsResult.Fingerprint) {
            if (p.tier == "M") Signer.forgetWindowKey(c)
            if (r.detail.contains("key")) runCatching { withContext(Dispatchers.IO) { Signer.register(c) } }
        }
        if (r is NeedsResult.Ok || r is NeedsResult.AlreadyDecided) {
            cancelNotification(c, tap.needId)
            withContext(Dispatchers.IO) { refreshBlocking(c) }
        }
        return r
    }
}
