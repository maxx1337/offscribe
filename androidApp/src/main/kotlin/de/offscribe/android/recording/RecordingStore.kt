package de.offscribe.android.recording

import android.content.Context
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingInfoCodec
import de.offscribe.core.recording.TranscriptCodec
import de.offscribe.core.recording.TranscriptionStatus
import de.offscribe.core.recording.TranscriptionStatusCodec
import de.offscribe.core.speakers.RecordingSpeakerData
import java.io.File
import java.io.RandomAccessFile

/** A recording in the folder, with what the list shows. */
data class StoredRecording(
    val info: RecordingInfo,
    val durationSeconds: Double,
    /** Null until transcribed. */
    val transcript: List<TranscriptSegment>?,
    /** Recognized speakers (E-015); null when not recognized (old transcript, model missing) or unreadable. */
    val speakers: RecordingSpeakerData? = null,
    /** Set while a transcription runs or after it was cancelled, failed or interrupted. */
    val transcriptionStatus: TranscriptionStatus? = null,
)

/**
 * The recording folder in app-internal storage (layout: [RecordingFiles]). Phone recordings now, Plaud
 * recordings later, in one list. Backups are off for the whole app (`allowBackup=false`), so nothing here
 * leaves the phone.
 */
class RecordingStore(context: Context) {
    val root: File = File(context.applicationContext.filesDir, RecordingFiles.FOLDER)

    fun dir(id: String): File {
        require(RecordingFiles.isValidId(id)) { "Invalid recording id" }
        return File(root, id)
    }

    fun audioFile(id: String) = File(dir(id), RecordingFiles.AUDIO)
    fun transcriptFile(id: String) = File(dir(id), RecordingFiles.TRANSCRIPT)

    /** Creates the folder and its info file; the recorder writes the audio. */
    fun create(info: RecordingInfo): File {
        val dir = dir(info.id)
        check(dir.mkdirs()) { "Ordner für die Aufnahme konnte nicht angelegt werden" }
        File(dir, RecordingFiles.INFO).writeText(RecordingInfoCodec.encode(info))
        return dir
    }

    /**
     * All readable recordings, newest first. [skipId] (the one being recorded) is left out.
     * Repairs WAV headers left behind when the app died while recording.
     */
    fun list(skipId: String? = null): List<StoredRecording> {
        val dirs = root.listFiles { f -> f.isDirectory && RecordingFiles.isValidId(f.name) && f.name != skipId } ?: return emptyList()
        return dirs.mapNotNull { dir -> load(dir) }.sortedByDescending { it.info.startedAtMillis }
    }

    fun get(id: String): StoredRecording? = load(dir(id))

    private fun load(dir: File): StoredRecording? {
        val info = runCatching { RecordingInfoCodec.decode(File(dir, RecordingFiles.INFO).readText()) }.getOrNull() ?: return null
        if (info.id != dir.name) return null
        val audio = File(dir, RecordingFiles.AUDIO)
        if (audio.exists()) repairHeader(audio)
        val transcript = File(dir, RecordingFiles.TRANSCRIPT).takeIf { it.exists() }
            ?.let { runCatching { TranscriptCodec.decode(it.readText()) }.getOrNull() }
        val seconds = if (audio.exists()) Pcm16Wav.durationSeconds(audio.length(), RecordingFiles.PHONE_SAMPLE_RATE) else 0.0
        val speakers = if (transcript != null) SpeakerStore.loadRecording(dir) else null
        val status = File(dir, RecordingFiles.TRANSCRIPTION_STATUS).takeIf { it.exists() }
            ?.let { runCatching { TranscriptionStatusCodec.decode(it.readText()) }.getOrNull() }
        return StoredRecording(info, seconds, transcript, speakers, status)
    }

    private fun repairHeader(audio: File) = runCatching {
        RandomAccessFile(audio, "rw").use { f ->
            val header = ByteArray(Pcm16Wav.HEADER_SIZE)
            if (f.length() < header.size) return@use
            f.readFully(header)
            if (Pcm16Wav.needsRepair(header, f.length())) {
                f.seek(0)
                f.write(Pcm16Wav.header(Pcm16Wav.sampleRate(header), Pcm16Wav.dataBytes(f.length())))
            }
        }
    }

    /** Folders of all recordings, readable or not (for deleting all voice data). */
    fun allDirs(): List<File> =
        root.listFiles { f -> f.isDirectory && RecordingFiles.isValidId(f.name) }?.toList() ?: emptyList()

    fun delete(id: String): Boolean = dir(id).deleteRecursively()
}
