package de.offscribe.android.speakers

import android.content.Context
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.RecordingDiarization
import de.offscribe.core.speakers.SpeakerDatabase
import de.offscribe.core.speakers.SpeakerDatabaseCodec
import de.offscribe.core.speakers.SpeakerLabels
import de.offscribe.core.speakers.Suggestion
import java.io.File

/** The speakers of one transcribed recording and what the speaker database suggests for them. */
class SpeakerRecognitionResult(
    val diarization: RecordingDiarization,
    val suggestions: List<Suggestion>,
    /** Shown label per speaker index, e.g. "S1 (Anna?)". */
    val labels: List<String>,
    /** One line per speaker for the result screen. */
    val description: String,
    val diarizeMillis: Long,
    /** Set when the stored database could not be used; suggestions are then made against an empty one. */
    val databaseNote: String?,
)

/**
 * The speaker database file (E-011): app-internal, in the no-backup directory, never sent anywhere.
 * Only read here; it is written once the speaker screen can confirm suggestions (roadmap Phase 3).
 */
object SpeakerStore {
    fun file(context: Context): File = File(context.noBackupFilesDir, "speakers/${DiarizationSettings.EMBEDDING_MODEL_ID}.ofspk")

    /** The stored database, or an empty one; the note says why the stored one was not used. */
    fun load(context: Context, dimension: Int): Pair<SpeakerDatabase, String?> {
        val empty = SpeakerDatabase(DiarizationSettings.EMBEDDING_MODEL_ID, dimension)
        val f = file(context)
        if (!f.isFile) return empty to null
        val db = try {
            SpeakerDatabaseCodec.decode(f.readBytes())
        } catch (e: Exception) {
            return empty to "Sprecher-Datenbank unlesbar: ${e.message}"
        }
        if (db.embeddingModelId != DiarizationSettings.EMBEDDING_MODEL_ID || db.dimension != dimension) {
            return empty to "Sprecher-Datenbank gehört zu einem anderen Modell (${db.embeddingModelId})"
        }
        return db to null
    }

    fun recognize(context: Context, diarization: RecordingDiarization, dimension: Int, diarizeMillis: Long): SpeakerRecognitionResult {
        val (db, note) = load(context, dimension)
        val suggestions = db.suggest(diarization.voiceClusters)
        return SpeakerRecognitionResult(
            diarization,
            suggestions,
            SpeakerLabels.of(diarization, suggestions, db),
            SpeakerLabels.describe(diarization, suggestions, db),
            diarizeMillis,
            note,
        )
    }
}
