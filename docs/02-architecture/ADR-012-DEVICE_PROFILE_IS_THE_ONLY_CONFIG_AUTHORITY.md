# ADR-012 — One measured device profile decides every runtime constant

**Status:** accepted · **Date:** 2026-09-04
**Detail:** `docs/02-architecture/ADAPTIVE_DEVICE_ARCHITECTURE.md`
**Built so far (checked against the code 2026-11-10):** `DeviceProfile`, `DeviceCapabilityEngine`, the pure
`RuntimePolicyEngine.select()` with JVM tests, `RuntimeConfig` (context, micro-batch, threads, token limits,
history, grounding limits) and `AdaptiveRuntime`, which lowers the shape on thermal and low-memory events.
The reason string is shown in Settings → Local models (`ModelManagerScreen.kt:253`). **Not built:** the
first-run benchmark (`benchmarkedThreads` is never supplied), the OpenCL probe, persistence of a poisoned
configuration (it is re-derived from the last exit reason), any caller of `considerUpgrade`, and
`RuntimeConfig` fields for model id, quantisation and backend, so decision 4 below holds only for the
numeric constants. See `docs/KITNA_REH_GAYA.md` §4.

## Context

Before this decision, every runtime constant in M0 was a literal chosen once by a person: context
2048 in two different files, micro-batch 512 in the JNI layer, `min(8, max(2, cores))` threads,
token limits of 96 and 144, six grounding facts of 900 characters each. None of them was a function
of the device.

The cost was measured on 2026-09-04. Micro-batch 512 against Gemma 3's 262,144-token vocabulary
reserved a **518.75 MiB** compute buffer beside **762.49 MiB** of weights, on an emulator with
2.4 GB of usable RAM. Answers took 34–52 s. Changing that one constant to 128 dropped the buffer to
**129.69 MiB**, and running the same APK on a 6 GB emulator dropped a generated answer from 46.0 s to
**18.0 s** — proving the constant, not the code, was the problem.

The same class of literal will keep being added by whoever writes the next feature, unless there is
one place that owns them.

## Decision

1. A **`DeviceProfile`** is generated from real Android APIs — `ActivityManager.MemoryInfo`,
   `isLowRamDevice`, `androidx.core:core-performance`, `Build.SUPPORTED_ABIS`, `Build.SOC_*`,
   `StorageManager.getAllocatableBytes`, `PowerManager` thermal APIs, `BatteryManager`,
   `getHistoricalProcessExitReasons` — and cached against `Build.FINGERPRINT`.
2. A **`ResourceBudget`** is computed from that profile with the explicit formulas in the companion
   document, including the verified `computeBuffer ≈ nUbatch × vocabSize × 4`.
3. A **`RuntimePolicyEngine.select()`** — a **pure function**, no I/O — turns
   `(profile, budget, catalogue)` into a single **`RuntimeConfig`**.
4. **`RuntimeConfig` is the only source of** context length, micro-batch, thread count, token limit,
   history depth, model id, quantisation and backend. No literal for any of these may exist anywhere
   else, including in C++.
5. Numbers that no Android API supplies — best thread count, whether OpenCL beats CPU — are
   **benchmarked on the device once** and persisted, never guessed and never read off a spec sheet.
6. A configuration that preceded a resource kill is **poisoned** for that fingerprint and is never
   re-selected automatically.

## Alternatives rejected

| Alternative | Why not |
|---|---|
| A RAM-threshold table (`≥8 GB → config B`) | The user asked for exactly this not to happen, and the measurement agrees: the binding constraint was *available* memory and a vocabulary-sized buffer, neither of which a RAM tier captures. |
| Let the user pick model, context and threads in Settings | Nobody knows what a micro-batch is. It stays available in Advanced settings as an override, not as the mechanism. |
| Read `getMemoryClass()` and budget from it | It bounds the **Java heap**. A GGUF is memory-mapped outside it. Budgeting a model from it is wrong in both directions. |
| Keep per-call-site constants but tune them better | This is the status quo that produced a 518.75 MiB buffer nobody noticed for days. |
| Make the policy engine a service that reads the device itself | Then it cannot be tested without a device. Purity is the point. |

## Consequences

**Easy now.** Every device class is a JVM test with a fabricated profile — no emulator, no model
file, no device farm needed to prove the selection rules. Adding a device signal means adding a
field, not rewriting call sites. A support question becomes readable: Advanced settings prints the
profile, the config, and the reason string that produced it.

**Costs.**
- A real indirection: reading a config object instead of a constant, including across the JNI
  boundary, which means passing more parameters into native code.
- The three `ceilingFraction` constants (0.45 / 0.55 / 0.65) are still guesses. They are written in
  one place and marked as such, so replacing them with measured values is a one-line change — but
  until the device sweep happens, the system is honest rather than correct.
- Profile caching adds an invalidation bug surface. Mitigated by keying on `Build.FINGERPRINT` plus
  app version, and by re-reading every volatile field on demand.

**Reversal.** Delete `RuntimePolicyEngine` and hardcode the default `RuntimeConfig`. The rest of the
architecture keeps working, because everything already reads the config object.
