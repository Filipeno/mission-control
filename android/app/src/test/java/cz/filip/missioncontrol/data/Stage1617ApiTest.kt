package cz.filip.missioncontrol.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Stage1617ApiTest {
    @Test fun parseBrowserDropsSecretFields() {
        val d = Stage1617Parse.browser(JSONObject("""{"ok":true,"browser":{
          "running":true,"chrome_found":true,"vault_ready":false,"takeover":false,
          "profile_dir":"D:/state/profile",
          "tabs":[{"id":"tab1","title":"Dummy login","url":"https://example.com/login",
                   "filled":true,"password":"dummy-not-real"},
                  {"title":"no id"}],
          "trusted_sites":["example.com"],"pending_fingerprint":["bank.example"],
          "fill_log":[{"site":"example.com","result":"logged_in",
                       "at":"2026-12-19T12:00:00Z","password":"dummy-not-real"}],
          "note":"agent never sees passwords"}}"""))
        assertTrue(d.running && d.chromeFound && !d.vaultReady)
        assertEquals(1, d.tabs.size)
        assertTrue(d.tabs[0].filled)
        assertEquals(listOf("example.com"), d.trusted)
        assertEquals(listOf("bank.example"), d.pending)
        assertEquals("logged_in", d.log[0].result)
    }

    @Test fun parseHabits() {
        val d = Stage1617Parse.habits(JSONObject("""{"ok":true,
          "candidates":[{"id":"abc123","kind":"command","become":"script",
            "steps":["go test ./...","go vet ./..."],"count":3,
            "status":"candidate","draft":"drop me","built_path":"D:/x"},
            {"id":"","steps":["drop"]}],
          "report":{"built":1,"tokens_saved":900,"tool_calls_saved":3,
                    "report":"Automated: 1 built"}}"""))
        assertEquals(1, d.candidates.size)
        assertEquals(3, d.candidates[0].count)
        assertEquals("script", d.candidates[0].become)
        assertEquals(900, d.tokensSaved)
        assertTrue(d.report.contains("Automated"))
    }

    @Test fun parseTolerantOfMissingFields() {
        val b = Stage1617Parse.browser(JSONObject("{}"))
        assertFalse(b.running); assertTrue(b.tabs.isEmpty())
        val h = Stage1617Parse.habits(JSONObject("{}"))
        assertTrue(h.candidates.isEmpty()); assertEquals(0, h.tokensSaved)
    }
}
