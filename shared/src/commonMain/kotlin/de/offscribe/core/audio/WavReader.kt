package de.offscribe.core.audio

import de.offscribe.core.bytes.i32le
import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le

/** Mono audio as floats in [-1, 1], the input format of the speech models. */
class PcmAudio(val samples: FloatArray, val sampleRate: Int) {
    val durationSeconds: Double get() = samples.size.toDouble() / sampleRate
}

class WavFormatException(message: String) : Exception(message)

/**
 * Minimal RIFF/WAVE reader: PCM 16-bit and IEEE float 32-bit, any channel count (mixed down to mono).
 * Unknown chunks (LIST, fact, ...) are skipped. Used for test audio; recorder audio arrives as Ogg Opus.
 */
object WavReader {
    private const val FORMAT_PCM = 1
    private const val FORMAT_IEEE_FLOAT = 3
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun read(bytes: ByteArray): PcmAudio {
        if (bytes.size < 12 || !bytes.ascii(0, "RIFF") || !bytes.ascii(8, "WAVE")) {
            throw WavFormatException("Keine WAV-Datei (RIFF/WAVE-Kopf fehlt)")
        }
        var format = -1
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = bytes.decodeToString(pos, pos + 4)
            val size = bytes.u32le(pos + 4)
            val body = pos + 8
            if (size > bytes.size - body) {
                // Some writers leave the data size at 0xFFFFFFFF or too large when streaming; take what is there.
                if (id != "data") throw WavFormatException("Chunk '$id' ist abgeschnitten")
            }
            val end = minOf(bytes.size.toLong(), body + size).toInt()
            when (id) {
                "fmt " -> {
                    if (end - body < 16) throw WavFormatException("fmt-Chunk zu kurz")
                    format = bytes.u16le(body)
                    channels = bytes.u16le(body + 2)
                    sampleRate = bytes.i32le(body + 4)
                    bits = bytes.u16le(body + 14)
                    if (format == FORMAT_EXTENSIBLE && end - body >= 26) format = bytes.u16le(body + 24)
                }
                "data" -> {
                    if (format < 0) throw WavFormatException("data-Chunk vor fmt-Chunk")
                    return PcmAudio(decode(bytes, body, end, format, channels, bits), sampleRate)
                }
            }
            pos = end + ((end - body) and 1) // chunks are padded to even length
        }
        throw WavFormatException("Kein data-Chunk gefunden")
    }

    private fun decode(bytes: ByteArray, from: Int, to: Int, format: Int, channels: Int, bits: Int): FloatArray {
        if (channels < 1) throw WavFormatException("Ungültige Kanalzahl $channels")
        val bytesPerSample = when {
            format == FORMAT_PCM && bits == 16 -> 2
            format == FORMAT_IEEE_FLOAT && bits == 32 -> 4
            else -> throw WavFormatException("Nicht unterstützt: Format $format mit $bits Bit (nur PCM 16 Bit, Float 32 Bit)")
        }
        val frameSize = bytesPerSample * channels
        val frames = (to - from) / frameSize
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                val at = from + f * frameSize + c * bytesPerSample
                sum += if (bytesPerSample == 2) {
                    bytes.u16le(at).toShort() / 32768f
                } else {
                    Float.fromBits(bytes.i32le(at))
                }
            }
            out[f] = sum / channels
        }
        return out
    }

    private fun ByteArray.ascii(at: Int, text: String): Boolean =
        text.indices.all { this[at + it] == text[it].code.toByte() }
}
