package app.m0.runtime

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import app.m0.intelligence.device.AdaptationGovernor
import app.m0.intelligence.device.DeviceCapabilityEngine
import app.m0.intelligence.device.DeviceProfile
import app.m0.intelligence.device.KvGeometry
import app.m0.intelligence.device.ModelRequirements
import app.m0.intelligence.device.PoisonLedger
import app.m0.intelligence.device.Pressure
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.device.RuntimePolicyEngine
import app.m0.intelligence.device.Selection
import app.m0.intelligence.device.SelectionGate
import app.m0.intelligence.device.SharedPreferencesDeviceStateStore
import app.m0.intelligence.device.ThreadBenchmark
import app.m0.intelligence.device.ThreadBenchmarkResult
import app.m0.intelligence.device.ThreadBenchmarkStore
import app.m0.intelligence.device.ThreadProbe
import app.m0.intelligence.model.DefaultLocalModelCatalogue
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Whether a model may run at all. [RetrievalOnly] is a designed state, not an error: exact-identifier
 * lookup and keyword search need no model, and the chat says why once, in [RetrievalOnly.userMessage].
 */
sealed interface RuntimeMode {
    data object ModelReady : RuntimeMode

    data class RetrievalOnly(val gate: SelectionGate, val reason: String) : RuntimeMode {
        /** Plain words for the chat, e.g. the memory message from the spec. */
        val userMessage: String get() = gate.userMessage
    }
}

/**
 * Owns the one live [RuntimeConfig] for the whole process. Everything that used to be a constant in
 * the inference path reads from here, and only this class is allowed to change it.
 *
 * The rules it applies live in [RuntimePolicyEngine] and [AdaptationGovernor], which are pure; this
 * class exists to hold state, watch the device, persist what must survive a kill, and apply what
 * those two decide.
 */
class AdaptiveRuntime(context: Context) {

    private val appContext = context.applicationContext
    private val store = SharedPreferencesDeviceStateStore(
        appContext.getSharedPreferences(STATE_PREFERENCES, Context.MODE_PRIVATE)
    )
    private val capabilities = DeviceCapabilityEngine(appContext, store)
    private val ledger = PoisonLedger(store)
    private val benchmarks = ThreadBenchmarkStore(store)
    private val governor = AdaptationGovernor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Guards every field below that is not already a flow. Reentrant, so recompute may nest. */
    private val lock = Any()
    private val benchmarkLock = Mutex()
    private val watching = AtomicBoolean(false)

    private val _config = MutableStateFlow(RuntimeConfig.LEGACY_DEFAULT)
    val config: StateFlow<RuntimeConfig> = _config.asStateFlow()

    private val _profile = MutableStateFlow(DeviceProfile.unknown())
    val profile: StateFlow<DeviceProfile> = _profile.asStateFlow()

    private val _mode = MutableStateFlow<RuntimeMode>(RuntimeMode.ModelReady)

    /**
     * Whether a model may run. Collect this to show the retrieval-only message: when it is
     * [RuntimeMode.RetrievalOnly], say [RuntimeMode.RetrievalOnly.userMessage] once and answer from
     * the user's documents. It flips back to [RuntimeMode.ModelReady] by itself when memory or
     * storage recovers (re-checked at most once a minute), or when [clearPoisoned] is called.
     */
    val mode: StateFlow<RuntimeMode> = _mode.asStateFlow()

    /** The boolean view of [mode]. True while no model is selected: there is nothing to refuse. */
    val modelFits: Boolean get() = _mode.value is RuntimeMode.ModelReady

    @Volatile
    private var modelFile: File? = null
    private var model: ModelRequirements? = null

    /** Real layer/head/vocab numbers, once a model has been loaded once. Null until then. */
    private var kvGeometry: KvGeometry? = null
    private var vocabSize: Int? = null

    /** The shape selected at launch: the ceiling an upgrade may climb back to, never beyond. */
    private var launchConfig: RuntimeConfig? = null
    private var profileLoaded = false
    private var lastReevaluationMs = 0L
    private var recentTrim = Pressure.NONE
    private var recentTrimAtMs = 0L

    @Volatile
    private var generating = false

    /**
     * Bytes M0's own models hold in memory right now. Set by the app once the model manager exists.
     * `MemoryInfo.availMem` already excludes them, but the budget is what M0 may occupy in total, so
     * every budget check adds them back; without this a loaded answer model was counted twice
     * (measured 2026-11-11: budget 1,123 MiB with 2,317+ MiB actually free).
     */
    @Volatile
    var residentModelBytes: () -> Long = { 0L }

    private fun withOwnModels(profile: DeviceProfile): DeviceProfile =
        profile.copy(availRamBytes = profile.availRamBytes + residentModelBytes())

    /**
     * What M0 may occupy, read now rather than at launch: the residency decision uses it at every
     * model load. Null until [recompute] has run once.
     */
    fun liveUsableBytes(): Long? = synchronized(lock) {
        if (!profileLoaded) null else withOwnModels(capabilities.sample(_profile.value)).usableBytes
    }

    /** Called once after the first frame, before any model loads. */
    fun measureOverhead() = capabilities.measureAppOverhead()

    /**
     * Replaces the conservative model assumptions with what the GGUF actually contains. Measured on
     * 2026-09-05: the conservative defaults reserved roughly 2.2 GB for a run that peaked at
     * 1.26 GB, which is safe but costs a small phone context length it could have held.
     *
     * @param values [layers, kvHeads, headDim, vocabSize] from the loaded model.
     * @return true when the numbers changed anything, so the caller knows to re-select.
     */
    fun applyModelGeometry(values: IntArray?): Boolean = synchronized(lock) {
        if (values == null || values.size != 4 || values.any { it <= 0 }) return false
        val geometry = KvGeometry(layers = values[0], kvHeads = values[1], headDim = values[2])
        val vocab = values[3]
        if (geometry == kvGeometry && vocab == vocabSize) return false
        kvGeometry = geometry
        vocabSize = vocab
        true
    }

    /**
     * Re-reads the device and re-selects a configuration for the given model file. Does disk and
     * binder work: call it off the main thread.
     *
     * First judges how the previous process died. If the system reclaimed it for memory the shape it
     * was running is poisoned for this build fingerprint, and the selection below skips it.
     */
    fun recompute(modelFile: File?): Unit = synchronized(lock) {
        this.modelFile = modelFile
        val file = modelFile?.takeIf(File::isFile)
        val weights = file?.length()

        val exit = capabilities.lastExit()
        val profile = withOwnModels(capabilities.profile(exit))
        _profile.value = profile
        profileLoaded = true
        ledger.reconcile(profile.fingerprint, exit)

        if (file == null || weights == null) {
            model = null
            launchConfig = null
            ledger.recordLive(profile.fingerprint, null)
            _config.value = RuntimeConfig.LEGACY_DEFAULT.copy(reason = "No answer model selected")
            _mode.value = RuntimeMode.ModelReady
            governor.reset(System.currentTimeMillis())
            return
        }

        val requirements = ModelRequirements(
            // Name plus size: re-importing a different file under the same name must not inherit
            // the old file's poison.
            modelId = "${file.name}:$weights",
            fileSizeBytes = weights,
            supportedAbis = SUPPORTED_ABIS,
            installed = file.isFile
        )
        model = requirements
        val selection = RuntimePolicyEngine.select(
            profile = profile,
            model = requirements,
            vocabSize = vocabSize ?: RuntimePolicyEngine.CONSERVATIVE_VOCAB,
            kvGeometry = kvGeometry ?: KvGeometry.conservative(),
            appOverheadBytes = capabilities.measuredAppOverheadBytes,
            benchmarkedThreads = benchmarks.load(profile.fingerprint)?.bestThreads,
            poisoned = ledger.poisoned(profile.fingerprint)
        )
        when (selection) {
            is Selection.Run -> {
                launchConfig = selection.config
                setConfig(selection.config, profile.fingerprint)
                _mode.value = RuntimeMode.ModelReady
            }
            is Selection.RetrievalOnly -> {
                launchConfig = null
                // No model will load, so a later kill must not be pinned on a shape from before.
                ledger.recordLive(profile.fingerprint, null)
                _config.value = selection.floor
                _mode.value = RuntimeMode.RetrievalOnly(selection.gate, selection.reason)
            }
        }
        governor.reset(System.currentTimeMillis())
    }

    /**
     * The explicit user action that lifts every poisoned shape for this build and selects again.
     * Wire it to a button in Advanced settings; nothing else ever clears a poisoned shape. Call off
     * the main thread, after [recompute] has run once.
     */
    fun clearPoisoned(): Unit = synchronized(lock) {
        ledger.clear(_profile.value.fingerprint)
        recompute(modelFile)
    }

    /**
     * Call right before a generation starts. A kill during a generation is the strongest evidence
     * that the live shape was too large, and this marker is how the next launch knows a generation
     * was in flight. Persisted synchronously, so call it off the main thread.
     */
    fun beginGeneration() {
        generating = true
        ledger.markGeneration(true)
    }

    /** Call in a `finally` after every generation that [beginGeneration] announced. */
    fun endGeneration() {
        generating = false
        ledger.markGeneration(false)
    }

    /**
     * Measures the fastest thread count on this phone and makes the next selection use it. Not run
     * automatically; the caller decides when, in the foreground, behind a visible "checking what
     * your phone can do" step. Bounded to [ThreadBenchmark.BUDGET_MS] and persisted per build
     * fingerprint, so after the first success it returns the stored result instantly.
     *
     * @param probe runs the fixed 32-token decode at a thread count; see [ThreadProbe]. The call
     *   site is wherever the generator can be loaded, for example right after the first
     *   `warmUpGenerator()` in `M0Application`, with the probe backed by `LlamaCppEngine`.
     * @param force measure again even though a result is stored.
     * @return the stored or fresh result, or null when [recompute] has not run yet or no thread
     *   count finished inside the budget.
     */
    suspend fun benchmarkThreads(probe: ThreadProbe, force: Boolean = false): ThreadBenchmarkResult? =
        benchmarkLock.withLock {
            val profile = synchronized(lock) { if (profileLoaded) _profile.value else null } ?: return null
            if (!force) {
                withContext(Dispatchers.IO) { benchmarks.load(profile.fingerprint) }?.let { return it }
            }
            val result = ThreadBenchmark.run(profile.fingerprint, profile.cores, probe) ?: return null
            withContext(Dispatchers.IO) {
                benchmarks.save(result)
                recompute(modelFile)
            }
            result
        }

    /**
     * Starts the adaptation loop, despite the name (kept so `M0Application` needs no change): the
     * thermal listener on API 29+, and a sampler that feeds [AdaptationGovernor] every 5 s while a
     * generation runs or the phone is under pressure, every 30 s otherwise. The governor alone
     * decides when to shrink (two bad samples in a row) or grow back (ten quiet minutes, one step).
     */
    fun startWatchingThermals() {
        if (!watching.compareAndSet(false, true)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val power = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            runCatching {
                power?.addThermalStatusListener { scope.launch { evaluate() } }
            }
        }
        scope.launch {
            while (isActive) {
                val next = runCatching { evaluate() }
                    .onFailure { Log.w(TAG, "Adaptation sample failed", it) }
                    .getOrDefault(IDLE_SAMPLE_MS)
                delay(next)
            }
        }
    }

    /**
     * `onTrimMemory` is Android telling the app, in its own words, how close it is to being killed.
     * Ignoring it and waiting for `MemoryInfo` to look bad is waiting too long. Only the two
     * RUNNING levels count; see [Pressure.fromTrimLevel].
     */
    fun onTrimMemory(level: Int) {
        val pressure = Pressure.fromTrimLevel(level)
        if (pressure.score == 0) return
        scope.launch {
            synchronized(lock) {
                recentTrim = pressure
                recentTrimAtMs = System.currentTimeMillis()
            }
            evaluate()
        }
    }

    /** One sample into the governor. Returns how long to wait before the next one. */
    private fun evaluate(): Long = synchronized(lock) {
        val now = System.currentTimeMillis()
        val sampled = capabilities.sample(_profile.value)
        val trim = if (now - recentTrimAtMs < TRIM_VALID_MS) recentTrim else Pressure.NONE
        val own = Pressure.of(sampled)
        val pressure = if (trim.score > own.score) trim else own

        val launch = launchConfig
        val canUpgrade = launch != null && RuntimePolicyEngine.raise(_config.value, launch, "") != null
        when (governor.onSample(now, pressure, canUpgrade)) {
            AdaptationGovernor.Action.REDUCE -> reduce(pressure.cause)
            // Pressure reads the phone as it is; the budget for a bigger shape counts M0's own models.
            AdaptationGovernor.Action.UPGRADE -> upgrade(withOwnModels(sampled))
            AdaptationGovernor.Action.NONE -> Unit
        }
        reevaluateRetrievalOnly(now)
        if (generating || pressure.score > 0) FAST_SAMPLE_MS else IDLE_SAMPLE_MS
    }

    /**
     * One step smaller. The governor has already applied the two-sample rule and the cooldown,
     * because reacting to a single bad sample means reloading a model that is hundreds of megabytes,
     * which is worse than either state it oscillates between.
     */
    private fun reduce(why: String) {
        if (launchConfig == null) return
        val current = _config.value
        val next = RuntimePolicyEngine.reduce(current, why)
        // At the floor reduce() only rewrites the reason; that is not a change worth publishing.
        if (next.copy(reason = current.reason) == current) return
        setConfig(next, _profile.value.fingerprint)
    }

    /**
     * One step back up towards the launch config, and only if that shape still fits the budget as
     * measured right now and is not poisoned. Recovery is deliberately slower than degradation.
     */
    private fun upgrade(sampled: DeviceProfile) {
        val ceiling = launchConfig ?: return
        val requirements = model ?: return
        val next = RuntimePolicyEngine.raise(_config.value, ceiling, "Pressure cleared") ?: return
        val allowed = RuntimePolicyEngine.shapeAllowed(
            profile = sampled,
            model = requirements,
            vocabSize = vocabSize ?: RuntimePolicyEngine.CONSERVATIVE_VOCAB,
            kvGeometry = kvGeometry ?: KvGeometry.conservative(),
            appOverheadBytes = capabilities.measuredAppOverheadBytes,
            contextTokens = next.contextTokens,
            microBatchTokens = next.microBatchTokens,
            poisoned = ledger.poisoned(sampled.fingerprint)
        )
        if (allowed) setConfig(next, sampled.fingerprint)
    }

    /**
     * Retrieval-only because of memory or storage is a state the phone can leave without help, so it
     * is checked again, at most once a minute, instead of waiting for the next app start. ABI and
     * SDK never change, and a poisoned shape is lifted only by [clearPoisoned].
     */
    private fun reevaluateRetrievalOnly(now: Long) {
        val mode = _mode.value
        if (mode !is RuntimeMode.RetrievalOnly) return
        if (mode.gate != SelectionGate.MEMORY && mode.gate != SelectionGate.STORAGE) return
        if (now - lastReevaluationMs < REEVALUATION_INTERVAL_MS) return
        lastReevaluationMs = now
        recompute(modelFile)
    }

    /** Publishes [config] and records it as the live shape, because that is what a kill is blamed on. */
    private fun setConfig(config: RuntimeConfig, fingerprint: String) {
        _config.value = config
        ledger.recordLive(fingerprint, config.shapeKey)
    }

    private companion object {
        const val TAG = "AdaptiveRuntime"
        const val STATE_PREFERENCES = "m0_device_state_v1"

        /** The ABIs `llama-runtime` is built for (its `abiFilters`), as the model catalogue declares them. */
        val SUPPORTED_ABIS = setOf(
            DefaultLocalModelCatalogue.ARM64_V8A,
            DefaultLocalModelCatalogue.X86_64
        )

        const val FAST_SAMPLE_MS = 5_000L
        const val IDLE_SAMPLE_MS = 30_000L
        const val REEVALUATION_INTERVAL_MS = 60_000L

        /** How long one `onTrimMemory` callback keeps counting as a current reading. */
        const val TRIM_VALID_MS = 30_000L
    }
}
