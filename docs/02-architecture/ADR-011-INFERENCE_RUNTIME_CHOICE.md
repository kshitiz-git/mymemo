# ADR-011 — llama.cpp is the shipping runtime; LiteRT-LM sits behind a port

**Status:** accepted · **Date:** 2026-09-04
**Supersedes the runtime half of:** `ADR-010-MULTI_MODEL_PERSONAL_RUNTIME.md`

## Context

ADR-010 (2026-09-02) planned two runtimes side by side: MediaPipe for verified default Gemma assets,
and llama.cpp for user-imported GGUF. Since then two things changed.

1. **What was built.** The llama.cpp path is not a plan any more — it is built, packaged for
   `arm64-v8a` and `x86_64`, and measured. On 2026-09-04 it streamed answers on a real emulator, with
   runtime CPU dispatch selecting `libggml-cpu-zen4.so` and the `CPU_REPACK` fast path active. The
   MediaPipe path was never built.
2. **What changed upstream.** Verified on 2026-09-04: the **MediaPipe LLM Inference API is in
   maintenance-only mode** and Google recommends migrating Android projects to **LiteRT-LM**. `.task`
   is the legacy bundle format, `.litertlm` the current one. Separately, **NNAPI was deprecated in
   Android 15**, and llama.cpp's **Vulkan backend performs poorly on Android** by the project's own
   discussions, while its **OpenCL backend targets Qualcomm Adreno** and is verified on Snapdragon
   8 Gen 3 and 8 Elite, supporting Q4_0, Q8_0, MXFP4 and Q6_K.

So ADR-010's second runtime is now the deprecated one, and its first runtime is the one that works.

## Decision

1. **llama.cpp via M0's existing JNI bridge is the shipping inference runtime**, on CPU, with
   `GGML_CPU_ALL_VARIANTS=ON` so ggml dispatches to the best instruction set at runtime.
2. **All inference goes through an `InferencePort` interface** — `load / beginGeneration /
   nextToken / stop / embed / release`. No llama.cpp type crosses it.
3. **LiteRT-LM is a future adapter behind that port**, not shipped in phase 1. It is the route to
   `.litertlm`-only models such as Gemma 3n E2B/E4B, and it is Google's supported direction.
4. **MediaPipe LLM Inference is dropped.** ADR-010's MediaPipe branch is not built.
5. **NNAPI is not used.**
6. **Vulkan is not used.**
7. **OpenCL is an optional, probed backend** on Qualcomm Adreno only, gated by a runtime benchmark
   that must beat CPU, and only for weight files in a supported type.

## Alternatives rejected

| Alternative | Why not |
|---|---|
| Ship MediaPipe as ADR-010 planned | Maintenance-only upstream. Building on it now buys a migration. |
| Ship LiteRT-LM instead of llama.cpp now | Unproven in this repo, would double the native surface, and would drop GGUF — the only format a user can bring in themselves without a converter. The measured, working thing wins the first release. |
| Ship both runtimes in phase 1 | Two native stacks, two model formats, two failure surfaces, for a benefit nobody has measured. |
| NNAPI for acceleration | Deprecated in Android 15. |
| Vulkan for acceleration | Reported poor on Android; Adreno often fails to load, Mali runs badly. |
| CPU only, no accelerator path ever | Forecloses the one accelerator route that is actually verified to work on shipping phones. |

## Consequences

**Easy now.** One native build, one model format, one bridge to debug. Users can import any
compatible GGUF. Runtime CPU dispatch already gives DOTPROD/i8mm on modern ARM with no crash risk on
old ARM, verified by the variant libraries produced on 2026-09-04.

**Costs.**
- Models available only as `.litertlm` (Gemma 3n today) are out of reach until the LiteRT-LM adapter
  exists. Accepted: no such model is required for the current product.
- The OpenCL path needs a **Q4_0** weight file. The currently bundled Gemma 3 1B is **Q4_K_M**, which
  is not a supported OpenCL type — so shipping GPU offload means shipping a second weight file, and
  that is a storage decision, not a runtime decision.
- The `InferencePort` abstraction is real work that buys nothing visible in phase 1. It is justified
  only by the LiteRT-LM option remaining open; if that option is abandoned, delete the port.

**Reversal.** Deleting the `InferencePort` interface and calling `LlamaCppEngine` directly is a
mechanical change confined to the intelligence module.
