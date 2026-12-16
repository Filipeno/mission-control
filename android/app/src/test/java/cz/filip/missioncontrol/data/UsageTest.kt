package cz.filip.missioncontrol.data

import cz.filip.missioncontrol.data.UsageLogic.Band
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageTest {
    private val sample = """
    {"exists": true, "live": true, "pc_online": true, "has_key": true,
     "limits": {"five_hour_pct": 72.0, "seven_day_pct": 41, "five_hour_resets": 1000.0, "seven_day_resets": null},
     "sessions": [
       {"id": "local_a1b2c3d4", "title": "Slime Keepers", "model": "claude-opus-4-7", "context_pct": 46.5, "turns": 88, "opus": true,
        "flags": ["context_high", "opus"], "suggest": "handoff", "can_message": true, "opus_allowed": false},
       {"id": "local_e5f6a7b8", "title": "", "model": "claude-sonnet-5-5", "context_pct": null, "turns": 2, "opus": false,
        "flags": [], "suggest": "none", "can_message": false, "opus_allowed": true}],
     "settings": {"auto_handoff": true, "ctx_warn_pct": 35, "opus_block": true, "opus_allowed_sessions": [], "limit_warn_5h": 60, "limit_warn_7d": 85},
     "connectors": {"always_on": ["Gmail"], "catalog": [
       {"name": "Notion", "tools": 52, "group": "docs", "blurb": "pages", "on": false, "heavy": true},
       {"name": "Gmail", "tools": 18, "group": "mail", "blurb": "mail", "on": true, "heavy": false}]},
     "events": [{"at": 900.0, "session": "local_a1b2c3d4", "kind": "block", "text": "Opus turn blocked"}],
     "saved_today": {"handoffs": 2, "blocked": 3},
     "change": {"state": "requested", "detail": ""}}
    """

    @Test fun parsesEverything() {
        val v = UsageLogic.parse(JSONObject(sample))
        assertTrue(v.exists && v.live && v.hasKey)
        assertEquals(72.0, v.limits!!.fivePct!!, 0.0)
        assertEquals(41.0, v.limits!!.sevenPct!!, 0.0)
        assertNull(v.limits!!.sevenResets)                               // JSON null is "unknown", not 0
        assertEquals(2, v.chats.size)
        val a = v.chats[0]
        assertEquals(listOf("context_high", "opus"), a.flags)
        assertTrue(a.opus && a.canMessage && !a.opusAllowed)
        assertEquals("handoff", a.suggest)
        val b = v.chats[1]
        assertEquals("Claude chat", b.title)                              // blank title gets a name
        assertNull(b.ctxPct)
        assertTrue(b.opusAllowed && !b.canMessage)
        assertEquals(35, v.settings.ctxWarnPct)
        assertEquals(60, v.settings.limit5h)
        assertTrue(v.settings.autoHandoff && v.settings.opusBlock)
        assertEquals(listOf("Notion", "Gmail"), v.connectors.map { it.name })
        assertTrue(v.connectors[0].heavy && !v.connectors[0].on)
        assertEquals(2, v.handoffsToday); assertEquals(3, v.blockedToday)
        assertEquals("requested", v.changeState)
    }

    @Test fun emptyOrMissingGuardParses() {
        val v = UsageLogic.parse(JSONObject("""{"exists": false, "live": false, "detail": "usage-guard.json is not readable"}"""))
        assertFalse(v.exists)
        assertNull(v.limits)
        assertTrue(v.chats.isEmpty() && v.connectors.isEmpty() && v.events.isEmpty())
        assertEquals(40, v.settings.ctxWarnPct)
        assertEquals("none", v.changeState)
        UsageLogic.parse(JSONObject("{}"))                                // never throws
    }

    @Test fun opusDetectedFromModelNameToo() {
        val v = UsageLogic.parse(JSONObject("""{"exists": true, "sessions": [{"id": "x", "model": "claude-opus-4-7", "opus": false}]}"""))
        assertTrue(v.chats[0].opus)
    }

    @Test fun contextBandBoundaries() {
        assertEquals(Band.Good, UsageLogic.ctxBand(0.0))
        assertEquals(Band.Good, UsageLogic.ctxBand(29.9))
        assertEquals(Band.Warn, UsageLogic.ctxBand(30.0))                // exactly 30 is amber
        assertEquals(Band.Warn, UsageLogic.ctxBand(40.0))                // exactly 40 is amber
        assertEquals(Band.Bad, UsageLogic.ctxBand(40.1))
        assertEquals(Band.Bad, UsageLogic.ctxBand(100.0))
        assertEquals(Band.Good, UsageLogic.ctxBand(null))
    }

    @Test fun gaugeBands() {
        assertEquals(Band.Good, UsageLogic.gaugeBand(49.0, 70))
        assertEquals(Band.Warn, UsageLogic.gaugeBand(50.0, 70))
        assertEquals(Band.Bad, UsageLogic.gaugeBand(70.0, 70))
        assertEquals(Band.Bad, UsageLogic.gaugeBand(95.0, 80))
        assertEquals(Band.Good, UsageLogic.gaugeBand(null, 80))
    }

    @Test fun countdownText() {
        assertEquals("now", UsageLogic.countdown(100.0, 200.0))
        assertEquals("reset time unknown", UsageLogic.countdown(null, 1.0))
        assertEquals("1 min", UsageLogic.countdown(130.0, 100.0))
        assertEquals("45 min", UsageLogic.countdown(100.0 + 45 * 60, 100.0))
        assertEquals("2 h 05 min", UsageLogic.countdown(100.0 + 2 * 3600 + 5 * 60, 100.0))
        assertEquals("3 d 4 h", UsageLogic.countdown(100.0 + 3 * 86400 + 4 * 3600 + 120, 100.0))
    }

    @Test fun modelLabels() {
        assertEquals("Opus 4.7", UsageLogic.modelLabel("claude-opus-4-7"))
        assertEquals("Sonnet 5.5", UsageLogic.modelLabel("claude-sonnet-5-5"))
        assertEquals("Haiku", UsageLogic.modelLabel("haiku"))
        assertEquals("gpt-5", UsageLogic.modelLabel("gpt-5"))
        assertEquals("model ?", UsageLogic.modelLabel(""))
    }

    @Test fun signedStringMatchesTheServer() {
        // pi/usage_hub.py signed_string: "usage|<action>|<session>|<connector>"
        assertEquals("usage|handoff|local_a1|", UsageLogic.signedString("handoff", "local_a1"))
        assertEquals("usage|connector_on|local_a1|Notion", UsageLogic.signedString("connector_on", "local_a1", "Notion"))
    }

    @Test fun switchOnlyFromOpus() {
        val v = UsageLogic.parse(JSONObject(sample))
        assertTrue(UsageLogic.canSwitch(v.chats[0]))
        assertFalse(UsageLogic.canSwitch(v.chats[1]))
    }
}
