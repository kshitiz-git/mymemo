# M0 — Retrieval

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `ARCHITECTURE.md`, `STORAGE_AND_DB.md`, `ENTITY_EXTRACTION_RULES.md`

---

## 1. The router

Every query — typed into Search or asked in Chat — passes through the same router first. The router
is a hash-map lookup and some regex. **It is not a model.**

```
normalise(query) → strip punctuation, lowercase, collapse whitespace, NFKC

match against entity_aliases          ← seeded data, updatable without a release
    'gst' 'gstin' 'gst number' 'जीएसटी'      → GSTIN
    'pan' 'pan card' 'pan number'            → PAN
    'account' 'account number' 'a/c' 'khata' → ACCOUNT_NO
    'ifsc' 'ifsc code'                       → IFSC
    'upi' 'qr' 'upi qr' 'scan code'          → QR
    ...

detect qualifiers
    'old' 'previous' 'purana' 'pehle'        → wants history
    'which' 'where' 'kaunsa' 'kahan'         → wants the document, not the value
    'all' 'everything' 'sab' 'saara'         → wants a set
```

| Condition | Route |
|---|---|
| Exactly one alias matched, no qualifiers, ≥1 current entity of that type exists | **EXACT** |
| An alias matched but with a qualifier, or 0 / >1 candidate values | **LOOKUP** |
| No alias matched | **VAGUE** |

Roughly 85% of real queries are expected to be EXACT. ⚠️ That number is an assumption, which is
exactly why `messages.route` and `messages.latency_ms` are stored — so it can be checked against
reality instead of believed.

### Why the router is not a model

Three reasons, in order of importance:

1. **A misrouted exact query is a correctness failure.** If a classifier sends "what is my GST
   number" down the generative path, the answer can be wrong. A hash map cannot make that mistake.
2. It would cost ~500 ms of model load plus inference to answer something a lookup answers in
   microseconds.
3. It would break the "opening Chat loads no model" property, and with it the battery and RAM story
   on a 4 GB device.

---

## 2. EXACT — no model, no search

```sql
SELECT e.value, e.value_masked, e.label, e.confidence, e.is_current,
       d.id AS doc_id, d.display_name, d.mime_type, e.page, e.char_start
FROM   entities e
JOIN   documents d ON d.id = e.document_id
WHERE  e.type = :type
  AND  e.checksum_ok != 0
  AND  d.deleted_at IS NULL
ORDER  BY e.is_current DESC, e.confidence DESC, e.created_at DESC;
```

Then:

| Result | Answer state |
|---|---|
| Exactly one current row, confidence ≥ the type's "confident" threshold | **found** |
| One current row below that threshold, or more than one current row | **ambiguous** (amber) |
| Zero rows | **not found** |

Target: **under 50 ms**, cold.

The QR case is the same shape against `qr_codes`, and returns the cropped image using the stored
`bounds` rather than a value.

---

## 3. LOOKUP — search, still no generation

The user wants the document, the history, or disambiguation. Run the hybrid search (§4) and render
the results, but do **not** load the generator to write prose about them.

| Query shape | Response |
|---|---|
| "what was my **old** bank account" | `is_current = 0` rows, newest first, each with its document |
| "**which** document has my registration number" | The document card, not the bare value |
| "**where** did I save the GST certificate" | The file, openable |

This route exists because these questions feel conversational but have exact answers. Sending them
to a 1B model would be slower and less reliable than a query.

---

## 4. VAGUE — hybrid retrieval, then the model

Only here does a model load.

```
query
  │
  ├─ FTS5:  SELECT rowid, rank FROM chunks_fts WHERE chunks_fts MATCH :q
  │         ORDER BY rank LIMIT 50
  │
  └─ vec:   embed(query) → SELECT chunk_id, distance FROM vectors
            WHERE embedding MATCH :v ORDER BY distance LIMIT 50
                    │
                    ▼
              RECIPROCAL RANK FUSION
                    │
                    ▼
              filters (category, type, date)
                    │
                    ▼
              top 8 chunks + their entities
                    │
                    ▼
              generator phrases the answer
```

**As built, 2026-11-10.** The `vec` branch is not a SQL statement over a `vectors` virtual table. The
code reads every `vector_meta` row for the active embedder, computes cosine similarity in Kotlin, drops
results under 0.50 (`MIN_SEMANTIC_SIMILARITY`) and keeps the best 50 (`semanticRankedChunks`,
`intelligence/.../engine/RetrievalPipeline.kt:423-456`). The keyword branch also keeps 50 rows. Fusion
runs in Kotlin (`fusion/ReciprocalRankFusion.kt`). With no embedder selected, the keyword branch runs
alone. See `STORAGE_AND_DB.md` §2.4. The "top 8 chunks" figure above was not re-checked in this pass.

### Reciprocal Rank Fusion

```
score(d) = Σ  1 / (k + rank_i(d))        k = 60
         over each ranked list that contains d
```

RRF is used instead of blending scores because BM25 relevance and cosine distance are not on
comparable scales, and normalising them requires tuning that would drift with the corpus. RRF uses
only the ranks, so it needs no calibration.

Its practical effect on this product: **"GST" is an abbreviation that BM25 nails and vectors
fumble; "my business papers" is the reverse.** Documents that both methods rank highly rise to the
top, which is exactly the behaviour wanted.

`k = 60` is the conventional default and is a tuning knob, not a truth. Sweep it against the golden
set before locking.

### Search-as-you-type

Decision 2.4 requires results while typing. But embedding a query costs a model.

```
every keystroke      →  FTS5 prefix query, LIMIT 20        (~5–20 ms, no model)
after 300 ms idle    →  vector search + RRF, results merge in
on submit            →  full pipeline
```

So the user always sees something immediately, and semantic results arrive a moment later without
a spinner. The embedder stays warm during an active search session and releases 30 s after the
last keystroke.

### What the generator is given

```
System: Answer only from the facts below. If they do not contain the answer,
        say you do not know. Never invent an identifier, number or date.
        One or two sentences. No preamble.

Facts:  [1] <chunk text>   (from <document>, page N)
        [2] ...
        Entities: GSTIN=27AAAPA1234A1Z5 (confidence 0.92)

Question: <rewritten query>
```

Even here, when an entity is present it is rendered into the answer card **from the entities table**,
not from the model's output. The model writes the sentence around it; the value itself is
substituted in. There is no path by which a generated token becomes a displayed identifier.

---

## 5. Filters

Applied after fusion, before the top-k cut, as SQL predicates:

| Filter | Column |
|---|---|
| Category chips | `documents.category` |
| File-type chips | `documents.mime_type` |
| Date range | `documents.added_at` or `file_modified_at` |
| Source | `documents.source_kind` |

Filters never change ranking, only membership. A filtered search returns the same order, minus
what was excluded — so toggling a chip feels like a filter and not a different search.

---

## 6. "Not found" — the differentiator

The most important behaviour in the product.

```
if route == EXACT and no rows          → NOT FOUND. Stop. Do not fall through to VAGUE.
if route == VAGUE and top RRF score < floor  → NOT FOUND
if the generator's draft contains a digit sequence that is not in the supplied
   facts                               → SUPPRESS the answer, render NOT FOUND
```

That third rule is a hard post-generation check, not a hope. Any numeric token in the model's
output that does not appear verbatim in the retrieved facts means the model invented something, and
the answer is discarded.

The UI renders this calmly: *"I've never been given this."* plus an **Add** button. Not an error,
not an apology, not a suggestion of what it might be.

---

## 7. Performance targets

⚠️ All targets, unmeasured until there is a build.

| Route | Target | Model loaded |
|---|---|---|
| EXACT | < 50 ms | no |
| LOOKUP | < 150 ms | no |
| Search keystroke (FTS5 only) | < 100 ms at 5,000 docs | no |
| Search + vector, after debounce | < 400 ms | embedder |
| VAGUE, generator warm | < 1.5 s | generator |
| VAGUE, generator cold | < 3.5 s | generator (load included) |

---

## 8. How this is verified

Every row of `docs/07-quality/EVAL_GOLDEN_SET.md` runs through this pipeline and asserts three
things: the **route taken**, the **answer state**, and the **exact value**. A query that returns the
right answer via the wrong route is a failure — it means the router will be wrong on a
neighbouring query.
