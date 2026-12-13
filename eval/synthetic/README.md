# Synthetic corpus and golden questions

1. This folder holds a made-up test corpus for M0 (40 files about one invented person, "Rohan Suresh Mehta", and his family) and 45 golden questions about it.
2. Every value is invented: names, ID numbers (PAN `ABCPM1234K`, Aadhaar-like `2345 6789 0124` with a valid check digit, passport `Z1234567`), phone numbers, policy numbers, amounts. Any match with a real person or number is chance.
3. The files cover .txt/.md, text-layer PDFs, PNG/JPG photos of documents, image-only PDFs (OCR needed), .xlsx, .docx, .csv and Hindi (Devanagari) text, with deliberate confusers: three electricity bills, two salary slips, two bank statements, health vs car policy, flight vs train PNR, and the similar names Rohan / Rohit Mehta / Rohan Mehra.
4. Regenerate everything: `python eval/synthetic/make_corpus.py` (Python 3 with Pillow and openpyxl; nothing else). It rewrites `corpus/` and `questions.json` byte for byte (fixed seed and timestamps; image bytes also depend on installed fonts).
5. `questions.json` is built by the same script from the same constants as the documents, and the script refuses to write it if an expected answer is missing from its source document.
6. Each question has `id`, `question`, `lang` (en, hinglish, hi), `kind` (exact, fact, number, list, count, absent, multi), `expected_any` and `source_file` (several files are separated by `;`).
7. `expected_any` is matched case-insensitively as a substring of the answer text; the answer passes if any entry occurs. Entries are lowercase and cover spellings (`1,08,270`, `108,270`, `108270`; `14/03/1999`, `14 march 1999`).
8. Optional keys: `expected_all` (every entry must occur; used by the list question) and `forbidden_any` (a confuser's value that must not appear, for example the other policy number).
9. The five `absent` questions have answers that are in no file; the expected text is the app's wording for "not found".
10. Counts (15 PDFs, 6 images, 40 files) are computed from the generated folder, not typed in.
11. `new_files/` (from `make_new_files.py`) holds two documents added *after* the corpus to test that a newly added image and PDF are answerable: `PUC_Certificate_Nov2026.jpg` (photo, OCR) and `Broadband_Bill_Nov2026.pdf` (text PDF, a newer month than `Broadband_Bill_Oct2026.txt`). Their questions are in `new_questions.json`; `n4` and `n5` ask about "latest" and "most recently added" without naming a month.
