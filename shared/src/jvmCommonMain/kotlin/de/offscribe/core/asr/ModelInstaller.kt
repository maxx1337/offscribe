package de.offscribe.core.asr

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class ModelImportException(message: String) : Exception(message)

sealed interface ModelCheck {
    data class Missing(val files: List<String>) : ModelCheck
    data class Corrupt(val files: List<String>) : ModelCheck
    data object Ready : ModelCheck
}

/** Something the user picked: a ZIP with the model files, or one of the model files itself. */
class ImportSource(val name: String, val open: () -> InputStream)

/**
 * Checks and installs model files. Every file is checked against [AsrModelSpec] (size and SHA-256)
 * before anything replaces an existing installation; on any error the old installation stays as it was.
 */
object ModelInstaller {
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4b, 0x03, 0x04)

    /** Sizes first (cheap), then hashes (reads every file, ~1 s per 100 MB on a phone). */
    fun check(spec: AsrModelSpec, dir: File): ModelCheck {
        val missing = spec.files.filter { File(dir, it.name).let { f -> !f.isFile || f.length() != it.size } }
        if (missing.isNotEmpty()) return ModelCheck.Missing(missing.map { it.name })
        val corrupt = spec.files.filter { sha256(File(dir, it.name)) != it.sha256 }
        return if (corrupt.isEmpty()) ModelCheck.Ready else ModelCheck.Corrupt(corrupt.map { it.name })
    }

    /**
     * Installs the model into [target] from ZIPs and/or single files. Only files named in [spec] are taken,
     * by their base name (folders inside a ZIP are ignored, so nothing can be written outside [target]).
     * Anything else (licence text, manifest) is skipped.
     *
     * @param onProgress bytes of model files written so far, and the total.
     */
    fun install(
        spec: AsrModelSpec,
        sources: List<ImportSource>,
        target: File,
        onProgress: (written: Long, total: Long) -> Unit = { _, _ -> },
    ) {
        val staging = File(target.parentFile, "${target.name}.import")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw ModelImportException("Kann ${staging.path} nicht anlegen")
        try {
            val done = mutableSetOf<String>()
            var written = 0L
            fun take(name: String, input: InputStream) {
                val file = spec.file(name) ?: return
                if (file.name in done) return
                val before = written
                copyChecked(file, input, File(staging, file.name)) { onProgress(before + it, spec.totalSize) }
                written += file.size
                done += file.name
            }
            for (source in sources) {
                BufferedInputStream(source.open()).use { input ->
                    if (isZip(input)) {
                        ZipInputStream(input).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (!entry.isDirectory) take(entry.name.substringAfterLast('/').substringAfterLast('\\'), zip)
                            }
                        }
                    } else {
                        val name = source.name.substringAfterLast('/')
                        if (spec.file(name) == null) {
                            throw ModelImportException("$name gehört nicht zum Modell. Erwartet: ZIP oder ${spec.files.joinToString { it.name }}")
                        }
                        take(name, input)
                    }
                }
            }
            val missing = spec.files.map { it.name } - done
            if (missing.isNotEmpty()) throw ModelImportException("Es fehlen: ${missing.joinToString()}")

            // Swap in: the old installation is only removed once the new one is complete and verified.
            val old = File(target.parentFile, "${target.name}.old")
            old.deleteRecursively()
            if (target.exists() && !target.renameTo(old)) throw ModelImportException("Kann altes Modell nicht ersetzen")
            if (!staging.renameTo(target)) {
                old.renameTo(target)
                throw ModelImportException("Kann Modell nicht nach ${target.path} verschieben")
            }
            old.deleteRecursively()
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun isZip(input: BufferedInputStream): Boolean {
        input.mark(4)
        val head = ByteArray(4)
        var n = 0
        while (n < 4) {
            val r = input.read(head, n, 4 - n)
            if (r < 0) break
            n += r
        }
        input.reset()
        return n == 4 && head.contentEquals(ZIP_MAGIC)
    }

    /** Copies at most [ModelFile.size] + 1 bytes, so an oversized or endless entry cannot fill the disk. */
    private fun copyChecked(spec: ModelFile, input: InputStream, out: File, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        out.outputStream().use { output ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > spec.size) throw ModelImportException("${spec.name} ist größer als erwartet (${spec.size} Byte)")
                digest.update(buffer, 0, n)
                output.write(buffer, 0, n)
                progress(total)
            }
        }
        if (total != spec.size) throw ModelImportException("${spec.name} ist unvollständig ($total von ${spec.size} Byte)")
        if (digest.digest().toHex() != spec.sha256) throw ModelImportException("${spec.name}: Prüfsumme stimmt nicht")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
