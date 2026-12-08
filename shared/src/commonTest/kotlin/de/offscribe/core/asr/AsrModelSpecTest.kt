package de.offscribe.core.asr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AsrModelSpecTest {
    @Test
    fun idsAreUniqueAndTheDefaultIsFirst() {
        assertEquals(AsrModelSpec.ALL.size, AsrModelSpec.ALL.map { it.id }.toSet().size)
        assertEquals(AsrModelSpec.FASTCONFORMER_DE, AsrModelSpec.DEFAULT)
        assertEquals(AsrModelSpec.COHERE_NANO_DE, AsrModelSpec.byId("cohere-transcribe-2-nano-int4"))
        assertNull(AsrModelSpec.byId("gibt-es-nicht"))
        assertNull(AsrModelSpec.byId(null))
    }

    @Test
    fun hashesLookLikeSha256() {
        for (spec in AsrModelSpec.ALL) {
            assertTrue(spec.files.all { it.sha256.matches(Regex("[0-9a-f]{64}")) && it.size > 0 }, spec.id)
        }
    }

    @Test
    fun sizesMatchTheModelsRepositoryManifests() {
        // Guard against typos: sums of models/<id>.json in offscribe-models.
        assertEquals(136_488_746, AsrModelSpec.FASTCONFORMER_DE.totalSize)
        assertEquals(479_912_093, AsrModelSpec.COHERE_NANO_DE.totalSize)
    }

    @Test
    fun importNamesFindTheirModel() {
        assertEquals(AsrModelSpec.FASTCONFORMER_DE, AsrModelSpec.forImportName("fastconformer-de-int8-v1.zip"))
        assertEquals(AsrModelSpec.COHERE_NANO_DE, AsrModelSpec.forImportName("cohere-transcribe-2-nano-int4-v1.zip"))
        assertEquals(AsrModelSpec.COHERE_NANO_DE, AsrModelSpec.forImportName("Download/cohere-transcribe-2-nano-int4-v1 (1).zip"))
        assertEquals(AsrModelSpec.FASTCONFORMER_DE, AsrModelSpec.forImportName("joiner.int8.onnx"))
        assertEquals(AsrModelSpec.COHERE_NANO_DE, AsrModelSpec.forImportName("encoder.onnx.data"))
        // Used by both models, or by none (a renamed ZIP, the unpacked folder): the caller decides.
        assertNull(AsrModelSpec.forImportName("tokens.txt"))
        assertNull(AsrModelSpec.forImportName("modell.zip"))
    }

    @Test
    fun rolesPointToFiles() {
        for (spec in AsrModelSpec.ALL) {
            for (role in listOfNotNull(spec.encoder, spec.decoder, spec.joiner, spec.tokens)) {
                assertTrue(spec.file(role) != null, "${spec.id}: $role")
            }
        }
        assertNull(AsrModelSpec.COHERE_NANO_DE.joiner)
        assertEquals(AsrModelKind.COHERE, AsrModelSpec.COHERE_NANO_DE.kind)
        assertEquals(128, AsrModelSpec.COHERE_NANO_DE.featureDim)
    }

    @Test
    fun paddingPerModel() {
        assertEquals(4800, AsrModelSpec.FASTCONFORMER_DE.paddingSamples)
        assertEquals(4800, AsrModelSpec.COHERE_NANO_DE.paddingSamples)
    }
}
