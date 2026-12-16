package de.offscribe.core.plaud

import de.offscribe.core.audio.OggValidator
import de.offscribe.core.audio.PlaudAudioDecryptor
import de.offscribe.core.audio.PlaudAudioHeader
import de.offscribe.core.testing.FakePlaudDevice
import de.offscribe.core.testing.InMemoryLink
import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import de.offscribe.core.testing.ToyRsa
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PlaudClientTest {
    private val signature = ByteArray(256) { (it * 3).toByte() }
    private val token = "user_1234"
    private val identity = PlaudIdentity("8810ABCDEF012345", token, signature, "-----BEGIN PUBLIC KEY-----\nTEST\n-----END PUBLIC KEY-----\n")
    private val contentKey = ByteArray(32) { (100 + it).toByte() }
    private val ogg = OggTestData.opusFile(frames = 120)
    private val plaudFile = PlaudAudioTestData.encrypt(ogg, contentKey, ToyRsa::wrap)
    private val recordings = mapOf(1_765_000_000L to plaudFile, 1_765_000_100L to ByteArray(600) { 1 }, 1_765_000_200L to ByteArray(513) { 2 })

    private fun TestScope.connect(
        options: FakePlaudDevice.Options = FakePlaudDevice.Options(),
        deviceSignature: ByteArray = signature,
        protocolVersion: Int = 20,
    ): Triple<PlaudClient, FakePlaudDevice, InMemoryLink> {
        val link = InMemoryLink()
        val device = FakePlaudDevice(link, ToyRsa::wrap, deviceSignature, token, recordings, options)
        backgroundScope.launch { device.run() }
        return Triple(PlaudClient(link, identity, ToyRsa.decryptor, protocolVersion), device, link)
    }

    @Test
    fun autoTransferIsWrittenAndConfirmed() = runTest {
        val (client, device, _) = connect()
        val reports = mutableListOf<DeviceReport>()
        client.onReport = { reports += it }
        client.unlock()
        assertEquals(true, client.setAutoTransfer(true))
        assertEquals(1L, device.settings[PlaudSetting.AUTO_TRANSFER])
        assertEquals(false, client.setAutoTransfer(false))
        assertEquals(0L, device.settings[PlaudSetting.AUTO_TRANSFER])
        // The battery report in between still reaches the listener, the answers do not.
        assertEquals(listOf(DeviceReport.BATTERY, DeviceReport.BATTERY, DeviceReport.BATTERY), reports.map { it.command })
        assertEquals(setOf(PlaudSetting.AUTO_TRANSFER), device.settings.keys)
    }

    @Test
    fun recordingIsStartedPausedResumedAndStopped() = runTest {
        val (client, device, _) = connect()
        val reports = mutableListOf<DeviceReport>()
        client.onReport = { reports += it }
        client.unlock()
        val id = client.startRecording()
        assertEquals(device.recordingSessionId, id)
        client.pauseRecording(id)
        assertTrue(device.recordingPaused)
        client.resumeRecording(id)
        assertEquals(false, device.recordingPaused)
        assertEquals(id, client.stopRecording())
        assertEquals(null, device.recordingSessionId)
        val flags = reports.filter { it.command != DeviceReport.BATTERY }.map {
            listOf(it.recordingStarted, it.recordingPaused, it.recordingResumed, it.recordingStopped).indexOf(true)
        }
        // Start is followed by "resume" (22), as the Plaud app does it.
        assertEquals(listOf(0, 2, 1, 2, 3), flags)
        assertEquals(309_760L, reports.last().recordingSizeBytes)
    }

    @Test
    fun recordingModeIsReadAndWritten() = runTest {
        val (client, device, _) = connect()
        client.unlock()
        assertEquals(RecordingMode.PERFORMANCE, client.recordingMode())
        client.setRecordingMode(RecordingMode.ADAPTIVE)
        assertEquals(2L, device.settings[PlaudSetting.RECORDING_MODE])
        assertEquals(RecordingMode.ADAPTIVE, client.recordingMode())
    }

    @Test
    fun batteryIsAskedFor() = runTest {
        val (client, _, _) = connect()
        client.unlock()
        assertEquals(RecorderBattery(98, charging = true), client.battery())
    }

    @Test
    fun unsolicitedPacketsAreReported() = runTest {
        val (client, _, _) = connect()
        val reports = mutableListOf<DeviceReport>()
        client.onReport = { reports += it }
        client.unlock()
        assertEquals(listOf(DeviceReport.BATTERY), reports.map { it.command })
        val list = client.listRecordings()
        client.download(list[1], { _, _ -> })
        assertEquals(listOf(DeviceReport.BATTERY, 141), reports.map { it.command })
    }

    @Test
    fun pollReportsSeesIdleReportsAndLeavesRequestsIntact() = runTest {
        val (client, device, _) = connect(FakePlaudDevice.Options(sendsUnsolicitedReports = false))
        val reports = mutableListOf<DeviceReport>()
        client.onReport = { reports += it }
        client.unlock()
        device.sendUnsolicited(byteArrayOf(1, 3, 0, 1, 2))
        client.pollReports(1.seconds)
        assertEquals(listOf("Meldung 3: 0102"), reports.map { it.describe() })
        // Nothing pending: returns after the window, the next request still works.
        client.pollReports(1.seconds)
        assertEquals(recordings.keys.toList(), client.listRecordings().map { it.sessionId })
    }

    @Test
    fun protocol22WorksLikeProtocol20() = runTest {
        // Firmware update of the Note Pro (2026-12-16): advertises and answers 22, same RSA session as 20.
        val (client, _, _) = connect(FakePlaudDevice.Options(protocolVersion = 22), protocolVersion = 22)
        assertEquals(22, client.unlock().protocolVersion)
        val list = client.listRecordings()
        assertEquals(recordings.keys.toList(), list.map { it.sessionId })
        val received = ArrayList<Byte>()
        client.download(list[0], { _, bytes -> received.addAll(bytes.toList()) }) { _, _ -> }
        assertContentEquals(plaudFile, received.toByteArray())
    }

    @Test
    fun dropDuringUnlockSaysHowFarItGot() = runTest {
        val (client, _, _) = connect(FakePlaudDevice.Options(dropsAfterSignature = true), protocolVersion = 22)
        val e = assertFailsWith<PlaudUnlockInterrupted> { client.unlock() }
        assertEquals(22, e.protocolVersion)
        assertEquals(listOf("Signatur gesendet (256 B, 3 Pakete, MTU 244)"), e.steps)
        val text = de.offscribe.core.errors.UserMessages.forCoreException(e)!!
        assertTrue("beim Entsperren" in text && "Signatur gesendet" in text, text)
    }

    @Test
    fun ecdhStartPacketIsReportedClearly() = runTest {
        val (client, _, _) = connect(FakePlaudDevice.Options(startsWithEcdh = true), protocolVersion = 30)
        assertFailsWith<PlaudEcdhSessionRequired> { client.unlock() }
    }

    @Test
    fun unlockListDownloadAndDecrypt() = runTest {
        val (client, _, link) = connect()
        val handshake = client.unlock()
        assertEquals(20, handshake.protocolVersion)

        val list = client.listRecordings()
        assertEquals(recordings.keys.toList(), list.map { it.sessionId })
        assertEquals(plaudFile.size.toLong(), list[0].sizeBytes)

        val received = ArrayList<Byte>()
        var lastProgress = 0L
        val tail = client.download(list[0], { offset, bytes ->
            assertEquals(received.size.toLong(), offset)
            received.addAll(bytes.toList())
        }) { done, _ -> lastProgress = done }
        assertEquals(0xffff, tail)
        assertEquals(plaudFile.size.toLong(), lastProgress)
        val downloaded = received.toByteArray()
        assertContentEquals(plaudFile, downloaded)

        val header = PlaudAudioHeader.parse(downloaded)
        val decryptor = PlaudAudioDecryptor(header, header.contentKey(ToyRsa.decryptor))
        val audio = decryptor.decrypt(downloaded.copyOfRange(PlaudAudioHeader.SIZE, downloaded.size))
        assertContentEquals(ogg, audio)
        val summary = OggValidator(header.channels).apply { feed(audio) }.finish()
        assertEquals(2.4, summary.durationSeconds, 0.001)

        client.close()
        assertTrue(link.closed)
    }

    @Test
    fun resumedDownloadContinuesFromOffset() = runTest {
        val (client, _, _) = connect()
        client.unlock()
        val recording = client.listRecordings()[0]
        val tail = ArrayList<Byte>()
        client.download(recording, { _, bytes -> tail.addAll(bytes.toList()) }, fromOffset = 700)
        assertContentEquals(plaudFile.copyOfRange(700, plaudFile.size), tail.toByteArray())
    }

    @Test
    fun sendsPublicKeyAndConfirmsSerialWhenAsked() = runTest {
        val (client, device, _) = connect(FakePlaudDevice.Options(asksForPublicKey = true, sendsSerialCheck = true))
        client.unlock()
        assertEquals(identity.publicKeyPem, device.receivedPublicKey)
        assertEquals(listOf(PlaudCommand.HANDSHAKE, PlaudCommand.HANDSHAKE), device.receivedCommands)
    }

    @Test
    fun wrongSignatureTimesOut() = runTest {
        val (client, _, _) = connect(deviceSignature = ByteArray(256))
        assertFailsWith<TimeoutCancellationException> { client.unlock() }
    }

    @Test
    fun rejectedHandshakeIsReported() = runTest {
        val (client, _, _) = connect(FakePlaudDevice.Options(handshakeStatus = 1))
        val error = assertFailsWith<PlaudHandshakeRejected> { client.unlock() }
        assertEquals(1, error.status)
    }

    @Test
    fun droppedPacketAbortsTheDownload() = runTest {
        val (client, _, _) = connect(FakePlaudDevice.Options(skipPacketAtOffset = 400))
        client.unlock()
        val recording = client.listRecordings()[0]
        assertFailsWith<PlaudProtocolException> { client.download(recording, { _, _ -> }) }
    }

    @Test
    fun tooSmallBluetoothPacketsAreRefusedEarly() = runTest {
        val client = PlaudClient(InMemoryLink(maxWriteLength = 20), identity, ToyRsa.decryptor, 20)
        assertFailsWith<PlaudProtocolException> { client.unlock() }
    }
}
