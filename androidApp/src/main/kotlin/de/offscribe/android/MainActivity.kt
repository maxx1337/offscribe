package de.offscribe.android

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import de.offscribe.android.recording.AudioImporter
import de.offscribe.android.recording.RecordingSettings
import de.offscribe.android.recording.Recordings
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import de.offscribe.android.asr.TranscriptionTestScreen
import de.offscribe.android.diagnostics.DiagnosticsScreen
import de.offscribe.android.plaud.PlaudScreen
import de.offscribe.android.recording.RecordingDetailRoute
import de.offscribe.android.recording.RecordingsScreen
import de.offscribe.android.security.AppLockGate
import de.offscribe.android.security.LockScreen
import de.offscribe.android.settings.AppLockSetting
import de.offscribe.android.settings.SettingsScreen
import de.offscribe.android.settings.SettingsTarget
import de.offscribe.android.speakers.OwnVoiceScreen
import de.offscribe.android.speakers.SpeakersScreen
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.OffscribeTheme
import de.offscribe.android.ui.ThemeSettings
import de.offscribe.android.ui.ScreenScaffold

class MainActivity : ComponentActivity() {
    /** Set when the download page sends the user back (offscribe://modell-import). */
    private var modelImportRequested by mutableStateOf(false)
    /** Set when the Plaud download notification is tapped. */
    private var plaudRequested by mutableStateOf(false)
    /** Set when audio files were shared to the app: the recordings list shows the import. */
    private var recordingsRequested by mutableStateOf(false)
    private lateinit var lockGate: AppLockGate

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockGate = AppLockGate.get(this)
        // Before any shared file is imported: the follow-up (transcription) must be wired even while locked.
        Recordings.install(this)
        ThemeSettings.load(this)
        RecordingSettings.load(this)
        if (savedInstanceState == null) handleDeepLink(intent)
        setContent {
            OffscribeTheme {
                // While locked the app is not composed at all (nothing to tap, focus or read aloud); its saved
                // state and the view models survive.
                val saved = rememberSaveableStateHolder()
                if (!lockGate.locked) {
                    saved.SaveableStateProvider("app") {
                        App(
                            modelImportRequested = modelImportRequested, onModelImportHandled = { modelImportRequested = false },
                            plaudRequested = plaudRequested, onPlaudHandled = { plaudRequested = false },
                            recordingsRequested = recordingsRequested, onRecordingsHandled = { recordingsRequested = false },
                            appLock = AppLockSetting(
                                enabled = lockGate.enabled, available = lockGate.deviceSecure,
                                onChange = { lockGate.setEnabled(this@MainActivity, it) },
                                delay = lockGate.delay, onDelayChange = lockGate::changeDelay,
                                message = lockGate.settingsMessage,
                            ),
                        )
                    }
                } else {
                    LaunchedEffect(Unit) { lockGate.prompt(this@MainActivity) }
                    LockScreen(
                        message = lockGate.message,
                        onUnlock = { lockGate.prompt(this@MainActivity) },
                        onBack = { moveTaskToBack(true) },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lockGate.onStart(this)
        // "Automatisch übertragen" (E-025): opening the app connects to the recorder if it is near.
        de.offscribe.android.plaud.PlaudController.get(this).appShown()
    }

    override fun onResume() {
        super.onResume()
        lockGate.onResume()
    }

    override fun onStop() {
        lockGate.onStop(this)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAUD, false) == true) plaudRequested = true
        if (intent == null) return
        val shared = sharedAudio(intent)
        if (shared.isNotEmpty()) {
            // From the recent apps the activity gets the old intent again: no second import.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
            // Runs without the screen (also while the app lock shows); the list shows progress after unlocking.
            AudioImporter.import(this, shared)
            recordingsRequested = true
            return
        }
        val uri = intent.data ?: return
        // The link only opens a screen; it carries no data and triggers nothing without a further tap.
        if (intent.action == Intent.ACTION_VIEW && uri.scheme == DEEP_LINK_SCHEME && uri.host == DEEP_LINK_MODEL_IMPORT) {
            modelImportRequested = true
        }
    }

    /**
     * Audio files shared to the app ("Teilen" → Offscribe) or opened with it ("Öffnen mit"), E-021. Only
     * `content://` URIs; the import reads them once with the read grant that comes with the intent.
     */
    private fun sharedAudio(intent: Intent): List<Uri> {
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data?.takeIf { intent.type != null })
            else -> emptyList()
        }
        return uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }
    }

    companion object {
        const val DEEP_LINK_SCHEME = "offscribe"
        const val DEEP_LINK_MODEL_IMPORT = "modell-import"
        const val EXTRA_OPEN_PLAUD = "de.offscribe.android.OPEN_PLAUD"
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    RECORDINGS("Aufnahmen", AppIcons.List),
    RECORDER("Rekorder", AppIcons.Recorder),
    SPEAKERS("Sprecher", AppIcons.People),
    SETTINGS("Einstellungen", AppIcons.Settings),
}

private fun SettingsTarget.title() = when (this) {
    SettingsTarget.SPEECH_MODEL -> "Sprachmodell"
    SettingsTarget.OWN_VOICE -> "Meine Stimme"
    SettingsTarget.DIAGNOSTICS -> "Gerätediagnose"
}

/**
 * Four tabs (recordings, Plaud recorder, speakers, settings) with a bottom bar. The recorder has its own tab, so back
 * from it never lands in the settings (user, 2026-12-11). A recording or a settings page opens on top of the tabs,
 * without the bar; back returns to the tab.
 */
@Composable
internal fun App(
    modelImportRequested: Boolean,
    onModelImportHandled: () -> Unit,
    plaudRequested: Boolean,
    onPlaudHandled: () -> Unit,
    appLock: AppLockSetting,
    recordingsRequested: Boolean = false,
    onRecordingsHandled: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(Tab.RECORDINGS) }
    var page by rememberSaveable { mutableStateOf<SettingsTarget?>(null) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var openPiece by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(modelImportRequested) {
        if (modelImportRequested) {
            openId = null
            page = SettingsTarget.SPEECH_MODEL
        }
    }
    LaunchedEffect(plaudRequested) {
        if (plaudRequested) {
            openId = null
            openPiece = null
            page = null
            tab = Tab.RECORDER
            onPlaudHandled()
        }
    }
    LaunchedEffect(recordingsRequested) {
        if (recordingsRequested) {
            openId = null
            page = null
            tab = Tab.RECORDINGS
            onRecordingsHandled()
        }
    }
    val showTabs = openId == null && page == null
    Scaffold(
        // Each screen has its own top bar and takes the status bar inset itself.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showTabs) {
                NavigationBar {
                    for (t in Tab.entries) {
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(t.icon, contentDescription = null) },
                            label = { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            val id = openId
            val target = page
            when {
                id != null -> RecordingDetailRoute(
                    id = id,
                    startAtPiece = openPiece,
                    onClose = { openId = null; openPiece = null },
                    onOpenModelSetup = { openId = null; page = SettingsTarget.SPEECH_MODEL },
                )
                target != null -> {
                    BackHandler { page = null }
                    ScreenScaffold(target.title(), onBack = { page = null }) {
                        when (target) {
                            SettingsTarget.SPEECH_MODEL -> TranscriptionTestScreen(
                                startImport = modelImportRequested,
                                onImportStarted = onModelImportHandled,
                            )
                            SettingsTarget.OWN_VOICE -> OwnVoiceScreen(onDone = { page = null })
                            SettingsTarget.DIAGNOSTICS -> DiagnosticsScreen()
                        }
                    }
                }
                else -> {
                    // Back on another tab returns to the recordings first, as usual on Android.
                    BackHandler(enabled = tab != Tab.RECORDINGS) { tab = Tab.RECORDINGS }
                    when (tab) {
                        Tab.RECORDINGS -> RecordingsScreen(
                            onOpen = { recordingId, piece -> openPiece = piece; openId = recordingId },
                            onOpenModelSetup = { page = SettingsTarget.SPEECH_MODEL },
                            onOpenPlaud = { tab = Tab.RECORDER },
                        )
                        Tab.RECORDER -> ScreenScaffold("Plaud-Rekorder") {
                            PlaudScreen(
                                onOpenRecordings = { tab = Tab.RECORDINGS },
                                // Back from the recording returns to the recorder tab (tab stays).
                                onOpenRecording = { recordingId -> openPiece = null; openId = recordingId },
                            )
                        }
                        Tab.SPEAKERS -> ScreenScaffold("Sprecher") { SpeakersScreen(onOpenOwnVoice = { page = SettingsTarget.OWN_VOICE }) }
                        Tab.SETTINGS -> ScreenScaffold("Einstellungen") { SettingsScreen(appLock, onOpen = { page = it }) }
                    }
                }
            }
        }
    }
}
