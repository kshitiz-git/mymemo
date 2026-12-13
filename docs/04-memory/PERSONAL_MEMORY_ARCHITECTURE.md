# M0 — Personal Memory Architecture

**Status:** proposed; §0, §3, §4 and §9 were corrected against the code on 2026-11-10 and say what is built · **Date:** 2026-09-04
**Depends on:** `docs/04-memory/STORAGE_AND_DB.md`, `docs/04-memory/RETRIEVAL_SPEC.md`
**Companion:** `docs/02-architecture/ADAPTIVE_DEVICE_ARCHITECTURE.md`

M0 already remembers *documents*. This document is about remembering *the user*: who they are, what
they are working on, how they like to be answered — locally, permanently, and without shipping the
whole conversation into every prompt.

---

## 0. What exists today, and what is missing

Honest starting point, read from the code and the database on 2026-09-04. The tables below were
re-checked against the code on 2026-11-10; the right-hand column says what is true now.

| Already built | State |
|---|---|
| `documents`, `chunks`, `chunks_fts` (FTS5/FTS4), `entities`, `vector_meta`, `memories`, `messages` | Working |
| Checksum-validated exact identifier extraction | Table held **0 rows** against 10 documents on the test data — the path exists but produced nothing there (bug B9 in `docs/KITNA_REH_GAYA.md`) |
| Keyword retrieval + local embeddings + reciprocal-rank fusion | Working |
| "remember …" written to `memories` by regular expression | Working (`LocalChatRepository.rememberCommand`, line 620) |
| **Auto-save of declarative text, no command needed** | Working, pattern based. `extractMemoryFact` (`app/.../data/LocalChatRepository.kt:815`, called from `sendMessage` at line 106) saves a message that is a key = value or "updated to / changed to / new X is Y" line, a "my … is …" / "mera … hai" line, a line with a fact verb (is, are, was, hai, tha, or a colon) and a word such as pass, pin, phone, email, address, birthday, meeting, flight, or a "meeting with Rohan at 4pm" style line. Questions, greetings and gibberish are skipped. The user sees a Saved card with Undo. It saves the whole sentence, so it can save a wrong or unwanted sentence |
| Conversation history in the prompt | Added 2026-09-04: last 4 messages, replayed verbatim (`RuntimeConfig.historyTurns` 4 × 300 characters at the legacy default) |

| Missing | State on 2026-11-10 |
|---|---|
| Memory inferred from conversation without a pattern match (preference, identity, project) | Not built. The auto-save above matches sentence shapes; it does not decide what kind of fact it saw |
| Memory types (preference, project, episodic, relationship) | Not built. `memories.kind` exists but `addTypedMemoryInTransaction` always writes `'note'` and category `Notes` (`core/data/.../repository/SqliteRepositories.kt:241`) |
| Supersession for memories | Not built. "my wifi pass is X" and "it changed to Y" are two rows. Identifiers inside the text do get entity supersession, because the note is run through the entity indexer |
| Retrieval *of memories* into the prompt | Partly. A saved memory is also a `documents` row (`m0://memory/<uuid>`, `source_kind` `manual` or `chat`) with one `chunks` row (`SqliteRepositories.kt:185-260`), so keyword search, the vector scan and the exact-value route find it like any document chunk. There is no always-on layer, no memory-specific ranking, and nothing reads the `memories` table itself when answering |
| A token budget for injected context | Not built for memory. The only caps are the legacy grounding limits (`maxGroundingFacts` 6 × `maxFactCharacters` 900) and the history limit in `RuntimeConfig` |
| User-visible inspect / forget / export | Partly. The Memory tab lists saved notes; they can be edited (`updateMemory`), pinned and deleted; deleting a chat asks whether to keep its memories; backup export exists. No forget-topic, no "turn memory off" switch |

Known gap, found 2026-11-10 and not in the audit list: `updateMemory` rewrites the memory's chunk
text, but no code path removes or recomputes that chunk's row in `vector_meta`, so after an edit the
semantic index still holds the vector of the old text until the chunk is deleted.

The gap is not "add a vector database". The retrieval machinery is already here. The gap is that
nothing decides what kind of fact a user statement is, nothing ranks memories apart from documents,
and nothing budgets them at answer time.

---

## 1. Principles

1. **Extraction must not cost a model call per message.** The 2026-09-04 measurements showed prefill
   dominating latency. A design where every user turn triggers an extra generation doubles the wait
   for something the user did not ask for. Deterministic first, model later, when the device is idle.
2. **Retrieval quality beats retrieval quantity.** Injecting five weakly-related memories costs
   tokens *and* misleads a 1 B model. A memory that does not clear a relevance floor is not injected.
3. **Every memory carries provenance.** Which message produced it, when, and with what confidence.
   A memory the user cannot trace is a memory they cannot correct.
4. **Forgetting is a first-class operation**, not a delete statement someone remembers to write.
5. **Exact values are still never generated.** This document adds conversational memory; it does not
   weaken `DECISIONS.md`'s rule that identifiers are extracted, validated and looked up.

---

## 2. Memory types

One table, one discriminator — not five tables. The categories differ in *how they are ranked and
expired*, not in their shape, and five tables would mean five retrieval paths to keep correct.

| Type | Example | Lifetime | Retrieval weight |
|---|---|---|---|
| `explicit` | "Remember I prefer short answers." | Never expires without user action | Highest. Always considered. |
| `preference` | User consistently asks for Hinglish | Decays if contradicted | High, and applied to *every* turn, not just matching ones |
| `identity` | Name, role, what they build | Long | High |
| `project` | "The M0 Android app", its constraints and decisions | Until the project goes quiet for 90 days | High when the topic matches |
| `episodic` | "On 4 Sept we fixed the emulator latency" | 180 days, then summarised | Medium, recency-weighted |
| `relation` | `user —works_on→ M0`, `user —avoids→ cloud storage` | Long | Used for expansion, not injected directly |

`relation` is the only structurally different one: it is an edge, and it is used to *find* other
memories rather than to be shown to the model. Storing it as a row with `subject`/`predicate`/`object`
columns keeps it in the same table.

---

## 3. Schema

Additive migration. Nothing existing is dropped.

**The `memories` table today** (`core/data/.../db/Schema.kt`, `CREATE_MEMORIES_TABLE`, `DB_VERSION` 8;
`STORAGE_AND_DB.md` §2.7 already describes it correctly):

```sql
CREATE TABLE memories (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    text TEXT NOT NULL,
    kind TEXT NOT NULL,                 -- exists; always written as 'note'
    category TEXT,
    pinned INTEGER NOT NULL DEFAULT 0,  -- exists; toggled by togglePin / updateMemory
    source_kind TEXT NOT NULL,          -- 'manual' or 'chat' (not the 'source' values proposed below)
    message_id INTEGER REFERENCES messages(id) ON DELETE SET NULL,
    document_id INTEGER REFERENCES documents(id) ON DELETE SET NULL,  -- the m0://memory/<uuid> row
    occurs_at INTEGER,                  -- exists; no code reads or writes it
    created_at INTEGER NOT NULL,
    deleted_at INTEGER
);
-- indexes: created_at (live rows), document_id, message_id
```

`kind` and `pinned` were part of the table from the start, so the two `ALTER TABLE` lines for them in the
original proposal are not needed. `kind` has no default; the code supplies `'note'`. **Still to build** is
everything in the block below except `kind` and `pinned`. Adding a column needs a `DB_VERSION` 9 step in
`M0DatabaseHelper.onUpgrade` using `addColumnIfMissing`, because `CREATE TABLE IF NOT EXISTS` never adds
columns to an existing database.

```sql
-- proposed, not built: extends the existing `memories` table
ALTER TABLE memories ADD COLUMN subject       TEXT;      -- 'user' or an entity name
ALTER TABLE memories ADD COLUMN predicate     TEXT;      -- 'prefers' | 'works_on' | 'knows' | ...
ALTER TABLE memories ADD COLUMN object        TEXT;      -- the value, for relation rows
ALTER TABLE memories ADD COLUMN confidence    REAL NOT NULL DEFAULT 1.0;
ALTER TABLE memories ADD COLUMN source        TEXT NOT NULL DEFAULT 'user_command';
                                              -- user_command | rule | model | document
ALTER TABLE memories ADD COLUMN is_current    INTEGER NOT NULL DEFAULT 1;
ALTER TABLE memories ADD COLUMN superseded_by INTEGER REFERENCES memories(id);
ALTER TABLE memories ADD COLUMN last_used_at  INTEGER;
ALTER TABLE memories ADD COLUMN use_count     INTEGER NOT NULL DEFAULT 0;
-- `kind` and `pinned` already exist (see above); only the values proposed for `kind` are new.

CREATE INDEX idx_memories_current ON memories(is_current, kind) WHERE deleted_at IS NULL;
CREATE INDEX idx_memories_subject ON memories(subject, predicate) WHERE deleted_at IS NULL;
```

**Vectors.** The original proposal gave memories a disjoint id space in `vector_meta`. The code does it
differently and the proposal is not needed: every saved memory already has a `chunks` row (through its
`m0://memory/<uuid>` document), `vector_meta` is keyed by `chunk_id` and `model_id`, and the embedder
indexes that chunk like any other. One index already serves documents and memories. A memory-specific
ranking would have to join `memories` to `chunks` through `memories.document_id`.

`is_current` + `superseded_by` reuse exactly the pattern `entities` already uses for a changed
identifier. Same idea, same query shape, one concept in the codebase instead of two.

---

## 4. Write path — how something becomes a memory

```
 user message
      │
      ├─── 1. EXPLICIT COMMAND  (regex, already built)
      │      "remember …", "yaad rakhna", "note that …"
      │      → memories(kind='explicit', confidence=1.0, source='user_command')
      │      → written synchronously, confirmed in the reply, undoable
      │
      ├─── 2. DETERMINISTIC RULES  (new, synchronous, microseconds)
      │      "my name is X"          → identity
      │      "I work on X"           → project / relation
      │      "I prefer X" / "don't"  → preference
      │      "I use <known tech>"    → relation(user, knows, X)
      │      → confidence 0.6, source='rule', never shown as confirmed
      │
      └─── 3. DEFERRED MODEL EXTRACTION  (new, asynchronous)
             Runs only when: charging OR battery > 50 %, screen off or app idle,
             thermal status NONE/LIGHT, and no generation in flight.
             Batches the last N unprocessed turns into ONE extraction call.
             → candidate memories, confidence from the model, source='model'
                       │
                       ▼
             ┌───────────────────────────────┐
             │ CANDIDATE GATE                │
             │  a. confidence ≥ 0.5          │
             │  b. not a question            │
             │  c. not transient ("today I'm │
             │     tired") — a stop-list     │
             │  d. dedupe: cosine ≥ 0.92     │
             │     against existing memories │
             │     of the same kind          │
             │  e. contradiction: same       │
             │     (subject,predicate) →     │
             │     supersede, don't duplicate│
             └──────────────┬────────────────┘
                            ▼
                    memories + vector row
```

**Why the deferred pass is batched and idle-gated.** One extraction call per user message would add a
full prefill+decode to every turn — the exact cost that made the app feel broken before 2026-09-04.
Batching twenty turns into one call, on a charging phone, costs the user nothing they can perceive.

**Why rules run synchronously and the model does not.** The rule path is free, so its result can be
available for the *very next* message. The model path is expensive, so its result is available later.
That asymmetry is correct: "my name is Kshitiz" should work immediately; "this user tends to prefer
short answers" can arrive tomorrow.

**As built, 2026-11-10.**

| Path in the diagram | In the code |
|---|---|
| 1. Explicit command | Built: `kind='explicit'`, confidence 1.0, `origin='user_command'` (the spec's `source` column is named `origin`). The reply is a Saved card with Undo |
| 2. Deterministic rules (identity, project, preference, relation) | Built for identity, project and preference (`MemoryRuleExtractor`), saved silently with a plain acknowledgement. `relation` is not built. The sentence-shape auto-save now writes `kind='note'`, confidence 0.8, `origin='rule'`, labelled "learned", and obeys the "Learn from chats" switch |
| 3. Deferred model extraction and the candidate gate | Not built (M5) |

---

## 5. Read path — how a memory reaches the model

```
current user message
      │
      ▼
┌──────────────────────────────────────────────────────────────────┐
│ 1. ALWAYS-ON LAYER (no search, no cost)                          │
│    pinned memories + kind IN ('explicit','identity','preference')│
│    where is_current = 1, capped at ALWAYS_ON_TOKENS              │
│    → these define who the assistant is talking to                │
└──────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────┐
│ 2. TOPIC RESOLUTION                                              │
│    Resolve pronouns and ellipsis against the last 2 turns before │
│    searching:  "usme memory ka kya karna tha?"                   │
│      → last assistant turn mentioned "Android architecture"      │
│      → search query becomes "Android architecture memory"        │
│    This is a rewrite of the SEARCH QUERY only. The model still   │
│    receives the user's original words.                           │
└──────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────┐
│ 3. HYBRID SEARCH  (reuses the existing ReciprocalRankFusion)     │
│    FTS keyword over memory text      ─┐                          │
│    vector search over memory vectors ─┼→ RRF → candidates        │
│    relation expansion (1 hop)        ─┘                          │
└──────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────┐
│ 4. RANK                                                          │
│    score = w1·similarity                                          │
│          + w2·recency(last_used_at)                               │
│          + w3·importance(kind, pinned, use_count)                 │
│          + w4·confidence                                          │
│    DROP everything below RELEVANCE_FLOOR. An empty result is a    │
│    correct result — better than three irrelevant memories.        │
└──────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────┐
│ 5. CONTEXT ASSEMBLY under a hard token budget                    │
│                                                                  │
│    memoryBudget = RuntimeConfig.contextTokens × 0.25             │
│    order: always-on → top-ranked memories → document facts       │
│    → history turns                                                │
│    Anything that does not fit is dropped from the BOTTOM, so     │
│    identity and explicit instructions are never the casualty.    │
└──────────────────────────────────────────────────────────────────┘
      │
      ▼
   prompt → model,   and every injected memory gets use_count += 1,
                     last_used_at = now
```

`memoryBudget` being a fraction of `RuntimeConfig.contextTokens` is the join between the two
documents: on a 4 GB phone running at context 1024, memory gets 256 tokens and the retrieval must be
ruthless; on a 12 GB phone at 4096 it gets 1024 and can afford to be generous. **The same code, two
behaviours, no branch.**

---

## 6. Conversational continuity

The target is that the user never repeats themselves. Three mechanisms, in increasing cost:

| Mechanism | Cost | Handles |
|---|---|---|
| Verbatim history, last N turns | Tokens only | "and one about snow" — verified working 2026-09-04 |
| Topic resolution (§5 step 2) | One local rewrite, no model | "usme memory ka kya karna tha?" across a gap |
| Memory retrieval (§5 steps 3–5) | One embedding + two SQL queries | "mere Android project mein ye problem aa rahi hai" days later |

**Session summarisation.** When a conversation exceeds the history window, the deferred pass writes
one `episodic` memory summarising it, and the verbatim turns age out. This is what keeps a
three-month-old conversation reachable without keeping three months of tokens.

**What is deliberately not done:** no automatic re-ranking of the entire memory store per turn, no
graph traversal beyond one hop, no "reflection" pass that rewrites memories about memories. Each of
those is a model call the user waits for, and none of them is justified before the basics are
measured.

---

## 7. Privacy and user control

The data never leaves the device, so the threat model is local: another app, another person holding
the phone, a backup.

```
Device
 ├── m0.db          conversations · memories · entities · vectors
 ├── files/local_models/*.gguf
 └── (no network permission in the personal flavour)
```

**Controls the user must have**, each mapped to a concrete operation:

| Control | Operation |
|---|---|
| See everything remembered | Memory tab lists every `memories` row, grouped by kind, with its source message |
| Correct one | Edit text → new row, old row `is_current = 0, superseded_by = new` |
| Forget one | Soft delete + **delete its vector row**, so it cannot be retrieved |
| Forget a topic | Delete every memory whose subject or relation matches |
| Clear everything | Existing local reset, extended to memory vectors |
| Turn memory off | A switch that stops the write path; retrieval then returns only documents |
| Export / import | Encrypted archive through the existing `BackupManager` / `BackupCryptoEngine` |

**Two rules that are easy to get wrong and must be tested:**

1. **Deleting a memory must delete its vector.** A soft-deleted row whose embedding still sits in the
   index will keep being retrieved and injected. The test asserts the vector count drops.
2. **A memory extracted from a document must not outlive the document.** Deleting a document cascades
   to memories with `source='document'` and that `document_id`.

**As built, 2026-11-10.** Rule 1 holds by a different route: deleting a memory soft-deletes both the
`memories` row and its linked `documents` row, and `DeletedContentPurgeWorker` then hard-deletes the
document, its chunks and `vector_meta` rows, and its entities (`purgeDeletedDocuments`,
`SqliteRepositories.kt:472`; commit `3d9c2a9`). That is covered by an instrumented test that has not been
run on a device. Rule 2 has nothing to apply to yet: no memory is extracted from a user document and no
`source='document'` value exists; the purge does delete any `memories` row whose `document_id` it
removes. The table above is met in code (not yet on a device): grouping by kind, forget-topic (soft
delete through the same path, so the purge removes vectors) and the "Learn from chats" switch landed
in `49a7e62`. "Correct one" still edits in place and invalidates the vector rather than writing a
new superseding row. Undo on a Saved card does not restore a row that the save superseded.

**Encryption.** The database sits in app-private storage, which is already protected from other apps.
Adding SQLCipher protects against an unlocked-device or ADB-backup scenario and costs measurable
read latency on low-end devices. That trade-off is worth measuring before committing — noted as an
open decision rather than assumed.

---

## 8. Failure modes

| # | Failure | Detection | Response |
|---|---|---|---|
| 1 | Model extracts a false memory | Confidence gate + user-visible list | Never auto-inject `source='model'` memories above confidence 0.8 without the "learned" label |
| 2 | Contradictory memories both active | Unique-ish `(subject, predicate)` check at write | Supersede, keep both rows, show the history |
| 3 | Memory retrieval injects noise | Relevance floor; log what was injected per turn | Empty is allowed; the floor is tuned from real transcripts |
| 4 | Embedding model changes | `model_id` on every vector row | Reindex memories; never compare across models |
| 5 | Memory table grows unbounded | Row count + prune job | Expire by kind (§2); summarise episodic; never silently drop `explicit` |
| 6 | Deferred extraction never runs | It is gated on charging/idle | Surface "N conversations not yet processed" in Settings; run on demand |
| 7 | User deletes a memory that is mid-prompt | Delete marks, prompt already built | Accept; the next turn will not include it |
| 8 | Extraction runs during a generation | Explicit gate | Single-flight lock shared with the generator, same mutex |

---

## 9. Implementation phases

**Status on 2026-11-10 (code check; none of these has a "done when" test run):**

| Phase | State |
|---|---|
| M1 | Code done 2026-11-10 (`49a7e62`, `83b252e`): always-on layer (`AlwaysOnMemory.kt`, `loadAlwaysOn`), budget `contextTokens × 0.25` (chars/4 estimate), use counts. Memories that name a secret or carry an identifier are kept out of the always-on layer and reached by retrieval only. Not run on a device |
| M2 | Code done 2026-11-10: `MemoryRuleExtractor` (identity, project, preference; English + Hinglish), confidence 0.6, `origin='rule'`; supersession only for single-valued predicates (name); `works_on`/`prefers`/`dislikes`/`avoids` hold several values. Not run on a device |
| M3 | Code done 2026-11-10: "Learn from chats" switch (explicit "remember…" still saves), forget-topic with a count before confirm, Memory tab grouped by kind with a "learned" label. Not run on a device |
| M4 | Not started as specified (memory chunks share the document vector index, but there is no memory ranking or relevance floor) |
| M5, M6 | Not started (`docs/KITNA_REH_GAYA.md` §4) |

**M1 — Make memories readable.** Retrieval of existing `memories` rows into the prompt, always-on
layer, token budget. No new writes. *Done when:* an explicit "remember I prefer short answers"
visibly changes the next day's answers.

**M2 — Deterministic rules.** Identity, preference, project rules on the synchronous path.
Supersession. *Done when:* "my name is X" is used in a later session without an explicit command.

**M3 — Memory UI.** List, edit, forget, forget-topic, off switch. *Done when:* every row the app
holds about the user is visible and removable from the Memory tab.

**M4 — Hybrid memory retrieval.** Memory vectors in the existing index, RRF, ranking, relevance
floor. *Done when:* a question asked three days later retrieves the right project memory.

**M5 — Deferred model extraction.** Batched, idle-gated, confidence-scored, deduped.
*Done when:* a week of normal use produces a memory list the user recognises as accurate.

**M6 — Episodic summarisation and expiry.** *Done when:* a 200-turn conversation costs the same
prompt tokens as a 20-turn one.

M1–M3 are independent of the device-adaptation work and can be built in parallel. M4 depends on the
embedder being available, which on a low-end device it may not be — so M4 must degrade to keyword-only
memory retrieval, exactly as document retrieval already does.

---

## 10. Open decisions

1. **SQLCipher or not.** Real protection against an unlocked device and ADB backup, against a
   measurable read-latency cost on the phones we care most about. Measure before deciding.
2. **Should model-extracted memories be opt-in?** Silently learning about a user is the feature and
   also the thing that makes people uninstall. Proposal: on by default, but every model-extracted
   memory is labelled "learned" in the list and there is a one-tap "stop learning".
3. **What happens to memory when the user switches embedding models?** Reindexing memories is cheap
   (hundreds of rows, not thousands of chunks) — but it must not block chat while it runs.
4. **`entities` produced 0 rows on the test data.** Conversational memory sits on top of the same
   extraction ideas. Worth confirming the deterministic extractor works before building more on it.
