package de.offscribe.android.asr

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.core.audio.PcmAudio
import de.offscribe.core.audio.WavReader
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
    data class Missing(val files: List<String>) : ModelStatus
    data class Corrupt(val files: List<String>) : ModelStatus
    data object Ready : ModelStatus
}

data class TranscriptionResult(
    val fileName: String,
    val text: String,
    val audioSeconds: Double,
    val loadMillis: Long?,
    val decodeMillis: Long,
    val peakRssMb: Long?,
) {
    val realTimeFactor: Double get() = decodeMillis / 1000.0 / audioSeconds
}

data class TranscriptionTestState(
    val model: ModelStatus = ModelStatus.Checking,
    val busy: String? = null,
    val result: TranscriptionResult? = null,
    val error: String? = null,
)

class TranscriptionTestViewModel(application: Application) : AndroidViewModel(application) {
    val model = AsrModel.FASTCONFORMER_DE
    val modelDir: File = File(application.getExternalFilesDir("models"), model.dirName)

    private val _state = MutableStateFlow(TranscriptionTestState())
    val state: StateFlow<TranscriptionTestState> = _state.asStateFlow()

    // sherpa-onnx recognizers are not thread-safe: every call runs on this single worker.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var speechToText: SpeechToText? = null

    init {
        checkModel()
    }

    fun checkModel() {
        _state.update { it.copy(model = ModelStatus.Checking, error = null) }
        viewModelScope.launch {
            val status = withContext(worker) {
                val missing = model.missingFiles(modelDir)
                when {
                    missing.isNotEmpty() -> ModelStatus.Missing(missing)
                    else -> model.corruptFiles(modelDir).let { if (it.isEmpty()) ModelStatus.Ready else ModelStatus.Corrupt(it) }
                }
            }
            _state.update { it.copy(model = status) }
        }
    }

    fun transcribe(uri: Uri, fileName: String) {
        if (_state.value.busy != null || _state.value.model != ModelStatus.Ready) return
        _state.update { it.copy(busy = "Lese Audio …", error = null) }
        viewModelScope.launch {
            try {
                val result = withContext(worker) { run(uri, fileName) }
                _state.update { it.copy(result = result) }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun run(uri: Uri, fileName: String): TranscriptionResult {
        val resolver = getApplication<Application>().contentResolver
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Datei lässt sich nicht öffnen")
        val audio: PcmAudio = WavReader.read(bytes)

        var loadMillis: Long? = null
        val stt = speechToText ?: run {
            _state.update { it.copy(busy = "Lade Modell …") }
            val start = SystemClock.elapsedRealtime()
            SpeechToText(model, modelDir.absolutePath).also {
                loadMillis = SystemClock.elapsedRealtime() - start
                speechToText = it
            }
        }
        _state.update { it.copy(busy = "Transkribiere ${"%.1f".format(audio.durationSeconds)} s Audio …") }
        val start = SystemClock.elapsedRealtime()
        val text = stt.transcribe(audio)
        val decodeMillis = SystemClock.elapsedRealtime() - start
        return TranscriptionResult(fileName, text, audio.durationSeconds, loadMillis, decodeMillis, peakRssMb())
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
