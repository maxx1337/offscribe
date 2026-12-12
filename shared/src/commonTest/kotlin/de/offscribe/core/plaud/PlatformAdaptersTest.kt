package de.offscribe.core.plaud

import de.offscribe.core.testing.FakePlaudDevice
import de.offscribe.core.testing.InMemoryLink
import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import de.offscribe.core.testing.ToyRsa
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlatformAdaptersTest {
    private val serial = "8810ABCDEF012345"
    private val signature = ByteArray(256) { (it * 11).toByte() }
    private val identity = PlaudIdentity(serial, "user_9", signature, "-----BEGIN PUBLIC KEY-----\nX\n-----END PUBLIC KEY-----\n")
    private val file = PlaudAudioTestData.encrypt(OggTestData.opusFile(frames = 60), ByteArray(32) { 4 }, ToyRsa::wrap)
    private val recordings = mapOf(1_765_000_000L to file, 1_765_000_500L to ByteArray(333) { 8 })

    /** Callback-style platform code in front of the fake device, the way the Swift side drives the link. */
    private fun CoroutineScope.bridge(): Pair<CallbackPlaudLink, InMemoryLink> {
        val wire = InMemoryLink()
        lateinit var link: CallbackPlaudLink
        link = CallbackPlaudLink(244, { packet, done -> wire.toDevice.trySend(packet); done(null) }, onClose = {})
        launch { while (true) link.deliver(wire.toApp.receive()) }
        return link to wire
    }

    class MemoryStore : BlockingPlaudTransferStore {
        val partial = HashMap<Long, ByteArray>()
        val originals = HashMap<Long, ByteArray>()
        override fun isDownloaded(serial: String, sessionId: Long, sizeBytes: Long) = originals[sessionId]?.size?.toLong() == sizeBytes
        override fun partialLength(serial: String, sessionId: Long) = (partial[sessionId]?.size ?: 0).toLong()
        override fun discardPartial(serial: String, sessionId: Long) { partial.remove(sessionId) }
        override fun append(serial: String, sessionId: Long, startedAtSeconds: Long, offset: Long, bytes: ByteArray) {
            val current = partial[sessionId] ?: ByteArray(0)
            check(current.size.toLong() == offset)
            partial[sessionId] = current + bytes
        }
        override fun complete(serial: String, sessionId: Long, sizeBytes: Long, tailCheck: Int) {
            originals[sessionId] = partial.remove(sessionId)!!
        }
    }

    @Test
    fun swiftStyleLinkAndStoreDownloadEverything() = runTest {
        val (link, wire) = backgroundScope.bridge()
        backgroundScope.launch { FakePlaudDevice(wire, ToyRsa::wrap, signature, "user_9", recordings).run() }
        val store = MemoryStore()
        val downloader = PlaudDownloader(link, identity, ToyRsa.decryptor, 20, serial, store)
        val reports = ArrayList<String>()
        downloader.setReportListener { reports += it.describe() }
        assertTrue(downloader.statusLines().isEmpty())
        assertEquals(20, downloader.unlock().protocolVersion)
        assertEquals("Rauschunterdrückung und Pegelregelung: an", downloader.statusLines().first())
        assertEquals(listOf("Akku 93 %"), reports)
        val list = downloader.list()
        assertEquals(list.map { it.sessionId }, downloader.refresh().map { it.sessionId })
        assertEquals(0, downloader.onPhone(list[0]))
        val progress = ArrayList<Int>()
        // Not enough room: nothing is downloaded, the reason is a text for the user.
        val full = downloader.downloadPending(DeletedPlaudRecordings.EMPTY, 0) { _, _, _, _ -> error("no download expected") }
        assertTrue(full.failure!!.startsWith("Zu wenig freier Speicher"))
        assertTrue(full.downloaded.isEmpty())
        assertTrue(full.outOfSpace)
        assertTrue(store.originals.isEmpty())

        val result = downloader.downloadPending(DeletedPlaudRecordings.EMPTY, Long.MAX_VALUE) { index, count, _, _ -> progress += index; assertEquals(2, count) }
        assertNull(result.failure)
        assertFalse(result.disconnected)
        assertEquals(2, result.downloaded.size)
        assertContentEquals(file, store.originals[1_765_000_000L])
        assertTrue(progress.containsAll(listOf(1, 2)))
        assertEquals(file.size.toLong(), downloader.onPhone(list.first { it.sessionId == 1_765_000_000L }))
    }

    @Test
    fun swiftStyleDownloadOfOneSelectedRecording() = runTest {
        val (link, wire) = backgroundScope.bridge()
        backgroundScope.launch { FakePlaudDevice(wire, ToyRsa::wrap, signature, "user_9", recordings).run() }
        val store = MemoryStore()
        val downloader = PlaudDownloader(link, identity, ToyRsa.decryptor, 20, serial, store)
        downloader.unlock()
        val result = downloader.downloadOnly(listOf(1_765_000_000L), Long.MAX_VALUE) { index, count, _, _ -> assertEquals(1, index); assertEquals(1, count) }
        assertNull(result.failure)
        assertEquals(listOf(1_765_000_000L), result.downloaded.map { it.sessionId })
        assertEquals(setOf(1_765_000_000L), store.originals.keys)
        // Already on the phone: nothing to do.
        assertEquals(0, downloader.downloadOnly(listOf(1_765_000_000L), Long.MAX_VALUE) { _, _, _, _ -> error("no download expected") }.pendingCount)
    }

    @Test
    fun automaticTransferLoadsOnlyRecordingsNewerThanTheMark() = runTest {
        val (link, wire) = backgroundScope.bridge()
        backgroundScope.launch { FakePlaudDevice(wire, ToyRsa::wrap, signature, "user_9", recordings).run() }
        val store = MemoryStore()
        val downloader = PlaudDownloader(link, identity, ToyRsa.decryptor, 20, serial, store)
        downloader.unlock()
        // Switched on after the first recording: only the second one is new.
        val result = downloader.downloadNewerThan(1_765_000_000L, DeletedPlaudRecordings.EMPTY, Long.MAX_VALUE) { _, count, _, _ -> assertEquals(1, count) }
        assertNull(result.failure)
        assertEquals(listOf(1_765_000_500L), result.downloaded.map { it.sessionId })
        assertEquals(setOf(1_765_000_500L), store.originals.keys)
        // Nothing new any more.
        assertEquals(0, downloader.downloadNewerThan(1_765_000_000L, DeletedPlaudRecordings.EMPTY, Long.MAX_VALUE) { _, _, _, _ -> error("no download expected") }.pendingCount)
    }

    @Test
    fun recordingDeletedOnThePhoneIsNotLoadedAutomaticallyButByHand() = runTest {
        val (link, wire) = backgroundScope.bridge()
        backgroundScope.launch { FakePlaudDevice(wire, ToyRsa::wrap, signature, "user_9", recordings).run() }
        val store = MemoryStore()
        val downloader = PlaudDownloader(link, identity, ToyRsa.decryptor, 20, serial, store)
        downloader.unlock()
        val newRecording = 1_765_000_500L
        assertEquals(listOf(newRecording), downloader.downloadNewerThan(1_765_000_000L, DeletedPlaudRecordings.EMPTY, Long.MAX_VALUE) { _, _, _, _ -> }.downloaded.map { it.sessionId })
        // The user deletes it in the app: the folder is gone, the recorder still lists it (hard rule 2).
        store.originals.remove(newRecording)
        val deleted = DeletedPlaudRecordings.EMPTY.adding(serial, newRecording)
        val listed = downloader.list().first { it.sessionId == newRecording }
        assertEquals(0, downloader.onPhone(listed))
        // Automatic transfer leaves it deleted (before the fix it came back with the next list) ...
        assertEquals(0, downloader.downloadNewerThan(1_765_000_000L, deleted, Long.MAX_VALUE) { _, _, _, _ -> error("no download expected") }.pendingCount)
        assertTrue(store.originals.isEmpty())
        // ... a deleted recording of another recorder does not count ...
        assertEquals(1, downloader.downloadNewerThan(1_765_000_000L, DeletedPlaudRecordings.EMPTY.adding("OTHER", newRecording), 0) { _, _, _, _ -> }.pendingCount)
        // ... "Neue Aufnahmen laden" leaves it too ...
        assertEquals(0, downloader.downloadPending(deleted.adding(serial, 1_765_000_000L), Long.MAX_VALUE) { _, _, _, _ -> error("no download expected") }.pendingCount)
        // ... and loading it by hand works again.
        val again = downloader.downloadOnly(listOf(newRecording), Long.MAX_VALUE) { _, _, _, _ -> }
        assertNull(again.failure)
        assertEquals(setOf(newRecording), store.originals.keys)
    }

    @Test
    fun failedLinkStopsWaitingReceivesAndWrites() = runTest {
        val link = CallbackPlaudLink(244, { _, done -> done("Schreiben fehlgeschlagen") }, onClose = {})
        assertFailsWith<PlaudLinkClosedException> { link.write(byteArrayOf(1)) }
        link.fail("Rekorder getrennt")
        val error = assertFailsWith<PlaudLinkClosedException> { link.receive() }
        assertEquals("Rekorder getrennt", error.message)
        assertFailsWith<PlaudLinkClosedException> { link.write(byteArrayOf(1)) }
    }
}
