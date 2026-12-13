# M0 research: similar apps, reranker fix, small-model RAG, cold start (read 2026-11-22)

Stars and "last push" come from the GitHub API (`pushed_at`) on 2026-11-22, not from page text. "Covers %" is my estimate against M0's 11 features (folder import, PDF text+OCR, Office, on-device embed, FTS5+vectors, RRF hybrid, citations, exact-value copy, offline LLM, Hindi/Hinglish, reranker). Licences are from the repo LICENSE file or API; not legal advice.

## Summary table

| Name | URL | Licence | Stars | Last push | Platform | Runtime | Covers | Reuse in closed app? |
|---|---|---|---|---|---|---|---|---|
| jegly/Box | github.com/jegly/Box | Apache-2.0 (LICENSE file; fork of AI Edge Gallery) | 1,036 | 2026-11-21 | Android | LiteRT-LM + llama.cpp; MiniLM via LiteRT | ~35% claimed | Yes, but the Document Q&A source is not in the public tree (200 .kt files, none RAG-named) |
| khatab420/LocalAI-RAG_In_Android | github.com/khatab420/LocalAI-RAG_In_Android | none | 0 | 2026-11-01 | Android | Kotlin JNI llama.cpp, PDFBox, vector+BM25, citations | ~45% (closest architecture) | No (no licence = all rights reserved) |
| AnythingLLM Mobile | github.com/Mintplex-Labs/anythingllm-mobile | GPL-3.0-or-later from v1.2.0; **MIT up to v1.1.0** (2026-09-13) | 207 | 2026-11-21 | Android | React Native, llama.rn; nomic-embed-v1.5 Q4_K_M; ObjectBox HNSW; MiniLM reranker | ~55% | v1.1.0 only (TS, ideas mostly); current = study only |
| Off Grid (OGAM) | github.com/off-grid-ai/OGAM | MIT | 3,439 | 2026-11-21 | Android/iOS | RN + llama.rn; bundled MiniLM; cosine in SQLite | ~35% | Yes (JS, ideas only) |
| sebytzr16/on-device-llm | github.com/sebytzr16/on-device-llm | MIT | 29 | 2026-11-21 | Android/Win | Flutter + llama.cpp; EmbeddingGemma 2; Drift/SQLite | ~50% (keyword+meaning, OCR, Office, citations) | Yes (Dart) |
| shubham0204/OnDevice-RAG-Android | github.com/shubham0204/OnDevice-RAG-Android | Apache-2.0 | 203 | 2026-01-03 | Android | MiniLM ONNX, ObjectBox, MediaPipe LLM; whitespace chunker | ~25% | Yes, nothing better than M0 |
| PocketSage | github.com/umarpazir11/pocketsage | MIT badge; GitHub detects none | 13 | 2026-05-08 | Android | LiteRT MiniLM, Room brute-force cosine, Gemma 4 E2B | ~20% | Unclear |
| Google AI Edge RAG SDK | maven `com.google.ai.edge.localagents:localagents-rag` 0.3.0 | Apache-2.0 (POM) | n/a (source repo ai-edge-apis returns 404) | AAR 2025-09-04, 22 MB | Android | MediaPipe tasks-genai, Gecko tflite embedder, SqliteVectorStore | ~25% blocks only | Yes, poor fit (not llama.cpp) |
| Google AI Edge Gallery | github.com/google-ai-edge/gallery | Apache-2.0 | 25,404 | 2026-11-21 | Android/iOS | LiteRT-LM | ~0% (no document Q&A; media search only) | Yes |
| PocketPal AI | github.com/a-ghorbani/pocketpal-ai | MIT | 9,695 | 2026-11-22 | Android/iOS | llama.rn | 0% RAG | Yes |
| ChatterUI | github.com/Vali-98/ChatterUI | AGPL-3.0 | 2,928 | 2026-11-13 | Android | llama.cpp | 0% RAG found | No |
| MLC LLM; Maid; SmolChat-Android | github.com/mlc-ai/mlc-llm; Mobile-Artificial-Intelligence/maid; shubham0204/SmolChat-Android | Apache-2.0; MIT; Apache-2.0 | 23,456; 2,787; 918 | 2026-11-21; 2026-10-29; 2026-11-15 | Android | TVM/OpenCL; llama.cpp | 0% RAG (SmolChat lists it as to-do) | Yes |
| LLM Hub | github.com/timmyy123/LLM-Hub | PolyForm Noncommercial 1.0.0 | 667 | 2026-11-22 | Android/iOS | LiteRT, EmbeddingGemma 2 | ~15% | No |
| Layla, Private LLM | layla-network.ai, privatellm.app | closed | n/a | n/a | Layla Android/iOS; Private LLM iOS/macOS only | GGUF/LiteRT-LM/ExecuTorch; Metal | 0% found | No |
| Enchanted | github.com/gluonfield/enchanted | Apache-2.0 | 6,023 | 2026-07-07 | iOS/macOS | needs an Ollama server | 0% | n/a |
| iOS: jakob2411/iOS-RAG; ciperx/offline-research-ios | github.com/jakob2411/iOS-RAG | MIT; none detected | 1; 0 | 2026-08-23; 2026-10-22 | iOS | llama.cpp; FTS5 only | ~25%; ~20% | first only |
| Khoj, Reor, Obsidian Copilot | github.com/khoj-ai/khoj etc. | AGPL-3.0 (all three) | 38,206; 8,526 (archived); 8,029 | 2026-08-02; 2025-05-13; 2026-11-22 | desktop/server | n/a | n/a | No |
| Paperless-ngx / paperless-ai | github.com/paperless-ngx/paperless-ngx | GPL-3.0 / MIT | 48,473 / 6,148 | 2026-11-22 | server | n/a | n/a | MIT one only |

Engines (reusable): llama.cpp MIT; llama.rn MIT (has `rerank()` and `embedding()`); LiteRT-LM Apache-2.0; ExecuTorch BSD; MNN Apache-2.0; Cactus Apache-2.0 (README shows no RAG API).

## Q1. Who does "folder of documents to on-device Q&A"

- No project found combines FTS5 BM25, vectors, RRF, per-page OCR, copy-based ID lookup and Hindi. M0's retrieval stack is ahead of every open project read. [GitHub API and READMEs above, read 2026-11-22]
- Box: README says Document Q&A (v1.0.9) = PDF import, MiniLM on LiteRT, cited chunks, and credits PocketSage as the base. The current tree has no RAG source files. Last release 3.5.7 on 2026-11-09. [github.com/jegly/Box README + API tree, read 2026-11-22]
- AnythingLLM Mobile is the strongest rival: PDF/Word/Excel/PowerPoint, nomic-embed-text-v1.5 Q4_K_M, ObjectBox HNSW (768-d), TextSplitter 1024 chars / overlap 20, cross-encoder rerank, defaults Qwen3.5 0.8B/2B/4B. README: "Releases prior to 1.2.0 were published under the MIT License." A search result called it MIT; the LICENSE and API say GPL-3.0. [github.com/Mintplex-Labs/anythingllm-mobile, src/utils/Embedder/onDevice/index.ts, src/utils/models/defaults.ts, read 2026-11-22]
- Google's RAG SDK: Maven shows versions 0.0.1-alpha-1 to 0.3.0, last updated 2025-09-04; the docs pages under developers.google.com/edge/mediapipe/solutions/genai/rag now return 404. A tutorial shows `GeckoEmbeddingModel`, `SqliteVectorStore(768)`, `topK=50`, `minSimilarityScore=0.1`. [dl.google.com/android/maven2/.../localagents-rag/maven-metadata.xml; darrylbayliss.net/running-a-rag-powered-language-model-on-android-using-mediapipe, read 2026-11-22]
- Gallery, PocketPal, ChatterUI, MLC, Maid, SmolChat, Enchanted: chat apps, no document retrieval (README greps). Layla's feature page lists no document RAG; Private LLM lists none and has no Android build. [blog.layla-network.ai/features; privatellm.app/en, read 2026-11-22]
- Licence watch for M0's own models: Gemma 3 1B QAT and EmbeddingGemma-300m are under the "gemma" licence on Hugging Face; Gemma 4 E2B, Qwen3, Qwen3.5-2B, SmolLM3 are Apache-2.0; Phi-4-mini is MIT. [huggingface.co/api/models/<repo>, read 2026-11-22]

## Q2. What M0 can copy or adapt

1. **Reranker pooling (llama.cpp, MIT).** `common/arg.cpp:3502-3507`: `--reranking` sets `params.embedding = true; params.pooling_type = LLAMA_POOLING_TYPE_RANK`. M0's `nativeLoad` sets only `contextParams.embeddings` (m0_llama_jni.cpp:350), so a file with no pooling key gets NONE (llama-context.cpp:215-221) and fails the check at line 769. Fix: set `contextParams.pooling_type = LLAMA_POOLING_TYPE_RANK` when loading a reranker. Details in Q4. [vendored S:\M0\third_party\llama.cpp at 9cc3394, read 2026-11-22]
2. **AnythingLLM v1.1.0 (MIT) rerank flow.** Wide vector search sized at 10% of stored embeddings clamped to [10, 50], cross-encoder, then topK; falls back to vector order if the model file is missing. Same file carries a crash lesson: a queued embedding can grab the context after `release()` (SIGSEGV), so every native call and the release go through one serial queue; embedder kept alive 3 min. M0 loads and frees its reranker per question, so check M0's lock covers release. [raw v1.1.0 src/utils/DocumentReranker/index.ts and Embedder/onDevice/index.ts, read 2026-11-22]
3. **Horizon multilingual-reranker-small (Apache-2.0) GGUF** from Q-P1NG, 164 MB Q8_0. Its CONVERSION.txt documents the one patch needed: `tokenizer.ggml.metaspace.prepend_scheme` set to `first`. [huggingface.co/Q-P1NG/multilingual-reranker-small-GGUF, read 2026-11-22]
4. **Pocket RAG paper (CC BY 4.0, ideas only):** lexical pre-filter to under 50 chunks, then `0.6*cosine + 0.4*lexical`; sentence-level selective compression cuts input tokens 20-40%; prefill in 512-token blocks. [arxiv.org/abs/2602.13229 html, read 2026-11-22]
5. **Not worth copying:** Box (no RAG source), PocketSage chunker (800/120 chars), OnDevice-RAG-Android (whitespace splitter), Google RAG AAR (MediaPipe, English Gecko, 22 MB, stale). M0's 400/80 chunks with headers and RRF are better.

## Q3. Avoiding "not in your files" with a small model

- The failure is documented. Google: small models (Mistral 3, Gemma 2) "hallucinate or abstain often, even when the context is sufficient"; a selective-generation rule raises the share of correct answers among answered ones by 2-10%. [arxiv.org/abs/2411.06037, read 2026-11-22]
- Prompt-only abstention costs utility: AACL 2026 GRAB-RAG (3.8B-8B frozen models) finds stronger abstention prompts mostly add over-abstention; a conflict check cuts wrong answers to 13.3% but discards many correct ones. So do not fix it with a stricter "say not found" prompt. [arxiv.org/abs/2608.22228, read 2026-11-22]
- Neighbour expansion with a budget: SCAR (CIKM 2026) expands to adjacent chunks only when relevant: 92.8% recall on boundary-split queries with 7.84 chunks vs 10.16 for fixed windows (-22.9%); on a 10-K corpus faithfulness held with 27.1% fewer context tokens. Embedders were large, not phone models. [arxiv.org/abs/2606.16661, read 2026-11-22]
- Measured on an Android phone (Galaxy S23 Ultra, 8 Gen 2): Gemma3 1B first-aid accuracy 77.5 vanilla, 81.0 RAG, 90.0 RAG + rerank; psychological set 73.0 / 77.0 / 89.5. TTFT 14,200 ms baseline, 4,800 ms with batched prompt decoding, 3,748 ms with all optimisations. Chunks 300 tokens / 50 overlap, bge-small or gte-small. Domain-specific. [arxiv.org/html/2602.13229v1, read 2026-11-22]
- Contextual headers: Anthropic's own test (top-20 failure 5.7% baseline): contextual embeddings -35%, plus contextual BM25 -49%, plus rerank -67%. Internal benchmark; context made by Claude 3 Haiku. Per-chunk LLM calls on a phone are not measured by anyone. [anthropic.com/engineering/contextual-retrieval, read 2026-11-22]
- Late chunking (Jina): +1.8 to +1.9 nDCG@10 absolute, largest for small chunks, none on short documents; needs a long-context embedder. [arxiv.org/abs/2409.04701, search summary only, not opened]
- Hinglish is a retrieval hole, not only a generation one. nDCG@10 on MIRACL-hi: EmbeddingGemma-300m 64.6 with native Devanagari queries, **11.7** with romanised queries; bge-m3 67.4 vs **1.1**. A Qwen3-4B back-transliteration step before bge-m3 gets 54.3. Single-author model card, not peer reviewed. [huggingface.co/adityar101/bhasha-embed-v0-hinglish, read 2026-11-22]
- Bigger models: AnythingLLM Mobile ships Qwen3.5 2B (Q8_0) and 4B (Q6_K) as defaults. I found no verified RAG-accuracy comparison of Qwen3 1.7B/4B, Phi-4-mini, Llama 3.2 3B or SmolLM3 on phone hardware: not measured. Two snippet numbers (Qwen3-4B vs Gemma-3n-E2B; Qwen3-1.7B) were not on the abstract pages I opened, so I drop them.

## Q4. Rerankers that load in llama.cpp

Checked by reading GGUF headers over HTTP (script in scratchpad, ggufkv.py), read 2026-11-22:

| HF repo / file | Arch | Pooling key in file | Classifier tensors | Note |
|---|---|---|---|---|
| gpustack/bge-reranker-v2-m3-GGUF / Q4_0 (422.2 MB) | bert | **absent** | `cls.output.weight/bias` | M0's file size matches. Needs forced RANK |
| gpustack/jina-reranker-v1-tiny-en-GGUF Q4_0 (32 MB); ggml-org-dev/jina-reranker-v1-tiny-en-GGUF f16 (67.5 MB) | jina-bert-v2 | absent | present | llama.cpp's own server test passes `--reranking` (tools/server/tests/utils.py:611) |
| sinjab/ms-marco-MiniLM-L6-v2-Q8_0-GGUF | bert | absent | present | English only; AnythingLLM passes `pooling_type: 'rank'` |
| gpustack/jina-reranker-v2-base-multilingual-GGUF Q4_0 (216 MB) | bert | absent | present | CC BY-NC per M0's doc, cannot ship |
| Q-P1NG/multilingual-reranker-small-GGUF Q8_0 (164 MB) | modern-bert | `modern-bert.classifier.pooling_type = 1` (CLS head pooling) | present | Apache-2.0; card: Hit@1 28 to 33 on a Pixel, "within 2 s" for 10 passages (35 Italian questions, vendor numbers) |
| ggml-org/Qwen3-Reranker-0.6B-Q8_0-GGUF (639 MB) | qwen3 | `qwen3.pooling_type = 4` (RANK) | present | has `tokenizer.chat_template.rerank`, so M0's third condition rejects it; M0's own doc measured 9.8 s on a server |

- **Cause of M0's error (verified by code and header, not yet by a phone run):** the BERT converter only writes a pooling type from a sentence-transformers `modules.json` (conversion/base.py:2121); cross-encoders have none, so no BERT-family reranker GGUF carries RANK. Only Qwen3 does (conversion/qwen.py:226). llama.cpp expects the caller to force it. M0's three-part check (m0_llama_jni.cpp:769-771) therefore rejects a valid bge file. `n_cls_out` defaults to 1 (llama-hparams.h:221), so condition 2 passes. A mismatch only logs a warning (llama-context.cpp:3721).
- Contradiction: SPEED_PLAN.md says bge Q4_0 ran at 1.2-2.0 s with "scores applied" on 2026-11-11, yet the header says that file cannot pass the current check. Re-test after the fix and log scores, not only time.
- The string "not a single-score reranker" exists only in M0 (m0_llama_jni.cpp:772); GitHub code search found no llama.cpp hit. Related upstream: #9510 reranking support (2024-09-16, closed); #16407 Qwen3-Reranker wrong scores, missing `cls.output.weight` (2025-10-03, closed); #29625 typed content for rerank (merged 2026-09-29); #30864 rerank placeholder from original template only (merged 2026-10-20); open: #20009 Qwen3 instructions, #30068 reject RANK pooling on /embeddings, #21729 token_type_ids, #24083 Nemotron rerank. [github.com/ggml-org/llama.cpp/pull/<n>, read 2026-11-22]
- Conversion flags: `convert_hf_to_gguf.py <repo> --outtype f16`, then `llama-quantize ... Q4_0`; no pooling flag exists, so force RANK at load (`--pooling rank` or `--reranking`). Qwen3-Reranker needs a converter new enough to write `cls.output.weight` (#16407).

## Q5. Fast first answer on Android

Measured (device and date as stated; none is a Nord CE4):
- llama.cpp Hexagon HTP v79, Llama-3.2-1B Q4_0: pp128 169.4 t/s, tg64 51.5 t/s; backend marked experimental; v79 is 8 Elite generation (my inference, doc names no phone). Whether a 7-series Hexagon is covered is not verified. [llama.cpp docs/backend/snapdragon/README.md, read 2026-11-22]
- llama.cpp OpenCL: supported Adreno 750, 810, 830, 840, X1-85, X2-90; "A6x in phones likely not supported". The Nord CE4's Adreno 720 (my knowledge) is not listed. [docs/backend/OPENCL.md, read 2026-11-22]
- ExecuTorch (XNNPACK + KleidiAI, CPU), OnePlus 12: Llama 3.2 1B SpinQuant decode 50.2 t/s, TTFT 0.3 s, prefill 260.5 t/s, RSS 1,921 MiB. [github.com/pytorch/executorch examples/models/llama/README.md, read 2026-11-22]
- LiteRT-LM (Google table, vendor-run): Gemma4-E2B on S26 Ultra GPU 3,808 prefill t/s, TTFT 0.3 s, 676 MB peak; CPU 557 t/s, TTFT 1.8 s, 1,733 MB. Gemma3-1B on S24 Ultra CPU 177 prefill / 33 decode t/s. [developers.google.com/edge/litert-lm/overview, read 2026-11-22]
- Cold vs warm file mapping (llama.cpp, Llama-2-7B Q4): Xiaomi 14 Pro cold preparation "nearly ten times slower" than warm; efficiency cores give a negligible or negative effect; best prefill on big cores. [arxiv.org/html/2410.03613v4, read 2026-11-22]
- Prefix KV restore on a phone: 4,828 ms to 486 ms TTFT (Qwen2.5-0.5B, 123-token prefix, 4 threads); the author's first version looked 8.8x faster but 14 of 24 hits dropped context, so compare warm vs cold output. Third-party blog. M0 already ships prefix restore (commit 0e54140). [dev.to/bossandboss, read 2026-11-22]
- Foreground service to keep the model resident, and MediaPipe GPU: no measurement found. AnythingLLM keeps its embedder 3 minutes; M0 keeps models 5.

## Q6. Ideas that would put M0 clearly ahead

| # | Idea | Evidence | Effort |
|---|---|---|---|
| 1 | Force RANK pooling, then ship the multilingual Horizon reranker (or bge Q4_0) behind a gate; log scores | llama.cpp arg.cpp:3502; Pocket RAG +9 points (81.0 to 90.0, Gemma3 1B) | S |
| 2 | Refusal override: if retrieval or rerank confidence is high and the 1B says "not in your files", retry once with 3 expanded passages, else show the best cited passage verbatim as "closest match" | Sufficient Context (2-10% gain); GRAB-RAG (prompt abstention over-abstains) | S |
| 3 | Instant extractive card: show the top cited sentence in about 1-2 s (M0 search is 1.0-1.5 s measured) while the LLM streams; hides the 8-18 s cold prefill | M0 SPEED_PLAN timings; no external study | S |
| 4 | SCAR-style neighbour expansion plus sentence-level compression to a fixed 600-800 token budget, so 2 passages become 4-6 short sentence groups | SCAR 92.8% recall at -22.9% chunks; Pocket RAG -20 to -40% tokens | M |
| 5 | Hinglish bridge: run the query in original and Devanagari form (rule-based table first), fuse both lists with RRF | EmbeddingGemma-300m 64.6 vs 11.7 native vs romanised; 54.3 with back-transliteration | M |
| 6 | Move to EmbeddingGemma 2 (Apache-2.0, 270M text, 8K context, GGUF Q8_0 about 310 MB per secondary coverage; ggml-org repo verified) and test late chunking on 400-char chunks | MTEB multilingual v2 61.36 vs 61.15 for v1 (Google's own score, secondary coverage); late chunking +1.8 nDCG@10; removes the Gemma licence from the embedder | M |
| 7 | Cross-encoder as a sufficient-context check: score under threshold means expand or say "not found"; over threshold forbids refusal. Hypothesis: Google's autorater is an LLM, no paper tests a cross-encoder for this | Sufficient Context; needs M0's eval set | S |
| 8 | Generator trial on Apache-2.0 2-4B (Qwen3.5-2B, Gemma 4 E2B; the latter's Q4_0 GGUF is 2.84 GB, too big for about 2 GB free without paging) with an A/B on M0's eval set | AnythingLLM defaults; LiteRT-LM Gemma4-E2B numbers (flagship only); Nord CE4 not measured | L |
| 9 | Charging-only contextual headers: the 1B writes a one-line "what this chunk is about" per chunk | Anthropic -35% to -49% (internal, Claude 3 Haiku); on-phone cost not measured | L |

