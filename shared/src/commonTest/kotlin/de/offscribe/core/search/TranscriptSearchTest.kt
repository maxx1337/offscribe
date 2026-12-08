package de.offscribe.core.search

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.speakers.RecordingSpeakerData
import de.offscribe.core.speakers.SpeakerTurn
import de.offscribe.core.speakers.StoredSpeaker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranscriptSearchTest {
    private val day = 24L * 60 * 60 * 1000

    private fun doc(id: String, at: Long, vararg texts: String, persons: List<Long?> = emptyList(), title: String = "Aufnahme $id") =
        SearchDocument(id, title, at, texts.mapIndexed { i, t -> TranscriptSegment(i * 10.0, i * 10.0 + 8, t) }, persons)

    private fun marked(hit: SearchHit) = buildString {
        var at = 0
        for (r in hit.highlights) {
            append(hit.snippet, at, r.start).append('[').append(hit.snippet, r.start, r.end).append(']')
            at = r.end
        }
        append(hit.snippet, at, hit.snippet.length)
    }

    @Test
    fun findsAllWordsIgnoringCaseAndAccents() {
        val docs = listOf(doc("a", 1000, "Wir treffen Frau Müller morgen.", "Das Budget steht.", "Müller kommt nicht."))
        val result = TranscriptSearch.search(docs, "MULLER morgen")
        assertEquals(1, result.hits.size)
        assertEquals(0, result.hits[0].pieceIndex)
        assertEquals("Wir treffen Frau [Müller] [morgen].", marked(result.hits[0]))
        assertEquals(2, TranscriptSearch.search(docs, "müller").hits.size)
        assertEquals("Das [Budget] steht.", marked(TranscriptSearch.search(docs, "budget").hits[0]))
    }

    @Test
    fun sharpSAndTypographicQuotes() {
        val docs = listOf(doc("a", 0, "Die Straße ist „gesperrt“."))
        assertEquals("Die [Straße] ist „gesperrt“.", marked(TranscriptSearch.search(docs, "strasse").hits[0]))
        assertEquals("Die [Straß]e ist „gesperrt“.", marked(TranscriptSearch.search(docs, "stras").hits[0]))
        assertEquals("Die Straße ist [„gesperrt“].", marked(TranscriptSearch.search(docs, "\"gesperrt\"").hits[0]))
    }

    @Test
    fun marksEveryOccurrenceAndMergesOverlaps() {
        val docs = listOf(doc("a", 0, "Anna, Annabell und anna."))
        assertEquals("[Anna], [Anna]bell und [anna].", marked(TranscriptSearch.search(docs, "anna").hits[0]))
        assertEquals("[Annab]ell", marked(TranscriptSearch.search(listOf(doc("b", 0, "Annabell")), "anna nab").hits[0]))
    }

    @Test
    fun shortQueriesFindNothing() {
        val docs = listOf(doc("a", 0, "a b c"))
        assertTrue(TranscriptSearch.search(docs, "").hits.isEmpty())
        assertTrue(TranscriptSearch.search(docs, " a ").hits.isEmpty())
        assertTrue(TranscriptSearch.terms("   ").isEmpty())
        assertEquals(listOf("ab", "cd"), TranscriptSearch.terms("  AB\tcd ab "))
        // Single letters would match nearly everything: left out.
        assertTrue(TranscriptSearch.terms("a b").isEmpty())
        assertEquals(listOf("herr"), TranscriptSearch.terms("Herr K"))
    }

    @Test
    fun moreAccentsAndDecomposedText() {
        val docs = listOf(doc("a", 0, "Musik von Dvořák.", "Frau Mu\u0308ller kommt."))
        assertEquals("Musik von [Dvořák].", marked(TranscriptSearch.search(docs, "dvorak").hits[0]))
        val nfd = TranscriptSearch.search(docs, "müller").hits.single()
        assertEquals("Frau [Mu\u0308ller] kommt.", marked(nfd))
        assertEquals("Frau [Mu\u0308]ller kommt.", marked(TranscriptSearch.search(docs, "mu").hits.first { it.pieceIndex == 1 }))
    }

    @Test
    fun matchesCutByTheSnippetEdgeKeepTheirVisiblePart() {
        val text = "ziel" + "x".repeat(300)
        val hit = TranscriptSearch.search(listOf(doc("a", 0, text)), "ziel xx").hits.single()
        assertTrue(hit.snippet.endsWith("…"))
        assertEquals(hit.snippet.length - 1, hit.highlights.last().end)
    }

    @Test
    fun newestRecordingFirstPiecesInOrder() {
        val docs = listOf(doc("alt", 1 * day, "Termin eins"), doc("neu", 5 * day, "Termin zwei", "noch ein Termin"))
        val result = TranscriptSearch.search(docs, "termin")
        assertEquals(listOf("neu" to 0, "neu" to 1, "alt" to 0), result.hits.map { it.recordingId to it.pieceIndex })
        assertEquals(10.0, result.hits[1].startSeconds)
        assertEquals(2, result.recordingCount)
        assertFalse(result.truncated)
    }

    @Test
    fun limitTruncatesButCountsAllRecordings() {
        val docs = listOf(doc("a", 2, "x1 ja", "ja", "ja"), doc("b", 1, "ja"))
        val result = TranscriptSearch.search(docs, "ja", limit = 2)
        assertEquals(2, result.hits.size)
        assertTrue(result.truncated)
        assertEquals(2, result.recordingCount)
    }

    @Test
    fun filtersByDateAndPerson() {
        val docs = listOf(
            doc("a", 10 * day, "Hallo von Anna", "Hallo von Ben", persons = listOf(1L, 2L)),
            doc("b", 2 * day, "Hallo nochmal", persons = listOf(1L)),
            doc("c", 9 * day, "Hallo ohne Sprecher"),
        )
        val since = SearchPeriod.WEEK.fromMillis(12 * day)
        assertEquals(5 * day, since)
        assertEquals(listOf("a", "a", "c"), TranscriptSearch.search(docs, "hallo", SearchFilter(fromMillis = since)).hits.map { it.recordingId })
        assertEquals(listOf("a" to 0, "b" to 0), TranscriptSearch.search(docs, "hallo", SearchFilter(personId = 1)).hits.map { it.recordingId to it.pieceIndex })
        assertEquals(listOf("a" to 0), TranscriptSearch.search(docs, "hallo", SearchFilter(personId = 1, fromMillis = since)).hits.map { it.recordingId to it.pieceIndex })
        assertEquals(listOf("b"), TranscriptSearch.search(docs, "hallo", SearchFilter(untilMillis = 3 * day)).hits.map { it.recordingId })
        assertEquals(null, SearchPeriod.ALL.fromMillis(12 * day))
    }

    @Test
    fun titleMatchesWhenNoPieceDoes() {
        val docs = listOf(doc("a", 0, "Über das Budget", title = "Teamrunde Budget"), doc("b", 0, "nichts", title = "Teamrunde März", persons = listOf(1L)))
        val result = TranscriptSearch.search(docs, "teamrunde")
        assertEquals(listOf("a" to SearchHit.TITLE, "b" to SearchHit.TITLE), result.hits.map { it.recordingId to it.pieceIndex }.sortedBy { it.first })
        assertEquals("[Teamrunde] März", marked(result.hits.first { it.recordingId == "b" }))
        // A piece hit wins over the title; with a speaker filter titles never match.
        assertEquals(listOf(0), TranscriptSearch.search(docs.take(1), "budget").hits.map { it.pieceIndex })
        assertTrue(TranscriptSearch.search(docs, "teamrunde", SearchFilter(personId = 1)).hits.isEmpty())
    }

    @Test
    fun longPiecesAreShortenedAroundTheMatch() {
        val words = (1..80).joinToString(" ") { "wort$it" }
        val text = "$words Zielwort $words"
        val hit = TranscriptSearch.search(listOf(doc("a", 0, text)), "zielwort").hits.single()
        assertTrue(hit.snippet.startsWith("…") && hit.snippet.endsWith("…"), hit.snippet)
        assertTrue(hit.snippet.length <= TranscriptSearch.SNIPPET_LENGTH + 2)
        assertEquals("Zielwort", hit.snippet.substring(hit.highlights[0].start, hit.highlights[0].end))
        // Cut at spaces: no partial words at the ends.
        assertTrue(hit.snippet.removePrefix("…").startsWith("wort"))
        assertFalse(hit.snippet.removeSuffix("…").endsWith(" "))
        val start = TranscriptSearch.search(listOf(doc("b", 0, "Zielwort $words")), "zielwort").hits.single()
        assertTrue(start.snippet.startsWith("Zielwort") && start.snippet.endsWith("…"))
    }

    @Test
    fun documentTakesConfirmedPersonsFromSpeakers() {
        val info = RecordingInfo("r1", RecordingSource.PHONE, "Test", 0)
        val pieces = listOf(TranscriptSegment(0.0, 4.0, "eins"), TranscriptSegment(5.0, 9.0, "zwei"), TranscriptSegment(20.0, 22.0, "drei"))
        val speakers = RecordingSpeakerData(
            "m",
            listOf(StoredSpeaker("S1", 4.0, 7L, null), StoredSpeaker("S2", 4.0, null, null)),
            listOf(SpeakerTurn(0.0, 4.5, 0), SpeakerTurn(4.5, 9.0, 1)),
        )
        assertEquals(listOf(7L, null, null), SearchDocument.of(info, pieces, speakers).piecePersons)
        assertEquals(emptyList(), SearchDocument.of(info, pieces, null).piecePersons)
    }
}
