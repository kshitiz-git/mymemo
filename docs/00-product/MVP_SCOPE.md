# M0 — MVP Scope

**Status:** approved · **Date:** 2026-08-31
**Depends on:** `docs/00-product/PRD.md`, `DECISIONS.md`

This document exists to be argued with when scope creeps. If a proposed feature is not in §2, the
answer is no, and this file is the reason.

---

## 1. What "MVP" means here

Kshitiz's definition, verbatim: *"abhi ke liye usable ho, humari files ko samjhe, bina kuch bole
bhi jo manually feed kiya jaye woh bhi yaad rakhe."*

Translated into an acceptance test:

> Install on a real phone. Point it at three folders. Wait for indexing. Type `gst` — the number
> appears with its certificate. Type "remember my meeting Thursday the 7th" — it confirms, and
> finds it a week later. Ask for something never given — it says it doesn't know. All of this with
> the phone in aeroplane mode, and with no login screen ever shown.

If that runs end to end on a 4 GB device, the MVP is done. Nothing else is required to launch.

---

## 2. In scope — the launchable set

### 2.1 Ingestion
- SAF multi-folder picker with persisted URI permissions
- File types: **PDF, JPEG/PNG/WebP/HEIC images, plain text**
- SHA-256 dedup — the same file added twice is one document
- Two-pass indexing (see `ARCHITECTURE.md` §3): Pass A cheap+useful, Pass B embeddings
- `WorkManager`, batched, resumable across process death and reboot
- Honest progress notification with a real count, not a spinner

### 2.2 Understanding
- OCR on images and scanned PDF pages (ML Kit, Latin script at launch)
- Text extraction from text-layer PDFs and `.txt`
- QR/barcode decode; payload stored with a pointer to the source image
- Deterministic extraction + checksum validation for: GSTIN, PAN, IFSC, bank account number,
  Aadhaar (stored masked), dates, phone, email, and generic registration/policy numbers
- Auto-categorisation into the seven chips (IDs, Bank, Business, Insurance, Bills, QR, Notes),
  derived from what was extracted — no manual tagging required

### 2.3 Retrieval
- Router: EXACT / LOOKUP / VAGUE, no model involved in routing
- FTS5 keyword search, prefix-matched, on every keystroke
- Vector search after a 300 ms debounce or on submit (a Kotlin top-k scan over `vector_meta`; `sqlite-vec` is not used, DECISIONS 4.5)
- RRF fusion
- Filters: category chips + file-type chips
- Results return the **original object**, opened in-app

### 2.4 The three surfaces
- **Memory tab** — everything M0 knows, as cards; pinned items first; category chips; search within
- **Chat tab** — ask, get an answer card, say "remember this"; history persisted
- **Search tab** — search-as-you-type, filters, multi-select, bulk share/export/delete

### 2.5 Answers
- Answer card: label · value (monospace, one-tap copy) · source (tap to open at the right page)
- Three states: found · ambiguous (multiple or superseded values) · **not found**
- Never a generated identifier — decision 4.3, enforced structurally

### 2.6 Conversational capture
- "remember this" and equivalents create a memory with visible confirmation
- Edit and Undo available on the confirmation card
- Memories carry provenance back to the chat message that created them

### 2.7 Preview
- In-app PDF viewer with page navigation and search-term highlight
- In-app image viewer with zoom
- In-app text viewer
- No handoff to external apps

### 2.8 Data control
- Encrypted export to a single file, passphrase-derived key
- Import/restore from that file
- Delete a document, a memory, or an entity — and everything derived from it (chunks, vectors,
  FTS rows, entities) goes with it, verifiably

### 2.9 Money
- Free tier that is genuinely usable — a document cap, not a crippled feature set
- Play Billing one-time unlock at $1
- Entitlement restored automatically on a new device via `queryPurchasesAsync`
- Purchase acknowledged within 3 days (decision 7.6)
- Works offline after first verification

---

## 3. Explicitly NOT in the MVP

| Deferred | Why not now |
|---|---|
| Google Drive auto-backup | Manual export covers the loss case; Drive adds an auth surface to get right |
| Watched folders / auto-pickup | Manual re-scan is acceptable for v1 and much simpler |
| Share-sheet target | Nice, not load-bearing |
| Voice input | Adds a model and a permission for a convenience |
| Non-Latin OCR scripts | Each script is a separate model download and a separate test matrix |
| Office formats (DOCX/XLSX/PPTX) | Parser rabbit hole |
| Optional larger model on 8 GB devices | Second model = second test matrix. Ship one brain first. |
| Entity history UI | The data model records it from day one; the dedicated UI can wait |
| Widget / quick tile | Post-launch polish |
| Multi-device anything | There is no server and no account. By design. |

## 4. Never

Model picker · cloud sync of content · accounts · a general chatbot · document editing ·
accessibility-service or notification scraping · an M0 backend. See `PRD.md` §8.

---

## 5. Free vs paid split

The free tier must be good enough that the app is worth keeping, and limited enough that a heavy
user hits the wall naturally.

| | Free | Paid ($1, one-time) |
|---|---|---|
| Documents indexed | up to 100 | unlimited |
| Search, filters, preview | full | full |
| Chat + memory | full | full |
| Entity extraction | full | full |
| Export / import | full | full |
| Later v1.x features | — | included |

Rationale: **do not cripple privacy or data control behind a paywall.** Export must be free — a
user must always be able to leave. The limit is quantity, which is honest and easy to explain.

⚠️ 100 is a guess and should be tuned once we see real document counts. The principle (cap
quantity, never capability) is the decision; the number is not.

---

## 6. Definition of done for v1

- [ ] `:extract` unit tests pass on real identifier samples, including deliberate near-misses
- [ ] Headless ingest harness runs over the 200-document golden set
- [ ] `EVAL_GOLDEN_SET.md` report: 100% on checksum-validated exact values, **zero wrong answers**
- [ ] Cold open → GSTIN on screen in under 2 s on a 4 GB device
- [ ] Keystroke → results under 100 ms at 5,000 documents
- [ ] 500-document import completes, survives a force-stop mid-run, resumes
- [ ] No two models resident simultaneously, verified with a memory profiler
- [ ] Aeroplane-mode run of the full acceptance test in §1
- [ ] Network monitor shows no content leaving the device during a full session
- [ ] Install size ≤ 1 GB in Play Console
- [ ] Play Billing purchase, acknowledge, and restore-on-second-device all verified
- [ ] Delete a document → its chunks, vectors, FTS rows and entities are gone, verified in SQL
