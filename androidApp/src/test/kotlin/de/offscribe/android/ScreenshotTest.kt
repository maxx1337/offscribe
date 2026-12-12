package de.offscribe.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.material3.SnackbarHostState
import de.offscribe.android.asr.TranscriptionJobState
import de.offscribe.android.plaud.AutoSyncCardContent
import de.offscribe.android.plaud.DeviceRecordingRow
import de.offscribe.android.plaud.FoundRecorder
import de.offscribe.android.plaud.PlaudScreenActions
import de.offscribe.android.plaud.PlaudScreenContent
import de.offscribe.android.plaud.PlaudState
import de.offscribe.core.plaud.DeviceRecording
import de.offscribe.core.plaud.PlaudAdvertisement
import de.offscribe.android.plaud.RecorderActions
import de.offscribe.android.plaud.RecorderCardContent
import de.offscribe.core.plaud.RecorderBattery
import de.offscribe.core.plaud.RecordingClock
import de.offscribe.core.plaud.RecordingMode
import de.offscribe.android.recording.PlaybackState
import de.offscribe.android.recording.RecordingDetail
import de.offscribe.android.recording.RecordingManagement
import de.offscribe.android.recording.StoredRecording
import de.offscribe.android.recording.RecordingStore
import de.offscribe.android.recording.WaveformPlayer
import de.offscribe.core.audio.Waveform
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.offscribe.android.settings.AppLockSetting
import de.offscribe.android.ui.OffscribeTheme
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.recording.TranscriptCodec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import org.junit.Before
import org.junit.Rule
import java.util.TimeZone
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Pictures of the main screens, rendered without an emulator (Robolectric) and compared with the reference
 * images in `androidApp/screenshots/` (Roborazzi). Only synthetic recordings, no real data (hard rule 3).
 *
 * Update the references after a deliberate UI change: `./gradlew :androidApp:recordRoborazziDebug`.
 * Check: `./gradlew :androidApp:verifyRoborazziDebug` (runs in CI).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Times in the pictures as a user in Germany sees them, whatever the machine's zone. */
    @Before
    fun timeZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
    }

    private fun show() {
        // The activity's default view model factory is a process-wide singleton that keeps the first test's
        // Application (whose data folder Robolectric deletes afterwards): give each test its own.
        val owner = TestViewModelOwner(ApplicationProvider.getApplicationContext())
        compose.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            OffscribeTheme {
                App(
                    modelImportRequested = false, onModelImportHandled = {},
                    plaudRequested = false, onPlaudHandled = {},
                    appLock = AppLockSetting(enabled = true, available = true, onChange = {}),
                )
            }
            }
        }
        compose.waitForIdle()
    }

    /** The list is read off the main thread: wait until it shows. */
    private fun waitForList() {
        // Real time: the view model reads on Dispatchers.IO, which the test clock does not drive.
        repeat(100) {
            compose.waitForIdle()
            if (compose.onAllNodesWithText("Teamrunde", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(100)
        }
        error("Die Aufnahmeliste wurde nicht angezeigt")
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$name.png", roborazziOptions = OPTIONS)
    }

    @Test
    fun firstStart() {
        show()
        capture("aufnahmen-leer")
    }

    @Test
    @Config(qualifiers = "+night")
    fun firstStartDark() {
        show()
        capture("aufnahmen-leer-dunkel")
    }

    @Test
    fun recordingsList() {
        seed()
        show()
        waitForList()
        capture("aufnahmen-liste")
    }

    @Test
    @Config(qualifiers = "+night")
    fun recordingsListDark() {
        seed()
        show()
        waitForList()
        capture("aufnahmen-liste-dunkel")
    }

    @Test
    fun recordingsListLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        seed()
        show()
        waitForList()
        capture("aufnahmen-liste-schrift-200")
    }

    @Test
    fun joinRecordings() {
        seed()
        show()
        waitForList()
        compose.onNodeWithText("Auswählen").performClick()
        compose.onNodeWithText("Interview Kundenservice", useUnmergedTree = true).performClick()
        compose.onNodeWithText(TEAM_MEETING, useUnmergedTree = true).performClick()
        compose.onNodeWithText("Verbinden").performClick()
        capture("aufnahmen-verbinden")
    }

    @Test
    fun recordingDetail() {
        seed()
        show()
        waitForList()
        compose.onNodeWithText("Teamrunde", substring = true, useUnmergedTree = true).performClick()
        capture("aufnahme-ansicht")
    }

    @Test
    fun waveformPlayer() {
        showPlayer()
        capture("player-wellenform")
    }

    @Test
    @Config(qualifiers = "+night")
    fun waveformPlayerDark() {
        showPlayer()
        capture("player-wellenform-dunkel")
    }

    /** The whole recorder tab while connected, scrolled out to its full length (tall window). */
    @Test
    @Config(qualifiers = "w393dp-h1900dp-xxhdpi")
    fun plaudScreenConnected() {
        showPlaudScreen(PLAUD_CONNECTED.copy(selected = setOf(PLAUD_START - 3_600)))
        capture("plaud-rekorder")
    }

    @Test
    @Config(qualifiers = "+night")
    fun plaudScreenLoadingDark() {
        showPlaudScreen(PLAUD_CONNECTED.copy(busy = "Lade Aufnahme 1 von 2 …", progress = 0.42f))
        capture("plaud-rekorder-laden-dunkel")
    }

    @Test
    fun plaudScreenSearching() {
        val found = FoundRecorder("00:00:00:00:00:01", "PLAUD NOTE", PlaudAdvertisement(0, "000000000042", 20), -58)
        showPlaudScreen(PlaudState(recorders = listOf(found), setUpSerials = setOf("000000000042")))
        capture("plaud-rekorder-suchen")
    }

    @Test
    @Config(qualifiers = "+night")
    fun plaudRecorderCardRecordingDark() {
        showRecorderCard(
            PlaudState(
                recorderRecording = true, recordingSessionId = 1L, battery = RecorderBattery(15, charging = false),
                recordingClock = RecordingClock(1L, anchorMillis = CARD_NOW - 754_000),
                recordingMode = RecordingMode.ADAPTIVE,
            ),
        )
        capture("plaud-rekorder-aufnahme-dunkel")
    }

    @Test
    @Config(qualifiers = "+night")
    fun plaudRecorderCardPausedDark() {
        showRecorderCard(
            PlaudState(
                recorderRecording = true, recorderPaused = true, recordingSessionId = 1L,
                recordingClock = RecordingClock(1L, anchorMillis = 0, pausedElapsedMillis = 3_723_000),
                battery = RecorderBattery(54, charging = true), recordingMode = RecordingMode.ENERGY_SAVING,
            ),
        )
        capture("plaud-rekorder-pausiert-dunkel")
    }

    /** The recorder tab with a made-up state; Robolectric has no Bluetooth to connect a recorder. */
    private fun showPlaudScreen(state: PlaudState) {
        compose.setContent {
            OffscribeTheme {
                Surface {
                    PlaudScreenContent(
                        state, granted = true, PlaudScreenActions(),
                        autoSyncCard = { AutoSyncCardContent(state) {} },
                        now = { CARD_NOW }, ticking = false,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** The recorder card of the Plaud screen alone; Robolectric has no Bluetooth to connect a recorder. */
    private fun showRecorderCard(state: PlaudState) {
        val withStatus = state.copy(status = listOf("Rauschunterdrückung und Pegelregelung: an", "Protokoll 20, Mono"))
        compose.setContent {
            OffscribeTheme {
                Surface {
                    Box(Modifier.fillMaxSize().padding(16.dp)) {
                        RecorderCardContent("PLAUD NOTE", withStatus, RecorderActions(), now = { CARD_NOW }, ticking = false)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /**
     * The player alone with a made-up waveform: the system player cannot open audio under Robolectric, so the
     * recording view shows no player there. Four spoken pieces with pauses, the second one playing.
     */
    private fun showPlayer() {
        val segments = listOf(
            TranscriptSegment(0.5, 5.5, "a"),
            TranscriptSegment(6.5, 13.0, "b"),
            TranscriptSegment(14.0, 20.0, "c"),
            TranscriptSegment(21.0, 23.0, "d"),
        )
        val rate = Waveform.DEFAULT_BINS_PER_SECOND
        val random = java.util.Random(7)
        val levels = FloatArray(23 * rate) { bin ->
            val t = bin.toDouble() / rate
            val speaking = segments.any { t >= it.startSeconds && t < it.endSeconds }
            // Words of varying length and loudness while speaking, low room noise otherwise.
            val word = kotlin.math.abs(kotlin.math.sin(t * 2.3) * kotlin.math.sin(t * 5.9))
            if (speaking) (0.01 + 0.3 * word * (0.4 + 0.6 * random.nextDouble())).toFloat()
            else (0.002 + 0.002 * random.nextDouble()).toFloat()
        }
        val state = PlaybackState(
            ready = true, playing = true, positionSeconds = 9.4, durationSeconds = 23.0,
            waveform = Waveform(rate, levels), speed = 1.5,
        )
        compose.setContent {
            OffscribeTheme {
                Surface {
                    Box(Modifier.fillMaxSize().padding(16.dp)) {
                        WaveformPlayer(state, segments, currentPiece = 1, onSeek = {}, onToggle = {}, onSkip = {}, onCycleSpeed = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /**
     * A recording while it is being transcribed: progress at the top, the recognized sentences grow below
     * (the list only shows the progress). The job is made up; Robolectric cannot run the recognizer.
     */
    @Test
    fun liveTranscription() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = RecordingStore(app)
        add(store, "20261209-100000-6a7b", "Sprachnotiz 09.12. 10:00", LocalDateTime.of(2026, 12, 9, 10, 0), 12 * 60.0, null)
        val recording = store.get("20261209-100000-6a7b")!!
        // Robolectric's MediaPlayer needs to be told about the file; then the player shows as on a phone.
        val audio = store.audioFile(recording.info.id)
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(audio.path), ShadowMediaPlayer.MediaInfo(12 * 60_000, 0))
        val job = TranscriptionJobState(
            fileName = recording.info.title, running = true, stage = "Transkribiere … 35 % (252 s Audio)", fraction = 0.35f,
            partial = listOf(
                TranscriptSegment(0.0, 6.0, "Kurze Notiz zum Kundentermin von heute Vormittag."),
                TranscriptSegment(6.0, 13.5, "Der Kunde möchte die Auswertung bis Ende der Woche, am liebsten als PDF."),
                TranscriptSegment(13.5, 19.0, "Offen ist noch, wer die Zahlen aus dem dritten Quartal liefert."),
            ),
            recordingId = recording.info.id,
        )
        val owner = TestViewModelOwner(app)
        compose.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                OffscribeTheme {
                    RecordingDetail(
                        recording, audio, review = null, onClose = {}, recordingNow = false,
                        editing = null,
                        manage = RecordingManagement(
                            transcription = job, audioReady = true, canTranscribe = false, modelMissing = false, speakerError = null,
                            onTranscribe = {}, onCancelTranscription = {}, onCopy = {}, onDelete = {}, onEditSpeaker = {},
                            onConfirmSuggestion = {}, onOpenModelSetup = {}, error = null, onDismissError = {},
                            snackbar = SnackbarHostState(),
                        ),
                    )
                }
            }
        }
        capture("aufnahme-live-transkription")
    }

    @Test
    fun speakers() {
        show()
        compose.onNodeWithText("Sprecher").performClick()
        capture("sprecher")
    }

    @Test
    fun ownVoice() {
        show()
        compose.onNodeWithText("Sprecher").performClick()
        compose.onNodeWithText("Stimme einsprechen").performClick()
        capture("meine-stimme")
    }

    @Test
    fun settings() {
        show()
        compose.onNodeWithText("Einstellungen").performClick()
        capture("einstellungen")
    }

    /** Three made-up recordings: two transcribed, one not yet. */
    private fun seed() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = RecordingStore(app)
        add(store, "20261207-093000-0a1b", TEAM_MEETING, LocalDateTime.of(2026, 12, 7, 9, 30), 23 * 60.0, listOf(
            TranscriptSegment(0.0, 6.5, "Guten Morgen zusammen, wir fangen mit dem Stand der Auslieferung an."),
            TranscriptSegment(6.5, 14.0, "Die Android-Version ist fertig, für iOS fehlt noch der Test am Gerät."),
            TranscriptSegment(14.0, 21.0, "Dann planen wir den Test für Donnerstag und sprechen danach über die Oberfläche."),
            TranscriptSegment(21.0, 27.5, "Einverstanden. Ich bringe zwei Testgeräte mit."),
        ))
        add(store, "20261205-141500-2c3d", "Interview Kundenservice", LocalDateTime.of(2026, 12, 5, 14, 15), 41 * 60.0, listOf(
            TranscriptSegment(0.0, 5.0, "Wie lange arbeiten Sie schon im Kundenservice?"),
            TranscriptSegment(5.0, 11.0, "Seit gut drei Jahren, vorher war ich im Vertrieb."),
        ))
        add(store, "20261204-180200-4e5f", "Sprachnotiz 04.12. 18:02", LocalDateTime.of(2026, 12, 4, 18, 2), 95.0, null)
    }

    private fun add(store: RecordingStore, id: String, title: String, start: LocalDateTime, seconds: Double, transcript: List<TranscriptSegment>?) {
        val millis = start.atZone(ZoneId.of("Europe/Berlin")).toInstant().toEpochMilli()
        val dir = store.create(RecordingInfo(id, RecordingSource.PHONE, title, millis, null, null))
        // A silent WAV of the right length (sparse file: only the header is written).
        val dataBytes = (seconds * RecordingFiles.PHONE_SAMPLE_RATE).toLong() * 2
        val header = Pcm16Wav.header(RecordingFiles.PHONE_SAMPLE_RATE, dataBytes)
        RandomAccessFile(File(dir, RecordingFiles.AUDIO), "rw").use {
            it.write(header)
            it.setLength(header.size + dataBytes)
        }
        transcript?.let { File(dir, RecordingFiles.TRANSCRIPT).writeText(TranscriptCodec.encode(it)) }
    }

    private companion object {
        const val TEAM_MEETING = "Teamrunde Auslieferung"

        /** Fixed "now" for the recorder card, so the running time is the same in every run (12:34). */
        const val CARD_NOW = 1_800_000_000_000L

        /** Start of the newest made-up recording on the recorder (seconds), a day before [CARD_NOW]. */
        const val PLAUD_START = 1_799_913_600L

        /** A connected recorder with four recordings: two new, one half loaded, one on the phone. */
        val PLAUD_CONNECTED = PlaudState(
            connected = FoundRecorder("00:00:00:00:00:01", "PLAUD NOTE", PlaudAdvertisement(0, "000000000042", 20), -58),
            rows = listOf(
                DeviceRecordingRow(DeviceRecording(PLAUD_START, 4_800_000, 0, 0), onPhone = 0, complete = false),
                DeviceRecordingRow(DeviceRecording(PLAUD_START - 3_600, 1_200_000, 0, 0), onPhone = 0, complete = false),
                DeviceRecordingRow(DeviceRecording(PLAUD_START - 90_000, 9_600_000, 0, 0), onPhone = 4_800_000, complete = false),
                DeviceRecordingRow(DeviceRecording(PLAUD_START - 180_000, 2_400_000, 0, 0), onPhone = 2_400_000, complete = true, playableId = "x"),
            ),
            battery = RecorderBattery(76, charging = false),
            recordingMode = RecordingMode.PERFORMANCE,
            status = listOf("Rauschunterdrückung und Pegelregelung: an", "Protokoll 20, Mono"),
        )

        /** Small rendering differences between machines (anti-aliasing) are not a changed screen. */
        @OptIn(ExperimentalRoborazziApi::class)
        val OPTIONS = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.01f))
    }
}

private class TestViewModelOwner(app: Application) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
    override val viewModelStore = ViewModelStore()
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory = ViewModelProvider.AndroidViewModelFactory(app)
}
