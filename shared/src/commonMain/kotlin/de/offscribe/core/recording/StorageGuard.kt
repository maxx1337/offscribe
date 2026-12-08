package de.offscribe.core.recording

/** Result of a free-space check before writing a recording. */
enum class StorageVerdict { OK, LOW, FULL }

/**
 * Free-space rules for recordings, the same on both platforms. The platform asks the system for the free bytes
 * (Android `StatFs`, iOS `volumeAvailableCapacityForImportantUsage`) and shows [startMessage] / [stopMessage].
 */
object StorageGuard {
    /** Phone recordings: 16 kHz mono 16 bit. */
    const val PHONE_BYTES_PER_SECOND = RecordingFiles.PHONE_SAMPLE_RATE * 2L

    /** Never fill the phone beyond this: the system and other apps need room, and so does the transcript. */
    const val RESERVE_BYTES = 200L * 1024 * 1024

    /** A running recording stops cleanly below this, before writes start failing. */
    const val STOP_BYTES = 100L * 1024 * 1024

    /** Below this many minutes of recording, the start shows a warning. */
    const val LOW_MINUTES = 60L

    /** Whole seconds of phone recording that fit before [RESERVE_BYTES] is reached. */
    fun recordableSeconds(freeBytes: Long): Long = maxOf(0L, freeBytes - RESERVE_BYTES) / PHONE_BYTES_PER_SECOND

    fun beforeRecording(freeBytes: Long): StorageVerdict {
        val seconds = recordableSeconds(freeBytes)
        return when {
            seconds < 60 -> StorageVerdict.FULL
            seconds < LOW_MINUTES * 60 -> StorageVerdict.LOW
            else -> StorageVerdict.OK
        }
    }

    /** Checked every few seconds while recording. */
    fun mustStopRecording(freeBytes: Long): Boolean = freeBytes < STOP_BYTES

    /**
     * Before a Plaud download of [fileBytes]: the original is kept and the Ogg file is written next to it,
     * so about twice the size plus the reserve is needed.
     */
    fun beforeDownload(freeBytes: Long, fileBytes: Long): StorageVerdict =
        if (freeBytes - RESERVE_BYTES >= 2 * fileBytes) StorageVerdict.OK else StorageVerdict.FULL

    /** Text for the start of a recording, or null when there is plenty of room. */
    fun startMessage(freeBytes: Long): String? = when (beforeRecording(freeBytes)) {
        StorageVerdict.FULL -> Problems.text(Problem.STORAGE_FULL)
        StorageVerdict.LOW -> "Wenig Speicher frei: Platz für etwa ${recordableSeconds(freeBytes) / 60} Minuten Aufnahme. " +
            "Die Aufnahme stoppt von selbst, bevor der Speicher voll ist."
        StorageVerdict.OK -> null
    }

    /** Text after a recording was stopped because space ran out. */
    fun stopMessage(): String =
        "Aufnahme gestoppt, weil der Speicher fast voll ist. Das Aufgenommene ist gesichert. " +
            "Gib Speicher frei, etwa durch Löschen alter Aufnahmen."
}
