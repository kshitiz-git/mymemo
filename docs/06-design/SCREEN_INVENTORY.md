# M0 — Screen Inventory

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `DESIGN_SYSTEM.md`, `DECISIONS.md` §2

Every screen, sheet, dialog and state in v1. If it is not here, it does not exist. Behaviour is in
`UI_SPEC.md`; this file is the map and the count.

---

## 1. Navigation

```
                          M0Scaffold
                               │
        ┌──────────────────────┼──────────────────────┐
        │                      │                      │
   ┌────▼────┐           ┌─────▼─────┐          ┌─────▼────┐
   │ MEMORY  │           │   CHAT    │          │  SEARCH  │
   │  left   │           │  middle   │          │  right   │
   └─────────┘           │ (default) │          └──────────┘
                         └───────────┘

Jetpack Navigation 3. Each tab owns its own back stack.
Switching tabs preserves scroll position and state.
```

**Cold start lands on Chat.** Opening it loads no model (`ARCHITECTURE.md` §2).

---

## 2. Screen count

| Kind | Count |
|---|---|
| Major screens | 11 |
| Bottom sheets | 6 |
| Dialogs | 5 |
| Full-screen flows | 2 |
| Distinct states across the above | 24 |

Deliberately small. Every competitor examined drowned in settings pages — `rikkahub` ships 20+
`Setting*Page` files, `gpt_mobile` a four-screen provider wizard, `ToolNeuron` ten tutorial
screens. M0 has **one** settings screen and **no** tutorial, because there is nothing to configure.

---

## 3. Major screens

### 3.1 Chat tab

| ID | Screen | Purpose |
|---|---|---|
| `C1` | **Chat** | The active conversation. Composer at the bottom. |
| `C2` | **Chat history** | Past conversations. Reached from the top-left drawer icon. |

Chat has no separate "new chat" screen — the top-right `+` clears to the empty state in place.

### 3.2 Memory tab

| ID | Screen | Purpose |
|---|---|---|
| `M1` | **Memory home** | Everything M0 knows. Pinned first, then recent. Category chips. |
| `M2` | **Memory detail** | One document or one memory. Extracted fields, source, actions. |
| `M3` | **Category view** | Everything in one category. Reached by tapping a chip's "see all". |

### 3.3 Search tab

| ID | Screen | Purpose |
|---|---|---|
| `S1` | **Search** | One screen. Idle, typing, results and no-results are *states*, not screens. |

`S1` being a single screen is a deliberate decision. Search that navigates away from itself to show
results breaks the "instant" feeling — results appear beneath the field, in place.

### 3.4 Shared

| ID | Screen | Purpose |
|---|---|---|
| `P1` | **Preview** | In-app PDF / image / text viewer. Full screen. |
| `X1` | **Onboarding** | 3 steps, first launch only. |
| `X2` | **Folders** | Which folders M0 may read. Add, remove, re-scan. |
| `X3` | **Settings** | The only settings screen. Deliberately short. |
| `X4` | **Import status** | Detail of an in-progress or finished import, including failures. |

---

## 4. Bottom sheets

Sheets, not screens, because each returns the user to exactly where they were.

| ID | Sheet | Opened from |
|---|---|---|
| `B1` | **Attach** | Composer `+` — pick a file or take a photo |
| `B2` | **Source detail** | Tapping a source row — page, date, size, "Open original" |
| `B3` | **Value history** | Tapping the "2 values" chip — current and superseded, dated |
| `B4` | **Result actions** | Long-press a search result — open, share, export, delete |
| `B5` | **Bulk actions** | Appears when ≥1 result is selected |
| `B6` | **Edit memory** | Edit the text, category, pin state of a memory |

## 5. Dialogs

| ID | Dialog | Notes |
|---|---|---|
| `D1` | **Delete document** | States what else goes with it, in numbers |
| `D2` | **Delete chat** | *"2 memories from this chat will be kept."* + checkbox to delete them too |
| `D3` | **Forget memory** | Simple confirm |
| `D4` | **Export passphrase** | Set/confirm passphrase, with the "lose this and the backup is gone" warning stated plainly |
| `D5` | **Import passphrase** | Enter passphrase, shows what the file contains before restoring |

`D2` is decision 2.7 made visible. The dialog must state the number, not a vague warning.

---

## 6. States — the part that is usually skipped

### 6.1 Chat `C1`

| State | Content |
|---|---|
| Empty | Centre glyph, *"Ask me anything you've saved."*, 3 suggestion pills |
| Thinking (EXACT/LOOKUP) | Nothing. It resolves in under 150 ms — a spinner would flash. |
| Thinking (VAGUE) | Three-dot indicator, and if load exceeds 800 ms, *"Thinking…"* |
| Answer — found | `AnswerCard`, green dot |
| Answer — ambiguous | `AnswerCard`, amber dot, "2 values" chip |
| Answer — not found | `AnswerCard`, amber outline, *"I've never been given this."* + Add |
| Memory saved | Compact confirmation card, green check, Edit / Undo |
| Error | *"Something went wrong."* + Retry. Never a stack trace. |

### 6.2 Search `S1`

| State | Content |
|---|---|
| Idle | Recent searches, category chips, "1,284 items", recent grid |
| Typing | Results update per keystroke. **No spinner, no animation.** |
| Results | Grouped by category, `ResultRow` list, filters active |
| Selection | Checkboxes visible, count in the top bar, `B5` up |
| No results | *"Nothing matches 'xyz'."* + which filters are on + Clear filters |
| Empty library | *"M0 doesn't know anything yet."* + "Choose folders" |

### 6.3 Memory `M1`

| State | Content |
|---|---|
| Populated | Pinned, then recent, chips at top |
| Indexing | A slim inline banner: *"Reading 220 of 500"* — content stays usable beneath it |
| Empty | Same as search's empty library |

### 6.4 Import `X4`

| State | Content |
|---|---|
| Pass A running | *"Reading 220 of 500"* + real count |
| Pass A done, Pass B running | **"Ready — 500 documents"** + *"Getting smarter, 80/500"* |
| Complete | Count + how many failed, tappable |
| Failures | List of skipped files with a one-line reason each |
| Paused | *"Waiting for charger"* + "Run now anyway" |

The Pass A / Pass B split (`INGESTION_AND_OCR.md` §2) is a **UI requirement**, not just an
engineering one. The user must be told the app is usable before embeddings finish.

### 6.5 Preview `P1`

Loading · loaded · page-loading (paged PDFs) · missing original · locked (password PDF) · unreadable.

---

## 7. What is deliberately absent

| Not built | Why |
|---|---|
| Model settings, downloads, provider config | Decision 4.4. The differentiator. |
| Tutorial / guide screens | If it needs explaining, redesign it. `ToolNeuron` ships ten of these. |
| Theme picker | Dark-only in v1. |
| Advanced search screen | Chips do the job; a query-builder is a different product. |
| Folder tree browser | M0 is not a file manager. |
| Account, profile, sync | No identity exists. |
| Tags | Categories are derived. Manual tagging is work the user will not do. |
| Onboarding carousel of features | Three functional steps, then the app. |

---

## 8. Reference mapping

Which real, **licence-checked** repository to study for each surface. Full licence detail in
`docs/05-security/LICENSE_REGISTER.md`.

| Our screen | Study | Licence | Take | Change |
|---|---|---|---|---|
| `S1` Search | `android/nowinandroid` — `SearchScreen`, `RecentSearchQueryDao` | Apache-2.0 ✅ copyable | Recent-search persistence, result-state modelling, FTS wiring | Ours is per-keystroke with two chip rows and multi-select |
| `M1` Memory home | `LinkoraApp/Linkora` — `CollectionsScreen`, `CollectionLayoutManager`, `DataEmptyScreen` | MIT ✅ copyable | Grid/list switching, empty states, FAB state control | Cards carry extracted fields, not links |
| `M2` Memory detail | `greyfreedom/PocketVault` — `CustomFieldSection`, `AttachmentSection`, `HistoryPage` | Apache-2.0 ✅ copyable | Field-list layout with per-field copy; history view | Fields are extracted, not typed by the user |
| Grid + multi-select | `yuriy-budiyev/sketches` — `SketchesLazyGrid`, `Batch.kt` | MIT ✅ copyable | Nav3 usage, selection batching, grid performance | Mixed content types, not only images |
| `P1` Preview | `BobbyESP/Docucraft` — `PdfViewerScreen`, `PdfGestures` | GPL-3.0 ⚠️ **read only** | Viewer structure and gesture model as *ideas* | Write our own. Add match highlight. |
| `C1` Chat | `GetStream/stream-chat-android-ai` — `StreamingText`, `ChatComposer` | custom ⚠️ **read only** | Streaming-text and composer UX as *ideas* | Answer cards, not bubbles, for answers |
| `C2` History | `rikkahub` — `ChatDrawer`, `ConversationList` | **AGPL-3.0** ⛔ **read only** | Grouping conversations by recency | Far simpler. Ignore its 20+ settings pages entirely. |
| Citations | `Siddhesh2377/ToolNeuron` — `CitationStrip.kt` | MIT ✅ copyable | In-chat source-strip pattern | One source, tappable, not a strip of many |
| Trust framing | `bitwarden/android` | GPL-3.0 ⛔ **read only** | How a vault communicates safety in copy | Ours has no lock screen in v1 |
| Vault sheet | `IacobIonut01/ReFra` — `AddToVaultSheet` | Apache-2.0 ✅ copyable | Sheet composition | — |

⛔/⚠️ marked rows are **look, do not copy**. M0 is closed-source and paid; GPL and AGPL code cannot
enter it, and four repos in the original reference list have no licence at all, which is stricter
still.
