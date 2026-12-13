package app.m0.intelligence

import app.m0.intelligence.model.DefaultLocalModelCatalogue
import app.m0.intelligence.model.LocalModelSelection
import app.m0.intelligence.model.ModelCompatibilityEvaluator
import app.m0.intelligence.model.ModelCompatibilityStatus
import app.m0.intelligence.model.ModelDeviceProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalModelDescriptorTest {

    @Test
    fun `default selection keeps generation and embedding roles separate`() {
        assertTrue(LocalModelSelection.Default.validate(DefaultLocalModelCatalogue.defaults).isEmpty())
    }

    @Test
    fun `embedding model cannot be selected as the answer model`() {
        val invalid = LocalModelSelection(
            generatorModelId = DefaultLocalModelCatalogue.embeddingGemma.id,
            embedderModelId = DefaultLocalModelCatalogue.embeddingGemma.id
        )

        assertEquals(
            listOf("Selected answer model does not support generation."),
            invalid.validate(DefaultLocalModelCatalogue.defaults)
        )
    }

    @Test
    fun `compatibility reports processor storage and memory separately`() {
        val model = DefaultLocalModelCatalogue.gemma3_1b

        assertEquals(
            ModelCompatibilityStatus.UNSUPPORTED_PROCESSOR,
            ModelCompatibilityEvaluator.evaluate(
                model,
                ModelDeviceProfile(setOf("armeabi-v7a"), Long.MAX_VALUE, Int.MAX_VALUE)
            ).status
        )
        assertEquals(
            ModelCompatibilityStatus.INSUFFICIENT_STORAGE,
            ModelCompatibilityEvaluator.evaluate(
                model,
                ModelDeviceProfile(setOf("arm64-v8a"), 1L, Int.MAX_VALUE)
            ).status
        )
        assertEquals(
            ModelCompatibilityStatus.MAY_BE_SLOW,
            ModelCompatibilityEvaluator.evaluate(
                model,
                ModelDeviceProfile(setOf("arm64-v8a"), Long.MAX_VALUE, 512)
            ).status
        )
        assertEquals(
            ModelCompatibilityStatus.READY,
            ModelCompatibilityEvaluator.evaluate(
                model,
                ModelDeviceProfile(setOf("arm64-v8a"), Long.MAX_VALUE, Int.MAX_VALUE)
            ).status
        )
    }
}
