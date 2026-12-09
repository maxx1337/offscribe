package de.offscribe.android.recording

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import de.offscribe.android.asr.AudioDecodeException
import de.offscribe.android.asr.AudioDecoder
import de.offscribe.android.errors.UserErrors
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.Resampler
import de.offscribe.core.errors.StorageCheck
import de.offscribe.core.errors.StorageVerdict
import de.offscribe.core.recording.AudioImport
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingInfoCodec
import de.offscribe.core.recording.RecordingSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.ZonedDateTime
import java.util.UUID

/** State of the running (or a finished) import run. */
data class ImportState(
    val running: Boolean,
    /** Name of the file being converted (or the last one). */
    val fileName: String = "",
    /** 1-based position of that file and the number of files in this run. */
    val index: Int = 0,
    val count: Int = 0,
    /** Share of the current file converted, when its duration is known. */
    val fraction: Float? = null,
    /** Files imported so far in this run. */
    val imported: Int = 0,
    /** Title of the last imported recording, for the note at the end. */
    val lastTitle: String? = null,
    /** Id of the last imported recording, to open it after a single import. */
    val lastId: String? = null,
    /** Files that failed, with the reason, shown after the run. */
    val errors: List<String> = emptyList(),
    /** Files left out because one share or pick had more than [AudioImport.MAX_FILES]. */
    val skipped: Int = 0,
    /** The user cancelled the run. */
    val cancelled: Boolean = false,
)

private class ImportCancelledException : Exception("Import abgebrochen")

/** A reason already worded for the user. */
private class ImportException(message: String) : IOException(message)

/**
 * Imports audio files the user picked or shared to the app (E-021): decodes them with [AudioDecoder] (WAV, MP3,
 * M4A/AAC, Ogg Opus/Vorbis, FLAC, …) into 16 kHz mono PCM 16 bit, the format of phone recordings. Owned by the
 * process, not by a screen.
 *
 * Two steps: every file is first copied into `cache/import/` right away (the read grant of a shared file can end
 * with the receiving screen), then converted one after the other. Each recording is built in
 * `cache/import/<id>/` and moved into the recordings when complete, so an interrupted import leaves no half
 * recording. Cancelling bumps a generation number; work of an older generation is dropped.
 *
 * Reads `content://` URIs from the file picker or the share sheet. Nothing goes over the network.
 */
object AudioImporter {
    private const val TEMP_DIR = "import"
    private const val RATE = RecordingFiles.PHONE_SAMPLE_RATE
    private const val SPACE_CHECK_BYTES = RATE * 2 * 30L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val copier = Dispatchers.IO.limitedParallelism(1)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val converter = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow<ImportState?>(null)
    /** The running run; null when nothing runs. Finished runs go to [finished]. */
    val state: StateFlow<ImportState?> = _state.asStateFlow()

    private val _finished = MutableStateFlow<List<ImportState>>(emptyList())
    /** Finished runs not yet shown, oldest first; [takeFinished] empties it. */
    val finished: StateFlow<List<ImportState>> = _finished.asStateFlow()

    val isRunning: Boolean get() = _state.value != null

    /** Called on the import thread for each finished recording; must return quickly. */
    @Volatile var onImported: ((context: Context, id: String) -> Unit)? = null

    /** A copied file waiting to be converted, or the reason it could not be copied. */
    private class Staged(val name: String?, val file: File?, val error: String?, val generation: Int)

    // Guarded by `this`.
    private var generation = 0
    private var pending = 0
    private val staged = ArrayDeque<Staged>()
    private var converting = false

    /**
     * Imports [uris] in order (at most [AudioImport.MAX_FILES] per call; the rest is counted as skipped); while
     * an import runs they join it. Returns how many were accepted.
     */
    fun import(context: Context, uris: List<Uri>): Int {
        val app = context.applicationContext
        // content:// from the picker and the share sheet (MainActivity admits nothing else); file:// for tests.
        val usable = uris.filter { it.scheme == "content" || it.scheme == "file" }.distinct()
        val accepted = usable.take(AudioImport.MAX_FILES)
        val skipped = usable.size - accepted.size
        if (accepted.isEmpty()) return 0
        val gen = synchronized(this) {
            val current = _state.value
            _state.value = current?.copy(count = current.count + accepted.size, skipped = current.skipped + skipped)
                ?: ImportState(running = true, count = accepted.size, skipped = skipped)
            pending += accepted.size
            generation
        }
        for (uri in accepted) scope.launch(copier) { stage(app, uri, gen) }
        return accepted.size
    }

    /** Stops the running import and drops the files not converted yet; what was imported stays. */
    fun cancel() {
        val dropped = synchronized(this) {
            if (!isRunning) return
            generation++
            _state.update { it?.copy(cancelled = true) }
            staged.toList().also { staged.clear() }
        }
        dropped.forEach { it.file?.delete() }
        repeat(dropped.size) { finishOne() }
    }

    /** Returns the finished runs not yet shown and forgets them. */
    fun takeFinished(): List<ImportState> = synchronized(this) { _finished.value.also { _finished.value = emptyList() } }

    /** Leftovers of an import the process did not finish. Call when nothing runs, e.g. at app start. */
    fun clearTemp(context: Context) {
        synchronized(this) { if (isRunning) return }
        File(context.cacheDir, TEMP_DIR).deleteRecursively()
    }

    private fun cancelled(gen: Int) = synchronized(this) { gen != generation }

    /** Step 1: a local copy, while the read grant holds. */
    private fun stage(context: Context, uri: Uri, gen: Int) {
        if (cancelled(gen)) return finishOne()
        val name = displayName(context, uri)
        val file = File(File(context.cacheDir, TEMP_DIR), "quelle-${UUID.randomUUID()}")
        val item = try {
            // The copy and the converted WAV need room at the same time.
            val free = UserErrors.freeBytes(context) - (fileSize(context, uri) ?: 0L)
            (StorageCheck.beforeImport(free, durationSeconds(context, uri)) as? StorageVerdict.Blocked)?.let {
                throw ImportException(it.message)
            }
            file.parentFile?.mkdirs()
            copy(context, uri, file, gen)
            Staged(name, file, null, gen)
        } catch (_: ImportCancelledException) {
            file.delete()
            return finishOne()
        } catch (e: Exception) {
            file.delete()
            Staged(name, null, describe(e), gen)
        }
        val startConverter = synchronized(this) {
            if (gen != generation) {
                item.file?.delete()
                null
            } else {
                staged.addLast(item)
                (!converting).also { converting = true }
            }
        }
        when (startConverter) {
            null -> finishOne()
            true -> scope.launch(converter) { convertAll(context) }
            false -> Unit
        }
    }

    /** Step 2: one file after the other. */
    private fun convertAll(context: Context) {
        val store = RecordingStore(context)
        while (true) {
            val item = synchronized(this) {
                staged.removeFirstOrNull() ?: run {
                    converting = false
                    null
                }
            } ?: return
            val label = item.name ?: "Audiodatei"
            _state.update { it?.copy(fileName = label, index = it.index + 1, fraction = null) }
            try {
                val file = item.file
                if (file == null) {
                    _state.update { it?.copy(errors = it.errors + "$label: ${item.error}") }
                } else {
                    val (id, title) = importOne(context, store, file, item.name, item.generation)
                    _state.update { it?.copy(imported = it.imported + 1, lastTitle = title, lastId = id) }
                    // The follow-up (transcription) must not turn a finished import into an error.
                    try {
                        onImported?.invoke(context, id)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: ImportCancelledException) {
                // Reported once as "cancelled" for the run.
            } catch (e: Exception) {
                _state.update { it?.copy(errors = it.errors + "$label: ${describe(e)}") }
            } finally {
                item.file?.delete()
                finishOne()
            }
        }
    }

    /** One accepted file is done (imported, failed or dropped); the run ends with the last one. */
    private fun finishOne() = synchronized(this) {
        pending--
        if (pending <= 0) {
            pending = 0
            _state.value?.let { _finished.value = _finished.value + it.copy(running = false, fraction = null) }
            _state.value = null
        }
    }

    /** Returns id and title of the new recording. */
    private fun importOne(context: Context, store: RecordingStore, source: File, name: String?, gen: Int): Pair<String, String> {
        val now = ZonedDateTime.now()
        val id = RecordingFiles.createId(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        val title = AudioImport.title(name, now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute)
        val work = File(File(context.cacheDir, TEMP_DIR), id)
        try {
            work.deleteRecursively()
            if (!work.mkdirs()) throw ImportException("Import-Ordner ließ sich nicht anlegen")
            convert(context, Uri.fromFile(source), File(work, RecordingFiles.AUDIO), gen)
            File(work, RecordingFiles.INFO).writeText(
                RecordingInfoCodec.encode(RecordingInfo(id, RecordingSource.IMPORTED, title, System.currentTimeMillis())),
            )
            if (cancelled(gen)) throw ImportCancelledException()
            store.adopt(id, work)
        } finally {
            work.deleteRecursively()
        }
        return id to title
    }

    private fun copy(context: Context, uri: Uri, target: File, gen: Int) {
        val input = context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        input.use { from ->
            target.outputStream().use { to ->
                val buffer = ByteArray(256 * 1024)
                var copied = 0L
                var checkedAt = 0L
                while (true) {
                    if (cancelled(gen)) throw ImportCancelledException()
                    val n = from.read(buffer)
                    if (n < 0) break
                    to.write(buffer, 0, n)
                    copied += n
                    if (copied - checkedAt >= SPACE_CHECK_BYTES) {
                        checkedAt = copied
                        if (StorageCheck.mustStopImport(UserErrors.freeBytes(context))) {
                            throw ImportException("Import abgebrochen: Der Speicher ist fast voll.")
                        }
                    }
                }
            }
        }
    }

    private fun convert(context: Context, uri: Uri, target: File, gen: Int) {
        var dataBytes = 0L
        var spaceCheckedAt = 0L
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            out.write(Pcm16Wav.header(RATE, 0))
            var resampler: Resampler? = null
            fun write(samples: FloatArray) {
                if (samples.isEmpty()) return
                val bytes = Pcm16Wav.encode(samples)
                out.write(bytes)
                dataBytes += bytes.size
            }
            AudioDecoder.decode(
                context, uri,
                onProgress = { fraction -> _state.update { it?.copy(fraction = fraction.toFloat()) } },
            ) { samples, rate ->
                if (cancelled(gen)) throw ImportCancelledException()
                val r = resampler?.takeIf { it.inputRate == rate } ?: run {
                    // A rate change in the middle of a file (rare): finish the old converter first.
                    resampler?.let { write(it.flush()) }
                    Resampler(rate, RATE).also { resampler = it }
                }
                write(r.process(samples))
                if (dataBytes - spaceCheckedAt >= SPACE_CHECK_BYTES) {
                    spaceCheckedAt = dataBytes
                    if (StorageCheck.mustStopImport(UserErrors.freeBytes(context))) {
                        throw ImportException("Import abgebrochen: Der Speicher ist fast voll.")
                    }
                }
            }
            resampler?.let { write(it.flush()) }
            if (cancelled(gen)) throw ImportCancelledException()
            if (dataBytes == 0L) throw ImportException("Die Datei enthält keinen Ton")
            out.seek(0)
            out.write(Pcm16Wav.header(RATE, dataBytes))
            out.fd.sync()
        }
    }

    private fun describe(e: Exception): String = when {
        e is ImportException || e is AudioDecodeException -> e.message ?: UserErrors.describe(e)
        UserErrors.isStorageFull(e) -> UserErrors.describe(e)
        e is SecurityException || e is java.io.FileNotFoundException -> "Die Datei lässt sich nicht lesen (kein Zugriff oder nicht mehr vorhanden)"
        // MediaExtractor and MediaCodec report unknown or broken files this way.
        e is IOException || e is IllegalArgumentException || e is IllegalStateException ->
            "Keine lesbare Audiodatei (Format nicht unterstützt oder Datei beschädigt)"
        else -> UserErrors.describe(e)
    }

    private fun displayName(context: Context, uri: Uri): String? = if (uri.scheme == "file") uri.lastPathSegment else runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()

    private fun fileSize(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it >= 0 } else null
        }
    }.getOrNull()

    /** Duration from the file's metadata, for the storage check; null when the file does not say. */
    private fun durationSeconds(context: Context, uri: Uri): Double? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }?.let { it / 1000.0 }
        } finally {
            retriever.release()
        }
    }.getOrNull()
}
