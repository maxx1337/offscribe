package de.offscribe.core.export

import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.speakers.SpeakerReview

/** Text formats the core writes (E-018); PDF and audio are written by the platforms. */
enum class ExportFormat(val fileExtension: String, val mimeType: String) {
    TEXT("txt", "text/plain"),
    SRT("srt", "application/x-subrip"),
    VTT("vtt", "text/vtt"),
}

/** One line of an exported transcript: start time ("1:05"), speaker label or null, text. */
class ExportLine(val timestamp: String, val speaker: String?, val text: String)

/**
 * What one recording exports: [title], [dateText] (formatted by the platform in the user's time zone), the pieces
 * and per piece a speaker label or null ([speakers] empty: no speakers). Only labels for export
 * (`SpeakerReview.exportLabels`): confirmed names or neutral keys, never suggestions or voice prints.
 */
class ExportDocument(
    val title: String,
    val dateText: String,
    val segments: List<TranscriptSegment>,
    val speakers: List<String?>,
) {
    init {
        require(speakers.isEmpty() || speakers.size == segments.size) { "One speaker entry per piece" }
    }

    /** True if at least one piece has text (otherwise every text format would be empty). */
    val hasText: Boolean get() = segments.any { it.text.isNotBlank() }

    /** Pieces with text, in order (silent pieces left out). */
    internal val spoken: List<IndexedValue<TranscriptSegment>>
        get() = segments.withIndex().filter { it.value.text.isNotBlank() }

    internal fun speaker(index: Int): String? = speakers.getOrNull(index)?.takeIf { it.isNotBlank() }

    companion object {
        /** With the export labels of [review] (confirmed names or keys), or without speakers. */
        fun of(title: String, dateText: String, segments: List<TranscriptSegment>, review: SpeakerReview?): ExportDocument =
            ExportDocument(title, dateText, segments, review?.exportLabels(segments).orEmpty())
    }
}

/**
 * Writes transcripts as text and subtitles. Pure functions; the platforms put the result in a file for the share
 * sheet. Nothing here touches the network (E-018, hard rule 1).
 */
object TranscriptExport {
    const val MAX_FILE_NAME_LENGTH = 80
    private const val MIN_CUE_SECONDS = 0.5

    fun render(doc: ExportDocument, format: ExportFormat): String = when (format) {
        ExportFormat.TEXT -> text(doc)
        ExportFormat.SRT -> srt(doc)
        ExportFormat.VTT -> vtt(doc)
    }

    /** Lines for layouts of their own (PDF). */
    fun lines(doc: ExportDocument): List<ExportLine> =
        doc.spoken.map { (i, s) -> ExportLine(TranscriptFormat.timestamp(s.startSeconds), doc.speaker(i), oneLine(s.text)) }

    /** Title, date, blank line, then "[0:05] Anna: Hallo." per piece. */
    fun text(doc: ExportDocument): String = buildString {
        append(doc.title).append('\n')
        if (doc.dateText.isNotBlank()) append(doc.dateText).append('\n')
        append('\n')
        for (line in lines(doc)) {
            append('[').append(line.timestamp).append("] ")
            line.speaker?.let { append(it).append(": ") }
            append(line.text).append('\n')
        }
    }

    /** SubRip: numbered cues, "00:00:01,500 --> 00:00:04,000", speaker as "Anna: " prefix. */
    fun srt(doc: ExportDocument): String = buildString {
        doc.spoken.forEachIndexed { n, (i, s) ->
            val (start, end) = cueTimes(s)
            append(n + 1).append('\n')
            append(time(start, ',')).append(" --> ").append(time(end, ',')).append('\n')
            doc.speaker(i)?.let { append(it).append(": ") }
            append(oneLine(s.text)).append("\n\n")
        }
    }

    /** WebVTT: speaker as voice tag `<v Anna>`, text escaped. */
    fun vtt(doc: ExportDocument): String = buildString {
        append("WEBVTT\n\n")
        for ((i, s) in doc.spoken) {
            val (start, end) = cueTimes(s)
            append(time(start, '.')).append(" --> ").append(time(end, '.')).append('\n')
            doc.speaker(i)?.let { append("<v ").append(escapeVtt(it).replace(">", "")).append('>') }
            append(escapeVtt(oneLine(s.text))).append("\n\n")
        }
    }

    /**
     * A file name from the title: letters, digits, space, "-" and "_" stay, everything else becomes "_" (no path
     * separators, no hidden files); empty titles become "Transkript".
     */
    fun fileName(title: String, fileExtension: String): String {
        val cleaned = buildString {
            for (c in title.trim()) append(if (c.isLetterOrDigit() || c == ' ' || c == '-' || c == '_') c else '_')
        }.replace(Regex(" +"), " ").trim(' ', '_').take(MAX_FILE_NAME_LENGTH).trimEnd(' ', '_')
        return "${cleaned.ifEmpty { "Transkript" }}.$fileExtension"
    }

    private fun cueTimes(s: TranscriptSegment): Pair<Long, Long> {
        val start = millis(s.startSeconds)
        val end = maxOf(millis(s.endSeconds), start + millis(MIN_CUE_SECONDS))
        return start to end
    }

    private fun millis(seconds: Double): Long = kotlin.math.round(seconds.coerceAtLeast(0.0) * 1000).toLong()

    /** "HH:MM:SS,mmm" (SRT) or "HH:MM:SS.mmm" (VTT). */
    private fun time(ms: Long, separator: Char): String {
        fun pad(v: Long, n: Int) = v.toString().padStart(n, '0')
        val h = ms / 3_600_000
        val m = ms / 60_000 % 60
        val s = ms / 1000 % 60
        return "${pad(h, 2)}:${pad(m, 2)}:${pad(s, 2)}$separator${pad(ms % 1000, 3)}"
    }

    /** A blank line would end the cue early. */
    private fun oneLine(text: String) = text.trim().replace(Regex("\\s+"), " ")

    private fun escapeVtt(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
