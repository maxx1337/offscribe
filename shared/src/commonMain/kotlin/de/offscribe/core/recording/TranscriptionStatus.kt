package de.offscribe.core.recording

/** What happened to the last transcription of a recording, if it did not finish. */
enum class TranscriptionState(val code: String) {
    /** Started; if no transcription runs for the recording, the app was ended meanwhile. */
    RUNNING("laeuft"),
    CANCELLED("abgebrochen"),
    FAILED("fehler"),
    ;

    companion object {
        fun fromCode(code: String): TranscriptionState? = entries.firstOrNull { it.code == code }
    }
}

class TranscriptionStatus(val state: TranscriptionState, val atMillis: Long, val reason: String?) {
    override fun equals(other: Any?) = other is TranscriptionStatus && other.state == state &&
        other.atMillis == atMillis && other.reason == reason
    override fun hashCode() = state.hashCode() * 31 + atMillis.hashCode()
    override fun toString() = "TranscriptionStatus($state, $atMillis, $reason)"

    /**
     * Line for the recording list, or null when there is nothing to report. [runningNow]: a transcription of this
     * recording is running in this process right now.
     */
    fun message(runningNow: Boolean): String? = when (state) {
        TranscriptionState.RUNNING -> if (runningNow) null else Problems.text(Problem.INTERRUPTED)
        TranscriptionState.CANCELLED -> "Transkription abgebrochen. Mit „Transkribieren“ neu starten."
        TranscriptionState.FAILED -> "Transkription fehlgeschlagen: ${reason ?: Problems.text(Problem.UNKNOWN)}"
    }
}

/**
 * `transkription.txt` next to the audio: written when a transcription starts, replaced when it is cancelled or
 * fails, deleted when the transcript is saved. Lets the list show what went wrong after the app was closed.
 */
object TranscriptionStatusCodec {
    const val HEADER = "offscribe-transkription 1"

    fun encode(status: TranscriptionStatus): String = buildString {
        appendLine(HEADER)
        appendLine("zustand=${status.state.code}")
        appendLine("zeit=${status.atMillis}")
        if (status.reason != null) appendLine("grund=${Escaping.escape(status.reason)}")
    }

    fun decode(text: String): TranscriptionStatus {
        val lines = text.lines()
        require(lines.firstOrNull() == HEADER) { "Unknown transcription status format" }
        val values = lines.drop(1).filter { it.isNotEmpty() }.associate { line ->
            val i = line.indexOf('=')
            require(i > 0) { "Invalid line" }
            line.substring(0, i) to line.substring(i + 1)
        }
        return TranscriptionStatus(
            state = requireNotNull(values["zustand"]?.let(TranscriptionState::fromCode)) { "Invalid state" },
            atMillis = requireNotNull(values["zeit"]?.toLongOrNull()) { "Invalid time" },
            reason = values["grund"]?.let(Escaping::unescape),
        )
    }
}
