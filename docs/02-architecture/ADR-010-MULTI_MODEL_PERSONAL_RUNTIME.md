# ADR-010: Multi-model runtime for the personal edition

## Status

Partly superseded by [ADR-011](ADR-011-INFERENCE_RUNTIME_CHOICE.md), 2026-09-04. The llama.cpp half
of this decision was built and measured and still stands. The MediaPipe half is withdrawn: the
MediaPipe LLM Inference API is maintenance-only upstream and LiteRT-LM is now the recommended Android
path. Read ADR-011 before acting on anything below about MediaPipe.

Accepted 2026-09-02, as amended by ADR-011. Status checked against the code on 2026-11-10:

| Part of the decision | In the code |
|---|---|
| llama.cpp provider, GGUF import through the document picker, header check, copy to private storage | Built (`app/.../models/LocalModelManager.kt`, `:llama-runtime`) |
| One generator and one embedder selected independently, re-embedding when the embedder changes | Built (`ui/models/ModelManagerScreen.kt`, `RetrievalPipeline.rebuildSemanticIndex`) |
| Default models for the personal build | Built, then changed 2026-11-10 (owner decision): `gemma-3-1b-it-Q4_K_M.gguf` and `embeddinggemma-300M-qat-Q4_0.gguf` are no longer APK assets (two copies, ~2.3 GB installed). They live in `models/` with a `NOTICE`, are pushed by `scripts/push-models.ps1` and moved into private storage by `LocalModelManager.provisionSideloadedModels` |
| MediaPipe provider and the `.task` default | Never built. Withdrawn by ADR-011 |
| Model Registry with descriptors and the five compatibility labels | Only partly: `DefaultLocalModelCatalogue` and `ModelCompatibilityEvaluator` exist in `:intelligence` but only tests call them; the app tracks models through `LocalModelManager`, and the compatibility labels are not shown |
| Never keep generator and embedder resident together | Not met (bug B10 in `docs/KITNA_REH_GAYA.md`; see `DECISIONS.md` 4.6) |

## Context

The personal edition must be feature-complete without a purchase gate: local document ingestion,
OCR, exact-value retrieval, semantic retrieval, and grounded local answer phrasing. It must also
allow the owner to compare supported local models and import a custom `.gguf` file without turning
the rest of M0 into a model-specific application.

The original architecture correctly makes `Generator` and `Embedder` replaceable. It did not yet
define a concrete model registry or runtime boundary. Gemma's MediaPipe model package and a GGUF
file require different native runtimes: a GGUF cannot be passed to a MediaPipe task, and a
MediaPipe `.task` model cannot be passed to a GGUF runtime.

## Decision

M0 will use a single local **Model Registry** with explicit model descriptors and capability-based
selection.

| Concern | Decision |
|---|---|
| Default generator | Gemma 3 1B through the verified MediaPipe provider once its legal model asset is present. *[2026-11-10: not built. The default runs on llama.cpp as a GGUF, see ADR-011.]* |
| Default embedder | EmbeddingGemma through the verified text-embedding provider once its legal model asset is present. *[2026-11-10: it runs as a GGUF on llama.cpp, 768 dimensions, float32.]* |
| Custom generator | Import a `.gguf` through Android's document picker and run it only through the llama.cpp Android provider |
| Custom embedder | Allow only a provider that explicitly declares an embedding capability and output dimension; a generic GGUF import is never silently treated as an embedder |
| Selection | One generator and one embedder can be selected independently; their capability and compatibility states are stored locally |
| Vector migration | Changing the selected embedder keeps FTS working, marks vectors stale by model ID, then performs resumable background re-embedding |
| Memory | Never keep generator and embedder resident together; release on idle, `onStop`, and low-memory callbacks |
| Packaging | The personal release may bundle the selected default assets in one APK. Custom models remain an explicit local import; M0's personal flavour requests no Internet permission and must never download a model itself |
| Pricing | No purchase, entitlement, quota, or billing code participates in personal model selection or use |

## Compatibility policy

M0 targets Android API 26+ and supports the ABIs supplied by each runtime. It does not require a
device-specific build. Before activation it checks free storage, supported ABI, model file
integrity, Android memory class, and the model's declared context/settings. The UI reports one of:
`Ready`, `May be slow`, `Insufficient storage`, `Unsupported processor`, or `Model file invalid`.

No compatibility label is a promise that a huge model will be fast. The registry prevents an
unsupported launch and records a recoverable diagnostic if native loading fails.

## Security and answer-quality constraints

1. Exact identifiers never enter an LLM prompt as an authority. They continue to come only from
   checksum-validated entity rows and retain source provenance.
2. A generator may phrase a grounded, vague-query answer only from retrieved local evidence. It
   cannot replace the exact/lookup route.
3. Imported model files are copied into app-private model storage only after a format/header and
   size check. Original user documents remain untouched and are never copied by this mechanism.
4. A file extension alone never grants embedding capability. Selecting a new embedder visibly
   starts a resumable re-embedding operation; until it completes, M0 uses FTS rather than stale
   vectors.
5. The model catalogue does not contact a server. Licence acceptance and any restricted model
   download are external user actions, not something M0 or an agent can consent to on the user's
   behalf.

## Consequences

### Positive

- The owner can test Gemma against compatible custom GGUF generators without modifying retrieval
  or the rest of the app.
- The app can remain universal across supported Android devices while being honest about actual
  model limits.
- Future Play pricing can wrap the personal edition without changing inference contracts.

### Negative

- Two native providers must be maintained: MediaPipe for the default package and llama.cpp for
  custom GGUF generation. *[2026-11-10: only llama.cpp exists, so this cost was never paid.]*
- Model files and native libraries substantially increase APK size and test surface.
- A new embedder requires re-embedding; this cannot be an instant switch.

### Mitigation

- Keep all format/runtime knowledge inside `:intelligence`.
- Test model registry, format validation, routing, low-memory release, re-embedding state, and
  grounded-answer safeguards separately from UI tests.
- Build the personal release only when the model assets, their licences, and their cryptographic
  hashes are recorded in `LICENSE_REGISTER.md`.

## Revisit trigger

Revisit when MediaPipe adds a verified common runtime for the selected GGUF models, when the
default embedding format changes, or before any public distribution of bundled model weights.
