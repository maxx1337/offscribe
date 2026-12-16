package de.offscribe.core.plaud

import kotlin.time.Duration.Companion.milliseconds

import de.offscribe.core.errors.StorageCheck
import de.offscribe.core.errors.StorageVerdict
import de.offscribe.core.errors.UserMessages
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Sends one packet and calls [done] once the stack accepted it (null) or failed (message). */
fun interface PlaudPacketWriter {
    fun write(packet: ByteArray, done: (error: String?) -> Unit)
}

/**
 * [PlaudLink] for platform code that works with callbacks instead of coroutines (CoreBluetooth in Swift, which
 * cannot implement Kotlin `suspend` functions): the platform passes a [PlaudPacketWriter], hands every
 * notification to [deliver] and calls [fail] when the connection drops. Writes are sent one at a time.
 */
class CallbackPlaudLink(
    override val maxWriteLength: Int,
    private val writer: PlaudPacketWriter,
    private val onClose: () -> Unit,
) : PlaudLink {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val writeLock = Mutex()
    private var failure: String? = null

    /** A notification from the recorder (characteristic 0x2BB0). */
    fun deliver(packet: ByteArray) {
        incoming.trySend(packet.copyOf())
    }

    /** The connection is gone; a waiting [receive] or later [write] fails with [message]. */
    fun fail(message: String) {
        if (failure == null) failure = message
        incoming.close(PlaudLinkClosedException(message))
    }

    override suspend fun write(packet: ByteArray) {
        require(packet.size <= maxWriteLength) { "Packet of ${packet.size} bytes exceeds $maxWriteLength" }
        writeLock.withLock {
            failure?.let { throw PlaudLinkClosedException(it) }
            suspendCancellableCoroutine { continuation ->
                writer.write(packet) { error ->
                    if (!continuation.isActive) return@write
                    if (error == null) continuation.resume(Unit) else continuation.resumeWithException(PlaudLinkClosedException(error))
                }
            }
        }
    }

    override suspend fun receive(): ByteArray = try {
        incoming.receive()
    } catch (e: ClosedReceiveChannelException) {
        throw PlaudLinkClosedException(failure ?: "Verbindung getrennt")
    }

    override suspend fun close() {
        if (failure == null) fail("Verbindung geschlossen")
        onClose()
    }
}

open class PlaudLinkClosedException(message: String) : PlaudProtocolException(message)

/** The connection closed during [PlaudClient.unlock]; [steps] says how far it got (opcodes and sizes only). */
class PlaudUnlockInterrupted(reason: String, val steps: List<String>, val protocolVersion: Int) :
    PlaudLinkClosedException("$reason during unlock (protocol $protocolVersion) after: ${steps.joinToString("; ").ifEmpty { "-" }}")

/**
 * [PlaudTransferStore] without `suspend`, for platform code in Swift. Methods may throw; Swift sees them as
 * `throws`. [PlaudTransferStore.Companion.of] adapts it for [PlaudSync].
 */
interface BlockingPlaudTransferStore {
    // Not @Throws: Objective-C cannot map a throwing method that returns Boolean or Long.
    fun isDownloaded(serial: String, sessionId: Long, sizeBytes: Long): Boolean
    fun partialLength(serial: String, sessionId: Long): Long
    @Throws(Exception::class) fun discardPartial(serial: String, sessionId: Long)
    @Throws(Exception::class) fun append(serial: String, sessionId: Long, startedAtSeconds: Long, offset: Long, bytes: ByteArray)
    /** [tailCheck] < 0 means none (Swift has no nullable Int across the bridge without boxing). */
    @Throws(Exception::class) fun complete(serial: String, sessionId: Long, sizeBytes: Long, tailCheck: Int)
}

/** Wraps a [BlockingPlaudTransferStore] for [PlaudSync]. */
fun BlockingPlaudTransferStore.asTransferStore(): PlaudTransferStore {
    val blocking = this
    return object : PlaudTransferStore {
        override suspend fun isDownloaded(serial: String, recording: DeviceRecording) =
            blocking.isDownloaded(serial, recording.sessionId, recording.sizeBytes)
        override suspend fun partialLength(serial: String, recording: DeviceRecording) = blocking.partialLength(serial, recording.sessionId)
        override suspend fun discardPartial(serial: String, recording: DeviceRecording) = blocking.discardPartial(serial, recording.sessionId)
        override suspend fun append(serial: String, recording: DeviceRecording, offset: Long, bytes: ByteArray) =
            blocking.append(serial, recording.sessionId, recording.sessionId, offset, bytes)
        override suspend fun complete(serial: String, recording: DeviceRecording, tailCheck: Int?) =
            blocking.complete(serial, recording.sessionId, recording.sizeBytes, tailCheck ?: -1)
    }
}

/**
 * Entry point for Swift: unlock, list and download with one object, so the iOS app does not juggle [PlaudClient]
 * and [PlaudSync] (and their Kotlin-only types) itself. Call from the main thread.
 */
class PlaudDownloader(
    link: PlaudLink,
    identity: PlaudIdentity,
    rsa: de.offscribe.core.crypto.RsaPkcs1Decryptor,
    protocolVersion: Int,
    private val serial: String,
    store: BlockingPlaudTransferStore,
    /** The account's ECC key for protocol 22 (E-035); null if the setup did not get it. */
    ecc: de.offscribe.core.crypto.EccP256? = null,
) {
    private val client = PlaudClient(link, identity, rsa, protocolVersion, ecc = ecc)
    private val sync = PlaudSync(client, serial, store.asTransferStore())
    private val transferStore = store.asTransferStore()

    /** Progress of [downloadPending]: recording index (from 1), count, bytes on the phone, size. */
    fun interface Progress {
        fun update(index: Int, count: Int, received: Long, total: Long)
    }

    /**
     * Result of [downloadPending]: what arrived completely and why it stopped early (null if not), as a text for
     * the user ([UserMessages]); [disconnected] when the recorder connection was lost, [outOfSpace] when nothing
     * started for lack of space (the connection stays usable).
     */
    class Result(
        val downloaded: List<DeviceRecording>,
        val pendingCount: Int,
        val failure: String?,
        val disconnected: Boolean,
        val outOfSpace: Boolean,
    )

    /** Receives packets the recorder sends on its own ([DeviceReport]), on the calling (main) thread. */
    fun interface ReportListener {
        fun report(report: DeviceReport)
    }

    fun setReportListener(listener: ReportListener?) {
        client.onReport = listener?.let { l -> { r: DeviceReport -> l.report(r) } }
    }

    @Throws(Exception::class)
    suspend fun unlock(): HandshakeInfo = client.unlock()

    /** See [PlaudClient.pollReports]; call in a loop while idle. Fails when the connection is gone. */
    @Throws(Exception::class)
    suspend fun pollReports(windowMillis: Long) {
        client.pollReports(windowMillis.milliseconds)
    }

    /** Status lines for the connected recorder ([PlaudStatus.lines]); empty before [unlock]. */
    fun statusLines(): List<String> = client.handshake?.let(PlaudStatus::lines) ?: emptyList()

    @Throws(Exception::class)
    suspend fun list(): List<DeviceRecording> = client.listRecordings()

    /** Battery of the recorder (command 9); also reported to the listener. */
    @Throws(Exception::class)
    suspend fun battery(): RecorderBattery = timeoutAsPlaud { client.battery() }

    /** Starts a recording on the recorder (E-024); returns its `session_id`. */
    @Throws(Exception::class)
    suspend fun startRecording(): Long = timeoutAsPlaud { client.startRecording() }

    @Throws(Exception::class)
    suspend fun pauseRecording(sessionId: Long) = timeoutAsPlaud { client.pauseRecording(sessionId) }

    @Throws(Exception::class)
    suspend fun resumeRecording(sessionId: Long) = timeoutAsPlaud { client.resumeRecording(sessionId) }

    @Throws(Exception::class)
    suspend fun stopRecording(): Long = timeoutAsPlaud { client.stopRecording() }

    /** The recording mode (setting 0x20); null if unknown. */
    @Throws(Exception::class)
    suspend fun recordingMode(): RecordingMode? = timeoutAsPlaud { client.recordingMode() }

    @Throws(Exception::class)
    suspend fun setRecordingMode(mode: RecordingMode) = timeoutAsPlaud { client.setRecordingMode(mode) }

    /** A timeout becomes [PlaudTimeoutException], so Swift can tell it from a cancellation. */
    private suspend fun <T> timeoutAsPlaud(block: suspend () -> T): T = try {
        block()
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw PlaudTimeoutException("No answer: ${e.message}")
    }

    /** The recorder's "Autom. App-Übertragung" (iBeacon) on or off (E-029); returns the confirmed value. */
    @Throws(Exception::class)
    suspend fun setAutoTransfer(on: Boolean): Boolean = try {
        client.setAutoTransfer(on)
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw PlaudTimeoutException("No setting answer: ${e.message}")
    }

    /**
     * Like [list], for "Liste aktualisieren" on an open connection: no answer in time becomes a
     * [PlaudTimeoutException] instead of a cancellation, so Swift can tell it from the user's "Abbrechen".
     */
    @Throws(Exception::class)
    suspend fun refresh(): List<DeviceRecording> = try {
        client.listRecordings()
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw PlaudTimeoutException("No list answer: ${e.message}")
    }

    /** Bytes of [recording] already on the phone. */
    @Throws(Exception::class)
    suspend fun onPhone(recording: DeviceRecording): Long =
        if (transferStore.isDownloaded(serial, recording)) recording.sizeBytes else transferStore.partialLength(serial, recording)

    /**
     * Downloads what is missing, except recordings the user deleted on the phone ([deleted]). [freeBytes]: free space
     * on the phone; when it is not enough for the pending recordings ([StorageCheck.beforeDownload]) nothing is
     * downloaded and [Result.failure] says why.
     */
    @Throws(Exception::class)
    suspend fun downloadPending(deleted: DeletedPlaudRecordings, freeBytes: Long, progress: Progress): Result =
        download(null, freeBytes, progress, deleted = deleted)

    /**
     * Like [downloadPending], but only the recordings with these session IDs (the user's selection, or the one
     * recording for "Laden und abspielen"). Recordings already on the phone are skipped.
     */
    @Throws(Exception::class)
    suspend fun downloadOnly(sessionIds: List<Long>, freeBytes: Long, progress: Progress): Result =
        download(sessionIds.toSet(), freeBytes, progress)

    /**
     * Automatic transfer (E-025): only recordings started after [newerThan] ([AutoSyncRecorder.newerThan]) that are not
     * on the phone yet and not deleted by the user ([deleted]). One list request; [Result.pendingCount] 0 when there
     * is nothing new.
     */
    @Throws(Exception::class)
    suspend fun downloadNewerThan(newerThan: Long, deleted: DeletedPlaudRecordings, freeBytes: Long, progress: Progress): Result {
        val listing = client.listRecordings()
        val ids = AutoSyncPolicy.toLoad(listing, newerThan, serial, deleted) { false }.toSet()
        return download(ids, freeBytes, progress, listing)
    }

    private suspend fun download(
        only: Set<Long>?,
        freeBytes: Long,
        progress: Progress,
        listing: List<DeviceRecording>? = null,
        deleted: DeletedPlaudRecordings = DeletedPlaudRecordings.EMPTY,
    ): Result {
        val pending = sync.pending(listing ?: client.listRecordings(), only, deleted)
        val missing = pending.sumOf { maxOf(0L, it.sizeBytes - transferStore.partialLength(serial, it)) }
        val space = StorageCheck.beforeDownload(freeBytes, missing, pending.sumOf { it.sizeBytes })
        if (space is StorageVerdict.Blocked) return Result(emptyList(), pending.size, space.message, disconnected = false, outOfSpace = true)
        val outcomes = sync.download(pending) { r, received, total -> progress.update(pending.indexOf(r) + 1, pending.size, received, total) }
        val error = outcomes.filterIsInstance<PlaudSync.Outcome.Failed>().firstOrNull()?.error
        return Result(
            downloaded = outcomes.filterIsInstance<PlaudSync.Outcome.Downloaded>().map { it.recording },
            pendingCount = pending.size,
            failure = error?.let { UserMessages.forCoreException(it) ?: UserMessages.unexpected(it.message) },
            disconnected = error is PlaudLinkClosedException,
            outOfSpace = false,
        )
    }

    @Throws(Exception::class)
    suspend fun close() = client.close()
}
