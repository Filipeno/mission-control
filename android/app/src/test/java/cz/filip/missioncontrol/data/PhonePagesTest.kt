package cz.filip.missioncontrol.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePagesTest {
    private fun titles(typed: String) = PhonePages.merge(emptyList(), typed).map { it.title }

    @Test
    fun everyScreenIsFoundByItsName() {
        for (p in PhonePages.all) assertTrue(p.title, p.title in titles(p.title))
    }

    @Test
    fun mistypedNamesFindTheirScreen() {
        for (typed in listOf("grafify", "grafity", "graphfy", "graphifi")) assertEquals(typed, "Graphify", titles(typed).first())
        assertTrue("Ideas" in titles("brainstrom"))
        assertTrue("Activity" in titles("activty"))
        assertTrue("Settings" in titles("setings"))
        assertTrue(titles("zzzz").isEmpty())
    }

    @Test
    fun aLookalikeNeverGoesAboveARealRow() {
        val chat = PaletteItem("chat:1", "chat", "graphics", "", null, "0", "open_chat", "1", emptyMap())
        val shown = PhonePages.merge(listOf(chat), "graphics")
        assertEquals("graphics", shown.first().title)
    }
}
