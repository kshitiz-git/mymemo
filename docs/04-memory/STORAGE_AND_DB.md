# M0 — Storage and Database

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `docs/02-architecture/ARCHITECTURE.md`

> **As built, 2026-11-10.** The schema that ships is `core/data/.../db/Schema.kt` (`DB_VERSION` 8,
> forward-only migrations in `M0DatabaseHelper`). Vector storage differs from this document: there is no
> `sqlite-vec` and no `vectors` virtual table. Vectors are float32 BLOBs in `vector_meta.vector_bytes`,
> 768 dimensions by default, and similarity is computed in Kotlin. See the note under §2.4. The
> `memories` table is described in `PERSONAL_MEMORY_ARCHITECTURE.md` §3. Other tables were not
> re-compared column by column in this pass.

---

## 1. One file

Everything M0 knows lives in a single SQLite database in the app's private internal storage:

```
<filesDir>/m0.db
```

Not Room-with-a-side-vector-store. Not two databases. One file, with FTS5 and `sqlite-vec` loaded
as extensions, so hybrid retrieval is a single SQL statement over one consistent snapshot.

**What is NOT in it:** the user's files. M0 stores a content URI and a hash. A 4 MB PDF costs about
400 bytes here.

### Why not Room

Room is excellent and would be the default choice. It is rejected because:

- FTS5 **external-content** tables and `sqlite-vec` virtual tables both need raw SQL that Room's
  compiler does not model well, so half the schema ends up in raw statements anyway.
- The hybrid query joins an FTS5 virtual table, a vec virtual table and three normal tables in one
  statement with a CTE. Expressing that through DAOs adds indirection and hides the query plan,
  which is the thing that most needs to stay visible on a 4 GB phone.
- Migrations here are unusually consequential (vector invalidation, §7) and are clearer written by
  hand.

We use `androidx.sqlite` with a hand-written schema and hand-written migrations. Repository
interfaces in `:core:data` keep the raw SQL from leaking upward.

---

## 2. Schema

### 2.1 `documents` — one row per source object

```sql
CREATE TABLE documents (
    id              INTEGER PRIMARY KEY,
    uri             TEXT    NOT NULL,          -- content:// URI, persisted permission
    display_name    TEXT    NOT NULL,
    mime_type       TEXT    NOT NULL,
    sha256          TEXT    NOT NULL UNIQUE,   -- dedup key
    size_bytes      INTEGER NOT NULL,
    page_count      INTEGER,                   -- NULL for non-paged
    source_kind     TEXT    NOT NULL,          -- 'file' | 'chat' | 'manual'
    category        TEXT,                      -- derived; see §4
    thumb_path      TEXT,                      -- 128px WebP in filesDir, or NULL
    added_at        INTEGER NOT NULL,          -- epoch ms, when M0 saw it
    file_modified_at INTEGER,                  -- from the file itself
    pass_a_done_at  INTEGER,                   -- text+QR+entities complete
    pass_b_done_at  INTEGER,                   -- embeddings complete
    ocr_confidence  REAL,                      -- mean, 0..1, NULL if not OCR'd
    deleted_at      INTEGER                    -- soft delete; purged by a job
);
CREATE INDEX idx_documents_category ON documents(category) WHERE deleted_at IS NULL;
CREATE INDEX idx_documents_added   ON documents(added_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX idx_documents_passb   ON documents(pass_b_done_at) WHERE pass_b_done_at IS NULL;
```

`sha256` being `UNIQUE` is the entire dedup mechanism. The same photo in Downloads and in WhatsApp
Images is one document.

The two `pass_*_done_at` columns make ingestion resumable: on restart, find the work that has no
timestamp and continue. Process death mid-import loses at most one file.

### 2.2 `chunks` — text units for retrieval

```sql
CREATE TABLE chunks (
    id           INTEGER PRIMARY KEY,
    document_id  INTEGER NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    page         INTEGER,                      -- 1-based, NULL if not paged
    ordinal      INTEGER NOT NULL,             -- order within the document
    text         TEXT    NOT NULL,
    char_start   INTEGER NOT NULL,             -- offset into the page's text
    char_end     INTEGER NOT NULL
);
CREATE INDEX idx_chunks_doc ON chunks(document_id, ordinal);
```

`page` plus `char_start` is what lets a source citation open the PDF **at the right page with the
matched line highlighted**, rather than just opening the file. Use case U4 depends on this column
existing from day one.

### 2.3 `chunks_fts` — keyword search

```sql
CREATE VIRTUAL TABLE chunks_fts USING fts5(
    text,
    content='chunks',
    content_rowid='id',
    tokenize='unicode61 remove_diacritics 2'
);
```

External content: FTS5 indexes `chunks.text` without storing a second copy. Triggers keep it in
sync on insert, update and delete.

`unicode61 remove_diacritics 2` is chosen over `porter` deliberately. Porter stemming helps English
prose and actively hurts here — it would mangle identifier-like tokens, and M0's corpus is short
labelled fields far more than it is prose. Diacritic folding matters for the "global from day one"
requirement.

### 2.4 `vectors` — semantic search

```sql
CREATE VIRTUAL TABLE vectors USING vec0(
    chunk_id  INTEGER PRIMARY KEY,
    embedding int8[256]
);

CREATE TABLE vector_meta (
    chunk_id  INTEGER PRIMARY KEY REFERENCES chunks(id) ON DELETE CASCADE,
    model_id  TEXT NOT NULL       -- e.g. 'embeddinggemma-308m-q-256d'
);
CREATE INDEX idx_vector_meta_model ON vector_meta(model_id);
```

**`model_id` on every vector is not optional.** It is how M0 detects that the embedder changed and
that the stored vectors are meaningless. See §7.

`int8[256]` rather than `float[768]` is a ~12× storage reduction: 256 dimensions via EmbeddingGemma's
Matryoshka truncation, then int8 quantization. 30,000 chunks costs roughly 8 MB.

**As built, 2026-11-10.** Only `vector_meta` exists:

```sql
CREATE TABLE vector_meta (
    chunk_id     INTEGER PRIMARY KEY REFERENCES chunks(id) ON DELETE CASCADE,
    model_id     TEXT NOT NULL,
    vector_bytes BLOB              -- little-endian float32, embedding dimension x 4 bytes
);
CREATE INDEX idx_vector_meta_model ON vector_meta(model_id);
```

The dimension comes from the embedder GGUF (768 for EmbeddingGemma 300M); `LocalModelManager` rewrites a
legacy 256 to 768. A vector is 3,072 bytes, so 30,000 chunks are about 92 MB, not 8 MB. Search reads every
row for the active `model_id` and computes cosine similarity in Kotlin
(`intelligence/.../engine/RetrievalPipeline.kt:423-456`), keeping results above a similarity floor. That is
fine for tens of vectors and unmeasured for thousands. `model_id` on every row works as described.
`vector_meta` rows go away through `ON DELETE CASCADE` when the purge deletes the chunk (§3 below, which matches the code).

### 2.5 `entities` — the exact values. **The most important table.**

```sql
CREATE TABLE entities (
    id            INTEGER PRIMARY KEY,
    type          TEXT    NOT NULL,   -- 'GSTIN'|'PAN'|'IFSC'|'ACCOUNT_NO'|'AADHAAR'|...
    value         TEXT    NOT NULL,   -- normalised, exactly as it must be returned
    value_masked  TEXT,               -- for types that must never render in full
    label         TEXT,               -- nearby text: "Current A/c", "Savings"
    document_id   INTEGER REFERENCES documents(id) ON DELETE CASCADE,
    chunk_id      INTEGER REFERENCES chunks(id)    ON DELETE CASCADE,
    page          INTEGER,
    char_start    INTEGER,
    char_end      INTEGER,
    confidence    REAL    NOT NULL,   -- 0..1; see ENTITY_EXTRACTION_RULES.md §6
    checksum_ok   INTEGER NOT NULL,   -- 1 validated, 0 failed, -1 no checksum exists
    valid_from    INTEGER,            -- epoch ms if a date was found on the document
    superseded_by INTEGER REFERENCES entities(id),
    is_current    INTEGER NOT NULL DEFAULT 1,
    created_at    INTEGER NOT NULL
);
CREATE INDEX idx_entities_type_current ON entities(type, is_current, confidence DESC);
CREATE INDEX idx_entities_value        ON entities(type, value);
CREATE INDEX idx_entities_doc          ON entities(document_id);
```

This table is why M0 can answer in 50 ms without a model. "What is my GST number" is:

```sql
SELECT value, document_id, page, confidence
FROM   entities
WHERE  type = 'GSTIN' AND is_current = 1 AND checksum_ok = 1
ORDER  BY confidence DESC, created_at DESC;
```

`superseded_by` + `is_current` + `valid_from` are what make use case U5 ("what was my *old* bank
account?") answerable. Superseding is never a delete — the old row stays, flagged.

`value_masked` exists because some identifiers should not render in full by default. Aadhaar is
stored masked (`XXXX XXXX 1234`) and the full value is **never** persisted — see
`ENTITY_EXTRACTION_RULES.md` §7.

### 2.6 `qr_codes`

```sql
CREATE TABLE qr_codes (
    id          INTEGER PRIMARY KEY,
    document_id INTEGER NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    format      TEXT NOT NULL,      -- 'QR_CODE' | 'CODE_128' | ...
    raw_value   TEXT NOT NULL,
    parsed_kind TEXT,               -- 'upi' | 'url' | 'vcard' | 'text'
    parsed_label TEXT,              -- e.g. the payee name out of a upi:// URI
    bounds      TEXT                -- JSON rect, to crop the QR out of the image
);
CREATE INDEX idx_qr_doc ON qr_codes(document_id);
```

`bounds` lets "show me my business UPI QR" return a **cropped, scannable QR** rather than the whole
messy screenshot it was found in. That is the difference between the feature working and merely
existing.

### 2.7 `memories` — things the user said, not files

```sql
CREATE TABLE memories (
    id          INTEGER PRIMARY KEY,
    text        TEXT    NOT NULL,
    kind        TEXT    NOT NULL,   -- 'note' | 'fact' | 'reminder'
    category    TEXT,
    pinned      INTEGER NOT NULL DEFAULT 0,
    source_kind TEXT    NOT NULL,   -- 'chat' | 'manual'
    message_id  INTEGER REFERENCES messages(id) ON DELETE SET NULL,
    document_id INTEGER REFERENCES documents(id) ON DELETE SET NULL,
    occurs_at   INTEGER,            -- parsed date for reminders
    created_at  INTEGER NOT NULL,
    deleted_at  INTEGER
);
```

`ON DELETE SET NULL` on `message_id` is decision 2.7 made physical: **deleting a chat does not
delete the memories it produced.** The memory survives and loses only its backlink.

The backlink is what MVP 2.6 shows: `memories` LEFT JOIN `messages` LEFT JOIN `chats` gives the
Memory detail screen a "From chat" card (first 120 characters of the user's message, its date, an
"Open chat" button). After a chat is deleted the message row is gone, so `source_kind='chat'` with a
NULL `message_id` reads as "The chat was deleted": no excerpt, no button, only the memory's own date.
Keeping the excerpt past that point would need a column on `memories` (a schema change, not made).

Memories are chunked, FTS-indexed and embedded exactly like document text, so one retrieval path
covers both files and typed facts. A memory becomes a `documents` row with `source_kind='chat'`
so that everything downstream — search, filters, citation — works without a special case.

### 2.8 `chats` and `messages`

```sql
CREATE TABLE chats (
    id         INTEGER PRIMARY KEY,
    title      TEXT,                -- derived from the first user message
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    pinned     INTEGER NOT NULL DEFAULT 0,
    deleted_at INTEGER
);

CREATE TABLE messages (
    id         INTEGER PRIMARY KEY,
    chat_id    INTEGER NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
    role       TEXT    NOT NULL,    -- 'user' | 'assistant'
    text       TEXT,
    answer_json TEXT,               -- serialised answer card, if this was an answer
    route      TEXT,                -- 'exact' | 'lookup' | 'vague' — for debugging
    latency_ms INTEGER,
    created_at INTEGER NOT NULL
);
CREATE INDEX idx_messages_chat ON messages(chat_id, created_at);
```

`route` and `latency_ms` are stored because the central performance claim — that most queries never
load a model — needs to be measurable in the field rather than assumed.

### 2.9 `entity_aliases` — the router's vocabulary, as data

```sql
CREATE TABLE entity_aliases (
    alias TEXT PRIMARY KEY,     -- 'gst', 'gstin', 'gst number', 'जीएसटी', 'khata'
    type  TEXT NOT NULL
);
```

Shipped seeded and updatable, so a new phrasing or language does not need a code release.

### 2.10 `settings`

Single-row key/value. Deliberately tiny — the product's position is that settings are a failure.

---

## 3. Deletion

Two-stage, and it must be verifiable.

1. **Soft delete** — set `deleted_at`. The item vanishes from every query immediately.
2. **Purge** — a `WorkManager` job actually deletes the row. `ON DELETE CASCADE` then removes
   chunks, which cascades to `vector_meta`, and FTS5 triggers remove the index rows. `entities` and
   `qr_codes` cascade from `documents`.

After purge, run `VACUUM` so freed pages return to the filesystem rather than staying in the file.

**The MVP acceptance test requires proving this in SQL**, not asserting it: delete a document, then
confirm zero surviving rows in `chunks`, `chunks_fts`, `vectors`, `vector_meta`, `entities` and
`qr_codes` for that id. A privacy product that leaves embeddings behind after a delete is lying.

---

## 4. Category derivation

`documents.category` is derived, never asked for. Priority order, first match wins:

| Category | Trigger |
|---|---|
| `IDS` | A PAN, Aadhaar or passport-shaped entity was extracted |
| `BANK` | An IFSC or account number was extracted |
| `BUSINESS` | A GSTIN, CIN or registration number was extracted |
| `INSURANCE` | A policy-number pattern, or "policy"/"insurance" in the text |
| `BILLS` | An invoice/receipt pattern, or an amount + date + "invoice"/"bill" |
| `QR` | The document contains a decoded barcode and little else |
| `NOTES` | `source_kind` is `chat` or `manual` |
| `OTHER` | Nothing matched |

Re-derived whenever entities change for that document. Cheap, and it means the seven chips in the
UI are always populated without the user tagging anything.

---

## 5. Pragmas

```sql
PRAGMA journal_mode = WAL;      -- ingestion writes while the UI reads
PRAGMA synchronous  = NORMAL;   -- WAL makes this safe enough; FULL is too slow for batch ingest
PRAGMA foreign_keys = ON;       -- the cascade deletes above depend on this
PRAGMA temp_store   = MEMORY;
PRAGMA cache_size   = -8000;    -- ~8 MB. Modest: this must coexist with a 529 MB model.
PRAGMA mmap_size    = 67108864; -- 64 MB
```

`cache_size` is deliberately small. On a 4 GB device the page cache competes with model weights,
and losing an inference to an OOM kill is far worse than a slower query.

---

## 6. Encryption

**v1 ships without database encryption**, and this must be stated plainly rather than implied
otherwise:

- The database is in app-private internal storage, unreadable by other apps on a non-rooted device.
- Android device encryption already protects it at rest when the device is locked.
- SQLCipher costs a native dependency, a measurable read penalty on a budget CPU, and a key
  management story that would push M0 toward the passphrase-on-every-launch UX the product exists
  to avoid.
- The **export file is always encrypted** (§8), because that is the artefact that actually leaves
  the device.

This is a defensible position but it is a trade-off, not an absence of risk. A rooted device or a
full device backup exploit exposes the database. If M0 later adds a lock screen, SQLCipher becomes
the right call at that point — not before.

---

## 7. Migrations, and the one that is dangerous

Ordinary schema migrations are numbered, forward-only, and written by hand in `:core:data`.

The dangerous case is not a schema change. It is an **embedder change**:

```
on startup:
  active  = Embedder.modelId
  stored  = SELECT DISTINCT model_id FROM vector_meta

  if stored is empty            → nothing to do
  if stored == {active}         → nothing to do
  otherwise:
      1. DO NOT delete the old vectors and DO NOT block the UI.
      2. FTS5 keyword search keeps working throughout — the app is never dead.
      3. Enqueue a re-embed job: for each chunk whose vector_meta.model_id != active,
         re-embed and replace, in batches, resumable, charging-preferred.
      4. Until a chunk is re-embedded, exclude it from vector search but keep it in FTS.
      5. Surface honest progress. Never a silent multi-hour background burn.
```

Getting this wrong means a user opens the app after an update and their memory appears to be gone.
That is the single worst failure this product can have, and it is a migration bug, not a model bug.

---

## 8. Export format

One file, `*.m0`:

```
magic     "M0BK"        4 bytes
version   uint16
kdf       argon2id params (salt, t, m, p)
nonce     12 bytes
ciphertext  AES-256-GCM over a zstd-compressed tar of:
              manifest.json      schema version, counts, created_at
              m0.db              the database
              thumbs/            thumbnails
tag       16 bytes
```

Notes:

- The key is derived from a **user passphrase** via Argon2id. Android Keystore keys cannot leave
  the device, so a Keystore-wrapped backup would be undecryptable on a new phone — which defeats
  the entire purpose.
- **Original files are not included.** The export carries M0's knowledge, not the user's document
  library, which may be many gigabytes. On import, documents whose URIs no longer resolve are
  marked `missing` — their extracted values, entities and text all still answer questions, and the
  UI says the original file is not on this device.
- That last point must be explained in the export UI. A user who expects their PDFs back and gets
  an index will feel cheated.
