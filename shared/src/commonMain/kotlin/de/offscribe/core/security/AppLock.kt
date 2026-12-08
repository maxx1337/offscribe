package de.offscribe.core.security

/**
 * When the app asks for Face ID, fingerprint or the device code (E-017). Pure state: the apps report
 * lifecycle events and the result of the system prompt, and show their lock screen while [locked] is true.
 *
 * Only a real move to the background counts (Android `onStop`, iOS scene phase `background`), not a system
 * dialog on top of the app. A clock that went backwards locks as well.
 */
class AppLock(
    enabled: Boolean,
    /** Device has a screen lock (code, pattern, biometrics); without one the system cannot authenticate. */
    deviceSecure: Boolean,
    private val graceMillis: Long = DEFAULT_GRACE_MILLIS,
) {
    init {
        require(graceMillis >= 0) { "graceMillis < 0" }
    }

    /** The user's setting. */
    var enabled: Boolean = enabled
        private set

    var deviceSecure: Boolean = deviceSecure
        private set

    /** The lock applies: switched on and the device can authenticate. Also means "hide content in the app switcher". */
    val active: Boolean get() = enabled && deviceSecure

    /** Starts locked on a cold start. */
    var locked: Boolean = active
        private set

    private var backgroundSince: Long? = null

    /** Turning it on happens inside the unlocked app: it applies from the next move to the background. */
    fun changeEnabled(value: Boolean) {
        enabled = value
        if (!active) locked = false
    }

    /** Re-checked on every return to the app: the user may have removed the screen lock in the meantime. */
    fun changeDeviceSecure(value: Boolean) {
        deviceSecure = value
        if (!active) locked = false
    }

    fun onBackground(nowMillis: Long) {
        if (backgroundSince == null) backgroundSince = nowMillis
    }

    fun onForeground(nowMillis: Long) {
        val since = backgroundSince ?: return
        backgroundSince = null
        val away = nowMillis - since
        if (active && (away < 0 || away >= graceMillis)) locked = true
    }

    /** The system prompt succeeded. */
    fun unlocked() {
        locked = false
    }

    companion object {
        /** Lock right away: recordings and transcripts are sensitive (Art. 9 DSGVO for voiceprints). */
        const val DEFAULT_GRACE_MILLIS = 0L
    }
}
