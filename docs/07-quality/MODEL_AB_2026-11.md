# Answer-model A/B on the phone (2026-11-22/23)

Question: is a different small model better than Gemma 3 1B at answering from the user's files?

## Method

- Phone: OnePlus Nord CE4 (serial 4cd2aaac), evaluation copy `app.m0.personal.eval` built from
  commit 4da9682's code minus the OCR, .md/.csv and live-data fixes (those need a re-import).
- Corpus: the 40 made-up files in `eval/synthetic/corpus`, imported once; every model answered
  from the same index. Questions: `eval/synthetic/questions.json` (45: 27 English, 15 Hinglish,
  3 Hindi in Devanagari).
- Runner: `eval/synthetic/ab_models.sh` swaps each GGUF in as the answer model and runs
  `run_on_phone.py`. Scoring: expected substring; a question whose answer is not in the corpus
  passes on any plain "not there".
- Same prompt, passage budget (1,000 characters) and token limits for every model. Thinking is
  off for Qwen (template switch). Reports: `eval/report/synthetic_*_<model>.md` (git-ignored).

## Results

| Model | GGUF (bytes) | Correct /45 | English /27 | Hinglish /15 | Hindi /3 | Median s per question |
|---|---|---|---|---|---|---|
| Gemma 3 1B IT QAT Q4_0 (current) | 720,425,600 | **26** | 16 | 8 | 2 | 4.4 |
| LFM2.5 1.2B Instruct QAD Q4_0 | 695,755,488 | 24 | 16 | 6 | 2 | 6.4 |
| LFM2 1.2B RAG Q4_0 | 695,750,368 | 21 | 15 | 5 | 1 | 6.6 |
| Llama 3.2 1B Instruct Q4_0 | 773,025,920 | 20 | 12 | 6 | 2 | 4.3 |
| Qwen3 1.7B Q4_0 | 1,056,782,912 | 11 of the first 17 (Gemma 13 of 17) | | | | 8-13 per grounded answer |
| Qwen3.5 2B Q4_0 | 1,214,873,856 | not run (USB disconnected 00:53 IST) | | | | |

Gemma before the fixes in commit 4da9682 (same corpus, rescored with the same scorer): 24/45
(English 15, Hinglish 8, Hindi 1).

## What the model decides and what it does not

Of the 45 questions, across the four models that finished:

- 15 pass with every model.
- **16 fail with every model**, so no model change can fix them. They are pipeline problems:
  - OCR label/value order: q02 Aadhaar, q07 roll number, q08 passport, q39 class 12 total.
  - Files never read (.md/.csv): q20 expenses, q38 gym membership, q45 Hindi letter.
  - Wrong refusal: q06 "PNR of my flight" taken as live travel data.
  - Question saved as a fact: q33 "mera naam kya hai". The first run (before the fix) saved
    "kya" as the user's name in this database, and every later run answered "Your name is kya."
    The fix stops new saves; a fresh evaluation database is needed to see q33 pass. A phone
    that ran an older build may hold the same wrong name; it can be edited in Memory.
  - Several files of one kind and the question names a month or account. The wrong one wins:
    q29 August electricity bill (answered July), q31 September net pay (answered August),
    q26 life insurance (answered the health policy number), q42 PPF balance (gave an account
    number).
    Correction 2026-11-25: q26 and q42 are questions with no answer in the corpus (there is no
    life insurance policy and no PPF account); the app answered them from a similar document.
  - Spreadsheet rows: q18 loan outstanding after EMI 24, q19 September closing balance.
  - q30 rent (₹30,000 against the expected 28,000), investigated 2026-11-24: the chunk with
    "Monthly Rent: Rs. 28,000.00" was never retrieved, because keyword search could not match
    "kiraya" with "rent" (the other models said the passages did not answer it), and Gemma then
    wrote a number that is in no passage. Fixed in `3c24c41`: Hinglish/Hindi words are also
    searched as English document words, and an amount not in the passages is masked. Laptop
    replay of the keyword step: the amount chunk moved from outside the top 6 to rank 2.
- 14 depend on the model. Gemma gets 11 of them, LFM2.5 9, Llama 3.2 6, LFM2-RAG 6.

## Conclusion

No model that fits the phone beat Gemma 3 1B on this set, and the model only moves 14 of 45
questions. The next gains come from the pipeline:

1. Fresh evaluation database, re-imported with the OCR row order, .md/.csv reading and the
   live-data change (commit 4da9682). 9 of the 16 all-model failures are aimed at by that
   commit (q02, q06, q07, q08, q20, q33, q38, q39, q45); not yet measured.
2. Pick between same-kind files by the month or account the question names (q26, q29, q31, q42).
   Built in commit f1401f1 (QuestionQualifiers, router amount rule); unit tests pass, phone run
   not yet done.
3. Read spreadsheet rows as rows (q18, q19).

Then finish Qwen3 and Qwen3.5 on the full set. LFM3-1.7B, the strongest candidate on paper
(see `docs/01-research/SMALL_MODELS_2026-11.md`), needs a llama.cpp newer than b10770.

## 2026-11-23: final run not done

The fresh run with every fix (`eval/synthetic/fresh_eval.sh`) started at 13:05 IST and stopped:
the phone dropped off USB during the model push, so the evaluation copy was cleared and imported
0 files. The laptop crashed 6 times that day (bugcheck 0x9F; IOMMU faults from the MediaTek MT7922
Wi-Fi card). The evaluation copy on the phone is now empty; rerun the script when the phone is
connected. The owner's app was not touched.

Correction (2026-11-24): the copy was **not** emptied. OnePlus refuses `pm clear` from the shell
(`SecurityException ... CLEAR_APP_USER_DATA`), the script did not check it, and `m0.db` still
dated from the 2026-11-22 import (with the stale "kya" name). The script also took "any two .gguf
files" as the models being ready, while an old Qwen3 file was still there. Both fixed in
`fresh_eval.sh`: the data is deleted through `run-as` and checked empty, and the wait is for the
two expected files at their full size.

## 2026-11-25 00:02 IST: fresh run with every fix

Evaluation build with `4da9682`, `f1401f1`, `3c24c41`, `36465ba` (eval APK md5 `3e017b44`),
data emptied through `run-as` and checked, the 40 files imported into a new database (40
documents, 105 chunks, 105 vectors, 137 identifiers, 0 memories), Gemma 3 1B. Report:
`eval/report/synthetic_2026-11-25_0002_gemma_fresh.md` (git-ignored).

| | Correct /45 | English /27 | Hinglish /15 | Hindi /3 | Median s |
|---|---|---|---|---|---|
| Gemma, 2026-11-22 (old index, before the fixes) | 26 | 16 | 8 | 2 | 4.4 |
| **Gemma, 2026-11-25 (fresh index, all fixes)** | **30** | 19 | 9 | 2 | 4.4 |

- New passes (9): q02 Aadhaar, q06 PNR, q07 roll number, q08 passport, q19 September closing
  balance, q26 life insurance policy number, q31 September net pay, q33 "mera naam kya hai", q39
  class 12 total. All nine were among the 16 all-model failures (corrected 2026-11-25; an
  earlier version of this line said seven).
- New fails (5): q16 and q41 are right answers the scorer misses ("5" for "5 days"; "the document
  doesn't provide the voter ID number" is a refusal). q17 NAV, q22 which slip is higher and q34
  car insurance expiry are wrong answers from the model (the 2026-11-22 run got them right).
  Read by hand, 31/45 are correct: q26 passes on wording only (there is no life insurance
  policy in the corpus; the answer says so, then quotes the health policy number).
- Still failing: q18 loan after EMI 24, q20 September total (answered the electricity column),
  q21 highest electricity bill, q29 August bill (a wrong line of the right bill), q42 PPF balance:
  tables and comparisons. q30 rent: on the phone's index the strict search "flat* rent*" now
  returns the chunk with "Monthly Rent: Rs. 28,000.00" first, but the model answered from the
  deposit clause. q27 blood group (not in the files): the model wrote "A+". q38 gym membership
  and q45 the Hindi letter: not answered. q25 driving licence: an unclear refusal.

### The same fresh index with other answer models (`ab_models.sh`, 00:05-00:24 IST)

| Model | Correct /45 | English /27 | Hinglish /15 | Hindi /3 | Median s |
|---|---|---|---|---|---|
| **Qwen3 1.7B Q4_0** (1,056,782,912 B, thinking off) | **36** | 25 | 9 | 2 | 8.6 |
| Gemma 3 1B (fresh run, 00:02) | 30 | 19 | 9 | 2 | 4.4 |
| Gemma 3 1B (second run, 00:24, put back as the default) | 29 | 18 | 9 | 2 | 4.4 |
| Qwen3.5 2B Q4_0: **did not generate** | (26) | | | | (2.3) |

- Qwen3 1.7B is the first model that beats Gemma on this set: +6 questions, almost all English
  (25/27 against 19/27), at about twice the time per answer. Before the fixes it was behind Gemma
  (11 against 13 on the first 17 questions), so the fixes helped it more.
- Qwen3.5 2B produced 0 tokens for every question (runtime log `tokens=0`, `prefill=0ms`), so its
  26/45 is what the app answers with no model at all: exact routes, labelled values and fixed
  replies. It needs a llama.cpp newer than b10770, like LFM3. Read the other way: on the fixed
  pipeline the extraction alone answers 26/45, Gemma adds 3-4, Qwen3 adds 10.
- Two Gemma runs on the same index differ by one question (30, 29): treat a difference of one as noise.
- Choosing the default model is the owner's call: Qwen3 is right more often, Gemma answers in half
  the time and its file is 336 MB smaller. Peak memory of Qwen3 on the phone not measured.

### Qwen3.5 2B after the template fix (`459a884`, 00:45-01:00 IST, stopped by a USB drop)

Qwen3.5's own chat template raises "No user query found in messages." for the system-prompt-only
prefix M0 rendered for every prompt block, so the 00:19 run never reached the model (no
`M0 prompt` line). With the fix the phone logs `M0 prompt: tokens=507` and the model answers. The
phone dropped off USB after q19 (`device '4cd2aaac' not found`, no laptop crash event), so the run
covers q01-q19 only:

| Model (same fresh index) | q01-q19 correct | Median s | Slowest s |
|---|---|---|---|
| Qwen3.5 2B | 18 | 17.0 | 44.5 |
| Qwen3 1.7B | 18 | 10.7 | 25.5 |
| Gemma 3 1B (two runs) | 16, 16 | 4.3, 4.4 | 14.7, 8.6 |

Qwen3.5 is as accurate as Qwen3 on these 19 and slower: prefill 7-12 s per prompt in the log, its
Gated DeltaNet layers on CPU at llama.cpp b10770. Vendor card (read 2026-11-22): MMLU-Pro 55.3
against Qwen3-1.7B's 40.2 in non-thinking mode, so more general knowledge. The everyday set
(`eval/synthetic/general_questions.json`, 12 questions) did not run: the phone was gone. The
evaluation copy was left with Qwen3.5 as its answer model; the next run must put Gemma back.

## Bugs found while running it

- Every prompt began with two BOS tokens for Gemma (and a BOS before each turn for LFM2):
  each block was tokenized with add_special. Fixed in 4da9682; phone log now `bos=1`.
- The runner's own mistakes, fixed in f4cba57 and 0631279: an MSYS path that Windows Python
  could not open, `adb logcat` readers left running after a stop, and stay-awake switched off
  after each model, which locked the phone before the next one.
