package de.offscribe.core.asr

/**
 * Reading along while a recording plays: which transcript piece belongs to the playback position, and where a
 * tap on a piece jumps to. Pieces normally come sorted by start time (as the transcriber writes them); an
 * unsorted transcript (e.g. edited by hand) still works, just with a linear search. Never throws for a transcript.
 */
class TranscriptFollower(private val segments: List<TranscriptSegment>) {
    private val starts = DoubleArray(segments.size) { segments[it].startSeconds }
    private val sorted = (1 until starts.size).all { starts[it] >= starts[it - 1] }

    /**
     * Index of the piece to highlight at [positionSeconds]: the last one that has started. In a pause between
     * two pieces the earlier one stays highlighted, so the highlight does not flicker. -1 before the first piece.
     */
    fun indexAt(positionSeconds: Double): Int {
        if (!sorted) {
            // The latest start not after the position.
            var best = -1
            for (i in starts.indices) if (starts[i] <= positionSeconds && (best < 0 || starts[i] >= starts[best])) best = i
            return best
        }
        var low = 0
        var high = starts.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (starts[mid] <= positionSeconds) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    private val wordCache = arrayOfNulls<List<TimedWord>>(segments.size)

    /** The words of piece [index] with their times ([WordTiming.words]); computed once. */
    fun words(index: Int): List<TimedWord> {
        require(index in segments.indices) { "No piece $index" }
        return wordCache[index] ?: WordTiming.words(segments[index]).also { wordCache[index] = it }
    }

    /**
     * Index of the word of piece [index] being spoken at [positionSeconds]: the last one that has started, as long
     * as the piece has not ended. -1 before its first word, after its end (a pause) and for an empty piece.
     */
    fun wordIndexAt(index: Int, positionSeconds: Double): Int {
        if (index !in segments.indices || positionSeconds >= segments[index].endSeconds) return -1
        val words = words(index)
        var found = -1
        for (i in words.indices) {
            if (words[i].startSeconds <= positionSeconds) found = i else break
        }
        return found
    }

    /**
     * Where playback starts for a tap on piece [index]: slightly before it, so the first word is not cut off
     * (VAD pieces start right at the speech).
     */
    fun seekTarget(index: Int): Double {
        require(index in segments.indices) { "No piece $index" }
        return maxOf(0.0, segments[index].startSeconds - LEAD_IN_SECONDS)
    }

    companion object {
        const val LEAD_IN_SECONDS = 0.3
    }
}
