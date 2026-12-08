package de.offscribe.core.recording

/** Problems the user can do something about, with one text for both apps. */
enum class Problem {
    STORAGE_FULL,
    OUT_OF_MEMORY,
    MICROPHONE_DENIED,
    MICROPHONE_BUSY,
    MODEL_MISSING,
    AUDIO_UNREADABLE,
    INTERRUPTED,
    RECORDER_DISCONNECTED,
    UNKNOWN,
}

/**
 * Turns errors into texts the user understands. The platforms recognize what they can from their own error types
 * (Android `ErrnoException`, iOS `NSFileWriteOutOfSpaceError`); [classify] catches the rest by the system's message.
 */
object Problems {
    fun text(problem: Problem): String = when (problem) {
        Problem.STORAGE_FULL -> "Der Speicher des Handys ist voll. Gib Speicher frei, etwa durch Löschen alter Aufnahmen."
        Problem.OUT_OF_MEMORY -> "Nicht genug Arbeitsspeicher. Schließe andere Apps und versuche es noch einmal."
        Problem.MICROPHONE_DENIED -> "Offscribe darf das Mikrofon nicht nutzen. Erlaube es in den Einstellungen des Handys."
        Problem.MICROPHONE_BUSY -> "Das Mikrofon ist belegt, etwa durch ein Telefonat oder eine andere App."
        Problem.MODEL_MISSING -> "Das Sprachmodell fehlt. Richte es unter „Transkription testen“ ein."
        Problem.AUDIO_UNREADABLE -> "Die Audiodatei lässt sich nicht lesen. Sie ist leer oder beschädigt."
        Problem.INTERRUPTED -> "Transkription unterbrochen, weil die App beendet wurde. Mit „Transkribieren“ neu starten."
        Problem.RECORDER_DISCONNECTED -> "Die Verbindung zum Rekorder ist abgebrochen. Halte ihn in die Nähe und verbinde neu."
        Problem.UNKNOWN -> "Unbekannter Fehler."
    }

    /** Recognizes a problem from a system error message; null if it says nothing we know. */
    fun classify(message: String?): Problem? {
        val m = message?.lowercase() ?: return null
        return when {
            STORAGE_HINTS.any { it in m } -> Problem.STORAGE_FULL
            "out of memory" in m || "outofmemory" in m -> Problem.OUT_OF_MEMORY
            else -> null
        }
    }

    /**
     * Text for an error: the known problem's text, else the error's own message (already German for our own
     * exceptions), else a generic text.
     */
    fun describe(problem: Problem?, message: String?): String = when {
        problem != null -> text(problem)
        else -> classify(message)?.let(::text) ?: message?.takeIf { it.isNotBlank() } ?: text(Problem.UNKNOWN)
    }

    private val STORAGE_HINTS = listOf("enospc", "no space left", "out of space", "disk full", "not enough space")
}
