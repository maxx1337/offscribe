package de.offscribe.core.errors

import de.offscribe.core.recording.RecordingFiles

/** Free space before a recording or download starts, and while it runs. Message texts are UI texts (German). */
sealed class StorageVerdict {
    /** Enough room; [warning] when it gets tight. */
    class Ok(val warning: String?) : StorageVerdict()
    class Blocked(val message: String) : StorageVerdict()
}

object StorageCheck {
    /** Kept free for the system, transcripts and the WAV header repair. */
    const val RESERVE_BYTES = 200L * 1024 * 1024

    /** Phone recordings: 16 kHz mono PCM 16 bit. */
    const val RECORDING_BYTES_PER_SECOND = RecordingFiles.PHONE_SAMPLE_RATE * 2L

    /** Warn below this much recording time. */
    const val WARN_BELOW_MINUTES = 60L

    /** Minutes of phone recording that fit before the reserve. */
    fun recordingMinutesLeft(freeBytes: Long): Long =
        maxOf(0L, freeBytes - RESERVE_BYTES) / (RECORDING_BYTES_PER_SECOND * 60)

    fun beforeRecording(freeBytes: Long): StorageVerdict {
        val minutes = recordingMinutesLeft(freeBytes)
        return when {
            minutes < 1 -> StorageVerdict.Blocked("Zu wenig freier Speicher für eine Aufnahme (${megabytes(freeBytes)} frei). Bitte Platz schaffen.")
            minutes < WARN_BELOW_MINUTES -> StorageVerdict.Ok("Nur noch Platz für etwa $minutes Minuten Aufnahme.")
            else -> StorageVerdict.Ok(null)
        }
    }

    /** A running recording stops cleanly (file complete) before the reserve is used up. */
    fun mustStopRecording(freeBytes: Long): Boolean = freeBytes < RESERVE_BYTES / 2

    /**
     * Plaud downloads: the [missingBytes] still to download, plus the decrypted Ogg of every pending recording
     * (about its full size, [totalBytes]), plus the reserve.
     */
    fun beforeDownload(freeBytes: Long, missingBytes: Long, totalBytes: Long): StorageVerdict {
        require(missingBytes >= 0 && totalBytes >= 0) { "negative size" }
        val needed = missingBytes + totalBytes + RESERVE_BYTES
        return if (freeBytes < needed) {
            StorageVerdict.Blocked(
                "Zu wenig freier Speicher: ${megabytes(needed)} nötig, ${megabytes(freeBytes)} frei. Bitte Platz schaffen.",
            )
        } else {
            StorageVerdict.Ok(null)
        }
    }

    /**
     * Imports (E-021): the converted WAV of [durationSeconds] (null when the file does not say) plus the reserve.
     * Without a duration only the reserve is checked; the import then stops like a recording when space runs out.
     */
    fun beforeImport(freeBytes: Long, durationSeconds: Double?): StorageVerdict {
        val needed = (durationSeconds?.let { maxOf(0.0, it) * RECORDING_BYTES_PER_SECOND }?.toLong() ?: 0L) + RESERVE_BYTES
        return if (freeBytes < needed) {
            StorageVerdict.Blocked(
                "Zu wenig freier Speicher für den Import: ${megabytes(needed)} nötig, ${megabytes(freeBytes)} frei. Bitte Platz schaffen.",
            )
        } else {
            StorageVerdict.Ok(null)
        }
    }

    /** Joining recordings (E-033): the joined WAV of [durationSeconds] plus the reserve; the parts stay. */
    fun beforeJoin(freeBytes: Long, durationSeconds: Double): StorageVerdict {
        val needed = (maxOf(0.0, durationSeconds) * RECORDING_BYTES_PER_SECOND).toLong() + RESERVE_BYTES
        return if (freeBytes < needed) {
            StorageVerdict.Blocked(
                "Zu wenig freier Speicher zum Verbinden: ${megabytes(needed)} nötig, ${megabytes(freeBytes)} frei. Bitte Platz schaffen.",
            )
        } else {
            StorageVerdict.Ok(null)
        }
    }

    /** A running import stops (and leaves nothing behind) before the reserve is used up. */
    fun mustStopImport(freeBytes: Long): Boolean = mustStopRecording(freeBytes)

    fun megabytes(bytes: Long): String {
        val mb = maxOf(0L, bytes) / (1024 * 1024)
        return if (mb >= 10_000) "${mb / 1024} GB" else "$mb MB"
    }
}
