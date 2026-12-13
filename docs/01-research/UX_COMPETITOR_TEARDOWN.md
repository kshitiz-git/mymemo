# M0 — Competitor UI/UX Teardown

**Date of research:** 2026-08-31 · **Method:** GitHub API metadata + recursive source-tree reads on
14 repositories + 6 web searches. Not screenshots, not READMEs alone.

---

## 1. Method

41 repositories were supplied as UI references. For each:

1. `gh api repos/<r>` → stars, SPDX licence, archived flag, `pushed_at`, language.
2. For the 14 most relevant: `gh api repos/<r>/git/trees/<branch>?recursive=1`, filtered to `.kt`,
   to read the **actual screen inventory from source paths**.

Reading file trees rather than screenshots is what produced the findings in §3. A screenshot shows
one screen; a file listing shows that an app needed twenty settings pages.

---

## 2. Licence triage — the finding that changed the plan

Of 41 repositories:

| Class | Count | Consequence |
|---|---|---|
| Permissive (Apache-2.0 / MIT) | 15 usable | ✅ Copyable |
| GPL-3.0 | 6 | ⛔ Read only |
| AGPL-3.0 | 2 | ⛔ Read only — and these are the two *best* chat references |
| Custom / NOASSERTION | 4 | ⚠️ Read only |
| **No licence at all** | 4 | ⛔ All rights reserved |
| Archived / trivial / wrong platform | 10 | Discard |

**Only ~15 of 41 are actually useful and legally safe.** Full detail in
`docs/05-security/LICENSE_REGISTER.md`.

The sharpest instance: `rikkahub` (7,306★) and `LastChat` are the most mature Android LLM chat
applications available, and both are AGPL-3.0. For a closed-source paid app they are museum
exhibits, not source material.

---

## 3. The config-explosion finding

The hypothesis going in was that local-AI apps fail non-technical users by making them configure
models. This is confirmed, from source trees rather than opinion:

| App | Evidence, counted from the repository |
|---|---|
| `rikkahub` | **20+ `Setting*Page.kt` files** — `SettingProviderPage`, `SettingModelPage`, `SettingSearchPage`, `SettingSpeechPage`, `SettingMcpPage`, `SettingPreferences{General,Network,Notification,Theme,UI}Page`, … |
| `Taewan-P/gpt_mobile` | A **4-screen provider wizard** before first use — `SetupPlatformTypeScreen` → `SetupPlatformListScreen` → `SetupPlatformWizardScreen` → `SetupCompleteScreen`. Plus `LocalModelsScreen`, `LocalModelPicker`, `LocalModelDownloadDialogs`, `LocalDownloadGuards`, `HuggingFaceAuthClient` |
| `Siddhesh2377/ToolNeuron` | **Ten tutorial screens** — `GuideRagScreen`, `GuideModelsScreen`, `GuideVlmScreen`, `GuideVoiceScreen`, `GuidePluginsScreen`, `GuideSecurityScreen`, `GuideServerScreen`, `GuideThemesScreen`, `GuideImagesScreen`, `GuideChatScreen`. The app needs a manual. |
| `ToolNeuron`, again | Ships **`InferenceCrashDialog.kt`** — a dedicated dialog for inference crashes. That file exists because the failure is common enough to design for. |
| PocketPal AI | Its README's step 2: *"Download a model — tap ☰ → Models, pick one that fits your phone"*, with a HuggingFace token flow. Issue #140 is a load-crash where the same GGUF fails in both PocketPal and ChatterUI. |

Supporting evidence from the wider community: quantization guides open by acknowledging that
newcomers see `model-Q4_K_M.gguf` and do not know what the letters mean, and that this is the
single biggest factor in whether a model runs at all.

**Conclusion.** The gap is real and it is structural, not cosmetic. M0's differentiator is
therefore an *absence*: zero model screens, zero tutorial screens, one settings screen
(`UI_SPEC.md` §8). `ToolNeuron`'s `InferenceCrashDialog` is also a direct warning about the 4 GB
target — hence the memory discipline in `ARCHITECTURE.md` §4.

---

## 4. Platform findings that changed decisions

### Material 3 Expressive is not stable

Stable `androidx.compose.material3` is **1.4.0** (baseline M3). Expressive components live in the
**1.5.0-alphaNN** train behind `@ExperimentalMaterial3ExpressiveApi`. Google has said 1.5.0 will
promote them, "later in 2026", without a date.

→ Decision 3.5: build on stable 1.4.x. This **reverses** earlier advice given in the source
conversation, which had assumed Expressive was ready.

### Navigation 3 is stable

Stable since November 2025. `android/nowinandroid` has migrated — its tree shows `SearchNavKey.kt`,
`BookmarksNavKey.kt`, `InterestsNavKey.kt`. `yuriy-budiyev/sketches` also uses it.

→ Decision 3.6: Nav3, with `nowinandroid` as the reference implementation.

### Answer shape — the research is unambiguous

The open question "card or paragraph?" resolves clearly:

- **Lead with a structured card.** Blending chat with structured elements beats chat-only; a
  paragraph buries the value the user came for.
- **NN/g:** users **rarely click citation links**, so citations mostly produce *perceived* trust and
  can create overtrust. Mitigations: style citations distinctly, put the source next to the specific
  claim, deep-link to the passage rather than the document.
- **Smashing Magazine:** conversational input takes 30–60 s and users get lost editing and
  re-typing. This directly supports the "search must not be a long-string box" instinct.
- **Mobile:** keep responses to one or two sentences; avoid paragraphs.

→ `UI_SPEC.md` §2: the answer card, value-first, source adjacent, no prose. And it is why the
source row deep-links to the **page**, not the file.

---

## 5. Reference mapping

The operative summary. Full per-screen mapping is in `SCREEN_INVENTORY.md` §8.

| M0 surface | Best reference | Licence | Verdict |
|---|---|---|---|
| Search | `android/nowinandroid` | Apache-2.0 | ✅ Copy — best available, and it is Google's own |
| Memory home | `LinkoraApp/Linkora` | MIT | ✅ Copy |
| Memory detail | `greyfreedom/PocketVault` | Apache-2.0 | ✅ Copy — most underrated find in the set |
| Grid + multi-select | `yuriy-budiyev/sketches` | MIT | ✅ Copy — small enough to read completely |
| Large grid at scale | `IacobIonut01/ReFra` | Apache-2.0 | ✅ Copy |
| In-chat citations | `Siddhesh2377/ToolNeuron` (`CitationStrip.kt`) | MIT | ✅ Copy |
| PDF preview | `BobbyESP/Docucraft` | GPL-3.0 | ⛔ Ideas only — closest visual analogue |
| Chat / streaming | `GetStream/stream-chat-android-ai` | custom | ⚠️ Ideas only — best streaming-text reference |
| Chat structure | `rikkahub`, `LastChat` | AGPL-3.0 | ⛔ Ideas only |
| Trust framing | `bitwarden/android` | GPL-3.0 | ⛔ Ideas only |

## 6. What NOT to copy

| Pattern | Seen in | Why it is wrong for M0 |
|---|---|---|
| Settings pages per subsystem | `rikkahub` (20+) | M0 has one settings screen. Every setting is a decision the user should not have had to make. |
| Provider / model onboarding wizard | `gpt_mobile` | Decision 4.4. This is the differentiator inverted. |
| Tutorial screens | `ToolNeuron` (10) | If it needs explaining, redesign it. |
| HuggingFace browsing | `ToolNeuron`, PocketPal | Never. |
| Decorative animation | `cinkhangin/serene` (`GlitchText`, `VinylDisk`, `Neumorphic`, `RadarAnimation`) | MIT and unusable — precisely the animation `DESIGN_SYSTEM.md` §5 forbids |
| Foreign design languages | `miuix` (MIUI), `compose-fluent-ui` (Windows Fluent) | Wrong visual language for a privacy document app on stock Android |
| Cloud/AI settings sprawl | `ReFra` (~30 `Cloud*Screen` + `AIModelsManagerScreen`) | Even a good app drifts here. Watch for it in ourselves. |
| Markwon-based markdown | `MarkdownTwain` | `AndroidView` hybrid inside Compose — a scroll-performance risk on a 4 GB device |

---

## 7. Honest limits of this research

- **Play Store review mining was not done.** One attempt returned noise (unrelated apps, social
  posts); Play review text is not reliably reachable this way. The user-friction evidence in §3
  comes from GitHub issues and READMEs instead, which is weaker for measuring what *non-technical*
  users feel.
- **Six repositories were triaged from metadata only**, not source: `Prism-File-Explorer`,
  `FileExplorer`, `farmerbb/Notepad`, `chatgpt-android`, `ComposeAI`, `compose-fluent-ui`.
- **No competitor app was installed or used.** Every conclusion here is from source and
  documentation, not from hands-on use.
- Star counts and licences are accurate **as of 2026-08-31** and will drift.

None of these gaps change the main conclusions, but they should be closed before any claim in this
document is repeated as fact in a pitch or a store listing.
