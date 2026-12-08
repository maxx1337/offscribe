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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import de.offscribe.core.security.AppLock

/**
 * App lock (E-017): fingerprint, face or device code via the system's BiometricPrompt, after every move to the
 * background. Content is hidden in the app switcher while the lock is on. The decisions live in [AppLock].
 */
class AppLockGate(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = AppLock(enabled = prefs.getBoolean(KEY_ENABLED, true), deviceSecure = deviceSecure())
    private var prompting = false

    var locked by mutableStateOf(lock.locked)
        private set
    var enabled by mutableStateOf(lock.enabled)
        private set
    var deviceSecure by mutableStateOf(lock.deviceSecure)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun setEnabled(activity: Activity, value: Boolean) {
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
        lock.onBackground(SystemClock.elapsedRealtime())
    }

    /** Shows the system prompt; called when the lock screen appears and from its button. */
    fun prompt(activity: Activity) {
        if (!locked || prompting) return
        prompting = true
        message = null
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Offscribe entsperren")
            .setSubtitle("Aufnahmen und Transkripte sind geschützt")
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                prompting = false
                lock.unlocked()
                sync()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                prompting = false
                message = if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                    null
                } else {
                    errString.toString()
                }
            }
        })
    }

    private fun sync() {
        locked = lock.locked
        enabled = lock.enabled
        deviceSecure = lock.deviceSecure
    }

    /** No screenshot in the app switcher while the lock applies. */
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

    private companion object {
        const val PREFS = "app-sperre"
        const val KEY_ENABLED = "aktiv"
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
            // Swallows every touch so nothing underneath can be tapped.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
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
