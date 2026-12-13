# M0 — Licence Register

**Status:** authoritative · **Date:** 2026-08-31 (§5 and §6 rewritten against the code on 2026-11-10) · **Legally load-bearing**

M0 is a **closed-source, paid** Android application. That single fact makes this document a
constraint, not a formality.

> **The rule.** You may read any repository listed here. You may only **copy code** from those
> marked ✅. Copying from a ⚠️ or ⛔ row into M0 would either require open-sourcing the entire app
> (GPL/AGPL) or is straightforwardly unlicensed use.

All metadata below was read from the GitHub API on **2026-08-31** — stars, SPDX licence, archived
flag, last push. Re-verify before relying on it months from now; licences change.

---

## 1. Why this matters more than usual here

The two best Android AI-chat references in existence — `rikkahub` (7,306★) and its UI-overhauled
fork `LastChat` — are both **AGPL-3.0**. AGPL is the strongest copyleft in common use. Lifting a
composable from either into M0 would oblige us to publish M0's entire source.

Four further repositories in the original reference list carry **no licence at all**. No licence
means all rights reserved: copying is simply not permitted, regardless of the code being public.

This was not obvious from browsing the repositories, which is exactly why this register exists.

---

## 2. ✅ Safe to copy — permissive, alive, relevant

| Repository | ★ | Licence | Last push | What we take |
|---|---|---|---|---|
| `android/nowinandroid` | 21,749 | Apache-2.0 | 2026-08-27 | `SearchScreen`, `RecentSearchQueryDao`, search-state modelling, Room FTS wiring, **Baseline Profile** setup, Nav3 usage |
| `IacobIonut01/ReFra` | 2,700 | Apache-2.0 | 2026-08-29 | `AlbumTimelineScreen`, `CategoryCarousel`, `AddToVaultSheet`, large-grid performance |
| `LinkoraApp/Linkora` | 906 | MIT | 2026-08-26 | `CollectionsScreen`, `CollectionDetailPane`, `CollectionLayoutManager`, `DataEmptyScreen`, `FabStateController` |
| `Siddhesh2377/ToolNeuron` | 466 | MIT | 2026-05-18 | `CitationStrip.kt`; on-device AI structure as a cautionary reference |
| `farmerbb/Notepad` | 384 | Apache-2.0 | 2026-01-08 | Minimal note UX |
| `meticha/material-3-expressive-catalog` | 202 | Apache-2.0 | 2026-05-18 | Component vocabulary — reading reference |
| `colintheshots/MarkdownTwain` | 147 | Apache-2.0 | 2024-04-22 | ⚠️ stale, and Markwon-based (`AndroidView` hybrid). Perf risk — prefer not to depend on it |
| `vinceglb/ComposeAI` | 137 | Apache-2.0 | 2025-10-13 | Chat scaffold |
| `RikkaApps/MaterialThemeBuilder` | 130 | MIT | 2024-10-04 | Gradle theme generation (Java, dated) |
| `jordond/MaterialKolorBuilder` | 102 | MIT | 2026-08-27 | ⚠️ **archived** — use its *output*, never as a dependency |
| `isakaro/kwik-ui-android` | 94 | Apache-2.0 | 2025-12-02 | Cherry-pick source only. Do not add as a dependency — it carries components we do not need |
| `skydoves/chatgpt-android` | 3,868 | Apache-2.0 | 2026-01-03 | Chat patterns. Built on the Stream SDK, so partially inapplicable |
| `yuriy-budiyev/sketches` | 15 | MIT | 2026-08-30 | `SketchesLazyGrid`, `SketchesMediaGrid`, `Batch.kt` multi-select, Nav3. Small enough to read completely |
| `SysAdminDoc/FileExplorer` | 14 | MIT | 2026-08-30 | File-operation patterns |
| `greyfreedom/PocketVault` | 15 | Apache-2.0 | 2026-08-12 | `CustomFieldSection`, `AttachmentSection`, `HistoryPage`. **The closest structural match to `M2` in the whole list** |

**Attribution.** Apache-2.0 and MIT both require the licence text and copyright notice to be
preserved. M0 must ship an open-source licences screen listing every one of these it actually
borrows from. Generate it with a Gradle plugin rather than maintaining it by hand.

---

## 3. ⛔ / ⚠️ Read only — copying is prohibited

| Repository | ★ | Licence | Why blocked | Study it for |
|---|---|---|---|---|
| `rikkahub/rikkahub` | 7,306 | **AGPL-3.0** | Strong copyleft + network clause | `ChatPage`, `ChatDrawer`, `ConversationList`, `HistoryPage`, `AssistantMemoryPage`. Also its 20+ `Setting*Page` files — as an anti-pattern |
| `Cocolalilal/LastChat` | 343 | **AGPL-3.0** | Same | `ActivityTimelineSheet`, `AssistantOverlayScreen`, `ChatMessageBranch`, `ChatMessageCopySheet` |
| `Taewan-P/gpt_mobile` | 1,212 | GPL-3.0 | Copyleft | `ChatBubble`, `ThinkingBlock`, `ToolTraceBlock`. Its 4-screen provider wizard and `LocalModelPicker` are the anti-pattern M0 exists to avoid |
| `BobbyESP/Docucraft` | 9 | GPL-3.0 | Copyleft | Closest visual analogue. `PdfViewerScreen`, `PdfDocumentCanvas`, `PdfGestures`, `DocumentActionsSheet` |
| `Raival-e/Prism-File-Explorer` | 1,357 | GPL-3.0 | Copyleft | File-manager UX |
| `bitwarden/android` | 9,297 | GPL-3.0 | Copyleft | Trust-signal UX and security copy |
| `ImranR98/Obtainium` | 19,360 | GPL-3.0 | Copyleft + Dart/Flutter | Little value for a Compose app |
| `open-webui/open-webui` | 150,487 | custom, with a branding clause | Not OSI-permissive; Python/Svelte anyway | Chat information architecture as *ideas* only |
| `GetStream/stream-chat-android-ai` | 25 | custom (Stream) | Vendor licence, tied to their SDK | `StreamingText.kt`, `AITypingIndicator.kt`, `ChatComposer.kt` — **the best streaming-text reference found** |
| `c1ph3rj/Scanly` | 4 | custom | Unclear terms | On-device document edge detection |
| `aldefy/compose-skill` | 576 | custom | Unclear terms | Compose guidance |
| `zedlabs/ComposeNotes` | 46 | **NONE** | All rights reserved | — |
| `FammasMaz/MaterialChat` | 1 | **NONE** | All rights reserved | — |
| `rahulmasal/AetherisAI` | 7 | **NONE** | All rights reserved | — |
| `PocketLLM/PocketLLM` | 65 | **NONE** | All rights reserved + Flutter | — |

---

## 4. Dead — do not spend time here

| Repository | Reason |
|---|---|
| `YangDai2003/OpenNote-Compose` | **Archived** + GPL-3.0 |
| `composablehorizons/ComposeTheme` | **Archived** |
| `material-foundation/material-tokens` | **Archived** 2023-08-15, and it is CSS, not Android |
| `material-foundation/material-theme-builder` | **Archived**. Use the hosted web tool instead |
| `anitaa1990/NotesApp` | Architecture demo, last push 2024-11-30 |
| `Forteanjo/Material_3_Expressive` | 2★ trivial demo |
| `kk-amit/jetcompose` | 2★ |
| `cinkhangin/serene` | MIT, but its components (`GlitchText`, `VinylDisk`, `Neumorphic`, `RadarAnimation`) are precisely the decorative animation M0 forbids |
| `compose-miuix-ui/miuix` | Apache-2.0, but its own README says *"experimental, APIs may change without notice"*, and MIUI styling is the wrong visual language |
| `compose-fluent/compose-fluent-ui` | Windows Fluent styling on Android |
| `mlc-ai/mlc-llm` | An inference runtime, not UI |

---

## 5. Runtime dependencies and model licences

**Rewritten 2026-11-10 against the code**: `gradle/libs.versions.toml`, every `build.gradle.kts`, the
vendored `third_party/llama.cpp` and `models/`. Licence names for Maven artifacts
were read from each artifact's published POM (Google Maven and Maven Central) on 2026-11-10. The local
Gradle cache (`.gradle-user-home`) holds only `.aar` and `.jar` files and no POMs, so it could not be
used. "Not verified" means no primary source was read. This is a record of what the code uses, not legal
advice; "✅" below means "a permissive or standard SDK licence is named", not "reviewed by a lawyer".

### 5.1 Native runtime and model weights (personal build)

| Component | Licence | Commercial use | Notes |
|---|---|---|---|
| `ggml-org/llama.cpp` | MIT | ✅ | Compiled from source by `:llama-runtime` (`llama-runtime/src/main/cpp/CMakeLists.txt`). The local clone at `third_party/llama.cpp` is untracked (`.gitignore`) and was at commit `9cc33944f9b7a44243618d5522adae357d7fdc90` on 2026-11-10. The MIT text is below. `m0_llama_jni.cpp` is derived from the llama.cpp Android example. Other third-party sources vendored inside llama.cpp (only `licenses/LICENSE-jsonhpp`, nlohmann/json, MIT, is present) were not checked for what is linked into the library |
| **Gemma 3 1B IT**, file `gemma-3-1b-it-Q4_K_M.gguf` (806,058,240 bytes) | Gemma Terms of Use and Prohibited Use Policy | Permitted, with conditions | ⚠️ Not OSI-open. Distributed beside the personal APK (not inside it since 2026-11-10), pushed to the phone by `scripts/push-models.ps1`. `models/NOTICE` (added 2026-11-10, pushed with the files) states the terms and links to ai.google.dev/gemma/terms; the in-app "Licences & model terms" dialog repeats it. The terms were **not** read in full and no conclusion is recorded here: this is still a launch gate, and Kshitiz must do it |
| **EmbeddingGemma**, file `embeddinggemma-300M-qat-Q4_0.gguf` (277,852,192 bytes; called 308M in `DECISIONS.md`, 300M in the GGUF repo name) | Gemma Terms of Use | Same | Same notice, same open gate. Source named in the NOTICE: huggingface.co/ggml-org/embeddinggemma-300M-qat-q4_0-GGUF |

The `play` flavour contains no model weights. The GGUF files are not tracked in git (`*.gguf` is ignored);
only the `NOTICE` is. A fresh clone gets them with `scripts/download-default-models.ps1` into `models/`.

llama.cpp licence text, copied from `third_party/llama.cpp/LICENSE` on 2026-11-10 (this is the "full MIT
notice" that `m0_llama_jni.cpp` points to):

```
MIT License

Copyright (c) 2023-2026 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### 5.2 Libraries declared in the build (shipped in the APK)

| Artifact | Version | Used by | Licence named in the POM |
|---|---|---|---|
| `androidx.core:core-ktx` | 1.15.0 | app, billing, core:data, ingest, intelligence, llama-runtime | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-ktx` | 2.8.7 | app | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | 2.8.7 | feature:chat, memory, search | Apache-2.0 |
| `androidx.activity:activity-compose` | 1.10.0 | app, feature:chat | Apache-2.0 |
| `androidx.compose:compose-bom` → `ui`, `ui-graphics`, `ui-tooling-preview`, `foundation`, `material-icons-extended` | BOM 2025.02.00 (libraries 1.7.8) | app, core:design, feature:* | Apache-2.0 |
| `androidx.compose.material3:material3` | 1.3.1 | app, core:design, feature:* | Apache-2.0 |
| `androidx.navigation:navigation-compose` | 2.8.7 | app | Apache-2.0 |
| `androidx.work:work-runtime-ktx` | 2.11.2 | app, ingest | Apache-2.0 |
| `androidx.documentfile:documentfile` | 1.1.0 | ingest | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core`, `-android` | 1.10.1 | most modules | Apache-2.0 |
| `com.google.mlkit:text-recognition` | 16.0.1 | ingest | ML Kit Terms of Service. **Bundled** artifact: the Latin model ships inside the APK through `text-recognition-bundled-common` 17.0.0 (same licence). Earlier versions of this table said "unbundled"; that was wrong for the code |
| `com.google.mlkit:barcode-scanning` | 17.3.0 | ingest | ML Kit Terms of Service. Bundled (about 10 MB) |
| `com.tom-roush:pdfbox-android` | 2.0.27.0 | ingest | Apache-2.0 (Android port of Apache PDFBox). Was missing from this register |
| `com.android.billingclient:billing` | 9.1.0 | billing (play flavour only is meant to use it; the module is compiled into both) | "Android Software Development Kit License" |

Transitive libraries that ship because of the ones above, licence named in the POM: ML Kit `common` 18.11.0
and `vision-common` 17.3.0 (ML Kit Terms of Service); Google Play services `base` 18.5.0, `basement` 18.4.0 and
`tasks` 18.2.0 ("Android Software Development Kit License"); `datatransport:transport-runtime` 3.1.8 and
`firebase-encoders-json` 18.0.0 (Apache-2.0); AndroidX Room 2.7.0, SQLite 2.5.0 and Startup 1.1.1, pulled in
by WorkManager (Apache-2.0). Kotlin stdlib 2.1.0 is Apache-2.0. The rest of the transitive set was not
listed one by one: **not verified**. Generate that list with a licence plugin (checklist below).

Tests and build tooling (not shipped): `org.junit.jupiter:junit-jupiter` 5.11.4 (Eclipse Public License
2.0), `kotlin("test")` 2.1.0 and `androidx.test:runner` 1.7.0 / `androidx.test.ext:junit` 1.3.0
(Apache-2.0), Android Gradle Plugin 8.8.0 and the Kotlin Gradle plugin 2.1.0 (not checked).
SQLite and FTS5 come from the Android platform (public domain); FTS4 is the fallback.

### 5.3 Removed from this register on 2026-11-10 because the code does not use them

| Was listed | Why it is gone |
|---|---|
| MediaPipe LLM Inference (Apache-2.0) | No dependency in any build file; withdrawn by ADR-011 |
| `sqlite-vec` | No dependency; vector search is a Kotlin scan (`DECISIONS.md` 4.5 note) |
| Phosphor Icons (MIT), Inter and JetBrains Mono (SIL OFL 1.1) | No icon pack or font file is in the repository. `core/design/.../theme/Type.kt` maps `InterFamily` and `JetBrainsMonoFamily` to the system `SansSerif` and `Monospace` families; icons come from `material-icons-extended`. Add them back with their attribution if bundled later |

### The Gemma question is a real gate

Gemma's licence is permissive in practice but is **not** an OSI open-source licence. It carries a
use policy and redistribution obligations that a paid app embedding the weights must actually
comply with. Two actions before v1:

1. Read the current Gemma Terms of Use and Prohibited Use Policy in full and record the conclusion
   in this file with a date.
2. Confirm that redistributing the weights inside a Play-distributed paid app is permitted, and
   what notice must accompany them.

The `Generator` / `Embedder` interfaces in `ARCHITECTURE.md` §1 exist partly so that an
unacceptable answer here is a swap, not a rewrite.

**State 2026-11-10:** both Gemma files are already inside the personal APK, so item 2 applies to that
APK today and not only to a future Play build. A `NOTICE` file with the terms link is in the assets folder
and the Settings dialog repeats it. Neither is a record that someone read the terms. Both items stay open.

---

## 6. Obligations checklist before v1 ships

Checked against the code on 2026-11-10. A box is ticked only when the item is done; none is.

- [ ] Open-source licences screen in the app, generated, listing every borrowed dependency. *Partly
      done (re-checked 2026-11-21):* `app/src/main/java/app/m0/ui/shared/OpenSourceLicences.kt` lists
      llama.cpp/ggml (MIT), PDFBox-Android, ML Kit, Compose, AndroidX, Kotlin, Play Billing and, since
      2026-11-21, Bouncy Castle (it shipped unlisted because `core/data` declared it outside the version
      catalogue; `OpenSourceLicencesTest` only reads the catalogue). Still missing: the full licence and
      permission text (MIT requires the permission notice, not only the name and copyright line)
- [ ] llama.cpp MIT notice shipped with the app. *Partly:* name, licence and copyright line are in the app;
      the full MIT permission text is in §5.1 of this file only
- [ ] Apache-2.0 `NOTICE` content preserved where required. *Not checked*
- [ ] Gemma terms read, complied with, and the conclusion recorded here with a date. *Not done* (see the
      state note under "The Gemma question")
- [ ] A written check that no GPL/AGPL/unlicensed code reached the codebase — grep the git history
      for copied identifiers from §3 repositories. *Not done.* Git history starts at commit `8cb5676`
      (2026-11-10); the project had no history before that
- [ ] Play Data Safety form completed and consistent with `PRIVACY_ARCHITECTURE.md`. *Not done.* That file
      does not exist in the repository, and the `play` flavour's merged manifest has `INTERNET` from
      `transport-backend-cct` (`DECISIONS.md` 6.3 note)
- Not applicable now: font licences (no font files are bundled) and the `sqlite-vec` licence (not used).
  Re-open either if the code starts using it.
