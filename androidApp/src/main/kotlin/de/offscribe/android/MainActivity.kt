package de.offscribe.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.offscribe.android.asr.TranscriptionTestScreen
import de.offscribe.android.diagnostics.DiagnosticsScreen
import de.offscribe.android.plaud.PlaudScreen
import de.offscribe.android.recording.RecordingsScreen
import de.offscribe.android.security.AppLockController
import de.offscribe.android.security.AppLockSettings
import de.offscribe.android.security.LockScreen
import de.offscribe.android.speakers.SpeakersScreen
import de.offscribe.core.Offscribe

class MainActivity : ComponentActivity() {
    /** Set when the download page sends the user back (offscribe://modell-import). */
    private var modelImportRequested by mutableStateOf(false)
    /** Set when the Plaud download notification is tapped. */
    private var plaudRequested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLockController.init(this)
        if (savedInstanceState == null) handleDeepLink(intent)
        setContent {
            MaterialTheme {
                // The app stays composed under the lock screen, so screens keep their state; while locked it is
                // hidden from accessibility services too.
                Box(Modifier.fillMaxSize()) {
                    Box(if (AppLockController.locked) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) {
                        App(
                            modelImportRequested = modelImportRequested, onModelImportHandled = { modelImportRequested = false },
                            plaudRequested = plaudRequested, onPlaudHandled = { plaudRequested = false },
                        )
                    }
                    if (AppLockController.locked) LockScreen()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppLockController.onStart(this)
    }

    override fun onResume() {
        super.onResume()
        AppLockController.onResume(this)
    }

    override fun onStop() {
        super.onStop()
        AppLockController.onStop(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAUD, false) == true) plaudRequested = true
        val uri = intent?.data ?: return
        // The link only opens a screen; it carries no data and triggers nothing without a further tap.
        if (intent.action == Intent.ACTION_VIEW && uri.scheme == DEEP_LINK_SCHEME && uri.host == DEEP_LINK_MODEL_IMPORT) {
            modelImportRequested = true
        }
    }

    companion object {
        const val DEEP_LINK_SCHEME = "offscribe"
        const val DEEP_LINK_MODEL_IMPORT = "modell-import"
        const val EXTRA_OPEN_PLAUD = "de.offscribe.android.OPEN_PLAUD"
    }
}

private enum class Screen { HOME, RECORDINGS, PLAUD, SPEAKERS, DIAGNOSTICS, TRANSCRIPTION_TEST }

@Composable
private fun App(modelImportRequested: Boolean, onModelImportHandled: () -> Unit, plaudRequested: Boolean, onPlaudHandled: () -> Unit) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    LaunchedEffect(modelImportRequested) {
        if (modelImportRequested) screen = Screen.TRANSCRIPTION_TEST
    }
    LaunchedEffect(plaudRequested) {
        if (plaudRequested) {
            screen = Screen.PLAUD
            onPlaudHandled()
        }
    }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    onRecordings = { screen = Screen.RECORDINGS },
                    onPlaud = { screen = Screen.PLAUD },
                    onSpeakers = { screen = Screen.SPEAKERS },
                    onDiagnostics = { screen = Screen.DIAGNOSTICS },
                    onTranscriptionTest = { screen = Screen.TRANSCRIPTION_TEST },
                )
                Screen.RECORDINGS -> {
                    BackHandler { screen = Screen.HOME }
                    RecordingsScreen(
                        onBack = { screen = Screen.HOME },
                        onOpenModelSetup = { screen = Screen.TRANSCRIPTION_TEST },
                    )
                }
                Screen.PLAUD -> {
                    // The screen handles back itself while the Plaud login is shown.
                    BackHandler { screen = Screen.HOME }
                    PlaudScreen(onBack = { screen = Screen.HOME }, onOpenRecordings = { screen = Screen.RECORDINGS })
                }
                Screen.SPEAKERS -> {
                    BackHandler { screen = Screen.HOME }
                    SpeakersScreen(onBack = { screen = Screen.HOME })
                }
                Screen.DIAGNOSTICS -> {
                    BackHandler { screen = Screen.HOME }
                    DiagnosticsScreen(onBack = { screen = Screen.HOME })
                }
                Screen.TRANSCRIPTION_TEST -> {
                    BackHandler { screen = Screen.HOME }
                    TranscriptionTestScreen(
                        onBack = { screen = Screen.HOME },
                        startImport = modelImportRequested,
                        onImportStarted = onModelImportHandled,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(onRecordings: () -> Unit, onPlaud: () -> Unit, onSpeakers: () -> Unit, onDiagnostics: () -> Unit, onTranscriptionTest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(Offscribe.NAME, style = MaterialTheme.typography.headlineMedium)
        Text("Lokale Transkription. Keine Cloud.", style = MaterialTheme.typography.bodyLarge)
        Button(onClick = onRecordings) { Text("Aufnahmen") }
        OutlinedButton(onClick = onPlaud) { Text("Plaud-Rekorder") }
        OutlinedButton(onClick = onSpeakers) { Text("Sprecher") }
        OutlinedButton(onClick = onTranscriptionTest) { Text("Transkription testen") }
        OutlinedButton(onClick = onDiagnostics) { Text("Gerätediagnose") }
        AppLockSettings()
    }
}
