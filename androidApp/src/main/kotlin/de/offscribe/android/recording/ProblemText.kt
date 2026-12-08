package de.offscribe.android.recording

import android.content.Context
import android.os.StatFs
import android.system.ErrnoException
import android.system.OsConstants
import de.offscribe.core.recording.Problem
import de.offscribe.core.recording.Problems

/** Android side of [Problems]: recognizes errors by type, then by message. */
object ProblemText {
    fun of(e: Throwable): String {
        var cause: Throwable? = e
        var problem: Problem? = null
        while (cause != null && problem == null) {
            problem = when {
                cause is ErrnoException && cause.errno == OsConstants.ENOSPC -> Problem.STORAGE_FULL
                cause is OutOfMemoryError -> Problem.OUT_OF_MEMORY
                else -> Problems.classify(cause.message)
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return Problems.describe(problem, e.message)
    }

    /** Free bytes where recordings are stored (app-internal storage). */
    fun freeBytes(context: Context): Long = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
}
