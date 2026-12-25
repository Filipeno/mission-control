package cz.filip.missioncontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabsTest {
    @Test fun sixTabsInOrder() {
        assertEquals(listOf("Overview", "Home", "Chats", "Board", "Systems", "More", "Queue"), Tabs.titles)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), listOf(Tabs.OVERVIEW, Tabs.NEEDS, Tabs.CHATS, Tabs.BOARD, Tabs.SYSTEMS, Tabs.MORE))
        assertEquals(Tabs.COUNT, Tabs.titles.size)
        assertEquals(Tabs.NEEDS, cz.filip.missioncontrol.data.Needs.NEEDS_TAB)
    }

    @Test fun piTabNumbersMapToNewTabs() {
        assertEquals(Tabs.OVERVIEW, Tabs.fromPi(0)!!.tab)
        assertEquals(Tabs.NEEDS, Tabs.fromPi(1)!!.tab)               // approvals / helper news
        assertEquals(Tabs.BOARD, Tabs.fromPi(2)!!.tab); assertEquals(Tabs.BOARD_DOCS, Tabs.fromPi(2)!!.board)   // docs
        assertEquals(Tabs.SYSTEMS, Tabs.fromPi(3)!!.tab); assertEquals(Tabs.SYS_HARDWARE, Tabs.fromPi(3)!!.systems)
        assertEquals(Tabs.BOARD, Tabs.fromPi(4)!!.tab); assertEquals(Tabs.BOARD_TODO, Tabs.fromPi(4)!!.board)   // to-do, not Systems
        assertEquals(Tabs.SYSTEMS, Tabs.fromPi(5)!!.tab); assertEquals(Tabs.SYS_USAGE, Tabs.fromPi(5)!!.systems)   // usage guard warning
        assertNull(Tabs.fromPi(-1)); assertNull(Tabs.fromPi(9))
    }

    @Test fun openingRule() {
        assertEquals(Tabs.CHATS, Tabs.startTab(target = Tabs.CHATS, waiting = 5, last = Tabs.BOARD))   // a deep link wins
        assertEquals(Tabs.NEEDS, Tabs.startTab(-1, 2, Tabs.BOARD))                                      // anything waiting: Home
        assertEquals(Tabs.SYSTEMS, Tabs.startTab(-1, 0, Tabs.SYSTEMS))                                  // else the last bar tab
        assertEquals(Tabs.NEEDS, Tabs.startTab(-1, 0, 99))
        assertEquals(Tabs.NEEDS, Tabs.startTab(-1, 0, Tabs.OVERVIEW))   // not on the bar: Home
        assertEquals(listOf(Tabs.NEEDS, Tabs.CHATS, Tabs.QUEUE, Tabs.SYSTEMS, Tabs.MORE), Tabs.bar)
        assertEquals(Tabs.MORE, Tabs.barFor(Tabs.BOARD)); assertEquals(Tabs.CHATS, Tabs.barFor(Tabs.CHATS))
        assertTrue(Tabs.valid(6)); assertFalse(Tabs.valid(7)); assertFalse(Tabs.valid(-1))
    }

    @Test fun badgeCountsEverything() {
        assertEquals(5, Tabs.badge(deskTotal = 3, legacy = 2))
        assertEquals(3, Tabs.badge(3, 0))
        assertEquals(0, Tabs.badge(-1, -4))
    }
}
