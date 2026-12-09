package de.offscribe.core.speakers

import de.offscribe.core.asr.TranscriptSegment
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiarizationTest {
    private fun unit(vararg v: Float): FloatArray {
        val n = sqrt(v.sumOf { it.toDouble() * it }).toFloat()
        return FloatArray(v.size) { v[it] / n }
    }

    // Three clearly different "voices" in 3 dimensions.
    private val alice = unit(1f, 0f, 0f)
    private val bob = unit(0f, 1f, 0f)
    private val carol = unit(0f, 0f, 1f)

    @Test
    fun clusterEmbeddingIsLengthWeightedMeanOfUnitVectors() {
        val c = ClusterEmbedding()
        c.add(floatArrayOf(10f, 0f), 3.0) // normalised before weighting
        c.add(floatArrayOf(0f, 0.5f), 1.0)
        val r = c.result()!!
        assertEquals(0.75f, r[0], 1e-6f)
        assertEquals(0.25f, r[1], 1e-6f)
        assertNull(ClusterEmbedding().result())
    }

    @Test
    fun chunkComputeSkipsShortTurns() {
        val turns = listOf(SpeakerTurn(0.0, 2.0, 0), SpeakerTurn(2.0, 2.3, 1), SpeakerTurn(3.0, 5.0, 0))
        val embedded = mutableListOf<SpeakerTurn>()
        val chunk = ChunkSpeakers.compute(0.0, turns) { t -> embedded += t; alice }
        assertEquals(listOf(turns[0], turns[2]), embedded)
        assertEquals(setOf(0), chunk.embeddings.keys) // speaker 1 has only 0.3 s
        assertEquals(3, chunk.turns.size)
    }

    @Test
    fun singleChunkKeepsDiarizationAndNumbersByFirstAppearance() {
        val rs = RecordingSpeakers()
        rs.add(
            ChunkSpeakers(
                0.0,
                listOf(SpeakerTurn(5.0, 20.0, 0), SpeakerTurn(0.0, 4.0, 1), SpeakerTurn(21.0, 22.0, 1)),
                mapOf(0 to alice, 1 to bob),
            ),
        )
        val r = rs.result()
        assertEquals(listOf("S1", "S2"), r.speakers.map { it.key })
        assertEquals(5.0, r.speakers[0].speechSeconds, 1e-9) // local 1 starts first
        assertEquals(15.0, r.speakers[1].speechSeconds, 1e-9)
        assertEquals(listOf(0, 1, 0), r.turns.map { it.speaker })
        assertEquals(2, r.voiceClusters.size)
    }

    @Test
    fun chunksAreMergedBySimilarityAndShiftedInTime() {
        val rs = RecordingSpeakers()
        rs.add(ChunkSpeakers(0.0, listOf(SpeakerTurn(0.0, 40.0, 0), SpeakerTurn(40.0, 80.0, 1)), mapOf(0 to alice, 1 to bob)))
        // Next chunk: local numbering swapped, plus a newcomer.
        rs.add(
            ChunkSpeakers(
                600.0,
                listOf(SpeakerTurn(0.0, 40.0, 0), SpeakerTurn(40.0, 80.0, 1), SpeakerTurn(80.0, 120.0, 2)),
                mapOf(0 to unit(0.05f, 1f, 0f), 1 to unit(1f, 0.05f, 0f), 2 to carol),
            ),
        )
        val r = rs.result()
        assertEquals(3, r.speakers.size)
        assertEquals(listOf(0, 1, 1, 0, 2), r.turns.map { it.speaker })
        assertEquals(640.0, r.turns[3].startSeconds, 1e-9)
        assertEquals(80.0, r.speakers[0].speechSeconds, 1e-9)
    }

    @Test
    fun twoSpeakersOfOneChunkNeverJoinTheSameSpeakerAcrossChunks() {
        val rs = RecordingSpeakers()
        rs.add(ChunkSpeakers(0.0, listOf(SpeakerTurn(0.0, 60.0, 0)), mapOf(0 to alice)))
        // Both look like alice, but the diarization kept them apart: only the closer one joins across chunks.
        // The other has too much speech for its similarity (60 s needs 0.8) and stays a speaker of its own.
        rs.add(
            ChunkSpeakers(
                600.0,
                listOf(SpeakerTurn(0.0, 60.0, 0), SpeakerTurn(60.0, 120.0, 1)),
                mapOf(0 to unit(1f, 0.1f, 0f), 1 to unit(1f, -0.8f, 0f)),
            ),
        )
        val r = rs.result()
        assertEquals(2, r.speakers.size)
        assertEquals(listOf(0, 0, 1), r.turns.map { it.speaker })
    }

    @Test
    fun speakersWithoutEmbeddingOrTooLittleSpeechStaySeparate() {
        val rs = RecordingSpeakers()
        rs.add(ChunkSpeakers(0.0, listOf(SpeakerTurn(0.0, 1.0, 0)), mapOf(0 to alice))) // 1 s: below MIN_SPEECH_SECONDS
        rs.add(ChunkSpeakers(600.0, listOf(SpeakerTurn(0.0, 30.0, 0), SpeakerTurn(30.0, 30.4, 1)), mapOf(0 to alice)))
        val r = rs.result()
        assertEquals(3, r.speakers.size)
        assertNull(r.speakers[2].embedding)
        assertEquals(2, r.voiceClusters.size)
    }

    @Test
    fun similarSpeakersOfOneChunkAreJoined() {
        val rs = RecordingSpeakers()
        // One voice split in two by the clustering (cosine 0.8), and a different voice (cosine 0.5 to it).
        val split = unit(0.8f, 0.6f, 0f)
        val other = unit(0.5f, -0.2f, 0.84f)
        rs.add(
            ChunkSpeakers(
                0.0,
                listOf(SpeakerTurn(0.0, 30.0, 0), SpeakerTurn(30.0, 40.0, 1), SpeakerTurn(40.0, 50.0, 2), SpeakerTurn(50.0, 60.0, 0)),
                mapOf(0 to alice, 1 to other, 2 to split),
            ),
        )
        val r = rs.result()
        assertEquals(listOf("S1", "S2"), r.speakers.map { it.key })
        assertEquals(listOf(0, 1, 0, 0), r.turns.map { it.speaker })
        assertEquals(50.0, r.speakers[0].speechSeconds, 1e-9)
        // Speech-weighted mean of both: 40 s alice, 10 s split.
        val e = r.speakers[0].embedding!!
        assertEquals((40 * 1.0 + 10 * 0.8) / 50, e[0].toDouble(), 1e-6)
        assertEquals(10 * 0.6 / 50, e[1].toDouble(), 1e-6)
        assertTrue(cosineSimilarity(other, alice) < RecognitionPolicy.threshold(10.0)!!)
    }

    @Test
    fun voiceClustersGoIntoTheSpeakerDatabase() {
        val db = SpeakerDatabase(DiarizationSettings.EMBEDDING_MODEL_ID, 3)
        val anna = db.addSpeaker("Anna", Consent(1, "Test"), 1)
        db.confirm(VoiceCluster("x", alice, 60.0), anna.id, 2)
        val rs = RecordingSpeakers()
        rs.add(ChunkSpeakers(0.0, listOf(SpeakerTurn(0.0, 40.0, 0), SpeakerTurn(40.0, 80.0, 1)), mapOf(0 to alice, 1 to bob)))
        val suggestions = db.suggest(rs.result().voiceClusters).associateBy { it.clusterKey }
        val s1 = suggestions.getValue("S1")
        assertTrue(s1 is Suggestion.Known && s1.speakerId == anna.id)
        assertTrue(suggestions.getValue("S2") is Suggestion.Unknown)
    }

    @Test
    fun transcriptPiecesGetTheSpeakerWithMostOverlap() {
        val turns = listOf(SpeakerTurn(0.0, 4.0, 0), SpeakerTurn(4.0, 10.0, 1))
        assertEquals(1, SpeakerAttribution.speakerOf(3.0, 9.0, turns))
        assertEquals(0, SpeakerAttribution.speakerOf(0.0, 3.0, turns))
        assertNull(SpeakerAttribution.speakerOf(11.0, 12.0, turns))
        val text = SpeakerAttribution.format(
            listOf(TranscriptSegment(0.5, 3.5, "Hallo."), TranscriptSegment(5.0, 9.0, "Moin."), TranscriptSegment(65.0, 66.0, "Tschüss.")),
            turns,
        ) { "S${it + 1}" }
        assertEquals("[0:00] S1: Hallo.\n[0:05] S2: Moin.\n[1:05] Tschüss.", text)
    }
}

class SpeakerLabelsTest {
    @Test
    fun labelsAndDescriptions() {
        val db = SpeakerDatabase(DiarizationSettings.EMBEDDING_MODEL_ID, 2)
        val anna = db.addSpeaker("Anna", Consent(1, "Test"), 1)
        db.confirm(VoiceCluster("x", floatArrayOf(1f, 0f), 60.0), anna.id, 2)
        val rs = RecordingSpeakers()
        rs.add(
            ChunkSpeakers(
                0.0,
                listOf(SpeakerTurn(0.0, 5.0, 0), SpeakerTurn(5.0, 45.0, 1), SpeakerTurn(45.0, 45.4, 2)),
                mapOf(0 to floatArrayOf(1f, 0.2f), 1 to floatArrayOf(0f, 1f)),
            ),
        )
        val d = rs.result()
        val s = db.suggest(d.voiceClusters)
        assertEquals(listOf("S1 (Anna?)", "S2", "S3"), SpeakerLabels.of(d, s, db))
        assertEquals(
            "S1: 5 s Sprache, Vorschlag Anna (Ähnlichkeit 0,98, vorläufig)\n" +
                "S2: 40 s Sprache, unbekannt (beste Ähnlichkeit 0,00)\n" +
                "S3: 0 s Sprache, zu wenig Sprache für einen Vorschlag",
            SpeakerLabels.describe(d, s, db),
        )
    }
}

class ChunkSpeakersComputeTest {
    @Test
    fun unusableEmbeddingsAreSkipped() {
        val turns = listOf(
            SpeakerTurn(0.0, 2.0, 0), SpeakerTurn(2.0, 4.0, 0), SpeakerTurn(4.0, 6.0, 1),
            SpeakerTurn(6.0, 8.0, 1), SpeakerTurn(8.0, 10.0, 2), SpeakerTurn(10.0, 12.0, 0),
        )
        val chunk = ChunkSpeakers.compute(0.0, turns) { t ->
            when (t.startSeconds) {
                0.0 -> floatArrayOf(1f, 0f)
                2.0 -> null
                4.0 -> floatArrayOf()
                6.0 -> floatArrayOf(0f, 0f)
                8.0 -> floatArrayOf(Float.NaN, 1f)
                else -> floatArrayOf(1f, 0f, 0f) // other length
            }
        }
        assertEquals(setOf(0), chunk.embeddings.keys)
        assertEquals(1f, chunk.embeddings.getValue(0)[0], 1e-6f)
    }
}
