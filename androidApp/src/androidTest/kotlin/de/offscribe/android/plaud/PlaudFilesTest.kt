package de.offscribe.android.plaud

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.offscribe.android.recording.PlaudFileState
import de.offscribe.android.recording.RecordingStore
import de.offscribe.core.audio.InvalidAudioException
import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.crypto.ChaCha20
import de.offscribe.core.crypto.RsaPkcs1Decryptor
import de.offscribe.core.plaud.DeviceRecording
import de.offscribe.core.plaud.PlaudAccount
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Plaud downloads in the recording folder (E-016) on a real Android file system, and the Keystore-wrapped
 * account key. Uses a synthetic "PLAUD.AI" file around testdata/opus/tone-plaud.opus; RSA is replaced by a
 * stand-in, because the real key exchange is covered in the shared JVM tests.
 */
@RunWith(AndroidJUnit4::class)
class PlaudFilesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = RecordingStore(context)
    private val serial = "8810ABCDEF012345"
    private val contentKey = ByteArray(32) { (it * 7 + 1).toByte() }
    private val fakeRsa = RsaPkcs1Decryptor { wrapped -> wrapped.copyOfRange(0, 32) }

    private fun plaudFile(): ByteArray {
        val ogg = instrumentation.context.assets.open("tone-plaud.opus").use { it.readBytes() }
        val nonce = ByteArray(12) { (it + 3).toByte() }
        val header = ByteArray(512)
        "PLAUD.AI".encodeToByteArray().copyInto(header, 0)
        u16le(1).copyInto(header, 8); u16le(512).copyInto(header, 10)
        u16le(1).copyInto(header, 48); u16le(1).copyInto(header, 50); u16le(1).copyInto(header, 52)
        u32le(3).copyInto(header, 54)
        nonce.copyInto(header, 132)
        contentKey.copyInto(header, 256) // the stand-in "RSA" returns these bytes
        return header + ChaCha20(contentKey, nonce, 0).process(ogg)
    }

    @After
    fun cleanUp() {
        store.allPlaudInfos().forEach { (dir, info) -> if (info.plaudSerial == serial) dir.deleteRecursively() }
        PlaudSecrets(context).clear()
    }

    @Test
    fun downloadInPiecesKeepOriginalAndConvert() = runBlocking {
        val file = plaudFile()
        val recording = DeviceRecording(1_765_000_000L, file.size.toLong(), 0, 0)
        val files = PlaudRecordingFiles(store)
        assertFalse(files.isDownloaded(serial, recording))
        assertEquals(0, files.partialLength(serial, recording))

        files.append(serial, recording, 0, file.copyOfRange(0, 700))
        files.closeOutput() // connection lost
        val dir = files.folder(serial, recording.sessionId)!!
        assertEquals(PlaudFileState.INCOMPLETE, store.get(dir.name)!!.plaud)

        // A new store instance (app restarted) finds the partial download again.
        val again = PlaudRecordingFiles(RecordingStore(context))
        assertEquals(700, again.partialLength(serial, recording))
        again.append(serial, recording, 700, file.copyOfRange(700, file.size))
        again.complete(serial, recording, 0xffff)
        assertTrue(again.isDownloaded(serial, recording))
        assertArrayEquals(file, File(dir, RecordingFiles.PLAUD_ORIGINAL).readBytes())
        assertFalse(File(dir, RecordingFiles.PLAUD_PARTIAL).exists())
        assertEquals(PlaudFileState.NOT_CONVERTED, store.get(dir.name)!!.plaud)

        val seconds = PlaudRecordingFiles.convert(dir, fakeRsa)
        assertTrue("duration $seconds", seconds > 0.5)
        val stored = store.get(dir.name)!!
        assertEquals(PlaudFileState.READY, stored.plaud)
        assertEquals(RecordingSource.PLAUD, stored.info.source)
        assertEquals(3.0, stored.durationSeconds, 0.001) // from the file header
        assertEquals(File(dir, RecordingFiles.PLAUD_AUDIO), store.audioFile(dir.name))
        assertArrayEquals(instrumentation.context.assets.open("tone-plaud.opus").use { it.readBytes() }, store.audioFile(dir.name).readBytes())
        assertTrue(File(dir, RecordingFiles.PLAUD_ORIGINAL).exists())
    }

    @Test
    fun wrongKeyLeavesNoAudioButKeepsTheOriginal() = runBlocking {
        val file = plaudFile()
        val recording = DeviceRecording(1_765_000_100L, file.size.toLong(), 0, 0)
        val files = PlaudRecordingFiles(store)
        files.append(serial, recording, 0, file)
        files.complete(serial, recording, null)
        val dir = files.folder(serial, recording.sessionId)!!
        val wrong = RsaPkcs1Decryptor { ByteArray(32) { 1 } }
        var failed = false
        try {
            PlaudRecordingFiles.convert(dir, wrong)
        } catch (e: InvalidAudioException) {
            failed = true
        }
        assertTrue(failed)
        assertFalse(File(dir, RecordingFiles.PLAUD_AUDIO).exists())
        assertTrue(File(dir, RecordingFiles.PLAUD_ORIGINAL).exists())
    }

    @Test
    fun accountAndKeystoreWrappedKeyRoundTrip() {
        val secrets = PlaudSecrets(context)
        secrets.clear()
        assertNull(secrets.account())
        assertNull(secrets.decryptor())
        // Generated here, never a real Plaud key (hard rule 3).
        val pair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pem = de.offscribe.core.crypto.Pem.encode("PRIVATE KEY", pair.private.encoded)
        val publicPem = de.offscribe.core.crypto.Pem.encode("PUBLIC KEY", pair.public.encoded)
        secrets.save(PlaudAccount("u_test", publicPem, mapOf(serial to ByteArray(256) { 5 })), pem)
        val account = secrets.account()!!
        assertEquals("u_test", account.bindingToken)
        assertNotNull(account.identity(serial))

        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, pair.public) }
        val secret = ByteArray(80) { it.toByte() }
        assertArrayEquals(secret, secrets.decryptor()!!.decrypt(cipher.doFinal(secret)))
        // The key file on disk is not the PEM.
        val keyFile = File(context.noBackupFilesDir, "plaud/schluessel.bin")
        assertFalse(String(keyFile.readBytes(), Charsets.ISO_8859_1).contains("PRIVATE KEY"))
    }
}
