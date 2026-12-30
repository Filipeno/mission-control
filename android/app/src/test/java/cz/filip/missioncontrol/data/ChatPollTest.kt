package cz.filip.missioncontrol.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPollTest {
    @Test fun idleChatIsSlow() = assertFalse(chatIsLively(false, false, false, false))

    @Test fun anyActivityIsFast() {
        assertTrue(chatIsLively(true, false, false, false))
        assertTrue(chatIsLively(false, true, false, false))
        assertTrue(chatIsLively(false, false, true, false))
        assertTrue(chatIsLively(false, false, false, true))
    }
}
