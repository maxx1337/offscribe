package de.offscribe.core.recording

import de.offscribe.core.errors.StorageCheck

/**
 * Importing an audio file the user picked in the file picker or shared to the app (E-021). The platform decodes
 * it with the decoder it already uses for transcription (Android `AudioDecoder`, iOS `AudioFileReader`) into
 * 16 kHz mono PCM 16 bit, writes `audio.wav` in a temporary folder and moves the finished folder into the
 * recordings at the end, so an interrupted import never shows up as a broken recording. From then on it is a
 * recording like one made with the phone; the original file is not kept.
 *
 * Nothing goes over the network: the file comes from the system's file picker or share sheet (hard rule 1).
 */
object AudioImport {
    /** What the Android file picker offers: all audio, and Ogg files that some apps label as `application/ogg`. */
    val PICKER_MIME_TYPES: List<String> = listOf("audio/*", "application/ogg")

    /** Most files per import; more are left out with a note (a share of hundreds of files is a mistake). */
    const val MAX_FILES = 20

    private val EXTENSION = Regex("\\.[A-Za-z0-9]{1,5}$")
    private val WHITESPACE = Regex("\\s+")

    /**
     * Title of the imported recording from the file name: without folder and extension, underscores as spaces,
     * whitespace collapsed, cut to [TranscriptEdits.MAX_TITLE_LENGTH]. Falls back to [RecordingTitles.imported]
     * with the import time when nothing is left.
     */
    fun title(fileName: String?, year: Int, month: Int, day: Int, hour: Int, minute: Int): String {
        val base = fileName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        val name = base.replace(EXTENSION, "").replace('_', ' ').replace(WHITESPACE, " ").trim()
        val cut = if (name.length > TranscriptEdits.MAX_TITLE_LENGTH) {
            name.take(TranscriptEdits.MAX_TITLE_LENGTH - 1).trimEnd() + "…"
        } else {
            name
        }
        return TranscriptEdits.normalizeTitle(cut) ?: RecordingTitles.imported(year, month, day, hour, minute)
    }

    /** Size of the converted `audio.wav` for [durationSeconds] of audio. */
    fun convertedBytes(durationSeconds: Double): Long =
        (maxOf(0.0, durationSeconds) * StorageCheck.RECORDING_BYTES_PER_SECOND).toLong()

    /** "„Stadtrat.mp3“ importiert" and the like: [count] files, the last one named [lastTitle]. */
    fun doneMessage(count: Int, lastTitle: String, transcribing: Boolean): String {
        val what = if (count == 1) "„$lastTitle“ importiert" else "$count Dateien importiert"
        return if (transcribing) "$what, Transkription läuft" else what
    }
}
