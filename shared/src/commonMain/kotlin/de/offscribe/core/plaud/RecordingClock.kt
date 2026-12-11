package de.offscribe.core.plaud

/**
 * Elapsed time of the recording running on the recorder, for the recorder card and the iOS Live Activity. Built only
 * from the recorder's own messages 20–23 (start, pause, resume, stop, docs/plaud-protokoll.md): the recorder sends no
 * running time. Times are wall-clock milliseconds of the phone.
 *
 * While running, the elapsed time is `now - anchorMillis` (the start, moved later by every pause), so a platform timer
 * can count on its own (SwiftUI `Text(timerInterval:)`, Android ticking once a second). While paused it stays at
 * [pausedElapsedMillis].
 */
data class RecordingClock(
    val sessionId: Long,
    /** When the recording would have started had it never paused. */
    val anchorMillis: Long,
    /** Set while paused: the elapsed time at the pause. */
    val pausedElapsedMillis: Long? = null,
) {
    val paused: Boolean get() = pausedElapsedMillis != null

    fun elapsedMillis(nowMillis: Long): Long = pausedElapsedMillis ?: (nowMillis - anchorMillis).coerceAtLeast(0)

    /** "0:07", "12:34" or "1:02:03", like the durations in the recording list. */
    fun label(nowMillis: Long): String = format(elapsedMillis(nowMillis))

    fun pause(nowMillis: Long): RecordingClock = if (paused) this else copy(pausedElapsedMillis = elapsedMillis(nowMillis))

    fun resume(nowMillis: Long): RecordingClock =
        pausedElapsedMillis?.let { copy(anchorMillis = nowMillis - it, pausedElapsedMillis = null) } ?: this

    companion object {
        /**
         * The recorder's `session_id` is the start in Unix seconds (seen once at our own Note Pro: one second before
         * message 20 arrived, docs/plaud-protokoll.md). It is used when it is plausible, so that a clock started from a
         * late message (pause, resume) still counts from the real start. Otherwise the phone's time of the message.
         */
        const val MAX_AGE_MILLIS: Long = 48 * 60 * 60 * 1000L
        const val MAX_AHEAD_MILLIS: Long = 5_000L

        fun start(sessionId: Long, nowMillis: Long): RecordingClock {
            val claimed = sessionId * 1000
            val plausible = claimed in (nowMillis - MAX_AGE_MILLIS)..(nowMillis + MAX_AHEAD_MILLIS)
            return RecordingClock(sessionId, if (plausible) minOf(claimed, nowMillis) else nowMillis)
        }

        /**
         * The clock after a recorder message ([DeviceReport]); other messages leave it as it is. A pause or resume
         * without a known start starts the clock from the `session_id` (pauses before it are then unknown); a message
         * of another session starts a new clock.
         */
        fun next(clock: RecordingClock?, report: DeviceReport, nowMillis: Long): RecordingClock? = next(
            clock,
            started = report.recordingStarted,
            paused = report.recordingPaused,
            resumed = report.recordingResumed,
            stopped = report.recordingStopped,
            sessionId = report.recordingSessionId,
            nowMillis = nowMillis,
        )

        /** Same as above with the message already read (Swift hands over plain values across threads). */
        fun next(
            clock: RecordingClock?,
            started: Boolean,
            paused: Boolean,
            resumed: Boolean,
            stopped: Boolean,
            sessionId: Long?,
            nowMillis: Long,
        ): RecordingClock? {
            if (stopped) return null
            if (sessionId == null || !(started || paused || resumed)) return clock
            val current = clock?.takeIf { it.sessionId == sessionId } ?: start(sessionId, nowMillis)
            return when {
                paused -> current.pause(nowMillis)
                resumed -> current.resume(nowMillis)
                else -> current
            }
        }

        fun format(elapsedMillis: Long): String {
            val total = (elapsedMillis / 1000).coerceAtLeast(0)
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            fun two(v: Long) = v.toString().padStart(2, '0')
            return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
        }

        /** For VoiceOver/TalkBack: "1 Stunde, 2 Minuten, 3 Sekunden". */
        fun spoken(elapsedMillis: Long): String {
            val total = (elapsedMillis / 1000).coerceAtLeast(0)
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            val parts = buildList {
                if (h > 0) add(if (h == 1L) "1 Stunde" else "$h Stunden")
                if (m > 0) add(if (m == 1L) "1 Minute" else "$m Minuten")
                if (s > 0 || isEmpty()) add(if (s == 1L) "1 Sekunde" else "$s Sekunden")
            }
            return parts.joinToString(", ")
        }
    }
}
