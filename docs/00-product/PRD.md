# M0 — Product Requirements

**Status:** approved for build · **Date:** 2026-08-31 · **Depends on:** `DECISIONS.md`

---

## 1. The product in one sentence

M0 is a private personal AI memory for Android: you give it the documents and facts that matter to
you, and it gives you back the exact answer — or the original file — instantly, on the phone, with
no account and no cloud.

## 2. The problem

An ordinary person's most important information is scattered across their phone in a form no
system understands. A photograph of a bank passbook. A GST certificate PDF in Downloads. A UPI QR
someone WhatsApped them. A screenshot of a policy number. A note they typed into some app and lost.

When they need one of these, three things happen:

1. **They scroll.** Gallery, Downloads, WhatsApp Documents, three note apps.
2. **They can't search it,** because the information is inside a photograph, and the file is called
   `IMG_20240312_114233.jpg`.
3. **They give up and ask someone**, or re-request the document from the bank, the CA, the office.

The information is *already on the phone*. It is simply not addressable.

### Why the obvious solutions fail

| Solution | Why it fails for this |
|---|---|
| Google Photos / Files search | Finds files by name and rough visual content. Cannot answer "what is my account number". Content is in Google's cloud. |
| ChatGPT / Gemini with memory | Excellent at answering. Requires uploading your bank documents to a company's servers. Requires a login. Guesses when it does not know. |
| A folder structure the user maintains | Requires discipline nobody has. Answers "where is it", never "what is it". |
| Existing local-LLM Android apps | Require the user to choose a model, understand quantization, and download from HuggingFace. Measured in `docs/01-research/UX_COMPETITOR_TEARDOWN.md`. |
| Password managers / vaults | Right trust model, but the user must type every value in by hand. |

The gap is specific: **nothing indexes what the user already has, understands it, keeps it on the
device, and hands back the original object.**

## 3. Target user

**Primary — the person who pays.** An Indian small-business owner or self-employed professional,
25–50, who runs their working life from a phone. They hold a set of identifiers they need
repeatedly and never remember: GSTIN, PAN, bank account and IFSC, company registration, insurance
policy numbers, a business UPI QR. They are not technical. They will not configure anything. They
are actively suspicious of uploading identity documents to an app.

**Secondary — comes free.** Salaried professionals, students, parents managing a household's
documents. Same mechanics, lower urgency, lower willingness to pay.

**Explicitly not the user:** the r/LocalLLaMA enthusiast who wants to swap models and tune
context length. Serving them is what ruined every competitor's onboarding. If a feature only that
person would want, it does not ship.

## 4. Killer use case

> It is the middle of a conversation. Someone asks for your GST number. You open M0, type `gst`,
> and the number is on screen before you finish typing — with a copy button and the certificate it
> came from.

Everything else in the product is in service of that six-second interaction. If that is not
instant, nothing else matters.

## 5. The promise

**"Everything you give it stays on your phone. Ask, and it answers — or tells you honestly that it
doesn't know."**

Three clauses, each one enforceable and each one a competitor's weakness:

- *stays on your phone* — architecturally true, not a policy claim (see §9)
- *ask, and it answers* — instant for exact values, because they are extracted, not generated
- *tells you honestly that it doesn't know* — the deterministic layer makes "not found" a real
  state rather than an occasion to hallucinate

## 6. Core use cases, and what each one requires

These are the acceptance criteria for the whole product. Each maps to a row in
`docs/07-quality/EVAL_GOLDEN_SET.md`.

| # | User asks | System must | Requires |
|---|---|---|---|
| U1 | "What is my bank account number?" | Return the number from a passbook **photo**, with the photo as source | OCR on images + account-number extraction |
| U2 | "What is my GST number?" | Find one GSTIN across several business documents; checksum-valid | GSTIN regex + checksum |
| U3 | "Show me my business UPI QR" | Return **the actual image**, not a description | QR decode at ingest + original-object retrieval |
| U4 | "Which document has my company registration number?" | Name the document and open it at the right place | Provenance down to page |
| U5 | "What was my old bank account?" | Distinguish current from superseded | Entity versioning with `valid_from` |
| U6 | "Show me everything about my business" | Combine PDFs, images, notes | Cross-source retrieval + category |
| U7 | "Remember: meeting Thursday the 7th" | Store it, confirm visibly, recall it later | Conversational memory capture |
| U8 | "Where did I save that registration document?" | Return the original file, openable | Content-URI retrieval |
| U9 | "What is my passport number?" *(never given)* | Say it does not know. **Not guess.** | Confidence gate |

U9 is as important as U1. A product that invents an identifier once is finished.

## 7. Product principles

1. **One intelligent default.** The user never chooses a model, a mode, a provider or a
   quantization. If a setting exists, justify it in writing or delete it.
2. **Deterministic where it matters.** Anything with a checksum gets a checksum. The language model
   is not allowed near a digit that must be exact.
3. **Objects, not descriptions.** The answer to "show me my QR" is the QR.
4. **Silence is better than a guess.** Every answer carries a source or admits it has none.
5. **The phone is the product.** No feature may assume connectivity.
6. **Nothing is copied.** The user's files stay where the user put them.
7. **Boring, fast, and quiet.** No animation that does not communicate state.

## 8. Feature scope

### Must have — v1 will not ship without these

- SAF folder selection; incremental, resumable background indexing
- OCR for images and scanned PDFs; text extraction for text PDFs and `.txt`
- QR/barcode decode at ingest, payload stored alongside a pointer to the original image
- Deterministic extraction + validation of: GSTIN, PAN, Aadhaar (masked), IFSC, bank account
  number, dates, phone numbers, email, generic policy/registration numbers
- Hybrid retrieval: FTS5 + vector, fused by RRF
- Three tabs: Memory · Chat · Search
- Search-as-you-type with category and file-type filters
- Answer card with copy, source, and the three states (found / ambiguous / not found)
- Conversational capture ("remember this") with a visible confirmation
- In-app preview for PDF, images and text
- Chat history, persisted
- Encrypted manual export and import
- Play Billing one-time unlock, with a free tier that is genuinely usable

### Should have — v1.x, in this order

1. Auto-backup to the user's own Google Drive `appDataFolder`
2. Watched folders (auto-pick up new files in already-granted folders)
3. Share-sheet target ("share to M0")
4. Voice input for search and chat
5. Entity history UI (old vs current values, surfacing U5 properly)

### Later

- Optional larger model on 8 GB+ devices, phrased as "better answers", never as a model choice
- Office document formats
- Multi-language OCR beyond the launch set
- Widget / quick-tile for instant search

### Do not build

| Not building | Because |
|---|---|
| Model picker, model downloads, HuggingFace browsing | This is the exact failure of every competitor. It is the differentiator inverted. |
| Cloud sync of content | Destroys the only real claim the product has |
| Accounts, profiles, social, sharing | No identity exists in this product by design |
| A general chatbot | A 1B model will lose that comparison to a cloud model every time |
| Document editing, annotation, signing | Different product, crowded market |
| Accessibility-service or notification scraping | Play policy risk far exceeds the value in v1 |
| An M0 backend | There is nothing for it to do |

## 9. How the privacy promise is kept honest

The claim is architectural, not editorial:

- The app ships **no networking code for content.** There is no upload path to disable, because
  none is written.
- The only outbound traffic is Google Play's billing and update machinery, which is present in
  every Android app and carries no document data.
- A user can verify this. The app has no login, so there is no account to inspect; a network
  monitor on the device will show nothing leaving during use.

### Failure modes we must design against

| Failure | Mitigation |
|---|---|
| A crash reporter uploads a stack trace containing document text | Crash reporting opt-in and content-scrubbed, or absent in v1 |
| The in-app preview delegates to an external viewer, leaking the file | In-app preview only (decision 2.8) |
| An OCR or model dependency phones home | Every dependency audited in `LICENSE_REGISTER.md`; on-device-only builds |
| The exported backup is readable by whoever finds it | Passphrase-derived encryption, no plaintext export |
| Extracted identifiers appear in logs | Never log entity values; log ids and counts only |
| Screenshots of the app leak identifiers to a screen-recorder | Consider `FLAG_SECURE` on entity detail — open design question |

## 10. Success criteria for v1

| Measure | Target | How measured |
|---|---|---|
| Time from cold app open to a GSTIN on screen | < 2 s | Manual, on a 4 GB device |
| Search keystroke → results | < 100 ms at 5,000 documents | Instrumented |
| Golden-set exact-value accuracy | 100% on checksum-validated types | `EVAL_GOLDEN_SET.md` |
| Golden-set false-answer rate | **0** — never a wrong identifier | Same |
| Install size | ≤ 1 GB | Play Console |
| First import, 500 documents | Completes, resumable, no ANR | Instrumented on a 4 GB device |
| Crash-free sessions | > 99% | Play vitals |

Note the fourth row. A wrong identifier is not a quality issue, it is a product failure, and it is
weighted above every other metric.

## 11. Out of scope for this document

Architecture (`ARCHITECTURE.md`), schema (`STORAGE_AND_DB.md`), screens (`SCREEN_INVENTORY.md`,
`UI_SPEC.md`), pricing mechanics (`MONETIZATION.md`), and Play policy (`PLAY_STORE_CONSTRAINTS.md`)
each have their own document. This one only settles *what* and *for whom*.
