package de.offscribe.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.offscribe.android.asr.TranscriptionTestScreen
import de.offscribe.android.diagnostics.DiagnosticsScreen
import de.offscribe.core.Offscribe

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

private enum class Screen { HOME, DIAGNOSTICS, TRANSCRIPTION_TEST }

@Composable
private fun App() {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    onDiagnostics = { screen = Screen.DIAGNOSTICS },
                    onTranscriptionTest = { screen = Screen.TRANSCRIPTION_TEST },
                )
                Screen.DIAGNOSTICS -> {
                    BackHandler { screen = Screen.HOME }
                    DiagnosticsScreen(onBack = { screen = Screen.HOME })
                }
                Screen.TRANSCRIPTION_TEST -> {
                    BackHandler { screen = Screen.HOME }
                    TranscriptionTestScreen(onBack = { screen = Screen.HOME })
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(onDiagnostics: () -> Unit, onTranscriptionTest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(Offscribe.NAME, style = MaterialTheme.typography.headlineMedium)
        Text("Lokale Transkription. Keine Cloud.", style = MaterialTheme.typography.bodyLarge)
        Button(onClick = onDiagnostics) { Text("Gerätediagnose") }
        Button(onClick = onTranscriptionTest) { Text("Transkription testen") }
    }
}
