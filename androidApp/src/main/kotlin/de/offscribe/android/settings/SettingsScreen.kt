package de.offscribe.android.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.offscribe.android.recording.RecordingSettings
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.ThemeSettings
import de.offscribe.core.security.AppLockDelay

/** The app lock switch and its delay. [onChange] with true asks for fingerprint, face or code first. */
class AppLockSetting(
    val enabled: Boolean,
    val available: Boolean,
    val onChange: (Boolean) -> Unit,
    val delay: AppLockDelay = AppLockDelay.DEFAULT,
    val onDelayChange: (AppLockDelay) -> Unit = {},
    /** The prompt for switching on failed. */
    val message: String? = null,
)

/** Where an entry of the settings leads. */
enum class SettingsTarget { PLAUD, SPEECH_MODEL, OWN_VOICE, DIAGNOSTICS }

/** Everything that is not used every day: app lock, recorder setup, speech model, diagnosis, privacy note. */
@Composable
fun SettingsScreen(appLock: AppLockSetting, onOpen: (SettingsTarget) -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Section("Sicherheit")
        val lockOn = appLock.enabled && appLock.available
        ListItem(
            headlineContent = { Text("App-Sperre") },
            supportingContent = {
                Text(
                    if (appLock.available) "Fingerabdruck, Gesicht oder Gerätecode, wenn du in die App zurückkehrst"
                    else "Braucht eine Displaysperre in den Android-Einstellungen",
                )
            },
            trailingContent = { Switch(checked = lockOn, onCheckedChange = null, enabled = appLock.available) },
            modifier = Modifier.toggleable(value = lockOn, enabled = appLock.available, role = Role.Switch, onValueChange = appLock.onChange),
        )
        appLock.message?.let {
            Text(
                "Nicht eingeschaltet: $it",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (lockOn) {
            Text(
                "Sperren nach Verlassen der App",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
            Column(Modifier.selectableGroup()) {
                AppLockDelay.all.forEach { option ->
                    ListItem(
                        headlineContent = { Text(option.label) },
                        leadingContent = { RadioButton(selected = option == appLock.delay, onClick = null) },
                        modifier = Modifier.selectable(
                            selected = option == appLock.delay, role = Role.RadioButton,
                            onClick = { appLock.onDelayChange(option) },
                        ),
                    )
                }
            }
        }
        HorizontalDivider()
        Section("Darstellung")
        ListItem(
            headlineContent = { Text("Farben vom Hintergrundbild") },
            supportingContent = { Text("Statt Offscribe-Türkis die Farben deines Hintergrundbilds verwenden. Dunkel oder hell folgt dem System.") },
            trailingContent = { Switch(checked = ThemeSettings.dynamicColor, onCheckedChange = null) },
            modifier = Modifier.toggleable(
                value = ThemeSettings.dynamicColor, role = Role.Switch,
                onValueChange = { ThemeSettings.setDynamicColor(context, it) },
            ),
        )
        HorizontalDivider()
        Section("Aufnahmen")
        ListItem(
            headlineContent = { Text("Rauschunterdrückung") },
            supportingContent = {
                Text(
                    "Bei Aufnahmen mit dem Handy: dämpft gleichmäßiges Rauschen wie Lüftung oder Brummen und hebt leise " +
                        "Stimmen an. Läuft nur auf dem Handy. Gilt ab der nächsten Aufnahme, nicht für den Plaud-Rekorder.",
                )
            },
            trailingContent = { Switch(checked = RecordingSettings.noiseReduction, onCheckedChange = null) },
            modifier = Modifier.toggleable(
                value = RecordingSettings.noiseReduction, role = Role.Switch,
                onValueChange = { RecordingSettings.setNoiseReduction(context, it) },
            ),
        )
        Entry("Plaud-Rekorder", "Rekorder verbinden und Aufnahmen aufs Handy laden") { onOpen(SettingsTarget.PLAUD) }
        Entry("Sprachmodell", "Modell einrichten und eine Audiodatei testweise transkribieren") { onOpen(SettingsTarget.SPEECH_MODEL) }
        Entry("Meine Stimme", "Einmal einsprechen, damit Offscribe dich in Aufnahmen erkennt") { onOpen(SettingsTarget.OWN_VOICE) }
        HorizontalDivider()
        Section("Hilfe")
        Entry("Gerätediagnose", "Bluetooth-Bericht, falls der Rekorder nicht gefunden wird") { onOpen(SettingsTarget.DIAGNOSTICS) }
        HorizontalDivider()
        Section("Datenschutz")
        Text(
            "Audio, Transkripte und Stimmabdrücke bleiben auf diesem Handy. Eine Aufnahme verlässt es nur, wenn du sie " +
                "selbst über „Teilen“ weitergibst. Stimmabdrücke werden nie geteilt.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        version?.let {
            Text(
                "Version $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun Entry(title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Icon(AppIcons.ChevronRight, contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick, role = Role.Button),
    )
}
