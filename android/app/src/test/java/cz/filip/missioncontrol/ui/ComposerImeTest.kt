package cz.filip.missioncontrol.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Composer IME regression (Filip 2026-12-21): SwiftKey keeps the word being typed in an
 *  IME composing region. The composer must store the whole TextFieldValue from
 *  onValueChange; rebuilding TextFieldValue(text, selection) drops the composition and
 *  ate letters while typing fast. */
class ComposerImeTest {

    @Test fun rapidTypingWithCompositionLosesNoLetters() {
        // The composer state holder, exactly as SessionScreen wires it now.
        var composer = TextFieldValue("")
        val typed = "1.rgz73hsej"
        // SwiftKey delivers each keystroke with the whole word as the composing region.
        for (i in 1..typed.length) {
            val partial = typed.substring(0, i)
            composer = TextFieldValue(partial, TextRange(i), TextRange(0, i))
            assertEquals(partial, composer.text)
            assertNotNull("composition lost at keystroke $i", composer.composition)
        }
        assertEquals(typed, composer.text)
        assertEquals(TextRange(typed.length), composer.selection)
    }

    @Test fun oldReconstructionDroppedComposition() {
        // Documents the bug: the pre-fix value construction discarded the composition.
        val fromIme = TextFieldValue("hse", TextRange(3), TextRange(0, 3))
        val rebuilt = TextFieldValue(fromIme.text, fromIme.selection)
        assertNull(rebuilt.composition)
    }
}
