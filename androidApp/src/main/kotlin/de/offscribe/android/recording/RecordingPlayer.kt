package de.offscribe.android.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import de.offscribe.android.asr.AudioDecoder
import de.offscribe.android.errors.UserErrors
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.Resampler
import de.offscribe.core.recording.RecordingFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

data class PlaybackState(
    /** E.g. "Bereite Wiedergabe vor …" while a Plaud recording is decoded. */
    val preparing: String? = null,
    val ready: Boolean = false,
    val playing: Boolean = false,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val error: String? = null,
)

/**
 * Plays a recording for reading along. WAV (phone recordings) goes straight to MediaPlayer. Ogg Opus from Plaud
 * carries an extra stream that the system player rejects (E-014), so it is decoded once with the app's own
 * decoder into a temporary 16 kHz WAV in the cache, which is deleted on [release]. Nothing leaves the phone.
 */
class RecordingPlayer(context: Context) {
    private val app = context.applicationContext
    private var player: MediaPlayer? = null
    private var temp: File? = null
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    suspend fun open(audio: File) {
        try {
            val playable = if (isOgg(audio)) {
                _state.update { it.copy(preparing = "Bereite Wiedergabe vor …") }
                withContext(Dispatchers.IO) { decodeToWav(audio) }.also { temp = it }
            } else {
                audio
            }
            val mp = withContext(Dispatchers.IO) {
                MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    setDataSource(playable.path)
                    prepare()
                }
            }
            mp.setOnCompletionListener { _state.update { s -> s.copy(playing = false, positionSeconds = s.durationSeconds) } }
            player = mp
            _state.update { it.copy(preparing = null, ready = true, durationSeconds = mp.duration / 1000.0) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(preparing = null, error = "Wiedergabe nicht möglich: ${UserErrors.describe(e)}") }
        }
    }

    fun toggle() {
        val mp = player ?: return
        if (mp.isPlaying) {
            mp.pause()
            _state.update { it.copy(playing = false) }
        } else {
            if (mp.currentPosition >= mp.duration - 50) mp.seekTo(0)
            mp.start()
            _state.update { it.copy(playing = true) }
        }
    }

    fun seekTo(seconds: Double, play: Boolean) {
        val mp = player ?: return
        mp.seekTo((seconds * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
        if (play && !mp.isPlaying) mp.start()
        _state.update { it.copy(positionSeconds = seconds, playing = mp.isPlaying) }
    }

    /** Called a few times a second while playing. */
    fun poll() {
        val mp = player ?: return
        _state.update { it.copy(positionSeconds = mp.currentPosition / 1000.0, playing = mp.isPlaying) }
    }

    fun release() {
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

        /** Removes decoded copies left behind (call at app start). */
        fun clearCache(context: Context) {
            File(context.cacheDir, CACHE_DIR).deleteRecursively()
        }
    }
}
