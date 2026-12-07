package de.offscribe.core.speakers

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic voices only (CLAUDE.md, rule 3): random unit vectors plus noise, fixed seed. */
class SpeakerDatabaseTest {
    private val dim = 192
    private val random = Random(20261207)
    private val consent = Consent(1_000L, "mündlich, Testfall")

    private fun voice(): FloatArray = unit(FloatArray(dim) { random.nextFloat() * 2 - 1 })

    /** A cluster of [voice] with noise of relative strength [noise] (cosine to the voice ≈ 1 / sqrt(1 + noise²)). */
    private fun sample(voice: FloatArray, noise: Double): FloatArray {
        val n = unit(FloatArray(dim) { random.nextFloat() * 2 - 1 })
        return FloatArray(dim) { (voice[it] + noise * n[it]).toFloat() }
    }

    private fun unit(v: FloatArray): FloatArray {
        val norm = sqrt(v.sumOf { it.toDouble() * it })
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    private fun db() = SpeakerDatabase("3dspeaker-campplus-zh-en-advanced", dim)

    @Test
    fun thresholdDependsOnSpeechDuration() {
        assertNull(RecognitionPolicy.threshold(1.9))
        assertNull(RecognitionPolicy.threshold(Double.NaN))
        assertEquals(0.45, RecognitionPolicy.threshold(2.0))
        assertEquals(0.45, RecognitionPolicy.threshold(3.0))
        assertEquals(0.80, RecognitionPolicy.threshold(30.0))
        assertEquals(0.80, RecognitionPolicy.threshold(3600.0))
        val ten = RecognitionPolicy.threshold(10.0)!!
        assertTrue(ten > 0.45 && ten < 0.80, "$ten")
        // Interpolated over log(duration): 10 s is a bit past the middle of 3…30 s.
        assertTrue(abs(ten - (0.45 + 0.35 * 0.5229)) < 1e-3, "$ten")
        val curve = (20..600).map { RecognitionPolicy.threshold(it / 10.0)!! }
        assertEquals(curve.sorted(), curve, "threshold must not fall with more speech")
    }

    @Test
    fun recognisesKnownSpeakersAndProposesNewOnes() {
        val db = db()
        val anna = voice()
        val ben = voice()
        val a = db.addSpeaker("Anna", consent, 10)
        val b = db.addSpeaker("Ben", consent, 10)
        assertEquals(ConfirmResult.VOICE_PRINT_UPDATED, db.confirm(VoiceCluster("S0", sample(anna, 0.4), 120.0), a.id, 20))
        assertEquals(ConfirmResult.VOICE_PRINT_UPDATED, db.confirm(VoiceCluster("S1", sample(ben, 0.4), 90.0), b.id, 20))

        val suggestions = db.suggest(
            listOf(
                VoiceCluster("SPEAKER_00", sample(ben, 0.4), 60.0),
                VoiceCluster("SPEAKER_01", sample(anna, 1.0), 5.0),
                VoiceCluster("SPEAKER_02", sample(voice(), 0.4), 45.0),
                VoiceCluster("SPEAKER_03", sample(anna, 0.4), 1.0),
            ),
        )
        assertEquals(listOf("SPEAKER_00", "SPEAKER_01", "SPEAKER_02", "SPEAKER_03"), suggestions.map { it.clusterKey })
        val benMatch = assertIs<Suggestion.Known>(suggestions[0])
        assertEquals(b.id, benMatch.speakerId)
        assertEquals(MatchStrength.CONFIDENT, benMatch.strength)
        val annaMatch = assertIs<Suggestion.Known>(suggestions[1])
        assertEquals(a.id, annaMatch.speakerId)
        assertEquals(MatchStrength.TENTATIVE, annaMatch.strength)
        val stranger = assertIs<Suggestion.Unknown>(suggestions[2])
        assertTrue(stranger.bestSimilarity!! < 0.4, "${stranger.bestSimilarity}")
        assertIs<Suggestion.TooShort>(suggestions[3])
    }

    @Test
    fun eachSpeakerIsProposedForOneClusterOnly() {
        val db = db()
        val anna = voice()
        val a = db.addSpeaker("Anna", consent, 0)
        db.confirm(VoiceCluster("x", anna, 60.0), a.id, 0)
        // The diarization split Anna into two clusters; only the closer one gets her name.
        val suggestions = db.suggest(listOf(VoiceCluster("far", sample(anna, 0.6), 60.0), VoiceCluster("near", sample(anna, 0.2), 60.0)))
        assertIs<Suggestion.Unknown>(suggestions[0])
        assertEquals(a.id, assertIs<Suggestion.Known>(suggestions[1]).speakerId)
    }

    @Test
    fun noVoicePrintWithoutConsentAndRevocationDeletesIt() {
        val db = db()
        val carla = voice()
        val c = db.addSpeaker("Carla", consent = null, nowMillis = 0)
        assertEquals(ConfirmResult.NO_CONSENT_NOTHING_STORED, db.confirm(VoiceCluster("S0", carla, 60.0), c.id, 1))
        assertNull(db.speaker(c.id)!!.voicePrint)
        assertIs<Suggestion.Unknown>(db.suggest(listOf(VoiceCluster("S0", carla, 60.0))).single())

        db.giveConsent(c.id, consent, 2)
        assertEquals(ConfirmResult.VOICE_PRINT_UPDATED, db.confirm(VoiceCluster("S0", carla, 60.0), c.id, 3))
        assertIs<Suggestion.Known>(db.suggest(listOf(VoiceCluster("S0", sample(carla, 0.3), 60.0))).single())

        val revoked = db.revokeConsent(c.id, 4)
        assertNull(revoked.consent)
        assertNull(revoked.voicePrint)
        assertEquals("Carla", revoked.name)
        assertEquals(4, revoked.updatedAtMillis)
        assertIs<Suggestion.Unknown>(db.suggest(listOf(VoiceCluster("S0", carla, 60.0))).single())
    }

    @Test
    fun shortClustersDoNotChangeTheVoicePrint() {
        val db = db()
        val d = db.addSpeaker("Dora", consent, 0)
        assertEquals(ConfirmResult.TOO_SHORT_NOTHING_STORED, db.confirm(VoiceCluster("S0", voice(), 1.5), d.id, 1))
        assertNull(db.speaker(d.id)!!.voicePrint)
    }

    @Test
    fun centroidIsTheNormalisedMeanOfNormalisedEmbeddingsLikeTheBenchmark() {
        val db = db()
        val e = db.addSpeaker("Emil", consent, 0)
        val v = voice()
        val first = sample(v, 0.5).map { it * 7f }.toFloatArray() // scale must not matter
        val second = sample(v, 0.5)
        db.confirm(VoiceCluster("a", first, 30.0), e.id, 1)
        db.confirm(VoiceCluster("b", second, 30.0), e.id, 2)
        val print = db.speaker(e.id)!!.voicePrint!!
        assertEquals(2, print.count)
        val u1 = unit(first)
        val u2 = unit(second)
        val expected = unit(FloatArray(dim) { u1[it] + u2[it] })
        print.centroid.forEachIndexed { i, x -> assertTrue(abs(x - expected[i]) < 1e-5f) }
    }

    @Test
    fun deletion() {
        val db = db()
        val a = db.addSpeaker("Anna", consent, 0)
        val b = db.addSpeaker("Ben", consent, 0)
        db.confirm(VoiceCluster("a", voice(), 30.0), a.id, 1)
        db.confirm(VoiceCluster("b", voice(), 30.0), b.id, 1)
        db.deleteAllVoicePrints(2)
        assertTrue(db.speakers.all { it.voicePrint == null && it.consent != null })
        assertTrue(db.deleteSpeaker(a.id))
        assertFalse(db.deleteSpeaker(a.id))
        assertEquals(listOf("Ben"), db.speakers.map { it.name })
        // IDs are never reused: transcripts may still refer to the deleted one.
        assertEquals(3, db.addSpeaker("Clara", null, 3).id)
    }

    @Test
    fun rejectsBadInput() {
        val db = db()
        val a = db.addSpeaker("  Anna  ", null, 0)
        assertEquals("Anna", a.name)
        assertFailsWith<IllegalArgumentException> { db.addSpeaker("   ", null, 0) }
        assertFailsWith<IllegalArgumentException> { db.suggest(listOf(VoiceCluster("x", FloatArray(dim + 1) { 1f }, 30.0))) }
        assertFailsWith<IllegalArgumentException> { db.suggest(listOf(VoiceCluster("x", voice(), 30.0), VoiceCluster("x", voice(), 30.0))) }
        db.giveConsent(a.id, consent, 0)
        assertFailsWith<IllegalArgumentException> { db.confirm(VoiceCluster("x", FloatArray(dim), 30.0), a.id, 0) }
        assertFailsWith<IllegalArgumentException> { db.confirm(VoiceCluster("x", FloatArray(dim) { Float.NaN }, 30.0), a.id, 0) }
        assertFailsWith<NoSuchElementException> { db.confirm(VoiceCluster("x", voice(), 30.0), 99, 0) }
        assertFailsWith<IllegalArgumentException> { Consent(0, "x".repeat(Consent.MAX_NOTE_LENGTH + 1)) }
    }

    @Test
    fun emptyDatabaseProposesNothing() {
        val s = db().suggest(listOf(VoiceCluster("S0", voice(), 30.0))).single()
        assertNull(assertIs<Suggestion.Unknown>(s).bestSimilarity)
    }
}
