package de.offscribe.android.plaud

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import de.offscribe.android.asr.AsrModels
import de.offscribe.android.asr.TranscriptionJob
import de.offscribe.android.ble.AndroidPlaudLink
import de.offscribe.android.ble.BleScanner
import de.offscribe.android.recording.RecordingStore
import de.offscribe.android.recording.Recordings
import de.offscribe.core.plaud.AutoSyncPolicy
import de.offscribe.core.plaud.AutoSyncRecorder
import de.offscribe.core.plaud.DeviceRecording
import de.offscribe.core.plaud.RecordingClock
import de.offscribe.core.plaud.PlaudAdvertisement
import de.offscribe.core.plaud.PlaudClient
import de.offscribe.core.plaud.PlaudEcc
import de.offscribe.core.crypto.JcaEccP256
import de.offscribe.core.plaud.PlaudHandshakeRejected
import de.offscribe.core.errors.StorageCheck
import de.offscribe.core.errors.StorageVerdict
import de.offscribe.core.errors.UserMessages
import de.offscribe.android.errors.UserErrors
import de.offscribe.core.plaud.PlaudSync
import de.offscribe.core.plaud.DeviceReport
import de.offscribe.core.plaud.DeviceReportLog
import de.offscribe.core.plaud.PlaudLinkClosedException
import de.offscribe.core.plaud.PlaudStatus
import de.offscribe.core.plaud.RecorderBattery
import de.offscribe.core.plaud.RecordingMode
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds
import de.offscribe.core.recording.RecordingFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** A recorder seen in the scan. */
data class FoundRecorder(val address: String, val name: String?, val advertisement: PlaudAdvertisement, val rssi: Int)

/**
 * One recording on the recorder and how much of it the phone has. [playableId] is the recording's folder once it is
 * downloaded and decrypted (it opens in the player right away).
 */
data class DeviceRecordingRow(
    val recording: DeviceRecording,
    val onPhone: Long,
    val complete: Boolean,
    val playableId: String? = null,
    /** Deleted in Offscribe and not loaded again since: automatic transfer leaves it (E-025, Nachtrag 2026-12-12). */
    val deleted: Boolean = false,
)

data class PlaudState(
    val scanning: Boolean = false,
    val recorders: List<FoundRecorder> = emptyList(),
    /** Serials that already have a signature (set up once). */
    val setUpSerials: Set<String> = emptySet(),
    /** Showing Plaud's login page for this recorder. */
    val loginFor: FoundRecorder? = null,
    val connected: FoundRecorder? = null,
    val rows: List<DeviceRecordingRow>? = null,
    /** What runs right now, e.g. "Verbinde …"; null when idle. */
    val busy: String? = null,
    val progress: Float? = null,
    val error: String? = null,
    val info: String? = null,
    /** The connection to this recorder was lost: offer "Erneut verbinden". */
    val lost: FoundRecorder? = null,
    /** Session IDs the user ticked for "Auswahl laden". */
    val selected: Set<Long> = emptySet(),
    /** "Laden und abspielen" finished: the screen opens this recording (folder name) and calls `openHandled`. */
    val openRecording: String? = null,
    /** What the connected recorder reports about itself ([PlaudStatus.lines]). */
    val status: List<String> = emptyList(),
    /** Packets the recorder sent on its own, newest first ([DeviceReportLog]). */
    val reports: List<String> = emptyList(),
    /** The list is being read again (manually or every [PlaudStatus.REFRESH_SECONDS] s). */
    val refreshing: Boolean = false,
    /** The recorder reported a started recording (message 20) and no end yet (message 23). */
    val recorderRecording: Boolean = false,
    /** The running recording is paused (21, until 22 or 23). */
    val recorderPaused: Boolean = false,
    /** `session_id` of the running recording, for pause and resume. */
    val recordingSessionId: Long? = null,
    /** Elapsed time of the running recording, from messages 20–23; null when none runs or it is unknown. */
    val recordingClock: RecordingClock? = null,
    /** Battery of the connected recorder (command 9), null until known. */
    val battery: RecorderBattery? = null,
    /** Recording mode of the connected recorder (setting 0x20), null until known. */
    val recordingMode: RecordingMode? = null,
    /** A control command (start, pause, stop, mode) is on its way. */
    val controlling: Boolean = false,
    /** "Automatisch übertragen" is on for this recorder (E-025); null when off. */
    val autoSync: AutoSyncRecorder? = null,
    /** What automatic transfer does right now, for the Plaud screen and the notification. */
    val autoStatus: String? = null,
    /** An automatic attempt is scheduled ([PlaudController] waits, the transfer service keeps the process). */
    val autoRetryPending: Boolean = false,
) {
    /** Connected to the recorder of automatic transfer: stay connected when the screen is left. */
    val autoConnected: Boolean get() = autoSync != null && connected?.advertisement?.serial == autoSync.serial

    /** [PlaudTransferService] keeps running: a download, or automatic transfer that is connected or about to retry. */
    val keepsService: Boolean get() = busy != null || autoConnected || (autoSync != null && autoRetryPending)
}

/** The Plaud screen's view model; the work lives in the process-wide [PlaudController]. */
class PlaudViewModel(application: Application) : AndroidViewModel(application) {
    private val controller = PlaudController.get(application)
    val state: StateFlow<PlaudState> = controller.state
    val bluetoothEnabled: Boolean get() = controller.bluetoothEnabled

    fun startScan() = controller.startScan()
    fun stopScan() = controller.stopScan()
    fun select(recorder: FoundRecorder) = controller.select(recorder)
    fun cancelLogin() = controller.cancelLogin()
    fun onToken(token: String) = controller.onToken(token)
    fun downloadAll() = controller.downloadAll(getApplication())
    fun downloadSelected() = controller.downloadSelected(getApplication())
    fun downloadAndPlay(row: DeviceRecordingRow) = controller.downloadAndPlay(getApplication(), row)
    fun toggle(sessionId: Long) = controller.toggle(sessionId)
    fun openHandled() = controller.openHandled()
    fun screenShown() = controller.screenShown()
    fun screenLeft() = controller.screenLeft()
    fun cancel() = controller.cancel()
    fun reconnect() = controller.reconnect()
    fun refresh() = controller.refreshList(manual = true)
    fun reportsText() = controller.reportsText()
    fun disconnect() = controller.disconnect()
    fun forgetAccount() = controller.forgetAccount()
    fun autoSyncRequest() = controller.autoSyncRequest()
    fun autoSyncAssociated(address: String?) = controller.autoSyncAssociated(address)
    fun autoSyncFailed(message: String) = controller.autoSyncFailed(message)
    fun disableAutoSync() = controller.disableAutoSync()
    fun undecryptedOriginals() = controller.undecryptedOriginals()
    fun dismiss() = controller.dismiss()
    fun startRecording() = controller.startRecording()
    fun pauseRecording() = controller.pauseRecording()
    fun resumeRecording() = controller.resumeRecording()
    fun stopRecording() = controller.stopRecording()
    fun setRecordingMode(mode: RecordingMode) = controller.setRecordingMode(mode)
}

/**
 * Find recorders, set up once with the Plaud login (E-016), connect, list and download into the recording folder,
 * decrypt, then hand each recording to the transcription. Read-only towards the recorder (hard rule 2): nothing
 * is ever deleted there. Owned by the process, not by a screen: a download keeps running when the user leaves
 * the app, with [PlaudTransferService] keeping the process alive.
 */
class PlaudController private constructor(private val app: Application) {
    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scanner = BleScanner(app)
    private val secrets = PlaudSecrets(app)
    private val store = RecordingStore(app)
    private val files = PlaudRecordingFiles(store)
    private val autoSettings = PlaudAutoSyncSettings(app)
    private val autoPolicy = AutoSyncPolicy()
    private var autoRetry: Job? = null
    private val _state = MutableStateFlow(
        PlaudState(setUpSerials = secrets.account()?.signatures?.keys ?: emptySet(), autoSync = autoSettings.recorder),
    )
    val state: StateFlow<PlaudState> = _state.asStateFlow()

    private fun getApplication(): Application = app

    companion object {
        @Volatile private var instance: PlaudController? = null

        fun get(context: android.content.Context): PlaudController = instance ?: synchronized(this) {
            instance ?: PlaudController(context.applicationContext as Application).also { instance = it }
        }

        /** The running instance, if any (for the service). */
        fun current(): PlaudController? = instance
    }
    private var scanJob: Job? = null
    private var work: Job? = null
    private var refreshLoop: Job? = null
    private var refreshJob: Job? = null
    private val reportLog = DeviceReportLog()
    private val reportTime = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
    private var session: Pair<AndroidPlaudLink, PlaudClient>? = null
    /** The Plaud screen is in the composition (it may still be in the background). */
    private var screenOpen = false
    /** Recordings downloaded while the app was in the background, not yet handed to the transcription. */
    private var waitingForTranscription = 0

    val bluetoothEnabled: Boolean get() = scanner.isEnabled

    fun startScan() {
        if (scanJob?.isActive == true || _state.value.busy != null) return
        _state.update { it.copy(scanning = true, error = null) }
        scanJob = viewModelScope.launch {
            withTimeoutOrNull(scanMillis) {
                scanner.scan()
                    .catch { e -> _state.update { it.copy(error = UserErrors.describe(e)) } }
                    .collect { o ->
                        val data = o.manufacturerData[PlaudAdvertisement.COMPANY_ID] ?: return@collect
                        val ad = PlaudAdvertisement.parse(PlaudAdvertisement.withCompanyId(PlaudAdvertisement.COMPANY_ID, data)) ?: return@collect
                        val found = FoundRecorder(o.deviceId, o.name, ad, o.rssi)
                        _state.update { s -> s.copy(recorders = (s.recorders.filter { it.address != o.deviceId } + found).sortedByDescending { it.rssi }) }
                    }
            }
            _state.update { it.copy(scanning = false) }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _state.update { it.copy(scanning = false) }
    }

    /** Tap on a recorder: set up first if needed, then connect and list. */
    fun select(recorder: FoundRecorder) {
        if (_state.value.busy != null) return
        stopScan()
        if (!recorder.advertisement.isSupported) {
            _state.update {
                it.copy(error = "Protokoll ${recorder.advertisement.protocolVersion} wird noch nicht unterstützt (20 bis 29 gehen). " +
                    "Bitte den Diagnosebericht schicken.")
            }
            return
        }
        if (secrets.account()?.identity(recorder.advertisement.serial) == null || !secrets.hasPrivateKey) {
            _state.update { it.copy(loginFor = recorder, error = null, info = null) }
        } else {
            connect(recorder)
        }
    }

    fun cancelLogin() = _state.update { it.copy(loginFor = null) }

    /** After a lost connection: connect to the same recorder again; the next download continues where it stopped. */
    fun reconnect() {
        val recorder = _state.value.lost ?: return
        _state.update { it.copy(lost = null, error = null) }
        select(recorder)
    }

    /** The login web view found the user token. */
    fun onToken(token: String) {
        val recorder = _state.value.loginFor ?: return
        _state.update { it.copy(loginFor = null, busy = "Hole Schlüssel von Plaud …") }
        work = viewModelScope.launch {
            val result = runCatching {
                PlaudKeySetupRunner.run(secrets, token, recorder.advertisement.serial, undecryptedOriginals = withContext(Dispatchers.IO) { undecryptedOriginals() })
            }
            result.onSuccess { outcome ->
                _state.update {
                    it.copy(busy = null, setUpSerials = outcome.account.signatures.keys, info = "Eingerichtet. Ab jetzt ohne Internet.\n\n${outcome.eccNote}")
                }
                connect(recorder)
            }.onFailure { e ->
                _state.update { it.copy(busy = null, error = UserErrors.describe(e).let { m -> if (e is de.offscribe.core.plaud.PlaudSetupException) m else "Einrichtung fehlgeschlagen: $m" }) }
            }
        }
    }

    /** [auto]: started by automatic transfer (E-025); a failure schedules the next attempt instead of showing an error. */
    fun connect(recorder: FoundRecorder, auto: Boolean = false) {
        if (auto) autoRetry?.cancel()
        _state.update {
            it.copy(
                busy = "Verbinde mit ${recorder.name ?: "Plaud"} …", error = null, progress = null, lost = null,
                selected = if (it.connected?.advertisement?.serial == recorder.advertisement.serial) it.selected else emptySet(),
            )
        }
        work = viewModelScope.launch {
            try {
                disconnectNow()
                val identity = checkNotNull(secrets.account()?.identity(recorder.advertisement.serial)) { "Nicht eingerichtet" }
                val rsa = withContext(Dispatchers.IO) { checkNotNull(secrets.decryptor()) { "Schlüssel fehlt" } }
                // ECC session (protocol 22, E-035): the account key from the setup; null leads to a clear message.
                val ecc = withContext(Dispatchers.IO) { eccKey() }
                val link = AndroidPlaudLink.connect(getApplication(), recorder.address)
                val client = PlaudClient(link, identity, rsa, recorder.advertisement.protocolVersion, ecc = ecc)
                client.onReport = ::onReport
                session = link to client
                _state.update { it.copy(busy = "Entsperre …") }
                val info = client.unlock()
                _state.update {
                    it.copy(
                        status = PlaudStatus.lines(info), recorderRecording = false, recorderPaused = false,
                        recordingSessionId = null, recordingClock = null, battery = null, recordingMode = null,
                    )
                }
                val listing = client.listRecordings()
                val rows = rows(recorder, listing)
                _state.update { it.copy(connected = recorder, rows = rows, busy = null) }
                // Not awaited: an automatic download comes first; the core runs one exchange at a time.
                viewModelScope.launch { readRecorderState(client) }
                startRefreshLoop()
                if (_state.value.autoConnected) {
                    autoPolicy.succeeded()
                    _state.update { it.copy(autoRetryPending = false, autoStatus = AUTO_CONNECTED) }
                    loadNewAutomatically(rows)
                }
            } catch (e: PlaudHandshakeRejected) {
                disconnectNow()
                if (auto) {
                    _state.update { it.copy(busy = null) }
                    autoFailed(UserMessages.handshake(e.status), recorderRecording = e.status == 2)
                } else {
                    _state.update { it.copy(busy = null, error = UserMessages.handshake(e.status)) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                disconnectNow()
                _state.update { it.copy(busy = null, connected = null, rows = null) }
                throw e
            } catch (e: Exception) {
                disconnectNow()
                if (auto) {
                    _state.update { it.copy(busy = null, connected = null, rows = null) }
                    autoFailed(UserErrors.describe(e), recorderRecording = false)
                } else {
                    _state.update { it.copy(busy = null, connected = null, rows = null, lost = recorder, error = "Verbindung fehlgeschlagen: ${UserErrors.describe(e)}") }
                }
            }
        }
    }

    fun screenShown() {
        screenOpen = true
        if (_state.value.connected != null) startRefreshLoop()
        reloadRowsFromPhone()
        // Opening the screen is the user's go: forget earlier failures or a "Trennen", connect without a tap.
        autoPolicy.resume()
        tryAutoConnect()
    }

    /** Called from the Bluetooth thread or a worker: [DeviceReportLog] is not thread-safe on its own. */
    private fun onReport(report: DeviceReport) {
        val time = java.time.LocalTime.now().format(reportTime)
        val entries = synchronized(reportLog) {
            reportLog.add(report, time)
            reportLog.entries
        }
        _state.update {
            it.copy(
                reports = entries,
                recorderRecording = when {
                    // Pause and resume also say that a recording runs (Offscribe may have connected during it).
                    report.recordingStarted || report.recordingPaused || report.recordingResumed -> true
                    report.recordingStopped -> false
                    else -> it.recorderRecording
                },
                recorderPaused = when {
                    report.recordingPaused -> true
                    report.recordingResumed || report.recordingStarted || report.recordingStopped -> false
                    else -> it.recorderPaused
                },
                recordingSessionId = when {
                    report.recordingStopped -> null
                    else -> report.recordingSessionId ?: it.recordingSessionId
                },
                recordingClock = RecordingClock.next(it.recordingClock, report, System.currentTimeMillis()),
                battery = report.battery ?: it.battery,
            )
        }
        // A recording just ended on the recorder: show it in the list right away (refreshList skips while busy).
        if (report.recordingStopped) viewModelScope.launch { refreshList(manual = false) }
    }

    fun reportsText(): String = synchronized(reportLog) { reportLog.text() }

    /** Battery and recording mode after connecting; a recorder that does not answer keeps them unknown. */
    private suspend fun readRecorderState(client: PlaudClient) {
        readBattery(client)
        try {
            val mode = client.recordingMode()
            if (session?.second === client) _state.update { it.copy(recordingMode = mode) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
        } catch (e: Exception) {
            // Connection gone or no answer: unknown stays unknown, the refresh loop notices a lost connection.
        }
    }

    /** The answer reaches onReport, which shows it; no answer keeps the last value. */
    private suspend fun readBattery(client: PlaudClient) {
        try {
            client.battery()
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
        } catch (e: Exception) {
            // As above.
        }
    }

    // Recording control and mode (E-024, E-030). The recorder's answer reaches onReport, which updates the state.

    fun startRecording() = control("Aufnahme starten") { it.startRecording() }

    fun pauseRecording() {
        val id = _state.value.recordingSessionId ?: return
        control("Pausieren") { it.pauseRecording(id) }
    }

    fun resumeRecording() {
        val id = _state.value.recordingSessionId ?: return
        control("Fortsetzen") { it.resumeRecording(id) }
    }

    fun stopRecording() = control("Aufnahme beenden") { it.stopRecording() }

    fun setRecordingMode(mode: RecordingMode) = control("Aufnahmemodus") { client ->
        client.setRecordingMode(mode)
        if (session?.second === client) _state.update { it.copy(recordingMode = mode) }
    }

    /** One control command at a time, only while connected and nothing else runs. */
    private fun control(what: String, block: suspend (PlaudClient) -> Unit) {
        val client = session?.second ?: return
        val s = _state.value
        if (s.controlling || s.busy != null || s.connected == null) return
        _state.update { it.copy(controlling = true, error = null) }
        viewModelScope.launch {
            try {
                block(client)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                if (session?.second === client) _state.update { it.copy(error = "$what: Der Rekorder hat nicht geantwortet.") }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // An old connection's failure does not belong to a new one.
                if (session?.second === client) _state.update { it.copy(error = "$what fehlgeschlagen: ${UserErrors.describe(e)}") }
            } finally {
                _state.update { it.copy(controlling = false) }
            }
        }
    }

    /**
     * While connected: listen for what the recorder sends on its own (so the log shows when it arrives), and while
     * the screen is open, read the list again every [PlaudStatus.REFRESH_SECONDS] s so new recordings show up.
     */
    private fun startRefreshLoop() {
        if (refreshLoop?.isActive == true) return
        refreshLoop = viewModelScope.launch {
            var sinceRefresh = 0L
            var sinceAutoRefresh = 0L
            while (true) {
                val recorder = _state.value.connected ?: break
                val client = session?.second ?: break
                val started = System.currentTimeMillis()
                val s = _state.value
                if (s.busy == null && !s.refreshing && work?.isActive != true) {
                    try {
                        client.pollReports(1.seconds)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lostWhileRefreshing(recorder, if (e is PlaudLinkClosedException) UserMessages.RECORDER_DISCONNECTED else UserErrors.describe(e))
                        break
                    }
                } else {
                    delay(1000)
                }
                val elapsed = System.currentTimeMillis() - started
                sinceRefresh += elapsed
                sinceAutoRefresh += elapsed
                if (sinceRefresh >= PlaudStatus.REFRESH_SECONDS * 1000L) {
                    sinceRefresh = 0
                    if (screenOpen && appInForeground()) {
                        sinceAutoRefresh = 0
                        refreshList(manual = false)
                    }
                }
                // Automatic transfer in the background: the recorder's "recording ended" (23) triggers a refresh;
                // this slower one also catches a missed message.
                if (sinceAutoRefresh >= AutoSyncPolicy.IDLE_REFRESH_SECONDS * 1000L) {
                    sinceAutoRefresh = 0
                    if (_state.value.autoConnected) refreshList(manual = false)
                }
            }
        }
    }

    /**
     * Reads the recorder's list again without reconnecting (only command 26). [manual]: the user tapped
     * "Liste aktualisieren"; the automatic refresh stays quiet unless the connection breaks. Downloads wait for it
     * ([download] checks `refreshing`).
     */
    fun refreshList(manual: Boolean) {
        val recorder = _state.value.connected ?: return
        val (_, client) = session ?: return
        if (_state.value.busy != null || _state.value.refreshing || work?.isActive == true) return
        _state.update { it.copy(refreshing = true, error = if (manual) null else it.error) }
        refreshJob = viewModelScope.launch {
            try {
                val listing = client.listRecordings()
                val newRows = rows(recorder, listing)
                val ids = newRows.map { it.recording.sessionId }.toSet()
                _state.update { it.copy(refreshing = false, rows = newRows, selected = it.selected intersect ids) }
                loadNewAutomatically(newRows)
                // The battery with each refresh (read-only, E-030), after the list: it must not hold anything up.
                viewModelScope.launch { readBattery(client) }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                // The connection stays (a late answer is skipped); only a manual refresh says so.
                _state.update {
                    it.copy(refreshing = false, error = if (manual) "Der Rekorder hat auf die Liste nicht geantwortet. Nimmt er gerade auf?" else it.error)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update { it.copy(refreshing = false) }
                throw e
            } catch (e: Exception) {
                lostWhileRefreshing(recorder, if (e is PlaudLinkClosedException) UserMessages.RECORDER_DISCONNECTED else "Liste nicht aktualisiert: ${UserErrors.describe(e)}")
            }
        }
    }

    /** The session may still carry a late answer: start fresh with "Erneut verbinden". */
    private suspend fun lostWhileRefreshing(recorder: FoundRecorder, message: String) {
        val auto = _state.value.autoConnected
        disconnectNow()
        if (auto) {
            // Usually out of range: Android reports the recorder again when it is back; until then retry now and then.
            _state.update { it.copy(refreshing = false, connected = null, rows = null) }
            autoFailed(message, recorderRecording = false)
        } else {
            _state.update { it.copy(refreshing = false, connected = null, rows = null, lost = recorder, error = message) }
        }
    }

    /**
     * The user left the Plaud screen or closed the app. Without a running job, close the Bluetooth connection
     * (otherwise the recorder stays tied to the phone) and start fresh next time.
     */
    fun screenLeft() {
        screenOpen = false
        _state.update { it.copy(openRecording = null) }
        if (_state.value.refreshing) refreshJob?.cancel()
        // Automatic transfer stays connected, so the recorder's "recording ended" reaches the app (E-025).
        if (_state.value.busy == null && !_state.value.autoConnected) closeIdleSession(clearMessages = true, offerReconnect = true)
    }

    /**
     * [offerReconnect]: the user left the screen (another tab or the player); back on it, "Erneut verbinden" connects
     * to the same recorder without a new search.
     */
    private fun closeIdleSession(clearMessages: Boolean, offerReconnect: Boolean = false) {
        stopScan()
        viewModelScope.launch {
            disconnectNow()
            _state.update {
                it.copy(
                    connected = null, rows = null, loginFor = null, recorders = emptyList(), progress = null, selected = emptySet(),
                    error = if (clearMessages) null else it.error, info = if (clearMessages) null else it.info,
                    lost = if (offerReconnect) it.connected ?: it.lost else it.lost,
                )
            }
        }
    }

    /** Ticks or unticks a recording for "Auswahl laden". */
    fun toggle(sessionId: Long) = _state.update {
        it.copy(selected = if (sessionId in it.selected) it.selected - sessionId else it.selected + sessionId)
    }

    fun openHandled() {
        _state.update { it.copy(openRecording = null) }
    }

    /** Downloads every recording the phone does not have completely. See [download]. */
    fun downloadAll(context: android.content.Context) = download(context, only = null, play = null)

    /** Downloads only the ticked recordings. See [download]. */
    fun downloadSelected(context: android.content.Context) {
        val selected = _state.value.selected
        if (selected.isNotEmpty()) download(context, only = selected, play = null)
    }

    /**
     * "Laden und abspielen": a recording already on the phone opens right away; otherwise just this one is downloaded
     * and decrypted, then opens in the player. No source describes a command that plays a file on the recorder (unbestätigt).
     */
    fun downloadAndPlay(context: android.content.Context, row: DeviceRecordingRow) {
        val ready = row.playableId
        if (ready != null) {
            _state.update { it.copy(openRecording = ready) }
            return
        }
        download(context, only = setOf(row.recording.sessionId), play = row.recording.sessionId)
    }

    /**
     * Downloads the recordings the phone does not have completely ([only] limits them to these session IDs),
     * decrypts them and starts transcribing. With [play], opens that recording when it is ready.
     * Call while the app is visible: Android only lets the foreground service start then.
     */
    private fun download(context: android.content.Context, only: Set<Long>?, play: Long?, auto: Boolean = false) {
        val recorder = _state.value.connected ?: return
        val (_, client) = session ?: return
        if (_state.value.busy != null || _state.value.refreshing) return
        val serial = recorder.advertisement.serial
        _state.update { it.copy(busy = "Lade …", error = null, info = null, progress = 0f) }
        waitingForTranscription = 0
        val background = runCatching { PlaudTransferService.start(context) }
        background.onFailure { e ->
            android.util.Log.w("Offscribe", "Plaud transfer service not started", e)
            _state.update { it.copy(info = "Laden im Hintergrund nicht möglich. Bitte die App offen lassen, bis alles geladen ist.") }
        }
        work = viewModelScope.launch {
            try {
                val rsa = withContext(Dispatchers.IO) { checkNotNull(secrets.decryptor()) }
                convertLeftovers(serial)
                val sync = PlaudSync(client, serial, files)
                val listing = client.listRecordings()
                val (pending, pendingBytes) = withContext(Dispatchers.IO) {
                    val pending = sync.pending(listing, only, store.deletedPlaud())
                    pending to pending.sumOf { r -> maxOf(0L, r.sizeBytes - files.partialLength(serial, r)) }
                }
                val space = StorageCheck.beforeDownload(UserErrors.freeBytes(getApplication()), pendingBytes, pending.sumOf { it.sizeBytes })
                if (space is StorageVerdict.Blocked) {
                    _state.update { it.copy(busy = null, progress = null, error = space.message) }
                    return@launch
                }
                var done = 0
                // File writes per Bluetooth packet: off the main thread.
                val outcomes = withContext(Dispatchers.IO) {
                    sync.download(pending) { r, received, total ->
                        val index = pending.indexOf(r) + 1
                        _state.update {
                            it.copy(busy = "Lade Aufnahme $index von ${pending.size} …", progress = if (total > 0) received.toFloat() / total else null)
                        }
                    }
                }
                files.closeOutput()
                var failure: String? = null
                for (outcome in outcomes) when (outcome) {
                    is PlaudSync.Outcome.Downloaded -> {
                        done++
                        val dir = files.folder(serial, outcome.recording.sessionId) ?: continue
                        convertAndTranscribe(dir, rsa)
                    }
                    is PlaudSync.Outcome.Failed -> failure = UserErrors.describe(outcome.error)
                }
                var info = when {
                    auto -> if (done == 0) _state.value.info else "Automatisch geladen: ${recordingsText(done)}."
                    play != null && failure == null -> _state.value.info
                    pending.isEmpty() && only == null -> "Alle Aufnahmen sind schon auf dem Handy."
                    pending.isEmpty() -> "Die Auswahl ist schon auf dem Handy."
                    else -> "$done von ${pending.size} Aufnahmen geladen."
                }
                if (waitingForTranscription > 0) info = listOfNotNull(info, "Transkribieren bitte in der Aufnahmeliste starten (lief im Hintergrund).").joinToString(" ")
                if (failure != null && auto) {
                    // Automatic: the partial file stays, the next attempt continues there.
                    disconnectNow()
                    _state.update { it.copy(busy = null, progress = null, connected = null, rows = null, info = info) }
                    autoFailed(failure, recorderRecording = false)
                } else if (failure != null) {
                    // The session may still carry packets of the aborted transfer: reconnect for the next run.
                    disconnectNow()
                    _state.update {
                        it.copy(
                            busy = null, progress = null, connected = null, rows = null, info = info, lost = recorder,
                            error = UserMessages.withResumeHint(failure),
                        )
                    }
                } else {
                    val refreshed = runCatching { client.listRecordings() }.getOrNull() ?: listing
                    val newRows = rows(recorder, refreshed)
                    val finished = newRows.filter { it.complete }.map { it.recording.sessionId }.toSet()
                    // Open only while the screen is shown: after a background download the user is elsewhere.
                    val open = play?.let { id -> newRows.firstOrNull { it.recording.sessionId == id }?.playableId }?.takeIf { screenOpen }
                    if (play != null && open == null && screenOpen) {
                        info = listOfNotNull(info, "Die Aufnahme ist geladen, aber noch nicht abspielbar.").joinToString(" ")
                    }
                    _state.update {
                        it.copy(busy = null, progress = null, rows = newRows, info = info, selected = it.selected - finished, openRecording = open)
                    }
                    if (auto) _state.update { it.copy(autoStatus = AUTO_CONNECTED) }
                    // Finished while nobody looks at the screen: do not keep the recorder tied to the phone, unless
                    // automatic transfer waits for the next recording on it.
                    if (!screenOpen && !_state.value.autoConnected) closeIdleSession(clearMessages = false)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                files.closeOutput()
                disconnectNow()
                _state.update {
                    it.copy(busy = null, progress = null, connected = null, rows = null, info = "Abgebrochen. Beim nächsten Mal geht es an derselben Stelle weiter.")
                }
                throw e
            } catch (e: Exception) {
                files.closeOutput()
                disconnectNow()
                if (auto) {
                    _state.update { it.copy(busy = null, progress = null, connected = null, rows = null) }
                    autoFailed(UserErrors.describe(e), recorderRecording = false)
                } else {
                    _state.update {
                        it.copy(busy = null, progress = null, connected = null, rows = null, lost = recorder, error = UserMessages.withResumeHint(UserErrors.describe(e)))
                    }
                }
            }
        }
    }

    fun cancel() {
        if (_state.value.autoSync != null) pauseAutoByUser()
        work?.cancel()
        refreshJob?.cancel()
    }

    /** "Abbrechen" or "Trennen" wins over automatic transfer until the Plaud screen is opened again. */
    private fun pauseAutoByUser() {
        autoPolicy.userDisconnected()
        autoRetry?.cancel()
        _state.update { it.copy(autoRetryPending = false, autoStatus = AUTO_PAUSED_BY_USER) }
    }

    fun disconnect() {
        if (_state.value.autoSync != null) pauseAutoByUser()
        work?.cancel()
        refreshJob?.cancel()
        viewModelScope.launch {
            disconnectNow()
            _state.update { it.copy(connected = null, rows = null, busy = null, progress = null) }
        }
    }

    /** Forget account, key and signatures (setup again with the Plaud login). Recordings stay. */
    fun forgetAccount() {
        disableAutoSync()
        disconnect()
        secrets.clear()
        synchronized(reportLog) { reportLog.clear() }
        _state.update { it.copy(setUpSerials = emptySet(), reports = emptyList(), info = "Plaud-Zugang gelöscht.") }
    }

    /** Downloaded originals without `audio.ogg`: they need the current key (forgetting it loses them). */
    fun undecryptedOriginals(): Int = store.allPlaudInfos().count { (dir, _) ->
        File(dir, RecordingFiles.PLAUD_ORIGINAL).isFile && !File(dir, RecordingFiles.PLAUD_AUDIO).isFile
    }

    fun dismiss() = _state.update { it.copy(error = null, info = null, lost = null) }

    private suspend fun disconnectNow() {
        refreshLoop?.cancel()
        refreshLoop = null
        val current = session ?: return
        session = null
        runCatching { current.second.close() }
        runCatching { current.first.close() }
    }

    private suspend fun rows(recorder: FoundRecorder, listing: List<DeviceRecording>): List<DeviceRecordingRow> = withContext(Dispatchers.IO) {
        val serial = recorder.advertisement.serial
        val deleted = store.deletedPlaud()
        listing.sortedByDescending { it.sessionId }.map { r ->
            val complete = files.isDownloaded(serial, r)
            val playable = if (complete) files.folder(serial, r.sessionId)?.takeIf { File(it, RecordingFiles.PLAUD_AUDIO).isFile }?.name else null
            DeviceRecordingRow(r, if (complete) r.sizeBytes else files.partialLength(serial, r), complete, playable, !complete && deleted.contains(serial, r.sessionId))
        }
    }

    /**
     * The phone side of the rows again, without asking the recorder: a recording deleted in the list meanwhile shows as
     * loadable right away instead of "auf dem Handy" until the next refresh.
     */
    private fun reloadRowsFromPhone() {
        val recorder = _state.value.connected ?: return
        val current = _state.value.rows ?: return
        viewModelScope.launch {
            val fresh = rows(recorder, current.map { it.recording })
            _state.update { s -> if (s.connected == recorder && s.rows == current) s.copy(rows = fresh) else s }
        }
    }

    /** The account's ECC key from the setup (E-035), or null. Call off the main thread. */
    private fun eccKey(): de.offscribe.core.crypto.EccP256? =
        secrets.eccKeyJson()?.let(PlaudEcc::accountKeyPem)?.let { runCatching { JcaEccP256.fromPem(it) }.getOrNull() }

    /** Recordings downloaded earlier whose decryption did not finish (app closed, error). */
    private suspend fun convertLeftovers(serial: String) {
        val rsa = withContext(Dispatchers.IO) { secrets.decryptor() } ?: return
        val dirs = withContext(Dispatchers.IO) {
            store.allPlaudInfos().filter { (dir, info) ->
                info.plaudSerial == serial && File(dir, RecordingFiles.PLAUD_ORIGINAL).isFile && !File(dir, RecordingFiles.PLAUD_AUDIO).isFile
            }.map { it.first }
        }
        dirs.forEach { convertAndTranscribe(it, rsa) }
    }

    private suspend fun convertAndTranscribe(dir: File, rsa: de.offscribe.core.crypto.RsaPkcs1Decryptor) {
        _state.update { it.copy(busy = "Entschlüssele …", progress = null) }
        // Version 2 files (firmware V1.1.6) need the account's ECC key (E-035).
        val converted = withContext(Dispatchers.IO) { runCatching { PlaudRecordingFiles.convert(dir, rsa, eccKey()) } }
        converted.onFailure { e ->
            _state.update { it.copy(error = conversionFailed(dir, e)) }
            return
        }
        if (Recordings.model == null) {
            Recordings.model = withContext(TranscriptionJob.worker) { AsrModels.ready(getApplication()) }
                ?.takeIf { it.spec == AsrModels.selected(getApplication()) }
        }
        // One transcription at a time; the others wait in the list for "Transkribieren".
        if (Recordings.transcribeAfterRecording && !TranscriptionJob.isRunning) {
            // From the background Android refuses to start TranscriptionService (only the visible app may), and
            // the transfer service stops right after: a long transcription would be killed. Leave it for the list.
            // Automatic transfer holds a companion association, which lets the app start foreground services from the
            // background (E-025): then transcribe right away.
            val companion = _state.value.autoSync?.let { PlaudCompanion.isAssociated(getApplication(), it.address) } == true
            if (!appInForeground() && !companion) {
                waitingForTranscription++
                return
            }
            val started = withContext(Dispatchers.IO) { runCatching { Recordings.transcribe(getApplication(), dir.name) }.getOrDefault(false) }
            if (!started && !appInForeground()) waitingForTranscription++
        }
    }

    private fun appInForeground(): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun conversionFailed(dir: File, e: Throwable): String =
        if (e is de.offscribe.core.audio.InvalidAudioException) UserErrors.describe(e)
        else "Aufnahme ${dir.name} ließ sich nicht entschlüsseln: ${UserMessages.sentence(UserErrors.describe(e))} Das Original bleibt erhalten."

    // --- Automatic transfer (E-025) ---

    /**
     * The system reports the recorder in range ([PlaudPresenceService]). Connects to the recorder of automatic transfer
     * unless something else runs.
     */
    fun recorderNearby() {
        viewModelScope.launch {
            autoPolicy.recorderAppeared()
            tryAutoConnect()
        }
    }

    /** The app came to the front: forget earlier failures and connect if the recorder is near. */
    fun appShown() {
        autoPolicy.recorderAppeared()
        tryAutoConnect()
    }

    private fun tryAutoConnect() {
        val auto = _state.value.autoSync ?: return
        val s = _state.value
        if (s.connected != null || s.busy != null || s.loginFor != null || work?.isActive == true) return
        if (!scanner.isEnabled || !hasConnectPermission()) return
        if (secrets.account()?.identity(auto.serial) == null || !secrets.hasPrivateKey) return
        when (val decision = autoPolicy.decide(System.currentTimeMillis())) {
            AutoSyncPolicy.Decision.Connect -> {
                stopScan()
                val recorder = FoundRecorder(auto.address, auto.name, PlaudAdvertisement(0, auto.serial, auto.protocolVersion), rssi = 0)
                connect(recorder, auto = true)
                _state.update { it.copy(autoStatus = "Verbinde automatisch …") }
                // Allowed from the background through the companion association; keeps the process while connected.
                runCatching { PlaudTransferService.start(getApplication()) }
                    .onFailure { e -> android.util.Log.w("Offscribe", "Plaud transfer service not started", e) }
            }
            is AutoSyncPolicy.Decision.Later -> scheduleAutoRetry(decision.atMillis)
            AutoSyncPolicy.Decision.Paused -> Unit
        }
    }

    private fun autoFailed(message: String, recorderRecording: Boolean) {
        when (val decision = autoPolicy.failed(System.currentTimeMillis(), recorderRecording)) {
            is AutoSyncPolicy.Decision.Later -> {
                _state.update { it.copy(autoStatus = "${UserMessages.sentence(message)} Nächster Versuch um ${clock(decision.atMillis)}.") }
                scheduleAutoRetry(decision.atMillis)
            }
            AutoSyncPolicy.Decision.Paused -> _state.update {
                it.copy(
                    autoRetryPending = false,
                    autoStatus = "${UserMessages.sentence(message)} Pausiert nach ${AutoSyncPolicy.MAX_FAILURES} Versuchen, " +
                        "bis der Rekorder wieder in die Nähe kommt oder du Offscribe öffnest.",
                )
            }
            AutoSyncPolicy.Decision.Connect -> tryAutoConnect()
        }
    }

    private fun scheduleAutoRetry(atMillis: Long) {
        autoRetry?.cancel()
        _state.update { it.copy(autoRetryPending = true) }
        autoRetry = viewModelScope.launch {
            delay(maxOf(0L, atMillis - System.currentTimeMillis()))
            _state.update { it.copy(autoRetryPending = false) }
            tryAutoConnect()
        }
    }

    /** Loads the recordings started since automatic transfer was switched on, if any are missing on the phone. */
    private fun loadNewAutomatically(rows: List<DeviceRecordingRow>) {
        val s = _state.value
        val auto = s.autoSync ?: return
        // The recorder reported a running recording (20 without 23): its listed size still grows. 23 refreshes again.
        if (!s.autoConnected || s.recorderRecording) return
        // Rows the user deleted here stay deleted (read with the rows, off the main thread).
        val skip = rows.filter { it.complete || it.deleted }.map { it.recording.sessionId }.toSet()
        val ids = AutoSyncPolicy.toLoad(rows.map { it.recording }, auto.newerThan) { it.sessionId in skip }
        if (ids.isEmpty()) return
        _state.update { it.copy(autoStatus = "Lädt ${recordingsText(ids.size)} automatisch …") }
        download(getApplication(), only = ids.toSet(), play = null, auto = true)
    }

    /** For the system dialog that makes the connected recorder a companion device; null when nothing is connected. */
    /** Switching on, before the system dialog: remembered here, because the connection is closed for the dialog. */
    private var pendingAuto: AutoSyncRecorder? = null

    /**
     * For the system dialog that makes the connected recorder a companion device; null when nothing is connected.
     * Closes the connection first: the dialog looks for the recorder's advertisement, which a connected recorder
     * probably does not send (unbestätigt). Afterwards [autoSyncAssociated] connects again.
     */
    fun autoSyncRequest(): android.companion.AssociationRequest? {
        val s = _state.value
        val recorder = s.connected ?: return null
        val rows = s.rows ?: return null
        pendingAuto = AutoSyncRecorder(
            serial = recorder.advertisement.serial, address = recorder.address, name = recorder.name,
            protocolVersion = recorder.advertisement.protocolVersion, newerThan = AutoSyncRecorder.newerThan(rows.map { it.recording }),
        )
        closeIdleSession(clearMessages = true, offerReconnect = true)
        return PlaudCompanion.request(recorder.advertisement.serial)
    }

    /**
     * The user confirmed the system dialog: switch automatic transfer on. [address] is the device the dialog
     * associated (null: the one from the manual connection).
     */
    fun autoSyncAssociated(address: String?) {
        val auto = pendingAuto?.let { if (address != null) it.copy(address = address) else it } ?: return
        pendingAuto = null
        val observing = runCatching { PlaudCompanion.startObserving(getApplication(), auto.address) }
        observing.onFailure { e ->
            _state.update { it.copy(error = "Automatisch übertragen ließ sich nicht einschalten: ${UserErrors.describe(e)}") }
            return
        }
        autoSettings.recorder = auto
        autoPolicy.resume()
        _state.update { it.copy(autoSync = auto, lost = null, autoStatus = null, info = "Automatisch übertragen ist an.") }
        tryAutoConnect()
    }

    fun autoSyncFailed(message: String) {
        pendingAuto = null
        _state.update { it.copy(error = "Automatisch übertragen ist aus: $message") }
    }

    fun disableAutoSync() {
        val auto = _state.value.autoSync ?: return
        autoRetry?.cancel()
        runCatching { PlaudCompanion.forget(getApplication(), auto.address) }
        autoSettings.recorder = null
        _state.update { it.copy(autoSync = null, autoStatus = null, autoRetryPending = false) }
        if (!screenOpen && _state.value.busy == null) closeIdleSession(clearMessages = false)
    }

    private fun hasConnectPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.BLUETOOTH_CONNECT) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun clock(millis: Long): String =
        java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

    private fun recordingsText(count: Int) = if (count == 1) "1 neue Aufnahme" else "$count neue Aufnahmen"

    private val scanMillis = 20_000L
}

private const val AUTO_CONNECTED = "Verbunden. Neue Aufnahmen werden automatisch geladen."
private const val AUTO_PAUSED_BY_USER = "Pausiert, bis du den Plaud-Bildschirm wieder öffnest."
