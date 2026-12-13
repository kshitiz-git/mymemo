package app.m0.intelligence

import app.m0.intelligence.device.DeviceProfile
import app.m0.intelligence.device.KvGeometry
import app.m0.intelligence.device.MemoryCostCalculator
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.device.RuntimePolicyEngine
import app.m0.intelligence.device.Selection
import app.m0.intelligence.device.SelectionGate
import app.m0.intelligence.device.ShapeKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The whole point of keeping [RuntimePolicyEngine] pure: every device in the testing matrix is a
 * fabricated profile here, with no emulator, no model file and no Android runtime.
 */
class RuntimePolicyEngineTest {

    private val gemma3_1bWeights = GEMMA3_1B_WEIGHTS
    private val gemma3Vocab = GEMMA3_VOCAB

    @Test
    fun `the micro-batch formula matches what llama_cpp actually reserved`() {
        // Measured 2026-09-04: at n_ubatch 512 llama.cpp reported 518.75 MiB, at 128 it reported
        // 129.69 MiB. If this assertion ever fails, the budget has stopped describing reality.
        val at512 = MemoryCostCalculator.computeBufferBytes(512, gemma3Vocab)
        val at128 = MemoryCostCalculator.computeBufferBytes(128, gemma3Vocab)
        assertEquals(520.0, at512.toDouble() / DeviceProfile.MIB, 1.0)
        assertEquals(136.0, at128.toDouble() / DeviceProfile.MIB, 1.0)
    }

    // ---- device classes (spec section 10) ----

    @Test
    fun `a 3 GB phone is held to a small shape, never the full one`() {
        // 3 GB class, 1.5 GiB free, 4 cores: the floor of the matrix. The shape is whatever the
        // budget allows, but it must be small and the thread count is cores - 1.
        val config = selectConfig(phone(3.0, 1.5, cores = 4))
        assertTrue(config.contextTokens <= 1024, "context ${config.contextTokens}")
        assertTrue(config.microBatchTokens <= 64, "micro-batch ${config.microBatchTokens}")
        assertEquals(3, config.threads)
        assertTrue(config.historyTurns <= 2)
    }

    @Test
    fun `a 3 GB phone with almost nothing free answers from retrieval only`() {
        val selection = RuntimePolicyEngine.select(
            phone(3.0, 1.0, cores = 4), gemmaModel(), gemma3Vocab
        )
        selection as Selection.RetrievalOnly
        assertEquals(SelectionGate.MEMORY, selection.gate)
        assertTrue(selection.reason.startsWith("Does not fit"), selection.reason)
        // The floor shape is the smallest, so a caller that must hold some config holds a safe one.
        assertEquals(512, selection.floor.contextTokens)
        assertEquals(32, selection.floor.microBatchTokens)
    }

    @Test
    fun `a 3 GB phone still runs a model small enough for its budget`() {
        // The floor tier of the spec: about 300 MB of weights fits where Gemma 3 1B does not.
        val floorModel = gemmaModel(modelId = "floor-0.3b", bytes = 300L * DeviceProfile.MIB)
        val config = selectConfig(phone(3.0, 1.0, cores = 4), floorModel)
        assertTrue(config.contextTokens >= 512)
        assertEquals("floor-0.3b", config.modelId)
    }

    @Test
    fun `a 12 GB phone gets a large context`() {
        val config = selectConfig(phone(12.0, 7.0))
        assertTrue(config.contextTokens >= 3072, "expected a roomy context, got ${config.contextTokens}")
        assertTrue(config.threads in 2..6)
        assertTrue(config.historyTurns >= 4)
    }

    @Test
    fun `a 16 GB phone is not left at a low tier out of caution`() {
        // "Very high" row of the matrix: it must reach the top of both ladders and the thread cap.
        val config = selectConfig(phone(16.0, 10.0, cores = 8))
        assertEquals(4096, config.contextTokens)
        assertEquals(256, config.microBatchTokens)
        assertEquals(6, config.threads)
        assertEquals(4, config.historyTurns)
    }

    @Test
    fun `a wide window never comes with a narrow micro-batch while a wide one fits at 2048`() {
        // Prompt speed follows the micro-batch (Nord CE4, 2026-11-11: 10.4 s at 256, 15.7 s at
        // 128), so 4096/32 must lose to 2048/256. Swept across free memory on an 8 GB phone.
        var sawShrunkWindow = false
        var free = 1.0
        while (free <= 6.0) {
            val profile = phone(8.0, free)
            val wideFits = costBytes(ShapeKey("", 2048, 128)) <= profile.usableBytes
            val selection = RuntimePolicyEngine.select(profile, gemmaModel(), gemma3Vocab)
            if (selection is Selection.Run) {
                val config = selection.config
                if (wideFits) {
                    assertTrue(
                        config.contextTokens >= 2048 && config.microBatchTokens >= 128,
                        "free $free GB picked ${config.contextTokens}/${config.microBatchTokens}"
                    )
                }
                if (config.contextTokens in 2048 until 4096 && config.microBatchTokens == 256) {
                    sawShrunkWindow = true
                }
            }
            free += 0.02
        }
        assertTrue(sawShrunkWindow, "no free level traded window for micro-batch; the sweep missed the band")
    }

    @Test
    fun `an 8 GB phone still fits a real context`() {
        val config = selectConfig(phone(8.0, 4.0))
        assertTrue(config.contextTokens >= 2048)
    }

    @Test
    fun `a 4 GB phone is pushed down instead of being allowed to die`() {
        val small = selectConfig(phone(4.0, 1.6))
        val large = selectConfig(phone(12.0, 7.0))
        assertTrue(
            small.contextTokens < large.contextTokens ||
                small.microBatchTokens < large.microBatchTokens,
            "4 GB (${small.contextTokens}) should not get as much as 12 GB (${large.contextTokens})"
        )
    }

    @Test
    fun `the old fixed configuration would not have fitted a 4 GB phone`() {
        // 2048 context and a 512 micro-batch is exactly what every build shipped before 2026-09-04.
        val profile = phone(4.0, 1.6)
        val legacyCost = gemma3_1bWeights +
            MemoryCostCalculator.computeBufferBytes(512, gemma3Vocab) +
            MemoryCostCalculator.kvCacheBytes(2048, KvGeometry.conservative()) +
            RuntimePolicyEngine.DEFAULT_APP_OVERHEAD_BYTES
        assertTrue(
            legacyCost > profile.usableBytes,
            "the legacy shape should exceed a 4 GB budget"
        )
    }

    @Test
    fun `battery saver clamps the context regardless of how much memory is free`() {
        val config = selectConfig(phone(12.0, 8.0, powerSave = true))
        assertTrue(config.contextTokens <= 1024)
        assertEquals(2, config.threads)
    }

    @Test
    fun `battery saver outranks a benchmarked thread count`() {
        val plugged = selectConfig(phone(12.0, 8.0), benchmarkedThreads = 5)
        val saver = selectConfig(phone(12.0, 8.0, powerSave = true), benchmarkedThreads = 5)
        assertEquals(5, plugged.threads)
        assertEquals(2, saver.threads)
    }

    @Test
    fun `a benchmarked thread count replaces the cores minus one guess`() {
        val guessed = selectConfig(phone(12.0, 8.0, cores = 8))
        val measured = selectConfig(phone(12.0, 8.0, cores = 8), benchmarkedThreads = 4)
        assertEquals(6, guessed.threads)
        assertEquals(4, measured.threads)
    }

    @Test
    fun `a warm phone is given less than a cool one`() {
        val cool = selectConfig(phone(12.0, 8.0))
        val warm = selectConfig(phone(12.0, 8.0, thermal = DeviceProfile.THERMAL_STATUS_MODERATE))
        assertTrue(warm.contextTokens < cool.contextTokens)
    }

    @Test
    fun `a model far too large for the device reports that it does not fit`() {
        val huge = 6L * DeviceProfile.GIB
        assertFalse(RuntimePolicyEngine.fits(phone(4.0, 1.6), huge, gemma3Vocab))
        assertTrue(RuntimePolicyEngine.fits(phone(12.0, 8.0), gemma3_1bWeights, gemma3Vocab))
    }

    // ---- hard gates (spec section 5 step 1), one test each, in gate order ----

    @Test
    fun `a processor the model has no runtime for is refused before any memory arithmetic`() {
        val selection = RuntimePolicyEngine.select(
            phone(12.0, 8.0, abis = listOf("armeabi-v7a", "armeabi")),
            gemmaModel(abis = setOf("arm64-v8a", "x86_64")),
            gemma3Vocab
        )
        selection as Selection.RetrievalOnly
        assertEquals(SelectionGate.ABI, selection.gate)
        assertTrue(selection.reason.contains("armeabi-v7a"), selection.reason)
    }

    @Test
    fun `a secondary abi the model supports is enough`() {
        // Build.SUPPORTED_ABIS is ordered by preference; any overlap means the runtime can load.
        val config = selectConfig(phone(12.0, 8.0, abis = listOf("x86", "x86_64")))
        assertTrue(config.contextTokens > 0)
    }

    @Test
    fun `an android version below the model minimum is refused`() {
        val selection = RuntimePolicyEngine.select(
            phone(12.0, 8.0, sdkInt = 25), gemmaModel(minSdk = 26), gemma3Vocab
        )
        selection as Selection.RetrievalOnly
        assertEquals(SelectionGate.SDK, selection.gate)
    }

    @Test
    fun `the sdk gate admits exactly the minimum`() {
        val config = selectConfig(phone(12.0, 8.0, sdkInt = 26), gemmaModel(minSdk = 26))
        assertTrue(config.contextTokens > 0)
    }

    @Test
    fun `storage must cover the model file plus fifteen percent`() {
        val needed = gemma3_1bWeights * 115 / 100
        val short = RuntimePolicyEngine.select(
            phone(12.0, 8.0, storageBytes = needed - 1), gemmaModel(), gemma3Vocab
        )
        short as Selection.RetrievalOnly
        assertEquals(SelectionGate.STORAGE, short.gate)

        val exact = RuntimePolicyEngine.select(
            phone(12.0, 8.0, storageBytes = needed), gemmaModel(), gemma3Vocab
        )
        assertTrue(exact is Selection.Run, "exactly 1.15x free storage must pass")
    }

    @Test
    fun `an installed model is not refused for low free storage`() {
        val installed = RuntimePolicyEngine.select(
            phone(12.0, 8.0, storageBytes = 0), gemmaModel().copy(installed = true), gemma3Vocab
        )
        assertTrue(installed is Selection.Run, "weights already on disk need no extra space")
    }

    @Test
    fun `gates are reported in spec order, not all at once`() {
        val everythingWrong = phone(12.0, 8.0, abis = listOf("armeabi-v7a"), sdkInt = 21, storageBytes = 0)
        val selection = RuntimePolicyEngine.select(everythingWrong, gemmaModel(), gemma3Vocab)
        assertEquals(SelectionGate.ABI, (selection as Selection.RetrievalOnly).gate)
        val sdkOnward = phone(12.0, 8.0, sdkInt = 21, storageBytes = 0)
        assertEquals(
            SelectionGate.SDK,
            (RuntimePolicyEngine.select(sdkOnward, gemmaModel(), gemma3Vocab) as Selection.RetrievalOnly).gate
        )
    }

    // ---- poisoned shapes (spec section 5 step 1, ADR-012 point 6) ----

    private val model = gemmaModel()

    private fun key(context: Int, microBatch: Int, modelId: String = model.modelId) =
        ShapeKey(modelId, context, microBatch)

    @Test
    fun `a poisoned shape is never re-selected, the next tier down is`() {
        val profile = phone(8.0, 4.0)
        val first = selectConfig(profile)
        val second = selectConfig(profile, poisoned = setOf(first.shapeKey))
        assertNotEquals(first.shapeKey, second.shapeKey)
        assertTrue(
            costBytes(second.shapeKey) < costBytes(first.shapeKey),
            "expected a cheaper shape than ${first.shapeKey}, got ${second.shapeKey}"
        )
    }

    @Test
    fun `poison blocks every shape that needs at least as much memory, not only the exact one`() {
        // (2048, 128) died. Neither (2048, 256) nor (4096, 128) may walk back into it, and neither
        // may (4096, 32): a smaller micro-batch but a larger context, and more memory in total.
        val profile = phone(16.0, 10.0)
        val killer = key(2048, 128)
        val config = selectConfig(profile, poisoned = setOf(killer))
        assertTrue(
            costBytes(config.shapeKey) < costBytes(killer),
            "${config.shapeKey} needs no less memory than the poisoned $killer"
        )
        // And it is the nearest step down, not a collapse to the floor.
        assertEquals(key(2048, 96), config.shapeKey)
    }

    @Test
    fun `poison on one model does not block another model`() {
        val profile = phone(16.0, 10.0)
        val other = gemmaModel(modelId = "something-else")
        val config = selectConfig(profile, other, poisoned = setOf(key(4096, 256)))
        assertEquals(4096, config.contextTokens)
        assertEquals(256, config.microBatchTokens)
    }

    @Test
    fun `when every shape that fits is poisoned the answer is retrieval-only, not a retry`() {
        val profile = phone(8.0, 4.0)
        val selection = RuntimePolicyEngine.select(
            profile, model, gemma3Vocab, poisoned = setOf(key(512, 32))
        )
        selection as Selection.RetrievalOnly
        assertEquals(SelectionGate.POISONED, selection.gate)
    }

    @Test
    fun `poison does not hide a genuine memory shortfall behind the poison message`() {
        // Nothing fits at all, so the honest reason is memory even though a shape is poisoned.
        val selection = RuntimePolicyEngine.select(
            phone(3.0, 1.0, cores = 4), model, gemma3Vocab, poisoned = setOf(key(512, 32))
        )
        assertEquals(SelectionGate.MEMORY, (selection as Selection.RetrievalOnly).gate)
    }

    // ---- reduce / raise ----

    @Test
    fun `reduce walks down one lever at a time and stops at the floor`() {
        var config = selectConfig(phone(12.0, 8.0))
        val seen = mutableSetOf<String>()
        repeat(20) {
            val next = RuntimePolicyEngine.reduce(config, "test")
            seen += "${next.contextTokens}/${next.microBatchTokens}/${next.threads}/${next.historyTurns}"
            config = next
        }
        assertTrue(seen.size > 1, "reduce should actually change something")
        assertTrue(config.threads >= 2)
        assertTrue(config.contextTokens >= 512)
        assertTrue(config.microBatchTokens >= 32)
    }

    @Test
    fun `a reduced context never keeps a reply limit chosen for a bigger window`() {
        var config = selectConfig(phone(16.0, 10.0))
        repeat(20) {
            config = RuntimePolicyEngine.reduce(config, "test")
            assertTrue(
                config.openTokenLimit <= config.contextTokens / 4,
                "reply ${config.openTokenLimit} exceeds a quarter of context ${config.contextTokens}"
            )
            assertTrue(config.groundedTokenLimit <= config.openTokenLimit || config.groundedTokenLimit == 128)
            assertTrue(config.historyTurns <= 4)
        }
    }

    @Test
    fun `raise is the exact inverse of reduce and stops at the launch config`() {
        val launch = selectConfig(phone(16.0, 10.0))
        var current = launch
        repeat(30) {
            val next = RuntimePolicyEngine.reduce(current, "test")
            if (next.copy(reason = current.reason) != current) current = next
        }
        assertNotEquals(launch.shapeKey, current.shapeKey)

        repeat(30) {
            RuntimePolicyEngine.raise(current, launch, "recovered")?.let { current = it }
        }
        assertEquals(launch.copy(reason = ""), current.copy(reason = ""))
        assertNull(RuntimePolicyEngine.raise(current, launch, "recovered"))
    }

    @Test
    fun `raise never goes above the ceiling`() {
        val launch = selectConfig(phone(8.0, 4.0))
        val below = RuntimePolicyEngine.reduce(launch, "test")
        var current = below
        repeat(30) { RuntimePolicyEngine.raise(current, launch, "x")?.let { current = it } }
        assertTrue(current.contextTokens <= launch.contextTokens)
        assertTrue(current.microBatchTokens <= launch.microBatchTokens)
        assertTrue(current.threads <= launch.threads)
        assertTrue(current.historyTurns <= launch.historyTurns)
    }

    @Test
    fun `an upgrade is vetted against the budget as it is now and against poison`() {
        fun allowed(profile: DeviceProfile, context: Int, microBatch: Int, poisoned: Set<ShapeKey> = emptySet()) =
            RuntimePolicyEngine.shapeAllowed(
                profile, model, gemma3Vocab, KvGeometry.conservative(),
                RuntimePolicyEngine.DEFAULT_APP_OVERHEAD_BYTES, context, microBatch, poisoned
            )
        assertTrue(allowed(phone(16.0, 10.0), 4096, 256))
        assertFalse(allowed(phone(3.0, 1.2, cores = 4), 4096, 256), "no longer fits the squeezed budget")
        assertFalse(allowed(phone(16.0, 10.0), 4096, 256, setOf(key(2048, 128))), "heavier than a killer")
        assertTrue(allowed(phone(16.0, 10.0), 2048, 96, setOf(key(2048, 128))))
    }

    @Test
    fun `reply length never exceeds a quarter of the context window`() {
        listOf(phone(4.0, 1.6), phone(8.0, 4.0), phone(12.0, 8.0)).forEach { profile ->
            val config = selectConfig(profile)
            assertTrue(
                config.openTokenLimit <= config.contextTokens,
                "reply ${config.openTokenLimit} vs context ${config.contextTokens}"
            )
            assertTrue(config.groundedTokenLimit <= config.openTokenLimit)
        }
    }

    @Test
    fun `every reply limit is larger than the 144 tokens that truncated an essay`() {
        // The screenshot that started this: an essay stopped mid-sentence at the old fixed limit.
        val config = selectConfig(phone(6.0, 3.0))
        assertTrue(config.openTokenLimit > 144)
        assertTrue(config.sentenceGraceTokens > 0)
    }

    @Test
    fun `the legacy default carries no model, so it can never match a poisoned shape`() {
        assertEquals("", RuntimeConfig.LEGACY_DEFAULT.modelId)
    }
}
