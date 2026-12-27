package cz.filip.missioncontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabsTest {
    @Test fun tabNumbersStayAsTheyWere() {
        // Pinned widgets, posted notifications and the saved last tab hold these numbers.
        assertEquals(listOf("Overview", "Needs you", "Chats", "Board", "Devices", "More", "Queue", "Projects"), Tabs.titles)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7),
            listOf(Tabs.OVERVIEW, Tabs.NEEDS, Tabs.CHATS, Tabs.BOARD, Tabs.SYSTEMS, Tabs.MORE, Tabs.QUEUE, Tabs.PROJECTS))
        assertEquals(Tabs.COUNT, Tabs.titles.size)
        assertEquals(Tabs.NEEDS, cz.filip.missioncontrol.data.Needs.NEEDS_TAB)
    }

    @Test fun everyOldTargetLandsOnAPlaceAndPage() {
        assertEquals(Tabs.Route(Tabs.CHATS), Tabs.route(Tabs.OVERVIEW))   // widget, and its Sleep question
        assertEquals(Tabs.Route(Tabs.CHATS), Tabs.route(Tabs.NEEDS))      // approval and question notifications
        assertEquals(Tabs.Route(Tabs.CHATS), Tabs.route(Tabs.CHATS))
        assertEquals(Tabs.Route(Tabs.MORE, Pages.QUEUE), Tabs.route(Tabs.QUEUE))
        assertEquals(Tabs.Route(Tabs.PROJECTS, Pages.DOCS), Tabs.route(Tabs.BOARD))   // a doc link names no segment
        assertEquals(Tabs.Route(Tabs.PROJECTS, Pages.DOCS), Tabs.route(Tabs.BOARD, board = Tabs.BOARD_DOCS))
        assertEquals(Tabs.Route(Tabs.MORE, Pages.TODO), Tabs.route(Tabs.BOARD, board = Tabs.BOARD_TODO))
        assertEquals(Tabs.Route(Tabs.PROJECTS, Pages.PLAN), Tabs.route(Tabs.BOARD, board = Tabs.BOARD_PLAN))
        assertEquals(Tabs.Route(Tabs.CHATS), Tabs.route(Tabs.SYSTEMS))   // a saved or posted "Devices"
        assertEquals(Tabs.Route(Tabs.CHATS), Tabs.route(Tabs.SYSTEMS, systems = Tabs.SYS_DEVICES))
        assertEquals(Tabs.Route(Tabs.MORE, Pages.HARDWARE), Tabs.route(Tabs.SYSTEMS, systems = Tabs.SYS_HARDWARE))
        assertEquals(Tabs.Route(Tabs.MORE, Pages.RULES), Tabs.route(Tabs.SYSTEMS, systems = Tabs.SYS_RULES))
        assertEquals(Tabs.Route(Tabs.MORE, Pages.USAGE), Tabs.route(Tabs.SYSTEMS, systems = Tabs.SYS_USAGE))
        assertEquals(Tabs.Route(Tabs.MORE, Pages.QUOTA), Tabs.route(Tabs.SYSTEMS, systems = Tabs.SYS_QUOTA))
        assertEquals(Tabs.Route(Tabs.MORE), Tabs.route(Tabs.MORE))
        assertEquals(Tabs.Route(Tabs.PROJECTS), Tabs.route(Tabs.PROJECTS))
    }

    @Test fun backFromAPageReturnsToItsPlace() {
        listOf(Pages.USAGE, Pages.QUOTA, Pages.HELPERS, Pages.OLDER, Pages.PROJECT + "sample-app").forEach { assertEquals("", Pages.parent(it)) }
    }

    @Test fun everyPageHasATitle() {
        listOf(Pages.QUEUE, Pages.AGENTS, Pages.TODO, Pages.ACTIVITY, Pages.INBOX, Pages.DOCS, Pages.PLAN, Pages.IDEAS, Pages.SCHOOL,
            Pages.HARDWARE, Pages.LIMITS, Pages.USAGE, Pages.QUOTA, Pages.HELPERS, Pages.RULES, Pages.SETTINGS, Pages.ROUTINES,
            Pages.OFFLOAD, Pages.GRAPHIFY, Pages.EXTRAS, Pages.OLDER).forEach { assertTrue(it, Pages.title(it).isNotBlank()) }
        assertEquals("sample-game", Pages.title(Pages.PROJECT + "sample-game"))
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
        assertEquals(Tabs.PROJECTS, Tabs.startTab(target = Tabs.PROJECTS, waiting = 5, last = Tabs.MORE))   // a deep link wins
        assertEquals(Tabs.CHATS, Tabs.startTab(-1, 2, Tabs.PROJECTS))                                      // anything waiting
        assertEquals(Tabs.MORE, Tabs.startTab(-1, 0, Tabs.MORE))                                           // else the last place
        // A saved "Home" or "Devices" from the old layout, or anything else that is no place: Chats.
        listOf(Tabs.NEEDS, Tabs.SYSTEMS, Tabs.QUEUE, 99).forEach { assertEquals(Tabs.CHATS, Tabs.startTab(-1, 0, it)) }
        assertEquals(listOf(Tabs.CHATS, Tabs.PROJECTS, Tabs.MORE), Tabs.bar)
        assertTrue(Tabs.valid(7)); assertFalse(Tabs.valid(8)); assertFalse(Tabs.valid(-1))
    }

    @Test fun badgeCountsEverything() {
        assertEquals(5, Tabs.badge(deskTotal = 3, legacy = 2))
        assertEquals(3, Tabs.badge(3, 0))
        assertEquals(0, Tabs.badge(-1, -4))
    }
}
