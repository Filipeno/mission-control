package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.CheckpointMode
import org.junit.Assert.*
import org.junit.Test

class CheckpointSheetTest {
    @Test fun czechStringsForCs() {
        val t = checkpointStrings("cs")
        assertEquals("Checkpointy", t.chip)
        assertEquals("Vrátit poslední tah", t.undoLastTurn)
        assertEquals("Zamítnout", t.deny)
        assertEquals("Soubory", t.modeLabel(CheckpointMode.Files))
        assertEquals("Konverzace", t.modeLabel(CheckpointMode.Conversation))
        assertEquals("Obojí", t.modeLabel(CheckpointMode.Both))
    }

    @Test fun englishStringsOtherwise() {
        for (lang in listOf("en", "de", "")) {
            val t = checkpointStrings(lang)
            assertEquals("Checkpoints", t.chip)
            assertEquals("Undo last turn", t.undoLastTurn)
            assertEquals("Deny", t.deny)
            assertEquals("Allow restore", t.allowRestore)
        }
        assertEquals("Checkpointy", checkpointStrings("cs-CZ").chip)
    }

    @Test fun timeText() {
        assertEquals("18.12. 20:31", checkpointTimeText("2026-12-18T20:31:00Z"))
        assertEquals("3.1. 09:05", checkpointTimeText("2027-01-03T09:05:00+01:00"))
        assertEquals("whenever", checkpointTimeText("whenever"))
        assertEquals("", checkpointTimeText(""))
    }
}
