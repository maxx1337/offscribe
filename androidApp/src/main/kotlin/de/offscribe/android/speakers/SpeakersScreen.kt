package de.offscribe.android.speakers

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.android.recording.RecordingStore
import de.offscribe.core.speakers.Consent
import de.offscribe.core.speakers.PersonTexts
import de.offscribe.core.speakers.SpeakerDatabase
import de.offscribe.core.speakers.SpeakerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class SpeakersState(
    val people: List<SpeakerProfile> = emptyList(),
    /** Why the stored database cannot be used; then only "alle Stimmdaten löschen" is offered. */
    val note: String? = null,
    val error: String? = null,
    val info: String? = null,
)

/** The people in the speaker database: names, consent, voice prints, deleting (GDPR Art. 9, E-011, E-015). */
class SpeakersViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(SpeakersState())
    val state: StateFlow<SpeakersState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val (db, note) = withContext(Dispatchers.IO) { SpeakerStore.load(getApplication()) }
            _state.update { it.copy(people = db.speakers, note = note) }
        }
    }

    fun rename(id: Long, name: String) = change("Name geändert") { db, now -> db.rename(id, name, now) }

    fun giveConsent(id: Long, note: String) =
        change("Einwilligung eingetragen. Der Stimmabdruck entsteht beim nächsten Bestätigen in einer Aufnahme.") { db, now ->
            db.giveConsent(id, Consent(now, note.trim()), now)
        }

    fun revokeConsent(id: Long) = change("Einwilligung widerrufen, Stimmabdruck gelöscht") { db, now -> db.revokeConsent(id, now) }

    fun resetVoicePrint(id: Long) = change("Stimmabdruck gelöscht") { db, now -> db.resetVoicePrint(id, now) }

    fun delete(id: Long) = change("Person gelöscht. In Transkripten steht wieder S1, S2 …") { db, _ -> db.deleteSpeaker(id) }

    fun deleteAllVoiceData() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { SpeakerStore.deleteAllVoiceData(app, RecordingStore(app).allDirs(), System.currentTimeMillis()) }
            }
            outcome.onSuccess { _state.update { it.copy(info = "Alle Stimmabdrücke und Stimmdaten der Aufnahmen gelöscht", error = null) } }
                .onFailure { e -> _state.update { it.copy(error = de.offscribe.android.errors.UserErrors.describe(e)) } }
            refresh()
        }
    }

    fun dismiss() = _state.update { it.copy(error = null, info = null) }

    private fun change(done: String, action: (SpeakerDatabase, Long) -> Any) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { SpeakerStore.update(app) { db -> action(db, System.currentTimeMillis()) } }
            }
            outcome.onSuccess { _state.update { it.copy(info = done, error = null) } }
                .onFailure { e -> _state.update { it.copy(error = de.offscribe.android.errors.UserErrors.describe(e)) } }
            refresh()
        }
    }
}

private enum class PersonDialog { RENAME, CONSENT, REVOKE, RESET, DELETE }

@Composable
fun SpeakersScreen(onBack: () -> Unit, viewModel: SpeakersViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<Pair<PersonDialog, SpeakerProfile>?>(null) }
    var deleteAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.refresh() }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Zurück") }
            Spacer(Modifier.weight(1f))
            Text("Sprecher", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "Namen vergibst du unter „Aufnahmen“ beim Transkript. Ein Stimmabdruck wird nur mit Einwilligung der Person " +
                "gespeichert und bleibt auf diesem Handy. Widerruf löscht ihn sofort.",
            style = MaterialTheme.typography.bodyMedium,
        )
        state.error?.let { Message(it, error = true, onDismiss = viewModel::dismiss) }
        state.info?.takeIf { state.error == null }?.let { Message(it, error = false, onDismiss = viewModel::dismiss) }
        state.note?.let { Text("$it. Änderungen sind erst nach dem Löschen wieder möglich.", color = MaterialTheme.colorScheme.error) }

        if (state.people.isEmpty() && state.note == null) {
            Text("Noch keine Personen.", style = MaterialTheme.typography.bodyMedium)
        }
        for (p in state.people) {
            PersonCard(p, onAction = { dialog = it to p })
        }
        OutlinedButton(onClick = { deleteAll = true }, modifier = Modifier.fillMaxWidth()) { Text("Alle Stimmdaten löschen") }
        Spacer(Modifier.padding(16.dp))
    }

    dialog?.let { (kind, p) ->
        PersonActionDialog(
            kind,
            p,
            onDismiss = { dialog = null },
            onConfirm = { text ->
                when (kind) {
                    PersonDialog.RENAME -> viewModel.rename(p.id, text)
                    PersonDialog.CONSENT -> viewModel.giveConsent(p.id, text)
                    PersonDialog.REVOKE -> viewModel.revokeConsent(p.id)
                    PersonDialog.RESET -> viewModel.resetVoicePrint(p.id)
                    PersonDialog.DELETE -> viewModel.delete(p.id)
                }
                dialog = null
            },
        )
    }
    if (deleteAll) {
        AlertDialog(
            onDismissRequest = { deleteAll = false },
            title = { Text("Alle Stimmdaten löschen?") },
            text = {
                Text(
                    "Löscht alle Stimmabdrücke und die Stimmdaten in den Aufnahmen. Namen, Einwilligungen und Zuordnungen " +
                        "bleiben. Niemand wird mehr wiedererkannt, bis wieder Sprecher bestätigt werden.",
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteAllVoiceData(); deleteAll = false }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteAll = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun Message(text: String, error: Boolean, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) { Text("OK") }
    }
}

@Composable
private fun PersonCard(p: SpeakerProfile, onAction: (PersonDialog) -> Unit) {
    var expanded by remember(p.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(p.name, style = MaterialTheme.typography.titleMedium)
            Text(PersonTexts.consent(p, ::formatDate), style = MaterialTheme.typography.bodySmall)
            Text(PersonTexts.voicePrint(p), style = MaterialTheme.typography.bodySmall)
            if (expanded) {
                Row {
                    TextButton(onClick = { onAction(PersonDialog.RENAME) }) { Text("Umbenennen") }
                    if (p.consent == null) {
                        TextButton(onClick = { onAction(PersonDialog.CONSENT) }) { Text("Einwilligung eintragen") }
                    } else {
                        TextButton(onClick = { onAction(PersonDialog.REVOKE) }) { Text("Widerrufen") }
                    }
                }
                Row {
                    if (p.voicePrint != null) TextButton(onClick = { onAction(PersonDialog.RESET) }) { Text("Stimmabdruck löschen") }
                    TextButton(onClick = { onAction(PersonDialog.DELETE) }) { Text("Person löschen", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun PersonActionDialog(kind: PersonDialog, p: SpeakerProfile, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(if (kind == PersonDialog.RENAME) p.name else "") }
    val (title, body, button) = when (kind) {
        PersonDialog.RENAME -> Triple("Umbenennen", null, "Speichern")
        PersonDialog.CONSENT -> Triple(
            "Einwilligung eintragen",
            "${p.name} willigt ein, dass ein Stimmabdruck auf diesem Handy gespeichert wird, um die Person in Aufnahmen wiederzuerkennen.",
            "Eintragen",
        )
        PersonDialog.REVOKE -> Triple("Einwilligung widerrufen?", "Der Stimmabdruck von ${p.name} wird sofort gelöscht. Der Name bleibt.", "Widerrufen")
        PersonDialog.RESET -> Triple("Stimmabdruck löschen?", "Die Einwilligung bleibt; ein neuer Abdruck entsteht beim nächsten Bestätigen.", "Löschen")
        PersonDialog.DELETE -> Triple(
            "${p.name} löschen?",
            "Name, Einwilligung und Stimmabdruck werden gelöscht. In Transkripten steht dann wieder S1, S2 …",
            "Löschen",
        )
    }
    val needsText = kind == PersonDialog.RENAME || kind == PersonDialog.CONSENT
    val valid = when (kind) {
        PersonDialog.RENAME -> text.isNotBlank() && text.trim().length <= SpeakerDatabase.MAX_NAME_LENGTH
        PersonDialog.CONSENT -> text.length <= Consent.MAX_NOTE_LENGTH
        else -> true
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                body?.let { Text(it) }
                if (needsText) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text(if (kind == PersonDialog.RENAME) "Name" else "Wie eingewilligt? (z. B. mündlich im Meeting)") },
                        singleLine = kind == PersonDialog.RENAME,
                    )
                }
            }
        },
        confirmButton = {
            val destructive = kind == PersonDialog.REVOKE || kind == PersonDialog.RESET || kind == PersonDialog.DELETE
            TextButton(enabled = valid, onClick = { onConfirm(text) }) {
                Text(button, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy")

private fun formatDate(millis: Long): String = DATE_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
