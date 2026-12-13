package app.m0.intelligence.device

/**
 * What a model needs from a phone before any memory arithmetic is worth doing. Static facts about one
 * model file, so the engine can refuse it outright instead of budgeting something that cannot run.
 */
data class ModelRequirements(
    val modelId: String,
    val fileSizeBytes: Long,
    /** ABIs the native runtime was built for and the model can therefore be executed on. */
    val supportedAbis: Set<String>,
    val minSdk: Int = DEFAULT_MIN_SDK,
    /**
     * True when the weights are already in private storage. The spec's storage gate guards a model
     * that still has to be copied onto the phone; an installed model needs no further space, and
     * gating it would switch a working phone to retrieval-only just because the disk is nearly full.
     */
    val installed: Boolean = false
) {
    companion object {
        /** The app's own minSdk (app/build.gradle.kts); a model cannot lower the floor below it. */
        const val DEFAULT_MIN_SDK = 26
    }
}

/** Why no model is loaded. The first failing gate in [RuntimePolicyEngine.select] is the one reported. */
enum class SelectionGate(val userMessage: String) {
    ABI("This phone's processor is not supported by the answer model, so I am answering from your documents only."),
    SDK("This version of Android is too old for the answer model, so I am answering from your documents only."),
    STORAGE("This phone is short on storage, so I am answering from your documents only. Free some space and I will start writing again."),
    POISONED("The last settings I tried made this phone run out of memory, so I am answering from your documents only. You can reset this in Advanced settings."),
    MEMORY("This phone is short on memory right now, so I am answering from your documents only. Free some memory and I will start writing again.")
}

/** The one decision [RuntimePolicyEngine.select] makes: run a model at a shape, or answer from retrieval only. */
sealed interface Selection {
    data class Run(val config: RuntimeConfig) : Selection

    /**
     * Retrieval-only is a designed state, not an error: exact-identifier lookup and keyword search
     * need no model. [floor] is the smallest shape, for callers that must hold some config anyway;
     * it is not permission to load.
     */
    data class RetrievalOnly(
        val gate: SelectionGate,
        val reason: String,
        val floor: RuntimeConfig
    ) : Selection
}

/**
 * Turns "what this phone is" into "what M0 may do on it". A pure function on purpose: every device
 * class in the testing matrix is a JVM test with a fabricated [DeviceProfile], no emulator and no
 * model file. If this ever needs a Context, the design has gone wrong.
 */
object RuntimePolicyEngine {

    /**
     * Hard gates first, in the order of the spec (ABI, SDK, storage, poisoned shapes), then the
     * budget walk down the context and micro-batch ladders. The first thing that stops a model is
     * the reason reported.
     *
     * @param vocabSize from the model when known. Before the first load the caller passes
     *   [CONSERVATIVE_VOCAB], which over-estimates — the safe direction, since the alternative is
     *   discovering the truth by being killed.
     * @param kvGeometry from GGUF metadata when known, otherwise [KvGeometry.conservative].
     * @param appOverheadBytes measured after the UI is drawn and before any model loads.
     * @param poisoned shapes that preceded a resource kill on this fingerprint; see [PoisonLedger].
     *   Any shape of the same model that needs at least as much memory as one of them is skipped, so
     *   the next tier down is chosen.
     */
    fun select(
        profile: DeviceProfile,
        model: ModelRequirements,
        vocabSize: Int = CONSERVATIVE_VOCAB,
        kvGeometry: KvGeometry = KvGeometry.conservative(),
        appOverheadBytes: Long = DEFAULT_APP_OVERHEAD_BYTES,
        benchmarkedThreads: Int? = null,
        poisoned: Set<ShapeKey> = emptySet()
    ): Selection {
        val threads = threadsFor(profile, benchmarkedThreads)
        val budget = profile.usableBytes
        val smallest = Shape(ConfigLadders.CONTEXT.last(), ConfigLadders.MICRO_BATCH.last())

        fun refuse(gate: SelectionGate, reason: String, cost: MemoryCost): Selection.RetrievalOnly =
            Selection.RetrievalOnly(
                gate = gate,
                reason = reason,
                floor = build(profile, model.modelId, smallest.context, smallest.microBatch, threads, cost, budget)
                    .copy(reason = reason)
            )

        val smallestCost = costOf(model.fileSizeBytes, vocabSize, kvGeometry, appOverheadBytes, smallest)

        if (profile.abis.none { it in model.supportedAbis }) {
            return refuse(
                SelectionGate.ABI,
                "No native runtime for this processor (${profile.abis.joinToString()}; " +
                    "supported: ${model.supportedAbis.joinToString()})",
                smallestCost
            )
        }
        if (profile.sdkInt < model.minSdk) {
            return refuse(
                SelectionGate.SDK,
                "Android ${profile.sdkInt} is below the model's minimum ${model.minSdk}",
                smallestCost
            )
        }
        val storageNeeded = model.fileSizeBytes * STORAGE_HEADROOM_PERCENT / 100
        if (!model.installed && profile.usableStorageBytes < storageNeeded) {
            return refuse(
                SelectionGate.STORAGE,
                "Needs ${storageNeeded / DeviceProfile.MIB} MB free storage, " +
                    "${profile.usableStorageBytes / DeviceProfile.MIB} MB available",
                smallestCost
            )
        }

        // Power and heat cap the ceiling before the budget is even consulted: a phone at 8 % with
        // no charger has a different definition of "fits" than the same phone on a desk.
        val contextCeiling = when {
            profile.powerPressure -> 1024
            profile.thermalPressure -> 2048
            else -> Int.MAX_VALUE
        }

        val poisonFloor = poisonFloorBytes(poisoned, model, vocabSize, kvGeometry, appOverheadBytes)
        var blockedByPoison = false
        // Pass 1 trades context for micro-batch. Prompt evaluation dominates a grounded answer and
        // its speed follows the micro-batch, not the window: on a OnePlus Nord CE4, 2026-11-11, the
        // same ~500-token prompt took 10.4 s at 4096/256 and 15.7 s at 4096/128. A 2048 window
        // still holds the whole grounded prompt, so 2048/256 beats 4096/32. Pass 2 is the old
        // context-first walk, reached only when no wide micro-batch fits at 2048 or more.
        for (preferred in listOf(
            FAST_MICRO_BATCHES.flatMap { mb -> FAST_CONTEXTS.map { ctx -> Shape(ctx, mb) } },
            ConfigLadders.CONTEXT.flatMap { ctx -> ConfigLadders.MICRO_BATCH.map { mb -> Shape(ctx, mb) } }
        )) {
            for (shape in preferred) {
                if (shape.context > contextCeiling) continue
                val cost = costOf(model.fileSizeBytes, vocabSize, kvGeometry, appOverheadBytes, shape)
                if (cost.totalBytes > budget) continue
                if (cost.totalBytes >= poisonFloor) {
                    blockedByPoison = true
                    continue
                }
                return Selection.Run(
                    build(profile, model.modelId, shape.context, shape.microBatch, threads, cost, budget)
                )
            }
        }

        if (blockedByPoison) {
            return refuse(
                SelectionGate.POISONED,
                "Every shape that fits needs at least as much memory as one that got this app " +
                    "killed (${poisoned.size} poisoned); reset it in Advanced settings to try again",
                smallestCost
            )
        }
        // Nothing fits. Reporting "no configuration fits" is the policy's job; loading anyway and
        // being killed is not an option it offers.
        return refuse(
            SelectionGate.MEMORY,
            "Does not fit: needs ${smallestCost.totalBytes / DeviceProfile.MIB} MB, " +
                "budget is ${budget / DeviceProfile.MIB} MB",
            smallestCost
        )
    }

    /**
     * True when even the smallest shape fits the memory budget. Memory only: it does not apply the
     * ABI, SDK, storage or poison gates, so a model list can badge "too large" without a model.
     */
    fun fits(
        profile: DeviceProfile,
        modelWeightsBytes: Long,
        vocabSize: Int = CONSERVATIVE_VOCAB,
        kvGeometry: KvGeometry = KvGeometry.conservative(),
        appOverheadBytes: Long = DEFAULT_APP_OVERHEAD_BYTES
    ): Boolean = costOf(
        modelWeightsBytes, vocabSize, kvGeometry, appOverheadBytes,
        Shape(ConfigLadders.CONTEXT.last(), ConfigLadders.MICRO_BATCH.last())
    ).totalBytes <= profile.usableBytes

    /**
     * Can this one shape be adopted right now: it fits the budget as measured now and is not
     * poisoned. Used to vet an upgrade, which [select] does not run.
     */
    fun shapeAllowed(
        profile: DeviceProfile,
        model: ModelRequirements,
        vocabSize: Int,
        kvGeometry: KvGeometry,
        appOverheadBytes: Long,
        contextTokens: Int,
        microBatchTokens: Int,
        poisoned: Set<ShapeKey>
    ): Boolean {
        val cost = costOf(
            model.fileSizeBytes, vocabSize, kvGeometry, appOverheadBytes, Shape(contextTokens, microBatchTokens)
        ).totalBytes
        return cost <= profile.usableBytes &&
            cost < poisonFloorBytes(poisoned, model, vocabSize, kvGeometry, appOverheadBytes)
    }

    /**
     * The memory cost of the cheapest shape of this model that got the app killed, or
     * [Long.MAX_VALUE] when there is none. Any shape needing at least this much is poisoned: what
     * killed the process was an amount of memory, and a shape with a smaller context but a larger
     * micro-batch can need more of it than the one that died. Compared in bytes, under the same
     * geometry as the candidate, so a geometry learned after the kill does not skew it.
     */
    private fun poisonFloorBytes(
        poisoned: Set<ShapeKey>,
        model: ModelRequirements,
        vocabSize: Int,
        kvGeometry: KvGeometry,
        appOverheadBytes: Long
    ): Long = poisoned
        .filter { it.modelId == model.modelId }
        .minOfOrNull {
            costOf(
                model.fileSizeBytes, vocabSize, kvGeometry, appOverheadBytes,
                Shape(it.contextTokens, it.microBatchTokens)
            ).totalBytes
        } ?: Long.MAX_VALUE

    /**
     * One step smaller, for the runtime adaptation ladder. Context first because it is the cheapest
     * quality loss per megabyte freed; threads last because dropping them costs latency everywhere.
     * Everything that scales with the window (reply length, history, grounding) is re-derived, so a
     * reduced context can never keep a reply limit chosen for a larger one.
     */
    fun reduce(current: RuntimeConfig, why: String): RuntimeConfig = when {
        current.historyTurns > 2 ->
            current.copy(historyTurns = 2, reason = "$why — shorter history")
        current.contextTokens > ConfigLadders.CONTEXT.last() ->
            current.withContext(
                ConfigLadders.CONTEXT.first { it < current.contextTokens },
                "$why — smaller context"
            )
        current.microBatchTokens > ConfigLadders.MICRO_BATCH.last() ->
            current.copy(
                microBatchTokens = ConfigLadders.MICRO_BATCH.first { it < current.microBatchTokens },
                reason = "$why — smaller batch"
            )
        current.threads > MIN_THREADS ->
            current.copy(threads = current.threads - 1, reason = "$why — fewer threads")
        else -> current.copy(reason = "$why — already at the floor")
    }

    /**
     * The inverse of [reduce]: one step back up towards [ceiling], undoing the lever [reduce] pulled
     * last first. Never goes past [ceiling], which is the shape selected at launch. Null when
     * [current] already matches it. The caller still has to check the raised shape against the
     * budget as it is now; this function knows nothing about memory.
     */
    fun raise(current: RuntimeConfig, ceiling: RuntimeConfig, why: String): RuntimeConfig? = when {
        current.threads < ceiling.threads ->
            current.copy(threads = current.threads + 1, reason = "$why — more threads")
        current.microBatchTokens < ceiling.microBatchTokens ->
            current.copy(
                microBatchTokens = stepUp(ConfigLadders.MICRO_BATCH, current.microBatchTokens, ceiling.microBatchTokens),
                reason = "$why — larger batch"
            )
        current.contextTokens < ceiling.contextTokens ->
            current.withContext(
                stepUp(ConfigLadders.CONTEXT, current.contextTokens, ceiling.contextTokens),
                "$why — larger context"
            )
        current.historyTurns < ceiling.historyTurns ->
            current.copy(historyTurns = ceiling.historyTurns, reason = "$why — longer history")
        else -> null
    }

    private fun stepUp(ladder: IntArray, from: Int, cap: Int): Int =
        minOf(ladder.lastOrNull { it > from } ?: cap, cap)

    private fun threadsFor(profile: DeviceProfile, benchmarked: Int?): Int {
        // Battery saver outranks a benchmark: the benchmark measured the fastest setting, not the
        // one a phone at 8 % without a charger should use.
        if (profile.powerPressure) return MIN_THREADS
        if (benchmarked != null) return benchmarked.coerceIn(MIN_THREADS, MAX_THREADS)
        // On a big.LITTLE phone only the fast cores: llama.cpp splits each step evenly across its
        // threads, so a thread on a low-power core makes every step wait for it. Measured on a
        // OnePlus Nord CE4 (4 x 1.8 GHz + 4 x 2.4-2.6 GHz), 2026-11-10: 6 threads, 3 min 20 s for
        // one grounded answer under memory pressure. Otherwise one core is left for the UI thread.
        // The ceiling is not a claim that more cores stop helping; the benchmark replaces this.
        val fastCores = profile.performanceCores.takeIf { it in 1 until profile.cores }
        return (fastCores ?: (profile.cores - 1)).coerceIn(MIN_THREADS, MAX_THREADS)
    }

    private class Shape(val context: Int, val microBatch: Int)

    private fun costOf(
        weightsBytes: Long,
        vocabSize: Int,
        kvGeometry: KvGeometry,
        appOverheadBytes: Long,
        shape: Shape
    ) = MemoryCost(
        weightsBytes = weightsBytes,
        computeBufferBytes = MemoryCostCalculator.computeBufferBytes(shape.microBatch, vocabSize),
        kvCacheBytes = MemoryCostCalculator.kvCacheBytes(shape.context, kvGeometry),
        appOverheadBytes = appOverheadBytes
    )

    /** Everything that scales with the context window, in one place so build and reduce cannot drift. */
    private class Derived(context: Int) {
        // Reply length scales with context because a long reply is worthless if it cannot fit
        // beside the prompt that produced it. A quarter of the window is the most a single reply
        // may occupy, so that history and facts still have room on the next turn.
        val openLimit = (context / 4).coerceIn(MIN_REPLY_TOKENS, MAX_REPLY_TOKENS)
        val groundedLimit = (openLimit * 3 / 4).coerceAtLeast(MIN_REPLY_TOKENS)
        val historyTurns = if (context >= 2048) 4 else 2
        val historyCharacters = if (context >= 2048) 300 else 180
        val groundingFacts = if (context >= 2048) 6 else 3
        // Six numbered passages must fit beside the system prompt, the history and the reply in one
        // window: at 2048, 6 x 600 characters is about 900 tokens. Only a 4096 window affords 900.
        val factCharacters = when {
            context >= 4096 -> 900
            context >= 2048 -> 600
            else -> 400
        }
    }

    private fun RuntimeConfig.withContext(context: Int, why: String): RuntimeConfig {
        val derived = Derived(context)
        return copy(
            contextTokens = context,
            openTokenLimit = derived.openLimit,
            groundedTokenLimit = derived.groundedLimit,
            historyTurns = minOf(historyTurns, derived.historyTurns),
            historyCharactersPerTurn = derived.historyCharacters,
            maxGroundingFacts = derived.groundingFacts,
            maxFactCharacters = derived.factCharacters,
            reason = why
        )
    }

    private fun build(
        profile: DeviceProfile,
        modelId: String,
        context: Int,
        microBatch: Int,
        threads: Int,
        cost: MemoryCost,
        budget: Long
    ): RuntimeConfig {
        val derived = Derived(context)
        val note = buildString {
            append("${budget / DeviceProfile.MIB} MB budget, ")
            append("${cost.totalBytes / DeviceProfile.MIB} MB needed")
            if (profile.powerPressure) append(", battery saver")
            if (profile.thermalPressure) append(", device warm")
        }
        return RuntimeConfig(
            contextTokens = context,
            microBatchTokens = microBatch,
            threads = threads,
            openTokenLimit = derived.openLimit,
            groundedTokenLimit = derived.groundedLimit,
            sentenceGraceTokens = SENTENCE_GRACE_TOKENS,
            historyTurns = derived.historyTurns,
            historyCharactersPerTurn = derived.historyCharacters,
            maxGroundingFacts = derived.groundingFacts,
            maxFactCharacters = derived.factCharacters,
            reason = note,
            modelId = modelId
        )
    }

    /**
     * Gemma 3's vocabulary, the largest in common use among small local models. Assuming it before
     * the real model is known over-reserves for everything else, which is the direction that keeps
     * a first run alive.
     */
    const val CONSERVATIVE_VOCAB = 262_144

    /** Replaced by a real measurement at startup; see DeviceCapabilityEngine. */
    const val DEFAULT_APP_OVERHEAD_BYTES = 320L * DeviceProfile.MIB

    /** Free storage required beside a model file: its size plus 15 %, per the spec's hard gate. */
    private const val STORAGE_HEADROOM_PERCENT = 115L

    const val MIN_THREADS = 2
    const val MAX_THREADS = 6

    /** Pass 1 of [select]: wide micro-batches first, each across the windows that hold a grounded prompt. */
    private val FAST_MICRO_BATCHES = intArrayOf(256, 128)
    private val FAST_CONTEXTS = intArrayOf(4096, 3072, 2048)
    private const val MIN_REPLY_TOKENS = 128
    private const val MAX_REPLY_TOKENS = 640
    private const val SENTENCE_GRACE_TOKENS = 48
}
