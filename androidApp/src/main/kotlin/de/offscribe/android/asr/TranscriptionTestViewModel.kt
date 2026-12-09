package de.offscribe.android.asr

import android.app.Application
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.recording.ReadyModel
import de.offscribe.android.recording.Recordings
import de.offscribe.android.speakers.SpeakerRecognitionResult
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ImportSource
import de.offscribe.core.asr.ModelCheck
import de.offscribe.core.asr.ModelImportException
import de.offscribe.core.asr.ModelInstaller
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.speakers.SpeakerAttribution
import kotlinx.coroutines.Dispatchers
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
    /** Display name of the speech model that produced the result. */
    val modelName: String,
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
    /** The model the app transcribes with (E-022). */
    val selected: AsrModelSpec = AsrModelSpec.DEFAULT,
    /** Ids of the models whose files are there (sizes only; [model] has the full check of the selected one). */
    val installed: Set<String> = emptySet(),
    val model: ModelStatus = ModelStatus.Checking,
    val error: String? = null,
    val importedDownloads: List<ImportedDownload> = emptyList(),
    /** Find speakers along with the transcription (E-013). */
    val recognizeSpeakers: Boolean = true,
)

class TranscriptionTestViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(TranscriptionTestState(selected = AsrModels.selected(application)))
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
            val spec = _state.value.selected
            val (status, installed) = withContext(worker) { currentStatus(spec) to installedIds() }
            _state.update { if (it.selected == spec) it.copy(model = status, installed = installed) else it }
        }
    }

    /**
     * Switches the app to [spec]. The recordings screen checks the new model again before the next transcription;
     * a running transcription finishes with the model it started with.
     */
    fun select(spec: AsrModelSpec) {
        if (spec == _state.value.selected || _state.value.model is ModelStatus.Importing) return
        val app = getApplication<Application>()
        AsrModels.select(app, spec)
        Recordings.model = null
        _state.update { it.copy(selected = spec, importedDownloads = emptyList()) }
        checkModel()
        // Reload the recordings' model in the background, so new recordings are transcribed with this one.
        viewModelScope.launch {
            val ready = withContext(worker) { AsrModels.ready(app) }
            if (ready?.spec == AsrModels.selected(app)) {
                Recordings.model = ready
                withContext(Dispatchers.IO) { Recordings.startNextWaiting(app) }
            }
        }
    }

    /** Deletes the imported files of a model that is not selected (frees up to 480 MB). */
    fun delete(spec: AsrModelSpec) {
        if (spec == _state.value.selected || TranscriptionJob.isRunning) return
        viewModelScope.launch {
            val app = getApplication<Application>()
            val error = withContext(worker) {
                when {
                    AsrModels.internalDir(app, spec).exists() ->
                        if (AsrModels.delete(app, spec)) null else "${spec.displayName} ließ sich nicht ganz löschen"
                    else -> "${spec.displayName} wurde per adb kopiert; bitte dort löschen (${AsrModels.adbDir(app, spec).path})"
                }
            }
            val installed = withContext(worker) { installedIds() }
            _state.update { it.copy(installed = installed, error = error) }
        }
    }

    private fun installedIds(): Set<String> =
        AsrModelSpec.ALL.filter { AsrModels.looksInstalled(getApplication(), it) }.map { it.id }.toSet()

    private fun currentStatus(spec: AsrModelSpec): ModelStatus {
        val app = getApplication<Application>()
        val modelDir = AsrModels.internalDir(app, spec)
        val adbModelDir = AsrModels.adbDir(app, spec)
        val internal = ModelInstaller.check(spec, modelDir)
        if (internal == ModelCheck.Ready) return ModelStatus.Ready(modelDir, copiedByAdb = false)
        if (ModelInstaller.check(spec, adbModelDir) == ModelCheck.Ready) return ModelStatus.Ready(adbModelDir, copiedByAdb = true)
        return when (internal) {
            is ModelCheck.Missing -> ModelStatus.Missing(internal.files)
            is ModelCheck.Corrupt -> ModelStatus.Corrupt(internal.files)
            ModelCheck.Ready -> error("unreachable")
        }
    }

    /**
     * Imports a model from picked files: the ZIP from the download page, or the single model files. The file names
     * say which model it is ([AsrModelSpec.forImportName]); that model becomes the selected one. Otherwise the
     * files go to the selected model.
     */
    fun importModel(picked: List<Pair<Uri, String>>) {
        if (picked.isEmpty() || TranscriptionJob.isRunning || _state.value.model is ModelStatus.Importing) return
        val previous = _state.value.selected
        val detected = picked.mapNotNull { (_, name) -> AsrModelSpec.forImportName(name) }.distinct().singleOrNull()
        // The list shows the detected model at once; the choice is only saved once its import succeeded.
        if (detected != null && detected != previous) _state.update { it.copy(selected = detected) }
        val model = _state.value.selected
        val modelDir = AsrModels.internalDir(getApplication(), model)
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
                _state.update { it.copy(error = "Import fehlgeschlagen: ${de.offscribe.android.errors.UserErrors.describe(e)}") }
            }
            val (status, installed) = withContext(worker) { currentStatus(model) to installedIds() }
            if (status is ModelStatus.Ready) {
                // Complete (new, or an earlier copy the failed import left in place): the app now uses it.
                AsrModels.select(getApplication(), model)
                _state.update { it.copy(model = status, installed = installed) }
                Recordings.model = ReadyModel(model, status.dir)
                withContext(Dispatchers.IO) { Recordings.startNextWaiting(getApplication()) }
            } else if (model != previous) {
                // A failed import must not leave the app on a model that is not there.
                _state.update { it.copy(selected = previous, installed = installed) }
                checkModel()
            } else {
                _state.update { it.copy(model = status, installed = installed) }
            }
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
        if (TranscriptionJob.start(app, _state.value.selected, ready.dir, uri, fileName, _state.value.recognizeSpeakers)) {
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
