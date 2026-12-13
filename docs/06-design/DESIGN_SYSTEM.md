# M0 — Design System

**Status:** approved for build · **Date:** 2026-08-31
**Depends on:** `DECISIONS.md` §3

---

## 1. The idea

Monochrome, dark, quiet. The interface should feel like a well-made archive, not a consumer AI toy.
Colour is not decoration here — it is vocabulary, and it has exactly four words.

Reference point: Linear and Vercel, not a chat app.

---

## 2. Colour

### 2.1 Surfaces

```kotlin
val Base       = Color(0xFF0B0B0C)   // app background
val Surface    = Color(0xFF141416)   // cards, sheets, input bar
val SurfaceHi  = Color(0xFF1C1C1F)   // raised / pressed / selected
val Border     = Color(0xFF232326)   // 1dp hairlines
val BorderHi   = Color(0xFF33333A)   // focused input, selected card
```

**Not `#000000`.** Pure black smears visibly during scroll on many Android OLED panels — the pixel
transition from fully off is slower than between two near-blacks. `#0B0B0C` reads as black and
scrolls clean.

### 2.2 Text

```kotlin
val TextPrimary   = Color(0xFFFAFAFA)   // values, titles
val TextSecondary = Color(0xFFA1A1A6)   // labels, metadata
val TextTertiary  = Color(0xFF6B6B70)   // timestamps, hints, disabled
```

`TextPrimary` on `Base` is roughly 17:1 contrast; `TextSecondary` roughly 7:1; `TextTertiary`
roughly 3.6:1 — which is why tertiary is **never** used for anything a user must read, only for
decoration-adjacent metadata. Verify all three with a contrast checker before shipping.

### 2.3 The accent — white

```kotlin
val Accent       = Color(0xFFFFFFFF)   // primary button fill, active tab icon
val OnAccent     = Color(0xFF0B0B0C)   // text on the primary button
```

White, not blue. A single high-contrast accent on near-black is the cheapest premium look there
is, and — more importantly — it leaves every actual colour free to carry meaning. If blue were the
accent, a blue status indicator would be ambiguous.

### 2.4 Semantic colour — the only colour in the app

```kotlin
val Confirmed = Color(0xFF3ECF8E)   // green  — validated, current, saved
val Uncertain = Color(0xFFE8B44A)   // amber  — low confidence, superseded, ambiguous
val Destructive = Color(0xFFE5484D) // red    — delete, forget
```

Rules:

- These three appear **only** in those meanings. A green thing is a confirmed thing. Always.
- They appear as small indicators — an 8dp dot, a chip border, an icon tint — never as a fill
  behind text and never as a background.
- Nothing else in the app is coloured. No coloured category chips, no coloured file-type badges, no
  brand gradient. File types are distinguished by a monochrome glyph and a label.

This is what makes the "not found" and "uncertain" states legible at a glance, which is the
product's central honesty claim rendered visually.

### 2.5 Light theme

Dark-first per decision 3.1. A light theme is **not in v1**. The app declares
`android:forceDarkAllowed="false"` and sets `isNavigationBarContrastEnforced = false`.

If a light theme is added later, all of the above must be re-derived, not inverted — inverted dark
palettes always look wrong.

---

## 3. Type

| Role | Family | Size | Weight | Tracking |
|---|---|---|---|---|
| Value (the answer) | **JetBrains Mono** | 28sp | Medium | −0.5 |
| Value, inline | JetBrains Mono | 16sp | Medium | −0.25 |
| Screen title | Inter | 28sp | SemiBold | −0.5 |
| Section header | Inter | 13sp | Medium, all-caps | +0.8 |
| Card title | Inter | 16sp | Medium | 0 |
| Body | Inter | 15sp | Regular | 0 |
| Label / metadata | Inter | 13sp | Regular | 0 |
| Timestamp / hint | Inter | 12sp | Regular | 0 |
| Chip | Inter | 13sp | Medium | 0 |
| Button | Inter | 15sp | Medium | 0 |

**Every identifier renders in JetBrains Mono.** Not for style — a monospaced digit is materially
easier to read aloud, compare against a document, and spot a transcription error in. A GSTIN in a
proportional font is harder to verify, and verification is the whole point.

Line height 1.45× for body, 1.2× for values. Minimum body size 15sp — the target user is often over
40 and reading in bad light.

---

## 4. Spacing, shape, elevation

**Spacing** — 4dp base scale: `4 · 8 · 12 · 16 · 24 · 32 · 48`. Screen horizontal padding is 20dp.
Cards are 16dp inside.

**Shape**

| Element | Radius |
|---|---|
| Card, sheet | 16dp |
| Chip, small button | 12dp |
| Input bar, primary button | 28dp (fully rounded) |
| Thumbnail | 8dp |
| Dot indicator | full |

**Elevation: none.** No drop shadows anywhere. Depth comes from `Surface` on `Base` plus a 1dp
`Border`. Shadows on a near-black background produce mud.

---

## 5. Motion

Minimal, and only to explain state.

| Transition | Duration | Easing |
|---|---|---|
| Tab switch | 0 ms — instant crossfade | — |
| Screen push/pop | 250 ms | `FastOutSlowIn` |
| Bottom sheet | 300 ms | `FastOutSlowIn` |
| Answer card appears | 180 ms fade + 8dp rise | `LinearOutSlowIn` |
| Search results update | **no animation** | — |
| Chip toggle | 120 ms | `FastOutSlowIn` |

Search results are explicitly **not animated**. Results change on every keystroke; animating them
makes fast typing feel laggy and is the single easiest way to destroy the "instant" impression the
product depends on.

Nothing loops, nothing pulses, nothing bounces. No shimmer skeletons — a short honest text label
("Reading 42 of 500") beats a shimmer, because it carries information.

---

## 6. Components

| Component | Notes |
|---|---|
| `M0Scaffold` | Base background, 3-tab bottom bar, edge-to-edge with correct insets |
| `AnswerCard` | The product's signature component. Three states. See `UI_SPEC.md`. |
| `ValueRow` | Mono value + copy affordance. Whole row is the tap target. |
| `SourceRow` | Thumbnail + filename + page + date. Whole row taps through to the preview. |
| `MemoryCard` | Thumbnail or text preview, title, category glyph, source glyph, pin |
| `ResultRow` | Search result. Thumbnail, name, matched snippet with highlight, date, checkbox |
| `FilterChipRow` | Horizontally scrollable, single-select within a row |
| `SearchField` | Rounded, leading search glyph, trailing clear |
| `Composer` | Chat input. Attach, text field, mic, send |
| `EmptyState` | Glyph + one line + optional action. Never an illustration. |
| `ConfirmSheet` | Destructive confirmations. States consequences in numbers. |

### Touch targets

Minimum 48×48dp, always. The copy affordance on a value looks like a small icon but its target is
the full row height. The target user is often doing this one-handed while talking to someone.

---

## 7. Iconography

One family, monochrome, outline, 24dp, 1.5dp stroke. **Phosphor Icons (MIT)** or Material Symbols
Outlined — pick one and never mix.

No filled icons except the active bottom-tab item. No coloured icons, ever, other than the three
semantic tints in §2.4.

---

## 8. Material 3 — what we use and what we don't

Build on **stable `androidx.compose.material3` 1.4.x**. Material 3 Expressive is still in the
`1.5.0-alphaNN` train behind `@ExperimentalMaterial3ExpressiveApi`, and a paid product should not
sit on an experimental API.

| Use from M3 | Do not use |
|---|---|
| `Scaffold`, `NavigationBar`, `ModalBottomSheet` | Dynamic colour / Material You theming |
| `TextField` (restyled) | Default M3 colour roles |
| Ripple, typography scale as a base | `FilledTonalButton`, `ElevatedCard` |
| Window insets handling | Any elevation overlay |

Everything visual is overridden by the tokens above. M3 supplies behaviour, accessibility and
inset handling; it does not supply the look.

When 1.5.0 goes stable, revisit — the shape-morph and spring-motion pieces are the only Expressive
features worth adopting, and they are contained in `:core:design`.

---

## 9. Accessibility

Not optional, and cheap to get right at this stage.

- Content descriptions on every icon-only control.
- The answer card announces as one unit: *"GST number, 27AAAPA1234A1Z5, from GST Certificate PDF,
  page 1."* Not as five separate nodes.
- Support text scaling to 200% — the answer card must reflow, not clip. Test it.
- Never convey state by colour alone: the amber "uncertain" dot always ships with the word
  *"unconfirmed"*; the green dot is redundant reinforcement, not the signal itself.
- Minimum contrast 4.5:1 for anything readable; `TextTertiary` is excluded from that class by
  design and must not carry meaning.
- Respect `Settings.Global.ANIMATOR_DURATION_SCALE` — if the user has disabled animations, disable
  them.
