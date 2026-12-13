# M0 answer speed plan

Owner: intelligence. Started 2026-11-11. Every phone number below was measured on a OnePlus Nord CE4
(Snapdragon 7 Gen 3 / SM7550, 8 GB, serial `4cd2aaac`) with `scratchpad/bench.sh` through the
debug `app.m0.debug.ASK` broadcast, unless the row says "not measured".

## Where the time goes (one grounded question)

Question: a grounded question over the user's own PDFs (text not recorded). Generator
`gemma-3-1b-it-Q4_K_M.gguf`, build installed 2026-11-11 03:11 IST.

| Stage | ms | Source |
|---|---|---|
| search (embed question + vector + keyword) | 1,182 | `LocalChatRepository timing:` 03:22 IST |
| passages (read + trim 6 passages) | 874 | same line |
| model load (generator, cold) | 963 | `LlamaCppLocalGenerator timing:` |
| **prefill** (evaluate ~500-token prompt) | **10,394** | same line |
| decode (46 tokens) | 4,051 | same line |
| **total** | **17,600** | `DebugAsk answered in` |

Before the prompt diet (2026-11-11 02:28 IST): 28.5 s total. Prefill is 59 % of the total; it is the
target.

## Runtime shape sweep (2026-11-11, 03:20-03:30 IST)

Same grounded question, ctx 4096, overrides through `files/debug_runtime.properties`.

| Setting | prefill ms | total ms | Verdict |
|---|---|---|---|
| default (policy picked ubatch 256, 4 threads) | 10,394 | 17,600 | baseline |
| micro_batch=128 | 15,714 | 31,903 | 51 % slower prefill; search 11.7 s that run (not explained, possibly indexing contention) |
| micro_batch=256 (explicit) | 10,932 | 16,650 | same as baseline (noise ~5 %) |
| micro_batch=256, batch_threads=8 | 28,830 | 34,931 | 2.6x slower: little cores stall every step |
| micro_batch=256, threads=6, batch_threads=6 | 22,639 | 41,152 | 2.2x slower prefill; search 12.7 s that run |

| default again (03:36 IST, same build, same question) | 34,614 | 42,798 | **3.3x the baseline with nothing changed**: one cold run is not a measurement |

Run-to-run noise is larger than most of the effects above. The same default shape gave prefill
10,394 ms and 34,614 ms 15 minutes apart. Not heat (skin 33.9 C, `dumpsys thermalservice`, 03:38
IST) and not indexing (`Index slice: embedded=0 ... finished=true`, 03:37 IST). The phone was deep
in swap: SwapFree 2.5 of 5.7 GB, MemAvailable 2.5 GB (`/proc/meminfo`, 03:39 IST). Cold runs pay for
paging the model and the zram swap in. From here on: `scratchpad/bench2.sh` = one cold start, wait
for indexing idle, then the same question 3 times in one process; compare warm runs only.

Threads: the policy's 4 (performance cores only, `RuntimePolicyEngine.threadsFor`) is the fastest
measured; the batch_threads=8 result (2.6x slower) is far outside the noise, the others are not. Open question: search took 11.7 s and 12.7 s in two of five runs against
1.1-1.4 s in the others, each time right after a cold start. Suspected cause: the background
embedding worker competing for the CPU after launch. Not measured yet.

Questions answered without the LLM (no prefill at all): "what is my name" 64 ms, "mera naam kya
hai" 141 ms, "how many pdfs do i have" 59 ms.

## Done

| Item | Commit | Evidence |
|---|---|---|
| Prompt diet: relevance cutoff, passage trimming, rules before sources | 71b010c | 28.5 s -> 17.6 s on the phone |
| Name / parents / DOB / file count / list / latest answered from SQL, no LLM | d01884c, 21cae61 | 59-141 ms on the phone (name, count); parents, DOB, list not yet asked on the phone |
| Background embedding worker: sliced, resumable, batched commits | c11970b | unit tests; speed not measured on the phone |
| Policy prefers ubatch 256/128 at ctx >= 2048 before a wider window | 8993dd4 | `RuntimePolicyEngineTest` sweep fails on the old code (picked 3072/32), passes on the new |
| Debug runtime overrides file (threads, batch_threads, micro_batch) | 5b91fdb | used for the sweep above |
| Query embedded once per question (the second search reuses the vector, `QueryVectorCache`); embedder context 4096 -> 512 | this commit | unit tests (intelligence 238, app 129 green); phone before/after not measured yet |

## In progress

| Item | Expected gain | Status |
|---|---|---|
| Prompt-prefix KV reuse + prewarm of the static system prefix | token-prefix reuse already existed natively (0fe7f13); new: `nativePrewarm` fills the cache with the static system head at app start, `timing:` line ends `prefixReused=<n> of <total>`. Static head estimated ~250 of ~490 tokens, not measured | merged 2026-11-11 (887815a); phone 10:54 IST: `prefixReused=223 of 433`, prefill 181 ms (was 2.9-4.1 s), after the double-count fix (4f1dfdd). Limits: idle unload after 60 s drops the cache; SOURCES/memory sit inside the system block, so turn 2+ reuses only the head |
| Adaptive passage count + optional cross-encoder reranker | fewer passages -> shorter prompt; reranker only when a `*rerank*.gguf` is sideloaded; log `rerank: candidates=X kept=Y ms=Z` | merged 2026-11-11 (9514eb3), unit tests 259/128/144 green; phone 17:15 IST: jina-tiny FP16 5.2 s (over budget, wasted), bge-m3 Q4_0 1.2-2.0 s (inside budget); answer quality not measured (section below) |
| Gemma 3 1B QAT **Q4_0** instead of Q4_K_M | llama.cpp repacks Q4_0 for ARM dotprod/i8mm kernels | on the phone since 04:04 IST; warm runs 8.1-8.9 s total vs 17.6 s (see below). Same-session A/B 11:15-11:26 IST: warm 1.9 s vs 3.4-4.2 s for Q4_K_M; Q4_0 is the default |
| Answer keeps running with the screen off (`shortService` foreground service + wake lock) | answer finishes while the reader is away | built 2026-11-11, 127 unit tests green; OnePlus: works only with the user's "Allow background activity" switch and enough free memory (section below); in-app hint not built |
| Next model candidates (Gemma 4 E2B / Qwen3 / Llama 3.2 1B) | research | Qwen3 1.7B tested and rejected (40-50 s, 209-337 tokens); Gemma 4 E2B not tested (2.8 GB does not fit the residency budget) |

## Why the "Q4_K_M" file is slow (research agent, 2026-11-11)

- Gemma 3 1B has hidden size 1152, not divisible by 256, so llama-quantize falls back to legacy
  quants. Tensor mix of `models/gemma-3-1b-it-Q4_K_M.gguf` (parsed from the header): Q8_0 309.9 MiB
  (14 tensors), **Q5_0 299.1 MiB (117 tensors)**, Q6_K 81 MiB, Q4_K 72.0 MiB (39 tensors).
- Vendored llama.cpp (commit `9cc33944f9b7a44243618d5522adae357d7fdc90`, `git describe` b10770;
  the earlier "b10762" here was wrong, that tag is a different commit; `third_party/llama.cpp`) repacks Q4_0 for ARM i8mm/dotprod
  (`ggml/src/ggml-cpu/repack.cpp:4573`) but has no repack branch for Q5_0 (same function from :4528).
  The emulator log showed `CPU_REPACK 71.98 MiB`, equal to the Q4_K bytes only.
- So two thirds of the weights run on the slow path. A real Q4_0 file (QAT, 720,425,600 bytes) should
  repack most of the model.
- **Phone, 04:04 IST, Q4_0 QAT, build with the policy fix (8993dd4):** logcat
  `CPU_REPACK model buffer size = 680.31 MiB` (Q4_K_M: 71.98 MiB). Same grounded question, first
  run after a cold start: prefill **6,301 ms**, decode 3,450 ms / 39 tokens, total **13,148 ms**
  (Q4_K_M best run: prefill 10,394 ms, total 17,600 ms). Policy picked ctx 3072, ubatch 128
  (MemAvailable 1.7 GB at that moment). Runs 2-3 were lost: a stale `adb install` session on the
  phone reinstalled the app mid-run (04:05:33). One run only; warm repeats pending.
- Outside reference, not this phone: Poco F5 (SD 7+ Gen 2), Llama 1B Q4_0, pp512 169.1 t/s repacked
  (github.com/ggml-org/llama.cpp/pull/9921). Our 10.4 s for ~500 tokens is about 48 t/s.

## Q4_0 warm runs and on-phone question checks (2026-11-11, 04:20-04:50 IST)

Build 0014d422 (installed 04:25:05 IST), generator `gemma-3-1b-it-qat-Q4_0.gguf`, same grounded
question, `scratchpad/bench2.sh`, 3 runs in one process:

| Run | total ms | prefill ms | load ms | decode | prefixReused | wasLoaded |
|---|---|---|---|---|---|---|
| 1 | 8,367 | 3,093 | 1,243 | 1,858 ms / 21 tokens | 0 of 433 | false |
| 2 | 8,949 | 4,086 | not recorded | not recorded | 0 | false |
| 3 | 8,064 | 2,897 | not recorded | not recorded | 0 | false |

Against Q4_K_M (17,600 / 10,394): total about 2x faster, prefill about 3x. The adaptive passage step
sent 1 of 6 passages. `wasLoaded=false` and `prefixReused=0` on every run: the answer model was
reloaded for each question, so the prewarmed prefix was always lost (root cause below).

Questions over the debug broadcast (`scratchpad/qcheck.sh`, answers never printed):

| Question | ms | LLM runs | Result |
|---|---|---|---|
| file list | 82 | 0 | ✅ |
| latest file | 20 | 0 | ✅ |
| file count | 26 | 0 | ✅ |
| date of birth | 2,302 / 2,533 | 0 | ✅ |
| mother's name | ~11,000 | 1 | correct fallback: the label "mother's name" occurs 0 times in the index |
| father's name ("papa ka naam kya hai") | 2,639 (10:43 IST, build 0394095d) | 0 | ✅ copied from the document; before that build the LLM answered |

### Root cause 1: the answer model was counted twice in the memory budget

Logged 04:45 IST (`residency:` line, `LocalModelManager`): `budgetMiB=1123 generatorMiB=1196
embedderMiB=272 liveAvailMiB=2317..3165 thresholdMiB=432`, phone MemTotal 7,412,480 kB.

- `M0Application` runs `recompute` once before any model loads, then loads the answer model, reads
  its real geometry and runs `recompute` again. The second read of `MemoryInfo.availMem` already
  excluded the loaded model (~1.99 GB free minus the 864 MiB reserve = 1,123 MiB budget).
- `ModelResidency.bothFit` then added the same model's cost again. 1,196 + 272 > 1,123, so the
  two models were never kept together, although 2.3-3.2 GB were free.
- Same pattern in two more places: the shape selection in that second `recompute`, and
  `AdaptiveRuntime.upgrade` (the governor's way back to a bigger shape), both judged against a
  sample that excluded M0's own loaded models.

Fix (uncommitted at the time of writing, next build): `AdaptiveRuntime.residentModelBytes` (wired
to `LocalModelManager.residentModelBytes()`, generator and embedder `residentBytes()`) adds M0's own
loaded models back to `availRamBytes` wherever the budget is computed: `recompute`, `upgrade`, and a
new `liveUsableBytes()` that the residency decision now reads at each load instead of the launch
value. Pressure detection (`Pressure.of`) still reads the phone as it is. DECISIONS 4.6 is unchanged:
the models are kept together only when both fit. The reranker loads and frees per question, so it
holds nothing between questions.

### Root cause 2: llama.cpp logs flooded logcat and the vendor dropped M0's own lines

Logged 04:45-04:48 IST: `LOGS OVER PROC QUOTA(300), rows(801..1074) ... app.m0.personal ... DROPPED`.
`m0_llama_jni.cpp` mapped `level <= GGML_LOG_LEVEL_WARN` to WARN, so DEBUG, INFO and WARN all went
out as warnings and ERROR as info, with nothing filtered. A model load prints one DEBUG line per
tensor (`create_tensor: loading tensor ...`, about 650 for both models). With a reload per question
the quota dropped the `DebugAsk answered` line too, so `qcheck.sh` reported "NO ANSWER". Fix: map
each level as llama.cpp's own Android example does (`examples/llama.android/.../logging.h`), drop
DEBUG, give CONT the previous line's level.

### Phone verification of both fixes (2026-11-11, 10:42-10:55 IST)

Build md5 `0394095d1cb7bd2aed4cdb6eb02351a9` (commit 4f1dfdd), installed 04:56:27 IST, checked by
`pm path` + `md5sum`.

- Residency: `residency: fits=true budgetMiB=2182..2541 generatorMiB=1388 embedderMiB=272
  liveAvailMiB=1781..2064 thresholdMiB=432`. Before the fix: `fits=false budgetMiB=1123`.
- Father's name ("papa ka naam kya hai"): answered in 2,639 ms, 0 LLM runs, no
  `personal field not copied:` line. The value is copied from the document now.
- Grounded question, model resident: `wasLoaded=true load=2ms prefill=181ms decode=1846ms tokens=21
  prefixReused=223 of 433` on the first turn, `M0 prefill: prompt=433 reused=432 decoded=1` when the
  same question is asked again. Before: `wasLoaded=false`, prefill 2,897-4,086 ms, `prefixReused=0`.
- No `DROPPED` line for app.m0.personal after the log-level fix.
- Two of three bench runs are invalid: the phone went to `mWakefulness=Dozing` with the lock screen
  up, and OnePlus moved M0 to `cpuset:/restricted`, `cpu:/background` (0% CPU, `top -H`). One answer
  logged `prefill=303438ms decode=302276ms tokens=24`; the next broadcast thawed it. Not an M0
  deadlock. `scratchpad/bench2.sh` now aborts unless `mWakefulness=Awake` and
  `isKeyguardShowing=false` before every run (tested: it refused a locked phone).
- Product gap found on the way: an answer started in M0 stalls when the reader leaves the app and the
  phone locks, because generation runs as plain background work. The indexer already uses a
  foreground service (`EmbeddingIndexWorker.kt:80`); generation does not. Not fixed yet.

### Same-session model A/B, phone awake and unlocked (2026-11-11, 11:15-11:26 IST)

Same build (0394095d), same grounded question, `scratchpad/bench2.sh`, 3 runs per model in one
process, awake check passed before every run. Each model was sideloaded, adopted ("Default answer
model replaced by ...") and checked by `md5sum` on both sides. Runs 2-3 repeat the exact question,
so the prompt is almost fully cached and the warm total is mostly decode.

| Model | Run 1 total / prefill ms | Runs 2-3 total ms | Decode, runs 2-3 | ms per token | Tokens |
|---|---|---|---|---|---|
| Gemma 3 1B QAT **Q4_0** | 5,458 / 2,103 | 1,949, 1,882 | 1,716, 1,668 ms | 79-82 | 21 |
| Gemma 3 1B Q4_K_M | 26,315 / 10,567 | 4,176, 3,433 | 3,932, 3,225 ms | 85-103 | 38 |
| Qwen3 1.7B Q4_0 | 50,730 / 13,084 | 40,356, 48,282 | 39,344, 47,206 ms | 117-181 | 209-337 |

- Run 1 of Q4_K_M and Qwen3 started about 10 s after the app was relaunched, and search took
  12.2-12.6 s in both (Q4_0 run 1: 1.1 s), so those run-1 numbers include startup contention. The
  prefill gap (2,103 vs 10,567 ms for the same 210 uncached tokens) matches the repack finding above,
  but only the warm runs are a fair comparison.
- **Q4_0 stays the default**: warm answers about 2x faster than Q4_K_M, and a shorter answer.
- **Qwen3 1.7B rejected as shipped**: 6-16x more tokens per answer than Gemma, which points at its
  thinking mode (a `<think>` block before the answer). Not verified: answer text is never read. Even
  per token it decodes 1.4-2.2x slower (1.7B parameters). Prewarm read took 13,426 ms. A retry would
  need thinking switched off in the chat template; not worth it before Gemma 4 E2B is tried.
- **Gemma 4 E2B not tested**: the Q4_0 file is 2,841.5 MB. The measured residency budget is
  2,182-2,541 MiB, so it could not stay resident next to the 272 MiB embedder (DECISIONS 4.6), and
  every question would reload a 2.8 GB model. Needs a phone with more RAM or a smaller quant.
- Reranker: not measured at 11:26 IST (no model on the phone yet); measured later the same day,
  see "Reranker on the phone" below.
- Background indexing speed (c11970b): not measured on the phone; it needs a new file import.

### Answers with the screen off: foreground service and the OnePlus freezer (2026-11-11, 12:50-16:15 IST)

Problem: an answer started in M0 stopped when the reader pressed HOME and the screen went off, and
finished only when M0 was opened again (one bench run timed out at 300 s).

Change: `app/src/main/java/app/m0/answering/` (`AnswerKeepAlive`, `AnswerForegroundService`). The
service starts when the reader sends a question (`LocalChatRepository.sendMessage`, while M0 is
still on screen; Android 12+ refuses a later start from the background), holds a partial wake lock
capped at 3 minutes, and stops itself when the last answer ends. Type `shortService` (no extra
permission, about 3 minutes).

Phone runs, same build family, `scratchpad/fgs-test.sh` (question sent with M0 on screen, then HOME
and screen off) and a locked-phone variant:

| Run (IST) | Setup | Result | Freezer log |
|---|---|---|---|
| 13:49 | `shortService` | no answer in 300 s; M0's last line 13:49:22 | `non perceptible fgs app ... fg-service-short-act`, `freeze uid: 10320 app.m0.personal ... scene: LcdOff` at 13:49:27, 12 s after HOME |
| 14:35 | `dataSync` (experiment build) | 180,638 ms, `decode=171370ms tokens=99`; finished only after the screen came on | frozen 14:36:20, `F stay=152` |
| 15:20 | `shortService` + `dumpsys deviceidle whitelist +app.m0.personal` | no answer in 300 s | frozen 15:20:24 |
| 16:14 | phone locked, screen off, Kshitiz set **Allow background activity** for M0 | **21,280 ms**, `decode=5402ms tokens=82` | no freeze line |
| 16:38 | final build (md5 `9f44df13...`), same setting, cold start by the question, grounded question | 304,473 ms, `prefill=14606ms decode=245046ms tokens=21` | no freeze line, but `OsenseKillAction ... reclaimed: anonRss=231-398mb` four times in 8 s while M0 loaded and answered; after the answer M0 was killed (`has died: cch+15 CEM`, 16:45:37, after a 1,000 MB reclaim) |

Root cause: OnePlus Hans freezes an app about 12 s after it leaves the screen with the screen off,
whatever foreground service it runs, and ignores an allowlist entry added through adb. Only the
user's own "Allow background activity" switch exempts it (the phone then shows
`deviceidle whitelist: user,app.m0.personal,10320` and `RUN_ANY_IN_BACKGROUND: allow`).

Second limit, seen at 16:38: even when Hans leaves M0 running, OnePlus's memory guard (Osense)
reclaims an app it calls a "non perceptible fgs app" (`fg-service-short-act`, `fg-service-act`)
when free memory is low (about 1.5 GB available here), and the model's pages are then read back
during decoding: 11.7 s per token against 66 ms in the 16:14 run. One cold run, not repeated.
So on this phone a screen-off answer is reliable only when memory is not tight; with the screen on
and M0 open none of this applies.

Kept: the `shortService` service, because stock Android's cached-app freezer leaves an app with a
foreground service alone (documented behaviour, not measured on a non-OnePlus phone here).
In-app hint (built 2026-11-11, Kshitiz: "hint banao"): `app/src/main/java/app/m0/answering/BackgroundAnswerHint.kt`.
When the reader leaves M0 while an answer runs, on a OnePlus/Oppo/Realme/Vivo/Xiaomi/Huawei/Honor
phone that has not exempted M0, the chat shows one notice with "Open settings" (M0's app page) and
"Not now" (never again). It hides by itself once Android reports M0 exempt. Unit tests only; not
seen on the phone, because this phone already has the switch on, so the notice correctly stays hidden.

Test-script mistake found on the way: `logcat -s DebugAsk:I DebugAsk:W` keeps only the last level
given, so the `answered` (info) line was hidden in the first runs. The script now uses `DebugAsk:V`.

### Reranker on the phone (2026-11-11, 16:57-17:15 IST)

Final build (md5 `9f44df13...`), phone awake and unlocked with M0 on screen (bench now also aborts
when M0 is not the top activity), `scratchpad/bench2.sh`, question "what does my report say about
the test results", 6 candidates each time (`n=6`), 1 passage sent to the model in every run.

| Config | rerank ms per question | Answer total, runs 1 / 2 / 3 | Note |
|---|---|---|---|
| none | 0 | 14,245 / 5,031 / 3,499 ms | baseline |
| jina-reranker-v1-tiny-en **FP16** (67.5 MB) | 5,297 / 5,207 / 0 | 21,488 / 7,364 / 1,925 ms | over the 2,000 ms budget every time, so its scores were thrown away; after 2 misses (`MAX_FAILURES`) it switched itself off, hence 0 in run 3 (until the app restarted; since 2026-11-21 it rests 10 min instead, `FailureGate`). Pure cost |
| bge-reranker-v2-m3 **Q4_0** (422.2 MB) | 1,992 / 1,166 | 9,950 / 3,286 ms | inside the budget, scores applied |

Why the bigger model is faster: Q4_0 weights are repacked for the ARM dot-product kernels (the
same reason Gemma Q4_0 beat Q4_K_M), FP16 is not. Not measured: whether bge changes which passage
is sent, and whether answers get better; the log carries counts only. bge is multilingual, jina is
English-only. bge stays on the phone for now (`files/local_models/bge-reranker-v2-m3-Q4_0.gguf`;
jina was replaced by it automatically). A jina-tiny file only makes sense as a Q4_0/Q8_0 quant.

### "Every question is slow": real-use pattern on the phone (2026-11-22, 16:08-16:35 IST)

Kshitiz: "kuch bhi pucho toh bahut time". His own last answers (latency_ms M0 stores, read with the
debug `app.m0.debug.LATENCY` receiver, numbers only): 12.5 s, 18.8 s, 41.3 s ("found" cards,
2026-11-18), 32-34 s (grounded, 2026-11-11). `scratchpad/realpattern.sh` replays the way a person
uses it: open M0, ask; ask again; leave it 75 s; ask again (personal debug builds, phone awake).

| Build (IST) | First question | After 75 s idle | Follow-up |
|---|---|---|---|
| 2026-11-21 code (16:08) | 17.7 s: search 1.5 + rerank 3.5 + prefill 10.2 + decode 2.2 | 9.1 s: search 1.0 + rerank 1.6 + **reload 2.6** + prefill 1.6 + decode 2.0 | 0.02-0.04 s (SQL) |
| 5-min idle window + rerank skip (16:16) | 18.2 s (prefill 13.3 s) | **4.1 s** (prefill 1.4 s, no reload, rerank skipped) | 0.01-0.02 s |
| + prefix restored inside prewarm + stepped dots, second launch after install (16:29) | **8.4 s**: search 1.2 + prefill 4.7 + decode 2.3 | (5 s idle) 2.4 s | 0.01-0.04 s |

Causes found and fixed:
- The 60 s / 30 s idle timers freed both models between questions (2.6 s reload + embedder reload).
  Now 5 min while M0 is on screen, freed 60 s after it leaves the screen or at once under pressure.
- The reranker ran on every question although only one passage reached the model; skipped when
  retrieval has a clear leader (`rerank: skipped, clear leader` in the log).
- The prompt prefix was read again at every start (2.3-4.9 s) because the model loaded before the
  prefix was known; it is now restored from disk inside prewarm (8-25 ms).
- The thinking dots recomposed and redrew ~120 times a second during every answer: main thread
  47-62 % and RenderThread 16-25 % CPU on the four big cores the model's threads use (cpu4-7, up
  to 2.4-2.63 GHz), and those threads wait for each other. Now 5 steps a second, drawn in the layer.
- The phone ran the debug build, which Android never compiles ahead of time; the first launch after
  an install showed a 12.9 s search (Kotlin vector scan running cold). The personal release build
  (signed with the same debug key, installs over it, data kept) is installed and compiled with
  `cmd package compile -m speed -f app.m0.personal` (16:35 IST, md5 `64df7a69...`).

**Correction, the reranker (2026-11-22).** bge-reranker-v2-m3 Q4_0 never scored anything. The
11-11 table timed it (1.2-2.0 s) but did not check the result: the JNI never set RANK pooling, so
llama.cpp fell back to NONE and the native check refused the model ("not a single-score reranker",
seen on the phone 16:49 IST). With RANK pooling set for reranker loads it loads, but scoring 3
passages took 11.5 s (`scored=false`, over the 2 s budget) on the phone, so the file was removed from
the phone. The log line now says `scored=true|false`, and a file the runtime cannot use gets a
`.incompatible` marker and is skipped. Candidates for a phone-sized reranker are in
`docs/01-research/SIMILAR_APPS_AND_IDEAS_2026-11.md` (Q4).

**"No answer" (Kshitiz, 16:49 IST).** His two questions got 9 and 14-token answers ("not in your
files"). At most 750 characters of passage text reached the model (`PASSAGE_TEXT_BUDGET`), about
one 400-character chunk. Now the best three passages always go (`AdaptivePassages.MIN_KEPT`) and
the budget is 1,000 characters (prompt 578 tokens against 433). The quality effect is not measured:
his exact question has not been replayed. Timing on the phone after 17:00 IST is not usable: CPUs
at 57-62 °C idle after an hour of benches, 1.7 GB free.

**Memory is the limit on this phone (2026-11-22, 17:22-17:30 IST, cool phone, 1.7-2.5 GB free).**
`dumpsys meminfo` with both models loaded: native heap 1.81 GB, of which 617 MB swapped
(`TOTAL SWAP PSS 702588` kB); generator repack 680 MB, generator compute buffer 258 MB (256-token
micro-batch), embedder 258 + 12 MB, KV 104 MB. The vendor memory guard aims to keep 1,800 MB
available (`purposeAvailMB=1800`, `KSWAPD_HIGHLOAD` 12 times in 42 s), so with ~2.5 GB free M0 has
~0.7 GB before the phone starts compressing it; M0's budget counts only Android's 432 MB threshold.
One follow-up took 20.6 s (search 11.5 s, prefill 29 tokens/s) in such a moment.

Micro-batch A/B, alternating, same question pair (first question 10 s after opening / a different
question 20 s later): 256 → 18.5 / 4.3 s and 7.7 / 7.7 s; 128 → 26.7 / 4.5 s and 25.4 / 4.5 s.
128 halves the compute buffer (129 MB) but makes the first question 25-27 s: 256 stays.
Next lever, not built: a budget that sees the vendor reserve (or our own swapped-out bytes) and
frees the embedder between questions when memory is tight.

Still open: the first question right after opening runs while Android frees ~1.7 GB for the two
models (`SCENE_RES_MEM_PSI_KSWAPD_HIGHLOAD`, `OplusCpuHighLoad ... CL=80` in the vendor log), so its
prefill is ~3x slower than a warm one. Release-build timings: not measured yet (no debug receiver in
release; Kshitiz to ask in the app, timings read from the `timing:` log lines).

## Next model candidates (research agent, sizes from Hugging Face listings, 2026-11-11)

| Rank | Model | File size | Licence | Note |
|---|---|---|---|---|
| 1 | Gemma 3 1B QAT Q4_0 | 720.4 MB | Gemma Terms | ✅ default since 2026-11-11, warm answer 1.9 s |
| 2 | Gemma 4 E2B Q4_0 (`ggml-org/gemma-4-E2B-it-GGUF`) | 2,841.5 MB | Apache 2.0 | ⛔ not tested: larger than the 2,182-2,541 MiB residency budget |
| 3 | Qwen3 1.7B Q4_0 (`unsloth/Qwen3-1.7B-GGUF`) | 1,056.8 MB | Apache 2.0 | 🔴 rejected: 40-50 s per answer, 209-337 tokens (thinking mode suspected) |

Llama 3.2 1B (773 MB, MMLU-Hindi 33.5 on its card) is the fallback if Hindi answers are weak.

## Rules learned

- Prefill speed follows the micro-batch. Never trade 256 for a bigger window.
- More threads than performance cores is slower, not faster (batch_threads=8: 2.6x).
- Measure with the phone awake: a dozing, locked phone made one run time out at 300 s
  (`svc power stayon usb` during benches; revert with `svc power stayon false`).
- Happened twice, so `stayon` is not enough: the bench script checks `mWakefulness=Awake` and
  `isKeyguardShowing=false` before every run and aborts otherwise.
