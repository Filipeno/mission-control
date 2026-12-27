package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "My phone" row: which /api/devicelab answers may say Connected. */
class MyPhoneTest {
    private fun state(json: String) = myPhone(Stage89Parse.lab(JSONObject(json)))
    private fun one(serial: String, state: String, transport: String, known: Boolean = true) =
        state("""{"devices_known":$known,"devices":[{"serial":"$serial","state":"$state","transport":"$transport"}]}""")

    @Test fun usbOrWifiPhoneIsConnected() {
        assertEquals(MyPhone.Connected, one("PHONE1", "device", "usb"))
        assertEquals(MyPhone.Connected, one("192.0.2.7:5555", "device", "wifi"))
        // a Pi that does not say devices_known yet: a listed phone is still really there
        assertEquals(MyPhone.Connected, state("""{"devices":[{"serial":"PHONE1","state":"device","transport":"usb"}]}"""))
    }

    @Test fun emulatorUnauthorizedOfflineAndNothingAreNotConnected() {
        assertEquals(MyPhone.NotConnected, one("emulator-5554", "device", "emulator"))
        assertEquals(MyPhone.NotConnected, one("PHONE1", "unauthorized", "usb"))
        assertEquals(MyPhone.NotConnected, one("PHONE1", "offline", "wifi"))
        assertEquals(MyPhone.NotConnected, one("PHONE1", "device", ""))
        assertEquals(MyPhone.NotConnected, state("""{"devices_known":true,"devices":[]}"""))
    }

    @Test fun noUsableAnswerIsUnknown() {
        assertEquals(MyPhone.Unknown, myPhone(null))
        assertEquals(MyPhone.Unknown, state("{}"))
        assertEquals(MyPhone.Unknown, state("""{"devices":[]}"""))
        assertEquals(MyPhone.Unknown, state("""{"devices_known":false,"devices":[]}"""))
        assertEquals(MyPhone.Unknown, one("emulator-5554", "device", "emulator", known = false))
    }
}
