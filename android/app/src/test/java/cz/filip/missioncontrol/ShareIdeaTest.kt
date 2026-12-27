package cz.filip.missioncontrol

import cz.filip.missioncontrol.data.Stage12184
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareIdeaTest {
    @Test
    fun sharedLinkGoesAsTextSoTheServerPicksItOut() {
        val b = Stage12184.shareBody("A page title\nhttps://example.com/x \n")
        assertEquals("A page title\nhttps://example.com/x", b.getString("text"))
        assertEquals("share", b.getString("source"))
        assertEquals(2, b.length())
    }
}
