package de.offscribe.android.asr

import android.app.Application
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.speakers.SpeakerRecognitionResult
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ImportSource
import de.offscribe.core.asr.ModelCheck
import de.offscribe.core.asr.ModelImportException
import de.offscribe.core.asr.ModelInstaller
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.speakers.SpeakerAttribution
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
    /** Null when speaker recognition was off or failed ([speakerError]). */
    val speakers: SpeakerRecognitionResult? = null,
    val speakerError: String? = null,
) {
    val realTimeFactor: Double get() = decodeMillis / 1000.0 / audioSeconds
    val text: String
        get() = speakers?.let { s -> SpeakerAttribution.format(segments, s.diarization.turns) { s.labels[it] } }
            ?: TranscriptFormat.withTimestamps(segments)
}

/** A picked file the user may delete after a successful import (the downloaded ZIP). */
data class ImportedDownload(val uri: Uri, val name: String)

/** Model and import state of the screen. The transcription itself lives in [TranscriptionJob]. */
data class TranscriptionTestState(
    val model: ModelStatus = ModelStatus.Checking,
    val error: String? = null,
    val importedDownloads: List<ImportedDownload> = emptyList(),
    /** Find speakers along with the transcription (E-012). */
    val recognizeSpeakers: Boolean = true,
)

class TranscriptionTestViewModel(application: Application) : AndroidViewModel(application) {
    val model = AsrModelSpec.FASTCONFORMER_DE

    /** Where imports go: app-internal storage, removed with the app. */
    val modelDir: File = File(application.filesDir, "models/${model.id}")

    /** Developer shortcut: `adb push` into the app's external files directory (docs/transkription-test.md). */
    val adbModelDir: File = File(application.getExternalFilesDir("models"), model.id)

    private val _state = MutableStateFlow(TranscriptionTestState())
    val state: StateFlow<TranscriptionTestState> = _state.asStateFlow()

    /** The running or last transcription. It outlives this screen (E-010). */
    val job: StateFlow<TranscriptionJobState?> = TranscriptionJob.state

    // Imports must not race a decode: they share the job's single worker.
    private val worker = TranscriptionJob.worker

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
        if (picked.isEmpty() || TranscriptionJob.isRunning || _state.value.model is ModelStatus.Importing) return
        _state.update { it.copy(model = ModelStatus.Importing(0f), error = null, importedDownloads = emptyList()) }
        viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val sources = picked.map { (uri, name) ->
                ImportSource(name) { resolver.openInputStream(uri) ?: throw ModelImportException("$name lässt sich nicht öffnen") }
            }
            try {
                TranscriptionJob.releaseRecognizer() // the files underneath are about to be replaced
                withContext(worker) {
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

    /** Starts the transcription in [TranscriptionService], so it keeps running when the app is left. */
    fun transcribe(uri: Uri, fileName: String) {
        val ready = _state.value.model as? ModelStatus.Ready ?: return
        val app = getApplication<Application>()
        if (TranscriptionJob.start(app, model, ready.dir, uri, fileName, _state.value.recognizeSpeakers)) {
            _state.update { it.copy(error = null) }
            TranscriptionService.start(app)
        }
    }

    fun cancelTranscription() = TranscriptionJob.cancel()

    fun setRecognizeSpeakers(on: Boolean) = _state.update { it.copy(recognizeSpeakers = on) }

    val deviceDescription: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SUPPORTED_ABIS.first()}, " +
            "${Runtime.getRuntime().availableProcessors()} Kerne, ${SpeechToText.DEFAULT_THREADS} Threads"
}
