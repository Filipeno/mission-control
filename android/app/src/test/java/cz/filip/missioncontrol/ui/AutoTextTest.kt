package cz.filip.missioncontrol.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Filip 2026-12-23: AUTO allows approvals but never answers a question; questions wait for him.
 *  The app must keep saying so. If this fails, check that rule before changing the expected text. */
class AutoTextTest {

    @Test fun newChatAutoTextSaysQuestionsWait() {
        assertEquals(
            "Approvals are allowed automatically. Questions wait for your answer. AUTO stays on until you turn it off.",
            NEW_CHAT_AUTO_TEXT,
        )
    }

    @Test fun searchConfirmTextSaysQuestionsWait() {
        assertEquals(
            "AUTO on allows every pending approval in this chat at once. Questions still wait for you.",
            AUTO_CONFIRM_TEXT,
        )
    }
}
