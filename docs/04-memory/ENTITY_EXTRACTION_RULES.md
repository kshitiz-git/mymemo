# M0 — Entity Extraction Rules

**Status:** approved for build · **Date:** 2026-08-31
**Module:** `:extract` — pure Kotlin, **no Android dependencies**, JVM-unit-testable
**Depends on:** `docs/04-memory/STORAGE_AND_DB.md`

---

## 1. Why this module is the product

Decision 4.3: *the model never produces an identifier.* This module is how that rule is enforced
structurally rather than by prompt discipline.

When a user asks "what is my GST number", the correct system does not reason. It looks up a row
that was written months earlier by a regex that matched and a checksum that passed. The answer
takes 50 ms, is byte-identical to the certificate, and cannot be hallucinated because no model was
involved at any point.

Everything else in M0 — the embeddings, the language model, the hybrid retrieval — exists to handle
the *vague* questions. This module handles the ones that actually make people install the app.

It has no Android dependencies specifically so that its correctness can be proven in milliseconds
on the JVM, with no emulator, on every commit.

---

## 2. The pipeline

For each document, after text extraction:

```
raw text
   │
   ▼
1. NORMALISE      fix OCR confusions, collapse whitespace, uppercase candidates
   │
   ▼
2. CANDIDATE      run every type's regex over the normalised text
   │              → (type, raw match, char_start, char_end)
   ▼
3. VALIDATE       format check, then checksum where one exists
   │              → checksum_ok = 1 | 0 | -1
   ▼
4. CONTEXTUALISE  find the nearest label to the left/above; score proximity
   │              → label, context_score
   ▼
5. SCORE          confidence = f(checksum, context, OCR confidence, uniqueness)
   │
   ▼
6. GATE           below threshold → discard, do not store
   │
   ▼
7. RECONCILE      same type + same value → merge. Same type + different value → version.
   │
   ▼
entities table
```

Step 6 is the one that makes "I don't know" possible. A low-confidence candidate is **thrown away**,
not stored with a caveat. An identifier M0 is unsure about is worse than no identifier at all.

---

## 3. Normalisation

OCR on a phone photo of a passbook produces predictable confusions. Normalise **only inside
candidate windows**, never across the whole document, or you corrupt genuine text.

| Seen | Meant, in a numeric context | Meant, in an alpha context |
|---|---|---|
| `O`, `o` | `0` | `O` |
| `I`, `l`, `|` | `1` | `I` |
| `S` | `5` | `S` |
| `B` | `8` | `B` |
| `Z` | `2` | `Z` |
| `G` | `6` | `G` |

The rule: for a fixed-format identifier, we know which positions are digits and which are letters.
Apply the substitution **positionally**, then validate. If validation passes only after
substitution, record `confidence` one band lower — it was a repaired read, not a clean one.

Also: strip spaces and hyphens inside candidates (`27 AAAPA 1234 A1Z5` → `27AAAPA1234A1Z5`), collapse
whitespace, and normalise Unicode to NFKC.

---

## 4. Types

### 4.1 GSTIN — has a real checksum ✅

Format: 15 characters — `NNAAAAANNNNAZNA`

```
positions 1-2    state code, 01-38
positions 3-12   the PAN of the registrant
position  13     entity number for that PAN in that state, 1-9 or A-Z
position  14     'Z' (fixed)
position  15     check digit
```

```regex
\b[0-3][0-9][A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]\b
```

**Check-digit algorithm** (publicly documented, mod 36):

```kotlin
fun gstinChecksumOk(gstin: String): Boolean {
    if (gstin.length != 15) return false
    val code = { c: Char -> if (c in '0'..'9') c - '0' else c - 'A' + 10 }
    var sum = 0
    for (i in 0..13) {
        val v = code(gstin[i]) * (if (i % 2 == 0) 1 else 2)
        sum += v / 36 + v % 36          // fold the product back into base 36
    }
    val expected = (36 - sum % 36) % 36
    return code(gstin[14]) == expected
}
```

A GSTIN that fails this is **not stored**. It is an OCR error, and storing it would eventually
produce a confidently wrong answer — the one failure mode the product cannot survive.

### 4.2 PAN — format only, no usable checksum ⚠️

Format: `AAAAANNNNA` — 5 letters, 4 digits, 1 letter.

```regex
\b[A-Z]{5}[0-9]{4}[A-Z]\b
```

Structural checks that are safe to rely on:
- Position 4 is the holder type: `P` individual, `C` company, `H` HUF, `F` firm, `A` AOP,
  `T` trust, `B` BOI, `L` local authority, `J` artificial juridical person, `G` government.
  A character outside this set means it is not a PAN.
- Position 5 is the first letter of the surname (individual) or entity name.

The tenth character is a check character, but its algorithm is **not officially published**. Do not
invent one. Set `checksum_ok = -1` ("no checksum exists") and lean harder on context scoring.

Because PAN has no checksum, it must clear a **higher context threshold** than GSTIN — a bare
10-character token that happens to match the shape is not enough; it needs a nearby label.

### 4.3 Aadhaar — Verhoeff checksum ✅, but store **masked only** 🔴

Format: 12 digits, first digit never 0 or 1.

```regex
\b[2-9][0-9]{3}\s?[0-9]{4}\s?[0-9]{4}\b
```

Validated with the **Verhoeff** algorithm (standard dihedral-group check, implement from the
published multiplication/permutation/inverse tables).

**Storage rule — non-negotiable:**

```
entities.value        = NULL          ← the full number is NEVER persisted
entities.value_masked = "XXXX XXXX 1234"
```

Only the last four digits are kept, plus the fact that a valid Aadhaar was seen on this document.
The original image remains on the device and the user can open it; M0 simply never becomes a
database of Aadhaar numbers.

> ⚠️ **Legal.** India's Aadhaar framework places real restrictions on storing and displaying
> Aadhaar numbers. Masking is the conservative position and costs us nothing, since the user can
> always open the source document. Before launch, this specific decision should be checked by
> someone qualified — it is flagged in the risk register. Do not relax it to "store it, it's
> local" without that check.

### 4.4 IFSC — format only ⚠️

Format: 11 characters — 4 letters (bank code), then `0` (reserved), then 6 alphanumeric (branch).

```regex
\b[A-Z]{4}0[A-Z0-9]{6}\b
```

No checksum exists. `checksum_ok = -1`. The literal `0` in position 5 is a strong structural signal
and rejects most false positives on its own.

Optionally ship a static list of the ~150 common 4-letter bank codes to raise confidence when the
prefix is recognised. Do not *reject* on an unknown prefix — new banks exist.

### 4.5 Bank account number — context-dependent, no format 🔴

There is no national format. Lengths run roughly 9–18 digits and vary by bank.

This type is therefore **context-first**: a run of 9–18 digits is only a candidate if a label sits
near it.

```
labels: "a/c", "a/c no", "account no", "account number", "acct", "खाता",
        "खाता संख्या", "account", "अकाउंट"
```

Rules:
- No label within 40 characters → **discard**. Never store a bare digit run as an account number.
- If an IFSC was found on the same document, confidence rises — passbooks carry both.
- `checksum_ok = -1` always.
- This type has the highest false-positive risk in the whole set and the strictest gate.

### 4.6 Dates

Handle `DD/MM/YYYY`, `DD-MM-YYYY`, `DD.MM.YYYY`, `YYYY-MM-DD`, `DD Mon YYYY`, `Mon DD, YYYY`.

Ambiguity is real: `03/04/2026` is 3 April in India and 4 March in the US. Resolution order:
1. If either component is > 12, it is unambiguous.
2. Otherwise assume day-first, and record `confidence` one band lower.
3. Never silently pick — the ambiguity is stored so the UI can show both if it matters.

Dates matter beyond being an entity: a date near an identifier populates `entities.valid_from`,
which is what makes "what was my *old* account?" answerable.

### 4.7 Phone and email

Standard patterns. Low value on their own, useful as context signals and for the Memory tab.
Indian mobile: `\b(?:\+?91[\-\s]?)?[6-9][0-9]{9}\b`.

### 4.8 Generic registration / policy numbers

A catch-all for CIN, policy numbers, licence numbers, membership numbers. Purely label-driven:
find a known label, take the alphanumeric token after it, store with the label as `entities.label`.
`checksum_ok = -1`, confidence capped at medium.

This is what answers "which document has my company registration number?" without needing a rule
per document type in the world.

---

## 5. Context scoring

An identifier's credibility comes mostly from what sits next to it.

```
context_score:
  1.00  a known label within 20 chars, on the same line, to the left
  0.85  a known label within 40 chars, or directly above in the previous line
  0.60  a known label anywhere in the same chunk
  0.30  no label, but the document already has a corroborating entity
        (e.g. an IFSC on a page where we found an account-shaped number)
  0.00  nothing
```

Labels are stored in `entity_aliases` as data, seeded with English and Hindi/Devanagari, and
extensible without a release.

---

## 6. Confidence and the gate

```
confidence = 0.45 * checksum_component
           + 0.35 * context_score
           + 0.15 * ocr_component
           + 0.05 * uniqueness_component

checksum_component   1.0 if checksum_ok == 1
                     0.5 if checksum_ok == -1 (no checksum exists for this type)
                     0.0 if checksum_ok == 0  → discarded before scoring anyway
ocr_component        the OCR engine's mean confidence over the matched span,
                     or 1.0 for a text-layer PDF; minus 0.2 if positional repair was applied
uniqueness_component 1.0 if this is the only candidate of this type in the document,
                     falling as more compete
```

### Thresholds

| Type | Store if ≥ | Show as confident if ≥ |
|---|---|---|
| GSTIN (checksum passed) | 0.55 | 0.75 |
| Aadhaar (checksum passed) | 0.55 | 0.75 |
| PAN | 0.70 | 0.85 |
| IFSC | 0.65 | 0.80 |
| Account number | 0.80 | 0.90 |
| Date | 0.50 | 0.70 |
| Generic / policy | 0.65 | 0.80 |

Below "store" → discarded silently. Between the two → stored, and the answer card renders in the
**ambiguous** state (amber) rather than the confident one.

**A failed checksum is never stored, at any confidence.** This is the rule that turns "AI might be
wrong" into "M0 does not answer unless it is right".

---

## 7. Reconciliation and versioning

When a new candidate arrives for a type that already has rows:

| Situation | Action |
|---|---|
| Same normalised value | Merge. Keep the higher confidence. Add the new document as an additional source. |
| Different value, new document has a **later** `valid_from` | New row `is_current = 1`; old row `is_current = 0`, `superseded_by = new.id`. |
| Different value, dates unknown or equal | **Both stay current.** The answer card renders the ambiguous state and shows both, newest first. Do not guess which is real. |
| Different value, new document is **older** | Store with `is_current = 0`. It is history. |

The old value is never deleted. U5 — "what was my old bank account?" — is answered entirely from
`is_current = 0` rows.

---

## 8. Testing — the acceptance bar for this module

`:extract` is pure Kotlin so all of this runs on the JVM in under a second.

**Required test classes:**

1. **Known-valid** — real-format identifiers of every type, all must extract with checksum pass.
2. **Known-invalid** — identifiers with one character changed so the checksum fails. Every one must
   be **rejected**. This is the most important test in the repository.
3. **OCR-damaged** — `O`↔`0`, `I`↔`1`, `S`↔`5` substitutions at each position; positional repair
   must recover them and drop confidence a band.
4. **Near-misses** — an invoice number that looks like a PAN, a phone number that looks like an
   account number, a date that looks like a policy number. All must be rejected or correctly typed.
5. **Context** — the same digit run with and without a label; without must be discarded for account
   numbers.
6. **Versioning** — two passbooks, different dates → correct `is_current` / `superseded_by`.
7. **Aadhaar masking** — assert that no test can produce a row where a full 12-digit Aadhaar is
   present in `entities.value`. This is a property test, not an example test.

**Bar:** zero false positives on class 2 and class 4. A missed identifier is a bug worth fixing. A
wrongly reported identifier is a product failure.
