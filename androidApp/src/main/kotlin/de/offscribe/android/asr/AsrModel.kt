package de.offscribe.android.asr

import java.io.File
import java.security.MessageDigest

/**
 * A speech model as a set of files with fixed SHA-256 hashes.
 *
 * The app has no INTERNET permission, so models are not downloaded by the app. For now they are copied to
 * the app's external files directory by hand (`adb push`, see docs/transkription-test.md). How models reach
 * phones later is an open decision (docs/entscheidungen.md, E-007).
 */
class AsrModel(
    val dirName: String,
    val displayName: String,
    val encoder: String,
    val decoder: String,
    val joiner: String,
    val tokens: String,
    val modelType: String,
    val sha256: Map<String, String>,
) {
    val fileNames: List<String> get() = listOf(encoder, decoder, joiner, tokens)

    /** Returns the names of missing files. */
    fun missingFiles(dir: File): List<String> = fileNames.filterNot { File(dir, it).isFile }

    /** Returns the names of files whose hash does not match. Reads all files (~140 MB), call off the main thread. */
    fun corruptFiles(dir: File): List<String> = fileNames.filter { sha256Of(File(dir, it)) != sha256[it] }

    companion object {
        /**
         * NVIDIA stt_de_fastconformer_hybrid_large_pc (CC-BY-4.0), transducer head, int8 export by the sherpa-onnx
         * maintainer: huggingface.co/csukuangfj/sherpa-onnx-nemo-transducer-stt_de_fastconformer_hybrid_large_pc-int8
         * at revision df32693bc4328136c455af24035a5ee1ec708df0. Benchmark: docs/benchmark.md.
         */
        val FASTCONFORMER_DE = AsrModel(
            dirName = "fastconformer-de-int8",
            displayName = "NVIDIA FastConformer DE (int8)",
            encoder = "encoder.int8.onnx",
            decoder = "decoder.int8.onnx",
            joiner = "joiner.int8.onnx",
            tokens = "tokens.txt",
            modelType = "nemo_transducer",
            sha256 = mapOf(
                "encoder.int8.onnx" to "10fbb959c36c461afb02ea87c109119eb001f30e91a130663bd6d5bbcba74ba9",
                "decoder.int8.onnx" to "4633a4b0a3f21f7ace4df02e772f5b5e63d45f84a71ee1e2660998fc4beb46ad",
                "joiner.int8.onnx" to "80f493f2885f6ccbd9cf9c20f4b6c616c2eb6dae48df6a5d4a0653354f7fe66b",
                "tokens.txt" to "abb1136142604d6d1766ad5060bd4f4b1048d7a096cd094b2d40eec3e666be9f",
            ),
        )

        private fun sha256Of(file: File): String? {
            if (!file.isFile) return null
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
