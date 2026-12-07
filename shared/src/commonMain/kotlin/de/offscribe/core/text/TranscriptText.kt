package de.offscribe.core.text

/** Cleans up recognizer output. */
object TranscriptText {
    private val spaceBeforePunctuation = Regex("""\s+([,.!?;:…])""")
    private val runsOfWhitespace = Regex("""\s+""")

    /**
     * Removes whitespace before punctuation and collapses whitespace runs.
     * sherpa-onnx 1.12.21 joins NeMo tokens as "Ende , nur … zwei ." (2.0.3 does not).
     */
    fun normalize(text: String): String =
        text.replace(runsOfWhitespace, " ").replace(spaceBeforePunctuation, "$1").trim()
}
