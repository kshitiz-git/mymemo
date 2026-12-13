# M0 — Adaptive Device Architecture

**Status:** accepted (ADR-012), partly built · **Date:** 2026-09-04 · **Checked against the code:** 2026-11-10
**Depends on:** `DECISIONS.md`, `docs/02-architecture/ARCHITECTURE.md`, `docs/02-architecture/ADR-010-MULTI_MODEL_PERSONAL_RUNTIME.md`
**Companion:** `docs/04-memory/PERSONAL_MEMORY_ARCHITECTURE.md`

One application, many Android devices. The app measures the phone it is actually running on, picks
the largest configuration that phone can hold without dying, and keeps adjusting while it runs.
Stability first, then latency, then capability.

---

## 0. What this changes, and why now

The build measured on 2026-09-04 used one fixed configuration for every device: context 2048,
micro-batch 512, threads `min(8, cores)`, one bundled Gemma 3 1B Q4_K_M. On a 4-core / 2 GB emulator
that configuration reserved a 518.75 MiB compute buffer beside 762.49 MiB of weights and answered in
34–52 s. The numbers are in `DAILY_LOG.md`.

The lesson is not "the emulator is small". It is that **nothing in the app was a function of the
device**. Every constant was chosen once, by a person, for no particular phone. This document
replaces those constants with a measured profile and a budget.

---

## 1. Verified platform constraints

Every constraint below was checked against current documentation on 2026-09-04. Anything not
verified is marked. Do not extend this list from memory.

| Fact | Consequence for M0 |
|---|---|
| NNAPI is **deprecated as of Android 15**; Google directs new work to LiteRT / LiteRT-LM. NPU access is vendor-specific and not uniformly available. | Do not design an NPU path as a requirement. Treat any accelerator as an optional, probed capability. |
| The **MediaPipe LLM Inference API is maintenance-only**; LiteRT-LM (Kotlin) is the recommended Android path. `.task` is the legacy bundle; `.litertlm` is current. Gemma 3 1B ships in both; Gemma 3n E2B/E4B only in `.litertlm`. | ADR-010's MediaPipe branch is now the losing branch. See ADR-011. |
| llama.cpp's **OpenCL backend targets Qualcomm Adreno** and is verified on Snapdragon 8 Gen 3 and 8 Elite; Adreno A6x in phones is likely unsupported due to driver age. Its supported types are **Q4_0, Q8_0, MXFP4, Q6_K** (Q6_K unoptimised). | GPU offload is a probe, not an assumption — and it requires a **Q4_0** weight file. Today's bundled Q4_K_M cannot use it. |
| llama.cpp's **Vulkan backend performs poorly on Android** by the project's own discussions. | Vulkan is not on the roadmap. CPU is the default everywhere. |
| `Build.VERSION.MEDIA_PERFORMANCE_CLASS` exists from **API 30**, and returns **0** when the device declares nothing. `androidx.core:core-performance` supplies a curated value for those devices. | Use the Jetpack library, never the raw constant, and never treat 0 as "slow". |
| `ActivityManager.isLowRamDevice()` generally means **1 GB or less**. | It does **not** identify a 4 GB phone. It is a hard floor signal only. |
| `getMemoryClass()` / `getLargeMemoryClass()` bound the **Java heap**, in MB. | They do **not** bound a memory-mapped GGUF. Useful for the app's own allocations, misleading for model budgeting. Never budget a model from them. |
| `PowerManager.getCurrentThermalStatus()` and `addThermalStatusListener` exist from **API 29**; `getThermalHeadroom(forecastSeconds)` from **API 30**, where **1.0 == severe throttling**, values may exceed 1.0, and calling more than about once per second may return **NaN**. Support depends on an OEM HAL, so it is not universally present. | Poll headroom at most 1 Hz, treat NaN as "unknown", and never rely on headroom alone — pair it with the status listener. |
| Targeting **Android 15+**, `dataSync` and `mediaProcessing` foreground services are limited to **6 hours per 24 h**, shared across the app; `Service.onTimeout()` then a few seconds to `stopSelf()`, after which starting another throws `ForegroundServiceStartNotAllowedException` until the user foregrounds the app. | Indexing must be **chunked, resumable and checkpointed**. A single long service run is not a legal design. |
| WorkManager expedited work is quota-limited by App Standby Bucket; `OutOfQuotaPolicy` decides drop vs downgrade. `STOP_REASON_BACKGROUND_RESTRICTION` is observable. | Indexing runs as ordinary `WorkManager` work with `setForegroundAsync` only while the user is present. |

**Unverified and therefore not designed on:** per-device NPU throughput, GPU memory size, sustained
clock ceilings, and any OEM-specific power manager behaviour. No Android API exposes these portably.
If a number is needed, it is **benchmarked on the device**, not read from a spec.

---

## 2. Component architecture

```
┌──────────────────────────────────────────────────────────────────────────┐
│ UI  ·  Compose                                                           │
│ Chat · Memory · Search · Settings (Advanced: override the chosen config)  │
└───────────────────────────┬──────────────────────────────────────────────┘
                            │ UiState, one-way
┌───────────────────────────▼──────────────────────────────────────────────┐
│ DOMAIN — knows nothing about models or devices                           │
│ AskUseCase · RememberUseCase · SearchUseCase · IngestUseCase              │
└───────┬─────────────────────────────────────────────┬────────────────────┘
        │                                             │
┌───────▼──────────────────┐   ┌──────────────────────▼────────────────────┐
│ MEMORY LAYER             │   │ INTELLIGENCE                              │
│  ConversationStore       │   │  ┌─────────────────────────────────────┐  │
│  MemoryStore             │   │  │ AdaptiveRuntimeManager              │  │
│  SemanticIndex           │   │  │  owns the one live RuntimeConfig    │  │
│  MemoryRetriever         │   │  └───┬──────────────┬──────────────────┘  │
│  (see companion doc)     │   │      │              │                     │
└──────────────────────────┘   │  ┌───▼──────────┐ ┌─▼──────────────────┐  │
                               │  │ RuntimePolicy│ │ TelemetryMonitor   │  │
                               │  │ Engine       │ │ thermal·mem·tok/s  │  │
                               │  └───┬──────────┘ └─┬──────────────────┘  │
                               │      │              │                     │
                               │  ┌───▼──────────────▼──────────────────┐  │
                               │  │ DeviceCapabilityEngine              │  │
                               │  │  Profile · Budget · Benchmark       │  │
                               │  └───┬─────────────────────────────────┘  │
                               │      │                                    │
                               │  ┌───▼─────────────────────────────────┐  │
                               │  │ ModelCatalogue → ModelStore         │  │
                               │  └───┬─────────────────────────────────┘  │
                               │      │                                    │
                               │  ┌───▼─────────────────────────────────┐  │
                               │  │ InferencePort  (interface)          │  │
                               │  ├─────────────────────────────────────┤  │
                               │  │ LlamaCppEngine   │ LiteRtLmEngine   │  │
                               │  │ (shipping)       │ (behind the port)│  │
                               │  └─────────────────────────────────────┘  │
                               └───────────────────────────────────────────┘
```

**Responsibilities, one line each.**

| Component | Owns | Must not |
|---|---|---|
| `DeviceCapabilityEngine` | Producing a `DeviceProfile`, a `ResourceBudget`, and a persisted micro-benchmark | Decide which model to load |
| `ModelCatalogue` | The list of candidate models and their static requirements | Touch the device |
| `RuntimePolicyEngine` | Pure function `(DeviceProfile, ResourceBudget, Catalogue) → RuntimeConfig` | Perform I/O, allocate, or log |
| `AdaptiveRuntimeManager` | The single live `RuntimeConfig`, applying upgrades and downgrades | Contain selection rules |
| `TelemetryMonitor` | Sampling thermal, memory pressure, latency, tokens/s | Change configuration itself |
| `InferencePort` | `load / beginGeneration / nextToken / stop / embed / release` | Leak llama.cpp or LiteRT types upward |
| `ModelStore` | Files on disk, integrity, free-space accounting | Choose between models |

`RuntimePolicyEngine` being a pure function is the load-bearing choice: it makes every selection
rule testable on the JVM with a fabricated profile, no device, no emulator, no model file.

---

## 3. Device Capability Profile

Generated on first launch, cached in `device_profile` (SQLite), invalidated when `Build.FINGERPRINT`,
the app version, or the installed model set changes. Volatile fields are re-read, never cached.

```kotlin
data class DeviceProfile(
    // ---- static, cached ----
    val fingerprint: String,          // Build.FINGERPRINT — the cache key
    val sdkInt: Int,                  // Build.VERSION.SDK_INT
    val abis: List<String>,           // Build.SUPPORTED_ABIS
    val socManufacturer: String?,     // Build.SOC_MANUFACTURER, API 31+, else null
    val socModel: String?,            // Build.SOC_MODEL,        API 31+, else null
    val performanceClass: Int,        // androidx.core:core-performance DevicePerformance
    val cores: Int,                   // Runtime.availableProcessors() — see note
    val totalRamBytes: Long,          // ActivityManager.MemoryInfo.totalMem
    val isLowRamDevice: Boolean,      // ActivityManager.isLowRamDevice()
    val javaHeapLimitMb: Int,         // ActivityManager.getLargeMemoryClass()
    val cpuBackendVariant: String,    // which libggml-cpu-*.so ggml actually chose
    val openClUsable: Boolean,        // probed, see §3.2
    // ---- volatile, re-read on demand ----
    val availRamBytes: Long,          // ActivityManager.MemoryInfo.availMem
    val memoryLow: Boolean,           // ActivityManager.MemoryInfo.lowMemory
    val memoryThreshold: Long,        // ActivityManager.MemoryInfo.threshold
    val usableStorageBytes: Long,     // StorageManager.getAllocatableBytes(uuid)
    val thermalStatus: Int,           // PowerManager.getCurrentThermalStatus(), API 29+
    val thermalHeadroom: Float?,      // getThermalHeadroom(0), API 30+, null when NaN/absent
    val charging: Boolean,            // BatteryManager.EXTRA_PLUGGED
    val batteryPercent: Int,          // BatteryManager.BATTERY_PROPERTY_CAPACITY
    val powerSaveMode: Boolean,       // PowerManager.isPowerSaveMode()
    val backgroundRestricted: Boolean,// ActivityManager.isBackgroundRestricted()
    val standbyBucket: Int,           // UsageStatsManager.getAppStandbyBucket()
    val lastExitWasResourceKill: Boolean // see §3.3
)
```

**Deliberately absent, because no portable API supplies them:** NPU presence or throughput, GPU
memory size, core frequency, big/little topology, sustained clock ceiling. Anything of that kind that
matters is obtained by **benchmarking**, never by reading a spec.

### 3.1 Two notes that decide correctness

**`availableProcessors()` reports cores currently online, and that number moves.** Android takes
cores offline under thermal and power pressure. Sample it three times over 300 ms during profiling
and take the maximum for the static profile; re-read it when a downgrade is considered. Never cache
one reading as truth.

**`getMemoryClass()` does not bound a model.** It is the Dalvik heap ceiling. A GGUF is memory-mapped
outside the Java heap, so a phone reporting a 256 MB memory class can still hold a 1.5 GB model —
and a phone reporting a large class can still be killed for mapping one. Budget from
`MemoryInfo.totalMem` / `availMem`, never from the memory class.

### 3.2 Accelerator probing

No capability is claimed from a device name. The probe is:

```
1. Is Build.SOC_MANUFACTURER Qualcomm and is libggml-opencl.so present in the APK?   no → CPU
2. Does ggml register the OpenCL backend at load?                                     no → CPU
3. Run a 30-second budget: load the smallest catalogue model with GPU offload and
   generate 32 tokens.  Any failure, hang past budget, or tokens/s below the CPU
   measurement → mark openClUsable = false, persist against this fingerprint, never
   retry until the fingerprint changes.
4. Otherwise persist openClUsable = true with the measured tokens/s.
```

The probe runs once, in the foreground, behind an explicit "checking what your phone can do" step —
never silently at first launch on a cold device.

### 3.3 Learning from the last death

`ActivityManager.getHistoricalProcessExitReasons()` is the only honest source of "the configuration
we chose last time killed us". On startup, read the most recent record; if the reason is
`REASON_LOW_MEMORY`, or `REASON_SIGNALED` with SIGKILL while a generation was in flight, then:

- mark the previously persisted `RuntimeConfig` as **poisoned** for this fingerprint,
- select one tier below it,
- never automatically re-select the poisoned config; only an explicit user action in Advanced
  settings can clear it.

This is the difference between an app that adapts and an app that crash-loops politely.

---

## 4. Resource budget — the formulas

These are the numbers that actually decide whether the app survives. Two of the three were confirmed
against llama.cpp's own logs on 2026-09-04 rather than taken from documentation.

```
weightsBytes      = size of the GGUF file on disk            (memory-mapped)

computeBufferBytes ≈ nUbatch × vocabSize × 4                 (one logit row per micro-batch token)
                     VERIFIED: 512 × 262 144 × 4 = 512 MiB, and llama.cpp reported 518.75 MiB.
                     At nUbatch 128 it reported 129.69 MiB.  The formula holds.

kvCacheBytes      ≈ 2 × nCtx × nLayer × nKvHeads × headDim × bytesPerElement
                     nLayer / nKvHeads / headDim are read from the loaded GGUF through
                     `nativeModelGeometry` (llama_model_n_layer, llama_model_n_head_kv,
                     llama_model_n_embd / n_head, llama_vocab_n_tokens), never hardcoded.

                     THE FIRST LOAD IS A MEASUREMENT. Before any model has loaded there is
                     no geometry to read, so the budget uses KvGeometry.conservative() and a
                     262,144 vocabulary — both deliberate over-estimates, because the
                     alternative is learning the truth by being killed. After the first load
                     the real numbers replace them and the shape is selected again, costing
                     one extra load at startup, off the critical path. Measured 2026-09-05:
                     n_layer 24, n_head_kv 1, n_embd_head_k 256 — an order of magnitude less
                     KV cache than the conservative default reserves.

appOverheadBytes   = measured once at startup, after the UI is drawn and before any model
                     loads: MemoryInfo.totalMem − MemoryInfo.availMem attributable to us via
                     Debug.MemoryInfo.  Do not estimate it.
```

The gate:

```
usableBytes = min( availRamBytes − systemReserveBytes ,
                   totalRamBytes × ceilingFraction )

  systemReserveBytes = max(memoryThreshold × 2, 256 MiB)
      MemoryInfo.threshold is the level at which Android starts killing background processes.
      Staying two thresholds clear of it is what keeps M0 alive when the user opens a camera.

  ceilingFraction    = 0.45 on isLowRamDevice or totalRam < 4 GiB
                       0.55 for 4–8 GiB
                       0.65 above 8 GiB
      These three numbers are the only tuned constants in the system. They are a starting
      point to be replaced by measurement (§8), and they are recorded here so that when they
      change, it is visible that they changed.

      STATUS 2026-09-05: measured on one device only, and on it the ceiling never bound.
      A 5.79 GiB emulator (fraction 0.55, ceiling 3.18 GiB) ran Gemma 3 1B at context 4096
      and micro-batch 256 with a peak of VmHWM 1,319,968 kB = 1.26 GiB, which is 40 % of
      what it was allowed. One device cannot validate three fractions, so they stay marked
      unvalidated. What that measurement DID prove is that the conservative KV geometry was
      the inaccurate part — roughly 2.2 GB predicted against 1.26 GB actual, about 1.75x
      high. That is now read from the model instead of assumed; see below.

FITS  ⟺  weightsBytes + computeBufferBytes + kvCacheBytes + appOverheadBytes ≤ usableBytes
```

Two consequences worth stating, because both are counter-intuitive:

- **Context length is usually the cheaper lever than quantisation.** Halving `nCtx` halves the KV
  cache with no quality loss on short conversations. Going from a 4-bit to an 8-bit weight file
  *increases* memory. When memory is short, cut context first.
- **Micro-batch is nearly free to shrink.** It only changes how many tokens are prefilled per graph.
  Dropping 512 → 128 cost 389 MiB less compute buffer and no measured quality change.

---

## 5. Runtime policy engine

```
DeviceProfile ─┐
ResourceBudget ┼─→ RuntimePolicyEngine.select() ─→ RuntimeConfig
ModelCatalogue ┘        (pure, no I/O)

data class RuntimeConfig(
    val modelId: String,
    val quantisation: String,      // "Q4_0" | "Q4_K_M" | ...
    val contextTokens: Int,
    val microBatchTokens: Int,
    val threads: Int,
    val backend: Backend,          // CPU | OPENCL
    val kvCacheTokens: Int,
    val maxGenerationTokens: Int,
    val historyTurns: Int,
    val reason: String             // human-readable, shown in Advanced settings
)
```

The algorithm, in order. Each step is a filter, so the first failing gate is the reported reason.

```
1. HARD GATES     abi ∈ model.supportedAbis
                  sdkInt ≥ model.minSdk
                  usableStorageBytes ≥ model.fileSize × 1.15   (StorageManager.getAllocatableBytes)
                  model not poisoned for this fingerprint      (§3.3)

2. CANDIDATES     Order the catalogue by capability, largest first.

3. BUDGET FIT     For each candidate, walk its context ladder downward
                  (4096 → 2048 → 1024 → 512) and its micro-batch ladder (256 → 128 → 64)
                  until FITS holds (§4).  First (model, ctx, ubatch) that fits, wins.
                  If nothing fits, fall to the floor model (§7).

4. THREADS        threads = clamp(cores − 1, 2, 6)
                  −1 leaves a core for the UI thread; 6 because beyond that llama.cpp's
                  scaling on phone class CPUs is not established and unmeasured headroom
                  is not a reason to spend battery.  Replace with measurement (§8).

5. BACKEND        openClUsable AND the weight file is Q4_0/Q8_0/MXFP4 → OPENCL, else CPU.
                  A Q4_K_M file never selects OPENCL: it is not a supported type.

6. POWER OVERLAY  powerSaveMode OR batteryPercent < 15 AND not charging
                  → clamp context to 1024, threads to 2, and skip any GPU probe.

7. THERMAL OVERLAY  thermalStatus ≥ THERMAL_STATUS_MODERATE
                  → select one tier below the budget result, and record that it was thermal.
```

### 5.1 Model catalogue tiers

Sizes are the design target, not a promise; every entry is validated against the real file at import.

| Tier | Target | Typical weights | Context start | Intended device |
|---|---|---|---|---|
| `floor` | ~0.3 B, Q4_0 | ~300 MB | 1024 | 3–4 GB RAM, or any device after a resource kill |
| `small` | ~1 B, Q4_0 | ~800 MB | 2048 | 6 GB |
| `standard` | ~1 B, Q4_K_M | ~800 MB | 4096 | 8 GB |
| `large` | ~3–4 B, Q4_K_M | ~2.5 GB | 4096 | 12 GB+ |

`floor` exists so that the answer to "this phone cannot run anything" is never "the app does not
work". It is the only tier that must be present on every install.

> **As built, 2026-11-10.** There is no catalogue and no tier. `RuntimePolicyEngine.select()` takes the
> size of the one active answer GGUF and walks the context ladder (4096 down to 512) and the micro-batch
> ladder (256 down to 32) until the memory estimate fits; it returns the smallest shape and lets the
> caller fall back to retrieval-only when nothing fits (`fits()`). The shipped `RuntimeConfig` has no
> `modelId`, `quantisation`, `backend` or `kvCacheTokens` field, so algorithm steps 2 (candidates) and
> 5 (backend) and the `floor` model do not exist. Threads come from `clamp(cores - 1, 2, 6)`; the first-run
> benchmark that would replace it is not built. Code: `intelligence/.../device/RuntimePolicyEngine.kt`,
> `RuntimeConfig.kt`, `app/.../runtime/AdaptiveRuntime.kt`.

---

## 6. Runtime adaptation

Selection at launch is not enough — the phone changes while the user is holding it.

```
        ┌──────────────── every 5 s while a generation is running ────────────────┐
        │                                                                          │
   TelemetryMonitor samples:                                                        │
     thermalStatus (listener, API 29+)   memoryLow / availMem (MemoryInfo)          │
     thermalHeadroom (≤1 Hz, API 30+)    onTrimMemory level (ComponentCallbacks2)   │
     time-to-first-token, tokens/s       cores currently online                     │
        │                                                                          │
        ▼                                                                          │
   ┌─────────────────────┐                                                          │
   │ pressure score 0..3 │  0 comfortable · 1 watch · 2 reduce · 3 emergency         │
   └──────────┬──────────┘                                                          │
              │                                                                     │
   ┌──────────▼─────────────────────────────────────────────────────────┐          │
   │ 2 → REDUCE, in this order, one step per evaluation:                │          │
   │      a. history turns 4 → 2                                        │          │
   │      b. context 4096 → 2048 → 1024                                 │          │
   │      c. threads − 1 (floor 2)                                      │          │
   │      d. micro-batch 256 → 128 → 64                                 │          │
   │      e. drop one model tier  (requires reload — only between turns)│          │
   │ 3 → EMERGENCY: finish the current token, release the model,        │          │
   │      answer from retrieval only, tell the user in one line.        │          │
   │ 0 for 10 consecutive minutes → UPGRADE one step, never more than   │          │
   │      one step per 10 minutes, and never above the launch config.   │          │
   └────────────────────────────────────────────────────────────────────┘          │
              │                                                                     │
              └─────────────────────────────────────────────────────────────────────┘
```

**Hysteresis is mandatory.** Downgrade after 2 consecutive bad samples; upgrade only after 10 good
minutes. A system that reacts to a single sample oscillates, and oscillation on a model runtime means
reloading 800 MB, which is worse than either state.

**Levers a–d apply to the next turn, not the running one.** Only the emergency path interrupts a
generation in progress, because a half-answer the user did not ask to stop is a bug.

**The pressure score is derived, and each input can be missing.** `thermalHeadroom` is `null` on
devices without the HAL; `standbyBucket` needs a permission the personal build may not hold. A
missing input contributes 0, never a default of "bad" — otherwise every device without a thermal HAL
runs permanently degraded.

---

## 7. Low-end devices are the design centre

A 4 GB phone is not a degraded 12 GB phone. It is the device the app is designed for; larger phones
get more of the same thing.

```
4 GB device, cold start
   ↓  usableBytes ≈ (availRam ~1.6 GB − reserve 0.5 GB) vs (4 GB × 0.45)  →  ~1.1 GB
   ↓  floor model 300 MB + ubatch 64 (≈16 MiB) + KV at 1024 ctx + overhead  →  FITS
   ↓  threads 3, CPU backend, history 2 turns
   ↓  answer streams from the first token
```

If even `floor` does not fit — a genuinely constrained or heavily loaded device — the app does not
crash and does not pretend:

```
NO CONFIGURATION FITS
   ↓
Retrieval-only mode: exact identifier lookup + FTS keyword search still work.
They need no model at all and are already the highest-accuracy path in M0.
   ↓
The chat says once, plainly: "This phone is short on memory right now, so I am
answering from your documents only. Free some memory and I will start writing again."
   ↓
Re-evaluate on every app foreground and after any onTrimMemory recovery.
```

This is a **first-class designed state**, not an error path. It is worth stating that M0 is unusual
here: because exact identifiers are extracted and checksum-validated at ingest, retrieval-only mode
is not a crippled mode — for "what is my GSTIN" it is the *more* correct mode. The model adds
conversation, not truth.

---

## 8. Benchmarking methodology

Constants that were guessed must become constants that were measured. The benchmark is the mechanism.

**First-run micro-benchmark**, once per fingerprint, in the foreground, with a hard 45 s budget:

1. Load the `floor` model at ctx 512, ubatch 64.
2. Prefill a fixed 256-token prompt. Record **prefill tokens/s**.
3. Generate a fixed 32 tokens. Record **decode tokens/s** and **time-to-first-token**.
4. Repeat step 3 at `threads = 2, 4, cores−1` and keep the best.
5. Persist `{fingerprint, prefillTps, decodeTps, ttft, bestThreads, peakRssBytes}`.

`bestThreads` then replaces the `clamp(cores − 1, 2, 6)` guess in §5 step 4 for this device. Three
short runs cost a few seconds once, and remove the single most arbitrary constant in the system.

**Acceptance targets**, to be set from the first real device sweep, not invented here. The metric
that matters to a reader is **time-to-first-token**, because streaming makes total time much less
visible — this was demonstrated on 2026-09-04, where a 46 s answer already felt different once its
first words appeared.

**Regression harness:** the same fixed prompt set, run on each candidate build, results appended to
`docs/07-quality/BENCHMARKS.md` with device fingerprint and build SHA. A build that regresses
decode tokens/s by more than 10 % on any tracked device does not ship.

---

## 9. Failure modes

| # | Failure | Detection | Response |
|---|---|---|---|
| 1 | Chosen config OOM-kills the process | `getHistoricalProcessExitReasons()` on next launch | Poison the config, drop one tier, never auto-retry (§3.3) |
| 2 | Model file truncated or corrupt | GGUF magic + size + checksum at import and at every load | Refuse the model, mark it invalid in the catalogue, offer re-import |
| 3 | Chat template rejects the role sequence | C++ exception caught at the JNI boundary and converted | Fall back to a template-free prompt for that turn; log the model id |
| 4 | Prompt longer than the context | `addPrompt` returns false before any allocation | Drop history turns, retry once, then answer from retrieval |
| 5 | GPU probe hangs | 30 s watchdog in the probe | Kill the probe, `openClUsable = false`, persist against fingerprint |
| 6 | Thermal severe mid-generation | thermal listener | Finish the current sentence, stop, tell the user; do not silently truncate |
| 7 | Indexing killed by the 6 h `dataSync` limit | `Service.onTimeout()` / `STOP_REASON_*` | Checkpoint per chunk; resume from the last committed `chunk_id` |
| 8 | Storage fills during model import | `getAllocatableBytes()` before, `IOException` during | Delete the partial `.copying` file, report free space needed |
| 9 | Two models resident at once | Budget check before any second load | Release the embedder before the generator loads; never hold both |
| 10 | Config oscillation | Same lever moved twice within 60 s | Freeze adaptation for 10 min, keep the lower config, log it |
| 11 | Embedding dimension changes under an index | `model_id` recorded on every vector row | Never mix vectors across models; reindex, do not reinterpret |
| 12 | Device profile stale after OS upgrade | `Build.FINGERPRINT` mismatch | Discard the cached profile and re-benchmark |

Every row needs a test. Rows 1, 3, 4, 7, 9 and 11 are reachable from JVM tests with a fabricated
profile and a fake `InferencePort`; that is the payoff for making `RuntimePolicyEngine` pure.

---

## 10. Testing matrix

Thresholds below are **starting hypotheses to be replaced by measurement**, exactly as asked. They
are written down so a benchmark can prove them wrong.

| Class | RAM | Expected selection | Must be true |
|---|---|---|---|
| Floor | 3–4 GB | `floor`, ctx 1024, ubatch 64, 3 threads | No OOM across 50 turns; retrieval-only fallback reachable and correct |
| Mid-low | 6 GB | `small`, ctx 2048, ubatch 128 | Time-to-first-token under the target; survives a camera app in the background |
| Mid | 8 GB | `standard`, ctx 4096, ubatch 128 | Sustained 20-turn chat without a downgrade on a cool device |
| High | 12 GB | `large`, ctx 4096, ubatch 256 | Downgrades correctly when the device is heated deliberately |
| Very high | 16 GB+ | `large` + accelerator if probed usable | Does not sit at a low tier out of caution |

Cross-cut every class with: Android 8.1 / 12 / 14 / 15 / 16; `armeabi-v7a` rejection path;
power-save on; battery under 15 %; background-restricted app; a mid-generation OS kill.

OEM sweep — Samsung, Xiaomi/Redmi, OnePlus, Oppo, Vivo, Pixel, Motorola, Realme — because aggressive
OEM process-killers, not the Android version, are what actually ends background indexing. For each,
record: does indexing survive a screen-off hour, and does the app return without a poisoned config.

**No threshold in this table may be hardcoded in the app.** They exist to be asserted against, in
tests. The app reads its own budget.

---

## 11. Technology decisions

| Decision | Choice | Why | ADR |
|---|---|---|---|
| Primary runtime | llama.cpp via the existing JNI bridge | Already builds, already streams, already measured in this repo; GGUF is the only format the user can bring themselves | ADR-011 |
| Second runtime | LiteRT-LM behind `InferencePort`, not shipped in phase 1 | Google's forward path and the only route to `.litertlm`-only models like Gemma 3n; but unproven here and would double the native surface | ADR-011 |
| Rejected | MediaPipe LLM Inference API | Maintenance-only as of 2026 | ADR-011 |
| Rejected | NNAPI | Deprecated in Android 15 | ADR-011 |
| Rejected | Vulkan on Android | Poor reported performance in llama.cpp's own discussions | ADR-011 |
| CPU dispatch | `GGML_CPU_ALL_VARIANTS=ON` | Runtime dispatch picks DOTPROD/i8mm on capable ARM and baseline on old ARM, with no crash risk. Measured working 2026-09-04 | shipped |
| Device classing | `androidx.core:core-performance` + `MemoryInfo` + benchmark | The raw MPC constant returns 0 too often to use alone | ADR-012 |
| Config authority | One `RuntimeConfig`, produced by a pure function | Otherwise five call sites each invent their own context length | ADR-012 |

---

## 12. Implementation phases

Each phase ends in something demonstrable on a real device. No phase depends on a later one.

**Phase 1 — Make the configuration a variable.** Extract every hardcoded constant (`contextSize`,
`kMicroBatchSize`, `threadCount()`, token limits, history turns) into `RuntimeConfig`, passed from
Kotlin into the JNI layer. No behaviour change; the current values become the default config.
*Done when:* the same measured latency as today, with every constant coming from one object.

**Phase 2 — `DeviceCapabilityEngine`.** Profile, budget, persistence, `getHistoricalProcessExitReasons`
poisoning. Ship an Advanced settings screen that simply *shows* the profile and the chosen config.
*Done when:* two physically different devices show different, correct profiles.

**Phase 3 — `RuntimePolicyEngine` + catalogue tiers.** Pure selection, JVM-tested against fabricated
profiles for all five device classes. Add the `floor` model and the retrieval-only fallback state.
*Done when:* a 4 GB device selects `floor` and a 12 GB device selects a larger tier, both from the
same APK, with no user action.

**Phase 4 — `TelemetryMonitor` + adaptation.** Thermal listener, memory pressure, measured tokens/s,
the reduce/upgrade ladder with hysteresis.
*Done when:* deliberately heating a device produces a visible, logged downgrade and a later recovery.

**Phase 5 — Benchmark + accelerator probe.** First-run micro-benchmark replacing the thread guess;
OpenCL probe on Adreno behind the 30 s watchdog.
*Done when:* `bestThreads` differs from `cores − 1` on at least one real device, and the probe
correctly refuses on a device where OpenCL is present but slower than CPU.

**Phase 6 — Persistent memory.** See the companion document; it is independent of phases 2–5 and can
run in parallel by a second person.

---

## 13. Production-readiness checklist

- [ ] No context length, thread count, batch size or model id is a literal anywhere outside the catalogue
- [ ] `RuntimePolicyEngine` has a JVM test per device class, and one per hard gate
- [ ] A poisoned config is never re-selected automatically, and the test proves it
- [ ] Retrieval-only mode is reachable, correct, and reachable *back out of*
- [ ] Every model file is integrity-checked at import and at load
- [ ] Indexing is chunked and resumable, verified by killing the process mid-index
- [ ] Thermal, memory and battery inputs each degrade to "unknown" without degrading the config
- [ ] The app never holds two models resident, asserted by a peak-RSS test
- [ ] Advanced settings shows the profile, the chosen config, and the reason string
- [ ] A benchmark run exists for every device class in §10, recorded with build SHA
- [ ] `DAILY_LOG.md` records the measured before/after for each phase

---

## 14. Open decisions — these need a human call

**14.1 🔴 Adaptive model selection and "no Internet permission" are in direct conflict.**
Selecting between a `floor`, `small`, `standard` and `large` model requires those models to exist on
the device. With no Internet permission there are only two ways to get them there: bundle them in the
APK, or have the user import each one by hand. Bundling two models already produced a **1.24 GB APK
and about 2.3 GB installed**, measured on 2026-09-04. Bundling four is not shippable. The realistic
options are:

1. Bundle only `floor` (~300 MB) and let every larger tier be a user import. Adaptive selection then
   works over "whatever the user has imported", which is honest and offline, but a 12 GB phone gets
   the small model until its owner does something.
2. Give the Play flavour Internet permission strictly for model download from a pinned host, and keep
   the personal flavour offline. Two flavours to maintain, and the privacy claim needs re-wording,
   not abandoning — downloading a public model file reveals nothing about the user's documents.
3. Keep one bundled model and drop tiering; adapt only context, threads, batch and backend.

Option 3 is the smallest thing that delivers most of the benefit, because context and micro-batch
were where the measured memory actually went. Recommendation: **do 3 now, design for 1, and revisit 2
separately.** This is not a decision to take silently.

**Status 2026-11-10: the code is on option 3** (one bundled answer model, one bundled embedder, no
tiers; the personal flavour has no Internet permission). Nobody has recorded the decision.
**OPEN — needs Kshitiz:** confirm option 3 for v1, or choose 1 or 2. See `DECISIONS.md` 4.8.

**14.2 Does the `floor` model change M0's licence surface?** Every candidate model needs its licence
recorded in `docs/05-security/LICENSE_REGISTER.md` before it is bundled. Gemma terms acceptance is a
human act and cannot be performed by an agent.

**14.3 Should `entities` extraction be fixed before or after this work?** On the 2026-09-04 data set
the `entities` table held 0 rows against 10 documents, so the exact-identifier path — which is the
product's core promise and the thing retrieval-only mode depends on — produced nothing. If
retrieval-only is the safety net for low-end devices, that net has an untested hole.

---

## 15. Revisit later

- The three `ceilingFraction` constants, once ten real devices have been benchmarked.
- KV-cache prefix reuse across turns, which becomes worth its complexity once history is longer.
- KV-cache quantisation (`type_k` / `type_v`), which needs Flash Attention and was not measured.
- Whether `large` tier models are worth their load time on a phone at all, or whether the honest
  ceiling for a phone assistant is around 1–4 B.
- LiteRT-LM, once a `.litertlm`-only model is something a user actually wants.
