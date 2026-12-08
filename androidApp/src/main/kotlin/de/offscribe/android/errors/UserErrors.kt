package de.offscribe.android.errors

import android.content.Context
import android.os.StatFs
import android.system.ErrnoException
import android.system.OsConstants
import de.offscribe.android.ble.PlaudLinkException
import de.offscribe.core.errors.UserMessages
import java.io.IOException

/** Understandable texts instead of exception messages; core errors come from [UserMessages]. */
object UserErrors {
    fun describe(e: Throwable): String {
        UserMessages.forCoreException(e)?.let { return it }
        return when {
            isStorageFull(e) -> UserMessages.STORAGE_FULL
            // Our own Bluetooth layer already words its messages for the user.
            e is PlaudLinkException -> e.message ?: UserMessages.RECORDER_DISCONNECTED
            e is SecurityException -> "Offscribe fehlt eine Berechtigung. Bitte in den Android-Einstellungen erlauben."
            else -> UserMessages.unexpected(e.message ?: e::class.simpleName)
        }
    }

    /** ENOSPC anywhere in the cause chain (FileOutputStream wraps it in an IOException with only a text). */
    fun isStorageFull(e: Throwable): Boolean {
        var current: Throwable? = e
        while (current != null) {
            if (current is ErrnoException && current.errno == OsConstants.ENOSPC) return true
            if (current is IOException && current.message?.contains("ENOSPC") == true) return true
            if (current.message?.contains("No space left", ignoreCase = true) == true) return true
            current = current.cause
        }
        return false
    }

    /** Free bytes where the recordings live. */
    fun freeBytes(context: Context): Long = StatFs(context.filesDir.path).availableBytes
}
