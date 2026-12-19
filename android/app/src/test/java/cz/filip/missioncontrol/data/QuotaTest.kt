package cz.filip.missioncontrol.data

import cz.filip.missioncontrol.data.QuotaLogic.Band
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaTest {
    private val en = QuotaStrings(false)
    private val cs = QuotaStrings(true)

    // The daemon's real shape (mc-desk internal/usage Dashboard + History folded in by the Pi).
    private val sample = """
    {"generated_at": "2026-12-18T19:00:00Z", "known": true, "stale": false, "ledger_known": true,
     "windows": [
       {"provider": "claude", "name": "five_hour", "label": "Claude 5-hour", "used_pct": 72.5,
        "reset_at": "2026-12-18T21:30:00Z", "expired": false, "stale": false,
        "source": "usage-claude.json (hub)",
        "forecast": {"known": true, "burn_pct_per_hour": 4.2, "eta_100_at": "2026-12-19T01:00:00Z",
                     "projected_pct_at_reset": 83.0, "confidence": "medium", "points": 6, "span_hours": 5.5}},
       {"provider": "claude", "name": "seven_day", "label": "Claude weekly", "used_pct": 41,
        "reset_at": "2026-12-21T00:00:00Z", "expired": false, "stale": true, "source": "usage-claude.json (hub)",
        "forecast": {"known": false, "reason": "need at least 2 window snapshots",
                     "confidence": "unknown", "points": 1}},
       {"provider": "mystery-ai", "name": "fortnight", "used_pct": null, "reset_at": 1766100000000,
        "expired": true}],
     "providers": [
       {"engine": "claude", "quota_known": true, "quota_label": "provider windows",
        "source": "usage-claude.json (hub)"},
       {"engine": "codex", "quota_known": false,
        "quota_label": "unknown — ledger only, no provider quota source"},
       {"engine": "local", "quota_known": false, "quota_label": "unknown — local model, no quota"}],
     "aggregates": {
       "today": [
         {"engine": "claude", "model": "claude-opus-4-8", "events": 12, "input_tokens": 120000,
          "output_tokens": 30000, "cache_read": 500000, "cache_creation": 20000, "total_tokens": 670000,
          "turns": 12, "tool_calls": 40, "cost_usd": null, "cost_known": false,
          "cost_label": "unknown — model not in price table"},
         {"engine": "local", "model": "qwen36", "events": 3, "input_tokens": 5000, "output_tokens": 9000,
          "cache_read": 0, "cache_creation": 0, "total_tokens": 14000, "turns": 3, "tool_calls": 1,
          "cost_usd": 0.0, "cost_known": true, "cost_label": "local — no per-token cost"}],
       "last_7d": [
         {"engine": "claude", "model": "claude-opus-4-8", "events": 80, "input_tokens": 900000,
          "output_tokens": 200000, "cache_read": 3000000, "cache_creation": 100000,
          "total_tokens": 4200000, "turns": 80, "tool_calls": 300, "cost_usd": 12.5, "cost_known": true,
          "cost_label": "estimate, 2026-12-18 list prices"},
         {"engine": "gemini", "model": "gemini-x", "events": 2, "input_tokens": 100, "output_tokens": 50,
          "cache_read": 0, "cache_creation": 0, "total_tokens": 150, "turns": 2, "tool_calls": 0,
          "cost_usd": null, "cost_known": false, "cost_label": "unknown — no price table for gemini"}],
       "last_30d": []},
     "bots": {"known": true, "daily_cap": 100, "usage_today_by_agent": {"claude": 12, "qwen": 40},
              "queued": 2, "running": 1, "sessions": 3, "kill_switch": false},
     "alerts": [
       {"id": "window:claude:five_hour", "kind": "window", "provider": "claude", "window": "five_hour",
        "threshold": 70, "used_pct": 72.5, "message": "Claude 5-hour window at 72%",
        "since": "2026-12-18T18:00:00Z", "new": true},
       {"id": "bots_daily_cap:qwen", "kind": "bots_daily_cap", "agent": "qwen", "threshold": 85,
        "used_pct": 90.0, "message": "bots daily cap for qwen at 90/100",
        "since": "2026-12-18T18:30:00Z", "new": false}],
     "cost_source": "Anthropic API list prices (USD/MTok), estimate only",
     "cost_as_of": "2026-12-18", "retention_days": 180,
     "history": {"generated_at": "2026-12-18T19:00:00Z", "days": 30, "ledger_known": true,
       "totals": [
         {"date": "2026-12-17", "events": 5, "input_tokens": 1000, "output_tokens": 500,
          "total_tokens": 2000, "turns": 5, "tool_calls": 9},
         {"date": "2026-12-18", "events": 0, "input_tokens": 0, "output_tokens": 0,
          "total_tokens": 0, "turns": 0, "tool_calls": 0}],
       "series": [{"date": "2026-12-17", "engine": "claude", "model": "claude-opus-4-8",
                   "input_tokens": 1000, "output_tokens": 500, "total_tokens": 2000, "turns": 5}]}}
    """

    @Test fun parsesDaemonContract() {
        val v = QuotaLogic.parse(JSONObject(sample))
        assertTrue(v.anySection && v.windowsPresent && v.providersPresent && v.aggregatesPresent &&
            v.botsPresent && v.historyPresent)
        assertEquals(true, v.known); assertEquals(false, v.stale); assertFalse(v.disabled)
        assertEquals(true, v.ledgerKnown)
        assertEquals(3, v.windows.size)
        assertEquals("five_hour", v.windows[0].name)
        assertEquals("Claude 5-hour", v.windows[0].label)
        assertEquals(72.5, v.windows[0].usedPct!!, 0.0)
        assertFalse(v.windows[0].expired); assertFalse(v.windows[0].stale)
        assertEquals(true, v.windows[0].forecast!!.known)
        assertEquals(4.2, v.windows[0].forecast!!.burnPctPerHour!!, 0.0)
        assertEquals(6L, v.windows[0].forecast!!.points)
        assertEquals(5.5, v.windows[0].forecast!!.spanHours!!, 0.0)
        assertEquals(false, v.windows[1].forecast!!.known)    // unknown forecast stays labelled
        assertEquals("need at least 2 window snapshots", v.windows[1].forecast!!.reason)
        assertNull(v.windows[1].forecast!!.burnPctPerHour)     // omitted by daemon, never invented
        assertNull(v.windows[2].usedPct)                       // null is unknown, not 0
        assertTrue(v.windows[2].expired)
        assertEquals(1766100000L, v.windows[2].resetAt)        // epoch millis normalised to seconds
        assertEquals(listOf("claude", "codex", "local"), v.providers.map { it.engine })
        assertEquals(false, v.providers[1].quotaKnown)         // codex quota unknown, labelled
        // aggregates grouped per engine+model across the three period lists
        assertEquals(listOf("claude", "local", "gemini"), v.engines.map { it.engine })
        val claude = v.engines[0]
        assertEquals(670000L, claude.today!!.totalTokens)
        assertEquals(500000L, claude.today!!.cacheRead)
        assertFalse(claude.today!!.costKnown)
        assertNull(claude.today!!.costUsd)
        assertEquals(12.5, claude.d7!!.costUsd!!, 0.0)
        assertNull(claude.d30)                                 // no row that period stays absent
        assertNull(v.engines[1].d7)                            // local only reported today
        assertNull(v.engines[2].today)                         // gemini only in last_7d
        assertEquals(true, v.bots!!.known)
        assertEquals(100L, v.bots!!.dailyCap)
        assertEquals(listOf("qwen", "claude"), v.bots!!.byAgent.map { it.agent })   // busiest first
        assertEquals(2L, v.bots!!.queued); assertEquals(1L, v.bots!!.running)
        assertEquals(3L, v.bots!!.sessions); assertEquals(false, v.bots!!.killSwitch)
        assertEquals(2, v.alerts.size)
        assertEquals("window", v.alerts[0].kind)
        assertEquals(70.0, v.alerts[0].threshold!!, 0.0)
        assertTrue(v.alerts[0].isNew)
        assertEquals("qwen", v.alerts[1].agent)
        assertEquals("2026-12-18", v.costAsOf)
        assertEquals(180L, v.retentionDays)
        // history totals: zero-filled day is a known 0 when the ledger is known
        assertEquals(30L, v.historyDays)
        assertEquals(2, v.history.size)
        assertEquals(1000L, v.history[0].inputTokens)
        assertEquals(2000L, v.history[0].totalTokens)
        assertTrue(v.history[0].known)
        assertTrue(v.history[1].known)
        assertEquals(0L, v.history[1].total)
    }

    @Test fun disabledAndUnknownLedger() {
        val v = QuotaLogic.parse(JSONObject(
            """{"known": false, "stale": false, "disabled": true, "ledger_known": false,
                "ledger_label": "usage dashboard disabled (MC_DESK_USAGE_DISABLE=1)",
                "windows": [], "providers": null,
                "aggregates": {"today": [], "last_7d": [], "last_30d": []},
                "bots": {"known": false, "label": "bots mailbox not wired", "daily_cap": 0,
                         "usage_today_by_agent": {}, "queued": 0, "running": 0, "sessions": 0,
                         "kill_switch": true},
                "alerts": [],
                "history": {"days": 30, "ledger_known": false, "ledger_label": "ledger unavailable",
                            "totals": [{"date": "2026-12-18", "input_tokens": 0, "output_tokens": 0,
                                        "total_tokens": 0, "turns": 0}], "series": []}}"""))
        assertTrue(v.anySection)                               // sections present, just empty/disabled
        assertTrue(v.disabled)
        assertEquals(false, v.known)
        assertFalse(v.providersPresent)                        // daemon sends null when disabled
        assertEquals("bots mailbox not wired", v.bots!!.label)
        assertEquals(0L, v.bots!!.dailyCap)                    // 0 = unlimited, not unknown
        assertEquals(true, v.bots!!.killSwitch)
        assertFalse(v.history[0].known)                        // zero-filled but ledger unknown
        assertEquals("ledger unavailable", v.historyLedgerLabel)
    }

    @Test fun historySeriesFallback() {
        val v = QuotaLogic.parse(JSONObject(
            """{"history": {"days": 30, "ledger_known": true, "series": [
                 {"date": "2026-12-17", "engine": "claude", "input_tokens": 1000, "output_tokens": 500, "turns": 3},
                 {"date": "2026-12-17", "engine": "local", "input_tokens": 2000, "output_tokens": null, "turns": 4},
                 {"date": "2026-12-18", "engine": "claude", "input_tokens": null, "output_tokens": null, "turns": 1}]}}"""))
        assertTrue(v.historyPresent)
        assertEquals(2, v.history.size)                        // aggregated per day across engines
        assertEquals(3000L, v.history[0].inputTokens)
        assertEquals(500L, v.history[0].outputTokens)
        assertTrue(v.history[0].known)
        assertFalse(v.history[1].known)                        // a day with only nulls is not "known"
    }

    @Test fun oldDaemonAndJunkNeverThrow() {
        val guard = QuotaLogic.parse(JSONObject("""{"exists": true, "limits": {"five_hour_pct": 10}}"""))
        assertFalse(guard.anySection)                          // old usage-guard shape: no quota sections
        val empty = QuotaLogic.parse(JSONObject("{}"))
        assertTrue(empty.windows.isEmpty() && empty.engines.isEmpty() && empty.history.isEmpty())
        assertNull(empty.bots); assertNull(empty.known)
        val junk = QuotaLogic.parse(JSONObject(
            """{"windows": "x", "providers": [42], "aggregates": {"today": [42, {"engine": 5}], "last_7d": "x"},
                "bots": {"usage_today_by_agent": 7}, "alerts": [null],
                "history": {"totals": [{"date": ""}, {"input_tokens": "lots"}]}}"""))
        assertTrue(junk.windows.isEmpty() && junk.history.isEmpty())
        assertEquals(1, junk.engines.size)                     // non-object row dropped, odd row kept blank
        assertTrue(junk.bots!!.byAgent.isEmpty())
        assertNull(junk.bots!!.dailyCap)
    }

    @Test fun agentUseListShape() {
        val v = QuotaLogic.parse(JSONObject(
            """{"bots": {"known": true, "daily_cap": 50, "usage_today_by_agent": [
                {"agent": "gemini", "used": 3}, {"name": "codex", "count": 9}, {"agent": ""}]}}"""))
        assertEquals(listOf("codex", "gemini"), v.bots!!.byAgent.map { it.agent })
        assertNull(v.bots!!.queued)                            // missing counts are unknown
    }

    @Test fun epochShapes() {
        assertEquals(1766090000L, quotaEpoch(1766090000))
        assertEquals(1766090000L, quotaEpoch(1766090000000L))
        assertEquals(1766090000L, quotaEpoch("1766090000"))
        assertEquals(1766090000L, quotaEpoch("2025-12-18T20:33:20Z"))
        assertNull(quotaEpoch(null)); assertNull(quotaEpoch("")); assertNull(quotaEpoch("tomorrow"))
        assertNull(quotaEpoch(0)); assertNull(quotaEpoch(-5))
    }

    @Test fun bandsAtThresholds() {
        assertEquals(Band.Good, QuotaLogic.band(69.9))
        assertEquals(Band.Warn, QuotaLogic.band(70.0))
        assertEquals(Band.Bad, QuotaLogic.band(85.0))
        assertEquals(Band.Critical, QuotaLogic.band(95.0))
        assertEquals(Band.Unknown, QuotaLogic.band(null))
    }

    @Test fun labelsKnownAndUnknown() {
        assertEquals("Claude", QuotaLogic.providerLabel("claude", en))
        assertEquals("mystery-ai", QuotaLogic.providerLabel("mystery-ai", en))   // unknown passes through
        assertEquals(en.unknownProvider, QuotaLogic.providerLabel("", en))
        assertEquals("5-hour", QuotaLogic.windowLabel("five_hour", en))
        assertEquals("týdenní", QuotaLogic.windowLabel("seven_day", cs))
        assertEquals("weekly (Fable)", QuotaLogic.windowLabel("seven_day_fable", en))
        assertEquals("fortnight", QuotaLogic.windowLabel("fortnight", en))
        assertEquals("medium confidence", QuotaLogic.confidenceLabel("medium", en))
        assertEquals("confidence unknown", QuotaLogic.confidenceLabel("unknown", en))
        assertEquals("vibes", QuotaLogic.confidenceLabel("vibes", en))
        assertTrue(QuotaLogic.alertRank(95.0) > QuotaLogic.alertRank(85.0))
        assertTrue(QuotaLogic.alertRank(85.0) > QuotaLogic.alertRank(70.0))
        assertTrue(QuotaLogic.alertRank(70.0) > QuotaLogic.alertRank(null))
    }

    @Test fun formattingEnAndCs() {
        assertEquals("72%", QuotaLogic.pctText(72.0, en))
        assertEquals("72.5%", QuotaLogic.pctText(72.5, en))
        assertEquals("72,5%", QuotaLogic.pctText(72.5, cs))
        assertEquals("unknown", QuotaLogic.pctText(null, en))
        assertEquals("950", QuotaLogic.tokensText(950, en))
        assertEquals("12.3k", QuotaLogic.tokensText(12300, en))
        assertEquals("12,3 tis.", QuotaLogic.tokensText(12300, cs))
        assertEquals("1.2M", QuotaLogic.tokensText(1_200_000, en))
        assertEquals("neznámé", QuotaLogic.tokensText(null, cs))
        assertEquals("+4.2%/h", QuotaLogic.burnText(4.2, en))
        assertEquals("unknown", QuotaLogic.burnText(null, en))
        assertEquals("unknown", QuotaLogic.burnText(-1.0, en))
    }

    @Test fun costHonesty() {
        fun period(cost: Double?, known: Boolean) =
            QuotaPeriod(1, 1, 1, 0, 0, 2, 1, 1, cost, known, "")
        assertEquals("cost unknown", QuotaLogic.costText(period(null, false), en))  // never $0.00
        assertEquals("$0.00", QuotaLogic.costText(period(0.0, true), en))           // known-free (local)
        assertEquals("$12.50", QuotaLogic.costText(period(12.5, true), en))
        assertEquals("<$0.01", QuotaLogic.costText(period(0.004, true), en))
        assertEquals("cena neznámá", QuotaLogic.costText(null, cs))
        // cost_known true but cost_usd null (malformed) must not render as known
        val v = QuotaLogic.parse(JSONObject(
            """{"aggregates": {"today": [{"engine": "claude", "model": "x",
                "cost_usd": null, "cost_known": true}]}}"""))
        assertFalse(v.engines[0].today!!.costKnown)
    }

    @Test fun countdownText() {
        assertEquals("now", QuotaLogic.untilText(100, 200, en))
        assertEquals("unknown", QuotaLogic.untilText(null, 200, en))
        assertEquals("in 45 min", QuotaLogic.untilText(100 + 45 * 60, 100, en))
        assertEquals("za 2 h 05 min", QuotaLogic.untilText(100 + 2 * 3600 + 5 * 60, 100, cs))
        assertEquals("in 3 d 4 h", QuotaLogic.untilText(100 + 3 * 86400 + 4 * 3600, 100, en))
    }

    @Test fun stringsPickLanguage() {
        assertTrue(QuotaStrings.forLanguage("cs").cs)
        assertTrue(QuotaStrings.forLanguage("cs-CZ").cs)
        assertFalse(QuotaStrings.forLanguage("en").cs)
        assertFalse(QuotaStrings.forLanguage(null).cs)
        assertEquals("Kvóta", QuotaStrings.forLanguage("cs").title)
    }
}
