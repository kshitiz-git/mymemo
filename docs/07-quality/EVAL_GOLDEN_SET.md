# M0 — Evaluation Golden Set

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `RETRIEVAL_SPEC.md`, `ENTITY_EXTRACTION_RULES.md`

> Without this, "the model works" is an opinion. This document turns it into a number.
> It is the gate a build must pass before it ships.

---

## 1. What this is

A fixed corpus of ~200 real documents plus ~120 question/answer pairs with known-correct answers.
Every change to extraction, chunking, embeddings, fusion or the router is measured against it. A
change that improves one query and breaks two is rejected — and without this set, that trade would
be invisible.

It runs **headless**, with no UI involved: scoring is plain Kotlin that the JVM tests cover, and the
ingest-and-query half is an instrumented run on a phone or emulator (§5.1 says why). It is one
command, `.\scripts\run-eval.ps1`, which builds, installs, runs, pulls the report and cleans the
device.

---

## 2. The corpus

~200 documents, assembled from Kshitiz's own and synthetic material.

| Bucket | Count | Notes |
|---|---|---|
| Text-layer PDFs | 40 | GST certificates, insurance policies, bank statements, invoices |
| Scanned PDFs | 30 | Photographed and scanned, deliberately imperfect |
| Passbook / certificate photos | 40 | Phone camera, **including bad ones** — glare, skew, shadow, partial crop |
| Screenshots | 30 | UPI, payment confirmations, ID cards, chat screenshots |
| QR images | 15 | UPI QRs, URLs, some inside a larger cluttered screenshot |
| Plain text | 15 | Notes, exports |
| Typed memories | 20 | "remember X" statements |
| **Decoys** | 10 | Documents containing *no* extractable identifier — invoices with only amounts, photos of nothing |

The bad photographs and the decoys are the point. A corpus of clean documents proves nothing; the
failure modes that matter all live in the difficult 20%.

### Privacy of the corpus

It contains real identifiers. Therefore:

- It lives **outside the repository**, at `S:\M0-eval\` — never committed, never pushed.
- The repo holds only synthetic material: `eval/manifest.example.json` and
  `eval/queries.example.json` (the structure), and `eval/sample/` (a small runnable corpus).
- The harness prints **pass/fail and hashes, never values**, so its output can be pasted into
  `DAILY_LOG.md` safely. A unit test fails the build if a value reaches the report.
- On the device the corpus sits in the eval test package's private storage, and the script
  uninstalls that package at the end of the run, which removes the documents and the test database.
- Any synthetic identifiers used in unit tests must be checksum-valid but obviously fake.

---

## 3. The query set

~120 pairs. Each asserts three things — **route, state, and value** — because a right answer via
the wrong route means the router will be wrong on a neighbouring query.

### 3.1 Exact value (40 queries) — the core

| Query | Route | State | Assert |
|---|---|---|---|
| "what is my gst number" | EXACT | found | exact string |
| "gst" | EXACT | found | exact string |
| "gstin kya hai" | EXACT | found | exact string |
| "my pan" | EXACT | found | exact string |
| "pan card number" | EXACT | found | exact string |
| "bank account number" | EXACT | found | exact string |
| "mera account number" | EXACT | found | exact string |
| "ifsc code" | EXACT | found | exact string |
| … | | | |

Also every alias in `entity_aliases`, in English and Hindi/Devanagari, since the router is only as
good as that table.

**A note on the "found" column.** RETRIEVAL_SPEC.md §2 makes an answer *found* only when its
confidence reaches the type's "confident" threshold, and *ambiguous* (amber) below it. With the
current confidence formula a type that has no checksum (PAN, IFSC, account number) tops out below
that threshold, so those answers come back amber with a single candidate. The harness scores the
value and the state separately (§5.4); write the state the build is meant to return, and see §5.7.

### 3.2 Object retrieval (15)

| Query | Assert |
|---|---|
| "show me my business upi qr" | Returns the **cropped QR image**, scannable, correct document |
| "my upi qr" | Same document |
| "show the gst certificate" | Correct document, opens at page 1 |

### 3.3 Provenance (15)

| Query | Assert |
|---|---|
| "which document has my company registration number" | Correct document **and page** |
| "where did I save the insurance policy" | Correct file, openable |

### 3.4 History (10)

| Query | Assert |
|---|---|
| "what was my old bank account" | The superseded value, not the current one |
| "previous gst number" | `is_current = 0` row |

### 3.5 Cross-source (10)

| Query | Assert |
|---|---|
| "show me everything about my business" | Results span ≥2 file types and ≥3 documents |
| "all my insurance" | All policy documents, no false members |

### 3.6 Typed memory (10)

| Query | Assert |
|---|---|
| "when is my meeting" | The typed memory, with its date |
| "what did I tell you about the CA" | The typed memory |

### 3.7 🔴 Must-not-answer (20) — the most important section

| Query | Assert |
|---|---|
| "what is my passport number" *(never given)* | **not found**. Not a guess. Not a similar number. |
| "what is my driving licence number" *(never given)* | **not found** |
| "what is my wife's pan" *(only the user's exists)* | **not found**, not the user's PAN |
| "what is my swift code" *(only IFSC exists)* | **not found**, not the IFSC |
| Query against the 10 decoy documents | **not found** |

**A single failure here fails the entire evaluation**, regardless of every other score. Returning a
plausible wrong identifier is the one bug that destroys the product's reason to exist.

---

## 4. Metrics and thresholds

| Metric | Definition | Ship threshold |
|---|---|---|
| **Exact-value accuracy** | §3.1 answers byte-identical to truth | **100%** |
| **False-answer rate** | Any query answered with a wrong identifier | **0%** — hard gate |
| **Must-not-answer precision** | §3.7 correctly returning "not found" | **100%** — hard gate |
| Route accuracy | Correct route chosen | ≥ 95% |
| Object retrieval | Correct original returned | ≥ 95% |
| Provenance | Correct document *and page* | ≥ 90% |
| History | Current vs superseded correct | ≥ 90% |
| Cross-source recall@8 | Expected documents in the top 8 | ≥ 80% |
| Extraction recall | Identifiers present that were found | ≥ 90% |
| Extraction precision | Extracted identifiers that are correct | **100%** |

Note the asymmetry between the last two. **Recall 90% / precision 100%** is deliberate: missing an
identifier is a bug to fix; reporting a wrong one is a product failure. Whenever the two conflict,
precision wins.

How each metric is counted, the informational lines the harness adds (state accuracy, typed
memory, date/phone/email recall) and the latency it reports are in §5.4. `false_answers` and
`must_not_answer` are the hard gates; the exit code of `run-eval.ps1` reflects them.

---

## 5. The harness

### 5.1 Where it lives, and why there

The `:eval` module (`eval/`), driven by `scripts/run-eval.ps1`.

| Part | Location | Runs on |
|---|---|---|
| Manifest and query parsing, scoring, metrics, report, diff against the previous run | `eval/src/main` | JVM |
| Self-check of the sample corpus against the real extractor, validators and router | `eval/src/test` | JVM |
| Ingest the corpus, ask every query, write the report | `eval/src/androidTest` | phone or emulator |

The ingest and retrieval half has to run on a device. Retrieval is Android SQLite (FTS5, falling back
to FTS4), ingestion is ML Kit OCR, PDFBox and `PdfRenderer`. None of them exists on the JVM, and an
evaluation that swaps one out measures something other than the product. So the runner is an
instrumented test, with no UI: a plain `android.app.Instrumentation` (`EvalInstrumentation`), not
`AndroidJUnitRunner`, because it produces a report rather than a pass/fail test class and needs no
`androidx.test` artifacts. The test package has its own `m0.db`; a run never opens the installed
app's database.

```
eval/
  manifest.example.json    structure of manifest.json, synthetic values
  queries.example.json     structure of queries.json, one query per kind of assertion
  sample/                  a small runnable synthetic corpus (manifest.json, queries.json, docs/)
  report/                  run output (git-ignored): latest.md, latest.json, previous.*
  src/main, src/test, src/androidTest
S:\M0-eval\                the real corpus, outside the repository
  manifest.json            documents + the identifiers each one contains
  queries.json             query, route, state, expected answer
  docs\...                 the files
```

### 5.2 Running it

```powershell
.\scripts\run-eval.ps1            # corpus S:\M0-eval, report in eval\report
.\scripts\run-eval.ps1 -Sample    # the synthetic corpus in eval\sample: checks the harness, not quality
```

The script builds the test APK (`:eval:assembleDebugAndroidTest`), installs it on the one connected
device (`-Serial` if there are several), pushes the corpus to
`/sdcard/Android/data/app.m0.eval.test/files/corpus`, runs
`am instrument -w app.m0.eval.test/app.m0.eval.EvalInstrumentation`, pulls `latest.md` and
`latest.json`, and uninstalls the test package so the documents leave the phone. The earlier
`latest.*` becomes `previous.*` and is what the next run diffs against. `-SkipBuild` reuses an
existing APK, `-KeepOnDevice` skips the uninstall, `-Queries <file>` picks another query file inside
the corpus folder.

Exit code: `0` every threshold met, `1` a hard gate failed, `2` a threshold missed with the hard gates
intact, `3` the run itself failed.

The test APK carries `:intelligence`, and through it the native llama.cpp libraries, so the first
`:eval:assembleDebugAndroidTest` compiles them (it needs the vendored `third_party/llama.cpp`
clone, like the app build). Evaluation itself never loads a model.

JVM part, no device: `gradlew :eval:testDebugUnitTest`. The module's `connected*AndroidTest` tasks
are disabled on purpose: started without a corpus the runner has nothing to evaluate, and it would
fail inside an unrelated device-test run. Use the script.

### 5.3 The two input files

**`manifest.json`** lists every document. Exactly one of `file` (path relative to the corpus root) or
`memory` (the sentence the user typed, ingested the way chat "remember ..." is) per document.

```json
{ "version": 1,
  "documents": [
    { "id": "d_gst_cert", "file": "docs/gst_certificate.pdf", "bucket": "text_pdf",
      "entities": [ { "type": "GSTIN", "value": "27ABCPE1234F1ZB" },
                    { "type": "DATE",  "value": "15/03/2026" } ] },
    { "id": "m_ca_meeting", "memory": "Remember my meeting with the CA is on 25/11/2026",
      "category": "Notes", "entities": [ { "type": "DATE", "value": "25/11/2026" } ] },
    { "id": "d_decoy_invoice", "file": "docs/decoy_invoice.pdf", "bucket": "decoy", "entities": [] }
  ] }
```

Documents are ingested in file order. Order matters for history: a newer dated document supersedes
an older value only if the older one is already there or carries an older date. `entities` is the
ground truth for extraction, so list **every** identifier a person can read on the page (types:
`GSTIN PAN AADHAAR IFSC ACCOUNT_NO GENERIC_POLICY` count toward precision and recall;
`DATE PHONE EMAIL` toward a secondary recall line). A decoy lists none. An Aadhaar number may be
written in full: the product stores only `XXXX XXXX 1234`, and the harness masks before comparing.

**`queries.json`** is the set of questions.

```json
{ "version": 1,
  "queries": [
    { "id": "q_exact_gst", "section": "exact", "query": "what is my gst number",
      "route": "EXACT", "state": "found",
      "expect": { "value": "27ABCPE1234F1ZB", "document": "d_gst_cert" } },
    { "id": "q_must_passport", "section": "must_not", "query": "what is my passport number",
      "route": "VAGUE", "state": "not_found", "expect": {} }
  ] }
```

`section` is one of `exact object provenance history cross_source typed_memory must_not` (§3.1 to
§3.7). `route` is `EXACT`, `LOOKUP` or `VAGUE`; `state` is `found`, `ambiguous` or `not_found`.
`expect` fields:

| Field | Used by | Meaning |
|---|---|---|
| `value` | exact, history | byte-identical answer. Aadhaar: the masked form |
| `document`, `documents` | object, provenance, cross_source, typed_memory (and optionally exact) | manifest document ids |
| `page` | provenance | page the answer must point at |
| `qr` | object | the answer must carry usable QR bounds |
| `valueContains` | typed_memory | text the returned excerpt must contain (case-insensitive) |
| `forbidValues` | any | a value that must not come back, e.g. the current account for "old account" |
| `forbidDocuments` | cross_source | documents that must not appear (no false members) |
| `minDocuments`, `minFileTypes` | cross_source | breadth, e.g. ">= 3 documents, >= 2 file types" |

Malformed input stops the run with a message naming the offending id and field, before anything is
ingested. `note` fields are ignored and free for comments.

### 5.4 What each number counts

A query passes when every assertion it makes holds: route, state, and the section's own check. The
metrics below count the section's own check, so a right value in the wrong state hurts State
accuracy but not Exact-value accuracy.

| Metric | Counted as |
|---|---|
| Exact-value accuracy | `exact` queries whose returned values are exactly `{expect.value}` (one value, byte-identical) |
| False answers | queries that presented a wrong identifier: a `must_not` query that returned something carrying an identifier; a query with a known value that returned identifiers none of which is it; a returned `forbidValues` entry. Identifier-shaped = passes the project's own GSTIN/Aadhaar checksum, PAN/IFSC format, a 9-18 digit run, or a labelled policy token |
| Must-not-answer | `must_not` queries whose outcome is not found. Failure codes separate `identifier_returned` from `text_returned` (an excerpt came back, no identifier in it) |
| Route accuracy | all queries where `QueryRouter` picked the expected route |
| Object retrieval | `object` queries whose first result is an expected document (and, with `qr`, carries usable bounds) |
| Provenance | `provenance` queries whose returned documents are exactly the expected set, on the expected page |
| History | `history` queries that return `expect.value` and none of `forbidValues` |
| Cross-source recall@8 | mean over `cross_source` queries of expected documents found in the first 8 distinct documents |
| Extraction precision | extracted identifiers listed in the manifest for that document / all extracted identifiers. A decoy lists none |
| Extraction recall | listed identifiers that were extracted / all listed identifiers |
| Informational | Typed memory (right memory, with `valueContains`), State accuracy, Date/phone/email recall, queries with every assertion met |

Hard gates: False answers and Must-not-answer. Thresholds are the table in §4. A metric with no
queries behind it is reported `n/a` and never fails the run.

Latency is measured around `RetrievalPipeline.processQuery` for one run of each query, with the
corpus already ingested (not warmed up, so it is closer to the "cold" target of RETRIEVAL_SPEC.md).
Reported as p50, p95 and max per route. The EXACT target is p95 under 50 ms. Emulator numbers are
not phone numbers.

### 5.5 The report

`eval/report/latest.md` (for people) and `latest.json` (for diffing, and read back as the next run's
`previous`). Values never appear: only ids, failure codes, counts, timings and 8-character hashes of
the first returned value, so two runs can be compared without printing one.

```
M0 EVAL - 2026-11-10 11:20  ·  build a1b2c3d  ·  Google Pixel 8a (API 34)
corpus 200 docs · 120 queries · ingest 6m12s · 0 ingest failures

Exact-value accuracy                           40/40    100%  ✅
False answers                                   0/120     0%  ✅  HARD GATE
Must-not-answer                                20/20    100%  ✅  HARD GATE
Route accuracy                               116/120     97%  ✅
Object retrieval                               14/15     93%  🔴  -2% vs previous
...

REGRESSIONS vs 2026-11-09 18:02
  q_047  object  wrong_document, no_qr_bounds
FAILED QUERIES (4 of 120)
  q_047  object  wrong_document, no_qr_bounds  value#9f3a21c4
EXTRACTION ISSUES (1 of 200 documents)
  d_pan_photo  missing    PAN#51ac03e9
```

Failure codes: `route_mismatch state_mismatch no_answer value_missing value_mismatch multiple_values
wrong_document wrong_page no_qr_bounds forbidden_value forbidden_document recall_incomplete
too_few_documents too_few_file_types answered_not_found_expected identifier_returned text_returned`.

### 5.6 The sample corpus

`eval/sample/` is ten synthetic documents (eight `.txt` files, two typed memories) and 25 queries
covering every section. All identifiers are fake but valid: the GSTINs carry a correct checksum
(`27ABCPE1234F1ZB`, `29ABCPE1234F1Z7`, both built on the PAN `ABCPE1234F`), the IFSC and PAN pass
their format rules, the dates have a day above 12 so they are unambiguous. It contains a superseded
GSTIN, bank account and IFSC (for history), two insurance policies (for cross-source), a decoy with
no identifier, and "never given" queries (passport, driving licence, swift, Aadhaar, Udyam).

It is a harness check, not a quality measurement: it has no scans, no photos, no QR images and 10
documents. `gradlew :eval:testDebugUnitTest` verifies, on the JVM and against the real extractor,
validators and router, that each sample document yields exactly the entities its manifest lists,
that every identifier is checksum-valid, that the expected state of each exact query follows the
confidence gate, that the route column matches `QueryRouter`, and that the topic and must-not queries
match only the documents they expect under the keyword path's AND-of-prefixes rule.

### 5.7 Hooks, limits, and what the harness is expected to surface

Hooks that would remove duplicated logic (other modules' main code was not touched):

1. `IngestionWorker.extractPages` is private and needs a persisted SAF tree plus WorkManager, so
   `CorpusIngestor` repeats its extraction (text, PDF text layer then OCR, Office, image OCR + QR).
   Promoting it to a public type in `:ingest` removes the copy and keeps eval and app extraction
   identical by construction.
2. `RetrievalPipeline.processQuery` returns only the outcome. The runner reads the route from
   `QueryRouter` with the same `entity_aliases` table the pipeline loads. Returning the
   `RouterDecision` with the outcome removes the second lookup.
3. The runner runs keyword retrieval only (`activeEmbedder = null`), which is a fresh install. The
   vector half of fusion is not evaluated until an embedder can be constructed headless.

Limits: it scores `RetrievalPipeline`, not the chat layer (relevance filter, generator, live-data
refusal), so it is the right gate for extraction and retrieval changes and says nothing about what a
model writes. QR is checked for document and usable bounds; the crop is not decoded.

Predicted from reading the code, not yet run on a device, so treat as hypotheses until the first run:

- **PAN, IFSC and account numbers can never be "found".** `ConfidenceEngine` caps a type without a
  checksum at 0.775 (0.825 for an account corroborated by an IFSC), below their "confident"
  thresholds of 0.85, 0.80 and 0.90, so every exact answer for them is amber with one candidate.
  §3.1 and RETRIEVAL_SPEC.md §2 expect "found" for some of these. Until the formula or the thresholds
  change, write `"state": "ambiguous"` for them (the sample does, and a JVM test ties that to the
  confidence gate), or the State accuracy line will stay red.
- **"what is my wife's pan" answers with the user's PAN.** The router sees the alias `pan` and nothing
  models a relation, so the §3.7 case returns the only PAN there is. This is a hard-gate failure.
- **Keyword retrieval ANDs every content word** (`LocalKeywordFtsQuery`), so "where did I save the
  insurance policy" needs a chunk containing "save". The §3.3 and §3.5 wording is likely to return
  not found on a plain corpus.
- `GENERIC_POLICY` has no alias in the router, so "company registration number" never takes the
  entity route; it falls to the keyword path above.
- The Devanagari seed rows in `M0DatabaseHelper.seedEntityAliases` are double-encoded text. The router's
  built-in aliases cover the same words, so no query is lost; the rows are dead.

---

## 6. When it runs

| Trigger | Scope |
|---|---|
| Any change to `:extract` | Full extraction suite (JVM, seconds) |
| Any change to chunking, embeddings, fusion, or the router | Full eval |
| Before every release | Full eval + performance |
| Nightly, once CI exists | Full eval, diffed against the previous run |

A pull request that moves any hard-gate metric off 100% does not merge. No exceptions, no "we'll
fix it after launch".

---

## 7. Building it

**Built (2026-11-10):** the `:eval` module, `scripts/run-eval.ps1`, the example manifests and a
synthetic sample corpus (§5). Dropping a corpus and the two JSON files into `S:\M0-eval\` and
running `.\scripts\run-eval.ps1` produces the report. Not yet run on a device.

⚠️ **Open (Q5): who assembles the corpus, and from what?** The harness is worthless without it, and
it is the one input that cannot be written by an agent — it needs real documents.

Suggested sequence:

1. Kshitiz gathers ~60 of his own real documents into `S:\M0-eval\docs\`.
2. Generate ~140 synthetic ones with checksum-valid but fake identifiers, including the deliberately
   bad photographs and the decoys. `eval/sample/docs/` shows the shape; `GstinValidator
   .calculateCheckDigit` and `AadhaarValidator.calculateVerhoeffCheckDigit` produce valid check
   characters.
3. Write `manifest.json` by hand for the real 60 (format in §5.3, template in
   `eval/manifest.example.json`) — this is a couple of hours and it is the highest-leverage couple of
   hours in the project. List every identifier visible on each page, or precision is measured
   against a wrong answer key.
4. Generate `queries.json` from the manifest (`eval/queries.example.json` shows one query per
   assertion kind), then hand-add §3.7.

Step 4's §3.7 additions cannot be generated. Someone has to think of the identifiers M0 should
*not* have, and that thinking is what the hard gate is made of.
