package cz.filip.missioncontrol

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** D41 iconography: tab icons must say what the tab is and never collide
 *  with another meaning. Chats was a Star (favourites), Systems was the
 *  Settings gear (also used for real Settings in six screens). */
class TabIconsTest {

    @Test fun tabIconsAreDistinctAndUnambiguous() {
        assertEquals(Tabs.titles.size, tabs.size)
        assertEquals(tabs.map { it.title }, Tabs.titles.toList())
        // Every tab gets its own glyph: no two tabs share an icon.
        assertEquals(tabs.size, tabs.map { it.icon }.distinct().size)
        val chats = tabs[Tabs.CHATS].icon
        val systems = tabs[Tabs.SYSTEMS].icon
        assertNotEquals(Icons.Filled.Star, chats)
        assertNotEquals(Icons.Filled.Settings, systems)
        assertEquals(Icons.Filled.Menu, tabs[Tabs.MORE].icon)
        // The gear means Settings; no tab is Settings.
        assertEquals(false, tabs.any { it.icon == Icons.Filled.Settings })
        assertEquals(Icons.Filled.Email, chats)
        assertEquals(Icons.Filled.Build, systems)
    }
}
