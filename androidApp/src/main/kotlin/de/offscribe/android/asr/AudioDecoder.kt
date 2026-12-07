package de.offscribe.android.asr

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

class AudioDecodeException(message: String) : Exception(message)

/**
 * Decodes any audio file Android can read (WAV, MP3, M4A/AAC, Ogg/Opus, FLAC, …) piece by piece, so a recording
 * of an hour never has to be in memory as a whole. Channels are mixed down to mono.
 */
object AudioDecoder {
    private const val TIMEOUT_US = 10_000L

    /**
     * Calls [onChunk] with mono samples in [-1, 1] and their sample rate, in order.
     * [onProgress] gets the decoded share of the file (0…1) when the duration is known.
     */
    fun decode(
        context: Context,
        uri: Uri,
        onProgress: (Double) -> Unit = {},
        onChunk: (samples: FloatArray, sampleRate: Int) -> Unit,
    ) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw AudioDecodeException("Die Datei enthält keine Tonspur")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
            val codec = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                throw AudioDecodeException("Audioformat $mime wird nicht unterstützt")
            }
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var encoding = AudioFormat.ENCODING_PCM_16BIT
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (!inputDone) {
                        val index = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (index >= 0) {
                            val buffer = codec.getInputBuffer(index)!!
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val out = codec.outputFormat
                        channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sampleRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        encoding = if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            out.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                    } else if (index >= 0) {
                        if (info.size > 0) {
                            val buffer = codec.getOutputBuffer(index)!!
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            onChunk(toMono(buffer.slice().order(ByteOrder.nativeOrder()), channels, encoding), sampleRate)
                            if (durationUs > 0) onProgress((info.presentationTimeUs.toDouble() / durationUs).coerceIn(0.0, 1.0))
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun toMono(buffer: java.nio.ByteBuffer, channels: Int, encoding: Int): FloatArray {
        if (channels < 1) throw AudioDecodeException("Ungültige Kanalzahl $channels")
        return when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val pcm = buffer.asShortBuffer()
                val frames = pcm.remaining() / channels
                FloatArray(frames) { f ->
                    var sum = 0f
                    for (c in 0 until channels) sum += pcm.get(f * channels + c) / 32768f
                    sum / channels
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val pcm = buffer.asFloatBuffer()
                val frames = pcm.remaining() / channels
                FloatArray(frames) { f ->
                    var sum = 0f
                    for (c in 0 until channels) sum += pcm.get(f * channels + c)
                    sum / channels
                }
            }
            else -> throw AudioDecodeException("PCM-Format $encoding wird nicht unterstützt")
        }
    }
}
