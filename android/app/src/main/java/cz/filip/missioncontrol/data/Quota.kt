package cz.filip.missioncontrol.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.abs

/**
 * Parsing + formatting of the usage/quota dashboard: daemon GET /api/usage (mc-desk
 * internal/usage Dashboard) relayed by mc-pi as GET /api/desk/usage, with daemon
 * GET /api/usage/history?days=30 folded in by the Pi under "history" (one phone call).
 * The Pi's own GET /api/usage is the older usage guard, a different shape.
 *
 * Contract (daemon truth; parsing stays defensive: unknown provider / window / kind /
 * confidence labels pass through raw, missing or null numbers stay null and render as
 * "unknown", never as a made-up 0, unknown cost never $0.00):
 *   {generated_at, known, stale, disabled?, ledger_known, ledger_label?,
 *    windows:[{provider,name,label,used_pct,reset_at,expired,stale,source,
 *      forecast:{known,reason?,burn_pct_per_hour?,eta_100_at?,projected_pct_at_reset?,
 *                confidence,points,span_hours?}}],
 *    providers:[{engine,quota_known,quota_label,source?}],
 *    aggregates:{today|last_7d|last_30d:[{engine,model,events,input_tokens,output_tokens,
 *      cache_read,cache_creation,total_tokens,turns,tool_calls,cost_usd|null,cost_known,cost_label}]},
 *    bots:{known,label?,daily_cap (0 = unlimited),usage_today_by_agent,queued,running,sessions,
 *          kill_switch,generated_at?},
 *    alerts:[{id,kind,provider?,window?,agent?,threshold,used_pct,message,since,new}],
 *    cost_source, cost_as_of, retention_days,
 *    history:{generated_at,days,ledger_known,ledger_label?,
 *      totals:[{date,events,input_tokens,output_tokens,total_tokens,turns,tool_calls}],
 *      series:[{date, ...aggregate row}]}}
 * Timestamps may be ISO-8601 strings or epoch seconds/millis; both parse. Pure Kotlin + org.json,
 * unit tested without a phone. EN/CS strings live here too (the app has no string-resource i18n yet;
 * the screen picks by device language, Czech -> CS, everything else -> EN). Daemon labels
 * (quota_label, cost_label, ledger_label, forecast reason, alert message) are English and pass
 * through raw: they are the daemon's truth labels, not app strings.
 */

class QuotaForecast(
    val known: Boolean?, val reason: String, val burnPctPerHour: Double?, val eta100At: Long?,
    val projectedPctAtReset: Double?, val confidence: String, val points: Long?, val spanHours: Double?,
)

class QuotaWindow(
    val provider: String, val name: String, val label: String, val usedPct: Double?, val resetAt: Long?,
    val expired: Boolean, val stale: Boolean, val source: String, val forecast: QuotaForecast?,
)

class QuotaProvider(val engine: String, val quotaKnown: Boolean?, val quotaLabel: String, val source: String)

/** One engine+model aggregate row for one period. A null period on QuotaEngine = no row that period. */
class QuotaPeriod(
    val events: Long?, val inputTokens: Long?, val outputTokens: Long?,
    val cacheRead: Long?, val cacheCreation: Long?, val totalTokens: Long?,
    val turns: Long?, val toolCalls: Long?,
    val costUsd: Double?, val costKnown: Boolean, val costLabel: String,
)

/** Engine+model with its today / last_7d / last_30d rows, grouped from the aggregates lists. */
class QuotaEngine(val engine: String, val model: String, val today: QuotaPeriod?, val d7: QuotaPeriod?, val d30: QuotaPeriod?) {
    fun period(i: Int): QuotaPeriod? = when (i) { 0 -> today; 1 -> d7; else -> d30 }
}

class QuotaAgentUse(val agent: String, val used: Long?)

class QuotaBots(
    val known: Boolean?, val label: String, val dailyCap: Long?, val byAgent: List<QuotaAgentUse>,
    val queued: Long?, val running: Long?, val sessions: Long?, val killSwitch: Boolean?,
)

class QuotaAlert(
    val id: String, val kind: String, val provider: String, val window: String, val agent: String,
    val threshold: Double?, val usedPct: Double?, val message: String, val since: Long?, val isNew: Boolean,
)

/** One history day (daemon totals, zero-filled). known=false: ledger unknown, draw a baseline tick. */
class QuotaDay(
    val day: String, val inputTokens: Long, val outputTokens: Long, val totalTokens: Long?,
    val turns: Long, val known: Boolean,
) {
    val total: Long get() = inputTokens + outputTokens
}

class QuotaView(
    val generatedAt: Long?,
    /** Claude provider windows known / stale, straight from the daemon; null = not reported. */
    val known: Boolean?, val stale: Boolean?, val disabled: Boolean,
    val ledgerKnown: Boolean?, val ledgerLabel: String,
    val windows: List<QuotaWindow>, val providers: List<QuotaProvider>, val engines: List<QuotaEngine>,
    val bots: QuotaBots?, val alerts: List<QuotaAlert>, val history: List<QuotaDay>,
    val historyDays: Long?, val historyLedgerKnown: Boolean?, val historyLedgerLabel: String,
    val costSource: String, val costAsOf: String, val retentionDays: Long?,
    /** Which contract sections the daemon actually sent; absent = old daemon, shown as "not reported yet". */
    val windowsPresent: Boolean, val providersPresent: Boolean, val aggregatesPresent: Boolean,
    val botsPresent: Boolean, val historyPresent: Boolean,
) {
    val anySection: Boolean get() =
        windowsPresent || providersPresent || aggregatesPresent || botsPresent || historyPresent
}

private fun JSONObject.dblOrNull(k: String): Double? {
    if (!has(k) || isNull(k)) return null
    val v = opt(k)
    val d = when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        else -> null
    }
    return d?.takeIf { it.isFinite() }
}

private fun JSONObject.longOrNull(k: String): Long? {
    if (!has(k) || isNull(k)) return null
    return when (val v = opt(k)) {
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong()
        else -> null
    }
}

private fun JSONObject.boolOrNull(k: String): Boolean? = if (has(k) && !isNull(k) && opt(k) is Boolean) optBoolean(k) else null

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** ISO-8601 string, epoch seconds, epoch millis, or a numeric string -> epoch seconds; anything else null. */
fun quotaEpoch(v: Any?): Long? = when (v) {
    is Number -> {
        val d = v.toDouble()
        when {
            !d.isFinite() || d <= 0 -> null
            d > 1e12 -> (d / 1000).toLong()          // millis
            else -> d.toLong()                        // seconds
        }
    }
    is String -> {
        val s = v.trim()
        when {
            s.isEmpty() -> null
            s.toDoubleOrNull() != null -> quotaEpoch(s.toDouble())
            else -> runCatching { Instant.parse(s).epochSecond }
                .recoverCatching { OffsetDateTime.parse(s).toEpochSecond() }
                .getOrNull()?.takeIf { it > 0 }
        }
    }
    else -> null
}

object QuotaLogic {
    /** Alert bands from the spec: 70 / 85 / 95 %. Unknown stays unknown (no colour claim). */
    enum class Band { Good, Warn, Bad, Critical, Unknown }

    fun band(pct: Double?): Band = when {
        pct == null -> Band.Unknown
        pct >= 95.0 -> Band.Critical
        pct >= 85.0 -> Band.Bad
        pct >= 70.0 -> Band.Warn
        else -> Band.Good
    }

    fun parse(j: JSONObject): QuotaView {
        val windows = j.optJSONArray("windows").objs().map { w ->
            val f = w.optJSONObject("forecast")
            QuotaWindow(
                provider = w.optString("provider").trim(), name = w.optString("name").trim(),
                label = w.optString("label").trim(),
                usedPct = w.dblOrNull("used_pct"), resetAt = quotaEpoch(if (w.has("reset_at")) w.opt("reset_at") else null),
                expired = w.boolOrNull("expired") ?: false, stale = w.boolOrNull("stale") ?: false,
                source = w.optString("source").trim(),
                forecast = f?.let {
                    QuotaForecast(it.boolOrNull("known"), it.optString("reason").trim(),
                        it.dblOrNull("burn_pct_per_hour"),
                        quotaEpoch(if (it.has("eta_100_at")) it.opt("eta_100_at") else null),
                        it.dblOrNull("projected_pct_at_reset"), it.optString("confidence").trim(),
                        it.longOrNull("points"), it.dblOrNull("span_hours"))
                },
            )
        }
        val providers = j.optJSONArray("providers").objs().map { p ->
            QuotaProvider(p.optString("engine").trim(), p.boolOrNull("quota_known"),
                p.optString("quota_label").trim(), p.optString("source").trim())
        }
        fun period(o: JSONObject): QuotaPeriod {
            val inp = o.longOrNull("input_tokens"); val out = o.longOrNull("output_tokens")
            val cr = o.longOrNull("cache_read"); val cc = o.longOrNull("cache_creation")
            val total = o.longOrNull("total_tokens")
                ?: if (inp != null && out != null) inp + out + (cr ?: 0) + (cc ?: 0) else null
            val cost = o.dblOrNull("cost_usd")
            return QuotaPeriod(o.longOrNull("events"), inp, out, cr, cc, total,
                o.longOrNull("turns"), o.longOrNull("tool_calls"), cost,
                (o.boolOrNull("cost_known") ?: (cost != null)) && cost != null,
                o.optString("cost_label").trim())
        }
        // aggregates: three period lists of engine+model rows; group into one row per engine+model.
        val agg = j.optJSONObject("aggregates")
        val grouped = LinkedHashMap<String, Array<QuotaPeriod?>>()
        val names = LinkedHashMap<String, Pair<String, String>>()
        listOf("today", "last_7d", "last_30d").forEachIndexed { i, key ->
            for (r in agg?.optJSONArray(key).objs()) {
                val engine = r.optString("engine").trim(); val model = r.optString("model").trim()
                val k = engine + "\u0000" + model
                names.getOrPut(k) { engine to model }
                grouped.getOrPut(k) { arrayOfNulls(3) }[i] = period(r)
            }
        }
        val engines = grouped.entries.map { (k, p) ->
            val (engine, model) = names[k] ?: ("" to "")
            QuotaEngine(engine, model, p[0], p[1], p[2])
        }
        val botsObj = j.optJSONObject("bots")
        val bots = botsObj?.let { b ->
            QuotaBots(b.boolOrNull("known"), b.optString("label").trim(), b.longOrNull("daily_cap"),
                parseAgentUse(b), b.longOrNull("queued"), b.longOrNull("running"),
                b.longOrNull("sessions"), b.boolOrNull("kill_switch"))
        }
        val alerts = j.optJSONArray("alerts").objs().map { a ->
            QuotaAlert(a.optString("id").trim(), a.optString("kind").trim(),
                a.optString("provider").trim(), a.optString("window").trim(), a.optString("agent").trim(),
                a.dblOrNull("threshold"), a.dblOrNull("used_pct"), a.optString("message").trim(),
                quotaEpoch(if (a.has("since")) a.opt("since") else null), a.boolOrNull("new") ?: false)
        }
        // Folded history: totals is the chart (zero-filled days); series only as a fallback
        // if a daemon/Pi ever sends series without totals. Ledger unknown => days not known,
        // however zero-filled they look.
        val hist = j.optJSONObject("history")
        val histLedgerKnown = hist?.boolOrNull("ledger_known")
        val totals = hist?.optJSONArray("totals").objs()
        val history = if (totals.isNotEmpty()) {
            totals.mapNotNull { t ->
                val day = t.optString("date").trim()
                if (day.isEmpty()) null else {
                    val inp = t.longOrNull("input_tokens"); val out = t.longOrNull("output_tokens")
                    QuotaDay(day, inp ?: 0, out ?: 0, t.longOrNull("total_tokens"),
                        t.longOrNull("turns") ?: 0,
                        histLedgerKnown != false && inp != null && out != null)
                }
            }.sortedBy { it.day }
        } else {
            val byDay = LinkedHashMap<String, LongArray>()   // day -> [input, output, turns, knownFlag]
            for (r in hist?.optJSONArray("series").objs()) {
                val day = r.optString("date").trim()
                if (day.isEmpty()) continue
                val acc = byDay.getOrPut(day) { LongArray(4) }
                val inp = r.longOrNull("input_tokens"); val out = r.longOrNull("output_tokens")
                if (inp != null) { acc[0] += inp; acc[3] = 1 }
                if (out != null) { acc[1] += out; acc[3] = 1 }
                r.longOrNull("turns")?.let { acc[2] += it }
            }
            byDay.entries.sortedBy { it.key }.map { (day, a) ->
                QuotaDay(day, a[0], a[1], null, a[2], histLedgerKnown != false && a[3] == 1L)
            }
        }
        return QuotaView(
            generatedAt = quotaEpoch(if (j.has("generated_at")) j.opt("generated_at") else null),
            known = j.boolOrNull("known"), stale = j.boolOrNull("stale"),
            disabled = j.boolOrNull("disabled") ?: false,
            ledgerKnown = j.boolOrNull("ledger_known"), ledgerLabel = j.optString("ledger_label").trim(),
            windows = windows, providers = providers, engines = engines, bots = bots,
            alerts = alerts, history = history,
            historyDays = hist?.longOrNull("days"), historyLedgerKnown = histLedgerKnown,
            historyLedgerLabel = hist?.optString("ledger_label")?.trim() ?: "",
            costSource = j.optString("cost_source").trim(), costAsOf = j.optString("cost_as_of").trim(),
            retentionDays = j.longOrNull("retention_days"),
            windowsPresent = j.has("windows") && !j.isNull("windows"),
            providersPresent = j.has("providers") && !j.isNull("providers"),
            aggregatesPresent = agg != null,
            botsPresent = botsObj != null,
            historyPresent = hist != null &&
                ((hist.has("totals") && !hist.isNull("totals")) || (hist.has("series") && !hist.isNull("series"))),
        )
    }

    /** usage_today_by_agent is a map {agent: count} on the daemon; a list shape parses too, junk is dropped. */
    private fun parseAgentUse(bots: JSONObject): List<QuotaAgentUse> {
        if (!bots.has("usage_today_by_agent") || bots.isNull("usage_today_by_agent")) return emptyList()
        val v = bots.opt("usage_today_by_agent")
        val out = mutableListOf<QuotaAgentUse>()
        when (v) {
            is JSONObject -> for (k in v.keys()) {
                val n = when (val x = v.opt(k)) {
                    is Number -> x.toLong()
                    is JSONObject -> x.longOrNull("used") ?: x.longOrNull("count") ?: x.longOrNull("usage") ?: x.longOrNull("today")
                    else -> null
                }
                if (k.isNotBlank()) out.add(QuotaAgentUse(k.trim(), n))
            }
            is JSONArray -> for (o in v.objs()) {
                val name = o.optString("agent").ifBlank { o.optString("name") }.trim()
                if (name.isNotEmpty()) out.add(QuotaAgentUse(name,
                    o.longOrNull("used") ?: o.longOrNull("count") ?: o.longOrNull("usage") ?: o.longOrNull("today")))
            }
        }
        return out.sortedByDescending { it.used ?: -1L }
    }

    // ------------------------------------------------------------ labels (known mapped, unknown raw)

    fun providerLabel(raw: String, s: QuotaStrings): String = when (raw.lowercase()) {
        "" -> s.unknownProvider
        "claude", "anthropic" -> "Claude"
        "codex", "openai" -> "Codex"
        "gemini", "google" -> "Gemini"
        "local", "qwen", "ollama" -> s.local
        "perplexity" -> "Perplexity"
        else -> raw
    }

    fun windowLabel(raw: String, s: QuotaStrings): String = when (raw.lowercase().replace('-', '_').replace(' ', '_')) {
        "" -> s.unknownWindow
        "5h", "five_hour", "5_hour", "5_hours", "hourly_5" -> s.win5h
        "weekly", "week", "7d", "seven_day", "7_day", "7_days" -> s.winWeekly
        "seven_day_fable" -> s.winWeeklyFable
        "daily", "day", "24h", "1d" -> s.winDaily
        "monthly", "month", "30d", "30_day" -> s.winMonthly
        "hourly", "1h", "hour" -> s.winHourly
        else -> raw
    }

    /** Daemon label ("Claude 5-hour") wins; blank label falls back to provider + window name. */
    fun windowTitle(w: QuotaWindow, s: QuotaStrings): String =
        w.label.ifBlank { "${providerLabel(w.provider, s)} · ${windowLabel(w.name, s)}" }

    fun confidenceLabel(raw: String, s: QuotaStrings): String = when (raw.lowercase()) {
        "", "unknown" -> s.confidenceUnknown
        "low" -> s.confidenceLow
        "medium", "med", "moderate" -> s.confidenceMedium
        "high" -> s.confidenceHigh
        else -> raw
    }

    /** Alert severity rank for sorting/colour, from the crossed threshold: 95 > 85 > 70 > other. */
    fun alertRank(threshold: Double?): Int = when {
        threshold == null -> 0
        threshold >= 95.0 -> 4
        threshold >= 85.0 -> 3
        threshold >= 70.0 -> 2
        else -> 1
    }

    // ------------------------------------------------------------ formatting

    private fun dec(v: Double, places: Int, s: QuotaStrings): String {
        val t = "%.${places}f".format(java.util.Locale.ROOT, v)
        return if (s.cs) t.replace('.', ',') else t
    }

    /** "72%", "72.5%", unknown -> the unknown label (never "0%"). */
    fun pctText(pct: Double?, s: QuotaStrings): String = when {
        pct == null -> s.unknown
        abs(pct - pct.toLong()) < 0.05 -> "${pct.toLong()}%"
        else -> "${dec(pct, 1, s)}%"
    }

    /** Compact token count: 950, 12.3k, 1.2M (CS: decimal comma, "tis."/"mil."). Null -> unknown. */
    fun tokensText(n: Long?, s: QuotaStrings): String = when {
        n == null -> s.unknown
        n < 1000 -> "$n"
        n < 1_000_000 -> trimDec(n / 1000.0, s) + if (s.cs) " tis." else "k"
        else -> trimDec(n / 1_000_000.0, s) + if (s.cs) " mil." else "M"
    }

    private fun trimDec(v: Double, s: QuotaStrings): String {
        val t = dec(v, 1, s)
        return t.removeSuffix(".0").removeSuffix(",0")
    }

    /** Cost only when the daemon says it knows it; unknown cost is labelled, never $0.00. */
    fun costText(p: QuotaPeriod?, s: QuotaStrings): String = when {
        p == null || !p.costKnown || p.costUsd == null -> s.costUnknown
        p.costUsd > 0 && p.costUsd < 0.01 -> "<$0.01"
        else -> "$" + dec(p.costUsd, 2, s)
    }

    /** "in 2 h 05 min" style countdown to an epoch-second time; past -> "now", null -> unknown. */
    fun untilText(epochS: Long?, nowS: Long, s: QuotaStrings): String {
        if (epochS == null) return s.unknown
        val d = epochS - nowS
        return when {
            d <= 0 -> s.now
            d < 3600 -> s.inMin(maxOf(1, d / 60))
            d < 86400 -> s.inHM(d / 3600, (d % 3600) / 60)
            else -> s.inDH(d / 86400, (d % 86400) / 3600)
        }
    }

    /** Burn rate "+2.5%/h"; null/negative -> unknown (a negative burn is not a forecast). */
    fun burnText(burn: Double?, s: QuotaStrings): String =
        if (burn == null || burn < 0) s.unknown else "+${dec(burn, 1, s)}%/${s.hourShort}"

    /** "6 points over 5.5 h" forecast basis; either part missing is simply left out. */
    fun forecastBasis(f: QuotaForecast, s: QuotaStrings): String = listOfNotNull(
        f.points?.let { s.points(it) },
        f.spanHours?.let { "${dec(it, 1, s)} ${s.hourShort}" },
    ).joinToString(" · ")
}

/** Every user-visible string of the quota screen, EN + CS. [cs] also switches decimal separators. */
class QuotaStrings(val cs: Boolean) {
    val title = if (cs) "Kvóta" else "Quota"
    val refresh = if (cs) "Obnovit" else "Refresh"
    val refreshing = if (cs) "Obnovuji…" else "Refreshing…"
    val unknown = if (cs) "neznámé" else "unknown"
    val unknownProvider = if (cs) "Neznámý poskytovatel" else "Unknown provider"
    val unknownWindow = if (cs) "neznámé okno" else "unknown window"
    val local = if (cs) "Lokální" else "Local"
    val now = if (cs) "teď" else "now"
    val hourShort = if (cs) "hod" else "h"
    fun inMin(m: Long) = if (cs) "za $m min" else "in $m min"
    fun inHM(h: Long, m: Long) = if (cs) "za $h h ${"%02d".format(java.util.Locale.ROOT, m)} min" else "in $h h ${"%02d".format(java.util.Locale.ROOT, m)} min"
    fun inDH(d: Long, h: Long) = if (cs) "za $d d $h h" else "in $d d $h h"
    fun points(n: Long) = if (cs) "$n bodů" else "$n points"
    val win5h = if (cs) "5hodinové" else "5-hour"
    val winWeekly = if (cs) "týdenní" else "weekly"
    val winWeeklyFable = if (cs) "týdenní (Fable)" else "weekly (Fable)"
    val winDaily = if (cs) "denní" else "daily"
    val winMonthly = if (cs) "měsíční" else "monthly"
    val winHourly = if (cs) "hodinové" else "hourly"
    val confidenceUnknown = if (cs) "spolehlivost neznámá" else "confidence unknown"
    val confidenceLow = if (cs) "nízká spolehlivost" else "low confidence"
    val confidenceMedium = if (cs) "střední spolehlivost" else "medium confidence"
    val confidenceHigh = if (cs) "vysoká spolehlivost" else "high confidence"
    val costUnknown = if (cs) "cena neznámá" else "cost unknown"
    val stale = if (cs) "stará data" else "stale"
    val live = if (cs) "aktuální" else "up to date"
    val quotaUnknown = if (cs) "kvóta neznámá" else "quota unknown"
    val disabled = if (cs) "vypnuto" else "disabled"
    val expired = if (cs) "vypršelo" else "expired"
    val updated = if (cs) "Aktualizováno" else "Updated"
    val windows = if (cs) "Limity" else "Limits"
    val providers = if (cs) "Poskytovatelé" else "Providers"
    val alerts = if (cs) "Upozornění" else "Alerts"
    val engines = if (cs) "Motory a modely" else "Engines & models"
    val history = if (cs) "Tokeny za den" else "Tokens per day"
    val bots = if (cs) "Boti" else "Bots"
    val resets = if (cs) "Reset" else "Resets"
    val forecast = if (cs) "Odhad" else "Forecast"
    val burn = if (cs) "Tempo" else "Burn"
    val fullAt = if (cs) "Plné" else "Full"
    val atReset = if (cs) "Při resetu" else "At reset"
    val noForecast = if (cs) "Odhad zatím není (málo dat)." else "No forecast yet (not enough data)."
    val estimateNote = if (cs) "Odhad, ne přesné číslo." else "An estimate, not an exact figure."
    val today = if (cs) "Dnes" else "Today"
    val d7 = if (cs) "7 dní" else "7 days"
    val d30 = if (cs) "30 dní" else "30 days"
    val input = if (cs) "vstup" else "in"
    val output = if (cs) "výstup" else "out"
    val total = if (cs) "celkem" else "total"
    val cache = if (cs) "cache" else "cache"
    val turns = if (cs) "tahy" else "turns"
    val toolCalls = if (cs) "nástroje" else "tools"
    val noPeriodUsage = if (cs) "V tomto období žádná spotřeba." else "No usage in this period."
    val dailyCap = if (cs) "Denní limit" else "Daily cap"
    val capUnknown = if (cs) "denní limit neznámý" else "daily cap unknown"
    val unlimited = if (cs) "bez limitu" else "unlimited"
    val queued = if (cs) "ve frontě" else "queued"
    val running = if (cs) "běží" else "running"
    val sessions = if (cs) "relace" else "sessions"
    val killSwitch = if (cs) "kill switch zapnutý" else "kill switch on"
    val newAlert = if (cs) "nové" else "new"
    val notReported = if (cs) "Daemon tohle zatím nehlásí." else "The daemon does not report this yet."
    val emptyWindows = if (cs) "Žádná limitní okna nejsou nahlášená." else "No limit windows reported."
    val emptyEngines = if (cs) "Žádná spotřeba motorů není nahlášená." else "No engine usage reported."
    val emptyHistory = if (cs) "Žádná historie zatím není." else "No history yet."
    val noDataTitle = if (cs) "Kvóta zatím není dostupná." else "Quota is not available yet."
    val noDataBody = if (cs) "Daemon zatím nevrací data o kvótě (starší verze, nebo PC spí). Zkus obnovit."
        else "The daemon is not returning quota data yet (older version, or the PC is asleep). Try refreshing."
    val loadFailed = if (cs) "Nepodařilo se načíst kvótu." else "Could not load quota."
    val retry = if (cs) "Zkusit znovu" else "Retry"
    val chartDesc = if (cs) "Sloupcový graf tokenů za den, vstup a výstup" else "Bar chart of tokens per day, input and output"

    companion object {
        fun forLanguage(lang: String?): QuotaStrings = QuotaStrings(lang?.lowercase()?.startsWith("cs") == true)
    }
}
