package de.offscribe.android.security

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.offscribe.core.security.AppLock
import de.offscribe.core.security.AppLockDelay

/**
 * App lock (E-017): the rules live in [AppLock] (shared core), this object asks Android. Unlocking uses the
 * system's [BiometricPrompt] with fingerprint or face and the device code as fallback, so nobody is locked out
 * when the sensor fails. Owned by the process: a new activity (rotation) keeps the state; a new process starts locked.
 *
 * Only the setting is stored (SharedPreferences, excluded from backups like everything else).
 */
object AppLockController {
    private const val PREFS = "app_lock"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DELAY = "delay"
    private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    private var lock: AppLock? = null

    /** What the screens read. */
    var locked by mutableStateOf(false)
        private set
    var enabled by mutableStateOf(false)
        private set
    var delay by mutableStateOf(AppLockDelay.DEFAULT)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    /** The system dialog is open. */
    var authenticatingVisible by mutableStateOf(false)
        private set

    private var promptOnResume = false

    fun init(context: Context) {
        if (lock != null) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        lock = AppLock(prefs.getBoolean(KEY_ENABLED, false), AppLockDelay.fromCode(prefs.getString(KEY_DELAY, null)))
        promptOnResume = true
        publish()
    }

    /** Whether the phone has a screen lock (code, pattern, fingerprint or face) the app can ask for. */
    fun canAuthenticate(context: Context): Boolean =
        context.getSystemService(BiometricManager::class.java)?.canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    fun onStart(activity: Activity) {
        val l = lock ?: return
        if (l.onForeground(SystemClock.elapsedRealtime()) && !l.authenticating) promptOnResume = true
        applyRecentsProtection(activity)
        publish()
    }

    fun onResume(activity: Activity) {
        val l = lock ?: return
        if (l.locked && !l.authenticating && promptOnResume) {
            promptOnResume = false
            unlock(activity)
        }
    }

    fun onStop(activity: Activity) {
        // Rotation and other configuration changes are not "leaving the app".
        if (activity.isChangingConfigurations) return
        lock?.onBackground(SystemClock.elapsedRealtime())
        publish()
    }

    /** Shows the system dialog; unlocks on success. */
    fun unlock(activity: Activity) {
        val l = lock ?: return
        if (l.authenticating) return
        if (!canAuthenticate(activity)) {
            // The screen lock was removed in the system settings: nothing to check against, so the lock goes off.
            l.disable()
            save(activity)
            message = "Die Displaysperre des Handys ist aus, deshalb ist auch die App-Sperre aus."
            publish()
            return
        }
        l.authenticationStarted()
        publish()
        authenticate(activity, "Offscribe entsperren") { success, error ->
            l.authenticationFinished(success)
            message = if (success) null else error
            publish()
        }
    }

    /** Switches the lock on after one successful check, so the user knows it works. */
    fun enable(activity: Activity, delay: AppLockDelay) {
        val l = lock ?: return
        if (!canAuthenticate(activity)) {
            message = "Richte zuerst eine Displaysperre (PIN, Muster, Fingerabdruck oder Gesicht) in den Einstellungen des Handys ein."
            return
        }
        l.authenticationStarted()
        authenticate(activity, "App-Sperre einschalten") { success, error ->
            l.authenticationFinished(success)
            if (success) {
                l.enable(delay)
                save(activity)
                applyRecentsProtection(activity)
                message = null
            } else {
                message = error
            }
            publish()
        }
    }

    fun disable(activity: Activity) {
        lock?.disable()
        save(activity)
        applyRecentsProtection(activity)
        message = null
        publish()
    }

    fun changeDelay(activity: Activity, delay: AppLockDelay) {
        lock?.changeDelay(delay)
        save(activity)
        publish()
    }

    fun dismissMessage() {
        message = null
    }

    private fun authenticate(activity: Activity, title: String, done: (success: Boolean, error: String?) -> Unit) {
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle("Mit Fingerabdruck, Gesicht oder Gerätecode")
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true, null)

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                done(false, if (cancelled) null else errString.toString())
            }
            // onAuthenticationFailed: one wrong finger; the dialog stays open and the user tries again.
        })
    }

    /** With the lock on, the app switcher shows no content. */
    private fun applyRecentsProtection(activity: Activity) {
        val on = lock?.enabled == true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(!on)
        } else if (on) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun save(context: Context) {
        val l = lock ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, l.enabled)
            .putString(KEY_DELAY, l.delay.code)
            .apply()
    }

    private fun publish() {
        val l = lock ?: return
        locked = l.locked
        enabled = l.enabled
        delay = l.delay
        authenticatingVisible = l.authenticating
    }
}
