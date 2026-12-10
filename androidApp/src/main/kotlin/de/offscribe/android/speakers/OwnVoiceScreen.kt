package de.offscribe.android.speakers

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.NoticeBanner
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.audio.AudioLevel
import de.offscribe.core.speakers.OwnVoice
import de.offscribe.core.speakers.SpeakerDatabase
import de.offscribe.core.speakers.SpeakerProfile
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * "Meine Stimme" (E-028): read a short text aloud once, and Offscribe recognizes the user in recordings.
 * Opened from the speakers tab and from the settings.
 */
@Composable
fun OwnVoiceScreen(onDone: () -> Unit, viewModel: OwnVoiceViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var redo by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf<String?>(null) }
    // -1: the current own person (if any); null: a new person; else the person picked below the name.
    var pick by rememberSaveable { mutableStateOf<Long?>(-1L) }
    val selectedId = if (pick == -1L) state.own?.id else pick
    var confirmRemove by rememberSaveable { mutableStateOf(false) }

    // Leaving the screen stops a running recording; the audio is never kept.
    DisposableEffect(Unit) {
        viewModel.backToIntro()
        onDispose { if ((context as? Activity)?.isChangingConfigurations != true) viewModel.cancel() }
    }

    val start = { viewModel.start(name ?: state.own?.name.orEmpty(), selectedId) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { start() }
    val startWithPermission = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (val step = state.step) {
            OwnVoiceStep.Intro -> {
                state.info?.let { NoticeBanner(it, error = false, onDismiss = viewModel::dismissInfo) }
                val own = state.own
                if (own != null && !redo) {
                    Overview(own, state, onRedo = { redo = true }, onRemove = { confirmRemove = true })
                } else {
                    Intro(
                        name = name ?: own?.name.orEmpty(),
                        onName = { name = it },
                        people = state.people,
                        selectedId = selectedId,
                        // Tapping the picked name again means "I am someone new".
                        onPick = { p -> if (selectedId == p.id) pick = null else { pick = p.id; name = p.name } },
                        blocked = state.databaseNote,
                        onStart = startWithPermission,
                    )
                }
            }
            is OwnVoiceStep.Recording -> RecordingStep(step, onFinish = viewModel::finish, onCancel = viewModel::cancel)
            OwnVoiceStep.Processing -> Processing()
            is OwnVoiceStep.Done -> Done(step.name, onDone = { redo = false; onDone() })
            is OwnVoiceStep.Failed -> Failed(step.message, onRetry = { viewModel.backToIntro() }, onBack = onDone)
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Deine Stimme löschen?") },
            text = {
                Text(
                    "Offscribe erkennt dich dann nicht mehr von selbst. Dein Name bleibt in den Transkripten, " +
                        "in denen du schon bestätigt bist.",
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; redo = false; viewModel.remove() }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Overview(own: SpeakerProfile, state: OwnVoiceState, onRedo: () -> Unit, onRemove: () -> Unit) {
    Heading(if (own.voicePrint != null) "Deine Stimme ist eingerichtet" else "Deine Stimme fehlt noch")
    Text(OwnVoice.status(own, ::formatOwnVoiceDate), style = MaterialTheme.typography.bodyLarge)
    Text(
        "In Aufnahmen steht dein Name, sobald Offscribe deine Stimme sicher erkennt. Stimmt etwas nicht, " +
            "änderst du es in der Aufnahme unter „Sprecher“.",
        style = MaterialTheme.typography.bodyMedium,
    )
    PrivacyNote()
    Button(onClick = onRedo, enabled = state.databaseNote == null, modifier = Modifier.fillMaxWidth()) {
        Icon(AppIcons.Mic, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Neu einsprechen")
    }
    OutlinedButton(onClick = onRemove, enabled = state.databaseNote == null, modifier = Modifier.fillMaxWidth()) {
        Text("Stimme löschen", color = MaterialTheme.colorScheme.error)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Intro(
    name: String,
    onName: (String) -> Unit,
    people: List<SpeakerProfile>,
    selectedId: Long?,
    onPick: (SpeakerProfile) -> Unit,
    blocked: String?,
    onStart: () -> Unit,
) {
    Heading("Damit Offscribe dich erkennt")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberedLine(1, "Du liest einen kurzen Text vor. Das dauert etwa 30 Sekunden.")
        NumberedLine(2, "Offscribe merkt sich, wie deine Stimme klingt.")
        NumberedLine(3, "In deinen Aufnahmen steht dann von selbst dein Name, auch in denen, die du schon hast.")
    }
    PrivacyNote()
    OutlinedTextField(
        value = name,
        onValueChange = onName,
        label = { Text("Dein Name") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        modifier = Modifier.fillMaxWidth(),
    )
    if (people.isNotEmpty()) {
        Text("Hast du dich schon in einer Aufnahme benannt? Dann tippe auf deinen Namen, damit es eine Person bleibt:", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in people) {
                FilterChip(selected = p.id == selectedId, onClick = { onPick(p) }, label = { Text(p.name) })
            }
        }
    }
    Text(
        "Tipp: Such dir einen ruhigen Ort und sprich so laut wie in einem Gespräch.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    blocked?.let { Text("$it. Lösche unter „Sprecher“ alle Stimmdaten, dann geht es wieder.", color = MaterialTheme.colorScheme.error) }
    val valid = name.isNotBlank() && name.trim().length <= SpeakerDatabase.MAX_NAME_LENGTH && blocked == null
    Button(onClick = onStart, enabled = valid, modifier = Modifier.fillMaxWidth()) {
        Icon(AppIcons.Mic, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Los geht’s")
    }
    Text(
        "Mit „Los geht’s“ bist du einverstanden, dass Offscribe einen Abdruck deiner Stimme auf diesem Handy speichert.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun NumberedLine(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$n.", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun PrivacyNote() {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Bleibt auf deinem Handy", style = MaterialTheme.typography.titleSmall)
            Text(
                "Deine Stimme wird nur hier gespeichert und nie geteilt. Die Aufnahme zum Vorlesen wird sofort wieder " +
                    "verworfen. Du kannst deine Stimme jederzeit löschen.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun RecordingStep(step: OwnVoiceStep.Recording, onFinish: () -> Unit, onCancel: () -> Unit) {
    Heading("Lies bitte laut vor")
    Card(Modifier.fillMaxWidth()) {
        Text(OwnVoice.READING_TEXT, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(20.dp))
    }
    val time = TranscriptFormat.timestamp(step.seconds)
    val enough = step.seconds >= OwnVoice.MIN_RECORDING_SECONDS
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            if (enough) "$time · Du kannst jetzt auf „Fertig“ tippen." else "$time · Lies einfach weiter …",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        LinearProgressIndicator(
            progress = { (step.seconds / OwnVoice.TARGET_SECONDS).coerceIn(0.0, 1.0).toFloat() },
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
        Text("Lautstärke", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LinearProgressIndicator(
            progress = { AudioLevel.meterFraction(step.levelDb).toFloat() },
            color = MaterialTheme.colorScheme.tertiary,
            // The level changes many times a second: not read aloud.
            modifier = Modifier.fillMaxWidth().height(6.dp).clearAndSetSemantics {},
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Abbrechen") }
        Button(onClick = onFinish, enabled = enough, modifier = Modifier.weight(1f)) { Text("Fertig") }
    }
}

@Composable
private fun Processing() {
    Column(
        Modifier.fillMaxWidth().padding(top = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CircularProgressIndicator(Modifier.size(48.dp))
        Text("Einen Moment, deine Stimme wird ausgewertet …", style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Done(name: String, onDone: () -> Unit) {
    Heading("Geschafft!")
    Text(
        "Offscribe erkennt dich ab jetzt als $name, auch in Aufnahmen, die du schon hast.",
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Text(
        "Stimmt einmal etwas nicht, änderst du es in der Aufnahme unter „Sprecher“. Jede Bestätigung dort macht die " +
            "Erkennung noch etwas besser.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Fertig") }
}

@Composable
private fun Failed(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    Heading("Das hat nicht geklappt")
    Text(message, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Nochmal versuchen") }
    OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Zurück") }
}

private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy")

internal fun formatOwnVoiceDate(millis: Long): String = DATE_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
