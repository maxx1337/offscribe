package de.offscribe.core.recording

/**
 * Marks set on the Plaud recorder while recording, stored as [RecordingFiles.MARKS] next to the recording (written
 * when `audio.ogg` is made, an empty list too, so old recordings are only scanned once).
 */
object RecordingMarksCodec {
    private const val HEADER = "offscribe-markierungen 1"

    /** One time in milliseconds per line, after the header. */
    fun encode(marksMillis: List<Long>): String = buildString {
        appendLine(HEADER)
        marksMillis.sorted().forEach { appendLine(it.toString()) }
    }

    /** Null for a file that is not readable: then the platform scans `audio.ogg` again. */
    fun decodeOrNull(text: String): List<Long>? {
        val lines = text.lines()
        if (lines.firstOrNull() != HEADER) return null
        return lines.drop(1).filter { it.isNotBlank() }.map { it.trim().toLongOrNull() ?: return null }.distinct().sorted()
    }
}
