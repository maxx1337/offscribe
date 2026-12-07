package de.offscribe.android.asr

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import de.offscribe.core.audio.OggOpusDemuxer
import de.offscribe.core.audio.OpusPacket
import de.offscribe.core.audio.OpusTrimmer
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Ogg Opus files (Plaud recordings, voice messages) piece by piece: the shared [OggOpusDemuxer] reads the Ogg
 * pages, MediaCodec's Opus decoder turns the packets into 48 kHz PCM, [OpusTrimmer] cuts pre-skip and end padding.
 */
internal object OggOpusDecoder {
    private const val TIMEOUT_US = 10_000L
    private const val OPUS_RATE = 48_000

    /** RFC 7845, section 4.6: 80 ms decoder pre-roll after a seek. We never seek, but MediaCodec wants the value. */
    private const val SEEK_PRE_ROLL_NS = 80_000_000L

    fun decode(
        context: Context,
        uri: Uri,
        onProgress: (Double) -> Unit,
        onChunk: (samples: FloatArray, sampleRate: Int) -> Unit,
    ) {
        val totalBytes = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            ?.takeIf { it != AssetFileDescriptor.UNKNOWN_LENGTH && it > 0 } ?: -1L
        val input = context.contentResolver.openInputStream(uri) ?: throw AudioDecodeException("Datei lässt sich nicht öffnen")
        input.use { decode(PacketSource(it), totalBytes, onProgress, onChunk) }
    }

    private class PacketSource(private val input: InputStream) {
        val demuxer = OggOpusDemuxer()
        private val queue = ArrayDeque<OpusPacket>()
        private val buffer = ByteArray(64 * 1024)
        private var bytesRead = 0L
        private var queuedBytes = 0L
        var exhausted = false
            private set

        /** File bytes up to the packets handed out so far (for progress; Ogg overhead is counted on reading). */
        val bytesConsumed: Long get() = bytesRead - queuedBytes

        /** Next packet, or null at the end of the file. */
        fun next(): OpusPacket? {
            while (queue.isEmpty() && !exhausted) fill()
            return queue.removeFirstOrNull()?.also { queuedBytes -= it.data.size }
        }

        fun readHeader() {
            while (demuxer.head == null && !exhausted) fill()
        }

        private fun fill() {
            val n = input.read(buffer)
            if (n < 0) {
                demuxer.finish()
                exhausted = true
                return
            }
            bytesRead += n
            val packets = demuxer.feed(buffer.copyOf(n))
            queue.addAll(packets)
            queuedBytes += packets.sumOf { it.data.size.toLong() }
        }
    }

    private fun decode(
        source: PacketSource,
        totalBytes: Long,
        onProgress: (Double) -> Unit,
        onChunk: (samples: FloatArray, sampleRate: Int) -> Unit,
    ) {
        source.readHeader()
        val head = source.demuxer.head ?: throw AudioDecodeException("Die Datei enthält keine Opus-Tonspur")
        val trimmer = OpusTrimmer(source.demuxer)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, OPUS_RATE, head.channels).apply {
            // Pre-skip 0 in csd-0 and csd-1: the trimmer drops it, so the decoder must not do it a second time.
            setByteBuffer("csd-0", ByteBuffer.wrap(head.withoutPreSkip()))
            setByteBuffer("csd-1", nanos(0))
            setByteBuffer("csd-2", nanos(SEEK_PRE_ROLL_NS))
        }
        val codec = try {
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        } catch (e: Exception) {
            throw AudioDecodeException("Dieses Gerät hat keinen Opus-Decoder")
        }
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var channels = head.channels
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var samplesQueued = 0L
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val packet = source.next()
                        if (packet == null) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val buffer = codec.getInputBuffer(index)!!
                            buffer.clear()
                            if (packet.data.size > buffer.capacity()) throw AudioDecodeException("Opus-Paket zu groß")
                            buffer.put(packet.data)
                            codec.queueInputBuffer(index, 0, packet.data.size, samplesQueued * 1_000_000L / OPUS_RATE, 0)
                            samplesQueued += packet.samples
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val out = codec.outputFormat
                    channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (rate != OPUS_RATE) throw AudioDecodeException("Opus-Decoder liefert $rate Hz statt $OPUS_RATE Hz")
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
                        val mono = AudioDecoder.toMono(buffer.slice().order(ByteOrder.nativeOrder()), channels, encoding)
                        val keep = trimmer.keep(mono.size)
                        if (keep.count > 0) {
                            onChunk(if (keep.count == mono.size) mono else mono.copyOfRange(keep.start, keep.start + keep.count), OPUS_RATE)
                        }
                        if (totalBytes > 0) onProgress((source.bytesConsumed.toDouble() / totalBytes).coerceIn(0.0, 1.0))
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun nanos(value: Long): ByteBuffer =
        ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).also { it.flip() }
}
