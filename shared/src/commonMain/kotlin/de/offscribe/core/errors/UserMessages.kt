package de.offscribe.core.errors

import de.offscribe.core.audio.InvalidAudioException
import de.offscribe.core.audio.NotOpusException
import de.offscribe.core.audio.PlaudAudioEccKeyMissing
import de.offscribe.core.audio.WavFormatException
import de.offscribe.core.plaud.PlaudEccBindRequired
import de.offscribe.core.plaud.PlaudEccKeyMissing
import de.offscribe.core.plaud.PlaudEcdhSessionRequired
import de.offscribe.core.plaud.PlaudHandshakeRejected
import de.offscribe.core.plaud.PlaudLinkClosedException
import de.offscribe.core.plaud.PlaudProtocolException
import de.offscribe.core.plaud.PlaudSetupException
import de.offscribe.core.plaud.PlaudTimeoutException
import de.offscribe.core.plaud.PlaudUnlockInterrupted

/**
 * Understandable texts for errors of the shared core, the same in both apps. Platform errors (files,
 * Bluetooth stack, permissions) are mapped by the apps, which fall back to [unexpected].
 */
object UserMessages {
    /** Text for an exception of the core, or null if it is not one (the app maps it). */
    fun forCoreException(e: Throwable): String? = when (e) {
        is PlaudHandshakeRejected -> handshake(e.status)
        is PlaudTimeoutException -> "Der Rekorder antwortet nicht. Bitte näher ans Handy legen und erneut verbinden."
        is PlaudUnlockInterrupted -> "Der Rekorder hat die Verbindung beim Entsperren getrennt (Protokoll ${e.protocolVersion}). " +
            "Ablauf: ${e.steps.joinToString("; ").ifEmpty { "noch nichts gesendet" }}." +
            (if (e.steps.any { it.startsWith("Handshake gesendet (Variante") }) {
                " Bitte erneut verbinden: Offscribe probiert dann die nächste Verschlüsselungsvariante."
            } else "")
        is PlaudLinkClosedException -> RECORDER_DISCONNECTED
        is PlaudEccKeyMissing -> "Dieser Rekorder (Firmware V1.1.6) braucht den neuen ECC-Schlüssel. Bitte den Plaud-Zugang löschen und neu einrichten."
        is PlaudEccBindRequired -> "Der Rekorder ist nicht mit deinem Plaud-Konto gekoppelt. Bitte einmal mit der Plaud-App koppeln, dann erneut verbinden."
        is PlaudEcdhSessionRequired -> "Der Rekorder verlangt die neue ECDH-Verschlüsselung (wie Protokoll 30). Die kann Offscribe noch nicht."
        // The technical reason (English, names the packet) is shown so a report from the device says what came instead.
        is PlaudProtocolException -> "Der Rekorder hat unerwartet geantwortet. Bitte erneut verbinden; hilft das nicht, den Diagnosebericht schicken." +
            (e.message?.takeIf { it.isNotBlank() }?.let { " Technischer Grund: $it" } ?: "")
        is PlaudSetupException -> "Einrichtung bei Plaud fehlgeschlagen: ${e.message ?: "unbekannter Grund"}"
        // The technical reason stays in English (it names Ogg terms) but is shown: without it a report from the device
        // cannot tell a wrong key from an unusual file layout (user report, 2026-12-11).
        is PlaudAudioEccKeyMissing -> "Aufnahmen ab Firmware V1.1.6 brauchen den ECC-Schlüssel. Bitte den Plaud-Zugang löschen und neu einrichten; das Original bleibt erhalten."
        is InvalidAudioException -> "Die Aufnahme ist nicht lesbar (beschädigt oder falscher Schlüssel). Das Original bleibt erhalten." +
            (e.message?.takeIf { it.isNotBlank() }?.let { " Technischer Grund: $it" } ?: "")
        is NotOpusException, is WavFormatException -> "Dieses Audioformat wird nicht unterstützt."
        else -> null
    }

    /**
     * The recorder answered the handshake with [status]. Codes from [PA] roopen219/plaude-archiver,
     * PLAUD_NOTE_PRO_PROTOCOL.md (docs/plaud-protokoll.md); at our own recorder unbestätigt.
     */
    fun handshake(status: Int): String = when (status) {
        1 -> "Der Rekorder gehört zu einem anderen Plaud-Konto."
        2 -> "Der Rekorder nimmt gerade auf. Bitte die Aufnahme beenden und erneut verbinden."
        3 -> "Am Rekorder abgelehnt."
        4 -> "Die Signatur passt nicht zu diesem Rekorder. Bitte den Plaud-Zugang löschen und neu einrichten."
        255 -> "Der Rekorder ist nicht im Kopplungsmodus."
        else -> "Der Rekorder hat die Verbindung abgelehnt (Status $status)."
    }

    /** Playback of a recording whose audio file is not there yet (a Plaud original not decrypted, E-016). */
    const val AUDIO_NOT_READY = "Diese Aufnahme ist noch nicht entschlüsselt. Offscribe versucht es beim nächsten Verbinden mit dem Rekorder erneut."

    /** Playback of a recording whose audio file is missing (and that is not a Plaud download). */
    const val AUDIO_MISSING = "Die Audiodatei dieser Aufnahme fehlt."

    const val RESUME_HINT = "Beim nächsten Verbinden geht es an derselben Stelle weiter."
    const val RECORDER_DISCONNECTED = "Verbindung zum Rekorder getrennt. $RESUME_HINT"

    /** [text] as a full sentence, then the resume hint (only once). */
    fun withResumeHint(text: String): String = if (text.contains(RESUME_HINT)) text else "${sentence(text)} $RESUME_HINT"

    /** Ends [text] with a full stop unless it already ends with punctuation. */
    fun sentence(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.isEmpty() || trimmed.last() in ".!?…)") trimmed else "$trimmed."
    }
    const val STORAGE_FULL = "Der Speicher ist voll. Bitte Platz schaffen."

    /** Last resort: honest about being unexpected, with the technical text for a bug report. */
    fun unexpected(technical: String?): String =
        if (technical.isNullOrBlank()) "Unerwarteter Fehler." else "Unerwarteter Fehler ($technical)."
}
