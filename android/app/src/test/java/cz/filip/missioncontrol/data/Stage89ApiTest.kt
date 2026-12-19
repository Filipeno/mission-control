package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Stage89ApiTest {
    @Test fun parseSessionsAndLab() {
        val s = Stage89Parse.sessions(JSONObject("""{"sessions":[
          {"id":"bs-1","title":"idea","stage":"drafting","participants":["claude","filip"],"entries":3,"plan":""},
          {"id":"bs-2","stage":"bogus"}]}"""))
        assertEquals(1, s.size)
        assertEquals("critique", Stage89Parse.nextStage(s[0].stage))
        assertNull(Stage89Parse.nextStage("done"))
        val lab = Stage89Parse.lab(JSONObject("""{"killed":true,"emulator_avd":"Medium_Phone_API_37.0",
          "companion":"unavailable: companion_not_built",
          "devices":[{"serial":"USB123","state":"device","transport":"usb","model":"Phone"},
                     {"serial":"","state":"device"}]}"""))
        assertTrue(lab.killed)
        assertEquals(1, lab.devices.size)
        assertEquals("usb", lab.devices[0].transport)
    }

    @Test fun paletteNavIncludesStage89() {
        for (a in listOf("open_brainstorm", "open_devicelab"))
            assertTrue(a, a in PaletteActions.NAV)
    }
}
