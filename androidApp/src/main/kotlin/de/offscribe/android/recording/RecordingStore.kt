package de.offscribe.android.recording

import de.offscribe.core.recording.withTitle
import de.offscribe.core.recording.TranscriptionStatusCodec
import de.offscribe.core.recording.TranscriptionStatus
import android.content.Context
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.PlaudAudioHeader
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingMarksCodec
import de.offscribe.core.audio.PlaudMarkScanner
import de.offscribe.core.plaud.DeletedPlaudRecordings
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingInfoCodec
import de.offscribe.core.recording.RecordingMerge
import de.offscribe.core.recording.RecordingPart
import de.offscribe.core.recording.RecordingPartsCodec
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
    /** The user corrected the transcript; the recognized version is kept next to it. */
    val edited: Boolean = false,
    /** Plaud and joined recordings: marks set with the recorder's button, ms from the start. */
    val marksMillis: List<Long> = emptyList(),
    /** Joined recordings (E-033): the parts in playing order. */
    val parts: List<JoinedPart> = emptyList(),
)

/** A part of a joined recording, with its title when the part's folder is still there. */
data class JoinedPart(val part: RecordingPart, val title: String?, val startedAtMillis: Long?)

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

    /** The audio to transcribe: `audio.ogg` of a Plaud recording, else `audio.wav` (phone recordings and imports). */
    fun audioFile(id: String): File = File(dir(id), RecordingFiles.PLAUD_AUDIO).takeIf { it.isFile } ?: File(dir(id), RecordingFiles.AUDIO)
    fun transcriptFile(id: String) = File(dir(id), RecordingFiles.TRANSCRIPT)

    /** Saves the user's corrections; the first one keeps the recognized version (TRANSCRIPT_ORIGINAL). */
    fun saveEditedTranscript(id: String, segments: List<TranscriptSegment>) {
        val dir = dir(id)
        val current = File(dir, RecordingFiles.TRANSCRIPT)
        val original = File(dir, RecordingFiles.TRANSCRIPT_ORIGINAL)
        check(current.isFile) { "Kein Transkript zum Bearbeiten" }
        if (!original.isFile) writeReplacing(original, current.readText())
        writeReplacing(current, TranscriptCodec.encode(segments))
    }

    /** Back to the recognized version; the corrections are dropped. */
    fun restoreOriginalTranscript(id: String) {
        val dir = dir(id)
        val original = File(dir, RecordingFiles.TRANSCRIPT_ORIGINAL)
        if (!original.isFile) return
        check(original.renameTo(File(dir, RecordingFiles.TRANSCRIPT))) { "Originalfassung konnte nicht wiederhergestellt werden" }
    }

    /** New title in `info.txt` (written next to it and renamed, so a crash never leaves a broken file). */
    fun rename(id: String, title: String) {
        val file = File(dir(id), RecordingFiles.INFO)
        val info = RecordingInfoCodec.decode(file.readText())
        writeReplacing(file, RecordingInfoCodec.encode(info.withTitle(title)))
    }

    internal fun writeReplacing(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".neu")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw java.io.IOException("${file.name} konnte nicht gespeichert werden")
        }
    }

    /** Creates the folder and its info file; the recorder writes the audio. */
    fun create(info: RecordingInfo): File {
        val dir = dir(info.id)
        check(dir.mkdirs()) { "Ordner für die Aufnahme konnte nicht angelegt werden" }
        File(dir, RecordingFiles.INFO).writeText(RecordingInfoCodec.encode(info))
        return dir
    }

    /**
     * Moves the finished folder [prepared] (info and audio, built by [AudioImporter]) into the recordings as [id].
     * One rename, so the list never sees half an import.
     */
    fun adopt(id: String, prepared: File) {
        val dir = dir(id)
        root.mkdirs()
        if (dir.exists()) throw java.io.IOException("Aufnahme $id gibt es schon")
        if (!prepared.renameTo(dir)) throw java.io.IOException("Import ließ sich nicht ablegen")
    }

    /**
     * All readable recordings, newest first. [skipId] (the one being recorded) is left out, and so are the parts of
     * joined recordings (E-033): they show inside the joined recording until it is split.
     * Repairs WAV headers left behind when the app died while recording.
     */
    fun list(skipId: String? = null): List<StoredRecording> {
        val dirs = root.listFiles { f -> f.isDirectory && RecordingFiles.isValidId(f.name) && f.name != skipId } ?: return emptyList()
        val all = dirs.mapNotNull { dir -> load(dir, scanMarks = true) }
        val byId = all.associateBy { it.info.id }
        val hidden = all.flatMap { r -> r.parts.map { it.part.id } }.toSet()
        return all.filter { it.info.id !in hidden }
            .map { r -> if (r.parts.isEmpty()) r else r.copy(parts = r.parts.map { p -> p.withInfo(byId[p.part.id]?.info) }) }
            .sortedByDescending { it.info.startedAtMillis }
    }

    /** One recording; does not scan `audio.ogg` for missing marks (may run on the main thread), [list] does. */
    fun get(id: String): StoredRecording? = load(dir(id), scanMarks = false)?.let { r ->
        if (r.parts.isEmpty()) r else r.copy(parts = r.parts.map { p -> p.withInfo(info(p.part.id)) })
    }

    private fun JoinedPart.withInfo(info: RecordingInfo?) = copy(title = info?.title, startedAtMillis = info?.startedAtMillis)

    /** The info of recording [id], or null when it is gone or unreadable. */
    fun info(id: String): RecordingInfo? =
        runCatching { RecordingInfoCodec.decode(File(dir(id), RecordingFiles.INFO).readText()) }.getOrNull()?.takeIf { it.id == id }

    /** The parts of joined recording [id] from `teile.txt`; empty for any other recording. */
    fun parts(id: String): List<RecordingPart> = partsOf(dir(id))

    private fun partsOf(dir: File): List<RecordingPart> =
        File(dir, RecordingFiles.PARTS).takeIf { it.isFile }?.let { RecordingPartsCodec.decodeOrNull(it.readText()) }.orEmpty()

    /** Ids of all recordings that are parts of a joined recording (hidden from the list). */
    fun hiddenIds(): Set<String> = RecordingMerge.hiddenIds(
        allDirs().mapNotNull { File(it, RecordingFiles.PARTS).takeIf { f -> f.isFile }?.readText() },
    )

    private fun load(dir: File, scanMarks: Boolean): StoredRecording? {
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
        return StoredRecording(
            info, seconds, transcript, speakers, plaud, TranscriptionStatusFile.read(dir),
            edited = transcript != null && File(dir, RecordingFiles.TRANSCRIPT_ORIGINAL).isFile,
            marksMillis = when {
                plaud == PlaudFileState.READY -> plaudMarks(dir, scanMarks)
                info.source == RecordingSource.JOINED -> storedMarks(dir)
                else -> emptyList()
            },
            parts = if (info.source == RecordingSource.JOINED) partsOf(dir).map { JoinedPart(it, null, null) } else emptyList(),
        )
    }

    private fun storedMarks(dir: File): List<Long> =
        File(dir, RecordingFiles.MARKS).takeIf { it.isFile }?.let { runCatching { RecordingMarksCodec.decodeOrNull(it.readText()) }.getOrNull() }.orEmpty()

    /**
     * Marks of a converted Plaud recording. Recordings converted before marks were known have no file yet: scan
     * `audio.ogg` once and store the result (an empty list too).
     */
    private fun plaudMarks(dir: File, scan: Boolean): List<Long> {
        val file = File(dir, RecordingFiles.MARKS)
        if (file.isFile) runCatching { RecordingMarksCodec.decodeOrNull(file.readText()) }.getOrNull()?.let { return it }
        if (!scan) return emptyList()
        val marks = runCatching {
            val scanner = PlaudMarkScanner()
            File(dir, RecordingFiles.PLAUD_AUDIO).inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    scanner.feed(buffer.copyOf(n))
                }
            }
            scanner.marksMillis
        }.getOrNull() ?: return emptyList()
        runCatching { writeMarks(dir, marks) }
        return marks
    }

    companion object {
        /** Several stores (recordings, Plaud) share the list of deleted Plaud recordings. */
        private val DELETED_LOCK = Any()

        /** `markierungen.txt`, written to a temporary file and renamed, so a reader never sees half of it. */
        fun writeMarks(dir: File, marks: List<Long>) {
            val part = File(dir, RecordingFiles.MARKS + ".neu")
            part.writeText(RecordingMarksCodec.encode(marks))
            check(part.renameTo(File(dir, RecordingFiles.MARKS))) { "markierungen.txt konnte nicht gespeichert werden" }
        }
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

    /**
     * Deletes the recording's folder. A Plaud recording is remembered as deleted ([DeletedPlaudRecordings]), so
     * automatic transfer does not load it from the recorder again (E-025, Nachtrag 2026-12-12).
     */
    fun delete(id: String): Boolean {
        val info = info(id)
        val dir = dir(id)
        val ok = dir.deleteRecursively()
        val serial = info?.plaudSerial
        val sessionId = info?.plaudSessionId
        if (!dir.exists() && info?.source == RecordingSource.PLAUD && serial != null && sessionId != null) {
            runCatching { updateDeletedPlaud { it.adding(serial, sessionId) } }
        }
        return ok
    }

    /** Plaud recordings the user deleted here (automatic transfer skips them). */
    fun deletedPlaud(): DeletedPlaudRecordings = synchronized(DELETED_LOCK) {
        val file = File(root, DeletedPlaudRecordings.FILE)
        DeletedPlaudRecordings.decode(runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull())
    }

    /** Changes the list of deleted Plaud recordings (written next to it and renamed). */
    fun updateDeletedPlaud(change: (DeletedPlaudRecordings) -> DeletedPlaudRecordings) = synchronized(DELETED_LOCK) {
        val current = deletedPlaud()
        val next = change(current)
        if (next == current) return@synchronized
        root.mkdirs()
        writeReplacing(File(root, DeletedPlaudRecordings.FILE), next.encode())
    }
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
