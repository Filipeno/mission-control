package cz.filip.missioncontrol.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTextTest {
    private fun cut(t: String) = ChatText.parts(t).map { (if (it.code) "C:" else "T:") + it.text }

    @Test fun textWithoutFencesStaysWhole() = assertEquals(listOf("T:a\n\n`b` c"), cut("a\n\n`b` c"))

    @Test fun aFenceBecomesItsOwnPartWithoutTheBackticks() =
        assertEquals(listOf("T:Before", "C:val a = 1\n\n  b()", "T:After"), cut("Before\n\n```kotlin\nval a = 1\n\n  b()\n```\n\nAfter"))

    @Test fun anOpenFenceRunsToTheEnd() = assertEquals(listOf("T:Run", "C:ls -la"), cut("Run\n```\nls -la"))

    @Test fun aLongerFenceKeepsTheShorterOneInside() =
        assertEquals(listOf("C:```\nx\n```", "T:end"), cut("````md\n```\nx\n```\n````\nend"))

    @Test fun anIndentedFenceInAListIsCode() = assertEquals(listOf("T:1. do", "C:   cmd"), cut("1. do\n   ```sh\n   cmd\n   ```"))

    @Test fun codeWrittenOnOneLineIsNotAFence() = assertEquals(listOf("T:```x``` is code"), cut("```x``` is code"))
}
