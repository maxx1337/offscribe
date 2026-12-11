package de.offscribe.android.speakers

import android.content.Context
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.RecordingDiarization
import de.offscribe.core.speakers.RecordingSpeakerData
import de.offscribe.core.speakers.RecordingSpeakersCodec
import de.offscribe.core.speakers.SpeakerAssignment
import de.offscribe.core.speakers.SpeakerDatabase
import de.offscribe.core.speakers.SpeakerDatabaseCodec
import de.offscribe.core.speakers.SpeakerLabels
import de.offscribe.core.speakers.Suggestion
import java.io.File
import java.io.IOException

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

/** The stored database could not be read: it is not changed until the user deletes it (E-015). */
class SpeakerDatabaseUnusableException(message: String) : Exception(message)

/**
 * The speaker database file (E-011) and the speakers of each recording (`sprecher.tsv`, E-015): app-internal, the
 * database in the no-backup directory, never sent anywhere (backups are off for the whole app anyway).
 * Every read and write goes through this object's lock, so the screens and a running transcription never see
 * half a change. Files are written next to the target and renamed.
 */
object SpeakerStore {
    fun file(context: Context): File = File(context.noBackupFilesDir, "speakers/${DiarizationSettings.EMBEDDING_MODEL_ID}.ofspk")

    /** The stored database, or an empty one; the note says why the stored one was not used. */
    fun load(context: Context, dimension: Int = DiarizationSettings.EMBEDDING_DIMENSION): Pair<SpeakerDatabase, String?> = synchronized(this) {
        val empty = SpeakerDatabase(DiarizationSettings.EMBEDDING_MODEL_ID, dimension)
        val f = file(context)
        if (!f.isFile) return empty to null
        val db = try {
            SpeakerDatabaseCodec.decode(f.readBytes())
        } catch (e: Exception) {
            return empty to "Sprecher-Datenbank unlesbar: ${e.message}"
        }
        if (db.embeddingModelId != DiarizationSettings.EMBEDDING_MODEL_ID || db.dimension != dimension) {
            return empty to "Sprecher-Datenbank gehört zu einem anderen Modell (${db.embeddingModelId}, ${db.dimension} Werte)"
        }
        return db to null
    }

    /**
     * Loads the database, lets [change] modify it, and saves it. Refuses to touch a database that could not be
     * read (it would be overwritten with an empty one).
     */
    fun <T> update(context: Context, change: (SpeakerDatabase) -> T): Pair<SpeakerDatabase, T> = synchronized(this) {
        val (db, note) = load(context)
        if (note != null) throw SpeakerDatabaseUnusableException(note)
        val result = change(db)
        save(context, db)
        db to result
    }

    private fun save(context: Context, db: SpeakerDatabase) {
        val f = file(context)
        f.parentFile?.mkdirs()
        writeAtomically(f, SpeakerDatabaseCodec.encode(db))
    }

    fun recordingFile(recordingDir: File) = File(recordingDir, RecordingFiles.SPEAKERS)

    /** The speakers of a recording, or null when there are none or the file is broken. */
    fun loadRecording(recordingDir: File): RecordingSpeakerData? = synchronized(this) {
        val f = recordingFile(recordingDir)
        if (!f.isFile) return null
        runCatching { RecordingSpeakersCodec.decode(f.readText()) }.getOrNull()
    }

    /** The raw `sprecher.tsv` of a recording, or null (for joining recordings, E-033). */
    fun recordingText(recordingDir: File): String? = synchronized(this) {
        recordingFile(recordingDir).takeIf { it.isFile }?.readText()
    }

    /** Runs [block] under the lock of all speaker files (splitting a joined recording writes several at once). */
    fun <T> locked(block: () -> T): T = synchronized(this) { block() }

    /** Saves (or with null removes) the speakers of a recording. */
    fun saveRecording(recordingDir: File, data: RecordingSpeakerData?) = synchronized(this) {
        val f = recordingFile(recordingDir)
        if (data == null) {
            if (f.exists() && !f.delete()) throw IOException("Sprecherdatei konnte nicht gelöscht werden")
        } else {
            writeAtomically(f, RecordingSpeakersCodec.encode(data).encodeToByteArray())
        }
    }

    /**
     * After transcribing a recording (again): saves the [fresh] speakers with the earlier decisions carried over
     * ([RecordingSpeakerData.carryOver]), so a voice is never learned twice from one recording. Without fresh speakers
     * (recognition off or failed) the earlier file stays: its turns are times in the audio and still fit.
     */
    fun saveAfterTranscription(recordingDir: File, fresh: RecordingSpeakerData?) = synchronized(this) {
        if (fresh == null) return@synchronized
        val previous = loadRecording(recordingDir)
        saveRecording(recordingDir, previous?.let { fresh.carryOver(it) } ?: fresh)
    }

    /** Takes back a decision in a recording; the database is not needed for that. */
    fun unassign(recordingDir: File, index: Int) = synchronized(this) {
        val data = loadRecording(recordingDir) ?: throw IOException("Keine Sprecher zu dieser Aufnahme gespeichert")
        saveRecording(recordingDir, SpeakerAssignment.unassign(data, index))
    }

    /** Changes a recording's speakers without the database, e.g. joining two speakers; returns the new speakers. */
    fun changeRecording(recordingDir: File, change: (RecordingSpeakerData) -> RecordingSpeakerData): RecordingSpeakerData =
        synchronized(this) {
            val data = loadRecording(recordingDir) ?: throw IOException("Keine Sprecher zu dieser Aufnahme gespeichert")
            change(data).also { saveRecording(recordingDir, it) }
        }

    /**
     * One decision about a recording's speakers: database and recording file change together under the lock.
     * [change] gets the recording's current speakers and returns the new ones.
     */
    fun <T> updateRecording(
        context: Context,
        recordingDir: File,
        change: (RecordingSpeakerData, SpeakerDatabase) -> Pair<RecordingSpeakerData, T>,
    ): T = synchronized(this) {
        val data = loadRecording(recordingDir) ?: throw IOException("Keine Sprecher zu dieser Aufnahme gespeichert")
        val (_, result) = update(context) { db ->
            val (next, value) = change(data, db)
            saveRecording(recordingDir, next)
            value
        }
        result
    }

    /**
     * "Alle Stimmdaten löschen": every voice print in the database and every embedding kept in a recording.
     * Names, consents and confirmed speakers stay. An unreadable database is deleted instead; then the recordings'
     * confirmations go too, because a new database hands out its IDs again from 1. Speaker files that cannot be
     * read, and leftovers of interrupted writes, are deleted: they may hold embeddings.
     */
    fun deleteAllVoiceData(context: Context, recordingDirs: List<File>, nowMillis: Long) = synchronized(this) {
        val (db, note) = load(context)
        val databaseDeleted = note != null
        if (databaseDeleted) {
            if (!file(context).delete()) throw IOException("Sprecher-Datenbank konnte nicht gelöscht werden")
        } else {
            db.deleteAllVoicePrints(nowMillis)
            save(context, db)
        }
        File(file(context).parentFile, file(context).name + ".tmp").delete()
        for (dir in recordingDirs) {
            val f = recordingFile(dir)
            File(dir, f.name + ".tmp").delete()
            if (!f.exists()) continue
            val data = loadRecording(dir)
            when {
                data == null -> if (!f.delete()) throw IOException("Sprecherdatei konnte nicht gelöscht werden")
                databaseDeleted -> saveRecording(dir, data.cleared())
                data.hasEmbeddings -> saveRecording(dir, data.withoutEmbeddings())
            }
        }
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

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("${target.name} konnte nicht gespeichert werden")
        }
    }
}
