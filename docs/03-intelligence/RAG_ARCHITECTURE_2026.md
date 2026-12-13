# M0 local folder RAG: architecture and evidence (2026-11-11)

Scope: the user selects a folder on an Android phone; M0 parses, indexes and embeds it on the device, then
answers questions from those files with citations. Nothing leaves the phone.

Target phone for every estimate: OnePlus Nord CE4, **Snapdragon 7 Gen 3** (`ro.soc.model` = `SM7550`,
`ro.board.platform` = `crow`, read with adb on 2026-11-11), 4 x 1.8 GHz + 3 x 2.4 GHz + 1 x 2.63 GHz,
8 GB LPDDR4X, UFS 3.1.

Labels used on every number:
- **[M]** measured by a named third party or by us on the phone.
- **[C]** vendor or author claim, not reproduced.
- **[E]** our estimate, not measured.
- **[R]** read from M0 code on 2026-11-11.

Companion files: `RAG_PLAN.md` (what was built on 2026-11-10), `docs/KITNA_REH_GAYA.md` (open items).
Raw research notes with every source URL were written by six research agents on 2026-11-11; the sources
that carry a decision are repeated here.

---

## 0. Answer in one screen

| Layer | Pick | Status today | Change |
|---|---|---|---|
| Parser | PDFBox text layer + ML Kit OCR per page, OOXML SAX, add jsoup (HTML), MD, CSV | PDF/TXT/images/Office only; Latin OCR only | add formats, Devanagari OCR, per-page routing |
| Chunking | 400 chars, 80 overlap, sentence breaks, **template header** (file, folder, type, date, title) | 400/80, no header | add header (one re-embed) |
| Embedder | EmbeddingGemma 300M Q4_0 with task prompts | ✅ built 2026-11-10 | EmbeddingGemma 2 optional; Harrier only if it wins an A/B |
| Store | SQLite: float32 vectors as truth + derived int8 matrix; FTS5 BM25 | platform SQLite, FTS4 (no BM25), Kotlin float scan | bundled SQLite with FTS5; int8 NEON scan |
| Retrieval | hybrid BM25 + cosine, weighted fusion, max 3 chunks per file, ±1 neighbour expansion | RRF k=60, no neighbours | weighted fusion, neighbours |
| Abstention | fused-score threshold: below it, answer "not in your files" without the LLM | LLM decides via `NOT_IN_FILES` | add threshold |
| Structured questions | "Talk to Data": fixed SQL over extracted dates/amounts/types | none | add for count/sum/latest questions |
| Reranker | none now; Horizon-Labs multilingual-reranker-small (141M) behind an eval gate | none | later |
| LLM | Gemma 3 1B Q4_K_M on 4 performance cores, prompt ~600 tokens, KV reuse | ✅ 1B on perf cores; prompt up to ~1,500 tokens | shrink prompt, KV reuse; benchmark Gemma 4 E2B GPU, Qwen3.5 2B |
| Indexing | phase 0 enumerate (~5 s), phase 1 text + FTS (75 s deadline), phase 2 OCR + embed in background | serial Pass A; embedding in `applicationScope`; Pass B worker is a stub | phased indexing, real embed worker, one model slot |
| Google OKF | not adopted | n/a | borrow only "per-document card" and "folder index" ideas |

Cost: zero per query and per document; no API, no server. Cloud would be faster but sends the files out,
which breaks M0's promise.

---

## 1. Folder permission and initial indexing (time-boxed)

**Permission.** Storage Access Framework tree URI (`ACTION_OPEN_DOCUMENT_TREE`) with
`takePersistableUriPermission`. Listing uses `DocumentsContract` child queries [R] (`SafTreeEnumerator.kt`,
rewritten 2026-11-10). No `MANAGE_EXTERNAL_STORAGE`.

**What can finish in 30 / 60 / 90 seconds on the Nord CE4** [E, research agent 6, scaled from flagship
numbers; nothing below is measured on this phone yet]:

| Work | Rate [E] | In 30 s | In 90 s |
|---|---|---|---|
| Enumerate 1,000 files (name, size, mtime, type) | 1-5 s total | all | all |
| Text layer of TXT / Office / text PDF | ~10-30 docs/s, 3 parallel | ~300-600 docs | all text docs |
| ML Kit OCR, 2048 px page | 0.3-1.0 s/page | ~30-90 pages | ~100-250 pages |
| EmbeddingGemma, ~128-token chunk, 4 big cores | 3-7 chunks/s | ~100-200 chunks | ~300-600 chunks |

So "1,000 documents fully ready in 90 s" is not possible on this phone. A full first index of 1,000 mixed
documents (400 photos, 250 text PDFs, 100 scanned PDFs x 10 pages, 250 Office/TXT) is **45-90 min** [E]:
OCR 20-35 min plus embedding 25-55 min. What is possible inside 90 s is **keyword search over every
text-layer document** plus OCR of the newest images. Semantic search fills in afterwards.

**Hard limits** (some exist [R], some proposed):

| Limit | Value | Where |
|---|---|---|
| File size | 50 MB | `DocumentScanner.kt:9` [R] |
| Plain text read | 1 MiB | `DocumentScanner.kt:10` [R] |
| OOXML zip entry | 10 MB | `OfficeExtractionHelper.kt:26` [R] |
| PDF pages | 50 now; proposal: no page cap for text layers, 20 OCR pages per file per run, rest on charger | `PdfExtractionHelper.kt:20` [R] |
| Image size for OCR | scale to 2048 px; skip images under 200 x 200 px (icons) | `ImageOcrHelper.kt:7` [R]; skip rule proposed |
| Phase 1 deadline | 75 s wall clock, then hand over to background | proposed |
| Background slice | under 9 min per WorkManager run, chained | proposed (stays under the 10 min job limit) |

---

## 2. Background parsing and pre-indexing

### Android rules that bound the design (checked 2026-11-11)

- `dataSync` foreground service: **6 h per 24 h** at targetSdk ≥ 35; `onTimeout` must stop the service;
  the timer resets when the user opens the app.
  https://developer.android.com/develop/background-work/services/fgs/timeout
- Android 16: job quotas now also apply while an FGS runs. Expedited: 30 min/24 h in the active bucket,
  down to 5 min/24 h when restricted. **While charging there is no quota.**
  https://developer.android.com/about/versions/16/behavior-changes-all
- Cached apps are frozen about 10 s after going to the background (API 34+); a job or an FGS unfreezes them.
  https://source.android.com/docs/core/perf/cached-apps-freezer
  We saw this on 2026-11-10 [M]: the embedding rebuild stopped while M0 was in the background and only
  finished after the app was reopened ("Semantic index rebuilt successfully: 20 chunks indexed").

### M0 today [R]

- Pass A (extract + FTS) is serial, batch 20, oldest first (`IngestionWorker.kt:98-107, 356, 612`).
- Every file is SHA-hashed before extraction, then read again (`IngestionWorker.kt:88, 267-269`).
- **The Pass B worker is a stub.** It waits for charging + idle, then only records "model unavailable"
  (`PassBModelAvailabilityWorker.kt:13-14, 43-47`).
- **Real embedding runs in `applicationScope`** (`RetrievalPipeline.rebuildSemanticIndex()`, fired from
  `M0Application.kt:148-172`): no WorkManager, no FGS, one insert per chunk. This is why the freezer kills it.
- Incremental sync works: size+mtime skip, replaced versions soft-deleted after Pass A, missing files
  removed only after a complete listing with no transient failure (built 2026-11-10, commit 1ec315b).

### Target design: three phases

```mermaid
flowchart LR
  P0["Phase 0, ~5 s<br/>enumerate, write rows,<br/>priority score"] --> P1["Phase 1, 75 s deadline<br/>3 parallel extractors,<br/>text layers into FTS,<br/>newest images OCR"]
  P1 --> P2a["Phase 2a, FGS<br/>remaining OCR,<br/>newest first"]
  P2a --> P2b["Phase 2b, WorkManager<br/>embed chunks,<br/>charging or idle, <9 min slices"]
  Q["User asks a question"] -. pauses .-> P2b
```

1. **Phase 0 (~5 s).** Enumerate; write one row per file (uri, size, mtime, type) with a priority:
   newest first, text types before images. No hashing here.
2. **Phase 1 (75 s deadline, user sees progress).** Three extractor coroutines on TXT/Office/PDF text
   layers, one small transaction per file into `chunks` + FTS. Keyword search works as soon as the first
   file commits. Remaining time: OCR the newest images. No PDF OCR in phase 1.
3. **Phase 2a (background FGS, started while the app is visible).** Drain OCR: images, then scanned PDF
   pages, newest first, 20 OCR pages per file per run.
4. **Phase 2b (a real Pass B `CoroutineWorker`).** Embeds chunks. Runs in slices under 9 min, chained;
   commits every 32-64 chunks in one transaction; sets `pass_b_done_at` per document, not for all at the
   end. Embeds the first ~40 chunks of every document before the long tails, so every file becomes
   semantically findable early. Preferred constraint: charging or device idle; also allowed while the app
   is open.
5. **Resume.** Everything keys on rows in SQLite: a document without `pass_a_done_at` is re-extracted; a
   chunk without a `vector_meta` row for the current `indexKey` is re-embedded. A crash loses at most one
   transaction.
6. **No reprocessing.** Size+mtime skip stays. SHA is computed while streaming the file for extraction (one
   read instead of two) and used for dedup afterwards. Vectors are keyed by `Embedder.indexKey`, so only a
   model or prompt change forces a re-embed.

### Concurrency and memory

- 2-3 extract/OCR workers; **one** embedder at 4 threads. Never OCR and embed at the same time: same big
  cores, same RAM.
- **One model slot** with two states: INDEXING (embedder resident) and ANSWERING (generator resident). A
  question pauses indexing at the next chunk boundary, frees the embedder, loads the generator.
- Batch several chunks per `llama_decode`, sorted by length: +10-30 % throughput [E].
- Memory guard already exists: `AdaptiveRuntime` drops to retrieval-only when free RAM is low, rechecked
  every 60 s [R].

---

## 3. "Google OKF": what it is and whether M0 should use it

**Identified, not guessed.** OKF = **Open Knowledge Format**, Google Cloud Data Cloud team, blog dated
13 Jun 2026; spec now v0.2.
- Blog: https://cloud.google.com/blog/products/data-analytics/how-the-open-knowledge-format-can-improve-data-sharing
- Spec: https://github.com/GoogleCloudPlatform/open-knowledge-format/blob/main/SPEC.md

Name collisions checked: Open Knowledge Foundation (open-data non-profit) and Open Knowledge Network (US AI
roadmap) are unrelated. No Google product called "KAF" was found.

| Question | Answer (source) |
|---|---|
| What is it? | A **file format**: a folder of markdown files with YAML frontmatter, one concept per file, optional `index.md` and `log.md`. Only `type` is required. (SPEC.md) |
| Is it RAG? | No. Retrieval is a stated non-goal: "Prescribing storage, serving, or query infrastructure". (SPEC.md) |
| Where does it sit in Google's stack? | Knowledge Catalog (formerly Dataplex Universal Catalog) ingests OKF bundles and serves them to agents. The reference producer agent needs BigQuery + Gemini. (OKF blog; Google Cloud blog 5 Nov 2026) |
| Origin | Karpathy's "LLM Wiki" gist, 3-4 Apr 2026. Karpathy's own limit: about 100 sources / hundreds of pages, then add a search tool. https://gist.github.com/karpathy/442a6bf555914893e9891c11519de94f |
| Is it faster or more accurate? | Google published **no benchmark** for OKF. The "RAG killer" and "70x fewer tokens" lines have no primary source. |
| Independent test | dantelearn.com, 24 Oct 2026 [M, small]: Claude Haiku, 78 files, 18 questions. Easy questions: both 10/10. Hard questions: OKF 24/24, plain RAG 15/24. Cost: OKF ~40,100 input tokens per query vs RAG ~6,200; one query took 80 tool calls and >200k tokens. A hybrid scored 34/34. https://dantelearn.com/blog/en/posts/2026/10/okf-vs-rag-same-questions |
| Second test | arXiv 2605.18490 [M, small]: LLM wiki used ~21x the tokens of vector RAG per query; better at cross-paper synthesis. https://arxiv.org/abs/2605.18490 |

**Verdict for M0: do not adopt OKF.**
1. Someone must write the wiki pages. The producer is a large LLM in every test; Gemma 3 1B writing a page
   per file on this phone is slow and its quality is unmeasured.
2. Reading the wiki needs a tool-using agent and ~40k tokens per question. M0's 1B model has a 2-4k
   working context on this phone.
3. A phone folder holds thousands of files; Karpathy's limit is about 100.

**Borrow two cheap ideas instead** (no LLM needed):
- a **per-document card** (file name, type, date, first heading, size, page count) stored in FTS and used
  as the template header for every chunk;
- a **deterministic folder summary** (counts by type and month) for "what is in my files" questions.

Related Google work worth taking: **Sufficient Context** (arXiv 2411.06037, ICLR 2025) [M]. Gemma's
wrong-answer rate went from 10.2 % with no context to **66.1 % with insufficient context**. Small models
hallucinate when retrieval is weak, so M0 should abstain on a score threshold before calling the LLM.
https://research.google/blog/deeper-insights-into-retrieval-augmented-generation-the-role-of-sufficient-context/

Google's Agentic RAG (5 Jun 2026, "up to 34 %" over vanilla RAG [C]) and Gemini File Search (6 Nov 2025)
are cloud-only and send files off the device. Not usable.

### Comparison asked for: traditional RAG vs modern hybrid RAG vs Google OKF

| | Traditional vector RAG | Modern hybrid RAG (recommended) | Google OKF / LLM wiki |
|---|---|---|---|
| What it is | embed chunks, cosine top-k, LLM answers | BM25 + vectors, fused, filtered, abstains when weak, cites | LLM-written markdown pages; an agent navigates them |
| Index cost | 1 embedding per chunk | same + FTS (cheap) | 1 large-LLM call per document, rewritten on change |
| Query cost | ~1-6k tokens | ~0.6-1.5k tokens on M0 | ~40k tokens, many tool calls [M, dantelearn] |
| Single-fact questions | good | good; better on names, IDs, numbers (BM25) | good |
| Count / compare-all questions | weak | weak unless paired with SQL ("Talk to Data") | strong [M, dantelearn] |
| Scale | 100k+ chunks | 100k+ chunks | ~100 sources (Karpathy) |
| Runs on a mid-range phone | yes | yes | no (needs a large LLM to build and read) |
| Freshness | per-file re-embed | per-file re-embed | page rewrite per change |
| Fit for M0 | baseline | **pick** | no |

---

## 4. RAG architectures compared

Two facts drive every verdict:
1. A 1B model on a phone is **prefill-bound**. Pocket RAG (Gemma 3 1B, Galaxy S23 Ultra): time to first
   token 3.7 s [M, arXiv 2602.13229]. SmartRAG (Qwen3 1.7B, OnePlus 15): median 36.9 s [M, arXiv 2607.14661].
   M0 on the Nord CE4 took **3 min 20 s** for one answer on 2026-11-10 [M, our phone, before the
   performance-core fix]. Any extra LLM call per query, or per chunk at index time, costs seconds to hours.
2. Personal-file questions are mostly single-fact lookups, where plain RAG matches or beats graph and
   hierarchical methods (below).

| Technique | Measured effect (source) | Phone cost | Verdict |
|---|---|---|---|
| Vector RAG | beats GraphRAG on single-hop: NQ F1 64.78 vs 63.01 [M, 2502.11371] | ms | have |
| Hybrid BM25 + dense | +4.0 to +4.6 nDCG@10 over BM25 alone [M, Hybrid-RAG-Eval repo]; BM25 wins IndicQA-Retrieval 74.0 vs BGE-M3 69.9 [M, 2408.09437]; Gemma 3 1B accuracy 77.0 → 89.5 with 0.6 cosine + 0.4 lexical [M, 2602.13229] | SQL + scan | **have; tune** |
| Weighted (convex) fusion vs RRF | convex beat RRF on every set, e.g. FiQA .496 vs .464 [M, 2210.11934, 2022] | free | **now** |
| Template headers (file, folder, type, date, title) | MRR@5 .374 → .463 (+23.8 %), 1,600 queries, zero LLM [M, 2608.00824, one corpus] | one re-embed | **now** |
| Small-to-big / neighbour expansion | small-to-big 65 % judge win, +0.2 s [M, 2511.18177, 50 Q]; 64-128-token chunks suit factoid answers [M, 2505.21700] | SQL lookups, some prefill | **now** |
| Score-threshold abstention | Sufficient Context: Gemma wrong answers 10.2 % → 66.1 % with insufficient context [M, 2411.06037] | free | **now** |
| Trim chunks to matching sentences | MobileRAG: input −31 to −42 %, TTFT 1.18-1.41x faster, no accuracy loss [M, 2507.01079] | free | now |
| Cross-encoder rerank | +2.5 nDCG@10 (300M ELECTRA) [M, 2601.07711]; MiniLM added nothing over a strong hybrid [M, Hybrid-RAG-Eval] | 0.9-1.8 s for 20 pairs [E] | later, behind eval |
| Late chunking | nDCG@10 23.5 → 30.0 on NFCorpus (authors) [M, 2409.04701]; independent results mixed [M, 2504.19754]; EmbeddingGemma fit not tested | index only | later, A/B |
| ColBERT / late interaction | small English models strong (answerai-colbert-small BEIR 53.79); no phone-size Hindi model with a commercial licence | ~16x storage | later, English only |
| Contextual Retrieval (LLM per chunk) | failure@20 −35 % to −67 % [C, Anthropic, Sep 2024, Claude Haiku]; small models "performed worse" [M, 2504.19754] | ~19k chunks x ~60 tokens = 12-30 h [E] | never; template headers give the cheap half |
| GraphRAG (Microsoft) | global queries win 72-83 % [M, 2404.16130, LLM judge]; independent: NQ F1 54.48 vs RAG 64.78, build 5,560-7,702 s vs 135 s [M, 2502.11371] | LLM per chunk at index | never |
| LightRAG / LazyGraphRAG | fact retrieval 58.62 vs RAG 58.76 [M, 2506.05690] | LLM per chunk / per query | never / later |
| RAPTOR / hierarchical | authors +2.7 F1 [M, 2401.18059]; independent NQ F1 60.04 vs 64.78, 4x tokens [M, 2502.11371] | LLM per cluster | never |
| Agentic RAG | +2.8 nDCG@10 at 3.3x tokens, 1.5x time [M, 2601.07711] | multi-call loops | never |
| CRAG / Self-RAG | CRAG +7.0 PopQA with a 0.77B evaluator [M, 2401.15884]; Self-RAG needs a fine-tuned 7B | extra model | never; reuse as score threshold |
| HyDE / query rewrite | Gemma 3 1B + HyDE: +43 % latency, invented personal facts in 10/10 [M, 2506.21568, n=10] | LLM per query | never |
| Long context instead of RAG | GPT-4o 99.3 → 69.7 at 32K [M, 2502.05167] | 1,000 docs ≫ context | never |
| KG from LLM triples | NQ F1 34.28 vs RAG 64.78 [M, 2502.11371] | LLM per chunk | never |

Ranked by gain per unit of phone cost: (1) fix the hybrid (FTS5 + Devanagari tokens + weighted fusion),
(2) template headers, (3) neighbour expansion with dedup, (4) score-threshold abstention and sentence
trimming, (5) a small reranker only if the eval set shows a gain.

**Gap:** nearly every number above is English. None runs Hindi personal documents through a 1B generator.
That is why the eval set (section 10, step 1) comes before any of these changes.

### NeuraMonks article (checked 2026-11-11)

https://www.neuramonks.com/blog/standard-rag-is-dead-heres-whats-replacing-it-in-2026 is a vendor post with
no sourced numbers. One idea is worth taking: **"Talk to Data"**. For questions like "how many bills in
March", "total spent at the pharmacy", "latest lab report", M0 should run fixed SQL over fields extracted at
index time (dates, amounts, document type), not ask the LLM to count chunks. RAG fails exactly these
questions (dantelearn: counting and compare-all were RAG's misses). Its graph and agentic RAG suggestions are
rejected for the phone for the reasons in the table.

---

## 5. Embedding models

Sources fetched 2026-11-11. V = vendor-reported. The MTEB leaderboard page could not be fetched, so scores
come from model cards and papers.

| Model | Params / dims / context | MMTEB mean | Hindi evidence | Local file | Licence |
|---|---|---|---|---|---|
| **EmbeddingGemma 300M (in use)** | ~300M / 768, MRL 512-128 / 2K | 61.15 V; Q4_0 60.62 | XTREME-UP Hindi MRR@10 63.19 vs BGE-M3 35.1 V; Indic MTEB retrieval mean 80.65 [M, 2608.05785] | Q4_0 278 MB | Gemma Terms |
| EmbeddingGemma 2 text (2026-10-06) | 270M / 768, MRL / 8K | 61.36 V | MSEB Hindi 65.27 V, no baselines | Q4 176 MB, 191 MB peak on Pixel [C] | Apache 2.0 |
| Microsoft Harrier-oss-v1 270M (2026-04-07) | 270M / 640 / 32K | 66.5 V | Indic retrieval mean 80.97 [M], i.e. a tie with EmbeddingGemma; 78 % zero-shot on MMTEB (contamination flag) [M, supermemory.ai 2026-10-16] | Q8 300 MB, third-party GGUF | MIT |
| Qwen3-Embedding 0.6B | 596M / 1024 / 32K | 64.33 | XTREME-UP Hindi 18.1 | Q4 ~396 MB | Apache 2.0 |
| IBM Granite R2 311M / 97M (2026-04-29) | 768 / 384, 32K | retrieval 65.2 / 60.3 V | Hindi-BEIR 51.77 / 47.09 | 97M: Q8 115 MB | Apache 2.0 |
| BGE-M3 | 568M / 1024 / 8K | 59.56 | MIRACL-hi 59.5 dense | ~2.2 GB | MIT |
| multilingual-E5 base / large | 278M / 560M, 512 ctx | 57.12 / 63.22 | MIRACL-hi 62.0 (large) | n/a | MIT |
| Jina v5 nano / small | 239M / 677M | 65.5 / 67.7 V | n/a | GGUF | **CC BY-NC** (cannot ship) |
| Nomic v2 MoE | 475M / 768 / **512 ctx** | n/a | n/a | community GGUF | Apache 2.0 |
| Voyage-4-nano | ~0.3B / 2048 | none published | n/a | GGUF | Apache 2.0 |
| Gemini Embedding 2 / Cohere Embed 5 / Voyage 4 | API | 69.9 V (Gemini) | n/a | cloud | $0.02-0.20 per 1M tokens; files leave the phone |

Speed on a phone CPU: **not measured for any candidate.** Nearest anchors: EmbeddingGemma on S25 Ultra CPU,
4 threads, 66 ms at 256 tokens [M, LiteRT card]; estimate for SD 7 Gen 3 is ~150 ms per 128-token chunk
[E]. llama.cpp before PR #30445 (merged 2026-10-13) computed the LM head for pooled embeddings and ran
several times slower; check M0's llama.cpp commit (open item).

**Decision.** Keep the EmbeddingGemma family. It has the best published Hindi number among models that fit
beside a 1B generator. EmbeddingGemma 2 is a free size win (176 MB vs 278 MB, Apache 2.0) but forces a full
re-embed and is 5 weeks old; take it together with the template-header re-embed so the cost is paid once.
Switch to Harrier only if it beats EmbeddingGemma by ≥ 3 points recall@5 on the Hindi slice of M0's own eval
set. Vectors already carry `indexKey` (model + prompt version), so a new model builds in the background and
swaps in.

---

## 6. Parsing and extraction

### What M0 does today [R]

| Format | Path | Gap |
|---|---|---|
| PDF | PDFBox-Android 2.0.27 text per page; OCR only if the page text is blank | 50-page cap is silent; misses scans with a stray text layer; Hindi legacy fonts (Kruti Dev, no ToUnicode) give junk |
| Images | ML Kit text recognition, **Latin only** | Hindi photos give nothing |
| DOCX / XLSX / PPTX | SAX reader | no headings or tables; XLSX drops blank cells so columns shift; no sheet names |
| `.doc / .xls / .ppt` | mapped to OOXML, read as ZIP | binary files come out empty |
| MD / HTML / CSV | rejected as unsupported | add |

### Tools judged for Android

| Tool | Runs on Android? | Speed / quality | Licence | Use? |
|---|---|---|---|---|
| Docling (Granite-Docling 258M) | LiteRT port | **35.4 s per page** on Galaxy S26 [M, HF card] | MIT/Apache | no |
| Marker, Unstructured, MarkItDown | Python/desktop only | Marker 90.7 s/page CPU [M, docling.org] | mixed | no |
| Apache Tika | broken on Android since 1.10 (needs AWT) | n/a | Apache | no |
| MuPDF / PyMuPDF | Android lib exists | fast | **AGPL-3** or paid | no |
| PDFium | prebuilt arm64 .so 3.37 MB | fast; needs own JNI for text | Apache | later, if PDFBox is too slow on big files |
| PDFBox-Android | in use | last release Jan 2023; 2-4 min load for 10 MB+ files reported | Apache | keep for now |
| `PdfRenderer` | yes (render); text API only on API 35 | platform | platform | keep for OCR renders |
| jsoup | yes, ~445 KB | HTML to text | MIT | **add** |
| ML Kit v2 Devanagari | yes, `text-recognition-devanagari:16.0.1` | Hindi, Marathi, Nepali; no latency published | ML Kit ToS | **add** |
| PaddleOCR PP-OCRv5 | via ONNX Runtime Mobile | Devanagari rec acc 84.96 [C] | Apache | fallback only |
| Tesseract4Android | yes | Hindi fast model 1.1 MB | Apache | fallback only |

Native libraries must be 16 KB page-aligned; Play blocks non-aligned updates from 2027-02-01.
https://developer.android.com/guide/practices/page-sizes

### Routing (deterministic, no LLM, no VLM)

```
sniff extension + magic bytes (not the provider's MIME); detect charset/BOM
MD / HTML / CSV / OOXML -> structure-aware text: heading path as chunk prefix, table rows as "Header: value"
PDF, per page:
  text = text layer
  OCR if non-whitespace chars < ~25
  OCR if garbled: U+FFFD or private-use chars > 5 %
  OCR if one image covers > 50 % of the page and text < ~200 chars
  else keep the text layer
  phase 1 indexes text pages; OCR pages are queued for phase 2a
script choice: Devanagari recogniser if the text layer, file name or earlier pages show Devanagari, else Latin;
  low confidence -> run both, keep the higher
budget: cap OCR pages per run (not total pages), store a resume cursor
```
Thresholds are heuristics, to be tuned on the eval files.

---

## 7. Reranking (two-stage retrieval)

| Candidate | Params | Hindi | Est. 20 pairs on Nord CE4 [E] | Licence | Verdict |
|---|---|---|---|---|---|
| **Horizon-Labs multilingual-reranker-small** (mmBERT-small, v1.2 2026-10-20) | 141M, Q8 164 MB | MIRACL-hi 0.692 vs 0.743 for bge-v2-m3 (vendor, 60 queries) | **1.8 s** (1.2-3.5) | Apache | first to test |
| mmarco-mMiniLMv2-L12-H384 | 118M | trained on machine-translated Hindi; no Hindi score | 0.9 s | Apache | fallback |
| ms-marco-MiniLM-L6-v2 | 22.7M | English only | 0.4 s | Apache | English only |
| bge-reranker-v2-m3 | 568M | MIRACL-hi 0.743 | 7.6 s (3.04 s measured on a 4-thread arm64 server) | Apache | too slow |
| Qwen3-Reranker-0.6B | 0.6B | multilingual | 17 s (9.77 s measured on the same server) | Apache | too slow |
| jina-reranker v2 / v3 | 278M / 0.6B | multilingual | 2.5 s / 17 s | **CC BY-NC** | cannot ship |
| Gemma 3 1B as reranker | 1B | | ~25 s; Llama 3.2 1B RankGPT nDCG 47 vs MiniLM 71 [M, 2508.16757] | | no |
| Cohere / Voyage rerank | API | | | cloud | no (offline promise) |

Evidence that reranking helps end to end is mixed: +5.9 recall@5 with bge-v2-m3 over 20 candidates, but 87 of
300 queries got worse [M, jacar.es 2026-10-28]; a MiniLM reranker reduced precision on CORD-19 [M,
2608.03860]; one write-up suggests skipping it below ~2,000 chunks.

**Plan:** fused top 20 → reranker → top 4 to Gemma, final order = fusion of dense, FTS and reranker ranks so a
bad reranker cannot override retrieval. Load it, rerank, free it, then load the generator. Ship only if
recall@4 rises ≥ 3 points on M0's eval set. Cutting 6 chunks to 4 saves ~1.5 s prefill [E], so net latency is
about flat.

---

## 8. Local storage and vector index

| Option | Android status (2026-11-11) | Verdict |
|---|---|---|
| Platform SQLite | FTS3/FTS4 only, no extensions (AOSP `Android.bp` sets `SQLITE_OMIT_LOAD_EXTENSION`) | M0 today; FTS4 has **no BM25**, ranks by `length(offsets())` [R] |
| **Bundled SQLite** (requery `sqlite-android` 3.49.0, or androidx `sqlite-bundled` 2.7.1) | FTS5 and `bm25()` | **move here** |
| sqlite-vec | v0.1.9, pre-1.0, upstream build not 16 KB aligned | not now |
| USearch | official Android JNI, HNSW, int8, Apache | only if ANN is ever needed |
| ObjectBox | HNSW; native lib closed licence | no |
| FAISS, LanceDB, Qdrant Edge, Chroma, Milvus | no official Android SDK (Qdrant Edge beta) | no |

FTS5 tokenizer for Hindi: SQLite's default `unicode61` splits Devanagari words at vowel signs (Mc) and virama
(Mn). Use `unicode61 remove_diacritics 2 categories 'L* N* Co Mn Mc'` (from the SQLite docs; to be tested on
Hindi text). https://sqlite.org/fts5.html

**Vector scan cost, 50k chunks x 768 dims** [E for the phone; x86 anchors measured]:

| Format | Size | Native NEON scan [E] | Quality kept |
|---|---|---|---|
| float32 | 153.6 MB | 25-60 ms | 100 % |
| int8 | 38.4 MB | 8-20 ms | ~97 %, ~99 % with float rescoring [M, HF quantization blog] |
| binary | 4.8 MB | 1-3 ms | ~92.5 % (model-dependent; e5-base 74.8 %) |

M0's current Kotlin scan (decode BLOBs from cursors) is estimated at 0.4-1.5 s for 50k chunks [E]. Today's
index is 20 chunks, so it does not matter yet.

**Decision.** Keep SQLite as the single store. Float32 BLOBs stay the truth. Add a derived int8 matrix in a
direct buffer, scanned by a small NEON kernel built in the existing llama.cpp NDK build, rescoring the top
100-200 in float32. Apply filters (type, deleted, folder) as an allowed-id set before the scan, not after.
Batch inserts in one transaction per 32-64 chunks (today: one per chunk). Add ANN (USearch, rebuilt from
SQLite) only if scan p95 exceeds ~150 ms on the Nord CE4 or chunks pass ~300k.

---

## 9. Full pipeline

```mermaid
flowchart TB
  subgraph Index
    A[SAF folder] --> B[Phase 0: enumerate, priority]
    B --> C[Phase 1: text layers, 3 workers]
    C --> D[(SQLite: documents, chunks, FTS5)]
    B --> E[Phase 2a: OCR queue, FGS]
    E --> D
    D --> F[Phase 2b: embed worker, 32-64 chunks per txn]
    F --> G[(vector_meta float32 + int8 matrix)]
    C --> H[(fields: dates, amounts, doc type)]
  end
  subgraph Query
    Q[question] --> R{structured?}
    R -- count/sum/latest --> S[fixed SQL over fields] --> T[answer with file list]
    R -- otherwise --> U[FTS5 BM25 + cached/new query vector]
    U --> V[weighted fusion, max 3 per file]
    V --> W{score above threshold?}
    W -- no --> X[Not in your files + closest passages]
    W -- yes --> Y[neighbour expansion, sentence trim, ~600 tokens]
    Y --> Z[Gemma 3 1B, streamed, cited]
  end
```

| Concern | Mechanism |
|---|---|
| Limits | per-file size caps; 75 s phase-1 deadline; per-run OCR page cap; <9 min worker slices |
| Concurrency | 2-3 extractors; 1 embedder; OCR and embedding never together; one model slot |
| Incremental | size+mtime skip; SHA computed during extraction; `indexKey` per vector |
| Retry | WorkManager backoff; transient listing failures never delete documents (built 2026-11-10) |
| Dedup | same SHA → one document, extra paths as aliases; adjacent overlapping chunks merged at prompt time |
| Persistence / recovery | all progress is rows in SQLite; per-document `pass_a_done_at` / `pass_b_done_at`; a crash loses one transaction |
| Memory | mmapped weights; `AdaptiveRuntime` retrieval-only mode under pressure; int8 matrix 38 MB at 50k chunks |
| Query-vector cache | LRU of recent query embeddings, persisted, so a repeated question skips the embedder swap |

**Latency budget per answer on the Nord CE4** (all [E] unless marked):

| Step | Today | Target |
|---|---|---|
| Embed query (embedder already resident) | ~0.2 s | 0 s on cache hit |
| Model swap embedder → generator | several s; worse under memory pressure | avoided when both fit, or FTS-first answer path |
| FTS + vector scan + fusion | <0.1 s at 20 chunks | <0.1 s at 50k (int8) |
| Prefill | ~1,000-1,500 tokens at 60-150 tok/s = 7-25 s | ~600 tokens = 4-10 s |
| Decode 150 tokens at 8-14 tok/s | 11-19 s | same; streaming shows text from the first token |
| **Total measured** | **3 min 20 s [M, 2026-11-10, before the performance-core fix]** | **15-30 s**, first words in 5-12 s |

The 3 min 20 s gap over the 18-36 s compute estimate points at memory pressure (other apps, swap full) and a
concurrent index rebuild, not at the model itself. A retest after the thread fix (commit a1446a7) is pending.

**Bottlenecks and failure scenarios**

| Scenario | Effect | Mitigation |
|---|---|---|
| Other apps hold RAM | page faults on mmapped weights, minutes per answer | retrieval-only mode; one model slot; show "phone is busy" |
| App backgrounded during embedding | freezer stops it | real WorkManager worker + FGS (phase 2) |
| Thermal throttling during long indexing | −17 % to −50 % speed [M] | chained slices; prefer charging |
| Hindi scanned PDF | Latin OCR returns junk | Devanagari recogniser + garble check |
| Very large PDF (100 MB+) | PDFBox OOM reported | 50 MB cap; PDFium later |
| Weak retrieval | 1B model invents an answer | score-threshold abstention |
| Count / sum questions | RAG misses items | Talk-to-Data SQL |
| Model or prompt change | all vectors stale | `indexKey` versioning; background rebuild then swap |

---

## 10. Final recommendation and implementation plan

**Stack:** PDFBox + ML Kit (Latin + Devanagari) + jsoup + SAX OOXML → 400/80 chunks with template headers →
EmbeddingGemma (2 when the re-embed happens) → bundled SQLite with FTS5 BM25 and an int8 vector matrix →
weighted hybrid fusion, neighbour expansion, score-threshold abstention, Talk-to-Data SQL → Gemma 3 1B on 4
performance cores, ~600-token prompt, cited answers. Reranker only after the eval gate. Fully local, no
per-query cost, no network.

**Complexity:** moderate. No new service, no new database engine, two new native pieces (bundled SQLite, a
NEON scan kernel), one new model at most.

| Step | Work | Size | Acceptance check |
|---|---|---|---|
| 1 | **Eval set first:** 100-200 questions over a test folder (Hindi, Roman Hinglish, English; bills, reports, notes), with expected file + passage. A runner that prints recall@4, abstention accuracy, latency | M | runner prints numbers for today's build |
| 2 | Measure today on the Nord CE4: answer latency after a1446a7, embed chunks/s, scan time | S | numbers in `DAILY_LOG.md` with date |
| 3 | Bundled SQLite + FTS5 BM25 + Devanagari tokenizer categories; migrate FTS4 rows | M | `sqlite_compileoption_used('ENABLE_FTS5')` = 1 on the phone; Hindi word query matches; eval recall not lower |
| 4 | Template headers + EmbeddingGemma 2 in one re-embed; weighted fusion; neighbour expansion; score threshold | M | eval recall@4 up, abstention on unanswerable questions ≥ 80 % |
| 5 | Phased indexing: phase 0/1 with deadline and progress, phase 2a FGS OCR, real Pass B worker, one model slot, batched inserts, query-vector cache | L | 1,000-file test folder: keyword search works within 90 s; full index survives app kill and backgrounding |
| 6 | Parsing: MD/HTML/CSV, Devanagari OCR, garble and image-coverage routing, XLSX columns and sheet names | M | Hindi scanned page returns Devanagari text; CSV row question answered |
| 7 | Talk-to-Data: extract date, amount, document type at index time; fixed SQL for count/sum/latest | M | "how many bills in March" correct on the eval folder |
| 8 | Prompt ~600 tokens, system-prompt KV reuse | S | prefill tokens logged; latency down vs step 2 |
| 9 | Optional, gated by the eval: Horizon reranker; Harrier A/B; Gemma 4 E2B (LiteRT-LM GPU) and Qwen3.5 2B benchmarks | M each | ship only on ≥ 3 points gain or ≥ 30 % latency cut |

Cleanup found during research: `EmbeddingGemmaRuntimeAvailability.MODEL_ID` is
`embeddinggemma-308m-q-256d` while `DIMENSION = 768`. The live embedder uses `bundled_embeddinggemma` ids, so
this is a stale constant, not a live bug; rename or delete it in step 4.

**What is not measured yet:** every phone speed number in this file except the 3 min 20 s answer and the
20-chunk rebuild; Hindi answer quality; FTS5 tokenizer behaviour on Hindi; reranker latency on any phone.
Step 1 and step 2 exist to replace these estimates with measurements.
