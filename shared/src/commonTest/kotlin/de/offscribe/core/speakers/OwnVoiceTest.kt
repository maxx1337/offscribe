package de.offscribe.core.speakers

import de.offscribe.core.bytes.u16le
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OwnVoiceTest {
    private val dim = 16
    private val model = DiarizationSettings.EMBEDDING_MODEL_ID
    private val random = Random(20261210)

    private fun unit(v: FloatArray): FloatArray {
        val norm = sqrt(v.sumOf { it.toDouble() * it })
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    private fun voice(): FloatArray = unit(FloatArray(dim) { random.nextFloat() * 2 - 1 })

    private fun sample(voice: FloatArray, noise: Double): FloatArray {
        val n = voice()
        return FloatArray(dim) { (voice[it] + noise * n[it]).toFloat() }
    }

    private fun diarization(vararg speakers: Pair<FloatArray?, Double>) = RecordingDiarization(
        speakers.indices.map { SpeakerTurn(it * 20.0, it * 20.0 + speakers[it].second, it) },
        speakers.mapIndexed { i, (e, s) -> RecordingSpeaker("S${i + 1}", s, e) },
    )

    @Test
    fun checkAcceptsOneVoiceWithEnoughSpeech() {
        val me = voice()
        val ok = assertIs<OwnVoice.Check.Ok>(OwnVoice.check(diarization(me to 24.0)))
        assertContentEquals(me, ok.cluster.embedding)
        assertEquals(24.0, ok.cluster.speechSeconds)
        assertNull(OwnVoice.problem(ok))
    }

    @Test
    fun checkRejectsTooLittleSpeechSeveralVoicesAndNoVoice() {
        val short = assertIs<OwnVoice.Check.TooLittleSpeech>(OwnVoice.check(diarization(voice() to 8.0)))
        assertEquals(8.0, short.speechSeconds)
        assertTrue(OwnVoice.problem(short)!!.contains("8 von 12"))
        assertIs<OwnVoice.Check.TooLittleSpeech>(OwnVoice.check(diarization()))
        assertEquals(OwnVoice.Check.SeveralVoices, OwnVoice.check(diarization(voice() to 20.0, voice() to 12.0)))
        assertEquals(OwnVoice.Check.NoVoice, OwnVoice.check(diarization(null to 30.0)))
        // A speaker without embedding next to the main voice does not count as a second voice.
        assertIs<OwnVoice.Check.Ok>(OwnVoice.check(diarization(voice() to 25.0, null to 1.0)))
    }

    @Test
    fun enrollCreatesTheOwnPersonWithConsentAndRecognizesItAtOnce() {
        val db = SpeakerDatabase(model, dim)
        val me = voice()
        val p = OwnVoice.enroll(db, null, " Maxi ", VoiceCluster("S1", sample(me, 0.2), 25.0), 1_000)
        assertEquals("Maxi", p.name)
        assertEquals(p.id, db.ownSpeakerId)
        assertEquals(OwnVoice.CONSENT_NOTE, p.consent?.note)
        assertEquals(1, p.voicePrint?.count)
        assertTrue(p.recognizable)

        // In a recording, a confident match of the own voice shows the name alone; others still need "?".
        val anna = db.addSpeaker("Anna", Consent(0, "mündlich"), 0)
        val annaVoice = voice()
        db.confirm(VoiceCluster("x", annaVoice, 30.0), anna.id, 0)
        val data = RecordingSpeakerData(
            model,
            listOf(
                StoredSpeaker("S1", 40.0, null, sample(me, 0.2)),
                StoredSpeaker("S2", 40.0, null, sample(annaVoice, 0.2)),
                StoredSpeaker("S3", 5.0, null, voice()),
            ),
            listOf(SpeakerTurn(0.0, 40.0, 0), SpeakerTurn(40.0, 80.0, 1), SpeakerTurn(80.0, 85.0, 2)),
        )
        val review = SpeakerReview(data, db)
        assertEquals(listOf("Maxi", "S2 (Anna?)", "S3"), review.labels)
        assertTrue(review.rows()[0].status.startsWith("an deiner Stimme erkannt"))
        // Not confirmed: export keeps the neutral key.
        assertEquals(listOf("S1"), review.exportLabels(listOf(de.offscribe.core.asr.TranscriptSegment(1.0, 2.0, "Hallo"))))
    }

    @Test
    fun tentativeOwnMatchStaysASuggestion() {
        val db = SpeakerDatabase(model, dim)
        val me = voice()
        OwnVoice.enroll(db, null, "Ich", VoiceCluster("S1", me, 25.0), 1)
        val data = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 6.0, null, sample(me, 0.1))), listOf(SpeakerTurn(0.0, 6.0, 0)))
        assertEquals("S1 (Ich?)", SpeakerReview(data, db).label(0))
    }

    @Test
    fun enrollAgainReplacesTheOwnVoicePrint() {
        val db = SpeakerDatabase(model, dim)
        val first = voice()
        val p = OwnVoice.enroll(db, null, "Ich", VoiceCluster("S1", first, 25.0), 1)
        db.confirm(VoiceCluster("later", sample(first, 0.3), 30.0), p.id, 2)
        assertEquals(2, db.speaker(p.id)!!.voicePrint!!.count)
        val second = voice()
        val again = OwnVoice.enroll(db, p.id, "Ich", VoiceCluster("S1", second, 25.0), 3)
        assertEquals(1, again.voicePrint!!.count)
        assertContentEquals(second, again.voicePrint!!.centroid)
        assertEquals(1, db.speakers.size)
    }

    @Test
    fun enrollingAnExistingPersonAddsToItsVoiceAndGivesConsentOnlyIfMissing() {
        val db = SpeakerDatabase(model, dim)
        val named = db.addSpeaker("Max", null, 0)
        val withConsent = db.addSpeaker("Moritz", Consent(5, "schriftlich"), 0)
        db.confirm(VoiceCluster("c", voice(), 30.0), withConsent.id, 0)

        val p = OwnVoice.enroll(db, named.id, "Max M.", VoiceCluster("S1", voice(), 20.0), 10)
        assertEquals("Max M.", p.name)
        assertEquals(OwnVoice.CONSENT_NOTE, p.consent?.note)
        assertEquals(1, p.voicePrint?.count)

        // Switching "you" to another person: the former own person loses its voice and its own-voice consent.
        val q = OwnVoice.enroll(db, withConsent.id, "Moritz", VoiceCluster("S1", voice(), 20.0), 11)
        assertEquals("schriftlich", q.consent?.note)
        assertEquals(2, q.voicePrint?.count)
        assertEquals(q.id, db.ownSpeakerId)
        assertNull(db.speaker(named.id)!!.voicePrint)
        assertNull(db.speaker(named.id)!!.consent)
        assertFailsWith<NoSuchElementException> { OwnVoice.enroll(db, 99, "X", VoiceCluster("S1", voice(), 20.0), 12) }
    }

    @Test
    fun removeAndDeleteClearTheOwnMark() {
        val db = SpeakerDatabase(model, dim)
        val p = OwnVoice.enroll(db, null, "Ich", VoiceCluster("S1", voice(), 25.0), 1)
        assertTrue(OwnVoice.status(db.ownSpeaker) { "heute" }.contains("erkennt dich als Ich"))
        OwnVoice.remove(db, 2)
        assertNull(db.ownSpeakerId)
        assertNull(db.speaker(p.id)!!.voicePrint)
        assertNull(db.speaker(p.id)!!.consent)
        assertEquals("Ich", db.speaker(p.id)!!.name)
        assertTrue(OwnVoice.status(db.ownSpeaker) { "heute" }.startsWith("Sprich einmal"))

        val q = OwnVoice.enroll(db, p.id, "Ich", VoiceCluster("S1", voice(), 25.0), 3)
        db.deleteSpeaker(q.id)
        assertNull(db.ownSpeakerId)
        assertFailsWith<IllegalArgumentException> { db.ownSpeakerId = 42 }
    }

    @Test
    fun codecKeepsTheOwnMarkAndReadsVersionOne() {
        val db = SpeakerDatabase(model, dim)
        db.addSpeaker("Gast", null, 0)
        val p = OwnVoice.enroll(db, null, "Ich", VoiceCluster("S1", voice(), 25.0), 1)
        val bytes = SpeakerDatabaseCodec.encode(db)
        val back = SpeakerDatabaseCodec.decode(bytes)
        assertEquals(p.id, back.ownSpeakerId)
        assertContentEquals(bytes, SpeakerDatabaseCodec.encode(back))

        // Version 1 had no own mark: same bytes without the ownId field.
        val noOwn = SpeakerDatabase(model, dim).also { it.addSpeaker("A", null, 0) }
        val v2 = SpeakerDatabaseCodec.encode(noOwn)
        val ownAt = 8 + 2 + (2 + model.length) + 2 + 8
        val v1 = v2.copyOfRange(0, 8) + u16le(1) + v2.copyOfRange(10, ownAt) + v2.copyOfRange(ownAt + 8, v2.size)
        val old = SpeakerDatabaseCodec.decode(v1)
        assertNull(old.ownSpeakerId)
        assertEquals("A", old.speakers.single().name)

        // An own mark that points nowhere is rejected.
        val broken = bytes.copyOf().also { it[8 + 2 + 2 + model.length + 2 + 8] = 77 }
        assertFailsWith<IllegalArgumentException> { SpeakerDatabaseCodec.decode(broken) }
        assertNotNull(SpeakerDatabaseCodec.decode(bytes).ownSpeaker)
    }

    @Test
    fun removeKeepsConsentThatCameFromElsewhere() {
        val db = SpeakerDatabase(model, dim)
        val named = db.addSpeaker("Max", Consent(5, "mündlich"), 0)
        OwnVoice.enroll(db, named.id, "Max", VoiceCluster("S1", voice(), 20.0), 1)
        OwnVoice.remove(db, 2)
        assertNull(db.ownSpeakerId)
        assertNull(db.speaker(named.id)!!.voicePrint)
        assertEquals("mündlich", db.speaker(named.id)!!.consent?.note)
    }

    @Test
    fun labelsRightAfterTranscribingAlsoShowTheOwnName() {
        val db = SpeakerDatabase(model, dim)
        val me = voice()
        OwnVoice.enroll(db, null, "Ich", VoiceCluster("S1", me, 25.0), 1)
        val d = diarization(sample(me, 0.1) to 40.0, voice() to 30.0)
        assertEquals(listOf("Ich", "S2"), SpeakerLabels.of(d, db.suggest(d.voiceClusters), db))
    }
}
