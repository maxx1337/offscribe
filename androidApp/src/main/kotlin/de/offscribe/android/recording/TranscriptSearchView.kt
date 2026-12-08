package de.offscribe.android.recording

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.search.SearchHit
import de.offscribe.core.search.SearchPeriod
import de.offscribe.core.search.SearchResult
import de.offscribe.core.search.TranscriptSearch
import de.offscribe.core.speakers.SpeakerProfile

/** Search field over all transcripts; the filters show once something is typed. */
@Composable
fun TranscriptSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    period: SearchPeriod,
    onPeriod: (SearchPeriod) -> Unit,
    personId: Long?,
    onPerson: (Long?) -> Unit,
    people: List<SpeakerProfile>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("In Transkripten suchen") },
            trailingIcon = if (query.isNotEmpty()) ({ TextButton(onClick = { onQuery("") }) { Text("✕") } }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        )
        if (query.isBlank()) return@Column
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (p in SearchPeriod.entries) {
                FilterChip(selected = p == period, onClick = { onPeriod(p) }, label = { Text(p.label) })
            }
            if (people.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                val name = people.firstOrNull { it.id == personId }?.name
                Box {
                    FilterChip(selected = name != null, onClick = { open = true }, label = { Text(name ?: "Alle Sprecher") })
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        DropdownMenuItem(text = { Text("Alle Sprecher") }, onClick = { onPerson(null); open = false })
                        for (p in people.sortedBy { it.name.lowercase() }) {
                            DropdownMenuItem(text = { Text(p.name) }, onClick = { onPerson(p.id); open = false })
                        }
                    }
                }
            }
        }
    }
}

/** The hits; a tap opens the recording at that piece. [result] is null while searching. */
@Composable
fun TranscriptSearchResults(query: String, result: SearchResult?, onOpen: (SearchHit) -> Unit, formatStart: (Long) -> String) {
    when {
        TranscriptSearch.terms(query).isEmpty() ->
            Text("Ein Wort mit mindestens ${TranscriptSearch.MIN_QUERY_LENGTH} Zeichen eingeben.", style = MaterialTheme.typography.bodyMedium)
        result == null -> Text("Suche …", style = MaterialTheme.typography.bodyMedium)
        result.hits.isEmpty() -> Text("Keine Treffer.", style = MaterialTheme.typography.bodyMedium)
        else -> {
            val count = if (result.truncated) "Die ersten ${result.hits.size} Treffer" else "${result.hits.size} Treffer"
            val recordings = if (result.recordingCount == 1) "1 Aufnahme" else "${result.recordingCount} Aufnahmen"
            Text("$count in $recordings", style = MaterialTheme.typography.labelLarge)
            var lastRecording: String? = null
            for (hit in result.hits) {
                if (hit.recordingId != lastRecording) {
                    lastRecording = hit.recordingId
                    Text(
                        "${hit.title} · ${formatStart(hit.startedAtMillis)}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                val place = if (hit.pieceIndex == SearchHit.TITLE) "Titel" else TranscriptFormat.timestamp(hit.startSeconds)
                Card(
                    Modifier.fillMaxWidth().clickable { onOpen(hit) }
                        .semantics { contentDescription = "Treffer bei $place: ${hit.snippet}. Öffnet die Aufnahme an dieser Stelle." },
                ) {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(place, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(highlighted(hit), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

private fun highlighted(hit: SearchHit): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (r in hit.highlights) {
        append(hit.snippet.substring(at, r.start))
        pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
        append(hit.snippet.substring(r.start, r.end))
        pop()
        at = r.end
    }
    append(hit.snippet.substring(at))
}
