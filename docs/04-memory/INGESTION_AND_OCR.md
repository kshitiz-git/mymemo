# M0 — Ingestion and OCR

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `ARCHITECTURE.md`, `STORAGE_AND_DB.md`, `ENTITY_EXTRACTION_RULES.md`

> **This is the highest-risk subsystem in the product.** Not the model, not retrieval. The first
> import is where users are lost. A person who adds 500 documents and watches a spinner for twenty
> minutes uninstalls the app and never learns that the rest of it is good.

---

## 1. How files get in

### 1.1 SAF folder picker — the only path in v1

`ACTION_OPEN_DOCUMENT_TREE`, with `takePersistableUriPermission()` so access survives reboot.

The user picks folders. M0 suggests the obvious ones by name if they exist — Download, DCIM,
Pictures/Screenshots, WhatsApp Documents, WhatsApp Images — but the user confirms each. Nothing is
read until they do.

### 1.2 Why not "All files access"

`MANAGE_EXTERNAL_STORAGE` would let M0 index everything with no picker. It is not requested,
because Google Play restricts that permission to app categories M0 is not in (file managers,
antivirus, backup tools), and a rejected listing is a worse outcome than an extra tap.

> ⚠️ **Open question Q1.** The SAF-only position is believed safe but has not been verified against
> the current Play declaration requirements. Confirm before this module is built. If SAF turns out
> to be insufficient for the product to feel good, that is a product conversation, not a permission
> workaround.

### 1.3 The other paths, and when

| Path | Version |
|---|---|
| SAF folder picker | v1 |
| Re-scan a granted folder on demand | v1 |
| Automatic pickup of new files in granted folders | v1.1 |
| Share-sheet target ("share to M0") | v1.1 |
| Accessibility service / notification listener | **never** — see `PRD.md` §8 |

---

## 2. The two-pass design

This is the decision that makes the first import survivable.

```
PASS A  — cheap, no model loaded, makes the app immediately useful
          text extraction · QR decode · entity extraction · FTS5 index
          ≈ 0.3–1.5 s per document

PASS B  — expensive, embedder loaded, adds semantic recall
          chunk · embed · vector index
          ≈ 0.5–3 s per document
```

**After Pass A completes, M0 already works**: every GSTIN, PAN, IFSC and account number is
findable, keyword search covers everything, QR codes are retrievable. Only vague natural-language
questions ("everything about my business") need Pass B.

So the UI reports two different things:

- *"Ready — 500 documents"* as soon as Pass A finishes.
- *"Getting smarter — 220/500"* while Pass B runs, with the app fully usable throughout.

Never one bar that must reach 100% before anything works.

### Scheduling

Both passes run as `WorkManager` jobs.

| | Pass A | Pass B |
|---|---|---|
| Constraint | none — run now | prefers charging + idle |
| Batch size | 20 documents | 8 documents |
| Expedited | yes, for the first 50 | no |
| Backoff | exponential | exponential |

Pass A's first 50 documents run expedited so the user sees results within seconds of granting
folders. Pass B waits for the charger — it is the battery-expensive half and nothing depends on it
being immediate.

### Resumability

`documents.pass_a_done_at` and `pass_b_done_at` are the entire mechanism. On start, each pass
queries for rows where its own column is `NULL` and continues. Process death, reboot or force-stop
costs at most the one document in flight.

**MVP acceptance test:** force-stop mid-import, relaunch, confirm it resumes and no document is
processed twice.

---

## 3. Text extraction by type

```
mime type
   │
   ├── application/pdf
   │      │
   │      ├── has a text layer?  (PdfRenderer + text probe)
   │      │      YES → extract text directly, per page.  Fast, exact, no OCR.
   │      │      NO  → render each page to a bitmap at ~200 dpi → ML Kit OCR
   │      │
   │      └── page cap: first 50 pages in v1.  Record that it was truncated.
   │
   ├── image/*  (jpeg, png, webp, heic)
   │      → downscale so the longest edge is ≤ 2048 px
   │      → ML Kit Text Recognition
   │      → ML Kit Barcode Scanning
   │
   └── text/plain
          → read, cap at 1 MB
```

### Why the text-layer probe matters

Most PDFs that people receive from banks, the GST portal and insurers have a real text layer.
Extracting it is ~50× faster than rendering and OCR'ing, and it is **exact** — no OCR confusion, so
`ocr_component` in the confidence score is 1.0 and identifiers validate cleanly. Always probe
before rasterising.

### OCR configuration

ML Kit Text Recognition, **unbundled** (models arrive via Play Services; ~260 KB per script added
to the app rather than ~4 MB bundled).

- Launch script: Latin only. Additional scripts are separate downloads and a separate test matrix —
  deferred per `MVP_SCOPE.md`.
- Retain per-block confidence. It feeds `documents.ocr_confidence` and the entity confidence score.
- Retain bounding boxes for text blocks — needed to highlight the matched line in the preview.

> ⚠️ ML Kit's unbundled models are delivered by Google Play Services, so the **very first** OCR on a
> device may need connectivity. This is a genuine caveat to the "works offline" claim and must be
> handled honestly: bundle the Latin model if the ~4 MB is acceptable, or tell the user plainly on
> first run that initial setup needs a connection once. Do not let it fail silently in aeroplane
> mode. **Decide this before building.**

**As built, 2026-11-10: bundled.** `ingest/build.gradle.kts` depends on `com.google.mlkit:text-recognition`
16.0.1 and `com.google.mlkit:barcode-scanning` 17.3.0, which carry their models inside the APK (the
Latin text model arrives through `text-recognition-bundled-common` 17.0.0, an 18 MB library; barcode
scanning is 10 MB). The unbundled `play-services-mlkit-*` artifacts are not declared. OCR therefore
needs no first-run download, and the caveat above does not apply. The cost is app size, not offline
behaviour.

**PDF and file types, as built.** The PDF text layer is read with PDFBox-Android (`PDFTextStripper`) page
by page; `PdfRenderer` only renders pages that have no text, for OCR (`PdfExtractionHelper.kt`). The
50-page cap, the 50 MB file limit and the 1 MiB plain-text limit match this document. The scanner also
accepts Word, Excel and PowerPoint files, read by `OfficeExtractionHelper` (`DECISIONS.md` 5.3 note;
owner decision pending).

### QR and barcodes

ML Kit Barcode Scanning, unbundled (~200 KB). Run on every image and on every rendered PDF page.

Store `raw_value`, the parsed kind, a label extracted from the payload where possible (the payee
name out of a `upi://` URI), and the **bounding box**. The box lets M0 return a cropped, scannable
QR rather than the whole screenshot — which is what makes "show me my business UPI QR" actually
useful rather than merely correct.

---

## 4. Chunking

Chunking only happens in Pass B, and only feeds embeddings. FTS5 indexes the same chunks but does
not depend on the boundaries being clever.

```
target size     ~400 characters
overlap         ~80 characters
boundaries      prefer, in order: blank line › sentence end › line break › hard cut
never split     across a page boundary — `chunks.page` must stay meaningful
minimum         chunks under 40 characters are merged into the neighbour
```

Every chunk records `page`, `char_start` and `char_end` so a citation can open the source at the
exact place. A retrieval system that can only say "it's in this 40-page PDF" has not answered
use case U4.

---

## 5. Thumbnails

Generated in Pass A: 128 px on the longest edge, WebP quality 70, written to `filesDir/thumbs/`.
About 6 KB each; 5,000 documents costs roughly 30 MB.

Worth the space — the Memory and Search grids are unusable without them, and generating on demand
from a content URI is far too slow to scroll.

---

## 6. Failure handling

| Failure | Behaviour |
|---|---|
| URI permission revoked (user moved/deleted the file) | Mark `missing`. Keep extracted text and entities — they still answer questions. UI says the original is gone. |
| Corrupt or unreadable PDF | Record the failure, skip, continue the batch. Never abort a run for one file. |
| OCR returns nothing | Store the document with no text. It is still listed, still openable, just not searchable by content. |
| Password-protected PDF | Skip, mark `locked`, show it in a "couldn't read these" list the user can review. |
| Out of memory during page render | Halve the render dpi and retry once, then skip. |
| File larger than 50 MB | Skip in v1, list it as skipped. |

**The rule: one bad file never stops an import.** Collect failures and show them together at the
end, as a reviewable list rather than a stream of toasts.

---

## 7. Performance targets

Measured per document on a 4 GB device. All ⚠️ **estimates until measured on real hardware.**

| Stage | Target |
|---|---|
| Text-layer PDF, 2 pages | < 300 ms |
| Scanned PDF page, render + OCR | < 1.5 s |
| Image OCR + barcode | < 1.2 s |
| Entity extraction | < 20 ms |
| Embedding, 6 chunks | < 800 ms |
| **Pass A, 500 documents** | **< 8 min** |
| **Pass B, 500 documents** | < 25 min, on charge |

If Pass A on 500 documents exceeds ~10 minutes on a budget device, the two-pass split is not
enough and the design needs revisiting before launch — not after.
