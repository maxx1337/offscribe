package de.offscribe.core.asr

/** One word of a piece's text: characters [start, end) of the text, and when it is spoken. */
class TimedWord(val start: Int, val end: Int, val startSeconds: Double) {
    override fun equals(other: Any?) =
        other is TimedWord && other.start == start && other.end == end && other.startSeconds == startSeconds
    override fun hashCode() = (start * 31 + end) * 31 + startSeconds.hashCode()
    override fun toString() = "TimedWord($start..$end @ $startSeconds)"
}

/**
 * Word times for reading along word by word (E-034).
 *
 * Transducer models (FastConformer) give a start time per token; [fromTokens] groups tokens into the words of the
 * normalized text ([de.offscribe.core.text.TranscriptText.normalize]). Cohere gives no token times (sherpa-onnx
 * 1.13.4 decodes it with `<|notimestamp|>`, offline-recognizer-cohere-transcribe-impl.h); for it, for older
 * transcripts and for corrected texts whose word count no longer matches, [words] estimates the times from the
 * word lengths within the piece (pieces are at most ~20 s, so the estimate stays close).
 */
object WordTiming {
    /** Punctuation that [de.offscribe.core.text.TranscriptText.normalize] attaches to the word before it. */
    private const val ATTACHED = ",.!?;:…"
    private val WORD = Regex("""\S+""")

    /**
     * Start of each word, in seconds plus [offsetSeconds], from the recognizer's tokens (with leading space for a
     * new word, as sherpa-onnx returns them) and their start times. Empty if there are no times. A token starts a
     * new word if it begins with whitespace and is not punctuation that the text normalization moves to the
     * previous word, so the result has one entry per word of the normalized text.
     */
    fun fromTokens(tokens: List<String>, timestamps: List<Float>, offsetSeconds: Double): List<Double> {
        if (tokens.isEmpty() || timestamps.size != tokens.size) return emptyList()
        val starts = mutableListOf<Double>()
        var spaceBefore = true
        for (i in tokens.indices) {
            val token = tokens[i]
            val content = token.trimStart()
            if (content.isEmpty()) {
                spaceBefore = spaceBefore || token.isNotEmpty()
                continue
            }
            val newWord = starts.isEmpty() || ((spaceBefore || content.length < token.length) && content[0] !in ATTACHED)
            if (newWord) starts += offsetSeconds + timestamps[i]
            spaceBefore = token.last().isWhitespace()
        }
        return starts
    }

    /** Character ranges of the words of [text] (runs of non-whitespace). */
    fun ranges(text: String): List<IntRange> = WORD.findAll(text).map { it.range }.toList()

    /**
     * The words of [segment] with their times: the recognizer's times if there is one per word, otherwise an
     * estimate that spreads the piece's time over the words by their length.
     */
    fun words(segment: TranscriptSegment): List<TimedWord> {
        val ranges = ranges(segment.text)
        if (ranges.isEmpty()) return emptyList()
        val known = segment.wordStarts
        if (known.size == ranges.size) {
            return ranges.mapIndexed { i, r -> TimedWord(r.first, r.last + 1, known[i]) }
        }
        return estimate(segment, ranges)
    }

    private fun estimate(segment: TranscriptSegment, ranges: List<IntRange>): List<TimedWord> {
        val duration = (segment.endSeconds - segment.startSeconds).coerceAtLeast(0.0)
        // Pieces carry up to 0.3 s of context on each side (LongFormSettings.PADDING_SECONDS) without speech.
        val margin = minOf(LongFormSettings.PADDING_SECONDS, duration * 0.1)
        val from = segment.startSeconds + margin
        val span = duration - 2 * margin
        // Spoken length grows with the letters; the constant stands for the short gap between words.
        val weights = ranges.map { r -> segment.text.substring(r.first, r.last + 1).count { it.isLetterOrDigit() } + 1.0 }
        val total = weights.sum()
        var before = 0.0
        return ranges.mapIndexed { i, r ->
            val word = TimedWord(r.first, r.last + 1, from + span * before / total)
            before += weights[i]
            word
        }
    }
}
