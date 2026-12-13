# M0 — UI Specification

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `DESIGN_SYSTEM.md`, `SCREEN_INVENTORY.md`, `RETRIEVAL_SPEC.md`

Behaviour, screen by screen. `SCREEN_INVENTORY.md` says what exists; this says what it does.

---

## 1. The first five minutes

The whole onboarding, start to useful:

```
0:00  Install, open.
      "Everything stays on your phone. No account. No cloud. No login."
      Three tiny rows: Works offline · Nothing is uploaded · You can export it all
      [ Choose folders ]                                  ← white primary button
      Skip for now                                        ← ghost

0:15  System folder picker. M0 pre-suggests folders that exist by name:
      Download · DCIM/Camera · Pictures/Screenshots · WhatsApp Documents · WhatsApp Images
      The user ticks what they want. Nothing is read until they confirm.

0:30  "Reading 12 of 340" — a real count, not a spinner.
      The app is already open on the Chat tab and already usable.

2:00  "Ready — 340 documents"  +  "Getting smarter, 40/340"
      Pass A is done. Everything findable. Pass B runs on in the background.

2:10  User types "gst" in Search.  Number on screen before they finish typing.
```

**No account step. No model step. No tutorial. No permission the user cannot explain.**

Compare: `gpt_mobile` needs a four-screen provider wizard before the first message, and
`ToolNeuron` ships ten tutorial screens. M0 gets to a working answer in about two minutes with two
taps.

---

## 2. `C1` Chat

### Layout

```
┌──────────────────────────────────────┐
│  ☰                          M0    +  │   drawer · title · new chat
├──────────────────────────────────────┤
│                                      │
│                    ┌───────────────┐ │
│                    │ mera gst kya  │ │   user, right, Surface
│                    │ hai           │ │
│                    └───────────────┘ │
│  ┌─────────────────────────────────┐ │
│  │ ● GST NUMBER                    │ │   green dot · label
│  │                                 │ │
│  │ 27AAAPA1234A1Z5            ⧉    │ │   JetBrains Mono 28sp
│  │ ─────────────────────────────── │ │
│  │ ▸ GST Certificate.pdf · page 1  │ │   tap → P1 at page 1
│  │   added 12 Mar 2026             │ │
│  └─────────────────────────────────┘ │
│                                      │
├──────────────────────────────────────┤
│  +  │ Ask or tell me…      │  🎤  ➤  │   composer
└──────────────────────────────────────┘
```

### Rules

- **The answer card is not a message bubble.** Answers are cards; only user turns are bubbles.
- No prose around the value. No *"Based on your documents, your GST number appears to be…"*.
- The value row's tap target is the full row height (≥48dp), not just the copy glyph. Tapping
  copies and shows a brief toast.
- The source row is tappable and goes to `P1` **at the right page**, with the matched line
  highlighted.
- EXACT and LOOKUP routes show **no thinking indicator** — they resolve under 150 ms and a flashed
  spinner reads as jank. VAGUE shows a three-dot indicator, plus "Thinking…" if it passes 800 ms.

### The three answer states

| State | Indicator | Content |
|---|---|---|
| **found** | green dot | Label, value, copy, one source |
| **ambiguous** | amber dot + `2 values` chip | The most likely value; chip opens `B3` with both, dated, current first |
| **not found** | amber 1dp outline, no fill | *"I've never been given this."* + `Add <thing>` primary button |

The not-found card is calm — no red, no warning glyph, no apology. It is a normal outcome. This
state is the product's honesty claim rendered as a component, and it must never feel like an error.

### "Remember this"

User types anything the router reads as a store intent ("remember…", "yaad rakhna", "note:").

```
┌─────────────────────────────────┐
│ ✓ SAVED TO MEMORY               │   green check
│ Meeting — Thursday, 7th         │
│ [Note]                          │   category chip
│ Edit            Undo            │   ghost buttons
└─────────────────────────────────┘
```

The confirmation is **mandatory**. Silent saving means the user never learns to trust it, and the
whole "it remembers what I tell it" promise depends on visible confirmation.

### Composer

`+` opens `B1` (attach). Mic is v1.1 — show it disabled with a "coming soon" tooltip, or hide it
entirely. Prefer hiding: a disabled control is a small broken promise on every screen.

Send is disabled while empty. Enter inserts a newline; send is the button.

---

## 3. `C2` Chat history

Reached from `☰`. A list, grouped **Today / Yesterday / This week / Earlier**. Each row: derived
title (first user message, truncated), a snippet, a timestamp.

Swipe to delete → `D2`, which must state the number:

> **Delete this chat?**
> 2 memories created here will be kept.
> ☐ Delete those too
> [Cancel] [Delete]

That checkbox, defaulting **off**, is decision 2.7. Deleting a conversation must not silently
destroy facts the user asked M0 to remember.

---

## 4. `S1` Search — one screen, four states

### Idle

```
┌──────────────────────────────────────┐
│  🔍  Search everything               │
├──────────────────────────────────────┤
│  RECENT                              │
│  gst                                 │
│  bank passbook                       │
│  insurance                           │
│                                      │
│  IDs  Bank  Business  Insurance  ▸   │   category chips
│  PDF  Image  Text                    │   type chips
│                                      │
│  1,284 items                         │
│  ┌────┐ ┌────┐ ┌────┐                │   recent grid
│  └────┘ └────┘ └────┘                │
└──────────────────────────────────────┘
```

### Typing — the state everything else is built for

- FTS5 prefix query fires on **every keystroke**. Results replace in place.
- **No animation on the result list.** None. Animated reordering at typing speed feels broken and
  destroys the instant impression the product is sold on.
- **No spinner.** Ever. If results take long enough to need one, the design has failed.
- Vector results merge in after a 300 ms pause, appended below without reordering what is already
  visible — a list that reshuffles under the user's thumb is worse than a slower list.
- The matched term is highlighted in each snippet with a `SurfaceHi` background, not a colour.
- A small `41 ms` label sits at the top-right of the list. It is a real measurement and it is the
  cheapest possible proof of the core claim.

### Results

Grouped by category with sticky headers. Each `ResultRow`: thumbnail · filename · matched snippet ·
date · type glyph. Long-press enters selection; `B5` rises with Share / Export / Delete.

### No results

> **Nothing matches "xyz".**
> Filters on: Business, PDF
> [Clear filters]

Always say **which filters are active**. A user who has forgotten a chip is toggled will otherwise
conclude the app is broken.

---

## 5. `M1` Memory home

Title *"Memory"*, subtitle *"1,284 things I know"* — plain-language framing that carries the
product's promise without explaining it.

Pinned cards first, then reverse-chronological. Card kinds:

| Kind | Renders as |
|---|---|
| Document with entities | Thumbnail · name · *"3 details"* · category glyph |
| Document without entities | Thumbnail · name · date |
| Typed memory | The text itself · date · chat glyph |
| Entity | Label · masked-or-full value in mono · source glyph |

While indexing, a slim inline banner sits under the chips — *"Reading 220 of 500"* — and content
below it stays fully usable. Never a blocking overlay.

---

## 6. `M2` Memory detail

```
┌──────────────────────────────────────┐
│  ←                              ⋯    │
│  ┌────────────────────────────────┐  │
│  │       document preview         │  │   tap → P1
│  └────────────────────────────────┘  │
│  passbook_front.jpg                  │
│  Bank · added 12 Mar 2026            │
│                                      │
│  EXTRACTED                           │
│  ● Account number   00123456789  ⧉   │
│  ● IFSC             SBIN0001234  ⧉   │
│  ○ Branch           Andheri East ⧉   │   amber ○ = unconfirmed
│                                      │
│  SOURCE                              │
│  passbook_front.jpg · 2.1 MB         │
│  [ Open original ]                   │
│                                      │
│  Edit                        Forget  │   Forget in red
└──────────────────────────────────────┘
```

Each extracted row copies on tap. A superseded value shows an amber dot and a `previous` chip, and
tapping opens `B3`.

Reference: `greyfreedom/PocketVault`'s `CustomFieldSection` and `AttachmentSection` (Apache-2.0,
copyable) — the closest existing structural match to this screen.

---

## 7. `P1` Preview

In-app, always. Never handed to an external viewer — that would put the user's document into
another app's process and quietly break the privacy claim (decision 2.8).

| Type | Behaviour |
|---|---|
| PDF | `PdfRenderer`, page strip at the bottom, pinch-zoom, opens at the cited page with the matched line highlighted |
| Image | Zoom and pan; if a QR is present, a `Show QR only` action crops to `qr_codes.bounds` |
| Text | Monospace, selectable, matched term highlighted |

Top bar: filename, page indicator, share. Missing original → *"This file isn't on this device any
more."* plus what M0 still knows from it, which is usually the thing the user actually wanted.

---

## 8. `X3` Settings — deliberately short

```
FOLDERS
  Manage folders                    →     X2
  Re-scan now

YOUR DATA
  Export                            →     D4
  Import                            →     D5
  Delete everything                 →     confirm

M0
  Unlock everything            $1   →     Play Billing
  Restore purchase
  Open-source licences
  Version 1.0.0 (1)
```

That is the entire settings surface. **No model settings, no theme picker, no advanced section.**
If a future feature needs a setting, that is evidence the feature is wrong before it is evidence
the settings screen is short.

---

## 9. Copy rules

- Short sentences. No exclamation marks. No emoji in UI strings.
- Never use the words *AI*, *LLM*, *model*, *embedding*, *vector*, *RAG*, *index*, *token*, or
  *quantization* anywhere a user can see them.
- Say *"M0"* or *"it"*, never *"the assistant"*.
- State the positive: *"Works offline"*, not *"Doesn't need internet"*.
- Numbers, never vagueness: *"Reading 220 of 500"*, not *"Almost done"*.
- Not-found copy is neutral: *"I've never been given this."* — not *"Sorry, I couldn't find…"*.

---

## 10. Performance rules that are UI decisions

| Rule | Why |
|---|---|
| Opening the Chat tab loads no model | Otherwise every launch costs ~529 MB on a 4 GB phone |
| Search animates nothing | Reordering at typing speed reads as lag |
| No shimmer skeletons anywhere | A real count carries information; a shimmer carries none |
| Thumbnails pre-generated in Pass A | Generating from a content URI during scroll cannot hit 60fps |
| Lists are keyed by stable id | Prevents full recomposition on every result update |
| Baseline Profiles for all three tabs | Copy the setup from `nowinandroid` (Apache-2.0) |
