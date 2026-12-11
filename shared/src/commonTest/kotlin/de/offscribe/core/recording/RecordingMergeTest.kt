package de.offscribe.core.recording

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.RecordingSpeakerData
import de.offscribe.core.speakers.RecordingSpeakersCodec
import de.offscribe.core.speakers.SpeakerTurn
import de.offscribe.core.speakers.StoredSpeaker
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic recordings and voices only (CLAUDE.md, rule 3). */
class RecordingMergeTest {
    private val model = DiarizationSettings.EMBEDDING_MODEL_ID
    private val random = Random(20261211)
    private val dim = 16

    private fun voice(): FloatArray = unit(FloatArray(dim) { random.nextFloat() * 2 - 1 })
    private fun near(v: FloatArray): FloatArray {
        val n = voice()
        return unit(FloatArray(dim) { (v[it] + 0.05 * n[it]).toFloat() })
    }
    private fun unit(v: FloatArray): FloatArray {
        val norm = sqrt(v.sumOf { it.toDouble() * it })
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    private val idA = "20261211-090000-aaaa"
    private val idB = "20261211-100000-bbbb"
    private val idC = "20261211-110000-cccc"
    private val joinedId = "20261211-120000-dddd"

    private fun info(id: String, start: Long, title: String = "Aufnahme $id") = RecordingInfo(id, RecordingSource.PHONE, title, start)

    private fun transcript(vararg s: Triple<Double, Double, String>) = TranscriptCodec.encode(s.map { TranscriptSegment(it.first, it.second, it.third) })

    private fun source(
        id: String,
        seconds: Int,
        transcript: String?,
        speakers: RecordingSpeakerData? = null,
        original: String? = null,
        marks: List<Long>? = null,
    ) = MergeSource(
        info(id, seconds.toLong()), seconds.toLong() * RecordingMerge.SAMPLE_RATE, transcript, original,
        speakers?.let { RecordingSpeakersCodec.encode(it) }, marks?.let { RecordingMarksCodec.encode(it) },
    )

    private fun file(result: MergeResult, name: String) = result.files.firstOrNull { it.name == name }?.content

    @Test
    fun partsCodecRoundTripAndRejectsBrokenFiles() {
        val parts = listOf(RecordingPart(idA, 0.0, 12.5), RecordingPart(idB, 12.5, 3.0))
        assertEquals(parts, RecordingPartsCodec.decode(RecordingPartsCodec.encode(parts)))
        for (bad in listOf("", "offscribe-teile 2\n", "offscribe-teile 1\n../x\t0\t1\n", "offscribe-teile 1\n$idA\t0\n",
            "offscribe-teile 1\n$idA\t0\t1\n$idA\t1\t1\n", "offscribe-teile 1\n$idA\t-1\t1\n")) {
            assertNull(RecordingPartsCodec.decodeOrNull(bad), bad)
        }
    }

    @Test
    fun problemsInTheSelection() {
        assertNotNull(RecordingMerge.problem(1, joined = false, notReady = false, busy = false))
        assertNotNull(RecordingMerge.problem(21, joined = false, notReady = false, busy = false))
        assertNotNull(RecordingMerge.problem(2, joined = true, notReady = false, busy = false))
        assertNotNull(RecordingMerge.problem(2, joined = false, notReady = true, busy = false))
        assertNotNull(RecordingMerge.problem(2, joined = false, notReady = false, busy = true))
        assertNull(RecordingMerge.problem(2, joined = false, notReady = false, busy = false))
    }

    @Test
    fun defaultOrderAndTitle() {
        val order = RecordingMerge.defaultOrder(listOf(info(idB, 20), info(idA, 10)))
        assertEquals(listOf(idA, idB), order.map { it.id })
        assertEquals("Sitzung (+2)", RecordingMerge.defaultTitle(listOf("Sitzung", "x", "y")))
        val long = RecordingMerge.defaultTitle(listOf("a".repeat(200), "b"))
        assertTrue(long.length <= TranscriptEdits.MAX_TITLE_LENGTH)
        assertTrue(long.endsWith("… (+1)"))
    }

    @Test
    fun joinsTranscriptsWithOffsetsAndKeepsTheOriginals() {
        val result = RecordingMerge.merge(
            joinedId, "Sitzung", 10,
            listOf(
                source(idA, 10, transcript(Triple(1.0, 2.0, "Hallo"), Triple(3.0, 4.0, "Welt")), original = transcript(Triple(1.0, 2.0, "Halo"), Triple(3.0, 4.0, "Welt"))),
                source(idB, 5, transcript(Triple(0.5, 1.5, "Zweiter Teil"))),
            ),
        )
        assertFalse(result.needsTranscription)
        assertEquals(RecordingSource.JOINED, result.info.source)
        assertEquals(listOf(RecordingPart(idA, 0.0, 10.0), RecordingPart(idB, 10.0, 5.0)), result.parts)
        assertEquals(result.parts, RecordingPartsCodec.decode(file(result, RecordingFiles.PARTS)!!))
        assertEquals(result.info, RecordingInfoCodec.decode(file(result, RecordingFiles.INFO)!!))
        val joined = TranscriptCodec.decode(file(result, RecordingFiles.TRANSCRIPT)!!)
        assertEquals(listOf(1.0, 3.0, 10.5), joined.map { it.startSeconds })
        assertEquals(listOf("Hallo", "Welt", "Zweiter Teil"), joined.map { it.text })
        val original = TranscriptCodec.decode(file(result, RecordingFiles.TRANSCRIPT_ORIGINAL)!!)
        assertEquals(listOf("Halo", "Welt", "Zweiter Teil"), original.map { it.text })
    }

    @Test
    fun aMissingTranscriptMeansTranscribingTheWhole() {
        val result = RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 10, transcript(Triple(1.0, 2.0, "a"))), source(idB, 5, null)))
        assertTrue(result.needsTranscription)
        assertNull(file(result, RecordingFiles.TRANSCRIPT))
        assertNull(file(result, RecordingFiles.SPEAKERS))
    }

    @Test
    fun refusesJoinedRecordingsAndDuplicates() {
        val joined = MergeSource(RecordingInfo(idC, RecordingSource.JOINED, "v", 0), 10, null, null, null, null)
        assertFailsWith<IllegalArgumentException> { RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 1, null), joined)) }
        assertFailsWith<IllegalArgumentException> { RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 1, null), source(idA, 1, null))) }
        assertFailsWith<IllegalArgumentException> { RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 1, null))) }
    }

    @Test
    fun marksMoveWithTheirPart() {
        val result = RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 10, null, marks = listOf(500)), source(idB, 5, null, marks = listOf(1000))))
        assertEquals(listOf(500L, 11_000L), RecordingMarksCodec.decodeOrNull(file(result, RecordingFiles.MARKS)!!))
    }

    @Test
    fun hiddenIdsAndPartAt() {
        val parts = listOf(RecordingPart(idA, 0.0, 10.0), RecordingPart(idB, 10.0, 5.0))
        assertEquals(setOf(idA, idB), RecordingMerge.hiddenIds(listOf(RecordingPartsCodec.encode(parts), "kaputt")))
        assertEquals(0, RecordingMerge.partAt(parts, 9.9))
        assertEquals(1, RecordingMerge.partAt(parts, 10.0))
    }

    @Test
    fun speakersSamePersonAndSimilarVoicesBecomeOne() {
        val anna = voice()
        val ben = voice()
        val a = RecordingSpeakerData(
            model,
            listOf(StoredSpeaker("S1", 30.0, 7, null), StoredSpeaker("S2", 40.0, null, ben)),
            listOf(SpeakerTurn(0.0, 30.0, 0), SpeakerTurn(30.0, 70.0, 1)),
        )
        val b = RecordingSpeakerData(
            model,
            listOf(StoredSpeaker("S1", 20.0, null, near(ben)), StoredSpeaker("S2", 10.0, 7, null), StoredSpeaker("S3", 30.0, null, anna)),
            listOf(SpeakerTurn(0.0, 20.0, 0), SpeakerTurn(20.0, 30.0, 1), SpeakerTurn(30.0, 60.0, 2)),
        )
        val result = RecordingMerge.merge(
            joinedId, "x", 0,
            listOf(source(idA, 100, transcript(Triple(0.0, 1.0, "a")), a), source(idB, 60, transcript(Triple(0.0, 1.0, "b")), b)),
        )
        val joined = RecordingSpeakersCodec.decode(file(result, RecordingFiles.SPEAKERS)!!)
        assertEquals(listOf("S1", "S2", "S3"), joined.speakers.map { it.key })
        assertEquals(7L, joined.speakers[0].personId)
        assertEquals(40.0, joined.speakers[0].speechSeconds)
        assertNull(joined.speakers[0].embedding)
        assertEquals(60.0, joined.speakers[1].speechSeconds) // Ben from both parts
        assertNotNull(joined.speakers[1].embedding)
        assertEquals(30.0, joined.speakers[2].speechSeconds)
        assertEquals(SpeakerTurn(100.0, 120.0, 1), joined.turns.first { it.startSeconds == 100.0 })
    }

    @Test
    fun speakersOfOnePartStayApart() {
        val v = voice()
        val a = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 30.0, null, v), StoredSpeaker("S2", 30.0, null, near(v))),
            listOf(SpeakerTurn(0.0, 30.0, 0), SpeakerTurn(30.0, 60.0, 1)))
        val result = RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 60, transcript(), a), source(idB, 10, transcript(), null)))
        assertEquals(2, RecordingSpeakersCodec.decode(file(result, RecordingFiles.SPEAKERS)!!).speakers.size)
    }

    @Test
    fun splitCarriesCorrectionsAndNamesBack() {
        val ben = voice()
        val ownA = transcript(Triple(1.0, 2.0, "Hallo"), Triple(3.0, 4.0, "Welt"))
        val ownB = transcript(Triple(0.5, 1.5, "Zweiter Teil"))
        val spA = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 3.0, null, ben)), listOf(SpeakerTurn(0.0, 5.0, 0)))
        val spB = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 3.0, null, near(ben))), listOf(SpeakerTurn(0.0, 5.0, 0)))
        val merged = RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 10, ownA, spA), source(idB, 5, ownB, spB)))
        val parts = merged.parts
        // In the joined recording: the user corrects a piece of part B and names the speaker.
        val joinedText = TranscriptCodec.decode(file(merged, RecordingFiles.TRANSCRIPT)!!)
        val corrected = TranscriptEdits.replaceText(joinedText, 2, "Zweiter Teil, korrigiert")
        val joinedSpeakers = RecordingSpeakersCodec.decode(file(merged, RecordingFiles.SPEAKERS)!!)
        assertEquals(1, joinedSpeakers.speakers.size)
        val named = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 6.0, 9, null)), joinedSpeakers.turns)
        val files = RecordingMerge.split(
            parts, TranscriptCodec.encode(corrected), RecordingSpeakersCodec.encode(named),
            listOf(
                SplitSource(ownA, null, RecordingSpeakersCodec.encode(spA)),
                SplitSource(ownB, null, RecordingSpeakersCodec.encode(spB)),
            ),
        )
        // Part A: text unchanged, speaker named, embedding gone (learned in the joined recording).
        assertNull(files[0].firstOrNull { it.name == RecordingFiles.TRANSCRIPT })
        val a = RecordingSpeakersCodec.decode(files[0].first { it.name == RecordingFiles.SPEAKERS }.content!!)
        assertEquals(9L, a.speakers[0].personId)
        assertFalse(a.speakers[0].hasEmbedding)
        // Part B: corrected text with its own times, recognized version kept.
        val b = TranscriptCodec.decode(files[1].first { it.name == RecordingFiles.TRANSCRIPT }.content!!)
        assertEquals(transcript(Triple(0.5, 1.5, "Zweiter Teil, korrigiert")), TranscriptCodec.encode(b))
        assertEquals(ownB, files[1].first { it.name == RecordingFiles.TRANSCRIPT_ORIGINAL }.content!!)
        assertEquals(9L, RecordingSpeakersCodec.decode(files[1].first { it.name == RecordingFiles.SPEAKERS }.content!!).speakers[0].personId)
    }

    @Test
    fun splitWithoutChangesWritesNothing() {
        val ownA = transcript(Triple(1.0, 2.0, "a"))
        val ownB = transcript(Triple(1.0, 2.0, "b"))
        val spA = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 1.0, null, voice())), listOf(SpeakerTurn(1.0, 2.0, 0)))
        val merged = RecordingMerge.merge(joinedId, "x", 0, listOf(source(idA, 10, ownA, spA), source(idB, 5, ownB)))
        val files = RecordingMerge.split(
            merged.parts, file(merged, RecordingFiles.TRANSCRIPT), file(merged, RecordingFiles.SPEAKERS),
            listOf(SplitSource(ownA, null, RecordingSpeakersCodec.encode(spA)), SplitSource(ownB, null, null)),
        )
        assertEquals(listOf(emptyList(), emptyList()), files.map { f -> f.map { it.name } })
    }

    @Test
    fun splitGivesUntranscribedPartsTheirSliceAndEachEmbeddingOnce() {
        val v = voice()
        val parts = listOf(RecordingPart(idA, 0.0, 10.0), RecordingPart(idB, 10.0, 20.0))
        val joinedText = transcript(Triple(1.0, 2.0, "eins"), Triple(12.0, 13.0, "zwei"))
        val joinedSpeakers = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 12.0, null, v)),
            listOf(SpeakerTurn(1.0, 3.0, 0), SpeakerTurn(10.0, 20.0, 0)))
        val files = RecordingMerge.split(
            parts, joinedText, RecordingSpeakersCodec.encode(joinedSpeakers),
            listOf(SplitSource(null, null, null), SplitSource(null, null, null)),
        )
        assertEquals(transcript(Triple(1.0, 2.0, "eins")), files[0].first { it.name == RecordingFiles.TRANSCRIPT }.content!!)
        assertEquals(transcript(Triple(2.0, 3.0, "zwei")), files[1].first { it.name == RecordingFiles.TRANSCRIPT }.content!!)
        val a = RecordingSpeakersCodec.decode(files[0].first { it.name == RecordingFiles.SPEAKERS }.content!!)
        val b = RecordingSpeakersCodec.decode(files[1].first { it.name == RecordingFiles.SPEAKERS }.content!!)
        assertFalse(a.speakers[0].hasEmbedding) // 2 s here, 10 s in part B
        assertTrue(b.speakers[0].hasEmbedding)
        assertEquals(listOf(SpeakerTurn(0.0, 10.0, 0)), b.turns)
    }

    @Test
    fun splitKeepsEachPartToItsOwnTimeWhenOneIsGone() {
        val parts = listOf(RecordingPart(idA, 0.0, 10.0), RecordingPart(idB, 10.0, 10.0), RecordingPart(idC, 20.0, 5.0))
        val joinedText = transcript(Triple(1.0, 2.0, "eins"), Triple(12.0, 13.0, "zwei"), Triple(21.0, 22.0, "drei"))
        val files = RecordingMerge.split(parts, joinedText, null, listOf(SplitSource(null, null, null), SplitSource.MISSING, SplitSource(null, null, null)))
        assertEquals(transcript(Triple(1.0, 2.0, "eins")), files[0].first { it.name == RecordingFiles.TRANSCRIPT }.content!!)
        assertEquals(emptyList(), files[1])
        assertEquals(transcript(Triple(1.0, 2.0, "drei")), files[2].first { it.name == RecordingFiles.TRANSCRIPT }.content!!)
    }

    @Test
    fun splitAfterRestoringTheOriginalRemovesThePartsCorrection() {
        val original = transcript(Triple(1.0, 2.0, "Halo"))
        val corrected = transcript(Triple(1.0, 2.0, "Hallo"))
        val parts = listOf(RecordingPart(idA, 0.0, 10.0), RecordingPart(idB, 10.0, 5.0))
        val files = RecordingMerge.split(
            parts, original, null,
            listOf(SplitSource(corrected, original, null), SplitSource(transcript(), null, null)),
        )
        assertEquals(original, files[0].first { it.name == RecordingFiles.TRANSCRIPT }.content!!)
        assertNull(files[0].first { it.name == RecordingFiles.TRANSCRIPT_ORIGINAL }.content)
    }

    @Test
    fun splitJoinsSpeakersTheUserJoined() {
        val ownA = transcript(Triple(1.0, 2.0, "a"), Triple(5.0, 6.0, "b"))
        val spA = RecordingSpeakerData(
            model,
            listOf(StoredSpeaker("S1", 4.0, null, voice()), StoredSpeaker("S2", 4.0, null, voice())),
            listOf(SpeakerTurn(0.0, 4.0, 0), SpeakerTurn(4.0, 8.0, 1)),
        )
        val parts = listOf(RecordingPart(idA, 0.0, 10.0), RecordingPart(idB, 10.0, 5.0))
        val joinedSpeakers = RecordingSpeakerData(model, listOf(StoredSpeaker("S1", 8.0, 3, null)), listOf(SpeakerTurn(0.0, 8.0, 0)))
        val files = RecordingMerge.split(
            parts, ownA, RecordingSpeakersCodec.encode(joinedSpeakers),
            listOf(SplitSource(ownA, null, RecordingSpeakersCodec.encode(spA)), SplitSource(transcript(), null, null)),
        )
        val a = RecordingSpeakersCodec.decode(files[0].first { it.name == RecordingFiles.SPEAKERS }.content!!)
        assertEquals(1, a.speakers.size)
        assertEquals(3L, a.speakers[0].personId)
        assertEquals(8.0, a.speakers[0].speechSeconds)
        assertEquals(setOf(0), a.turns.map { it.speaker }.toSet())
    }
}
