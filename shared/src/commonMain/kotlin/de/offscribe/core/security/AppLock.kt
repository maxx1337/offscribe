package de.offscribe.core.security

/** How long the app may be in the background before it locks again (E-017). */
enum class AppLockDelay(val code: String, val millis: Long, val label: String) {
    IMMEDIATELY("sofort", 0L, "Sofort"),
    ONE_MINUTE("1min", 60_000L, "Nach 1 Minute"),
    FIVE_MINUTES("5min", 300_000L, "Nach 5 Minuten"),
    ;

    companion object {
        val DEFAULT = ONE_MINUTE
        fun fromCode(code: String?): AppLockDelay = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/**
 * When the app hides its content behind the lock screen (E-017). The platform calls the `on…` methods and shows
 * the lock screen while [locked] is true; unlocking itself (Face ID, fingerprint, device code) is platform code.
 *
 * Times come from a clock that keeps running while the phone sleeps (Android `elapsedRealtime`, iOS wall clock).
 * A clock that went backwards counts as "long enough", so changing the time never skips the lock.
 */
class AppLock(enabled: Boolean, delay: AppLockDelay) {
    var enabled: Boolean = enabled
        private set
    var delay: AppLockDelay = delay
        private set

    /** Locked from the start when enabled: a cold start always asks. */
    var locked: Boolean = enabled
        private set

    /** True while the system dialog for unlocking is open; leaving the app for it does not count. */
    var authenticating: Boolean = false
        private set

    private var backgroundSinceMillis: Long? = null

    /** The app is no longer visible. */
    fun onBackground(nowMillis: Long) {
        if (authenticating || locked) return
        backgroundSinceMillis = nowMillis
    }

    /** The app is visible again; returns true if it is now locked. */
    fun onForeground(nowMillis: Long): Boolean {
        val since = backgroundSinceMillis
        backgroundSinceMillis = null
        if (enabled && since != null) {
            val away = nowMillis - since
            if (away < 0 || away >= delay.millis) locked = true
        }
        return locked
    }

    /** The system dialog is about to open. */
    fun authenticationStarted() {
        authenticating = true
    }

    /** The system dialog closed; unlocks on [success]. */
    fun authenticationFinished(success: Boolean) {
        authenticating = false
        if (success) locked = false
        backgroundSinceMillis = null
    }

    /** Switching the lock on only after a successful check, so nobody locks themselves out by accident. */
    fun enable(delay: AppLockDelay) {
        enabled = true
        this.delay = delay
    }

    fun changeDelay(delay: AppLockDelay) {
        this.delay = delay
    }

    fun disable() {
        enabled = false
        locked = false
        backgroundSinceMillis = null
    }
}
