package de.offscribe.core.speakers

import de.offscribe.core.asr.TranscriptSegment
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic voices only (CLAUDE.md, rule 3). */
class SpeakerReviewTest {
    private val dim = 16
    private val model = DiarizationSettings.EMBEDDING_MODEL_ID
    private val random = Random(20261207)
    private val consent = Consent(1_000L, "mündlich, Testfall")

    private fun voice(): FloatArray = unit(FloatArray(dim) { random.nextFloat() * 2 - 1 })

    private fun sample(voice: FloatArray, noise: Double): FloatArray {
        val n = unit(FloatArray(dim) { random.nextFloat() * 2 - 1 })
        return FloatArray(dim) { (voice[it] + noise * n[it]).toFloat() }
    }

    private fun unit(v: FloatArray): FloatArray {
        val norm = sqrt(v.sumOf { it.toDouble() * it })
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    private fun recording(vararg speakers: Pair<FloatArray?, Double>): RecordingSpeakerData {
        val stored = speakers.mapIndexed { i, (e, s) -> StoredSpeaker("S${i + 1}", s, null, e) }
        val turns = speakers.indices.map { SpeakerTurn(it * 10.0, it * 10.0 + 8.0, it) }
        return RecordingSpeakerData(model, stored, turns)
    }

    @Test
    fun codecRoundTripKeepsEveryBit() {
        val e = voice()
        e[3] = -0.0f
        val data = RecordingSpeakerData(
            model,
            listOf(StoredSpeaker("S1", 42.5, null, e), StoredSpeaker("S2", 1.25, 7, null)),
            listOf(SpeakerTurn(0.0, 3.5, 0), SpeakerTurn(3.5, 4.75, 1), SpeakerTurn(5.0, 44.0, 0)),
        )
        val text = RecordingSpeakersCodec.encode(data)
        val back = RecordingSpeakersCodec.decode(text)
        assertEquals(data, back)
        assertEquals(e.map { it.toRawBits() }, back.speakers[0].embedding!!.map { it.toRawBits() })
        assertEquals(7L, back.speakers[1].personId)
        assertEquals(text, RecordingSpeakersCodec.encode(back))
    }

    @Test
    fun codecRejectsBrokenFiles() {
        val good = RecordingSpeakersCodec.encode(recording(voice() to 20.0))
        for (bad in listOf(
            "",
            "offscribe-sprecher 2\nmodell=x\n",
            "offscribe-sprecher 1\n",
            good.replace("\ns\t", "\nx\t"),
            good + "t\t0.0\t1.0\t5\n", // unknown speaker
            good + "t\t2.0\t1.0\t0\n", // end before start
            good.replace(Regex("\t[0-9a-f]{8}"), "\tzzzzzzzz"),
            good + "s\tS1\t1.0\t\t\n", // duplicate key
            "offscribe-sprecher 1\nmodell=m\ns\tS1\t1.0\t0\t\n",
            "offscribe-sprecher 1\nmodell=m\ns\tS1\t1.0\t\t00000000\n", // zero vector
            "offscribe-sprecher 1\nmodell=m\ns\tS1\t1.0\t3\t\ns\tS2\t1.0\t3\t\n", // one person twice
        )) {
            assertFailsWith<IllegalArgumentException>(bad) { RecordingSpeakersCodec.decode(bad) }
        }
    }

    @Test
    fun ofDiarizationKeepsEmbeddingsAndTurns() {
        val rs = RecordingSpeakers()
        val a = voice()
        rs.add(ChunkSpeakers(0.0, listOf(SpeakerTurn(0.0, 5.0, 0), SpeakerTurn(5.0, 5.2, 1)), mapOf(0 to a)))
        val data = RecordingSpeakerData.of(rs.result(), model)
        assertEquals(listOf("S1", "S2"), data.speakers.map { it.key })
        assertTrue(data.speakers[0].hasEmbedding)
        assertFalse(data.speakers[1].hasEmbedding)
        assertEquals(0, data.speakerOf(1.0, 2.0))
        assertNull(data.speakerOf(10.0, 11.0))
    }

    @Test
    fun suggestThenConfirmLearnsOnceAndDropsTheEmbedding() {
        val db = SpeakerDatabase(model, dim)
        val anna = voice()
        val a = db.addSpeaker("Anna", consent, 1)
        db.confirm(VoiceCluster("x", sample(anna, 0.3), 60.0), a.id, 2)

        val data = recording(sample(anna, 0.3) to 40.0, voice() to 30.0)
        val review = SpeakerReview(data, db)
        assertIs<Suggestion.Known>(review.suggestions[0])
        assertEquals("S1 (Anna?)", review.label(0))
        assertEquals("S2", review.label(1))
        // Export never carries a suggestion (E-018).
        val first = listOf(TranscriptSegment(1.0, 2.0, "Hallo."))
        assertEquals(listOf("S1"), review.exportLabels(first))
        val rows = review.rows()
        assertEquals(a.id, rows[0].suggestedPersonId)
        assertTrue(rows[0].status.startsWith("Vorschlag: Anna (Ähnlichkeit 0,"), rows[0].status)
        assertTrue(rows[0].canLearn)

        val result = SpeakerAssignment.assign(data, 0, a.id, db, 3)
        assertEquals(ConfirmResult.VOICE_PRINT_UPDATED, result.confirm)
        assertEquals(2, db.speaker(a.id)!!.voicePrint!!.count)
        assertFalse(result.data.speakers[0].hasEmbedding)
        assertEquals(a.id, result.data.speakers[0].personId)
        val after = SpeakerReview(result.data, db)
        assertEquals("Anna", after.label(0))
        assertEquals("bestätigt", after.rows()[0].status)
        assertFalse(after.rows()[0].canLearn)

        // Changing the decision does not learn again.
        val b = db.addSpeaker("Bernd", consent, 4)
        val changed = SpeakerAssignment.assign(result.data, 0, b.id, db, 5)
        assertNull(changed.confirm)
        assertNull(db.speaker(b.id)!!.voicePrint)
        assertEquals("Bernd", SpeakerReview(changed.data, db).label(0))
    }

    @Test
    fun newPersonWithoutConsentGetsOnlyAName() {
        val db = SpeakerDatabase(model, dim)
        val data = recording(voice() to 40.0)
        val r = SpeakerAssignment.assignNew(data, 0, "  Carla ", null, db, 10)
        assertEquals(ConfirmResult.NO_CONSENT_NOTHING_STORED, r.confirm)
        val carla = db.speaker(r.personId)!!
        assertEquals("Carla", carla.name)
        assertNull(carla.voicePrint)
        assertFalse(r.data.speakers[0].hasEmbedding, "without consent the embedding must not stay either")
        assertEquals("Carla", SpeakerReview(r.data, db).label(0))
        assertTrue(r.note!!.contains("Ohne Einwilligung"))
    }

    @Test
    fun newPersonWithConsentGetsAVoicePrintAndIsRecognizedNextTime() {
        val db = SpeakerDatabase(model, dim)
        val dora = voice()
        val r = SpeakerAssignment.assignNew(recording(sample(dora, 0.3) to 45.0), 0, "Dora", consent, db, 10)
        assertEquals(ConfirmResult.VOICE_PRINT_UPDATED, r.confirm)
        val next = SpeakerReview(recording(voice() to 30.0, sample(dora, 0.3) to 50.0), db)
        assertEquals("S2 (Dora?)", next.label(1))
        assertEquals("S1", next.label(0))
    }

    @Test
    fun aPersonIsOneSpeakerPerRecording() {
        val db = SpeakerDatabase(model, dim)
        val anna = voice()
        val a = db.addSpeaker("Anna", consent, 1)
        db.confirm(VoiceCluster("x", sample(anna, 0.2), 60.0), a.id, 2)
        // Both clusters resemble Anna; once S2 is confirmed as Anna, S1 is no longer suggested as Anna.
        val data = recording(sample(anna, 0.25) to 40.0, sample(anna, 0.25) to 40.0)
        val confirmed = SpeakerAssignment.assign(data, 1, a.id, db, 3).data
        assertNull(SpeakerReview(confirmed, db).suggestions[0] as? Suggestion.Known)
        // Moving Anna to S1 frees S2.
        val moved = SpeakerAssignment.assign(confirmed, 0, a.id, db, 4).data
        assertEquals(a.id, moved.speakers[0].personId)
        assertNull(moved.speakers[1].personId)
    }

    @Test
    fun deletedPersonFallsBackToKeyAndUnassignWorks() {
        val db = SpeakerDatabase(model, dim)
        val r = SpeakerAssignment.assignNew(recording(voice() to 40.0), 0, "Emil", null, db, 1)
        db.deleteSpeaker(r.personId)
        val review = SpeakerReview(r.data, db)
        assertEquals("S1", review.label(0))
        assertEquals("Person gelöscht", review.rows()[0].status)
        assertNull(SpeakerAssignment.unassign(r.data, 0).speakers[0].personId)
        assertFailsWith<NoSuchElementException> { SpeakerAssignment.assign(r.data, 0, r.personId, db, 2) }
    }

    @Test
    fun otherModelOrTooShortGivesNoSuggestion() {
        val db = SpeakerDatabase(model, dim)
        val v = voice()
        val a = db.addSpeaker("Anna", consent, 1)
        db.confirm(VoiceCluster("x", v, 60.0), a.id, 2)
        val other = RecordingSpeakerData("anderes-modell", listOf(StoredSpeaker("S1", 40.0, null, v)), emptyList())
        val review = SpeakerReview(other, db)
        assertNull(review.suggestions[0])
        assertEquals("unbekannt (anderes Sprechermodell)", review.rows()[0].status)
        assertFalse(review.rows()[0].canLearn)
        // Assigning across models only sets the name.
        assertNull(SpeakerAssignment.assign(other, 0, a.id, db, 3).confirm)

        val short = SpeakerReview(recording(v to 1.0), db)
        assertIs<Suggestion.TooShort>(short.suggestions[0])
        assertEquals("zu wenig Sprache für einen Vorschlag", short.rows()[0].status)
    }

    @Test
    fun formatUsesNamesAndWithoutEmbeddingsKeepsThem() {
        val db = SpeakerDatabase(model, dim)
        val r = SpeakerAssignment.assignNew(recording(voice() to 40.0, voice() to 30.0), 1, "Finn", null, db, 1)
        val segments = listOf(TranscriptSegment(1.0, 3.0, "Hallo."), TranscriptSegment(11.0, 14.0, "Moin."), TranscriptSegment(50.0, 51.0, "…"))
        val review = SpeakerReview(r.data, db)
        assertEquals("[0:01] S1: Hallo.\n[0:11] Finn: Moin.\n[0:50] …", review.format(segments))
        assertEquals(listOf("S1", "Finn", null), review.pieceLabels(segments))
        assertEquals(listOf("S1", "Finn", null), review.exportLabels(segments))
        val stripped = r.data.withoutEmbeddings()
        assertFalse(stripped.hasEmbeddings)
        assertTrue(r.data.hasEmbeddings)
        assertEquals("Finn", SpeakerReview(stripped, db).label(1))
    }

    @Test
    fun suggestCanExcludePeople() {
        val db = SpeakerDatabase(model, dim)
        val v = voice()
        val a = db.addSpeaker("Anna", consent, 1)
        db.confirm(VoiceCluster("x", v, 60.0), a.id, 2)
        val c = listOf(VoiceCluster("S1", sample(v, 0.1), 40.0))
        assertIs<Suggestion.Known>(db.suggest(c).single())
        assertIs<Suggestion.Unknown>(db.suggest(c, setOf(a.id)).single())
    }

    @Test
    fun transcribingAgainKeepsDecisionsAndNeverLearnsTwice() {
        val db = SpeakerDatabase(model, dim)
        val anna = voice()
        val old = recording(sample(anna, 0.3) to 40.0, voice() to 30.0, voice() to 20.0) // turns 0–8, 10–18, 20–28
        val decided = SpeakerAssignment.assignNew(old, 0, "Anna", consent, db, 1).data
        assertEquals(1, db.speakers.single().voicePrint!!.count)

        // The new diarization numbers differently and finds a fourth speaker without overlap.
        val fresh = RecordingSpeakerData(
            model,
            listOf(
                StoredSpeaker("S1", 30.0, null, voice()),
                StoredSpeaker("S2", 40.0, null, sample(anna, 0.3)),
                StoredSpeaker("S3", 5.0, null, voice()),
            ),
            listOf(SpeakerTurn(9.0, 18.0, 0), SpeakerTurn(0.0, 8.5, 1), SpeakerTurn(40.0, 45.0, 2)),
        )
        val merged = fresh.carryOver(decided)
        assertEquals(db.speakers.single().id, merged.speakers[1].personId)
        assertFalse(merged.speakers[1].hasEmbedding, "Anna's voice from this recording is already learned")
        assertNull(merged.speakers[0].personId)
        assertTrue(merged.speakers[0].hasEmbedding, "undecided speakers keep their embedding")
        assertTrue(merged.speakers[2].hasEmbedding)
        assertEquals("Anna", SpeakerReview(merged, db).label(1))

        val cleared = decided.cleared()
        assertTrue(cleared.speakers.all { it.personId == null && !it.hasEmbedding })
    }

    @Test
    fun mergingTwoSpeakersJoinsTurnsAndAveragesUndecidedEmbeddings() {
        val a = voice()
        val b = voice()
        // S1 0–8, S2 10–18, S3 20–28
        val data = recording(a to 30.0, b to 20.0, sample(a, 0.1) to 10.0)
        val merged = data.merged(2, 0)
        assertEquals(listOf("S1", "S2"), merged.speakers.map { it.key })
        assertEquals(40.0, merged.speakers[0].speechSeconds, 1e-9)
        assertEquals(listOf(0, 1, 0), merged.turns.map { it.speaker })
        val expected = ClusterEmbedding().apply {
            add(data.speakers[0].embedding!!, 30.0)
            add(data.speakers[2].embedding!!, 10.0)
        }.result()!!
        assertTrue(merged.speakers[0].embedding!!.contentEquals(expected))
        // Merging the first two renumbers by first appearance.
        val other = data.merged(0, 1)
        assertEquals(listOf("S1", "S2"), other.speakers.map { it.key })
        assertEquals(listOf(0, 0, 1), other.turns.map { it.speaker })
    }

    @Test
    fun mergingKeepsTheConfirmedPersonAndDropsTheEmbedding() {
        val db = SpeakerDatabase(model, dim)
        val anna = voice()
        val data = recording(sample(anna, 0.2) to 40.0, sample(anna, 0.2) to 15.0, voice() to 20.0)
        val r = SpeakerAssignment.assignNew(data, 0, "Anna", consent, db, 1)
        val merged = r.data.merged(1, 0)
        assertEquals(r.personId, merged.speakers[0].personId)
        assertFalse(merged.speakers[0].hasEmbedding, "the same voice must never be learned twice")
        assertEquals(55.0, merged.speakers[0].speechSeconds, 1e-9)
        assertEquals("Anna", SpeakerReview(merged, db).label(0))

        // Two different confirmed people are never one speaker.
        val emil = SpeakerAssignment.assignNew(r.data, 2, "Emil", null, db, 2).data
        assertFalse(emil.canMerge(0, 2))
        assertFailsWith<IllegalArgumentException> { emil.merged(0, 2) }
        assertFalse(emil.canMerge(1, 1))
    }

    @Test
    fun reducedToJoinsTheMostSimilarVoicesFirst() {
        val a = voice()
        val b = voice()
        val c = voice()
        // Seven speakers found, three voices: a split in three, b in two; S7 has no embedding (very short).
        val data = recording(
            a to 60.0, b to 50.0, c to 40.0, sample(a, 0.1) to 12.0, sample(b, 0.1) to 9.0, sample(a, 0.15) to 6.0, null to 0.4,
        )
        val three = data.reducedTo(3)
        assertEquals(3, three.speakers.size)
        val byStart = three.turns.map { it.speaker }
        // a: turns 0, 3, 5; b: 1, 4; c: 2; the short one (6) joins the speaker nearest in time (turn 5, a).
        assertEquals(byStart[0], byStart[3])
        assertEquals(byStart[0], byStart[5])
        assertEquals(byStart[0], byStart[6])
        assertEquals(byStart[1], byStart[4])
        assertEquals(3, setOf(byStart[0], byStart[1], byStart[2]).size)
        assertEquals(data.speakers.sumOf { it.speechSeconds }, three.speakers.sumOf { it.speechSeconds }, 1e-9)

        assertEquals(1, data.reducedTo(1).speakers.size)
        assertEquals(data, data.reducedTo(7))
        assertFailsWith<IllegalArgumentException> { data.reducedTo(0) }
    }

    @Test
    fun reducedToNeverJoinsTwoConfirmedPeople() {
        val db = SpeakerDatabase(model, dim)
        var data = recording(voice() to 40.0, voice() to 30.0, voice() to 10.0)
        data = SpeakerAssignment.assignNew(data, 0, "Anna", null, db, 1).data
        data = SpeakerAssignment.assignNew(data, 1, "Emil", null, db, 2).data
        val one = data.reducedTo(1)
        assertEquals(2, one.speakers.size, "Anna and Emil stay apart")
        assertEquals(setOf("Anna", "Emil"), SpeakerReview(one, db).labels.toSet())
    }

    @Test
    fun mergingWithADroppedEmbeddingKeepsNoEmbedding() {
        // S1 has a lot of speech but its embedding was dropped (e.g. learned, then unassigned); S2 is undecided.
        val data = RecordingSpeakerData(
            model,
            listOf(StoredSpeaker("S1", 300.0, null, null), StoredSpeaker("S2", 10.0, null, voice()), StoredSpeaker("S3", 1.0, null, null)),
            listOf(SpeakerTurn(0.0, 300.0, 0), SpeakerTurn(300.0, 310.0, 1), SpeakerTurn(310.0, 311.0, 2)),
        )
        assertFalse(data.merged(0, 1).speakers[0].hasEmbedding, "10 s of embedding must not stand for 310 s")
        // A speaker too short to embed may join and keeps the other's embedding.
        assertTrue(data.merged(1, 2).speakers[1].hasEmbedding)
        // "Zu viele?": the long speaker without embedding is no "tiny" speaker; the 1-s one goes first, by time.
        val two = data.reducedTo(2)
        assertEquals(listOf(0, 1, 1), two.turns.map { it.speaker })
        assertTrue(data.canReduce)
    }

    @Test
    fun splitAgainAfterAManualJoinNeverLearnsTwice() {
        val db = SpeakerDatabase(model, dim)
        val anna = voice()
        // S1 and S3 are Anna, split by the diarization; the user joins them and confirms Anna with consent.
        val split = recording(sample(anna, 0.2) to 30.0, voice() to 30.0, sample(anna, 0.2) to 20.0)
        val joined = split.merged(0, 2)
        val confirmed = SpeakerAssignment.assignNew(joined, 0, "Anna", consent, db, 1).data
        // Transcribing again splits Anna once more: neither half may keep its embedding.
        val again = split.carryOver(confirmed)
        assertEquals(db.speakers.single().id, again.speakers[0].personId)
        assertFalse(again.speakers[0].hasEmbedding)
        assertNull(again.speakers[2].personId)
        assertFalse(again.speakers[2].hasEmbedding, "the other half of Anna was learned too")
        assertTrue(again.speakers[1].hasEmbedding)
    }

    @Test
    fun twoConfirmedPeopleCannotBeReduced() {
        val db = SpeakerDatabase(model, dim)
        var data = recording(voice() to 40.0, voice() to 30.0)
        data = SpeakerAssignment.assignNew(data, 0, "Anna", null, db, 1).data
        data = SpeakerAssignment.assignNew(data, 1, "Emil", null, db, 2).data
        assertFalse(data.canReduce)
    }
}
