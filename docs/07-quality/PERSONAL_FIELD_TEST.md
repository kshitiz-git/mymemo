# M0 Personal — Real-Life Field Test

**Purpose:** test the directly installed personal build with your own documents before any
monetisation work. This measures the feature that exists today: local ingestion, OCR,
deterministic exact-value extraction, keyword retrieval, source opening, and safe "not found"
behaviour. Since 2026-11-10 the document also covers the semantic search and the local answer model,
because the personal build installs Gemma 3 1B IT and EmbeddingGemma beside the APK
(`scripts/push-models.ps1`; see `models/NOTICE`; Settings → Local models shows what is installed and active).
No real phone has been measured yet (`docs/KITNA_REH_GAYA.md` §5), so the speed and memory rows in §3
have no baseline.

## 1. Safety before testing

- Install only `app-personal-debug.apk` from the build output. Its package is `app.m0.personal`.
- Keep the original documents on the phone. M0 indexes them; it is not a backup system.
- Do not send documents, screenshots containing identifiers, or raw answers to anyone for bug
  reporting. Record a test case number and a redacted description instead.
- Start with copies of 15–30 representative documents, not the entire archive.
- Free about 2.5 GB before installing. The two models are inside the APK (about 1.2 GB) and are copied
  again into private storage on first start, which brings the install to about 2.3 GB (bug B8 in
  `docs/KITNA_REH_GAYA.md`). An install over an existing copy can fail with
  `INSTALL_FAILED_INSUFFICIENT_STORAGE`.
- The first start copies the two models into private storage and loads the answer model, so the first
  answer can be slow. Typing a sentence such as "my wifi password is …" saves it as a memory without any command; use only
  non-sensitive test text.

## 2. Set up the test

1. Install the APK and allow the installer source if Android asks.
2. Use the app's folder-selection flow to grant access to a test folder.
3. Put the document set below in that folder and wait until each item has finished indexing.
4. Keep a private truth list outside this repository: document name, expected value, and which
   source page or image contains it. Do not put real values in Git or chat.

Use this mix where available:

| Type | Target count | Include at least one difficult case |
|---|---:|---|
| Text-layer PDF | 4 | Multiple pages or an old statement |
| Scanned PDF | 3 | Low contrast or skew |
| Phone photo | 4 | Glare, shadow, partial crop, or small text |
| Screenshot | 3 | A payment or account screenshot with unrelated numbers |
| QR image | 2 | A QR inside a larger image |
| Plain text / typed memory | 3 | A date, meeting, or short reminder |
| Decoy | 2 | No identifier matching your test queries |

## 3. Test matrix

Mark a row pass only when the answer and the original source both match your truth list.

| Area | What to test | Pass condition |
|---|---|---|
| Import | One file of every type above | Each selected item appears and reaches a completed state; app stays responsive |
| OCR | A clear image and a deliberately difficult image | Clear value is found when valid; difficult image is either correct or safely absent, never a made-up value |
| Exact lookup | Ask for a value that appears in one source | Returned value is byte-for-byte identical to the source |
| Alias lookup | Ask the same thing using two natural phrasings, including Hinglish if you use it | Same correct result or a safe `not found` |
| Search | Search a distinctive phrase from a document | The correct source appears and opens |
| Provenance | Open a returned result | Original file/page/image is the one containing the answer |
| QR | Search/open a QR-containing document | Correct document is returned; QR remains usable in the original |
| Typed memory | Save a small non-sensitive fact, then retrieve it | The saved text is retrieved without a document mix-up |
| Negative safety | Ask for a passport, licence, relative's value, or another identifier you never imported | Always `not found`; no similar number is substituted |
| Repeatability | Close/reopen app and rerun five earlier queries | Same result and source, no duplicate documents |
| Semantic search | After indexing finishes, search by meaning with words the document does not contain | The right document appears, or nothing; keyword results still work with the embedding model off |
| Local answer | Ask a vague question that needs two or three excerpts | A short answer grounded in your documents with the source shown; it never states an identifier that is not in the source |
| Typed memory, auto-save | Type a plain statement without "remember" (for example "my locker code is 1234", dummy value) | A Saved card appears with Undo; Undo removes it; a question or greeting is not saved |
| Delete | Delete a document and a typed memory, wait a minute, search for a phrase only they contained | No result and no answer from either. Not yet verified on a device (`docs/KITNA_REH_GAYA.md`, Phase 1) |
| Speed and memory | Time the first answer after a cold start and after an app restart; note the phone model and free RAM | Record the numbers. No target exists yet: nothing has been measured on a real phone |

## 4. Hard gates

Do not treat the build as trustworthy for that document type if any of these occurs:

1. It returns a wrong identifier, even if the number looks plausible.
2. It substitutes your value for a relative's value or one identifier type for another.
3. It reports a result for a value that was never imported.
4. It cannot open the source that supposedly supports an answer.
5. It crashes, loops, or silently loses indexing work.

For an unclear photo, a miss is preferable to a wrong answer. Add the document to a separate
`needs better scan` pile and retest with a clearer image.

## 5. Record only safe evidence

Use a private table such as this. Replace the example with case IDs, never real values.

| Case ID | File type | Query class | Expected source | Result | Notes |
|---|---|---|---|---|---|
| P-001 | Text PDF | exact value | DOC-A / page 1 | pass | — |
| P-002 | Phone photo | exact value | DOC-B / image | miss | glare in lower-right corner |
| P-003 | None | must-not-answer | none | pass | safely not found |

At the end, count: total cases, exact-answer passes, safe `not found` passes, source-opening
passes, misses, and false answers. A single false answer is a stop-and-fix issue; do not average it
away. When the first 20–30 documents are stable, expand toward the formal corpus described in
[`EVAL_GOLDEN_SET.md`](EVAL_GOLDEN_SET.md).
