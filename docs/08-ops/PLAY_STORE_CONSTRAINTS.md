# M0 — Google Play Constraints

**Status:** approved, with open verifications · **Date:** 2026-08-31

What Google Play permits, what it forbids, and where M0's plan is resting on something not yet
confirmed. Every ⚠️ in this file is a launch risk that must be closed before the store listing.

---

## 1. Payments — Play Billing, and why Stripe is out

### The decision

Stripe was the original plan. It is now out. Play's Payments policy requires Google Play's billing
system for in-app purchases of digital goods, and selling M0's functionality through Stripe inside
a Play-distributed app risks removal — the worst possible outcome for a product with no other
distribution channel.

### The unexpected benefit

Play Billing **eliminates the login problem entirely**, which was the other hard constraint
(decision 6.1 — Kshitiz would personally refuse a "local AI" app that asked him to sign in).

```
Play Billing entitlement is keyed to the user's Google account, by Play.
  → M0 shows no sign-in screen
  → M0 stores no identity
  → queryPurchasesAsync(ProductType.INAPP) restores the purchase on any
    device signed into the same Google account
  → cache the result locally, so the app works offline
```

There is no server that knows the user exists, and the claim survives scrutiny.

### Implementation rules

| Rule | Consequence if broken |
|---|---|
| The product is **non-consumable**. Never call `consumePurchase`. | The user could be charged twice; restore breaks |
| **Acknowledge within 3 days** | Play auto-refunds and revokes the purchase |
| Call `queryPurchasesAsync` on launch **and** `onResume` | Purchases completed outside the app are missed |
| Cache entitlement locally | The app must work in aeroplane mode |
| Offer an explicit "Restore purchase" control | Users expect it, and it costs nothing |

### Fees — ⚠️ verified from documentation, not from our own Play Console

| When / where | Structure |
|---|---|
| From 2026-06-30 | Service fee starts at **10%** on the first $1M annual earnings, plus a **separate 5% billing fee** in the US, UK and EEA |
| From 2026-09-30 | New "Apps Experience" program rate cards go live, cutting the new-install service fee to **15%** for qualifying apps (existing-install 20%), excluding the billing fee |
| 🇮🇳 India | Sits in "Rest of World". **No change until 2027-09-30** — India remains on the older structure today |

Link-out / alternative billing exists post-Epic, but enrolled developers must report link-out
transactions and pay the applicable service fee from 2026-10-01, so it does not avoid the fee.
**Conclusion: use Play Billing directly.**

> ⚠️ **Open (Q2).** Does a Play developer account exist for this? What are the current verification
> and closed-testing requirements for a new personal developer account? This directly gates the
> launch timeline and must be answered early, not discovered late.

### What $1 actually means

At $1 one-time, after Play's cut, roughly $0.70–0.85 lands. **~10,000 sales ≈ $7.5k.** This price
is a friction test, not a revenue plan, and should be reasoned about that way (decision 7.5).

Play applies local pricing and handles tax across ~170 countries, which satisfies the "works
worldwide, no hassle" requirement without any work on our side.

---

## 2. Model delivery and updates

This resolves the contradiction between "server-controlled model updates" and "offline,
privacy-first".

### The policy line

| Action | Permitted? |
|---|---|
| Download **model weights / data** at runtime | ✅ Yes. This is Google's own pattern — ML Kit offers "dynamically downloaded" models |
| Download **executable code** (dex, JAR, `.so`) from outside Play | ⛔ No. Device and Network Abuse policy. App suspension. |
| Ship assets via **Play Asset Delivery** | ✅ Yes. Asset packs contain no executable code by definition |
| Modify or update the app by any mechanism other than Play | ⛔ No |
| Interpreted code in a sandbox with only *indirect* API access | ✅ Narrow carve-out — not relevant to M0, do not go near it |

So: **"replace the model weights over the air" is allowed. "Replace the model engine over the air"
is not.**

### The v1 answer: the update server is Google Play

No M0 backend. Model weights ship as **Play Asset Delivery on-demand asset packs**, which do not
count toward the listed install size and arrive through Play's own infrastructure.

This keeps *"your data never leaves your device"* **literally true** — the only network traffic is
Play's billing and delivery machinery, which every Android app has.

The door for a future CDN stays open, for weights only, and taking it would be a deliberate
decision recorded as an ADR — not a drift.

### PAD size limits — ⚠️ must be re-verified (Q4)

Values found in sources that conflict and skew to 2020–21:

| Mode | Reported limit |
|---|---|
| install-time | ~1 GB, only one such pack |
| fast-follow | one pack; 512 MB per one source, 1 GB per another |
| on-demand | ~512 MB each, **≤50 packs total** including the others |

Fast-follow and on-demand packs are delivered as archives expanded into internal storage and
located via the PAD library — the app must never assume a path. Treat the files as read-only.

**Do not design the pack layout until these numbers are confirmed against the current official
"Download size limits" page.**

---

## 3. Storage permissions — the biggest product risk

### The position

M0 uses **SAF only**: `ACTION_OPEN_DOCUMENT_TREE` with persisted URI permissions. The user chooses
folders. `MANAGE_EXTERNAL_STORAGE` ("All files access") is **not requested**.

### Why

Play restricts All-files access to app categories where broad file access is core — file managers,
antivirus, backup and similar. M0 is a document memory app, which is not obviously in that set. A
rejected listing costs far more than an extra tap during onboarding.

> ⚠️ **Open (Q1).** Confirm against the current Play declaration requirements before `:ingest` is
> built. If SAF genuinely cannot deliver an acceptable experience, that becomes a **product**
> conversation — not a reason to request a permission we cannot justify.

### Related

- `READ_MEDIA_IMAGES` (API 33+) may be worth requesting for the photo case specifically; it is far
  less contentious than All-files access, and the Photo Picker requires no permission at all.
- Every permission M0 requests must be defensible in one sentence on the store listing.

---

## 4. Data Safety declaration

The Data Safety form is a **binding declaration**. It must match the code, and it will be
straightforward here because the honest answer is the good answer:

| Question | M0's answer |
|---|---|
| Does the app collect or share user data? | **No** |
| Is data encrypted in transit? | N/A — no user data is transmitted |
| Can users request deletion? | Yes — in-app, immediate, and it cascades |
| Does the app have an account system? | **No** |
| Third-party SDKs that collect data? | Play Billing only. ML Kit models are on-device. |

⚠️ If crash reporting is ever added, this form changes and so does the privacy claim. Any crash
reporter must be opt-in and content-scrubbed, or absent. Decide before launch, not after.

---

## 5. Other applicable policies

| Policy | Relevance |
|---|---|
| Device & Network Abuse | §2. The dynamic-code rule. |
| Payments | §1. Play Billing required for in-app digital goods. |
| Permissions & APIs that access sensitive information | §3. All-files access. |
| User Data | §4. Data Safety must match reality. |
| Background location | N/A — M0 requests no location |
| Accessibility API misuse | N/A **and it must stay that way** — accessibility-service ingestion is permanently out (`PRD.md` §8) |
| Families | N/A — not targeting children |
| AI-Generated Content | ⚠️ M0 generates text on-device. Review current requirements around AI content, reporting mechanisms and disclosures. |

---

## 6. Technical requirements

| Requirement | M0 |
|---|---|
| Target API level | Must meet Play's current minimum. Set `targetSdk` to the latest stable. |
| App Bundle (AAB) | Required. Needed for PAD anyway. |
| 64-bit | Native libs must ship arm64-v8a. Consider dropping 32-bit entirely. |
| Base module size | ≤ 200 MB compressed. Model weights go in asset packs, which is exactly why. |
| Signing | Play App Signing. **Back up the upload key** — losing it is a serious, slow problem. |

---

## 7. Open verifications — the launch gate

| # | Question | Blocks | Owner |
|---|---|---|---|
| Q1 | Is SAF-only sufficient, and would All-files access be approved if ever needed? | `:ingest` | — |
| Q2 | Does a Play developer account exist? Current verification / closed-testing rules? | Timeline | Kshitiz |
| Q4 | Current PAD size limits and pack-count caps | Model packaging | — |
| Q6 | Gemma Terms of Use — redistribution inside a paid app | Everything | — |
| Q7 | Current AI-generated-content policy requirements | Listing | — |

None of these block the personal APK. All of them block the store listing, and the cheapest time to
answer them is now. (This sentence used to say "because no code exists". That stopped being true: the
app builds in two flavours, the personal flavour runs on an emulator, and the Play Billing code path
exists but is unconfigured, with an empty product ID in `BillingConfiguration`. See §8.)

---

## 8. What the code does against this document (checked 2026-11-10)

| Topic | Code |
|---|---|
| Billing (§1) | `:billing` has the purchase, acknowledge (`BillingManager.kt:369`) and `queryPurchasesAsync` (`:258`) paths and never calls `consumePurchase`. The product ID is `""`, so nothing can be bought. The personal flavour removes the `BILLING` permission and creates no `BillingClient`. No Play Console product exists |
| Model delivery (§2) | No Play Asset Delivery pack: `settings.gradle.kts` has no asset-pack module. The personal flavour carries the two GGUFs as APK assets, so its debug APK is 1,240,926,980 bytes. The `play` flavour has no model files at all, so a Play build has no model source yet. Not decided: see `DECISIONS.md` 8.2 / 8.4 note |
| Storage (§3) | SAF only, as written. No `MANAGE_EXTERNAL_STORAGE` in either manifest |
| Data Safety (§4) | The "no third-party SDK that collects data" answer is not yet backed by a measurement. The `play` flavour's merged manifest (build log of 2026-09-04) declares `INTERNET`, added by `com.google.android.datatransport:transport-backend-cct:3.1.8`, a transitive dependency; the personal flavour strips it. ML Kit is bundled (no model download), but what its telemetry transport sends was not measured. See `DECISIONS.md` 6.3 note |
| Technical (§6) | `targetSdk` 35, `minSdk` 26, ABIs `arm64-v8a` and `x86_64` only. The base module would be far above 200 MB with the GGUFs inside it, which is why §2 specifies asset packs; a Play build needs that decision first. `app/build.gradle.kts` has no release signing config |

Nothing in §5 or §7 changed. Every question in the §7 table is still open.

