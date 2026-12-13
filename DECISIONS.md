# M0 — Locked Decisions

Every decision that is settled. If something is here, **do not re-litigate it and do not re-ask
Kshitiz about it.** If something is genuinely wrong, say so explicitly and propose the change with
reasoning — do not silently deviate.

Legend: 🔒 locked by Kshitiz · 🟢 recommended by agent, accepted by Kshitiz ("everything looks good,
we will go the same", 2026-08-31) · ⚠️ decided but resting on an unverified fact · ❓ still open ·
↪ the code no longer matches the locked text; read the dated 2026-11-10 note under that section's table.
The locked text is left as written. Notes only record what the code does. A note tagged
**OPEN — needs Kshitiz** is an owner decision nobody has taken yet. Source of the code facts:
`docs/KITNA_REH_GAYA.md` (audit 2026-11-10) plus the file references given in each note.

---

## 1. Product

| # | Decision | Status |
|---|---|---|
| 1.1 | M0 is a **private personal AI memory**, not a "chat with your documents" app. | 🔒 |
| 1.2 | Android-first. iOS and desktop are not in scope, not even as a "later". | 🔒 |
| 1.3 | **Global from day one**, not India-only. India is the first market and the document types are India-flavoured, but nothing may be hard-wired to India. | 🔒 |
| 1.4 | The app must work **fully offline** after install. | 🔒 |
| 1.5 | MVP definition, verbatim: *"usable ho, humari files ko samjhe, aur jo manually feed kiya jaye woh bhi yaad rakhe"*. | 🔒 |
| 1.6 | No deadline. Correctness over speed. | 🔒 |
| 1.7 | `M0` is the **project and folder name**. The Play Store consumer name is not decided. `M0` is a weak consumer name and should be revisited before listing. | ❓ |

## 2. Navigation and UI

| # | Decision | Status |
|---|---|---|
| 2.1 | Exactly **three bottom tabs: Memory (left) · Chat (middle) · Search (right)**. | 🔒 |
| 2.2 | Search is a **separate first-class surface**. It is not folded into chat. The agent originally proposed merging them; Kshitiz overruled this and was right — the split mirrors the engine (Search touches no model, Chat may). | 🔒 |
| 2.3 | **Chat is the default landing tab.** Opening it must NOT load the language model. | 🟢 ↪ |
| 2.4 | Search must resolve in **milliseconds** and go straight to the file/image. It is explicitly **not** a "type a long sentence, press enter, wait" box. Results update as the user types. | 🔒 |
| 2.5 | Filtering is required. **Two chip rows**: category chips first (IDs, Bank, Business, Insurance, Bills, QR, Notes), file-type chips second (PDF, Image, Text). Kshitiz asked for file type; category-first is the agent's addition because file type is a developer's mental model. | 🔒 + 🟢 |
| 2.6 | **Chat history is kept**, in all cases. | 🔒 |
| 2.7 | Deleting a chat **does not delete memories created in it.** The confirm dialog must state how many memories will survive and offer to delete those too. | 🟢 |
| 2.8 | Tapping a search result opens an **in-app preview**, not an external app. Sending the file to Google Drive's or WhatsApp's viewer would leak it. | 🟢 |
| 2.9 | Answer shape is a **structured answer card**, never a paragraph. Value first, large, monospace, one-tap copy; source directly beneath it. | 🟢 |
| 2.10 | Three answer states: **Found** · **Ambiguous** (multiple/outdated values) · **Not found**. "Not found" is a designed, calm state, not an error. | 🟢 |

> **2026-11-10 note, 2.3.** Opening the Chat tab does not load the model, but the app does: at process
> start `M0Application.kt` (lines 108 and 113) calls `warmUpGenerator()`, so the answer model is
> loaded whether or not the user ever opens Chat (recorded bug B10 in `docs/KITNA_REH_GAYA.md`).
> **OPEN — needs Kshitiz:** keep the start-up warm-up (faster first answer, more RAM held at idle) or
> load on the first generation as 2.3 says. See also the note on 4.6.

## 3. Visual design

| # | Decision | Status |
|---|---|---|
| 3.1 | **Dark-first**, essentially monochrome black and white. No decorative colour. | 🔒 |
| 3.2 | Base `#0B0B0C`, surfaces `#141416`. **Not** pure `#000000` — it smears on many Android OLED panels during scroll. | 🟢 |
| 3.3 | The single accent is **white** `#FFFFFF` (white fill, black text) for primary buttons and the active tab. Kshitiz said "kuch blue daal denge"; agent recommended white instead and it was accepted. | 🟢 |
| 3.4 | Colour is permitted for **meaning only**: green `#3ECF8E` confirmed · amber `#E8B44A` uncertain/outdated · red `#E5484D` destructive. Nothing else is coloured, ever. | 🟢 |
| 3.5 | Build on **stable `androidx.compose.material3` 1.4.x**, NOT Material 3 Expressive. Expressive is still in the `1.5.0-alphaNN` train behind `@ExperimentalMaterial3ExpressiveApi`. A paid product must not sit on an alpha. Hand-roll the few expressive touches actually wanted. | 🟢 ⚠️ ↪ |
| 3.6 | **Jetpack Navigation 3** (stable since 2025-11). `nowinandroid` has migrated and is the reference. | 🟢 ↪ |

> **2026-11-10 note, 3.5 and 3.6.** `gradle/libs.versions.toml` pins `material3 = "1.3.1"` (Compose BOM
> 2025.02.00) and `navigationCompose = "2.8.7"` (`androidx.navigation:navigation-compose`, used by
> `NavHost` in `app/.../ui/M0Scaffold.kt`). No build file references Navigation 3 or Material 3 1.4.x.
> The intent of 3.5 holds (stable artifact, no Expressive API). **OPEN — needs Kshitiz:** accept
> material3 1.3.1 and Navigation 2.8.7 for v1, or schedule the move to 1.4.x and Navigation 3.

## 4. Intelligence

| # | Decision | Status |
|---|---|---|
| 4.1 | Language model: **Gemma 3 1B, INT4** (~529 MB `.task`) via the MediaPipe LLM Inference API. Not Gemma 3n — E2B is ~1.55 GB on disk and wants ~2 GB RAM, which eats the entire install budget. | 🟢 ⚠️ ↪ |
| 4.2 | Embeddings: **EmbeddingGemma 308M**, quantized, output truncated to **256 dimensions** via Matryoshka, stored **int8**. | 🟢 ⚠️ ↪ |
| 4.3 | **The model never produces an identifier.** GSTIN, PAN, IFSC, account numbers, dates and QR payloads are extracted deterministically, checksum-validated, and looked up from a typed table. The model's jobs are: intent classification, query rewriting, and phrasing. | 🔒 |
| 4.4 | **Zero model-selection UI.** No model picker, no download manager, no HuggingFace browser, no provider settings, no quantization choice. One intelligent default. This is the core differentiator — every competitor examined fails here. | 🔒 ↪ |
| 4.5 | Retrieval is **hybrid**: SQLite FTS5 (keyword/BM25) + `sqlite-vec` (semantic), fused with **Reciprocal Rank Fusion**. One SQLite file, no separate vector database. | 🟢 ↪ |
| 4.6 | The two models are **never resident simultaneously.** Ingest loads only the embedder; query may load only the LLM; both release on idle timeout and on `onTrimMemory()`. | 🟢 ↪ |
| 4.7 | Adaptive runtime is a **device tier chosen once** (RAM + SoC) plus one short smoke check. It is **not** a continuous self-optimizing benchmark loop — that was judged over-engineering. | 🟢 ↪ |
| 4.8 | Tiered brain: 4–6 GB devices get Gemma 3 1B only. 8 GB+ devices may be offered one optional larger download, phrased in plain language, never as a model choice. **Deferred past v1.** | 🟢 ↪ |

> **2026-11-10 notes, section 4.** What the code does today:
>
> - **4.1, superseded by [ADR-011](docs/02-architecture/ADR-011-INFERENCE_RUNTIME_CHOICE.md)
>   (2026-09-04).** The runtime is llama.cpp through the JNI bridge in `:llama-runtime`, not MediaPipe.
>   The model is still Gemma 3 1B but as GGUF `gemma-3-1b-it-Q4_K_M.gguf` (806,058,240 bytes), not the
>   ~529 MB `.task`. No build file depends on MediaPipe. The enum value `LocalModelFormat.MEDIAPIPE_TASK`
>   (`intelligence/.../model/LocalModelDescriptor.kt:14`) is left over and nothing uses it. Since
>   2026-11-10 (owner decision) the file is not in the APK: `scripts/push-models.ps1` places it in the
>   app-specific external directory and `LocalModelManager.provisionSideloadedModels` moves it into
>   `files/local_models/` and deletes the source, so one copy exists on the phone. The `play` flavour
>   has no model files.
> - **4.2, changed in code (ADR-010, ADR-011).** The embedder is the EmbeddingGemma GGUF
>   `embeddinggemma-300M-qat-Q4_0.gguf` (277,852,192 bytes). Its output size is read from the file; the
>   default is **768 dimensions**, stored as little-endian **float32** in `vector_meta.vector_bytes`.
>   There is no Matryoshka truncation and no int8; `LocalModelManager.kt:290` and `:369` rewrite a
>   legacy 256 to 768. A vector costs 3,072 bytes, so 30,000 chunks take about 92 MB, not about 8 MB.
> - **4.4, conflicts with built UI.** Memory → Settings → **Local models**
>   (`app/.../ui/models/ModelManagerScreen.kt`; the row is at `ui/shared/SharedScreens.kt:514-518` and is
>   shown in both flavours) lets the user import a `.gguf`, pick an Answer or Embedding role and select
>   the active model. ADR-010 added it on purpose for the personal edition. **OPEN — needs Kshitiz:**
>   keep it in the personal flavour only (hide it in `play`), keep it in both, or remove it.
> - **4.5, changed in code.** `sqlite-vec` is not used anywhere. Keyword search is FTS5 (FTS4 fallback).
>   Semantic search is a Kotlin full scan of the `vector_meta` rows with a cosine loop
>   (`intelligence/.../engine/RetrievalPipeline.kt:423-456`), fused with Reciprocal Rank Fusion in
>   Kotlin (`.../fusion/ReciprocalRankFusion.kt`). One SQLite file and RRF still hold. The scan is
>   O(vectors) per query and has not been measured beyond a few dozen vectors; a real vector index is
>   Phase 6 in `docs/KITNA_REH_GAYA.md`.
> - **4.6, not met in code (bug B10).** The answer model is warmed at app start
>   (`M0Application.kt:108,113`). The embedder is released after an index rebuild (`:129,:143`) but not
>   after a query embed (`RetrievalPipeline.kt:425`). `intelligence/.../lifecycle/ModelLifecycle.kt`
>   (idle unload) has no caller. **OPEN — needs Kshitiz:** keep 4.6 and fix the code, or relax the rule
>   (two models resident) for phones with enough RAM.
> - **4.7, changed by [ADR-012](docs/02-architecture/ADR-012-DEVICE_PROFILE_IS_THE_ONLY_CONFIG_AUTHORITY.md).**
>   The code builds a `DeviceProfile` and `RuntimePolicyEngine.select()` picks context, micro-batch and
>   threads for the one active model file; `AdaptiveRuntime` lowers the shape on thermal and low-memory
>   events (`reduce`). That is more than a tier chosen once, but there is no benchmark loop:
>   `considerUpgrade` has no caller and the poisoned-config state is not persisted.
> - **4.8, tiers not built.** `ADAPTIVE_DEVICE_ARCHITECTURE.md` §5.1 defines four tiers
>   (floor/small/standard/large). The code has no model catalogue tiers: one answer model, one embedder,
>   and the policy engine only shrinks the shape. Per ADAPTIVE §14.1 the code is on option 3 (keep one
>   bundled model, no tiering). **OPEN — needs Kshitiz:** decision 14.1, adaptive model tiers against
>   "no Internet permission".

## 5. Storage, files and data

| # | Decision | Status |
|---|---|---|
| 5.1 | **Original files are never copied.** M0 stores a content URI + SHA-256 hash. The file stays where the user put it. Retrieval opens the original. | 🟢 |
| 5.2 | Ingestion via **SAF folder picker** — the user chooses which folders M0 may read. `MANAGE_EXTERNAL_STORAGE` ("All files access") is NOT requested; Play restricts it to file managers and similar. | 🟢 ⚠️ |
| 5.3 | v1 file types: **PDF, images, plain text.** DOCX/XLSX/PPTX are explicitly out — an office-parser rabbit hole for v2. | 🟢 ↪ |
| 5.4 | Ingestion is **incremental, batched, resumable**, run via `WorkManager`, preferably while charging and idle. Losing import progress must be impossible. | 🟢 |
| 5.5 | Backup v1: **manual encrypted export** to a single file the user controls. Import restores it. | 🟢 |
| 5.6 | Backup v1.1: optional auto-backup to the **user's own Google Drive `appDataFolder`**, encrypted so Google cannot read it. Never our server. | 🟢 |
| 5.7 | Backup encryption uses a **user passphrase**. Android Keystore keys cannot leave the device, so a Keystore-only design would make restore-on-new-phone impossible. The "forget the passphrase and the backup is gone" trade-off must be stated at setup, in plain words, not buried. | 🟢 |

> **2026-11-10 note, 5.3, Office files are in the code.** `DocumentScanner.supportedMimeType`
>   (`ingest/.../scanner/DocumentScanner.kt:54-56, 78-92`) accepts `.docx/.xlsx/.pptx` and the legacy
>   `.doc/.xls/.ppt` names and MIME types, and `IngestionWorker.extractPages`
>   (`ingest/.../worker/IngestionWorker.kt:305-306`) sends them to `OfficeExtractionHelper`, a SAX reader
>   over the OOXML zip with a 10 MB per-entry guard and no extra dependency (`OfficeExtractionHelperTest`
>   covers it). Legacy binary `.doc/.xls/.ppt` are routed to the same zip parsers, and there is no
>   OLE/BIFF reader, so they are not parsed. **OPEN — needs Kshitiz:** keep Office import in v1 (then
>   edit 5.3, `MVP_SCOPE.md` and the file-type chips) or switch the three MIME types off in
>   `DocumentScanner`.

## 6. Privacy and identity

| # | Decision | Status |
|---|---|---|
| 6.1 | **No account, no login, ever.** Kshitiz: he would personally refuse to use a "local AI" app that asked him to sign in. | 🔒 |
| 6.2 | Identity and entitlement come from **Google Play Billing**, which is already keyed to the user's Google account. M0 shows no sign-in screen and stores no identity. | 🟢 |
| 6.3 | **No user content ever leaves the device.** The only network traffic is Play's own update/billing mechanism. | 🔒 ↪ |
| 6.4 | No analytics on content. Any crash reporting must be opt-in and must never carry document text, filenames or extracted values. | 🟢 |

> **2026-11-10 note, 6.3.** The `personal` flavour removes `INTERNET` and `BILLING` with `tools:node="remove"`
> (`app/src/personal/AndroidManifest.xml`), so it cannot reach a network. The `play` flavour does not:
> its merged manifest (`app/build/outputs/logs/manifest-merger-play-debug-report.txt`, built 2026-09-04,
> not rebuilt today) shows `android.permission.INTERNET` added by
> `com.google.android.datatransport:transport-backend-cct:3.1.8`, a transitive dependency (the ML Kit
> libraries are the likely source; not traced). What that code sends, if anything, was not measured. **OPEN — needs Kshitiz:** remove
> the permission in the `play` flavour too, or measure the traffic and declare it in the Data Safety form.

## 7. Money

| # | Decision | Status |
|---|---|---|
| 7.1 | **Stripe is out.** | 🔒 |
| 7.2 | **Google Play Billing**, one-time non-consumable product. Works in ~170 countries with automatic local pricing and tax. | 🟢 |
| 7.3 | Price: **$1 one-time**, then later capabilities behind a further paywall as updates ship. | 🔒 |
| 7.4 | What $1 buys must be stated at purchase — "everything in v1, forever". A later paywall may only gate **genuinely new** capability, never remove something already paid for. | 🟢 |
| 7.5 | $1 is a **friction test, not a revenue plan.** ~10,000 sales ≈ $7.5k after Play's cut. Plan accordingly. | 🟢 |
| 7.6 | The purchase must NOT be consumed, and must be **acknowledged within 3 days** or Play auto-refunds and revokes it. | 🟢 ⚠️ |

## 8. Distribution and updates

| # | Decision | Status |
|---|---|---|
| 8.1 | **The update server is Google Play itself.** No M0 backend in v1. | 🟢 |
| 8.2 | Model weights ship via **Play Asset Delivery**, as on-demand asset packs, so they do not count toward the listed install size. | 🟢 ⚠️ |
| 8.3 | Downloading **executable code** (dex, JAR, `.so`) from anywhere but Play is prohibited and will get the app suspended. Downloading **model weights** at runtime is permitted — this is Google's own ML Kit pattern. The door for a future CDN stays open for weights only. | 🟢 ⚠️ |
| 8.4 | Install size target **≈1 GB or less**. | 🔒 ↪ |
| 8.5 | Device floor: **4 GB RAM, Android 8.0 (API 26)+**. To be re-validated on a real budget device before locking. | 🟢 ⚠️ |
| 8.6 | Ship the MVP, then update every 2–3 days. | 🔒 |

> **2026-11-10 note, 8.2 and 8.4.** No Play Asset Delivery pack exists in the code: `settings.gradle.kts`
> has no asset-pack module. The personal flavour carries both GGUFs as APK assets, so the
> `personalDebug` APK is 1,240,926,980 bytes (file dated 2026-09-05) and the install holds a second copy
> in `files/local_models/`, about 2.3 GB (bug B8). The `play` debug APK is 127,533,761 bytes and has no
> model files, so the Play build has no way to get a model yet. **OPEN — needs Kshitiz:** how the Play
> flavour obtains weights (PAD, user import, or other) and whether the ≈1 GB target applies to the
> personal build.

## 9. Engineering process

| # | Decision | Status |
|---|---|---|
| 9.1 | Kotlin + Jetpack Compose. | 🔒 |
| 9.2 | Build and test **locally on the Windows PC**, not on a remote VM. This is a UI product; it has to be looked at, and an Android emulator on a remote Linux VM is a bad trade. | 🟢 |
| 9.3 | The **retrieval pipeline is proven headless before the UI is trusted.** A test harness over ~200 real documents comes first, or in parallel — never UI-first. Kshitiz's original Phase 1 was "complete UI first"; this was flagged as contradicting the agreed sequence and corrected. | 🟢 |
| 9.4 | **GPL/AGPL/unlicensed code must never be copied into M0.** Several of the best references are AGPL. Read them, learn from them, write our own. See `docs/05-security/LICENSE_REGISTER.md`. | 🟢 |
| 9.5 | Specs were completed first. Implementation started afterwards; current verified implementation status is recorded in `DAILY_LOG.md` and `README.md`. (2026-11-10: the status counted against the code is `docs/KITNA_REH_GAYA.md`; the last `DAILY_LOG.md` entry is 2026-09-04.) | 🟢 |

---

## Open questions (❓) — must be answered before the code they affect

| # | Question | Blocks |
|---|---|---|
| Q1 | Does Play permit our storage-access model? SAF-only is assumed safe; confirm before ingestion is built. | `INGESTION_AND_OCR.md` |
| Q2 | Does a Google Play developer account exist for this? What are the current verification / closed-testing requirements for a new personal account? | Launch timeline |
| Q3 | Consumer-facing app name (not `M0`). | Store listing, icon, branding |
| Q4 | Are the Play Asset Delivery size limits still 512 MB per on-demand pack / 50 packs? Sources conflict and skew 2020–21. | `MODEL_UPDATE_SPEC.md` |
| Q5 | Which real documents form the 200-item golden set, and who assembles it? | `EVAL_GOLDEN_SET.md` |

---

## Reversed decisions — kept so they are not re-proposed

| Was | Now | Why |
|---|---|---|
| Merge Search into Chat | Three separate tabs | Kshitiz overruled the agent. The split mirrors the engine — Search runs no model. |
| Build on Material 3 Expressive | Build on stable M3 1.4.x | Verification showed Expressive is still alpha-only. The agent's earlier advice in the source conversation was wrong. |
| Stripe + 30-day trial | Play Billing, $1 one-time | Stripe for in-app digital goods risks removal from Play; Play Billing also eliminates the login. |
| UI first, then embeddings | Retrieval proven first / in parallel | UI for an unproven retrieval system is wasted work. |
| Continuous adaptive runtime optimizer | Device tier + one smoke check | Cost and failure surface far exceed the benefit. |
| Blue accent | White accent | Leaves colour free to carry meaning. |

> **2026-11-10 note.** The "device tier + one smoke check" row was overtaken by ADR-012 (accepted
> 2026-09-04): the code uses a measured `DeviceProfile` and a pure `RuntimePolicyEngine`, and lowers the
> shape on thermal and low-memory events. It does not run a benchmark loop. See the note under 4.7.
