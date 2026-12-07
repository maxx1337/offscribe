package de.offscribe.core.asr

/** One file of a speech model with its exact size and SHA-256 (lowercase hex). */
class ModelFile(val name: String, val size: Long, val sha256: String)

/**
 * A transducer speech model for sherpa-onnx.
 *
 * The hashes here are the app's trust anchor: a model is only used if every file matches them,
 * wherever it came from (download page, Hugging Face, adb). They must equal `models/<id>.json` in
 * the offscribe-models repository.
 */
class AsrModelSpec(
    val id: String,
    val displayName: String,
    val encoder: String,
    val decoder: String,
    val joiner: String,
    val tokens: String,
    val modelType: String,
    val files: List<ModelFile>,
    val attribution: String,
) {
    val totalSize: Long get() = files.sumOf { it.size }

    fun file(name: String): ModelFile? = files.firstOrNull { it.name == name }

    companion object {
        /** Page with the download and the way back into the app (repository maxx1337/offscribe-models). */
        const val DOWNLOAD_PAGE = "https://maxx1337.github.io/offscribe-models/"

        /**
         * NVIDIA stt_de_fastconformer_hybrid_large_pc, transducer head, int8 export by the sherpa-onnx project:
         * huggingface.co/csukuangfj/sherpa-onnx-nemo-transducer-stt_de_fastconformer_hybrid_large_pc-int8
         * at revision df32693bc4328136c455af24035a5ee1ec708df0. Benchmark: docs/benchmark.md.
         */
        val FASTCONFORMER_DE = AsrModelSpec(
            id = "fastconformer-de-int8",
            displayName = "NVIDIA FastConformer DE (int8)",
            encoder = "encoder.int8.onnx",
            decoder = "decoder.int8.onnx",
            joiner = "joiner.int8.onnx",
            tokens = "tokens.txt",
            modelType = "nemo_transducer",
            files = listOf(
                ModelFile("encoder.int8.onnx", 131_114_014, "10fbb959c36c461afb02ea87c109119eb001f30e91a130663bd6d5bbcba74ba9"),
                ModelFile("decoder.int8.onnx", 3_955_863, "4633a4b0a3f21f7ace4df02e772f5b5e63d45f84a71ee1e2660998fc4beb46ad"),
                ModelFile("joiner.int8.onnx", 1_408_183, "80f493f2885f6ccbd9cf9c20f4b6c616c2eb6dae48df6a5d4a0653354f7fe66b"),
                ModelFile("tokens.txt", 10_686, "abb1136142604d6d1766ad5060bd4f4b1048d7a096cd094b2d40eec3e666be9f"),
            ),
            attribution = "Sprachmodell: NVIDIA stt_de_fastconformer_hybrid_large_pc, Lizenz CC BY 4.0. " +
                "Nach ONNX konvertiert und auf int8 quantisiert vom Projekt sherpa-onnx.",
        )
    }
}
