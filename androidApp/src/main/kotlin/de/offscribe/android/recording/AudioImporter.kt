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

/** State of the running (or last) import. */
data class ImportState(
    val running: Boolean,
    /** Name of the file being imported (or the last one). */
    val fileName: String = "",
    /** 1-based position of that file and the number of files in this import. */
    val index: Int = 0,
    val count: Int = 0,
    /** Share of the current file converted, when its duration is known. */
    val fraction: Float? = null,
    /** Files imported so far in this run. */
    val imported: Int = 0,
    /** Title of the last imported recording, for the note at the end. */
    val lastTitle: String? = null,
    /** Files that failed, with the reason, shown after the run. */
    val errors: List<String> = emptyList(),
    /** The user cancelled the run. */
    val cancelled: Boolean = false,
)

private class ImportCancelledException : Exception("Import abgebrochen")

/** A reason already worded for the user. */
private class ImportException(message: String) : IOException(message)

/**
 * Imports audio files the user picked or shared to the app (E-021): decodes them with [AudioDecoder] (WAV, MP3,
 * M4A/AAC, Ogg Opus/Vorbis, FLAC, …) into 16 kHz mono PCM 16 bit, the format of phone recordings. Each file is
 * built in `cache/import/<id>/` and moved into the recordings when complete, so an interrupted import leaves no
 * half recording. Owned by the process, not by a screen; files added while one runs are queued.
 *
 * Reads `content://` URIs from the file picker or the share sheet. Nothing goes over the network.
 */
object AudioImporter {
    private const val TEMP_DIR = "import"
    private const val SOURCE = "quelle"
    private const val RATE = RecordingFiles.PHONE_SAMPLE_RATE
    private const val SPACE_CHECK_BYTES = RATE * 2 * 30L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ImportState?>(null)
    val state: StateFlow<ImportState?> = _state.asStateFlow()

    val isRunning: Boolean get() = _state.value?.running == true

    /** Called on the import thread for each finished recording; must return quickly. */
    @Volatile var onImported: ((context: Context, id: String) -> Unit)? = null

    private val queue = ArrayDeque<Uri>()
    @Volatile private var cancelRequested = false

    /**
     * Imports [uris] in order (at most [AudioImport.MAX_FILES] per call); while an import runs they are added to
     * it. Returns how many were accepted.
     */
    fun import(context: Context, uris: List<Uri>): Int {
        val app = context.applicationContext
        // content:// from the picker and the share sheet (MainActivity admits nothing else); file:// for tests.
        val accepted = uris.filter { it.scheme == "content" || it.scheme == "file" }.distinct().take(AudioImport.MAX_FILES)
        if (accepted.isEmpty()) return 0
        synchronized(this) {
            queue.addAll(accepted)
            val current = _state.value
            if (current?.running == true) {
                _state.value = current.copy(count = current.count + accepted.size)
                return accepted.size
            }
            cancelRequested = false
            _state.value = ImportState(running = true, count = accepted.size)
        }
        scope.launch { runQueue(app) }
        return accepted.size
    }

    /** Stops the running import and drops the queued files; what was imported stays. */
    fun cancel() {
        synchronized(this) {
            if (!isRunning) return
            cancelRequested = true
            queue.clear()
        }
    }

    /** The finished run was shown; forget it. */
    fun dismiss() = _state.update { if (it?.running == true) it else null }

    /** Leftovers of an import the process did not finish. Call when nothing runs, e.g. at app start. */
    fun clearTemp(context: Context) {
        if (!isRunning) File(context.cacheDir, TEMP_DIR).deleteRecursively()
    }

    private fun runQueue(context: Context) {
        val store = RecordingStore(context)
        var index = 0
        while (true) {
            val uri = synchronized(this) {
                queue.removeFirstOrNull() ?: run {
                    _state.update { it?.copy(running = false, fraction = null) }
                    null
                }
            } ?: return
            index++
            val name = displayName(context, uri)
            _state.update { it?.copy(fileName = name ?: "Audiodatei", index = index, fraction = null) }
            try {
                val (id, title) = importOne(context, store, uri, name)
                _state.update { it?.copy(imported = it.imported + 1, lastTitle = title) }
                runCatching { onImported?.invoke(context, id) }
            } catch (_: ImportCancelledException) {
                _state.update { it?.copy(cancelled = true) }
            } catch (e: Exception) {
                val reason = describe(e)
                _state.update { it?.copy(errors = it.errors + "${name ?: "Datei"}: $reason") }
            }
        }
    }

    /** Returns id and title of the new recording. */
    private fun importOne(context: Context, store: RecordingStore, uri: Uri, name: String?): Pair<String, String> {
        val duration = durationSeconds(context, uri)
        // The temporary copy of the original needs room too, until the WAV is written.
        val free = UserErrors.freeBytes(context) - (fileSize(context, uri) ?: 0L)
        (StorageCheck.beforeImport(free, duration) as? StorageVerdict.Blocked)?.let {
            throw ImportException(it.message)
        }
        val now = ZonedDateTime.now()
        val id = RecordingFiles.createId(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        val title = AudioImport.title(name, now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute)
        val work = File(File(context.cacheDir, TEMP_DIR), id)
        try {
            work.deleteRecursively()
            if (!work.mkdirs()) throw ImportException("Import-Ordner ließ sich nicht anlegen")
            // A local copy first: the read grant of a shared file can end when the sending app's screen closes,
            // and a decoder reading a local file does not depend on the other app's provider.
            val source = File(work, SOURCE)
            copy(context, uri, source)
            convert(context, Uri.fromFile(source), File(work, RecordingFiles.AUDIO))
            source.delete()
            File(work, RecordingFiles.INFO).writeText(
                RecordingInfoCodec.encode(RecordingInfo(id, RecordingSource.IMPORTED, title, System.currentTimeMillis())),
            )
            store.adopt(id, work)
        } finally {
            work.deleteRecursively()
        }
        return id to title
    }

    private fun copy(context: Context, uri: Uri, target: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        input.use { from ->
            target.outputStream().use { to ->
                val buffer = ByteArray(256 * 1024)
                var copied = 0L
                var checkedAt = 0L
                while (true) {
                    if (cancelRequested) throw ImportCancelledException()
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

    private fun convert(context: Context, uri: Uri, target: File) {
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
                if (cancelRequested) throw ImportCancelledException()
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
            if (cancelRequested) throw ImportCancelledException()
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
