package de.offscribe.core.asr

import de.offscribe.core.text.TranscriptText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordTimingTest {
    // Tokens and times as sherpa-onnx 1.13.4 returns them for FastConformer DE on its test clip de.wav
    // (synthetic copy of the shape: leading space starts a word, punctuation comes as its own token).
    private val tokens = listOf(" Alle", "s", " hat", " ein", " Ende", " ,", " nur", " die", " W", "ur", "st", " hat", " zwei", " .")
    private val times = listOf(0.16f, 0.24f, 0.4f, 0.64f, 0.8f, 1.12f, 1.28f, 1.52f, 1.68f, 1.76f, 1.92f, 2.08f, 2.32f, 2.64f)

    @Test
    fun groupsTokensIntoTheWordsOfTheNormalizedText() {
        val starts = WordTiming.fromTokens(tokens, times, offsetSeconds = 10.0)
        val text = TranscriptText.normalize(tokens.joinToString(""))
        assertEquals("Alles hat ein Ende, nur die Wurst hat zwei.", text)
        assertEquals(WordTiming.ranges(text).size, starts.size)
        assertEquals(listOf(10.16, 10.4, 10.64, 10.8, 11.28, 11.52, 11.68, 12.08, 12.32), starts.map { round(it) })
    }

    @Test
    fun noTimesMeansNoWordStarts() {
        assertEquals(emptyList(), WordTiming.fromTokens(tokens, emptyList(), 0.0))
        assertEquals(emptyList(), WordTiming.fromTokens(emptyList(), emptyList(), 0.0))
    }

    @Test
    fun knownTimesAreUsedWhenTheyMatchTheWords() {
        val segment = TranscriptSegment(1.0, 3.0, "Hallo du da.", listOf(1.3, 1.9, 2.4))
        val words = WordTiming.words(segment)
        assertEquals(listOf(TimedWord(0, 5, 1.3), TimedWord(6, 8, 1.9), TimedWord(9, 12, 2.4)), words)
    }

    @Test
    fun withoutMatchingTimesTheTimesAreEstimatedInOrder() {
        // Corrected text with another word count: the stored times no longer fit.
        val segment = TranscriptSegment(10.0, 20.0, "Ein ziemlich langes Wort und kurz", listOf(10.5, 12.0))
        val words = WordTiming.words(segment)
        assertEquals(6, words.size)
        assertEquals(10.3, words.first().startSeconds, 1e-9, "starts after the context padding")
        assertTrue(words.zipWithNext().all { (a, b) -> a.startSeconds < b.startSeconds })
        assertTrue(words.last().startSeconds < 19.7)
        // Longer words take longer: "ziemlich" (8 letters) lasts longer than "Ein" (3 letters).
        assertTrue(words[2].startSeconds - words[1].startSeconds > words[1].startSeconds - words[0].startSeconds)
        assertEquals("langes", segment.text.substring(words[2].start, words[2].end))
    }

    @Test
    fun emptyTextHasNoWords() {
        assertEquals(emptyList(), WordTiming.words(TranscriptSegment(0.0, 1.0, "  ")))
    }

    private fun round(v: Double) = kotlin.math.round(v * 1000) / 1000
}
