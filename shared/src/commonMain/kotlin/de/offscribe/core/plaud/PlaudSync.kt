package de.offscribe.core.plaud

/**
 * Platform storage of Plaud downloads: one partial file per recording while bytes arrive, then the
 * kept original ("PLAUD.AI" container, exactly as the recorder stores it). A recording is identified
 * by the recorder's serial and its session ID.
 */
interface PlaudTransferStore {
    /** True when this recording was downloaded completely before (its original exists). */
    suspend fun isDownloaded(serial: String, recording: DeviceRecording): Boolean

    /** Bytes of an unfinished earlier download, 0 if there is none. */
    suspend fun partialLength(serial: String, recording: DeviceRecording): Long

    /** Drops an unusable partial download (e.g. longer than the recording). */
    suspend fun discardPartial(serial: String, recording: DeviceRecording)

    /** Appends to the partial file. [offset] always equals its current length. */
    suspend fun append(serial: String, recording: DeviceRecording, offset: Long, bytes: ByteArray)

    /**
     * All bytes arrived: turn the partial file into the kept original. [tailCheck] is the device's
     * check value (algorithm unconfirmed, only recorded), null if the download had finished earlier
     * and only this step was missing.
     */
    suspend fun complete(serial: String, recording: DeviceRecording, tailCheck: Int?)
}

/**
 * Downloads every recording that is not on the phone yet (or a selection of them), resuming interrupted downloads at the
 * length of their partial file. Never deletes anything on the recorder (hard rule 2).
 *
 * A failed download ends the run: the Bluetooth session may still carry packets of the aborted
 * transfer, so the platform reconnects and starts a new [PlaudSync]; the partial file stays and the
 * next run continues where this one stopped.
 *
 * Listed sizes are taken as final: the recorder refuses the handshake while it records (status 2,
 * [PA] in docs/plaud-protokoll.md), so no recording can grow during a run (to check on the device).
 */
class PlaudSync(
    private val client: PlaudClient,
    private val serial: String,
    private val store: PlaudTransferStore,
) {
    sealed interface Outcome {
        val recording: DeviceRecording

        /** [resumedFrom] > 0 when an earlier partial download was continued. */
        data class Downloaded(override val recording: DeviceRecording, val resumedFrom: Long, val tailCheck: Int?) : Outcome
        data class Failed(override val recording: DeviceRecording, val error: Throwable) : Outcome
    }

    /**
     * Recordings the phone does not have completely yet, oldest first. Empty recordings are skipped.
     * With [only], just the recordings with these session IDs (the user's selection); IDs the listing
     * does not have any more are ignored. Without a selection, recordings the user deleted on the phone ([deleted])
     * stay deleted; selecting one loads it again.
     */
    suspend fun pending(
        listing: List<DeviceRecording>,
        only: Set<Long>? = null,
        deleted: DeletedPlaudRecordings = DeletedPlaudRecordings.EMPTY,
    ): List<DeviceRecording> =
        listing.filter {
            (if (only == null) !deleted.contains(serial, it.sessionId) else it.sessionId in only) &&
                it.sizeBytes > 0 && !store.isDownloaded(serial, it)
        }
            .sortedBy { it.sessionId }

    /**
     * Downloads [recordings] in order and stops at the first failure.
     * [onProgress] gets the recording, the bytes on the phone and its size.
     */
    suspend fun download(
        recordings: List<DeviceRecording>,
        onProgress: (recording: DeviceRecording, received: Long, total: Long) -> Unit = { _, _, _ -> },
    ): List<Outcome> {
        val outcomes = ArrayList<Outcome>()
        for (recording in recordings) {
            val outcome = downloadOne(recording, onProgress)
            outcomes += outcome
            if (outcome is Outcome.Failed) break
        }
        return outcomes
    }

    private suspend fun downloadOne(
        recording: DeviceRecording,
        onProgress: (DeviceRecording, Long, Long) -> Unit,
    ): Outcome {
        if (recording.sizeBytes <= 0) return Outcome.Failed(recording, PlaudProtocolException("Empty recording"))
        var start = store.partialLength(serial, recording)
        if (start > recording.sizeBytes || start < 0) {
            store.discardPartial(serial, recording)
            start = 0
        }
        return try {
            onProgress(recording, start, recording.sizeBytes)
            val tailCheck = if (start == recording.sizeBytes) {
                null
            } else {
                client.download(recording, { offset, bytes -> store.append(serial, recording, offset, bytes) }, start) { received, total ->
                    onProgress(recording, received, total)
                }
            }
            store.complete(serial, recording, tailCheck)
            Outcome.Downloaded(recording, start, tailCheck)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome.Failed(recording, e)
        }
    }
}
