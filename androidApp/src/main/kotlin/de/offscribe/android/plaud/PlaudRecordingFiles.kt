package de.offscribe.android.plaud

import de.offscribe.android.recording.RecordingStore
import de.offscribe.core.audio.InvalidAudioException
import de.offscribe.core.audio.PlaudAudioConverter
import de.offscribe.core.crypto.RsaPkcs1Decryptor
import de.offscribe.core.plaud.DeviceRecording
import de.offscribe.core.plaud.PlaudTransferStore
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.recording.RecordingTitles
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId

/**
 * Plaud downloads in the shared recording folder ([RecordingFiles]): a recording folder is created with the
 * first downloaded bytes, the partial file grows at its end and becomes `plaud.bin`, which is kept. Then
 * [convert] writes the checked `audio.ogg` next to it.
 */
class PlaudRecordingFiles(private val store: RecordingStore) : PlaudTransferStore {
    private val folders = HashMap<Pair<String, Long>, File>()
    private var output: Pair<File, FileOutputStream>? = null

    /** Folder of a Plaud recording, or null if it was never started. */
    @Synchronized
    fun folder(serial: String, sessionId: Long): File? {
        folders[serial to sessionId]?.takeIf { it.isDirectory }?.let { return it }
        val found = store.allPlaudInfos().firstOrNull { (_, info) -> info.plaudSerial == serial && info.plaudSessionId == sessionId }?.first
        if (found != null) folders[serial to sessionId] = found
        return found
    }

    override suspend fun isDownloaded(serial: String, recording: DeviceRecording): Boolean =
        folder(serial, recording.sessionId)?.let { File(it, RecordingFiles.PLAUD_ORIGINAL).isFile } == true

    override suspend fun partialLength(serial: String, recording: DeviceRecording): Long =
        folder(serial, recording.sessionId)?.let { File(it, RecordingFiles.PLAUD_PARTIAL).length() } ?: 0

    override suspend fun discardPartial(serial: String, recording: DeviceRecording) {
        closeOutput()
        folder(serial, recording.sessionId)?.let { File(it, RecordingFiles.PLAUD_PARTIAL).delete() }
    }

    override suspend fun append(serial: String, recording: DeviceRecording, offset: Long, bytes: ByteArray) {
        val dir = folder(serial, recording.sessionId) ?: create(serial, recording)
        val part = File(dir, RecordingFiles.PLAUD_PARTIAL)
        val current = output?.takeIf { it.first == part } ?: run {
            closeOutput()
            (part to FileOutputStream(part, true)).also { output = it }
        }
        check(current.second.channel.size() == offset) { "Teildatei hat ${current.second.channel.size()} Byte, erwartet $offset" }
        current.second.write(bytes)
    }

    override suspend fun complete(serial: String, recording: DeviceRecording, tailCheck: Int?) {
        val dir = checkNotNull(folder(serial, recording.sessionId)) { "Aufnahmeordner fehlt" }
        output?.takeIf { it.first.parentFile == dir }?.let { it.second.fd.sync() }
        closeOutput()
        val part = File(dir, RecordingFiles.PLAUD_PARTIAL)
        check(part.length() == recording.sizeBytes) { "Teildatei hat ${part.length()} statt ${recording.sizeBytes} Byte" }
        check(part.renameTo(File(dir, RecordingFiles.PLAUD_ORIGINAL))) { "Original konnte nicht gespeichert werden" }
        // The check value's algorithm is unconfirmed (docs/plaud-protokoll.md); keep it for later comparison.
        if (tailCheck != null) File(dir, CHECK_VALUE_FILE).writeText("%04x\n".format(tailCheck))
    }

    /** Closes the open partial file (after a failed or cancelled run). */
    fun closeOutput() {
        output?.let { runCatching { it.second.close() } }
        output = null
    }

    private fun create(serial: String, recording: DeviceRecording): File {
        val start = Instant.ofEpochSecond(recording.sessionId).atZone(ZoneId.systemDefault())
        val id = RecordingFiles.createId(start.year, start.monthValue, start.dayOfMonth, start.hour, start.minute, start.second)
        val title = RecordingTitles.plaud(start.year, start.monthValue, start.dayOfMonth, start.hour, start.minute)
        val dir = store.create(RecordingInfo(id, RecordingSource.PLAUD, title, recording.sessionId * 1000, serial, recording.sessionId))
        // Loaded again by hand after the user deleted it: automatic transfer may count it as on the phone again.
        runCatching { store.updateDeletedPlaud { it.removing(serial, recording.sessionId) } }
        folders[serial to recording.sessionId] = dir
        return dir
    }

    companion object {
        const val CHECK_VALUE_FILE = "plaud-pruefwert.txt"

        /**
         * Decrypts `plaud.bin` in [dir] to `audio.ogg` and checks every Ogg page. The original stays; a failed
         * conversion leaves no `audio.ogg`. Returns the playable duration in seconds.
         */
        @Throws(InvalidAudioException::class)
        fun convert(dir: File, rsa: RsaPkcs1Decryptor, ecc: de.offscribe.core.crypto.EccP256? = null): Double {
            val original = File(dir, RecordingFiles.PLAUD_ORIGINAL)
            val target = File(dir, RecordingFiles.PLAUD_AUDIO)
            val part = File(dir, RecordingFiles.PLAUD_AUDIO + ".neu")
            val converter = PlaudAudioConverter(rsa, ecc)
            try {
                original.inputStream().use { input ->
                    FileOutputStream(part).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(converter.feed(buffer.copyOf(n)))
                        }
                        val summary = converter.finish()
                        out.fd.sync()
                        check(part.renameTo(target)) { "audio.ogg konnte nicht gespeichert werden" }
                        // After audio.ogg: a missing marks file is filled in from it when the list is read.
                        runCatching { de.offscribe.android.recording.RecordingStore.writeMarks(dir, converter.marksMillis) }
                        return summary.durationSeconds
                    }
                }
            } catch (e: Throwable) {
                converter.close()
                part.delete()
                throw e
            }
        }
    }
}
