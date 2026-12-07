package de.offscribe.core.text

import kotlin.test.Test
import kotlin.test.assertEquals

class TranscriptTextTest {
    @Test
    fun removesSpaceBeforePunctuation() {
        // Observed output of sherpa-onnx 1.12.21 on Android for the model's test clip.
        assertEquals(
            "Alles hat ein Ende, nur die Wurst hat zwei.",
            TranscriptText.normalize("Alles hat ein Ende , nur die Wurst hat zwei ."),
        )
        assertEquals("Wirklich? Ja! Gut: los; weiter…", TranscriptText.normalize("Wirklich ? Ja ! Gut : los ; weiter …"))
    }

    @Test
    fun collapsesWhitespaceAndKeepsCleanTextUnchanged() {
        assertEquals("a b c", TranscriptText.normalize("  a \t b\n\nc  "))
        assertEquals("Alles hat ein Ende, nur die Wurst hat zwei.", TranscriptText.normalize("Alles hat ein Ende, nur die Wurst hat zwei."))
        assertEquals("", TranscriptText.normalize("   "))
        // Decimal numbers and abbreviations stay intact.
        assertEquals("Das kostet 3,50 Euro, z.B. heute.", TranscriptText.normalize("Das kostet 3,50 Euro , z.B. heute ."))
    }
}
