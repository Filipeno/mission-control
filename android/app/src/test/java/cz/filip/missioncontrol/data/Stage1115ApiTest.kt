package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Stage1115ApiTest {
    @Test fun parseAdvisor() {
        val d = Stage1115Parse.advisor(JSONObject("""{"ok":true,
          "projects":[{"name":"mc-desk","path":"D:/projekty/mc-desk","has_extension":true},
                      {"path":"/no-name"}],
          "suggestions":[{"id":"sug-1","project":"mc-desk","kind":"script",
                          "title":"Cache quota","reason":"saves calls",
                          "expected_saving":12,"status":"proposed","source":"scan"},
                         {"id":"","title":"drop"},{"id":"sug-2"}],
          "whatsnew":{"due":true,"last_scan":"2026-12-19T08:00:00Z",
                      "items":[{"title":"New model"},"plain",42]},
          "applied":[{"id":"sug-0","title":"Old win","status":"applied"}]}"""))
        assertEquals(1, d.projects.size)
        assertTrue(d.projects[0].hasExtension)
        assertEquals(1, d.suggestions.size)
        assertEquals("12", d.suggestions[0].expectedSaving)
        assertTrue(d.whatsnew.due)
        assertEquals(listOf("New model", "plain"), d.whatsnew.items)
        assertEquals(listOf("Old win · applied"), d.applied)
    }

    @Test fun parseAdvisorTolerantOfMissingFields() {
        val d = Stage1115Parse.advisor(JSONObject("{}"))
        assertTrue(d.projects.isEmpty() && d.suggestions.isEmpty())
        assertFalse(d.whatsnew.due)
        assertTrue(d.applied.isEmpty())
    }

    @Test fun parseExtensions() {
        val d = Stage1115Parse.extensions(JSONObject("""{"ok":true,
          "extensions":[{"project":"mc-desk","name":"quota-ext","version":"1.2",
            "tools":[{"name":"quota.check","description":"Check quota"},{"name":""}],
            "panels":[{"title":"Quota"}],"connectors":["gmail"],
            "checks":[{"name":"lint","status":"pass"}],"error":""},
            {"tools":[]}],
          "promotions":[{"title":"Promote quota-ext"}]}"""))
        assertEquals(1, d.extensions.size)
        val e = d.extensions[0]
        assertEquals("quota-ext", e.name)
        assertEquals(1, e.tools.size)
        assertEquals("quota.check", e.tools[0].name)
        assertEquals(listOf("Quota"), e.panels)
        val own = Stage1115Parse.extensions(JSONObject("""{"extensions":[{"project":"g","name":"roblox",
          "tools":[{"name":"roblox.test_publish","command":"python publish.py --test"}],
          "panels":[{"title":"Test game","lines":["publishes to: test only"]}],
          "last":[{"tool":"roblox.test_publish","exit_code":0,"at":"2026-12-29T10:00:00Z","output":"ok"}]}]}""")).extensions[0]
        assertEquals("python publish.py --test", own.tools[0].command)
        assertEquals(listOf("publishes to: test only"), own.cards[0].lines)
        assertEquals(0, own.last[0].exitCode)
        assertEquals(listOf("gmail"), e.connectors)
        assertEquals(listOf("lint · pass"), e.checks)
        assertEquals(listOf("Promote quota-ext"), d.promotions)
    }

    @Test fun paletteNavIncludesStage1115() {
        for (a in listOf("open_advisor", "open_extensions"))
            assertTrue(a, a in PaletteActions.NAV)
    }
}
