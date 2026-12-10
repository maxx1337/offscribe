package de.offscribe.core.speakers

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u64le

/**
 * Binary file format of the [SpeakerDatabase], little-endian, without extra libraries:
 *
 * ```
 * "OFSPKDB" 0x00 | version u16 | modelId str | dimension u16 | nextId u64 | ownId u64 (0 = none, version ≥ 2)
 *          | count u32 | profiles…
 * profile: id u64 | name str | createdAt u64 | updatedAt u64
 *          | consent u8 (0/1) [givenAt u64 | note str]
 *          | voicePrint u8 (0/1) [count u32 | dimension × f32 (IEEE 754 bits)]
 * str: u16 byte length | UTF-8
 * ```
 *
 * Version 1 has no `ownId` (no own voice, E-028) and is still read; [encode] writes version 2.
 *
 * The file holds biometric data. The platform keeps it in the app container, excluded from backups, with the
 * platform's file protection. [decode] rejects anything malformed instead of guessing.
 */
object SpeakerDatabaseCodec {
    const val VERSION = 2
    private val MAGIC = "OFSPKDB".encodeToByteArray() + 0

    fun encode(db: SpeakerDatabase): ByteArray {
        val out = Writer()
        out.bytes(MAGIC)
        out.u16(VERSION)
        out.str(db.embeddingModelId)
        out.u16(db.dimension)
        out.u64(db.nextSpeakerId)
        out.u64(db.ownSpeakerId ?: 0L)
        out.u32(db.speakers.size.toLong())
        for (p in db.speakers) {
            out.u64(p.id)
            out.str(p.name)
            out.u64(p.createdAtMillis)
            out.u64(p.updatedAtMillis)
            val consent = p.consent
            out.u8(if (consent != null) 1 else 0)
            if (consent != null) {
                out.u64(consent.givenAtMillis)
                out.str(consent.note)
            }
            val print = p.voicePrint
            out.u8(if (print != null) 1 else 0)
            if (print != null) {
                out.u32(print.count.toLong())
                print.sumCopy().forEach { out.u32(it.toRawBits().toLong() and 0xffffffffL) }
            }
        }
        return out.toByteArray()
    }

    /** @throws IllegalArgumentException if [data] is not a valid speaker database of a known version. */
    @Throws(IllegalArgumentException::class)
    fun decode(data: ByteArray): SpeakerDatabase {
        val r = Reader(data)
        require(r.bytes(MAGIC.size).contentEquals(MAGIC)) { "Not a speaker database" }
        val version = r.u16()
        require(version == 1 || version == VERSION) { "Unsupported speaker database version $version" }
        val db = SpeakerDatabase(r.str(), r.u16())
        val nextId = r.u64()
        val ownId = if (version >= 2) r.u64() else 0L
        val count = r.u32()
        require(count <= MAX_SPEAKERS) { "Too many speakers: $count" }
        repeat(count.toInt()) {
            val id = r.u64()
            require(id in 1 until nextId) { "Speaker ID $id out of range" }
            val name = r.str()
            val createdAt = r.u64()
            val updatedAt = r.u64()
            val consent = if (r.flag()) Consent(r.u64(), r.str()) else null
            val print = if (r.flag()) {
                val n = r.u32()
                require(n in 1..Int.MAX_VALUE.toLong()) { "Invalid embedding count $n" }
                val sum = FloatArray(db.dimension) { Float.fromBits(r.u32().toInt()) }
                require(sum.all { it.isFinite() }) { "Voice print of speaker $id is not finite" }
                VoicePrint.restore(sum, n.toInt())
            } else {
                null
            }
            require(name.isNotBlank()) { "Speaker $id has no name" }
            db.restore(SpeakerProfile(id, name, consent, print, createdAt, updatedAt))
        }
        require(r.atEnd) { "Unexpected data after the last speaker" }
        db.nextSpeakerId = nextId
        if (ownId != 0L) {
            require(db.speaker(ownId) != null) { "Own speaker $ownId does not exist" }
            db.ownSpeakerId = ownId
        }
        return db
    }

    private const val MAX_SPEAKERS = 100_000L

    private class Writer {
        private val chunks = ArrayList<ByteArray>()
        fun bytes(b: ByteArray) { chunks += b }
        fun u8(v: Int) { chunks += byteArrayOf(v.toByte()) }
        fun u16(v: Int) { chunks += u16le(v) }
        fun u32(v: Long) { chunks += u32le(v) }
        fun u64(v: Long) { chunks += u64le(v) }
        fun str(s: String) {
            val utf8 = s.encodeToByteArray()
            u16(utf8.size)
            bytes(utf8)
        }
        fun toByteArray(): ByteArray {
            val result = ByteArray(chunks.sumOf { it.size })
            var at = 0
            for (c in chunks) {
                c.copyInto(result, at)
                at += c.size
            }
            return result
        }
    }

    private class Reader(private val data: ByteArray) {
        private var at = 0
        val atEnd: Boolean get() = at == data.size

        fun bytes(n: Int): ByteArray {
            require(n >= 0 && data.size - at >= n) { "Speaker database is truncated" }
            return data.copyOfRange(at, at + n).also { at += n }
        }

        fun u8(): Int = bytes(1)[0].toInt() and 0xff
        fun flag(): Boolean = when (u8()) {
            0 -> false
            1 -> true
            else -> throw IllegalArgumentException("Invalid flag byte")
        }
        fun u16(): Int = bytes(2).let { (it[0].toInt() and 0xff) or ((it[1].toInt() and 0xff) shl 8) }
        fun u32(): Long = bytes(4).let { b -> (0 until 4).fold(0L) { acc, i -> acc or ((b[i].toLong() and 0xff) shl (8 * i)) } }
        fun u64(): Long = bytes(8).let { b -> (0 until 8).fold(0L) { acc, i -> acc or ((b[i].toLong() and 0xff) shl (8 * i)) } }
        fun str(): String = try {
            bytes(u16()).decodeToString(throwOnInvalidSequence = true)
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("Invalid UTF-8 in speaker database", e)
        }
    }
}
