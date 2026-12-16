package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchesTest {
    private val sample = """
    {"known": true, "live": true, "pc_online": true,
     "chats": [{"id": "c1", "title": "Roblox", "servers": [
        {"name": "web", "blurb": "browser", "tools": 20, "default_on": false, "permanent": false, "lease_ends": 4000.0},
        {"name": "docs", "blurb": "docs", "tools": 5, "default_on": true, "permanent": true, "lease_ends": null}]}],
     "log": [{"at": 3.0, "who": "phone", "chat": "c1", "server": "web", "action": "undo"},
             {"at": 1.0, "who": "chat:x", "chat": "c1", "server": "web", "action": "on", "lease_min": 30}],
     "change": {"state": "requested", "detail": ""}}
    """

    @Test fun parses() {
        val v = SwitchesLogic.parse(JSONObject(sample))
        assertTrue(v.known && v.live && v.pcOnline)
        assertEquals(2, v.chats[0].servers.size)
        assertEquals(4000.0, v.chats[0].servers[0].leaseEnds!!, 0.0)
        assertNull(v.chats[0].servers[1].leaseEnds)
        assertEquals("requested", v.changeState)
    }

    @Test fun leaseAndDescribe() {
        val v = SwitchesLogic.parse(JSONObject(sample))
        assertEquals("ends in 1 h 00 min", SwitchesLogic.lease(v.chats[0].servers[0], 400.0))
        assertEquals("ending", SwitchesLogic.lease(v.chats[0].servers[0], 5000.0))
        assertEquals("permanent", SwitchesLogic.lease(v.chats[0].servers[1], 0.0))
        assertEquals("web switched off (phone)", SwitchesLogic.describe(v.log[0]))
        assertEquals("web on for 30 min (x)", SwitchesLogic.describe(v.log[1]))
    }

    @Test fun emptyIsUnknown() {
        val v = SwitchesLogic.parse(JSONObject("{}"))
        assertTrue(!v.known && v.chats.isEmpty() && v.log.isEmpty() && v.changeState == "none")
    }
}
