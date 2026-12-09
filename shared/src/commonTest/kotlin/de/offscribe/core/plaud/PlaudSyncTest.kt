package de.offscribe.core.plaud

import de.offscribe.core.testing.FakePlaudDevice
import de.offscribe.core.testing.InMemoryLink
import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import de.offscribe.core.testing.ToyRsa
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaudSyncTest {
    private val serial = "8810ABCDEF012345"
    private val signature = ByteArray(256) { (it * 7).toByte() }
    private val token = "user_42"
    private val identity = PlaudIdentity(serial, token, signature, "-----BEGIN PUBLIC KEY-----\nTEST\n-----END PUBLIC KEY-----\n")
    private val first = PlaudAudioTestData.encrypt(OggTestData.opusFile(frames = 120), ByteArray(32) { it.toByte() }, ToyRsa::wrap)
    private val recordings = mapOf(1_765_000_100L to ByteArray(900) { 3 }, 1_765_000_000L to first, 1_765_000_200L to ByteArray(0))

    /** In-memory stand-in for the platform's recording folder. */
    class MemoryStore : PlaudTransferStore {
        val partial = HashMap<Long, ByteArray>()
        val originals = HashMap<Long, ByteArray>()
        val tailChecks = HashMap<Long, Int?>()
        override suspend fun isDownloaded(serial: String, recording: DeviceRecording) = recording.sessionId in originals
        override suspend fun partialLength(serial: String, recording: DeviceRecording) = (partial[recording.sessionId]?.size ?: 0).toLong()
        override suspend fun discardPartial(serial: String, recording: DeviceRecording) { partial.remove(recording.sessionId) }
        override suspend fun append(serial: String, recording: DeviceRecording, offset: Long, bytes: ByteArray) {
            val current = partial[recording.sessionId] ?: ByteArray(0)
            check(offset == current.size.toLong()) { "append at $offset, file has ${current.size}" }
            partial[recording.sessionId] = current + bytes
        }
        override suspend fun complete(serial: String, recording: DeviceRecording, tailCheck: Int?) {
            originals[recording.sessionId] = partial.remove(recording.sessionId)!!
            tailChecks[recording.sessionId] = tailCheck
        }
    }

    private suspend fun TestScope.connect(options: FakePlaudDevice.Options = FakePlaudDevice.Options()): PlaudClient {
        val link = InMemoryLink()
        val device = FakePlaudDevice(link, ToyRsa::wrap, signature, token, recordings, options)
        backgroundScope.launch { device.run() }
        return PlaudClient(link, identity, ToyRsa.decryptor, protocolVersion = 20).also { it.unlock() }
    }

    @Test
    fun downloadsMissingRecordingsOldestFirstAndSkipsEmptyOnes() = runTest {
        val store = MemoryStore()
        val client = connect()
        val sync = PlaudSync(client, serial, store)
        val pending = sync.pending(client.listRecordings())
        assertEquals(listOf(1_765_000_000L, 1_765_000_100L), pending.map { it.sessionId })

        val outcomes = sync.download(pending)
        assertTrue(outcomes.all { it is PlaudSync.Outcome.Downloaded })
        assertContentEquals(first, store.originals[1_765_000_000L])
        assertContentEquals(recordings[1_765_000_100L], store.originals[1_765_000_100L])
        assertEquals(0xffff, store.tailChecks[1_765_000_000L])

        // A second run finds nothing to do.
        assertEquals(emptyList(), sync.pending(client.listRecordings()))
    }

    @Test
    fun downloadsOnlyTheSelectedRecordings() = runTest {
        val store = MemoryStore()
        val client = connect()
        val sync = PlaudSync(client, serial, store)
        // A vanished ID and an empty recording in the selection are ignored.
        val pending = sync.pending(client.listRecordings(), only = setOf(1_765_000_100L, 1_765_000_200L, 42L))
        assertEquals(listOf(1_765_000_100L), pending.map { it.sessionId })
        sync.download(pending)
        assertEquals(setOf(1_765_000_100L), store.originals.keys)
        assertEquals(emptyList(), sync.pending(client.listRecordings(), only = setOf(1_765_000_100L)))
        assertEquals(listOf(1_765_000_000L), sync.pending(client.listRecordings()).map { it.sessionId })
    }

    @Test
    fun resumesAfterALostConnection() = runTest {
        val store = MemoryStore()
        val broken = connect(FakePlaudDevice.Options(goSilentAtOffset = 400))
        val brokenSync = PlaudSync(broken, serial, store)
        val outcomes = brokenSync.download(brokenSync.pending(broken.listRecordings()))
        // The first recording fails after 400 bytes, the run stops there.
        assertEquals(1, outcomes.size)
        val failed = assertIs<PlaudSync.Outcome.Failed>(outcomes.single())
        assertIs<PlaudTimeoutException>(failed.error)
        assertEquals(400, store.partial[1_765_000_000L]!!.size)
        assertTrue(store.originals.isEmpty())

        val client = connect()
        val sync = PlaudSync(client, serial, store)
        val progress = ArrayList<Long>()
        val second = sync.download(sync.pending(client.listRecordings())) { r, received, _ ->
            if (r.sessionId == 1_765_000_000L) progress += received
        }
        val resumed = assertIs<PlaudSync.Outcome.Downloaded>(second[0])
        assertEquals(400, resumed.resumedFrom)
        assertEquals(400, progress.first())
        assertContentEquals(first, store.originals[1_765_000_000L])
        assertEquals(2, store.originals.size)
    }

    @Test
    fun completeButUnfinishedDownloadOnlyNeedsTheLastStep() = runTest {
        val store = MemoryStore()
        store.partial[1_765_000_100L] = recordings.getValue(1_765_000_100L)
        val client = connect()
        val sync = PlaudSync(client, serial, store)
        val recording = client.listRecordings().first { it.sessionId == 1_765_000_100L }
        val outcome = assertIs<PlaudSync.Outcome.Downloaded>(sync.download(listOf(recording)).single())
        assertNull(outcome.tailCheck)
        assertContentEquals(recordings[1_765_000_100L], store.originals[1_765_000_100L])
    }

    @Test
    fun oversizedPartialFileIsDiscarded() = runTest {
        val store = MemoryStore()
        store.partial[1_765_000_100L] = ByteArray(5000)
        val client = connect()
        val sync = PlaudSync(client, serial, store)
        val recording = client.listRecordings().first { it.sessionId == 1_765_000_100L }
        val outcome = assertIs<PlaudSync.Outcome.Downloaded>(sync.download(listOf(recording)).single())
        assertEquals(0, outcome.resumedFrom)
        assertContentEquals(recordings[1_765_000_100L], store.originals[1_765_000_100L])
    }
}
