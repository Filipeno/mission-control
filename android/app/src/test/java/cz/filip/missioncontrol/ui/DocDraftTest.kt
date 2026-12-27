package cz.filip.missioncontrol.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocDraftTest {
    @Test fun keptDraftReadsBackAsTyped() {
        val d = DocDraft("# Title\nold", "# Title\nnew \"quoted\" č")
        assertEquals(d, DocDraft.parse(d.toJson()))
        assertNull(DocDraft.parse(null))
        assertNull(DocDraft.parse("not json"))
    }
}
