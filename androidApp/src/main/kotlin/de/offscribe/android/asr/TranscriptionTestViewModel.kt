package de.offscribe.android.asr

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ImportSource
import de.offscribe.core.asr.ModelCheck
import de.offscribe.core.asr.ModelImportException
import de.offscribe.core.asr.ModelInstaller
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface ModelStatus {
    data object Checking : ModelStatus
    data class Importing(val fraction: Float) : ModelStatus
    data class Missing(val files: List<String>) : ModelStatus
    data class Corrupt(val files: List<String>) : ModelStatus
    data class Ready(val dir: File, val copiedByAdb: Boolean) : ModelStatus
}

data class TranscriptionResult(
    val fileName: String,
    val segments: List<TranscriptSegment>,
    val audioSeconds: Double,
    val loadMillis: Long?,
    val decodeMillis: Long,
    val peakRssMb: Long?,
) {
    val realTimeFactor: Double get() = decodeMillis / 1000.0 / audioSeconds
    val text: String get() = TranscriptFormat.withTimestamps(segments)
}

/** A picked file the user may delete after a successful import (the downloaded ZIP). */
data class ImportedDownload(val uri: Uri, val name: String)

data class TranscriptionTestState(
    val model: ModelStatus = ModelStatus.Checking,
    val busy: String? = null,
    val result: TranscriptionResult? = null,
    /** Pieces recognized so far while a long recording is being transcribed. */
    val partial: List<TranscriptSegment> = emptyList(),
    val error: String? = null,
    val importedDownloads: List<ImportedDownload> = emptyList(),
)

class TranscriptionTestViewModel(application: Application) : AndroidViewModel(application) {
    val model = AsrModelSpec.FASTCONFORMER_DE

    /** Where imports go: app-internal storage, removed with the app. */
    val modelDir: File = File(application.filesDir, "models/${model.id}")

    /** Developer shortcut: `adb push` into the app's external files directory (docs/transkription-test.md). */
    val adbModelDir: File = File(application.getExternalFilesDir("models"), model.id)

    private val _state = MutableStateFlow(TranscriptionTestState())
    val state: StateFlow<TranscriptionTestState> = _state.asStateFlow()

    // sherpa-onnx recognizers are not thread-safe, and imports must not race a decode: one worker for both.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var speechToText: SpeechToText? = null

    init {
        checkModel()
    }

    fun checkModel() {
        _state.update { it.copy(model = ModelStatus.Checking, error = null) }
        viewModelScope.launch {
            val status = withContext(worker) { currentStatus() }
            _state.update { it.copy(model = status) }
        }
    }

    private fun currentStatus(): ModelStatus {
        val internal = ModelInstaller.check(model, modelDir)
        if (internal == ModelCheck.Ready) return ModelStatus.Ready(modelDir, copiedByAdb = false)
        if (ModelInstaller.check(model, adbModelDir) == ModelCheck.Ready) return ModelStatus.Ready(adbModelDir, copiedByAdb = true)
        return when (internal) {
            is ModelCheck.Missing -> ModelStatus.Missing(internal.files)
            is ModelCheck.Corrupt -> ModelStatus.Corrupt(internal.files)
            ModelCheck.Ready -> error("unreachable")
        }
    }

    /** Imports the model from picked files: the ZIP from the download page, or the single model files. */
    fun importModel(picked: List<Pair<Uri, String>>) {
        if (picked.isEmpty() || _state.value.busy != null || _state.value.model is ModelStatus.Importing) return
        _state.update { it.copy(model = ModelStatus.Importing(0f), error = null, importedDownloads = emptyList()) }
        viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val sources = picked.map { (uri, name) ->
                ImportSource(name) { resolver.openInputStream(uri) ?: throw ModelImportException("$name lässt sich nicht öffnen") }
            }
            try {
                withContext(worker) {
                    speechToText?.close() // the files underneath are about to be replaced
                    speechToText = null
                    var lastReported = -1
                    ModelInstaller.install(model, sources, modelDir) { written, total ->
                        val percent = (written * 100 / total).toInt()
                        if (percent != lastReported) {
                            lastReported = percent
                            _state.update { it.copy(model = ModelStatus.Importing(percent / 100f)) }
                        }
                    }
                }
                val deletable = picked.filter { (uri, _) -> isDeletable(uri) }.map { (uri, name) -> ImportedDownload(uri, name) }
                _state.update { it.copy(importedDownloads = deletable) }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Import fehlgeschlagen: ${e.message ?: e}") }
            }
            val status = withContext(worker) { currentStatus() }
            _state.update { it.copy(model = status) }
        }
    }

    private fun isDeletable(uri: Uri): Boolean = runCatching {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)
            ?.use { c -> c.moveToFirst() && (c.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0 } == true
    }.getOrDefault(false)

    /** Deletes the downloaded files the model was imported from (the copy in the app stays). */
    fun deleteImportedDownloads() {
        val downloads = _state.value.importedDownloads
        val resolver = getApplication<Application>().contentResolver
        val failed = downloads.filterNot { runCatching { DocumentsContract.deleteDocument(resolver, it.uri) }.getOrDefault(false) }
        _state.update {
            it.copy(
                importedDownloads = emptyList(),
                error = if (failed.isEmpty()) null else "Konnte nicht löschen: ${failed.joinToString { d -> d.name }}",
            )
        }
    }

    fun dismissImportedDownloads() = _state.update { it.copy(importedDownloads = emptyList()) }

    fun transcribe(uri: Uri, fileName: String) {
        val ready = _state.value.model as? ModelStatus.Ready ?: return
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = "Lese Audio …", error = null, result = null, partial = emptyList()) }
        viewModelScope.launch {
            try {
                val result = withContext(worker) { run(uri, fileName, ready.dir) }
                _state.update { it.copy(result = result, partial = emptyList()) }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun run(uri: Uri, fileName: String, dir: File): TranscriptionResult {
        val app = getApplication<Application>()
        var loadMillis: Long? = null
        val stt = speechToText ?: run {
            _state.update { it.copy(busy = "Lade Modell …") }
            val start = SystemClock.elapsedRealtime()
            SpeechToText(model, dir.absolutePath).also {
                loadMillis = SystemClock.elapsedRealtime() - start
                speechToText = it
            }
        }
        // Long recordings: decode, resample and cut at pauses piece by piece (LongFormTranscriber), no length limit.
        val start = SystemClock.elapsedRealtime()
        var lastPercent = -1
        val (segments, seconds) = LongFormTranscriber(app.assets, stt) { segment ->
            _state.update { it.copy(partial = it.partial + segment) }
        }.use { transcriber ->
            AudioDecoder.decode(
                app,
                uri,
                onProgress = { fraction ->
                    val percent = (fraction * 100).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        _state.update { it.copy(busy = "Transkribiere … $percent % (${"%.0f".format(transcriber.seconds)} s Audio)") }
                    }
                },
                onChunk = transcriber::accept,
            )
            _state.update { it.copy(busy = "Transkribiere letzten Abschnitt …") }
            val pieces = transcriber.finish()
            if (transcriber.totalSamples == 0L) throw AudioDecodeException("Die Audiodatei ist leer")
            pieces to transcriber.seconds
        }
        val decodeMillis = SystemClock.elapsedRealtime() - start
        return TranscriptionResult(fileName, segments, seconds, loadMillis, decodeMillis, peakRssMb())
    }

    /** Peak resident memory of the app process (VmHWM), the figure the benchmark reports as "Peak RSS". */
    private fun peakRssMb(): Long? = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }
            .filter(Char::isDigit).toLong() / 1024
    }.getOrNull()

    val deviceDescription: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SUPPORTED_ABIS.first()}, " +
            "${Runtime.getRuntime().availableProcessors()} Kerne, ${SpeechToText.DEFAULT_THREADS} Threads"

    override fun onCleared() {
        val stt = speechToText ?: return
        speechToText = null
        // viewModelScope is already cancelled here. Queue the release on the single worker, after any running decode.
        CoroutineScope(worker).launch { stt.close() }
    }
}
