# M0 — System Architecture

**Status:** approved for build, partly superseded since 2026-09-04 (see the box below) · **Date:** 2026-08-31
**Depends on:** `DECISIONS.md`, `docs/00-product/PRD.md`

> **As built, checked against the code on 2026-11-10.** The diagrams and tables below are the original
> design. Where they differ from the code, the code is right and the details are in the dated notes in
> `DECISIONS.md`. The differences:
>
> | Topic in this document | What the code does |
> |---|---|
> | Navigation 3, Material 3 1.4.x | `navigation-compose` 2.8.7, `material3` 1.3.1 (`gradle/libs.versions.toml`) |
> | LLM: Gemma 3 1B INT4 `.task` through MediaPipe | Gemma 3 1B Q4_K_M GGUF through llama.cpp and JNI (ADR-011); no MediaPipe dependency |
> | Embeddings: 256-d, int8, `sqlite-vec` | 768-d float32 BLOB in `vector_meta`, scanned in Kotlin (`RetrievalPipeline.kt`); no `sqlite-vec` |
> | OCR and QR: ML Kit unbundled via Play Services | ML Kit bundled in the APK (`com.google.mlkit:text-recognition`, `barcode-scanning`), so no first-run download |
> | PDF text layer through `PdfRenderer` | PDFBox-Android reads the text layer; `PdfRenderer` renders pages for OCR |
> | Model delivery: Play Asset Delivery | Personal flavour: GGUFs as APK assets. Play flavour: no model files, no asset pack |
> | Modules | Also `:llama-runtime` (native build) and `:intelligence` has no MediaPipe glue |
> | Storage budget (~100 MB index, ~730 MB models) | Vectors are about 12x larger than shown; models are 806 MB + 278 MB; see `DECISIONS.md` 4.2 and 8.4 |

---

## 1. The shape of the system

```
┌─────────────────────────────────────────────────────────────────┐
│  UI  ·  Kotlin + Jetpack Compose + Navigation 3                 │
│  Memory tab      Chat tab       Search tab                      │
└───────────────┬─────────────────────────────────────────────────┘
                │  (ViewModels · UiState · one-way data flow)
┌───────────────▼─────────────────────────────────────────────────┐
│  DOMAIN — the stable core.  Knows nothing about models.         │
│                                                                 │
│   AskUseCase        SearchUseCase       RememberUseCase          │
│   IngestUseCase     ExportUseCase       EntitlementUseCase       │
└───────┬───────────────────────────────────────┬─────────────────┘
        │                                       │
┌───────▼──────────────────────┐   ┌────────────▼─────────────────┐
│  MEMORY LAYER  (stable)      │   │  INTELLIGENCE  (replaceable) │
│                              │   │                              │
│  SQLite (one file)           │   │  Embedder  (EmbeddingGemma)  │
│   ├ documents                │   │  Generator (Gemma 3 1B)      │
│   ├ chunks + FTS5            │   │  ModelLifecycle              │
│   ├ vectors (sqlite-vec)     │   │  DeviceTier                  │
│   ├ entities  ◄── exact IDs  │   └──────────────────────────────┘
│   ├ memories                 │
│   └ chats / messages         │   ┌──────────────────────────────┐
│                              │   │  INGEST  (stable)            │
│  Retriever (FTS5+vec+RRF)    │   │  ML Kit OCR                  │
│  EntityStore (deterministic) │   │  ML Kit Barcode              │
└──────────────────────────────┘   │  PdfRenderer / text extract  │
                                   │  EntityExtractor + checksums │
                                   └──────────────────────────────┘

  Files themselves are NEVER copied. Only content URIs + SHA-256 hashes.
```

### The one boundary that matters

Everything above the dashed line in the domain layer is **stable core**: SQLite, FTS5, the schema,
the extraction rules, the UI. These are mature, well-understood, and replacing them buys nothing.
They must not be hidden behind speculative abstractions.

Everything in **INTELLIGENCE is replaceable**: which model, which runtime, what quantization, when
it loads. This is where the field moves fastest and where we will want to change our minds.

The contract between them is deliberately tiny:

```kotlin
interface Embedder {
    val dimensions: Int          // 256
    val modelId: String          // "embeddinggemma-308m-q-256d"  ← versioned
    suspend fun embed(texts: List<String>): List<ByteArray>   // int8
    fun release()
}

interface Generator {
    val modelId: String
    suspend fun classify(query: String): Intent
    suspend fun rewrite(query: String): String
    suspend fun phrase(facts: List<Fact>, query: String): String
    fun release()
}
```

Three verbs and a release. That is the entire surface a future model swap has to satisfy.

### The coupling that is NOT the model

The dangerous dependency is not the language model — swapping it changes nothing on disk. It is
the **embedder**. Change the embedding model, and every stored vector is meaningless. Thousands of
documents must be re-embedded.

This is why `Embedder.modelId` exists and is stored on every vector row. On startup, if the
active embedder's `modelId` does not match what the vectors were written with, M0 must:

1. Keep FTS5 search fully working — it is unaffected, so the app is never dead.
2. Re-embed in the background via `WorkManager`, resumably, showing honest progress.
3. Serve hybrid results as re-embedding completes, keyword-only before that.

Never a blocking migration. Never a wipe-and-reindex without saying so.

---

## 2. Query flow — the most important diagram in the project

```
                        user types / asks
                               │
                     ┌─────────▼─────────┐
                     │  ROUTER (no LLM)  │
                     │  regex + keyword  │
                     └─────────┬─────────┘
                               │
        ┌──────────────────────┼──────────────────────┐
        │                      │                      │
   ┌────▼─────┐         ┌──────▼──────┐        ┌──────▼──────┐
   │ EXACT    │         │  LOOKUP     │        │  VAGUE      │
   │ "gst"    │         │ "my bank    │        │ "everything │
   │ "pan"    │         │  account"   │        │  about my   │
   │          │         │             │        │  business"  │
   └────┬─────┘         └──────┬──────┘        └──────┬──────┘
        │                      │                      │
   entities table         entities table          LLM loads
   direct lookup          + FTS5 confirm          ↓
        │                      │              rewrite query
        │                      │                     ↓
        │                      │              FTS5 + vector
        │                      │                     ↓
        │                      │                    RRF
        │                      │                     ↓
        │                      │              LLM phrases answer
        │                      │                     │
        └──────────────────────┴─────────────────────┘
                               │
                     ┌─────────▼─────────┐
                     │   ANSWER CARD     │
                     │  value · source   │
                     │  found/amb/none   │
                     └───────────────────┘

   ~85% of real queries exit on the LEFT branch, in under 100 ms,
   having never loaded a 529 MB model.
```

This is why "Chat is the default tab" costs nothing. Opening Chat does not load a model. Asking
"what is my GST number" does not load a model. The model loads only for the right-hand branch.

### The router

The router is deliberately dumb and deliberately not a model:

1. Normalise the query (lowercase, strip punctuation, collapse whitespace).
2. Match against a table of **entity aliases** — `gst`, `gstin`, `gst number`, `जीएसटी`, `pan`,
   `pan card`, `account`, `account number`, `khata`, `ifsc`, `upi`, `qr`… mapped to `EntityType`.
3. If exactly one entity type matches and the entity table has ≥1 row for it → **EXACT**.
4. If an entity type matches but is ambiguous, or the query has qualifiers ("old", "which
   document", "where") → **LOOKUP**.
5. Otherwise → **VAGUE**.

Aliases are data, not code, so new languages and phrasings ship without a release.

**Why not let the model classify?** Because the model costs 500+ ms of load plus inference to
answer a question a hash map answers in microseconds, and because a model that misclassifies
sends an exact-value question down a generative path. The rule "the model never touches a digit
that must be exact" is enforced structurally here, not by prompt.

---

## 3. Ingest flow

```
 user picks folders (SAF)
        │
        ▼
 enumerate → for each file: SHA-256
        │
        ├── hash already in `documents`?  ──► skip (dedup)
        │
        ▼
 WorkManager job, batched, resumable, charging+idle preferred
        │
   ┌────┴────────────────────────────────────┐
   │  per file                               │
   │   1. classify type (pdf / image / text) │
   │   2. extract text                       │
   │        pdf-text  → PdfRenderer text     │
   │        pdf-scan  → render page → OCR    │
   │        image     → ML Kit OCR           │
   │        text      → read                 │
   │   3. ML Kit Barcode → QR payloads       │
   │   4. EntityExtractor + checksums        │
   │   5. chunk text                         │
   │   6. embed chunks  (embedder loaded)    │
   │   7. write: documents, chunks, fts,     │
   │      vectors, entities, qr_codes        │
   └─────────────────────────────────────────┘
        │
        ▼
 embedder released; notification shows honest progress
```

### Ordering rule that protects the first-run experience

Steps 1–4 are **cheap and high-value**. Steps 5–6 are **expensive and lower-value**. So the
pipeline runs in two passes:

- **Pass A** over every file: text + QR + entities + FTS5 index. No embedder loaded at all.
- **Pass B** over every file: chunk + embed + vector index.

After Pass A the app is **already useful** — every exact identifier is findable, keyword search
works across everything, QRs are retrievable. Pass B only adds semantic recall for vague queries.

This means a user who imports 500 documents gets a working app in minutes rather than waiting for
the whole embedding run. It is the single most important sequencing decision in the ingest
pipeline, and it exists because the biggest UX risk in this product is the first import, not the
model size.

---

## 4. Memory management on a 4 GB device

The hard constraint. Two rules, non-negotiable:

**Rule 1 — never two models resident.**

| Phase | Loaded | Peak |
|---|---|---|
| Idle | nothing | ~0 |
| Ingest Pass A | nothing | ~0 |
| Ingest Pass B | Embedder only | ~200 MB |
| EXACT / LOOKUP query | nothing | ~0 |
| VAGUE query | Generator only | ~600 MB |

**Rule 2 — release aggressively.**

- Idle timeout: release the generator ~60 s after the last inference.
- `onTrimMemory(TRIM_MEMORY_RUNNING_LOW)` and above: release immediately.
- `onStop()` with no active job: release.

If the OS kills the process for memory on a 4 GB phone, the review says "app crashes" and the
product is dead. `ToolNeuron` — one of the reference apps — ships a dedicated `InferenceCrashDialog`,
which tells you how common this is in practice.

### Storage budget

Files are not copied, so the app's own storage is index only.

| Item | Basis (5,000 docs, ~2 pages each) | Size |
|---|---|---|
| OCR text | 10,000 pages × ~3 KB | ~30 MB |
| FTS5 index (external content) | ≈ text size | ~30 MB |
| Vectors | 30,000 chunks × 256 dims × int8 | ~8 MB |
| Entities, metadata, chats | few thousand rows | < 2 MB |
| Thumbnails (128 px, WebP) | 5,000 × ~6 KB | ~30 MB |
| **Index total** | | **~100 MB** |
| Model weights (asset packs) | Gemma 3 1B + EmbeddingGemma | ~730 MB |

The index is smaller than the models. Storage is not the constraint; RAM is.

**Vector size comes from two choices:** truncating EmbeddingGemma's output from 768 to **256
dimensions** (Matryoshka), and storing **int8** rather than float32. Together that is roughly a 12×
reduction against the naive default.

---

## 5. Technology choices and what was rejected

| Concern | Chosen | Rejected | Why |
|---|---|---|---|
| UI | Compose + Material 3 **1.4.x stable** | M3 Expressive 1.5.0-alpha | A paid product must not ship on an alpha API. Revisit when 1.5.0 is stable. |
| Navigation | Navigation 3 | Nav2 | Stable since 2025-11; `nowinandroid` has migrated and is the reference. |
| Database | **One SQLite file** | Room + separate vector DB | FTS5 and `sqlite-vec` in the same file means hybrid fusion happens in SQL, with no second store to keep consistent. |
| Keyword search | **FTS5, external content** | LIKE queries, Lucene | External-content tables avoid duplicating the text. |
| Vector search | **sqlite-vec** | ObjectBox, Chroma, a service | Same file, int8 support, no extra process. |
| Fusion | **Reciprocal Rank Fusion** | Weighted score blending | RRF needs no score normalisation between two incomparable scoring systems. |
| LLM | **Gemma 3 1B INT4**, MediaPipe LLM Inference | Gemma 3n E2B/E4B | E2B is ~1.55 GB on disk and wants ~2 GB RAM — the entire install budget for one model. |
| Embeddings | **EmbeddingGemma 308M**, 256-d, int8 | MiniLM, larger Gemma | Multilingual out of the box, which serves "global from day one" without shipping per-language models. |
| OCR | **ML Kit Text Recognition** (unbundled) | Tesseract, cloud OCR | Unbundled adds ~260 KB per script; models come via Play Services. Cloud is disqualified outright. |
| QR | **ML Kit Barcode** (unbundled) | ZXing | ~200 KB unbundled, better real-world accuracy. |
| Background work | **WorkManager** | Foreground service, JobScheduler | Survives reboot, respects Doze, resumable — exactly the first-import requirement. |
| Billing | **Play Billing, one-time** | Stripe | Stripe for in-app digital goods risks removal; Play Billing also removes the need for a login. |
| Model delivery | **Play Asset Delivery** | APK bundling, own CDN | Keeps listed install size down, ships through Play, no backend. |

### Install size budget

| Component | Size |
|---|---|
| Gemma 3 1B INT4 `.task` | ~529 MB |
| EmbeddingGemma 308M quantized | ~200 MB |
| ML Kit OCR (unbundled) | ~260 KB per script |
| ML Kit Barcode (unbundled) | ~200 KB |
| Compose app shell | ~20–30 MB |
| **Total** | **≈750–800 MB** |

Inside the ≈1 GB target with headroom. ⚠️ Every figure here is from vendor documentation and must
be re-measured on the first real build.

---

## 6. Module structure

```
:app                 Compose UI, ViewModels, navigation, DI wiring
:core:domain         Use cases, models, the Embedder/Generator interfaces. Pure Kotlin.
:core:data           SQLite, DAOs, migrations, repositories
:core:design         Theme, tokens, shared components
:feature:memory
:feature:chat
:feature:search
:ingest              SAF, OCR, PDF, QR, chunking, WorkManager jobs
:extract             Regex + checksum validators. Pure Kotlin, no Android deps.
:intelligence        Model loading, lifecycle, device tier, MediaPipe glue
:billing             Play Billing, entitlement cache
```

Two of these deserve comment.

**`:extract` is pure Kotlin with no Android dependencies.** That is deliberate: it means every
checksum rule is unit-testable on the JVM in milliseconds, with no emulator. Given that the
correctness of this module is the correctness of the product (decision 4.3), it must be the easiest
thing in the codebase to test.

**`:intelligence` is the only module allowed to know a model exists.** Nothing else may reference
MediaPipe, a file path to weights, or a token count. If a second module needs to, the abstraction
is wrong.

---

## 7. Headless-first build order

`DECISIONS.md` 9.3 requires retrieval to be proven before the UI is trusted. Concretely:

1. `:extract` + unit tests over real identifier samples. No Android, no UI.
2. `:core:data` schema + FTS5 + `sqlite-vec`, with a JVM-side fixture loader.
3. `:ingest` as a **headless harness** — point it at a folder of ~200 real documents, run, and
   emit a report against `EVAL_GOLDEN_SET.md`.
4. Only when that report is clean: `:intelligence`, then the UI.

If step 3 does not pass, no amount of Compose fixes the product. Building the UI first would mean
discovering this after the expensive work.

---

## 8. Known risks

| Risk | Severity | Mitigation |
|---|---|---|
| First import of thousands of files is slow enough that users abandon | **High** | Two-pass ingest (§3); resumable; honest progress; app useful after Pass A |
| Play refuses our storage-access model | **High** | SAF-only from the start; never request All-files access. Open question Q1. |
| OCR quality on poor phone photos of passbooks | **High** | Checksum validation rejects bad reads rather than storing them; confidence gate; "not found" over wrong |
| 4 GB device OOM-kills the process during inference | **High** | Rule 1 and Rule 2 (§4); never two models; test on a real budget device early |
| Embedder change forces a full re-embed | Medium | `modelId` on every vector; background re-embed; FTS5 keeps working throughout |
| Play Asset Delivery limits differ from what we assumed | Medium | Open question Q4; verify before designing the pack layout |
| Material 3 Expressive stabilises and our hand-rolled parts look dated | Low | Contained in `:core:design`; swap when 1.5.0 is stable |
| Gemma licence terms change for commercial use | Medium | Tracked in `LICENSE_REGISTER.md`; the Generator interface makes the model swappable |

---

## 9. What this document does not cover

Schema detail → `docs/04-memory/STORAGE_AND_DB.md`.
Extraction rules and checksums → `docs/04-memory/ENTITY_EXTRACTION_RULES.md`.
Ingest specifics → `docs/04-memory/INGESTION_AND_OCR.md`.
Ranking and fusion detail → `docs/04-memory/RETRIEVAL_SPEC.md`.
Screens → `docs/06-design/`.
Play policy → `docs/08-ops/PLAY_STORE_CONSTRAINTS.md`.
