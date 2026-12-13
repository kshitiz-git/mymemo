package app.m0.intelligence

import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.inference.DebugRuntimeOverrides
import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DebugRuntimeOverridesTest {

    private val policy = RuntimeConfig.LEGACY_DEFAULT

    private fun props(vararg pairs: Pair<String, String>) = Properties().apply {
        pairs.forEach { (key, value) -> setProperty(key, value) }
    }

    @Test
    fun `an empty file leaves the policy untouched`() {
        assertEquals(policy, DebugRuntimeOverrides.parse(props(), policy))
    }

    @Test
    fun `values in range replace the policy's`() {
        val parsed = DebugRuntimeOverrides.parse(
            props("threads" to "6", "batch_threads" to " 8 ", "micro_batch" to "256"),
            policy.copy(contextTokens = 4096)
        )
        assertEquals(6, parsed.threads)
        assertEquals(8, parsed.batchThreads)
        assertEquals(256, parsed.microBatchTokens)
    }

    @Test
    fun `out of range or garbage values are ignored, micro-batch never exceeds the context`() {
        val parsed = DebugRuntimeOverrides.parse(
            props("threads" to "0", "batch_threads" to "lots", "micro_batch" to "512"),
            policy.copy(contextTokens = 256)
        )
        assertEquals(policy.threads, parsed.threads)
        assertEquals(policy.batchThreads, parsed.batchThreads)
        assertEquals(256, parsed.microBatchTokens)
    }
}
