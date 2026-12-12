package de.offscribe.core.plaud

/**
 * "Automatisch übertragen" (E-025): the one recorder Offscribe connects to on its own, without a scan and without a tap
 * on "Verbinden". Set when the user switches it on while connected to that recorder.
 *
 * [address] is how the platform finds the recorder again without scanning: the Bluetooth address on Android, the
 * CoreBluetooth peripheral identifier on iOS. [newerThan] is the highest `session_id` on the recorder when automatic
 * transfer was switched on: only recordings started after it are loaded on their own, older ones stay with
 * "Neue Aufnahmen laden" (a full recorder would otherwise load hours of audio over Bluetooth unasked).
 */
data class AutoSyncRecorder(
    val serial: String,
    val address: String,
    val name: String?,
    val protocolVersion: Int,
    val newerThan: Long,
) {
    /** One line for the platform's preferences (SharedPreferences, UserDefaults); [decode] reads it back. */
    fun encode(): String = listOf(FORMAT, serial, address, protocolVersion.toString(), newerThan.toString(), clean(name ?: "")).joinToString("\t")

    companion object {
        private const val FORMAT = "1"

        private fun clean(text: String) = text.replace('\t', ' ').replace('\n', ' ')

        /** Null for an empty value or another format (then automatic transfer is simply off). */
        fun decode(text: String?): AutoSyncRecorder? {
            val parts = text?.split('\t') ?: return null
            if (parts.size != 6 || parts[0] != FORMAT) return null
            val protocol = parts[3].toIntOrNull() ?: return null
            val newerThan = parts[4].toLongOrNull() ?: return null
            if (parts[1].isEmpty() || parts[2].isEmpty()) return null
            return AutoSyncRecorder(parts[1], parts[2], parts[5].ifEmpty { null }, protocol, newerThan)
        }

        /** For switching on while connected: everything on the recorder now counts as old. */
        fun newerThan(listing: List<DeviceRecording>): Long = listing.maxOfOrNull { it.sessionId } ?: 0L
    }
}

/**
 * When Offscribe connects to the [AutoSyncRecorder] on its own and what it loads then (E-025). Pure state, one instance
 * per app; times are milliseconds of any monotonic clock.
 *
 * After a failed attempt the next one waits ([retryDelayMillis]), so a recorder that refuses the handshake while it
 * records (status 2, [PA]) or keeps dropping the connection is not asked again every few seconds. After
 * [MAX_FAILURES] failures in a row automatic transfer pauses until the user opens the app or the Plaud screen
 * ([resume]): on iOS a background app cannot wait long between attempts.
 */
class AutoSyncPolicy {
    private var failures = 0
    private var notBefore = 0L
    private var pausedByUser = false

    sealed interface Decision {
        /** Connect now. */
        data object Connect : Decision

        /** Try again at this time (or when the recorder shows up again after it). */
        data class Later(val atMillis: Long) : Decision

        /** Too many failures or the user disconnected: wait for [resume]. */
        data object Paused : Decision
    }

    val consecutiveFailures: Int get() = failures

    val paused: Boolean get() = pausedByUser || failures >= MAX_FAILURES

    /** The recorder is in range (Android: the system reported it; iOS: before arming a waiting connection). */
    fun decide(nowMillis: Long): Decision = when {
        paused -> Decision.Paused
        nowMillis < notBefore -> Decision.Later(notBefore)
        else -> Decision.Connect
    }

    /** Connected, unlocked and listed: the next failure starts the delays from the beginning. */
    fun succeeded() {
        failures = 0
        notBefore = 0
    }

    /** An automatic attempt failed. Returns the [decide] result for the next one. */
    fun failed(nowMillis: Long, recorderRecording: Boolean): Decision {
        failures++
        notBefore = nowMillis + retryDelayMillis(failures, recorderRecording)
        return decide(nowMillis)
    }

    /**
     * The system saw the recorder come into range again (Android companion device): earlier failures (e.g. out of
     * range) no longer count. A pause by the user stays.
     */
    fun recorderAppeared() {
        failures = 0
        notBefore = 0
    }

    /** "Trennen" on an automatic connection: no new attempt until [resume]. */
    fun userDisconnected() {
        pausedByUser = true
    }

    /** The user opened the app or the Plaud screen, or switched automatic transfer on again. */
    fun resume() {
        failures = 0
        notBefore = 0
        pausedByUser = false
    }

    companion object {
        const val MAX_FAILURES = 6

        /** While idle and connected, read the list this often even without the recorder's "recording ended" (23). */
        const val IDLE_REFRESH_SECONDS = 300

        /**
         * 30 s, 1 min, 2 min, 5 min, 10 min. A recording recorder ([PA]: handshake status 2) gets 1 min from the start:
         * the recording usually lasts longer than a few seconds.
         */
        fun retryDelayMillis(failures: Int, recorderRecording: Boolean): Long {
            val steps = longArrayOf(30_000, 60_000, 120_000, 300_000, 600_000)
            val delay = steps[(failures - 1).coerceIn(0, steps.size - 1)]
            return if (recorderRecording) maxOf(delay, 60_000) else delay
        }

        /**
         * Session IDs to load on their own from [listing]: started after [AutoSyncRecorder.newerThan], not empty,
         * not on the phone yet ([onPhone] says which are complete), not deleted by the user ([deleted] for the
         * recorder [serial]), oldest first.
         */
        fun toLoad(
            listing: List<DeviceRecording>,
            newerThan: Long,
            serial: String = "",
            deleted: DeletedPlaudRecordings = DeletedPlaudRecordings.EMPTY,
            onPhone: (DeviceRecording) -> Boolean,
        ): List<Long> =
            listing.filter { it.sessionId > newerThan && it.sizeBytes > 0 && !deleted.contains(serial, it.sessionId) && !onPhone(it) }
                .sortedBy { it.sessionId }
                .map { it.sessionId }
    }
}
