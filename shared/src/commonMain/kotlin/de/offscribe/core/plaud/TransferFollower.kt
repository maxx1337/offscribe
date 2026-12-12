package de.offscribe.core.plaud

/**
 * Decides what the iOS Live Activity shows after a recording on the recorder ends (E-032, user 2026-12-12): instead of
 * disappearing, the activity of that recording follows its transfer to the phone with progress, then says whether it
 * arrived. Pure logic; the platform feeds it what it observes and acts on the returned [TransferPhase].
 *
 * Only an activity that already shows the recorder's recording is followed ([recordingShown]): iOS cannot start a new
 * Live Activity while the app is in the background. After the stop, automatic transfer (E-025) first reads the list
 * again; [GRACE_MILLIS] is how long the activity waits for the download to begin. Without automatic transfer nothing
 * is waited for and the activity ends as before.
 */
class TransferFollower(private val graceMillis: Long = GRACE_MILLIS) {
    private var following = false
    private var stoppedAtMillis: Long? = null
    private var finishedAtStop = 0
    private var sawDownload = false

    /** The activity now shows the running recording of the recorder: follow its transfer after the stop. */
    fun recordingShown() {
        following = true
    }

    /** The user swiped the activity away, or it ended for another reason: follow nothing. */
    fun forget() {
        following = false
        stoppedAtMillis = null
        sawDownload = false
    }

    /** When [update] should be called again even if nothing changes (the end of the wait), or null. */
    fun nextCheckMillis(): Long? = stoppedAtMillis?.takeIf { following && !sawDownload }?.plus(graceMillis)

    /**
     * @param recording the recorder reports a running (or paused) recording.
     * @param connected the recorder is connected. A connection lost before any download is no transfer.
     * @param autoTransfer automatic transfer is on for the connected recorder.
     * @param downloading a download (or the decryption after it) runs.
     * @param finishedDownloads how many downloads have ended so far, counted by the platform.
     * @param lastFailed whether the last ended download failed.
     */
    fun update(
        recording: Boolean,
        connected: Boolean,
        autoTransfer: Boolean,
        downloading: Boolean,
        finishedDownloads: Int,
        lastFailed: Boolean,
        nowMillis: Long,
    ): TransferPhase {
        if (recording) {
            // A new or resumed recording: the activity shows it again; its stop starts a new wait.
            stoppedAtMillis = null
            sawDownload = false
            return TransferPhase.IDLE
        }
        if (!following) return TransferPhase.IDLE
        if (!connected && !downloading && !sawDownload) {
            forget()
            return TransferPhase.IDLE
        }
        val stoppedAt = stoppedAtMillis ?: nowMillis.also {
            stoppedAtMillis = it
            // Downloads that ended before the stop do not count as its transfer.
            finishedAtStop = finishedDownloads
        }
        if (finishedDownloads > finishedAtStop && sawDownload && !downloading) {
            forget()
            return if (lastFailed) TransferPhase.FAILED else TransferPhase.DONE
        }
        if (downloading) {
            sawDownload = true
            return TransferPhase.TRANSFERRING
        }
        // Between the end of the download and its count: keep showing the transfer.
        if (sawDownload) return TransferPhase.TRANSFERRING
        if (autoTransfer && nowMillis - stoppedAt < graceMillis) return TransferPhase.WAITING
        forget()
        return TransferPhase.IDLE
    }

    companion object {
        /** After message 23 the app reads the list again (command 26), then starts the download; at the device unmeasured. */
        const val GRACE_MILLIS: Long = 30_000L
    }
}

/** What the Live Activity shows for the transfer ([TransferFollower]). */
enum class TransferPhase {
    /** Nothing to show for the transfer (a recording runs, or nothing is followed): the platform decides as before. */
    IDLE,

    /** The recording ended; waiting for automatic transfer to start the download. */
    WAITING,

    /** Downloading or decrypting. */
    TRANSFERRING,

    /** The download ended without error. Returned once, then [IDLE]. */
    DONE,

    /** The download ended with an error or was cancelled. Returned once, then [IDLE]. */
    FAILED,
}
