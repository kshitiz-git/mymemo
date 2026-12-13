# Folder → ask anything: RAG plan

Status: in progress, 2026-11-10. Owner decision (2026-11-10): path A — keep M0's ingest and search,
rebuild the answer path as retrieval-augmented generation, take ideas from jegly/Box.

## Goal

The user picks a folder. M0 reads every file in it (text, PDF, photo OCR), keeps it in sync on its
own, and answers any question about it from several passages at once, naming the files it used.

Acceptance:
1. A question whose answer is spread over two files gets one answer that cites both (`[1]`, `[2]`)
   and the answer card lists both files.
2. A question the files do not cover gets "not in your files" plus the closest passages, never an
   invented answer.
3. A file added to, changed in, or removed from the folder is reflected without pressing re-scan
   (within the periodic window, or on next app open).
4. Exact identifiers (account numbers, IDs) keep their checksum-validated path unchanged.

## Why the old chat answer was weak (code, 2026-11-10)

| Cause | Where |
|---|---|
| Only the single top chunk reached the model | `LocalChatRepository.kt` `toGeneratedPayloadOrNull`, `groundingFacts = listOf(found.value)` |
| That chunk was cut to 240 characters | `RetrievalPipeline.kt` `MAX_EXCERPT_LENGTH = 240` |
| No citation instruction; the card holds one source | `IdentityManager.buildSystemPrompt`; `AnswerPayload.Found.source` |
| A model answer containing "does not contain" was thrown away for the raw excerpt card | `toGeneratedPayloadOrNull` phrase list |
| No automatic folder sync; changed files leave stale chunks; deleted files are never removed | `IngestionScheduler` has no periodic work; `TwoPassIngestionEngine.discover` is SHA-only |

## What the research found

Techniques judged for a 1B–4B on-device model with a 2–4k context (sources in the research notes
below):

| Technique | Verdict |
|---|---|
| Multi-chunk RAG with numbered citations (Box, Gemini File Search) | Build now |
| Sufficient-context abstention (Google Research, ICLR 2025; Agentic RAG, Jun 2026) | Build now, cheap form: the prompt tells the model to answer `NOT_IN_FILES` when the passages do not cover the question; the app turns that into a "not in your files" card with the closest passages |
| Contextual chunk headers (Anthropic Contextual Retrieval, Sep 2024) | Phase 2: deterministic header (file name, page) prepended to chunks at index time; needs a re-index |
| One bounded query-rewrite retry (Google Agentic RAG) | Phase 2, after a local eval set exists |
| CAG, KAG, GraphRAG, LightRAG, PageIndex, OKF, Speculative RAG, REFRAG, MUVERA | Rejected: need the whole corpus in context, a strong LLM to build or walk an index, cloud, or trained components |

The "Google system better than RAG" is most likely Google Cloud's Open Knowledge Format (Jun 2026),
a markdown knowledge-file format with no retrieval mechanism, or Google Research's Agentic RAG with a
Sufficient Context Agent (Jun 2026, "up to 34%" on FramesQA with Gemini agents). Only the
sufficient-context idea transfers to a 1B model.

## Phase 1 (this change)

| Slice | Files | Change |
|---|---|---|
| A. Answer path | `intelligence/.../engine/RetrievalPipeline.kt`, `app/.../data/LocalChatRepository.kt`, `core/data/.../identity/IdentityManager.kt` | Public `retrieveTopChunks(query, k)` (fused FTS + vector, full chunk text, at most 3 chunks per document); retrieval branch builds `AnswerPayload.Grounded` from up to `maxGroundingFacts` chunks; prompt numbers sources with file name and asks for `[n]` citations and the `NOT_IN_FILES` sentinel; JSON persistence of the new payload; pending-file count |
| B. Answer card | `core/design/.../component/AnswerCard.kt`, `feature/chat/.../ChatScreen.kt` | Render `Grounded`: answer text, "Sources" list numbered like the citations, tap opens the file; "not in your files" variant; "N files still being read" line |
| C. Folder sync | `ingest/.../worker/IngestionWorker.kt`, `ingest/.../engine/TwoPassIngestionEngine.kt`, `ingest/.../worker/IngestionScheduler.kt`, `app/.../M0Application.kt` | Periodic unique scan + scan on app start; skip hashing when size and modified time are unchanged; soft-delete documents whose file disappeared or was replaced, then purge |

Shared contract, committed first: `AnswerPayload.Grounded(answer, sources, foundInFiles,
pendingFileCount)` in `core/domain/.../model/Models.kt`.

Exact-identifier answers (`Found` with confidence ≥ 0.9 from the entity path) keep today's card.

Built 2026-11-10: a721ed9 (card), 9e90718 (answer path), e218a5e (folder sync), c8bc26d (below).

Added after the Box review (c8bc26d):
- EmbeddingGemma task prompts. The model card asks for `task: search result | query: ` on queries
  and `title: {title | none} | text: ` on documents
  (https://ai.google.dev/gemma/docs/embeddinggemma/model_card, read 2026-11-10); M0 sent bare
  text. The file name is the title, which gives each vector a contextual header for free. Vectors
  are keyed by `Embedder.indexKey`, so the old bare vectors are deleted and rebuilt.
- Relaxed keyword leg: the FTS query is implicit AND (OR breaks Devanagari on Android FTS4), so a
  long question often matched nothing. Chat retrieval now searches each term alone when the strict
  search finds too few chunks and ranks by how many terms a chunk contains.

What Box actually does: its Android repo does not contain the RAG code (searched 281 files and 361
commits, 2026-11-10); the README credits PocketSage, which sends 4 unnumbered chunks with a fixed
"I don't know" sentence and shows sources as a chip. Neither emits inline `[n]` citations.

## Phase 2 (next)

1. Local eval set: 30 questions over a fixed test folder, expected file per question.
2. Contextual chunk headers in the FTS index (the vector side got the file-name title in c8bc26d).
3. Query-rewrite retry when the answer is `NOT_IN_FILES`.
4. Model choice: Gemma 3 4B or a Gemma 4 E2B GGUF, measured on the Nord CE4 (RAM, tokens/s).
