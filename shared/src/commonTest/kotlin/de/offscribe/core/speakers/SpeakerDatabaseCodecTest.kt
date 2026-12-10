package de.offscribe.core.speakers

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class SpeakerDatabaseCodecTest {
    private val dim = 16
    private val random = Random(7)

    private fun voice() = FloatArray(dim) { random.nextFloat() * 2 - 1 }

    private fun sampleDb(): SpeakerDatabase {
        val db = SpeakerDatabase("test-model", dim)
        val a = db.addSpeaker("Änne Ölmüller", Consent(1_700_000_000_000L, "schriftlich, Formular vom 1.12."), 1_700_000_000_001L)
        db.confirm(VoiceCluster("a1", voice(), 40.0), a.id, 1_700_000_000_002L)
        db.confirm(VoiceCluster("a2", voice(), 12.0), a.id, 1_700_000_000_003L)
        db.addSpeaker("Gast ohne Einwilligung", null, 5)
        val gone = db.addSpeaker("Gelöscht", null, 6)
        db.deleteSpeaker(gone.id)
        return db
    }

    @Test
    fun roundTrip() {
        val db = sampleDb()
        val bytes = SpeakerDatabaseCodec.encode(db)
        val back = SpeakerDatabaseCodec.decode(bytes)
        assertEquals("test-model", back.embeddingModelId)
        assertEquals(dim, back.dimension)
        assertEquals(db.speakers.size, back.speakers.size)
        db.speakers.zip(back.speakers).forEach { (x, y) ->
            assertEquals(x.id, y.id)
            assertEquals(x.name, y.name)
            assertEquals(x.consent, y.consent)
            assertEquals(x.createdAtMillis, y.createdAtMillis)
            assertEquals(x.updatedAtMillis, y.updatedAtMillis)
            assertEquals(x.voicePrint?.count, y.voicePrint?.count)
            assertContentEquals(x.voicePrint?.centroid, y.voicePrint?.centroid)
        }
        assertContentEquals(bytes, SpeakerDatabaseCodec.encode(back))
        // The deleted speaker's ID (3) stays used.
        assertEquals(4, back.addSpeaker("Neu", null, 7).id)
        // Recognition still works after loading.
        val probe = back.speakers.first().voicePrint!!.centroid
        assertIs<Suggestion.Known>(back.suggest(listOf(VoiceCluster("p", probe, 60.0))).single())
    }

    @Test
    fun emptyDatabaseRoundTrip() {
        val back = SpeakerDatabaseCodec.decode(SpeakerDatabaseCodec.encode(SpeakerDatabase("m", 192)))
        assertEquals(0, back.speakers.size)
        assertEquals(1, back.addSpeaker("A", null, 0).id)
    }

    @Test
    fun rejectsTruncatedOrExtendedFiles() {
        val bytes = SpeakerDatabaseCodec.encode(sampleDb())
        for (n in 0 until bytes.size) {
            assertFailsWith<IllegalArgumentException>("prefix of $n bytes") { SpeakerDatabaseCodec.decode(bytes.copyOf(n)) }
        }
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(bytes + 0) }
    }

    @Test
    fun rejectsForeignVersionsAndInconsistentContent() {
        val bytes = SpeakerDatabaseCodec.encode(sampleDb())
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(bytes.copyOf().also { it[0] = 'X'.code.toByte() }) }
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(bytes.copyOf().also { it[8] = 3 }) }

        // A voice print without consent must never be loaded.
        val db = SpeakerDatabase("m", 2)
        db.addSpeaker("A", Consent(0, ""), 0)
        db.confirm(VoiceCluster("c", floatArrayOf(1f, 0f), 30.0), 1, 0)
        val good = SpeakerDatabaseCodec.encode(db)
        val consentFlagAt = good.size - (1 + 4 + 2 * 4) - (8 + 2) - 1 // before: givenAt u64, empty note
        assertEquals(1, good[consentFlagAt].toInt())
        val withoutConsent = good.copyOfRange(0, consentFlagAt) + byteArrayOf(0) + good.copyOfRange(consentFlagAt + 1 + 8 + 2, good.size)
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(withoutConsent) }

        // Invalid UTF-8 in a name.
        val named = SpeakerDatabase("m", 2).also { it.addSpeaker("AB", null, 0) }
        val raw = SpeakerDatabaseCodec.encode(named)
        val nameAt = raw.indexOfFirst { it == 'A'.code.toByte() } // the magic and model ID contain no 'A'
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(raw.copyOf().also { it[nameAt] = 0xff.toByte() }) }
    }

    @Test
    fun nonFiniteVoicePrintIsRejected() {
        val db = SpeakerDatabase("m", 1)
        db.addSpeaker("A", Consent(0, ""), 0)
        db.confirm(VoiceCluster("c", floatArrayOf(1f), 30.0), 1, 0)
        val bytes = SpeakerDatabaseCodec.encode(db)
        val nan = Float.NaN.toRawBits()
        val broken = bytes.copyOf().also { b -> for (i in 0 until 4) b[b.size - 4 + i] = (nan shr (8 * i)).toByte() }
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(broken) }
        assertNull(SpeakerDatabase("m", 1).speaker(1))
    }
}
