package de.offscribe.core.recording

/** How the last transcription of a recording ended, if not with a transcript. */
enum class TranscriptionOutcome(val code: String) {
    /** Written at the start; still there without a running job means the app was ended mid-way. */
    RUNNING("laeuft"),
    FAILED("fehler"),
    CANCELLED("abgebrochen"),
    ;

    companion object {
        fun fromCode(code: String): TranscriptionOutcome? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Stored as [RecordingFiles.TRANSCRIPTION_STATUS] next to the recording, so the list can say why a recording
 * has no (new) transcript. Removed when a transcription succeeds.
 */
data class TranscriptionStatus(val outcome: TranscriptionOutcome, val atMillis: Long, val message: String?) {
    /** List text; [jobRunning]: a transcription of this recording runs right now. */
    fun describe(jobRunning: Boolean): String? = when (outcome) {
        TranscriptionOutcome.RUNNING -> if (jobRunning) null else "Transkription unterbrochen (App wurde beendet). Bitte neu starten."
        TranscriptionOutcome.CANCELLED -> "Transkription abgebrochen."
        TranscriptionOutcome.FAILED -> "Transkription fehlgeschlagen" + (message?.let { ": $it" } ?: ".")
    }
}

object TranscriptionStatusCodec {
    private const val HEADER = "offscribe-transkription-status 1"

    fun encode(status: TranscriptionStatus): String = buildString {
        appendLine(HEADER)
        appendLine("stand=${status.outcome.code}")
        appendLine("zeit=${status.atMillis}")
        status.message?.let { appendLine("meldung=${Escaping.escape(it)}") }
    }

    /** Null for a file that is not readable: a broken status file must never break the list. */
    fun decodeOrNull(text: String): TranscriptionStatus? = runCatching {
        val lines = text.lines()
        require(lines.firstOrNull() == HEADER)
        val values = lines.drop(1).filter { it.isNotEmpty() }.associate {
            val at = it.indexOf('=')
            require(at > 0)
            it.substring(0, at) to it.substring(at + 1)
        }
        TranscriptionStatus(
            outcome = requireNotNull(values["stand"]?.let { TranscriptionOutcome.fromCode(it) }),
            atMillis = requireNotNull(values["zeit"]?.toLongOrNull()),
            message = values["meldung"]?.let { Escaping.unescape(it) },
        )
    }.getOrNull()
}
