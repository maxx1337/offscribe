package de.offscribe.android.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.offscribe.core.security.AppLock
import de.offscribe.core.security.AppLockDelay

/**
 * App lock (E-017): fingerprint, face or device code via the system's BiometricPrompt, after every move to the
 * background. Content is hidden in the app switcher while the lock is on. The decisions live in [AppLock].
 */
class AppLockGate private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = AppLock(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        deviceSecure = deviceSecure(),
        delay = AppLockDelay.fromCode(prefs.getString(KEY_DELAY, null)),
    )
    private var prompting = false
    /** The app opens a picker of its own (Storage Access Framework): its onStop is not leaving the app. */
    private var expectingExternal = false

    var locked by mutableStateOf(lock.locked)
        private set
    var enabled by mutableStateOf(lock.enabled)
        private set
    var deviceSecure by mutableStateOf(lock.deviceSecure)
        private set
    var delay by mutableStateOf(lock.delay)
        private set
    /** Error of the unlock prompt, shown on the lock screen. */
    var message by mutableStateOf<String?>(null)
        private set
    /** Error of the prompt that switches the lock on, shown in the settings. */
    var settingsMessage by mutableStateOf<String?>(null)
        private set

    /**
     * Switching on asks first: only a prompt that succeeded turns the lock on, so a screen lock that does not
     * work cannot lock the user out. Switching off needs no prompt; the switch is only reachable unlocked.
     */
    fun setEnabled(activity: Activity, value: Boolean) {
        // Only from the unlocked app (a keyboard could otherwise reach the switch under the lock screen).
        if (locked || prompting) return
        settingsMessage = null
        if (value && !lock.deviceSecure) return
        if (!value) {
            store(activity, false)
            return
        }
        authenticate(activity, "App-Sperre einschalten", "Einmal prüfen, ob das Entsperren klappt") { success, error ->
            if (success) store(activity, true) else settingsMessage = error
        }
    }

    fun changeDelay(value: AppLockDelay) {
        if (locked) return
        lock.changeDelay(value)
        prefs.edit().putString(KEY_DELAY, value.code).apply()
        sync()
    }

    private fun store(activity: Activity, value: Boolean) {
        lock.changeEnabled(value)
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        sync()
        applyWindow(activity)
    }

    fun onStart(activity: Activity) {
        lock.changeDeviceSecure(deviceSecure())
        lock.onForeground(SystemClock.elapsedRealtime())
        sync()
        applyWindow(activity)
    }

    fun onStop(activity: Activity) {
        // Rotation recreates the activity; that is not leaving the app.
        if (activity.isChangingConfigurations) return
        // The device-code screen of the prompt is its own activity: still locked, and no new lock after success.
        if (prompting) return
        if (expectingExternal) return
        lock.onBackground(SystemClock.elapsedRealtime())
    }

    /** Back in front; a launch that showed only a dialog (no onStop) ends here as well. */
    fun onResume() {
        expectingExternal = false
    }

    /** Shows the system prompt; called when the lock screen appears and from its button. */
    fun prompt(activity: Activity) {
        if (!locked || prompting) return
        message = null
        authenticate(activity, "Offscribe entsperren", "Aufnahmen und Transkripte sind geschützt") { success, error ->
            if (success) {
                lock.unlocked()
                sync()
            } else {
                message = error
            }
        }
    }

    /** System prompt with fingerprint, face or device code; [done] gets null as error when the user cancelled. */
    private fun authenticate(activity: Activity, title: String, subtitle: String, done: (Boolean, String?) -> Unit) {
        prompting = true
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                prompting = false
                done(true, null)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                prompting = false
                val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                done(false, if (cancelled) null else errString.toString())
            }
        })
    }

    private fun sync() {
        locked = lock.locked
        enabled = lock.enabled
        deviceSecure = lock.deviceSecure
        delay = lock.delay
    }

    /**
     * No screenshot in the app switcher while the lock applies. Android 13+ can turn off just that; on 12 only
     * FLAG_SECURE exists, which also blocks screenshots inside the app.
     */
    private fun applyWindow(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(!lock.active)
        } else if (lock.active) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun deviceSecure(): Boolean = app.getSystemService(KeyguardManager::class.java).isDeviceSecure

    companion object {
        private const val PREFS = "app-lock"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DELAY = "delay"

        @Volatile private var instance: AppLockGate? = null

        /** One per process: an activity recreated for rotation or dark mode keeps the unlocked state. */
        fun get(context: Context): AppLockGate = instance ?: synchronized(this) {
            instance ?: AppLockGate(context).also { instance = it }
        }

        /** Call right before launching a system picker, so returning from it does not lock. */
        fun expectExternalActivity() {
            instance?.expectingExternal = true
        }
    }
}

/** Covers the whole app while locked. */
@Composable
fun LockScreen(message: String?, onUnlock: () -> Unit, onBack: () -> Unit) {
    // Back must not reach the screens underneath.
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Offscribe ist gesperrt", style = MaterialTheme.typography.headlineSmall)
        Text("Mit Fingerabdruck, Gesicht oder Gerätecode entsperren.", style = MaterialTheme.typography.bodyMedium)
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = onUnlock) { Text("Entsperren") }
    }
}
