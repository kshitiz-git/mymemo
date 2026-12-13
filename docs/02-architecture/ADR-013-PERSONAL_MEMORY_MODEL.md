# ADR-013 — Personal memory: one table, deferred extraction, budgeted retrieval

**Status:** accepted · **Date:** 2026-09-04
**Detail:** `docs/04-memory/PERSONAL_MEMORY_ARCHITECTURE.md`
**Built so far (checked against the code 2026-11-10):** decisions 1 to 6 are not built. The `memories` table
already has `kind` and `pinned` columns, but `kind` is always `'note'`. There is no supersession, no
`source` or `confidence` column, no deferred extraction and no memory token budget. The write path is the
explicit "remember" command plus a pattern-based auto-save of declarative text. Decision 7 holds by another
route: a saved memory is also a `documents` row with one chunk, so it is found like any document, and
deleting it soft-deletes that document; `DeletedContentPurgeWorker` then removes its chunk, vector and
entity rows (in the code since 2026-11-10, not yet run on a device). See §0 and §3 of
`PERSONAL_MEMORY_ARCHITECTURE.md` for the exact state.

## Context

M0 remembers documents well and remembers its user barely at all. The `memories` table is written
only by an explicit "remember …" command, is never read back when answering, has one undifferentiated
category, and has no notion of one fact replacing another.

The product goal is a local assistant that knows who it is talking to across sessions. The hard
constraint is that every token of injected context is paid for in prefill, and prefill was measured
on 2026-09-04 as the dominant share of answer latency — a generated answer took 18.0 s on a 6 GB
emulator and 46.0 s on a 2 GB one, with the first token arriving well after the request.

So memory must make answers *better* without making them *slower*, on a phone, with a 1 B model.

## Decision

1. **One `memories` table with a `kind` discriminator** — `explicit`, `preference`, `identity`,
   `project`, `episodic`, `relation` — not one table per category. The categories differ in ranking
   and expiry, not in shape.
2. **Supersession reuses the `entities` pattern**: `is_current` + `superseded_by`, so "the password
   changed" behaves identically for a document identifier and for a remembered fact.
3. **Three write paths with different costs.** Explicit commands and deterministic rules run
   synchronously and cost microseconds. Model-based extraction runs **deferred and batched**, gated
   on charging or battery > 50 %, idle, cool, and no generation in flight.
4. **Retrieval is hybrid and reuses the existing reciprocal-rank fusion** over the existing vector
   index, plus an always-on layer for identity, explicit instructions and preferences.
5. **A hard token budget**: `memoryBudget = RuntimeConfig.contextTokens × 0.25`, with overflow
   dropped from the bottom so identity and explicit instructions survive.
6. **A relevance floor, and an empty result is a valid result.** Nothing weakly related is injected.
7. **Deleting a memory deletes its vector**, and a memory extracted from a document dies with it.

## Alternatives rejected

| Alternative | Why not |
|---|---|
| Inject the whole conversation history | Unbounded prefill. This is the cost that made the app feel broken. |
| Extract memories with a model call per user turn | Doubles latency on every message for a benefit the user did not ask for at that moment. |
| Separate tables per memory kind | Five retrieval paths to keep correct, for no query the single table cannot answer. |
| A dedicated graph database for relations | A `(subject, predicate, object)` row plus one-hop expansion covers the "user works_on Project A" case. A graph engine is a dependency looking for a requirement. |
| A separate vector index for memories | `vector_meta` already keys on model id and handles reindexing. Two indexes means two places to get model changes wrong. |
| Only explicit "remember" commands, as today | The assistant never notices anything. That is the feature gap this ADR exists to close. |
| Learn silently with no user-visible list | The thing that makes people uninstall. Every model-extracted memory is labelled and removable. |

## Consequences

**Easy now.** A follow-up three days later can retrieve the right project memory. Preferences apply
to every answer without being restated. The retrieval, fusion and vector machinery already exists and
is reused rather than rebuilt. On a low-memory phone the same code injects less, automatically,
because the budget is a fraction of the device's own context.

**Costs.**
- Deferred extraction means a memory can be *right but late* — stated today, used tomorrow. The
  deterministic rules exist specifically to cover the cases where "immediately" matters.
- Model-extracted memories will sometimes be wrong. Mitigated by a confidence gate, a visible
  "learned" label, and one-tap removal — not by pretending the model is reliable.
- The relevance floor will sometimes drop a memory that would have helped. Chosen deliberately: on a
  1 B model, an irrelevant injected memory does more damage than a missing one.
- Six memory kinds is six sets of ranking and expiry rules to tune, and they will be wrong at first.

**Reversal.** The migration is additive — new columns with defaults. Setting the write path to
explicit-only and the read path to off returns the app to today's behaviour without dropping data.

## Open, and not decided here

- **SQLCipher**, which protects against an unlocked device and an ADB backup at a read-latency cost
  that matters most on the phones that matter most. Measure first.
- **`entities` held 0 rows against 10 documents** on the 2026-09-04 test data. This ADR builds on the
  same extraction ideas; that result should be understood before more is built on top of it.
