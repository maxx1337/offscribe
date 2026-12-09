package de.offscribe.android.speakers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.offscribe.core.speakers.Consent
import de.offscribe.core.speakers.SpeakerDatabase
import de.offscribe.core.speakers.SpeakerProfile
import de.offscribe.core.speakers.SpeakerReview
import de.offscribe.core.speakers.SpeakerRow

/** The speakers of a recording under its transcript: who is who, suggestions to confirm (E-015). */
@Composable
fun SpeakerSection(
    review: SpeakerReview,
    onEdit: (SpeakerRow) -> Unit,
    onConfirm: (SpeakerRow) -> Unit,
    onLimit: (() -> Unit)? = null,
) {
    val rows = review.rows()
    if (rows.isEmpty()) return
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Sprecher", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (onLimit != null && review.data.canReduce) TextButton(onClick = onLimit) { Text("Zu viele?") }
    }
    for (row in rows) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val name = row.confirmedName?.let { " · $it" } ?: ""
                Text("${row.key}$name · ${row.speechSeconds.toLong()} s", style = MaterialTheme.typography.bodyMedium)
                Text(row.status, style = MaterialTheme.typography.bodySmall)
            }
            if (row.suggestedPersonId != null) TextButton(onClick = { onConfirm(row) }) { Text("Bestätigen") }
            TextButton(onClick = { onEdit(row) }) { Text(if (row.confirmedName != null || row.suggestedPersonId != null) "Ändern" else "Benennen") }
        }
    }
}

/**
 * How many people spoke? The speaker recognition sometimes splits one voice into several speakers (room, distance):
 * the most similar ones are joined until [current] drops to the chosen number ([RecordingSpeakerData.reducedTo]).
 */
@Composable
fun SpeakerCountDialog(current: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var count by remember { mutableStateOf((current - 1).coerceAtLeast(1)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Wie viele Personen sprechen?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Erkannt wurden $current Sprecher. Die ähnlichsten Stimmen werden zusammengelegt, bis es so viele " +
                        "sind wie gewählt. Neu transkribieren stellt die automatische Erkennung wieder her.",
                    style = MaterialTheme.typography.bodySmall,
                )
                for (n in 1 until current) {
                    Row(Modifier.fillMaxWidth().clickable { count = n }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = count == n, onClick = { count = n })
                        Text(if (n == 1) "1 Person" else "$n Personen")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(count) }) { Text("Zusammenlegen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/**
 * Who is speaker [row]? A known person, or a new one. A voice print is only stored for a new person when the user
 * records their consent here (GDPR Art. 9); without it, only the name is used.
 */
@Composable
fun AssignSpeakerDialog(
    row: SpeakerRow,
    people: List<SpeakerProfile>,
    onDismiss: () -> Unit,
    onPick: (Long) -> Unit,
    onNew: (String, Consent?) -> Unit,
    onUnassign: () -> Unit,
    /** Other speakers of the recording that [row] may be joined with (same voice, split by the recognition). */
    others: List<SpeakerRow> = emptyList(),
    onMerge: (SpeakerRow) -> Unit = {},
) {
    // null = new person. Never preselect an arbitrary person: "Übernehmen" could teach that person a stranger's voice.
    val current = row.personId?.takeIf { id -> people.any { it.id == id } }
    var selected by remember { mutableStateOf(current ?: row.suggestedPersonId) }
    var name by remember { mutableStateOf("") }
    var consentGiven by remember { mutableStateOf(false) }
    var consentNote by remember { mutableStateOf("") }
    val valid = if (selected != null) true else name.isNotBlank() && name.trim().length <= SpeakerDatabase.MAX_NAME_LENGTH &&
        consentNote.length <= Consent.MAX_NOTE_LENGTH
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Wer ist ${row.key}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (p in people) {
                    Row(Modifier.fillMaxWidth().clickable { selected = p.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected == p.id, onClick = { selected = p.id })
                        Text(p.name + if (p.recognizable) "" else " (ohne Stimmabdruck)")
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { selected = null }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == null, onClick = { selected = null })
                    Text("Neue Person")
                }
                if (selected == null) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                    Row(Modifier.clickable { consentGiven = !consentGiven }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = consentGiven, onCheckedChange = { consentGiven = it })
                        Text("Person hat eingewilligt, dass ihr Stimmabdruck gespeichert wird")
                    }
                    if (consentGiven) {
                        OutlinedTextField(
                            value = consentNote,
                            onValueChange = { consentNote = it },
                            label = { Text("Wie eingewilligt? (z. B. mündlich im Meeting)") },
                        )
                    } else {
                        Text(
                            "Ohne Einwilligung wird nur der Name verwendet; die Person wird später nicht wiedererkannt.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (others.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Oder: dieselbe Stimme wie", style = MaterialTheme.typography.bodySmall)
                    for (o in others) {
                        TextButton(onClick = { onMerge(o) }) { Text(o.confirmedName?.let { "${o.key} · $it" } ?: o.key) }
                    }
                }
                if (!row.canLearn) {
                    Text(
                        "Aus dieser Aufnahme wird kein Stimmabdruck mehr gelernt (schon zugeordnet, zu wenig Sprache " +
                            "oder Stimmdaten gelöscht). Nur der Name ändert sich.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                val person = selected
                if (person != null) {
                    onPick(person)
                } else {
                    onNew(name, if (consentGiven) Consent(System.currentTimeMillis(), consentNote.trim()) else null)
                }
            }) { Text("Übernehmen") }
        },
        dismissButton = {
            Row {
                if (row.confirmedName != null) TextButton(onClick = onUnassign) { Text("Aufheben") }
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
            }
        },
    )
}
