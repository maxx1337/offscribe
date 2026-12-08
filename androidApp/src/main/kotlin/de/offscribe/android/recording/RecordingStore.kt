package de.offscribe.android.recording

import de.offscribe.core.recording.TranscriptionStatusCodec
import de.offscribe.core.recording.TranscriptionStatus
import android.content.Context
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.PlaudAudioHeader
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingInfoCodec
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.recording.TranscriptCodec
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
    /** Plaud recordings only: how far download and conversion got. */
    val plaud: PlaudFileState? = null,
    /** How the last transcription ended when it did not produce a transcript (failed, cancelled, interrupted). */
    val transcriptionStatus: TranscriptionStatus? = null,
)

/** Where a Plaud recording stands on the phone (E-016). */
enum class PlaudFileState {
    /** Partial download; the next sync continues it. */
    INCOMPLETE,
    /** Original downloaded, but `audio.ogg` is missing (conversion failed or was interrupted). */
    NOT_CONVERTED,
    /** `audio.ogg` is there and can be transcribed. */
    READY,
}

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

    /** The audio to transcribe: `audio.ogg` of a Plaud recording, else the phone's `audio.wav`. */
    fun audioFile(id: String): File = File(dir(id), RecordingFiles.PLAUD_AUDIO).takeIf { it.isFile } ?: File(dir(id), RecordingFiles.AUDIO)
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
        val plaud = if (info.source == RecordingSource.PLAUD) plaudState(dir) else null
        val transcript = File(dir, RecordingFiles.TRANSCRIPT).takeIf { it.exists() }
            ?.let { runCatching { TranscriptCodec.decode(it.readText()) }.getOrNull() }
        val seconds = when {
            plaud != null -> plaudDuration(dir)
            audio.exists() -> Pcm16Wav.durationSeconds(audio.length(), RecordingFiles.PHONE_SAMPLE_RATE)
            else -> 0.0
        }
        val speakers = if (transcript != null) SpeakerStore.loadRecording(dir) else null
        return StoredRecording(info, seconds, transcript, speakers, plaud, TranscriptionStatusFile.read(dir))
    }

    private fun plaudState(dir: File): PlaudFileState = when {
        File(dir, RecordingFiles.PLAUD_AUDIO).isFile -> PlaudFileState.READY
        File(dir, RecordingFiles.PLAUD_ORIGINAL).isFile -> PlaudFileState.NOT_CONVERTED
        else -> PlaudFileState.INCOMPLETE
    }

    /** Duration from the recorder's file header (plaintext), without decrypting anything. */
    private fun plaudDuration(dir: File): Double {
        val file = listOf(RecordingFiles.PLAUD_ORIGINAL, RecordingFiles.PLAUD_PARTIAL).map { File(dir, it) }
            .firstOrNull { it.length() >= PlaudAudioHeader.SIZE } ?: return 0.0
        return runCatching {
            val header = ByteArray(PlaudAudioHeader.SIZE)
            RandomAccessFile(file, "r").use { it.readFully(header) }
            PlaudAudioHeader.parse(header).durationSeconds.toDouble()
        }.getOrDefault(0.0)
    }

    /** Folders and info of all Plaud recordings (to find a download again by serial and session). */
    fun allPlaudInfos(): List<Pair<File, RecordingInfo>> = allDirs().mapNotNull { dir ->
        val info = runCatching { RecordingInfoCodec.decode(File(dir, RecordingFiles.INFO).readText()) }.getOrNull()
        if (info != null && info.id == dir.name && info.source == RecordingSource.PLAUD) dir to info else null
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

/** `transkription-status.txt` next to a recording (core: [de.offscribe.core.recording.TranscriptionStatusCodec]). */
object TranscriptionStatusFile {
    fun read(dir: File): TranscriptionStatus? =
        File(dir, RecordingFiles.TRANSCRIPTION_STATUS).takeIf { it.isFile }
            ?.let { runCatching { TranscriptionStatusCodec.decodeOrNull(it.readText()) }.getOrNull() }

    /** null removes the file (transcript saved). */
    fun write(dir: File, status: TranscriptionStatus?) {
        val file = File(dir, RecordingFiles.TRANSCRIPTION_STATUS)
        if (status == null) {
            file.delete()
            return
        }
        val tmp = File(dir, file.name + ".neu")
        tmp.writeText(TranscriptionStatusCodec.encode(status))
        if (!tmp.renameTo(file)) tmp.delete()
    }
}
