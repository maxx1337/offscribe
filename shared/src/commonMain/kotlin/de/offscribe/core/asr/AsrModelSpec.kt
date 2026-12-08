package de.offscribe.core.asr

/** One file of a speech model with its exact size and SHA-256 (lowercase hex). */
class ModelFile(val name: String, val size: Long, val sha256: String)

/** How sherpa-onnx loads the model (its offline model config differs per family). */
enum class AsrModelKind {
    /** Encoder, decoder, joiner, tokens (NeMo FastConformer, Parakeet, Zipformer). */
    TRANSDUCER,

    /**
     * Cohere Transcribe (encoder-decoder): encoder, decoder, tokens; language fixed to German. Needs sherpa-onnx
     * 1.12.3x or newer (the app uses 1.13.4, E-022).
     */
    COHERE,
}

/**
 * A speech model for sherpa-onnx.
 *
 * The hashes here are the app's trust anchor: a model is only used if every file matches them,
 * wherever it came from (download page, Hugging Face, adb). They must equal `models/<id>.json` in
 * the offscribe-models repository. Which models are offered and why: docs/benchmark.md, E-022.
 */
class AsrModelSpec(
    val id: String,
    val displayName: String,
    /** One line for the model list: what it is good at and what it costs. */
    val summary: String,
    val kind: AsrModelKind,
    val encoder: String,
    val decoder: String,
    /** Only for [AsrModelKind.TRANSDUCER]. */
    val joiner: String?,
    val tokens: String,
    /** sherpa-onnx `model_type` for transducers (e.g. `nemo_transducer`); empty otherwise. */
    val modelType: String,
    val files: List<ModelFile>,
    val attribution: String,
    /** Mel bins of the model's input features (NeMo 80, Cohere 128). */
    val featureDim: Int = 80,
    /**
     * Context around each VAD piece (E-009). FastConformer gains from ±0.3 s, Whisper turbo gets worse
     * (docs/benchmark.md, bench/tools/longform_padding.py), so it is set per model.
     */
    val paddingSeconds: Double = LongFormSettings.PADDING_SECONDS,
) {
    init {
        require((kind == AsrModelKind.TRANSDUCER) == (joiner != null)) { "joiner only for transducers" }
        require(files.map { it.name }.containsAll(listOfNotNull(encoder, decoder, joiner, tokens))) { "role without file" }
    }

    val totalSize: Long get() = files.sumOf { it.size }

    val paddingSamples: Long get() = (paddingSeconds * LongFormSettings.SAMPLE_RATE).toLong()

    fun file(name: String): ModelFile? = files.firstOrNull { it.name == name }

    companion object {
        private const val PADDING_COHERE = 0.3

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
            summary = "Schnell und klein (136 MB). Gut bei klarer Sprache, schwächer bei Hall und Nebengeräuschen.",
            kind = AsrModelKind.TRANSDUCER,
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

        /**
         * Cohere Transcribe 2 Nano (CohereLabs/cohere-transcribe-2.0-nano, 450M parameters, Apache-2.0, released
         * 2026-12-04). 4-bit ONNX weights by third parties (whisperian, republished by melser), arranged for the
         * sherpa-onnx `cohere_transcribe` recognizer by Sporer, weights unchanged:
         * huggingface.co/Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4 at revision
         * 3091c248d38d4a3f4b139c8d08e51c542cc09525. The `.data` files must lie next to their `.onnx` files.
         * Benchmark: docs/benchmark.md (second round), E-022.
         */
        val COHERE_NANO_DE = AsrModelSpec(
            id = "cohere-transcribe-2-nano-int4",
            displayName = "Cohere Transcribe 2 Nano",
            summary = "Empfohlen: halb so viele Fehler bei Hall und Nebengeräuschen. 480 MB, etwa 3× langsamer.",
            kind = AsrModelKind.COHERE,
            encoder = "encoder.onnx",
            decoder = "decoder.onnx",
            joiner = null,
            tokens = "tokens.txt",
            modelType = "",
            files = listOf(
                ModelFile("encoder.onnx", 378_953, "fe9533c8ca1751a387f953dee23630b93af3a4200753e8c9adc024fb8d13f8c2"),
                ModelFile("encoder.onnx.data", 375_134_208, "11578f6b291907a062353bdd0fdfb96d68bf12283b007d9638e5fbd0ae24d984"),
                ModelFile("decoder.onnx", 329_228, "f0db3d94f839be3df57a68ae9141d5581b9ce3925abc3af9a5ff1d7cdffaa8ba"),
                ModelFile("decoder.onnx.data", 103_862_272, "d920308c540eda9bbd5b704ceb0abfc4bc89c8621c86903418baf24c3a786369"),
                ModelFile("tokens.txt", 207_432, "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899"),
            ),
            attribution = "Sprachmodell: Cohere Transcribe 2 Nano von Cohere und Cohere Labs, Lizenz Apache 2.0. " +
                "Nach ONNX konvertiert und auf 4 Bit quantisiert von whisperian, für sherpa-onnx angeordnet von Sporer.",
            featureDim = 128,
            paddingSeconds = PADDING_COHERE,
        )

        /** Every model the app can use, in the order of the list on the screen. The first is the default. */
        val ALL: List<AsrModelSpec> = listOf(FASTCONFORMER_DE, COHERE_NANO_DE)

        val DEFAULT: AsrModelSpec get() = ALL.first()

        fun byId(id: String?): AsrModelSpec? = ALL.firstOrNull { it.id == id }

        /**
         * The model a picked file belongs to, so an import can go to the right model without asking: the release
         * ZIP is named `<id>-v<version>.zip`, single files by their own name. Null for names several models use
         * (`tokens.txt`) or none: the caller then decides from the other files or takes the selected model.
         */
        fun forImportName(name: String): AsrModelSpec? {
            val base = name.substringAfterLast('/')
            ALL.firstOrNull { base.startsWith(it.id + "-v") || base.startsWith(it.id + ".") }?.let { return it }
            return ALL.filter { it.file(base) != null }.singleOrNull()
        }
    }
}
