package de.offscribe.core.recording

import de.offscribe.core.asr.TranscriptSegment

/**
 * Corrections by the user: text per transcript piece and the recording's title. Times stay as recognized, so
 * reading along and the speaker assignment keep working. The first correction keeps the recognized version as
 * [RecordingFiles.TRANSCRIPT_ORIGINAL]; a new transcription replaces both.
 */
object TranscriptEdits {
    const val MAX_TITLE_LENGTH = 120

    /** The title as stored: trimmed, inner whitespace (also line breaks) collapsed; null if empty or too long. */
    fun normalizeTitle(input: String): String? {
        val title = input.trim().replace(WHITESPACE, " ")
        return title.takeIf { it.isNotEmpty() && it.length <= MAX_TITLE_LENGTH }
    }

    /**
     * [segments] with the text of piece [index] replaced by [text] (trimmed, line breaks to spaces). An empty
     * text is allowed: the piece then stays as a silent stretch with its times.
     */
    fun replaceText(segments: List<TranscriptSegment>, index: Int, text: String): List<TranscriptSegment> {
        require(index in segments.indices) { "No piece $index" }
        val cleaned = text.trim().replace(WHITESPACE, " ")
        return segments.mapIndexed { i, s -> if (i == index) TranscriptSegment(s.startSeconds, s.endSeconds, cleaned) else s }
    }

    /** True if piece texts differ (times are never edited). */
    fun differs(a: List<TranscriptSegment>, b: List<TranscriptSegment>): Boolean =
        a.size != b.size || a.indices.any { a[it].text != b[it].text }

    private val WHITESPACE = Regex("\\s+")
}

/** The same recording with another title (all other fields unchanged). */
fun RecordingInfo.withTitle(title: String): RecordingInfo =
    RecordingInfo(id, source, title, startedAtMillis, plaudSerial, plaudSessionId)
