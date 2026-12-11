package de.offscribe.android.recording

import android.content.Context
import android.net.Uri
import de.offscribe.android.asr.AudioDecoder
import de.offscribe.android.errors.UserErrors
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.Resampler
import de.offscribe.core.errors.StorageCheck
import de.offscribe.core.errors.StorageVerdict
import de.offscribe.core.recording.MergeSource
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingMerge
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.recording.SplitSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.ZonedDateTime

/** A join in progress: its title and how far the audio got (0…1). */
data class JoinState(val title: String, val fraction: Float)

internal class JoinCancelledException : Exception("Verbinden abgebrochen")

/**
 * Joins recordings into one and splits them again (E-033, core [RecordingMerge]). The joined recording is built in
 * the cache and moved into the recordings in one step, so the list never sees half of it. The parts stay untouched.
 */
object RecordingJoiner {
    private const val TEMP_DIR = "verbinden"
    private const val RATE = RecordingMerge.SAMPLE_RATE

    private val _state = MutableStateFlow<JoinState?>(null)
    val state: StateFlow<JoinState?> = _state.asStateFlow()

    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    /** Half-built joins left behind when the app ended while joining. */
    fun clearTemp(context: Context) {
        File(context.cacheDir, TEMP_DIR).deleteRecursively()
    }

    /**
     * Joins [ids] in this order into a new recording titled [title]; runs on the calling (background) thread.
     * Returns the new id and whether it still has to be transcribed (not every part had a transcript).
     */
    fun join(context: Context, ids: List<String>, title: String): Pair<String, Boolean> {
        synchronized(this) {
            check(_state.value == null) { "Es werden schon Aufnahmen verbunden" }
            cancelled = false
            _state.value = JoinState(title, 0f)
        }
        try {
            return build(context, ids, title)
        } finally {
            _state.value = null
        }
    }

    private fun build(context: Context, ids: List<String>, title: String): Pair<String, Boolean> {
        val store = RecordingStore(context)
        val recordings = ids.map { requireNotNull(store.get(it)) { "Eine Aufnahme gibt es nicht mehr" } }
        val hidden = store.hiddenIds()
        RecordingMerge.problem(
            count = recordings.size,
            joined = recordings.any { it.info.source == RecordingSource.JOINED || it.info.id in hidden },
            notReady = recordings.any { (it.plaud != null && it.plaud != PlaudFileState.READY) || !store.audioFile(it.info.id).isFile },
            busy = false,
        )?.let { throw IOException(it) }
        val total = recordings.sumOf { it.durationSeconds }
        (StorageCheck.beforeJoin(UserErrors.freeBytes(context), total) as? StorageVerdict.Blocked)?.let { throw IOException(it.message) }

        val now = ZonedDateTime.now()
        var id: String
        // The random suffix makes a clash with a recording started in the same second unlikely; rule it out.
        do {
            id = RecordingFiles.createId(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        } while (store.dir(id).exists())
        val work = File(File(context.cacheDir, TEMP_DIR), id)
        try {
            work.deleteRecursively()
            if (!work.mkdirs()) throw IOException("Ordner zum Verbinden ließ sich nicht anlegen")
            val counts = writeAudio(context, store, recordings, File(work, RecordingFiles.AUDIO), total)
            val sources = recordings.mapIndexed { i, r ->
                val dir = store.dir(r.info.id)
                fun text(name: String) = File(dir, name).takeIf { it.isFile }?.readText()
                MergeSource(
                    r.info, counts[i], text(RecordingFiles.TRANSCRIPT), text(RecordingFiles.TRANSCRIPT_ORIGINAL),
                    // Under the speaker lock: a decision on the same recording may be saved right now.
                    SpeakerStore.recordingText(dir), text(RecordingFiles.MARKS),
                )
            }
            val result = RecordingMerge.merge(id, title, recordings.minOf { it.info.startedAtMillis }, sources)
            for (f in result.files) f.content?.let { File(work, f.name).writeText(it) }
            if (cancelled) throw JoinCancelledException()
            store.adopt(id, work)
            return id to result.needsTranscription
        } finally {
            work.deleteRecursively()
        }
    }

    /** Writes the parts' audio one after the other as one 16-kHz WAV; returns the samples written per part. */
    private fun writeAudio(context: Context, store: RecordingStore, recordings: List<StoredRecording>, target: File, total: Double): List<Long> {
        val counts = mutableListOf<Long>()
        var dataBytes = 0L
        var checkedAt = 0L
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            out.write(Pcm16Wav.header(RATE, 0))
            fun progress() {
                if (total > 0) _state.update { it?.copy(fraction = (dataBytes / 2.0 / RATE / total).coerceIn(0.0, 1.0).toFloat()) }
                if (cancelled) throw JoinCancelledException()
                if (dataBytes - checkedAt >= SPACE_CHECK_BYTES) {
                    checkedAt = dataBytes
                    if (StorageCheck.mustStopImport(UserErrors.freeBytes(context))) {
                        throw IOException("Verbinden abgebrochen: Der Speicher ist fast voll.")
                    }
                }
            }
            for (r in recordings) {
                val before = dataBytes
                val audio = store.audioFile(r.info.id)
                val wavRate = if (audio.name == RecordingFiles.AUDIO) wavSampleRate(audio) else null
                if (wavRate == RATE) {
                    // Phone recordings and imports are already 16 kHz: copy the samples.
                    RandomAccessFile(audio, "r").use { input ->
                        val bytes = Pcm16Wav.dataBytes(input.length()) and 1L.inv()
                        input.seek(Pcm16Wav.HEADER_SIZE.toLong())
                        val buffer = ByteArray(256 * 1024)
                        var left = bytes
                        while (left > 0) {
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            left -= n
                            dataBytes += n
                            progress()
                        }
                    }
                } else {
                    // Plaud's Ogg Opus (or anything else): decoded like for the transcription, so its times match.
                    var resampler: Resampler? = null
                    fun write(samples: FloatArray) {
                        if (samples.isEmpty()) return
                        val bytes = Pcm16Wav.encode(samples)
                        out.write(bytes)
                        dataBytes += bytes.size
                    }
                    AudioDecoder.decode(context, Uri.fromFile(audio)) { samples, rate ->
                        val rs = resampler?.takeIf { it.inputRate == rate } ?: run {
                            resampler?.let { write(it.flush()) }
                            Resampler(rate, RATE).also { resampler = it }
                        }
                        write(rs.process(samples))
                        progress()
                    }
                    resampler?.let { write(it.flush()) }
                }
                counts += (dataBytes - before) / 2
            }
            if (dataBytes == 0L) throw IOException("Die Aufnahmen enthalten keinen Ton")
            out.seek(0)
            out.write(Pcm16Wav.header(RATE, dataBytes))
            out.fd.sync()
        }
        return counts
    }

    private fun wavSampleRate(file: File): Int? = runCatching {
        val header = ByteArray(Pcm16Wav.HEADER_SIZE)
        RandomAccessFile(file, "r").use { it.readFully(header) }
        Pcm16Wav.sampleRate(header)
    }.getOrNull()

    /**
     * Splits joined recording [id] into its parts again: the user's corrections and speaker decisions go back into
     * the parts ([RecordingMerge.split]), then the joined recording is deleted and the parts show up again.
     */
    fun split(context: Context, id: String) {
        val store = RecordingStore(context)
        val dir = store.dir(id)
        val parts = store.parts(id)
        if (parts.isEmpty()) throw IOException("Die Teile dieser Aufnahme sind nicht lesbar")
        fun text(d: File, name: String) = File(d, name).takeIf { it.isFile }?.readText()
        // The speaker lock keeps a speaker decision from landing between reading and writing.
        SpeakerStore.locked {
            val sources = parts.map { p ->
                val d = store.dir(p.id)
                if (!File(d, RecordingFiles.INFO).isFile) SplitSource.MISSING else
                    SplitSource(text(d, RecordingFiles.TRANSCRIPT), text(d, RecordingFiles.TRANSCRIPT_ORIGINAL), text(d, RecordingFiles.SPEAKERS))
            }
            // Without any part the joined recording is the only copy of the audio: keep it.
            if (sources.all { it.missing }) throw IOException("Die einzelnen Aufnahmen sind nicht mehr da; die verbundene bleibt erhalten")
            val files = RecordingMerge.split(parts, text(dir, RecordingFiles.TRANSCRIPT), text(dir, RecordingFiles.SPEAKERS), sources)
            for ((i, p) in parts.withIndex()) {
                val d = store.dir(p.id)
                // The original first: a crash in between then never loses the recognized version.
                for (f in files[i].sortedBy { it.name != RecordingFiles.TRANSCRIPT_ORIGINAL || it.content == null }) {
                    val content = f.content
                    if (content == null) File(d, f.name).delete() else store.writeReplacing(File(d, f.name), content)
                }
            }
        }
        if (!dir.deleteRecursively()) throw IOException("Die verbundene Aufnahme ließ sich nicht entfernen")
    }

    /** Deletes joined recording [id] and its parts. The joined one goes first: a crash leaves parts, never a gap. */
    fun deleteWithParts(context: Context, id: String) {
        val store = RecordingStore(context)
        val parts = store.parts(id)
        if (!store.delete(id)) throw IOException("Die Aufnahme ließ sich nicht löschen")
        for (p in parts) store.delete(p.id)
    }

    private const val SPACE_CHECK_BYTES = 32L * 1024 * 1024
}
