package de.offscribe.android

import android.content.Intent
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
    private lateinit var lockGate: AppLockGate

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockGate = AppLockGate.get(this)
        ThemeSettings.load(this)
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

private enum class Tab(val label: String, val icon: ImageVector) {
    RECORDINGS("Aufnahmen", AppIcons.List),
    SPEAKERS("Sprecher", AppIcons.People),
    SETTINGS("Einstellungen", AppIcons.Settings),
}

private fun SettingsTarget.title() = when (this) {
    SettingsTarget.PLAUD -> "Plaud-Rekorder"
    SettingsTarget.SPEECH_MODEL -> "Sprachmodell"
    SettingsTarget.DIAGNOSTICS -> "Gerätediagnose"
}

/**
 * Three tabs (recordings, speakers, settings) with a bottom bar. A recording or a settings page opens on top of
 * them, without the bar; back returns to the tab.
 */
@Composable
internal fun App(
    modelImportRequested: Boolean,
    onModelImportHandled: () -> Unit,
    plaudRequested: Boolean,
    onPlaudHandled: () -> Unit,
    appLock: AppLockSetting,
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
            page = SettingsTarget.PLAUD
            onPlaudHandled()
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
                            SettingsTarget.PLAUD -> PlaudScreen(onOpenRecordings = { page = null; tab = Tab.RECORDINGS })
                            SettingsTarget.SPEECH_MODEL -> TranscriptionTestScreen(
                                startImport = modelImportRequested,
                                onImportStarted = onModelImportHandled,
                            )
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
                            onOpenPlaud = { page = SettingsTarget.PLAUD },
                        )
                        Tab.SPEAKERS -> ScreenScaffold("Sprecher") { SpeakersScreen() }
                        Tab.SETTINGS -> ScreenScaffold("Einstellungen") { SettingsScreen(appLock, onOpen = { page = it }) }
                    }
                }
            }
        }
    }
}
