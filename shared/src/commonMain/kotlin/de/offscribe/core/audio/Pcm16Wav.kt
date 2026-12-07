package de.offscribe.core.audio

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le

/**
 * WAV files written by the in-app recorder: PCM 16 bit, mono, written while recording.
 *
 * The platform writes [header] first, appends [encode]d samples and rewrites the header every few seconds
 * and at the end. If the app dies while recording, the header lags behind the file; [needsRepair] finds that
 * and [header] with [dataBytes] of the real file size repairs it, so at most the unwritten tail is lost.
 */
object Pcm16Wav {
    const val HEADER_SIZE = 44
    private const val BYTES_PER_SAMPLE = 2

    /** Canonical 44-byte header for [dataBytes] bytes of mono PCM 16 bit at [sampleRate]. */
    fun header(sampleRate: Int, dataBytes: Long): ByteArray {
        require(sampleRate > 0) { "sampleRate must be positive" }
        val data = dataBytes.coerceIn(0, MAX_DATA_BYTES)
        val out = ByteArray(HEADER_SIZE)
        var pos = 0
        fun put(bytes: ByteArray) { bytes.copyInto(out, pos); pos += bytes.size }
        put("RIFF".encodeToByteArray())
        put(u32le(36 + data))
        put("WAVE".encodeToByteArray())
        put("fmt ".encodeToByteArray())
        put(u32le(16))
        put(u16le(1)) // PCM
        put(u16le(1)) // mono
        put(u32le(sampleRate.toLong()))
        put(u32le(sampleRate.toLong() * BYTES_PER_SAMPLE)) // byte rate
        put(u16le(BYTES_PER_SAMPLE)) // block align
        put(u16le(16)) // bits per sample
        put("data".encodeToByteArray())
        put(u32le(data))
        return out
    }

    /** Audio bytes in a file of [fileSize] bytes written by this recorder, cut to whole samples. */
    fun dataBytes(fileSize: Long): Long =
        ((fileSize - HEADER_SIZE).coerceAtLeast(0) / BYTES_PER_SAMPLE * BYTES_PER_SAMPLE).coerceAtMost(MAX_DATA_BYTES)

    /** Duration of a file of [fileSize] bytes at [sampleRate]. */
    fun durationSeconds(fileSize: Long, sampleRate: Int): Double =
        dataBytes(fileSize).toDouble() / BYTES_PER_SAMPLE / sampleRate

    /** True if the 44-byte [header] does not describe a file of [fileSize] bytes (e.g. after a crash). */
    fun needsRepair(header: ByteArray, fileSize: Long): Boolean {
        if (header.size < HEADER_SIZE) return true
        return header.u32le(40) != dataBytes(fileSize) || header.u32le(4) != 36 + dataBytes(fileSize)
    }

    /** Sample rate stored in a [header] written by [header]; 0 if [header] is too short. */
    fun sampleRate(header: ByteArray): Int =
        if (header.size >= HEADER_SIZE) header.u32le(24).toInt() else 0

    /** Samples in [-1, 1] as little-endian PCM 16 bit, clipped. */
    fun encode(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): ByteArray {
        val out = ByteArray(length * BYTES_PER_SAMPLE)
        for (i in 0 until length) {
            val v = (samples[offset + i].coerceIn(-1f, 1f) * 32767f).let { if (it >= 0) it + 0.5f else it - 0.5f }.toInt()
            out[2 * i] = v.toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    // RIFF sizes are 32 bit; 4 GB are ~37 h at 16 kHz.
    private const val MAX_DATA_BYTES = 0xFFFFFFFFL - 36
}

/** Level display while recording. */
object AudioLevel {
    /** Loudest sample of [samples] in dBFS, at least [FLOOR_DB]. */
    fun peakDbfs(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): Double {
        var peak = 0f
        for (i in offset until offset + length) {
            val a = kotlin.math.abs(samples[i])
            if (a > peak) peak = a
        }
        if (peak <= 0f) return FLOOR_DB
        return (20 * kotlin.math.log10(peak.toDouble())).coerceIn(FLOOR_DB, 0.0)
    }

    /** [dbfs] mapped to 0…1 for a level bar ([FLOOR_DB] → 0, 0 dBFS → 1). */
    fun meterFraction(dbfs: Double): Double = ((dbfs - FLOOR_DB) / -FLOOR_DB).coerceIn(0.0, 1.0)

    const val FLOOR_DB = -60.0
}
