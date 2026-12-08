package de.offscribe.core.security

/** How long the app may stay in the background before it asks again (E-017). [code] is what the apps store. */
enum class AppLockDelay(val code: String, val millis: Long, val label: String) {
    IMMEDIATELY("sofort", 0L, "Sofort"),
    ONE_MINUTE("1min", 60_000L, "Nach 1 Minute"),
    FIVE_MINUTES("5min", 300_000L, "Nach 5 Minuten"),
    ;

    companion object {
        /** Lock right away: recordings and transcripts are sensitive (Art. 9 DSGVO for voiceprints). */
        val DEFAULT = IMMEDIATELY

        /** In the order the settings show them. */
        val all: List<AppLockDelay> get() = entries

        /** Unknown or missing code (first start, older version): [DEFAULT]. */
        fun fromCode(code: String?): AppLockDelay = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/**
 * When the app asks for Face ID, fingerprint or the device code (E-017). Pure state: the apps report
 * lifecycle events and the result of the system prompt, and show their lock screen while [locked] is true.
 *
 * Only a real move to the background counts (Android `onStop`, iOS scene phase `background`), not a system
 * dialog on top of the app. A clock that went backwards locks as well.
 *
 * Switching the lock on is the platform's job only after a successful system prompt, so nobody locks themselves
 * out with a screen lock that does not work; [changeEnabled] just records the result.
 */
class AppLock(
    enabled: Boolean,
    /** Device has a screen lock (code, pattern, biometrics); without one the system cannot authenticate. */
    deviceSecure: Boolean,
    delay: AppLockDelay = AppLockDelay.DEFAULT,
) {
    /** The user's setting. */
    var enabled: Boolean = enabled
        private set

    var deviceSecure: Boolean = deviceSecure
        private set

    /** Time in the background that is still allowed without asking again. */
    var delay: AppLockDelay = delay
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

    /** Counts from the current trip to the background on, if one is running. */
    fun changeDelay(value: AppLockDelay) {
        delay = value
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
        if (active && (away < 0 || away >= delay.millis)) locked = true
    }

    /** The system prompt succeeded. */
    fun unlocked() {
        locked = false
    }
}
