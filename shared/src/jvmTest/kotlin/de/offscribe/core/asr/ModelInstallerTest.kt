package de.offscribe.core.asr

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelInstallerTest {
    private val encoder = Random(1).nextBytes(5000)
    private val tokens = "<blk> 0\n▁a 1\n".encodeToByteArray()
    private val spec = AsrModelSpec(
        id = "test-model",
        displayName = "Test",
        encoder = "encoder.onnx",
        decoder = "encoder.onnx",
        joiner = "encoder.onnx",
        tokens = "tokens.txt",
        modelType = "nemo_transducer",
        files = listOf(fileOf("encoder.onnx", encoder), fileOf("tokens.txt", tokens)),
        attribution = "",
    )
    private val root: File = Files.createTempDirectory("model-installer").toFile()
    private val target = File(root, "models/test-model").also { it.parentFile.mkdirs() }

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun fileOf(name: String, bytes: ByteArray) = ModelFile(
        name, bytes.size.toLong(), MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
    )

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun source(name: String, bytes: ByteArray) = ImportSource(name) { ByteArrayInputStream(bytes) }

    private fun assertInstalled() {
        assertContentEquals(encoder, File(target, "encoder.onnx").readBytes())
        assertContentEquals(tokens, File(target, "tokens.txt").readBytes())
        assertEquals(ModelCheck.Ready, ModelInstaller.check(spec, target))
        assertEquals(listOf("test-model"), target.parentFile.list()!!.toList(), "no staging or backup folders left")
    }

    @Test
    fun installsFromZipAndSkipsExtraFiles() {
        val bytes = zip("LICENSE-MODEL.txt" to "CC BY".encodeToByteArray(), "encoder.onnx" to encoder, "tokens.txt" to tokens)
        var lastProgress = 0L to 0L
        ModelInstaller.install(spec, listOf(source("modell.zip", bytes)), target) { w, t -> lastProgress = w to t }
        assertInstalled()
        assertFalse(File(target, "LICENSE-MODEL.txt").exists())
        assertEquals(spec.totalSize to spec.totalSize, lastProgress)
    }

    @Test
    fun installsFromZipWithFolderAndFromSingleFiles() {
        ModelInstaller.install(spec, listOf(source("m.zip", zip("model/encoder.onnx" to encoder, "model/tokens.txt" to tokens))), target)
        assertInstalled()
        // Content URIs often have no ".zip" name; detection is by content. Single files are taken by name.
        ModelInstaller.install(spec, listOf(source("tokens.txt", tokens), source("encoder.onnx", encoder)), target)
        assertInstalled()
    }

    @Test
    fun zipSlipEntriesCannotWriteOutsideTheTarget() {
        val bytes = zip("../../encoder.onnx" to encoder, "..\\tokens.txt" to tokens)
        ModelInstaller.install(spec, listOf(source("evil.zip", bytes)), target)
        assertInstalled()
        assertFalse(File(root, "encoder.onnx").exists())
        assertFalse(File(root.parentFile, "encoder.onnx").exists())
    }

    @Test
    fun wrongContentKeepsTheOldInstallation() {
        ModelInstaller.install(spec, listOf(source("m.zip", zip("encoder.onnx" to encoder, "tokens.txt" to tokens))), target)
        val tampered = encoder.copyOf().also { it[100] = (it[100] + 1).toByte() }
        val e = assertFailsWith<ModelImportException> {
            ModelInstaller.install(spec, listOf(source("m.zip", zip("encoder.onnx" to tampered, "tokens.txt" to tokens))), target)
        }
        assertTrue("Prüfsumme" in e.message!!, e.message)
        assertInstalled()
    }

    @Test
    fun rejectsOversizedTruncatedAndIncompleteImports() {
        val tooBig = assertFailsWith<ModelImportException> {
            ModelInstaller.install(spec, listOf(source("m.zip", zip("encoder.onnx" to encoder + ByteArray(10), "tokens.txt" to tokens))), target)
        }
        assertTrue("größer" in tooBig.message!!, tooBig.message)
        val truncated = assertFailsWith<ModelImportException> {
            ModelInstaller.install(spec, listOf(source("encoder.onnx", encoder.copyOf(100)), source("tokens.txt", tokens)), target)
        }
        assertTrue("unvollständig" in truncated.message!!, truncated.message)
        val missing = assertFailsWith<ModelImportException> {
            ModelInstaller.install(spec, listOf(source("m.zip", zip("encoder.onnx" to encoder))), target)
        }
        assertEquals("Es fehlen: tokens.txt", missing.message)
        assertFalse(target.exists())
        assertEquals(emptyList(), target.parentFile.list()!!.toList(), "staging folder removed after failure")
    }

    @Test
    fun rejectsUnknownSingleFiles() {
        val e = assertFailsWith<ModelImportException> {
            ModelInstaller.install(spec, listOf(source("urlaub.jpg", byteArrayOf(1, 2, 3))), target)
        }
        assertTrue(e.message!!.startsWith("urlaub.jpg gehört nicht zum Modell"), e.message)
    }

    @Test
    fun checkReportsMissingAndCorruptFiles() {
        assertEquals(ModelCheck.Missing(listOf("encoder.onnx", "tokens.txt")), ModelInstaller.check(spec, target))
        ModelInstaller.install(spec, listOf(source("encoder.onnx", encoder), source("tokens.txt", tokens)), target)
        File(target, "tokens.txt").writeBytes(tokens.copyOf().also { it[0] = 'X'.code.toByte() })
        assertEquals(ModelCheck.Corrupt(listOf("tokens.txt")), ModelInstaller.check(spec, target))
        File(target, "encoder.onnx").delete()
        assertEquals(ModelCheck.Missing(listOf("encoder.onnx")), ModelInstaller.check(spec, target))
    }

    @Test
    fun specMatchesTheModelsRepositoryManifest() {
        // Guard against typos: sizes sum to what the release ZIP holds (offscribe-models, models/fastconformer-de-int8.json).
        assertEquals(136_488_746, AsrModelSpec.FASTCONFORMER_DE.totalSize)
        assertTrue(AsrModelSpec.FASTCONFORMER_DE.files.all { it.sha256.matches(Regex("[0-9a-f]{64}")) })
    }
}
