# Small answer models for M0 (read 2026-11-22)

Question: which open-weight LLM is the best answer model for M0 inside the phone memory limit (GGUF about 1.3 GB at most, ideally 1.0 GB or less, CPU only, English / Hinglish / Hindi, 1-3 short passages as context).

How this was done. Every file size in bytes comes from the Hugging Face API (`https://huggingface.co/api/models/<repo>?blobs=true`) and every architecture string from the model's `config.json` `model_type` (also in that API call) plus the `general.architecture` key read from the GGUF header with a range request. Benchmark numbers are copied from the model card or paper named on the same line. All pages were opened on 2026-11-22. "Vendor" means the number comes from the model maker's own card, run with the maker's own harness, so numbers from different cards are not comparable unless they sit in one table. Nothing here was run on the Nord CE4. Llama.cpp support was checked by string match against `S:\M0\third_party\llama.cpp\src\llama-arch.cpp` (vendored commit 9cc33944, committed 2026-09-02 per `gh api repos/ggml-org/llama.cpp/commits/9cc33944`).

## 0. Findings

1. The strongest model on paper is **LFM3-1.7B** (Liquid AI, 2026-10-23). It lists Hindi, fits (1,049,615,680 bytes), and has IFEval 96.66 on its card. **It cannot load in the vendored llama.cpp**: its architecture string is `lfm3`, which is not in `llama-arch.cpp` at 9cc33944. The GGUF card says "Supported in llama.cpp b11960 (v0.8.0) and newer"; the support PR is ggml-org/llama.cpp#31252, merged 2026-10-27. A llama.cpp bump is the price of testing it.
2. Of the models that load today, **Qwen3.5-2B** (Alibaba, 2026-02-28) and **LFM2.5-1.2B-Instruct** (Liquid AI, 2026-01-06) are the ones worth a phone A/B. Qwen3.5-2B is non-thinking by default, claims 201 languages, and its Q4_0 is 1,214,873,856 bytes (inside 1.3 GB, but the largest candidate). LFM2.5-1.2B-Instruct is 695,755,488 bytes, about the size of the current Gemma file, and does not list Hindi.
3. Independent evidence that Gemma 3 1B is weak at context-grounded QA: in the OCC-RAG paper (arXiv 2606.00683, Table 2) gemma-3-1b-it scores HotpotQA 30.8, TAT-QA (table QA) F1 53.6, refusal accuracy 2.2, against Qwen3-1.7B non-thinking 47.7 / 74.4 / 54.7. This supports "wrong number from a table" being partly a model problem, not only a pipeline problem. It does not cover Hindi.
4. No usable Indic-specific 1-2B model exists. Sarvam-1 (2.5B) is a base model under a non-commercial licence; BharatGen Param-1-2.9B needs an architecture llama.cpp does not have; Cohere Tiny Aya is CC-BY-NC-4.0 and 3.35B params (3,349,227,520 per HF API); AI4Bharat and Krutrim publish no chat model under 2B. Community Hinglish fine-tunes exist but have no evaluation numbers.
5. No vendor documents Hinglish (romanised Hindi) for any model here. Hindi (Devanagari) is claimed by LFM3, LFM2.5-2.6B, Qwen3.5, Llama 3.2 and Falcon-H1. Hinglish quality is "not measured" for every model; keep the retrieval-side Hinglish bridge from `SIMILAR_APPS_AND_IDEAS_2026-11.md` idea 5.
6. Gemma: there is no Gemma 3 1B successor and no Gemma 4 under 1.3 GB. Gemma 4 sizes on the Hub are E2B, E4B, 12B, 26B-A4B, 31B; the official E2B Q4_0 file is 3,349,516,256 bytes. The only small Gemma releases since Gemma 3 1B are 270M models (gemma-3-270m-it, functiongemma-270m-it).
7. Risk to test with LFM3: its card reports AA-Omniscience non-hallucination 92.93 against accuracy 7.07, which means it says "don't know" a lot when it has no context. That is the opposite of what M0 needs if it carries the same habit into answerable passages. Test the "refuses when the answer is in the passage" cases first.
8. M0 already renders prompts with the model's own Jinja template and `enable_thinking=false` when the template has that switch (`llama-runtime/src/main/cpp/m0_llama_jni.cpp` lines 223-247 and 403-411). Qwen3.5, LFM3 and MiniCPM5 therefore run with thinking off without code changes. A model that always thinks (LFM2.5-2.6B) cannot be switched.

## 1. Ranked table

Rank is my estimate of fit for M0 (answer from short passages, three languages, memory limit). It is an ordering of risk and evidence, not a measured result; the phone A/B decides. Where a model was measured by its maker against Gemma 3 1B, the numbers are in section 5.

### 1a. Identity, file, fit

Size cell format: file name, bytes. "Arch OK" means the `general.architecture` string of that GGUF is in `llama-arch.cpp` at 9cc33944.

| # | Model | Params | Best GGUF (repo / file / bytes) | Arch (config `model_type` -> GGUF) | Arch OK at b10770 | Released |
|---|---|---|---|---|---|---|
| 1 | LFM3-1.7B | 1.73B (card); 1,728,801,536 (API) | `LiquidAI/LFM3-1.7B-GGUF` / `LFM3-1.7B-QAD-Q4_0.gguf` / 1,049,615,680. Q4_K_M 1,099,627,808. [files](https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/tree/main) | lfm3 -> lfm3 | **No** (needs b11960+) | 2026-10-23 (HF created) |
| 2 | Qwen3.5-2B | "2B" (card); 2,274,069,824 incl. vision encoder (API) | `unsloth/Qwen3.5-2B-GGUF` / `Qwen3.5-2B-Q4_0.gguf` / 1,214,873,856. Q4_K_M 1,280,835,840. [files](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/tree/main) (no official Qwen GGUF repo: `Qwen/Qwen3.5-2B-GGUF` returns 401) | qwen3_5 -> qwen35 | Yes | 2026-02-28 |
| 3 | LFM2.5-1.2B-Instruct | 1.17B (card); 1,170,340,608 (API) | `LiquidAI/LFM2.5-1.2B-Instruct-GGUF` / `LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf` / 695,755,488. Plain Q4_0 695,751,488. [files](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/tree/main) | lfm2 -> lfm2 | Yes | 2026-01-06 |
| 4 | Granite 4.0 1B (dense) and Granite 4.0 H 1B (hybrid) | 1.6B and 1.5B (card) | `ibm-granite/granite-4.0-1b-GGUF` / `granite-4.0-1b-Q4_0.gguf` / 974,984,960; `ibm-granite/granite-4.0-h-1b-GGUF` / `granite-4.0-h-1b-Q4_0.gguf` / 868,316,384. [dense files](https://huggingface.co/ibm-granite/granite-4.0-1b-GGUF/tree/main) | granitemoehybrid -> granite (dense) / granitehybrid (H) | Yes | 2025-10-28 (card) |
| 5 | Falcon-H1-1.5B-Instruct | 1.55B (API 1,554,863,488) | `tiiuae/Falcon-H1-1.5B-Instruct-GGUF` / `Falcon-H1-1.5B-Instruct-Q4_0.gguf` / 913,968,352. [files](https://huggingface.co/tiiuae/Falcon-H1-1.5B-Instruct-GGUF/tree/main) | falcon_h1 -> falcon-h1 | Yes | 2025-05-01 |
| 6 | OCC-RAG-1.7B (and 0.6B) | 1,720,574,976 (API) | `occ-ai/OCC-RAG-1.7B-GGUF` / `OCC-RAG-1.7B-Q4_0.gguf` / 1,054,420,096. 0.6B: `OCC-RAG-0.6B-Q4_0.gguf` / 381,563,008. [files](https://huggingface.co/occ-ai/OCC-RAG-1.7B-GGUF/tree/main) | qwen3 -> qwen3 | Yes | 2026-05-29 |
| 7 | LFM2-1.2B-RAG and LFM2-1.2B-Extract ("Nanos") | 1.2B (base LFM2-1.2B) | `LiquidAI/LFM2-1.2B-RAG-GGUF` / `LFM2-1.2B-RAG-Q4_0.gguf` / 695,750,368 (Extract: same size). [files](https://huggingface.co/LiquidAI/LFM2-1.2B-RAG-GGUF/tree/main) | lfm2 -> lfm2 | Yes | 2025-09-03 |
| 8 | Llama 3.2 1B Instruct | 1.23B (Meta card) | `unsloth/Llama-3.2-1B-Instruct-GGUF` / `Llama-3.2-1B-Instruct-Q4_0.gguf` / 773,025,824. [files](https://huggingface.co/unsloth/Llama-3.2-1B-Instruct-GGUF/tree/main) | llama -> llama | Yes | 2024-09-25 (licence "version release date") |
| 9 | Qwen3.5-0.8B | 873,438,784 (API) | `unsloth/Qwen3.5-0.8B-GGUF` / `Qwen3.5-0.8B-Q4_0.gguf` / 507,154,688. [files](https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/tree/main) | qwen3_5 -> qwen35 | Yes | 2026-02-28 |
| 10 | MiniCPM5-1B | 1,080,632,832 | `openbmb/MiniCPM5-1B-GGUF` / `MiniCPM5-1B-Q4_K_M.gguf` / 688,065,920 (no Q4_0 in repo). [files](https://huggingface.co/openbmb/MiniCPM5-1B-GGUF/tree/main) | llama -> llama | Yes | 2026-05-21 |
| ref | Qwen3-1.7B (already considered) | 2,031,739,904 (API) | `unsloth/Qwen3-1.7B-GGUF` / `Qwen3-1.7B-Q4_0.gguf` / 1,056,782,912. [files](https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/tree/main) | qwen3 -> qwen3 | Yes | 2025-04-27 |
| ref | Gemma 3 1B IT (current) | about 1B | `google/gemma-3-1b-it-qat-q4_0-gguf` / `gemma-3-1b-it-q4_0.gguf` / 1,003,541,152 (gated repo). M0's 720 MB file is from another repo (not checked). [files](https://huggingface.co/google/gemma-3-1b-it-qat-q4_0-gguf) | gemma3 | Yes | 2025-03-10 |

### 1b. Language claim, benchmarks, licence, template

All quotes and numbers are from the card or file linked in the Model cell, opened 2026-11-22.

**1. LFM3-1.7B** ([card](https://huggingface.co/LiquidAI/LFM3-1.7B), [licence](https://huggingface.co/LiquidAI/LFM3-1.7B/blob/main/LICENSE))
- Language: "English, Arabic, Chinese, French, German, Italian, Japanese, Korean, Portuguese, Spanish, Vietnamese, Thai, Indonesian, Hindi, Russian, Polish" ([card](https://huggingface.co/LiquidAI/LFM3-1.7B)). Hinglish: not claimed.
- Benchmarks (vendor, BF16 in vLLM, temperature 0.6): IFEval 96.66, IFBench 73.03, IFStruct 93.72, Multi-IF 89.10, BFCL V4 71.39, GPQA Diamond 63.37, RULER 128K 65.56. Same table: Qwen3.5-4B IFEval 92.52, Gemma 4 E4B 90.02. AA-Omniscience accuracy 7.07, non-hallucination 92.93. No RAG or extraction benchmark on the card. The card lists a DPO notebook titled "Answer from retrieved documents, or decline" ([card](https://huggingface.co/LiquidAI/LFM3-1.7B)).
- Licence: LFM Open License v1.0. Commercial use is allowed below a revenue line: `"Threshold" shall mean annual revenue of 10 million United States dollars ($10,000,000) or more.` and `5(b) Any Commercial Use of the Work or a Derivative Work by a Legal Entity that exceeds the Threshold is not licensed under this Agreement.` "Legal Entity" includes controlled and controlling entities. Redistribution requires giving recipients a copy of the licence (clause 4(a)) ([licence](https://huggingface.co/LiquidAI/LFM3-1.7B/blob/main/LICENSE)). Fine for a small paid app; a hard stop above $10M revenue.
- Template: ChatML-like. "Reasoning is enabled by default. You can set `enable_thinking=False` to disable thinking traces, but this behavior can be inconsistent, especially for reasoning-heavy tasks." In `chat_template.jinja`, `enable_thinking` defaults to true and the generation prompt ends with `<think></think>` when it is false, so the empty think block is forced at template level ([template](https://huggingface.co/LiquidAI/LFM3-1.7B/blob/main/chat_template.jinja)). Recommended sampling: temperature 0.1, top_k 50, repetition penalty 1.1. llama.cpp: b11960 and newer ([GGUF card](https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF)).
- Layout: 24 layers, 13 gated short convolutions, 5 sliding-window attention, 6 global attention ([card](https://huggingface.co/LiquidAI/LFM3-1.7B)). Only 11 layers hold a KV cache, so the cache is small.

**2. Qwen3.5-2B** ([card](https://huggingface.co/Qwen/Qwen3.5-2B))
- Language: "Expanded support to 201 languages and dialects" ([card](https://huggingface.co/Qwen/Qwen3.5-2B)). Hindi named explicitly: not found on the card.
- Benchmarks (vendor). Non-thinking mode: MMLU-Pro 55.3, MMLU-Redux 69.2, IFEval 61.2, MMMLU 56.9. In the same column set Qwen3-1.7B non-thinking is 40.2 / 64.4 / 68.2 / 46.7. Thinking mode (not used by M0): IFEval 78.6, IFBench 41.3, INCLUDE 55.4, MMLU-ProX 52.3, WMT24++ 45.8 ([card](https://huggingface.co/Qwen/Qwen3.5-2B)). IFEval non-thinking (61.2) is below Qwen3-1.7B (68.2); the gain is in knowledge and multilingual scores.
- Licence: Apache-2.0 (HF tag and [LICENSE](https://huggingface.co/Qwen/Qwen3.5-2B/blob/main/LICENSE)). Commercial use allowed, no revenue cap.
- Template: "Qwen3.5-2B operates in non-thinking mode by default." The template adds `<think>\n\n</think>\n\n` unless `enable_thinking` is true ([template](https://huggingface.co/Qwen/Qwen3.5-2B/blob/main/chat_template.jinja)). Card sampling for non-thinking text: temperature 1.0, top_p 1.00, top_k 20, presence_penalty 2.0. That presence penalty is aimed at chat; for copying exact numbers from a passage, test temperature 0.2-0.3 and presence_penalty 0 (my inference, not a card claim).
- Layout: 24 layers = 6 x (3 Gated DeltaNet + 1 gated attention), 2 KV heads of dim 256 ([card](https://huggingface.co/Qwen/Qwen3.5-2B)). Only 6 layers hold a KV cache.

**3. LFM2.5-1.2B-Instruct** ([card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct))
- Language: "English, Arabic, Chinese, French, German, Japanese, Korean, Spanish". Hindi: not claimed.
- Benchmarks (vendor, one harness for all rows): GPQA 38.89, MMLU-Pro 44.35, IFEval 86.23, IFBench 47.33, Multi-IF 60.98, BFCLv3 49.12. Same table, Gemma 3 1B IT: IFEval 63.25, IFBench 20.47, Multi-IF 44.31, MMLU-Pro 14.04 ([card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct)).
- Speed (vendor): Galaxy S25 Ultra (Snapdragon "Gen4"), CPU, llama.cpp Q4_0, 1K prefill + 100 decode: LFM2.5-1.2B-Instruct prefill 335 tok/s, decode 70 tok/s, 719 MB; Qwen3-1.7B prefill 181, decode 40, 1306 MB ([card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct)). The S25 CPU is faster than the Nord CE4's (my knowledge, not sourced); the ratio is the useful part.
- Licence: LFM Open License v1.0 (same $10M clause as row 1) ([card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct)).
- Template: ChatML-like, no thinking mode in the Instruct model (a separate `LFM2.5-1.2B-Thinking` exists). Recommended temperature 0.1. The QAD Q4_0 file "was trained to recover the accuracy lost to Q4_0 quantization" ([GGUF card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF)).

**4. Granite 4.0 1B / H 1B** ([card](https://huggingface.co/ibm-granite/granite-4.0-1b))
- Language: "English, German, Spanish, French, Japanese, Portuguese, Arabic, Czech, Italian, Korean, Dutch, and Chinese." Hindi is not claimed, but MMMLU (includes hi, bn) and INCLUDE (includes hi) are reported.
- Benchmarks (vendor, dense 1B / H 1B): IFEval average 77.38 / 78.53, MMLU 59.39 / 59.74, GSM8K 76.35 / 69.83, BFCL v3 54.82 / 50.21, MMMLU 45 / 49.43, INCLUDE 42.12 / 43.35. In the LFM2.5 harness (above) Granite 4.0-1B IFEval is 79.61 ([card](https://huggingface.co/ibm-granite/granite-4.0-1b)).
- Licence: Apache-2.0. No revenue cap.
- Template: no thinking mode. The Jinja template has a built-in `documents` input. It appends: "Write the response to the user's input by strictly aligning with the facts in the provided documents. If the information needed to answer the question is not available in the documents, inform the user that the question cannot be answered based on the available data." (read from the GGUF header, `granite-4.0-1b-Q4_0.gguf`). Useful as a ready RAG prompt; the second sentence also invites the refusals M0 already suffers from.

**5. Falcon-H1-1.5B-Instruct** ([card](https://huggingface.co/tiiuae/Falcon-H1-1.5B-Instruct))
- Language: card language list includes `hi` and `ur`; text: "trained with support for 18 core languages (scalable to 100+)".
- Benchmarks (vendor, same table as Gemma3-1B, Llama3.2-1B, Qwen3-1.7B): IFEval 80.66 (Qwen3-1.7B 70.77, Gemma3-1B 61.48, Llama3.2-1B 55.34), MMLU 62.03 (57.04 / 40.87 / 45.93), MMLU-Pro 37.8, BBH 46.47, MTBench 8.46, Alpaca-Eval 28.18 ([card](https://huggingface.co/tiiuae/Falcon-H1-1.5B-Instruct)).
- Licence: "Falcon-LLM License" ([terms page](https://falconllm.tii.ae/falcon-terms-and-conditions.html)). The page carries several TII licences (Falcon 2, 180B, Mamba, Falcon 3); which exact text binds Falcon-H1 is **not verified**. The Falcon 3 text is Apache-2.0-based: "Your copyright license to use the Work shall be royalty free and without charge", and requires that "use-based restrictions incorporating the Acceptable Use Policy ... must be included as enforceable provisions by You in any type of legal agreement". So an app must pass the Acceptable Use Policy into its terms of use.
- Template: plain ChatML, no thinking mode (GGUF template, 1,151 characters, read in full).

**6. OCC-RAG-1.7B / 0.6B** ([card](https://huggingface.co/occ-ai/OCC-RAG-1.7B), [paper](https://arxiv.org/abs/2606.00683))
- What it is: Qwen3-1.7B-Base (and 0.6B-Base) mid-trained on about 3.25M synthetic context-grounded QA pairs, with a structured output (query analysis, source analysis, reasoning, status ANSWERABLE / UNANSWERABLE, answer). Card: "Context-grounded only ... It is not a general-purpose chat or knowledge model."
- Language: card tags `en`, `ru`. Hindi / Hinglish: not claimed, not measured.
- Benchmarks (vendor, paper Table 2): OCC-RAG-1.7B HotpotQA 60.9, MuSiQue 38.2, TAT-QA F1 81.0, ConFiQA 81.4, MuSiQue-Un refusal accuracy 87.2. OCC-RAG-0.6B: 57.6 / 36.6 / 75.0 / 79.9 / 86.9. Same table: gemma-3-1b-it 30.8 / 12.8 / 53.6 / 62.1 / 2.2; Qwen3-1.7B non-thinking 47.7 / 20.1 / 74.4 / 64.8 / 54.7 ([paper](https://arxiv.org/abs/2606.00683), PDF read 2026-11-22).
- Licence: MIT (HF tag, [card](https://huggingface.co/occ-ai/OCC-RAG-1.7B)). The base Qwen3 is Apache-2.0.
- Template: Qwen3-style; the card passes `documents=` and `enable_thinking=False`. The GGUF template is 985 characters and was not read for `documents` support. M0 would have to build the structured prompt itself (the card shows the alternative) and cut the answer out of the five-section reply. Longer output means more decode time on CPU.

**7. LFM2-1.2B-RAG / -Extract** ([RAG card](https://huggingface.co/LiquidAI/LFM2-1.2B-RAG), [Extract card](https://huggingface.co/LiquidAI/LFM2-1.2B-Extract))
- Language: "Supported languages: English, Arabic, Chinese, French, German, Japanese, Korean, Portuguese, and Spanish." No Hindi.
- Benchmarks: the RAG card gives none (it says 1M+ training samples of multi-turn, multi-document QA). Greedy decoding recommended. Superseded by LFM2.5 for general use; kept as an English-only grounded-QA option.
- Licence: LFM Open License v1.0 (`license_name: lfm1.0` in card header), same $10M clause.
- Template: ChatML-like; the RAG card shows context placed in the user turn: "Use the following context to answer questions: ...".

**8. Llama 3.2 1B Instruct** ([Meta model card](https://github.com/meta-llama/llama-models/blob/main/models/llama3_2/MODEL_CARD.md), [licence](https://github.com/meta-llama/llama-models/blob/main/models/llama3_2/LICENSE))
- Language: "English, German, French, Italian, Portuguese, Hindi, Spanish, and Thai are officially supported."
- Benchmarks (Meta, bf16): MMLU 5-shot 49.3, IFEval 59.5, BFCL V2 25.7, MGSM 24.5; MMLU 5-shot in Hindi 33.5 (Portuguese 39.8, Spanish 41.5). In the LFM2.5 harness IFEval is 52.37.
- Licence: Llama 3.2 Community License. Commercial use allowed; "If, on the Llama 3.2 version release date, the monthly active users ... is greater than 700 million monthly active users ... you must request a license from Meta". Attribution rules ("Built with Llama") apply (not quoted here).
- Template: Llama 3 header format, no thinking mode.

**9. Qwen3.5-0.8B** ([card](https://huggingface.co/Qwen/Qwen3.5-0.8B)): same card family as row 2. Non-thinking: MMLU-Pro 29.7, MMLU-Redux 48.5, IFEval 52.1, MMMLU 34.1. "Qwen3.5-0.8B operates in non-thinking mode by default." Apache-2.0. Weaker than Gemma 3 1B class on knowledge; kept as a size fallback (507,154,688 bytes).

**10. MiniCPM5-1B** ([card](https://huggingface.co/openbmb/MiniCPM5-1B))
- Language tags: `en`, `zh` only. Benchmarks: the card has no text table (comparison against LFM2.5-1.2B-Thinking and Qwen3.5-0.8B is described in prose). Apache-2.0. Standard `LlamaForCausalLM`. Hybrid reasoning with `enable_thinking`; No Think sampling temperature 0.7, top_p 0.95. Ranked last because Hindi is not claimed and no numbers are published in text.

**ref. Gemma 3 1B IT** (current). Same-harness numbers collected in section 5. Google's card lists "over 140 languages" ([mirror card](https://huggingface.co/unsloth/gemma-3-1b-it)) and for the 1B pretrained model Global-MMLU-Lite 24.9 and XQuAD 43.9. Licence: "gemma" terms (HF tag).

## 2. Top 3 to A/B on the phone against Gemma 3 1B

Same 45 questions, same retrieval, thinking off, record per run: score, English / Hinglish / Hindi split, first-token time, tokens per second, peak RSS. Use low temperature (0.1 for LFM, 0.2-0.3 for Qwen) because the failures to fix are copying and arithmetic.

| # | Model | Download URL | Bytes | Why | Watch |
|---|---|---|---|---|---|
| 1 | LFM3-1.7B QAD Q4_0 | https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-QAD-Q4_0.gguf | 1,049,615,680 | Highest IFEval / IFBench / Multi-IF on any card here, lists Hindi, small KV cache (11 attention layers), vendor trains a "answer from retrieved documents, or decline" recipe | Needs llama.cpp b11960 or newer (vendored copy is older). Over-refusal risk (closed-book abstention 92.93). Revenue line $10M. 1.05 GB is just above the 1.0 GB ideal |
| 2 | Qwen3.5-2B Q4_0 | https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_0.gguf | 1,214,873,856 | Loads today (`qwen35`); non-thinking by default; 201-language claim; Apache-2.0; knowledge and multilingual scores far above Qwen3-1.7B (MMLU-Pro 55.3 vs 40.2, MMMLU 56.9 vs 46.7) | Largest file, tightest memory: 1.21 GB plus 270 MB embedder against 1.7-2.5 GB free. IFEval non-thinking only 61.2. Fallback: Qwen3.5-0.8B Q4_0, https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_0.gguf (507,154,688 bytes) |
| 3 | LFM2.5-1.2B-Instruct QAD Q4_0 | https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf | 695,755,488 | Loads today (`lfm2`); same size as the current Gemma file; fastest decode in vendor phone numbers (70 vs 40 tok/s for Qwen3-1.7B); IFEval 86.23 vs Gemma 3 1B 63.25 in one harness | Hindi not claimed; if it fails Devanagari questions it still tells you how much of the gain is the model and how much is Hindi |

Why these three: #1 is the best expected quality, #2 is the best expected multilingual quality that runs with no llama.cpp change, #3 is the cheapest swap (same memory and speed class as Gemma, no code change). Both LFM models share a family, so #1 vs #3 also shows what LFM3 adds over LFM2.5.

Next in line, one A/B each if the top 3 disappoint (all load at b10770):
- Granite 4.0 1B Q4_0, https://huggingface.co/ibm-granite/granite-4.0-1b-GGUF/resolve/main/granite-4.0-1b-Q4_0.gguf, 974,984,960 bytes. Apache-2.0, built-in documents prompt, no Hindi claim.
- Granite 4.0 H 1B Q4_0, https://huggingface.co/ibm-granite/granite-4.0-h-1b-GGUF/resolve/main/granite-4.0-h-1b-Q4_0.gguf, 868,316,384 bytes.
- Falcon-H1-1.5B-Instruct Q4_0, https://huggingface.co/tiiuae/Falcon-H1-1.5B-Instruct-GGUF/resolve/main/Falcon-H1-1.5B-Instruct-Q4_0.gguf, 913,968,352 bytes. Lists Hindi; licence needs the Acceptable Use Policy passed on and the exact version is unverified.
- OCC-RAG-0.6B Q4_0, https://huggingface.co/occ-ai/OCC-RAG-0.6B-GGUF/resolve/main/OCC-RAG-0.6B-Q4_0.gguf, 381,563,008 bytes; OCC-RAG-1.7B Q4_0, https://huggingface.co/occ-ai/OCC-RAG-1.7B-GGUF/resolve/main/OCC-RAG-1.7B-Q4_0.gguf, 1,054,420,096 bytes. Needs prompt and output parsing work; English-first.
- Llama 3.2 1B Instruct Q4_0, https://huggingface.co/unsloth/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_0.gguf, 773,025,824 bytes. The only one with an official Hindi MMLU number (33.5), and a weak IFEval.

## 3. Rejected

| Model | Reason (source) |
|---|---|
| Gemma 4 E2B / E4B / 12B / 26B-A4B / 31B | Too big. E2B official `gemma-4-E2B_q4_0-it.gguf` is 3,349,516,256 bytes ([HF API](https://huggingface.co/api/models/google/gemma-4-E2B-it-qat-q4_0-gguf?blobs=true)); you measured 2.84 GB for another file. No Gemma 4 below E2B exists on the Hub (search "gemma-4" under author google, 2026-11-22) |
| Gemma 3n E2B | Too big (your measurement) |
| Gemma 3 270M IT, FunctionGemma 270M | Size fits, quality does not: in the Apertus card average, gemma-3-270m-it 0.289 vs gemma-3-1b-it 0.406 ([card](https://huggingface.co/swiss-ai/Apertus-v1.1-1.5B-Instruct)) |
| LFM2.5-2.6B | Q4_0 is 1,593,894,912 bytes (over the limit) and "is a pure reasoning model that always thinks" ([card](https://huggingface.co/LiquidAI/LFM2.5-2.6B)); M0 cannot turn thinking off. It does list Hindi |
| LFM2.5-1.2B-Thinking | Thinking model; extra tokens on CPU. Same size as the Instruct |
| LFM2.5-350M, Granite 4.0 H 350M, Falcon-H1-0.5B | Not evaluated for QA by me; Q4_0 files are 219,309,792 / 216,073,120 / 304,466,208 bytes ([LFM2.5-350M](https://huggingface.co/api/models/LiquidAI/LFM2.5-350M-GGUF?blobs=true), [Granite H 350M](https://huggingface.co/api/models/ibm-granite/granite-4.0-h-350m-GGUF?blobs=true), [Falcon-H1-0.5B](https://huggingface.co/api/models/tiiuae/Falcon-H1-0.5B-Instruct-GGUF?blobs=true)). Only Qwen3.5-0.8B kept, as a size fallback |
| Granite 4.1 3B, Granite 4.2 3B | 4.2: `granite-4.2-3b-Q4_0.gguf` 2,129,118,752 bytes (4.1 3B not sized) ([HF API](https://huggingface.co/api/models/ibm-granite/granite-4.2-3b-GGUF?blobs=true)); too big |
| Granite SWASH 2B | English-language base model, no instruct version ([card](https://huggingface.co/ibm-granite/granite-swash-2b)) |
| SmolLM3-3B | 3,075,098,624 params; Q4_K_M 1,915,305,312 bytes ([ggml-org/SmolLM3-3B-GGUF](https://huggingface.co/api/models/ggml-org/SmolLM3-3B-GGUF?blobs=true)); languages en, fr, es, it, pt, zh, ar, ru, no Hindi |
| SmolLM2-1.7B-Instruct | English only (HF tag `en`) ([HF API](https://huggingface.co/api/models/HuggingFaceTB/SmolLM2-1.7B-Instruct)); 0.348 in the Apertus average, below Gemma 3 1B |
| Phi-4-mini-instruct | 3,836,021,760 params; Q4_K_M 2,491,874,272 bytes ([unsloth GGUF](https://huggingface.co/api/models/unsloth/Phi-4-mini-instruct-GGUF?blobs=true)); no smaller Phi found (newest Microsoft text model is Aion, below) |
| Aion-1.0-Instruct-2.3B (Microsoft, 2026-11-18) | `model_type: aion_instruct`, not in `llama-arch.cpp`; 2.29B params; languages en, de, es, pt, it, fr, zh, ja, no Hindi ([HF API](https://huggingface.co/api/models/microsoft/Aion-1.0-Instruct-2.3B)) |
| Ministral 3 3B | 3,849,090,048 params ([HF API](https://huggingface.co/api/models/mistralai/Ministral-3-3B-Instruct-2512)); too big |
| NVIDIA Nemotron 3 Nano 4B | Q4_0 2,528,598,176 bytes; licence "other" ([unsloth GGUF](https://huggingface.co/api/models/unsloth/NVIDIA-Nemotron-3-Nano-4B-GGUF?blobs=true)) |
| Tiny Aya (global / fire / earth / water) | 3,349,227,520 params; CC-BY-NC-4.0 (HF tag on fire and global); `tiny-aya-fire-q4_0.gguf` 2,034,490,976 bytes ([HF API](https://huggingface.co/api/models/CohereLabs/tiny-aya-fire-GGUF?blobs=true)). Non-commercial and too big |
| Hunyuan-0.5B / 1.8B-Instruct | Arch `hunyuan-dense` is supported, but the licence: "THIS LICENSE AGREEMENT DOES NOT APPLY IN THE EUROPEAN UNION, UNITED KINGDOM AND SOUTH KOREA" and use outside the Territory is "unlicensed and unauthorized" ([LICENSE](https://huggingface.co/tencent/Hunyuan-1.8B-Instruct/blob/main/LICENSE.txt)); a worldwide Play Store release is not covered |
| Hy-MT2-1.8B | Translation model ([HF API](https://huggingface.co/api/models/tencent/Hy-MT2-1.8B)), not a question-answering model |
| ERNIE-4.5-0.3B-PT | 360,748,032 params; languages en, zh only ([HF API](https://huggingface.co/api/models/baidu/ERNIE-4.5-0.3B-PT)) |
| EXAONE 4.0 1.2B | Licence "EXAONE AI Model License Agreement 1.2 - NC": "The Licensee is expressly prohibited from using the Model, Derivatives, or Output for any commercial purposes" ([LICENSE](https://huggingface.co/LGAI-EXAONE/EXAONE-4.0-1.2B/blob/main/LICENSE)); languages en, ko, es |
| MobileLLM-Pro, MobileLLM-R1 / R1.5, MobileMoE | Gated; licences `fair-noncommercial-research-license` / `other`; English only; custom arch (`MobileLLMP1ForCausalLM`) for Pro; R1 / R1.5 are math reasoning models; MobileMoE-L is 5.3B params ([MobileLLM-Pro](https://huggingface.co/api/models/facebook/MobileLLM-Pro), [MobileMoE-L-SFT](https://huggingface.co/api/models/facebook/MobileMoE-L-SFT)) |
| MiniCPM5-2B | Q4_K_M 1,561,318,368 bytes, over the limit; languages en, zh ([HF API](https://huggingface.co/api/models/openbmb/MiniCPM5-2B-GGUF?blobs=true)) |
| Sarvam-1 (2B) | Text-completion base model, "cannot be used directly as a chat or an instruction-following model"; "Sarvam non-commercial license" ([card](https://huggingface.co/sarvamai/sarvam-1)) |
| Sarvam-30B / 105B | MoE; `sarvam-30b` Q4_K_M is six shards totalling 19,570,785,664 bytes ([HF API](https://huggingface.co/api/models/sarvamai/sarvam-30b-gguf?blobs=true)). The sarvamai Hub listing (2026-11-22) has no open model smaller than Sarvam-1 (2,525,087,744 params) |
| BharatGen Param-1-2.9B-Instruct | 2,860,693,504 params; `model_type: parambharatgen` not in `llama-arch.cpp` ([HF API](https://huggingface.co/api/models/bharatgenai/Param-1-2.9B-Instruct)). Other BharatGen LLMs: Param-1-5B, 7B, Param2-17B-A2.4B |
| AI4Bharat | Author listing (2026-11-22) shows IndicBERT, IndicTrans, ASR, TTS and a 2B vision model (BrailleQwen-2B); no chat LLM under 2B |
| Krutrim-1 / Krutrim-2 | Krutrim-1-instruct 7,345,967,616 params, MPT arch; Krutrim-2-instruct is Mistral arch (size not opened); licence "other" ([HF API](https://huggingface.co/api/models/krutrim-ai-labs/Krutrim-1-instruct)) |
| NVIDIA Nemotron-4-Mini-Hindi-4B-Instruct | 4,190,509,056 params, licence "other", 2024 ([HF API](https://huggingface.co/api/models/nvidia/Nemotron-4-Mini-Hindi-4B-Instruct)); too big |
| Community Hinglish / Hindi fine-tunes (e.g. `ManasAIDev/lfm3-1.7b-hinglish-GGUF`, mradermacher Llama-3.2-1B-Hinglish) | Card says "Detailed training dataset composition, hyperparameters, evaluation results, and benchmark scores should be added when verified"; no numbers, and the LFM3 derivative still falls under the LFM licence despite the card's `apache-2.0` tag ([card](https://huggingface.co/ManasAIDev/lfm3-1.7b-hinglish-GGUF)). Not verified |
| Apertus-v1.1-1.5B-Instruct | Apache-2.0, claims "1811 natively supported languages", arch `apertus` supported, but on its own card's table it averages 0.382 vs gemma-3-1b-it 0.406 and IF 0.434 vs 0.509 ([card](https://huggingface.co/swiss-ai/Apertus-v1.1-1.5B-Instruct)); GGUF only from a third party (mradermacher) |
| EuroLLM-1.7B-Instruct | Lists Hindi, Apache-2.0, 2024; average 0.291 and IF 0.222 in the Apertus table ([card](https://huggingface.co/swiss-ai/Apertus-v1.1-1.5B-Instruct)) |
| Pleias-RAG-1B / 350M / SLM-RAG | "main European languages: French, German, Italian, Spanish, Polish, Latin and Portuguese"; custom special-token format ([card](https://huggingface.co/PleIAs/Pleias-RAG-1B)) |
| Youtu-LLM-2B | `model_type: youtu` not in `llama-arch.cpp`; licence "other" ([HF API](https://huggingface.co/api/models/tencent/Youtu-LLM-2B)) |
| BitNet b1.58 2B4T | English only; the file is `ggml-model-i2_s.gguf` (1,187,801,280 bytes); `GGML_TYPE_I2_S` is not in the vendored `ggml.h` (only `TQ2_0`) ([HF API](https://huggingface.co/api/models/microsoft/bitnet-b1.58-2B-4T-gguf?blobs=true)) |
| Qwen3.6 / 3.8, Hy4 | Only large models found (Qwen3.6 27B and 35B-A3B; Qwen3.8 27B and larger; Hy4-flash 220B params) ([Qwen3.8 search](https://huggingface.co/api/models?author=Qwen&search=Qwen3.8), [Hy4-flash](https://huggingface.co/api/models/tencent/Hy4-flash)); no small size found on 2026-11-22. Qwen3.5 has 0.8B, 2B, 4B, 9B small sizes |

## 4. Same-harness comparisons (the only numbers safe to compare)

Instruction following, Liquid's harness, [LFM2.5-1.2B-Instruct card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct) (vendor):

| Model | IFEval | IFBench | Multi-IF | MMLU-Pro | GPQA |
|---|---|---|---|---|---|
| LFM2.5-1.2B-Instruct | 86.23 | 47.33 | 60.98 | 44.35 | 38.89 |
| Granite 4.0-1B | 79.61 | 21.00 | 43.65 | 33.53 | 24.24 |
| Qwen3-1.7B (instruct) | 73.68 | 21.33 | 56.48 | 42.91 | 34.85 |
| Gemma 3 1B IT | 63.25 | 20.47 | 44.31 | 14.04 | 24.24 |
| Llama 3.2 1B Instruct | 52.37 | 15.93 | 30.16 | 20.80 | 16.57 |

Other IFEval values for Gemma 3 1B differ by card (61.48 on the [Falcon-H1 card](https://huggingface.co/tiiuae/Falcon-H1-1.5B-Instruct)), so differences under about 3 points between models are noise.

Context-grounded QA, [OCC-RAG paper Table 2](https://arxiv.org/abs/2606.00683) (vendor; In-Acc = gold answer appears in output; ConFiQA tests whether the model follows the passage over its own memory; Refusal = correct abstention on unanswerable questions). Non-thinking unless noted:

| Model | HotpotQA | MuSiQue | TAT-QA (tables) F1 | ConFiQA | Refusal |
|---|---|---|---|---|---|
| gemma-3-1b-it | 30.8 | 12.8 | 53.6 | 62.1 | 2.2 |
| Qwen3-0.6B | 34.8 | 13.2 | 62.5 | 59.7 | 6.3 |
| Qwen3-1.7B | 47.7 | 20.1 | 74.4 | 64.8 | 54.7 |
| Qwen3-4B | 60.6 | 33.1 | 76.9 | 69.7 | 64.1 |
| OCC-RAG-0.6B | 57.6 | 36.6 | 75.0 | 79.9 | 86.9 |
| OCC-RAG-1.7B | 60.9 | 38.2 | 81.0 | 81.4 | 87.2 |

These are English benchmarks. LFM, Granite, Falcon and Qwen3.5 are not in this table.

Multilingual average, [Apertus-v1.1 card](https://huggingface.co/swiss-ai/Apertus-v1.1-1.5B-Instruct) (vendor; Average of MMLU, TruthfulQA, Arc, IF, LogiQA; the card does not say which languages): Qwen3-1.7B 0.457, gemma-3-1b-it 0.406, Qwen3-0.6B 0.401, Apertus-1.5B 0.382, SmolLM2-1.7B 0.348, EuroLLM-1.7B 0.291, gemma-3-270m-it 0.289.

Qwen3.5 family, non-thinking, [Qwen3.5-2B card](https://huggingface.co/Qwen/Qwen3.5-2B):

| Model | MMLU-Pro | MMLU-Redux | IFEval | MMMLU |
|---|---|---|---|---|
| Qwen3-1.7B | 40.2 | 64.4 | 68.2 | 46.7 |
| Qwen3.5-2B | 55.3 | 69.2 | 61.2 | 56.9 |
| Qwen3.5-0.8B | 29.7 | 48.5 | 52.1 | 34.1 |

## 5. Memory and speed notes

- File size is not the whole footprint. Add KV cache, compute buffers and the 270 MB embedder. LFM3 (11 attention layers of 24) and Qwen3.5-2B (6 attention layers of 24) keep a small KV cache; Llama-style models (Llama 3.2, MiniCPM5, Granite dense) keep a KV cache in every layer. Peak RSS on the Nord CE4: not measured for any candidate.
- Speed on the Nord CE4: not measured. The only phone CPU numbers found are Liquid's (S25 Ultra, section 1b row 3). Liquid's LFM3 claim ("At 32K context, LFM3-1.7B prefills at least 2.5x faster and decodes at least 1.8x faster than every compared model") was measured with GPU offload on a Ryzen AI Max+ 395, an M5 Max and an iPhone 17 Pro, not on an Android CPU ([card](https://huggingface.co/LiquidAI/LFM3-1.7B)).
- Hybrid designs (LFM, Qwen3.5 DeltaNet, Granite H, Falcon-H1) need their llama.cpp CPU kernels to be good on Arm; LFM2 ran at 70 tok/s decode on a Snapdragon CPU per Liquid. For the others on Arm: not measured.

## 6. Not verified

- Hinglish quality of every model. No vendor reports it.
- Any Hindi number for LFM3, Qwen3.5, Falcon-H1 and Gemma 3 1B. Searches for sub-2B Hindi comparisons (IndicIFEval arXiv 2602.22125, IndicParam arXiv 2512.00333) did not give per-model sub-2B numbers on the pages opened.
- Which Falcon licence text governs Falcon-H1.
- Where M0's 720 MB Gemma 3 1B file comes from (Google's repo file is 1,003,541,152 bytes).
- Liquid blog posts and the Qwen3.5 blog were not opened; only HF cards, licences, templates and GGUF headers.
- Whether the llama.cpp bump from the vendored commit to b11960+ breaks M0's JNI layer. Not tried (read-only task).
