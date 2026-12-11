package de.offscribe.android.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import androidx.core.content.ContextCompat
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import de.offscribe.android.asr.AudioDecoder
import de.offscribe.android.errors.UserErrors
import de.offscribe.core.errors.UserMessages
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.PlaybackSpeed
import de.offscribe.core.audio.Resampler
import de.offscribe.core.audio.Waveform
import de.offscribe.core.audio.WaveformBuilder
import de.offscribe.core.recording.RecordingFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import kotlin.coroutines.coroutineContext
import java.io.RandomAccessFile

data class PlaybackState(
    /** E.g. "Bereite Wiedergabe vor …" while a Plaud recording is decoded. */
    val preparing: String? = null,
    val ready: Boolean = false,
    val playing: Boolean = false,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val error: String? = null,
    /** Loudness over time for the waveform; null until computed after opening (or if that failed). */
    val waveform: Waveform? = null,
    /** Playback speed, one of [PlaybackSpeed.steps]. */
    val speed: Double = 1.0,
)

/**
 * Plays a recording for reading along. WAV (phone recordings) goes straight to MediaPlayer. Ogg Opus from Plaud
 * carries an extra stream that the system player rejects (E-014), so it is decoded once with the app's own
 * decoder into a temporary 16 kHz WAV in the cache, which is deleted on [release]. Nothing leaves the phone.
 */
class RecordingPlayer(context: Context) {
    private val app = context.applicationContext
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private var player: MediaPlayer? = null
    private var temp: File? = null
    private var opened = false
    /** Set by [release]; an [open] still running cleans up after itself. Main thread only. */
    private var released = false
    /** Runs the waveform reading; it lives as long as the player, so a rotation does not cut it off. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }
        .build()

    /** Headphones unplugged: pause instead of continuing out loud on the speaker. */
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }
    private var noisyRegistered = false

    /**
     * Opens [audio] once, positioned at [startSeconds]; later calls (e.g. after a rotation) do nothing.
     * Call on the main thread.
     */
    suspend fun open(audio: File, startSeconds: Double? = null) {
        if (opened || released) return
        if (!audio.isFile) {
            // Plaud original not decrypted yet (or the file is gone): say so instead of MediaPlayer's error code.
            // Not marked as opened, so a later call can still open it once the file is there.
            val plaud = File(audio.parentFile, RecordingFiles.PLAUD_ORIGINAL).isFile
            _state.update { it.copy(preparing = null, error = if (plaud) UserMessages.AUDIO_NOT_READY else UserMessages.AUDIO_MISSING) }
            return
        }
        opened = true
        try {
            // Not cancellable: what is created here must end up in a field, or [release] could not free it.
            val playable = if (isOgg(audio)) {
                _state.update { it.copy(preparing = "Bereite Wiedergabe vor …") }
                withContext(Dispatchers.IO + NonCancellable) { decodeToWav(audio) }.also { temp = it }
            } else {
                audio
            }
            if (released) return cleanUp()
            val mp = withContext(Dispatchers.IO + NonCancellable) {
                MediaPlayer().apply {
                    setAudioAttributes(ATTRIBUTES)
                    setDataSource(playable.path)
                    prepare()
                }
            }
            player = mp
            if (released) return cleanUp()
            mp.setOnCompletionListener {
                stopListening()
                _state.update { s -> s.copy(playing = false, positionSeconds = s.durationSeconds) }
            }
            _state.update { it.copy(preparing = null, ready = true, durationSeconds = mp.duration / 1000.0) }
            startSeconds?.let { seekTo(it, play = false) }
        } catch (e: Exception) {
            if (released) return cleanUp()
            _state.update { it.copy(preparing = null, error = "Wiedergabe nicht möglich: ${UserErrors.describe(e)}") }
            return
        }
        // The player works already; the waveform follows. Without it the bar stays flat but seeking still works.
        val playable = temp ?: audio
        scope.launch {
            try {
                val waveform = withContext(Dispatchers.IO) { readWaveform(playable) }
                if (!released) _state.update { it.copy(waveform = waveform) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Unreadable header or the temp file is gone (screen closed): no waveform, nothing to report.
            }
        }
    }

    /**
     * RMS levels of a PCM 16-bit mono WAV as written by this app (phone recordings, imports and the temporary
     * copy of a Plaud recording all are). Streams the file; an hour (115 MB) takes well under a second.
     */
    private suspend fun readWaveform(wav: File): Waveform? {
        FileInputStream(wav).buffered(1 shl 16).use { input ->
            val header = ByteArray(Pcm16Wav.HEADER_SIZE)
            if (input.readFully(header) < header.size) return null
            val isCanonical = header.decodeToString(0, 4) == "RIFF" && header.decodeToString(8, 12) == "WAVE" &&
                header.decodeToString(36, 40) == "data" && header[20].toInt() == 1 && header[22].toInt() == 1 &&
                header[34].toInt() == 16
            val rate = Pcm16Wav.sampleRate(header)
            if (!isCanonical || rate <= 0) return null
            val builder = WaveformBuilder(rate)
            var left = Pcm16Wav.dataBytes(wav.length())
            val bytes = ByteArray(1 shl 15)
            val samples = FloatArray(bytes.size / 2)
            while (left > 0) {
                coroutineContext.ensureActive()
                if (released) return null
                val n = input.readFully(bytes, minOf(left, bytes.size.toLong()).toInt()) and 1.inv()
                if (n <= 0) break
                for (i in 0 until n / 2) {
                    val v = (bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)
                    samples[i] = v / 32768f
                }
                builder.add(samples, 0, n / 2)
                left -= n
            }
            return builder.build()
        }
    }

    private fun java.io.InputStream.readFully(buffer: ByteArray, length: Int = buffer.size): Int {
        var n = 0
        while (n < length) {
            val r = read(buffer, n, length - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    fun toggle() {
        val mp = player ?: return
        if (mp.isPlaying) pause() else start(mp)
    }

    fun seekTo(seconds: Double, play: Boolean) {
        val mp = player ?: return
        mp.seekTo((seconds * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
        if (play && !mp.isPlaying) start(mp)
        _state.update { it.copy(positionSeconds = seconds, playing = mp.isPlaying) }
    }

    /** Jumps [deltaSeconds] forward (or back, if negative), kept inside the recording. */
    fun skip(deltaSeconds: Double) {
        val mp = player ?: return
        val target = (mp.currentPosition / 1000.0 + deltaSeconds).coerceAtLeast(0.0)
        // getDuration() is -1 when unknown.
        seekTo(if (mp.duration > 0) target.coerceAtMost(mp.duration / 1000.0) else target, play = false)
    }

    /** Switches to the next of [PlaybackSpeed.steps]; takes effect at once while playing, else at the next start. */
    fun cycleSpeed() {
        val speed = PlaybackSpeed.next(_state.value.speed)
        _state.update { it.copy(speed = speed) }
        val mp = player ?: return
        // Setting the speed on a paused MediaPlayer would start it, so only while it plays.
        if (mp.isPlaying) applySpeed(mp)
    }

    /** Sets the chosen speed; some devices or audio routes refuse it, then playback goes on at normal speed. */
    private fun applySpeed(mp: MediaPlayer) {
        val speed = _state.value.speed.toFloat()
        if (speed == mp.playbackParams.speed) return
        try {
            mp.playbackParams = mp.playbackParams.setSpeed(speed)
        } catch (e: RuntimeException) {
            _state.update { it.copy(speed = 1.0, error = "Diese Geschwindigkeit unterstützt das Gerät hier nicht.") }
        }
    }

    fun pause() {
        val mp = player ?: return
        if (mp.isPlaying) mp.pause()
        stopListening()
        _state.update { it.copy(playing = false, positionSeconds = mp.currentPosition / 1000.0) }
    }

    private fun start(mp: MediaPlayer) {
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            _state.update { it.copy(error = "Wiedergabe gerade nicht möglich (z. B. während eines Anrufs).") }
            return
        }
        if (!noisyRegistered) {
            ContextCompat.registerReceiver(app, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            noisyRegistered = true
        }
        if (mp.currentPosition >= mp.duration - 50) mp.seekTo(0)
        // Before start: setting the speed also starts a paused MediaPlayer, so start() follows right away.
        applySpeed(mp)
        mp.start()
        _state.update { it.copy(playing = true, error = null) }
    }

    private fun stopListening() {
        audioManager.abandonAudioFocusRequest(focusRequest)
        if (noisyRegistered) {
            runCatching { app.unregisterReceiver(noisy) }
            noisyRegistered = false
        }
    }

    /** Called a few times a second while playing. */
    fun poll() {
        val mp = player ?: return
        _state.update { it.copy(positionSeconds = mp.currentPosition / 1000.0, playing = mp.isPlaying) }
    }

    fun release() {
        released = true
        scope.cancel()
        cleanUp()
    }

    private fun cleanUp() {
        stopListening()
        player?.release()
        player = null
        temp?.delete()
        temp = null
    }

    private fun isOgg(file: File): Boolean = runCatching {
        file.inputStream().use { input -> ByteArray(4).also { input.read(it) }.decodeToString() == "OggS" }
    }.getOrDefault(false)

    private fun decodeToWav(audio: File): File {
        val dir = File(app.cacheDir, CACHE_DIR).apply { mkdirs() }
        // Leftovers of an earlier session (app ended while playing).
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "${audio.parentFile?.name ?: "aufnahme"}.wav")
        val rate = RecordingFiles.PHONE_SAMPLE_RATE
        var resampler: Resampler? = null
        var dataBytes = 0L
        try {
            RandomAccessFile(out, "rw").use { file ->
                file.setLength(0)
                file.write(Pcm16Wav.header(rate, 0))
                AudioDecoder.decode(app, Uri.fromFile(audio)) { samples, sampleRate ->
                    val r = resampler ?: Resampler(sampleRate, rate).also { resampler = it }
                    val bytes = Pcm16Wav.encode(if (sampleRate == rate) samples else r.process(samples))
                    file.write(bytes)
                    dataBytes += bytes.size
                }
                resampler?.takeIf { it.inputRate != rate }?.flush()?.let {
                    val bytes = Pcm16Wav.encode(it)
                    file.write(bytes)
                    dataBytes += bytes.size
                }
                file.seek(0)
                file.write(Pcm16Wav.header(rate, dataBytes))
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return out
    }

    companion object {
        private const val CACHE_DIR = "wiedergabe"
        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        /** Removes decoded copies left behind (call at app start). */
        fun clearCache(context: Context) {
            File(context.cacheDir, CACHE_DIR).deleteRecursively()
        }
    }
}

/** Keeps the player across rotations; the screen closes it when the user really leaves. */
class PlaybackViewModel(application: Application) : AndroidViewModel(application) {
    private var current: RecordingPlayer? = null

    fun player(): RecordingPlayer = current ?: RecordingPlayer(getApplication()).also { current = it }

    fun close() {
        current?.release()
        current = null
    }

    override fun onCleared() = close()
}
