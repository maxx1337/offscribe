package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeletedPlaudRecordingsTest {
    private val serial = "8810ABCDEF012345" // synthetic

    @Test
    fun addRemoveAndRoundTrip() {
        val list = DeletedPlaudRecordings.EMPTY.adding(serial, 300).adding(serial, 100).adding("8810FFFFFFFFFFFF", 100)
        assertTrue(list.contains(serial, 100))
        assertFalse(list.contains(serial, 200))
        assertEquals(3, list.size)
        assertEquals(
            "offscribe-plaud-geloescht 1\n8810ABCDEF012345\t100\n8810ABCDEF012345\t300\n8810FFFFFFFFFFFF\t100\n",
            list.encode(),
        )
        assertEquals(list, DeletedPlaudRecordings.decode(list.encode()))
        val loadedAgain = list.removing(serial, 100)
        assertFalse(loadedAgain.contains(serial, 100))
        assertEquals(list, list.adding(serial, 100))
    }

    @Test
    fun missingBrokenOrForeignFilesGiveAnEmptyList() {
        assertEquals(DeletedPlaudRecordings.EMPTY, DeletedPlaudRecordings.decode(null))
        assertEquals(DeletedPlaudRecordings.EMPTY, DeletedPlaudRecordings.decode(""))
        assertEquals(DeletedPlaudRecordings.EMPTY, DeletedPlaudRecordings.decode("offscribe-plaud-geloescht 2\n$serial\t1\n"))
        val partly = DeletedPlaudRecordings.decode("offscribe-plaud-geloescht 1\n$serial\tx\n\t5\n$serial\t7\nkaputt\n")
        assertEquals(1, partly.size)
        assertTrue(partly.contains(serial, 7))
    }

    @Test
    fun serialsThatWouldBreakTheFileAreNotAdded() {
        assertEquals(0, DeletedPlaudRecordings.EMPTY.adding("", 1).adding("a\tb", 1).adding("a\nb", 1).size)
    }
}
