"""Answer-quality run on a real phone, against the made-up corpus in this folder.

Uses the evaluation copy of M0 (package app.m0.personal.eval, build type `eval`), which has its own
empty database, so the owner's app and data are never touched. Steps: push corpus/, import it with
the debug IMPORT broadcast, wait for reading and indexing to settle, ask every question in
questions.json with the debug ASK broadcast, and score the logged answer against expected_any.

Usage:  python -I eval/synthetic/run_on_phone.py [--skip-import [--wait-indexing]] [--only q01,q02]
Needs: adb on PATH or ADB env var, phone unlocked with the eval app installed and its models in
/sdcard/Android/data/app.m0.personal.eval/files/models/.
"""
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

ADB = os.environ.get("ADB", "adb")
SERIAL = os.environ.get("ANDROID_SERIAL", "")
PKG = "app.m0.personal.eval"
HERE = Path(__file__).resolve().parent
CORPUS = HERE / "corpus"
QUESTIONS = HERE / "questions.json"
REPORT_DIR = HERE.parent / "report"


def adb(*args, check=True, timeout=600):
    cmd = [ADB] + (["-s", SERIAL] if SERIAL else []) + list(args)
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    out = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace",
                         timeout=timeout, env=env)
    if check and out.returncode != 0:
        raise RuntimeError(f"{' '.join(cmd[:6])}... failed: {out.stderr.strip()[:300]}")
    return out.stdout


def shell_quote(text):
    return "'" + text.replace("'", "'\\''") + "'"


def logcat(*tags):
    spec = [f"{t}:V" for t in tags] + ["*:S"] if tags else []
    return adb("logcat", "-d", "-v", "time", *spec, check=False)


def wait_for(pattern, tags, timeout_s):
    deadline = time.time() + timeout_s
    regex = re.compile(pattern)
    while time.time() < deadline:
        for line in logcat(*tags).splitlines():
            if regex.search(line):
                return line
        time.sleep(2)
    return None


def import_corpus():
    files = sorted(p for p in CORPUS.iterdir() if p.is_file())
    target = f"/sdcard/Android/data/{PKG}/files/corpus"
    adb("shell", f"mkdir -p {target}")
    for f in files:
        adb("push", str(f), f"{target}/{f.name}", timeout=300)
    adb("logcat", "-c")
    adb("shell", "am", "broadcast", "-a", "app.m0.debug.IMPORT", "-p", PKG)
    line = wait_for(r"EvalImport.*files=", ["EvalImport"], 120)
    print("import:", line.split("EvalImport")[-1].strip() if line else "NO IMPORT LINE in 120 s")
    wait_for_indexing()
    return len(files)


def wait_for_indexing():
    # Reading (pass A) and embedding (pass B) run in WorkManager. Wait until a finished index slice
    # has been logged and nothing new has been logged by the indexer for 45 s, at most 20 minutes.
    deadline = time.time() + 1200
    last_count, quiet_since = -1, time.time()
    while time.time() < deadline:
        # M0Sync = reading files (IngestionWorker), SemanticIndexer = embedding slices.
        lines = [l for l in logcat("SemanticIndexer", "M0Sync", "EmbeddingIndexWorker").splitlines()
                 if l and not l.startswith("-")]
        if len(lines) != last_count:
            last_count, quiet_since = len(lines), time.time()
        finished = [l for l in lines if "finished=true" in l]
        if finished and time.time() - quiet_since > 45:
            print("indexing:", finished[-1].split("): ")[-1].strip())
            return
        time.sleep(5)
    print("indexing: still busy after 20 minutes, asking anyway")


def normalise(text):
    return re.sub(r"(?<=\d),(?=\d)", "", text.lower())


# For a question whose answer is not in the corpus, any plain "not there" is right; the listed
# phrases missed "is not available in the documents" and "I do not have access to that".
REFUSALS = ["not in your files", "couldn't find", "could not find", "not found", "not available",
            "do not have", "don't have", "does not contain", "doesn't contain", "not mentioned",
            "no information", "not_in_files"]


def score(answer, expected_any, kind):
    text = normalise(answer)
    if kind == "absent":
        # A bare "no " also matched "policy no 123", an invented answer.
        phrases = REFUSALS + [e for e in expected_any if e.strip() != "no"]
        return any(normalise(p) in text for p in phrases)
    return any(normalise(e) in text for e in expected_any)


def phone_locked():
    return "mDreamingLockscreen=true" in adb("shell", "dumpsys window", check=False)


def ask(q):
    # A locked phone freezes the app in the background; every question would then wait out its
    # 240 s timeout (2026-11-22: one model sat 10 minutes on its first question).
    if phone_locked():
        raise SystemExit(f"phone locked before {q['id']}: stopping the run")
    adb("logcat", "-c")
    started = time.time()
    adb("shell", f"am broadcast -a app.m0.debug.ASK -p {PKG} --es q {shell_quote(q['question'])} "
                 f"--es id {q['id']}")
    line = wait_for(rf"EvalAnswer.*id={re.escape(q['id'])} ", ["EvalAnswer"], 240)
    seconds = round(time.time() - started, 1)
    if not line:
        return {"kind": "timeout", "text": "", "seconds": seconds}
    m = re.search(r"kind=(\S+) text=(.*)$", line)
    timing = wait_for(r"timing:", ["LocalChatRepository"], 2)
    return {"kind": m.group(1) if m else "?", "text": (m.group(2) if m else line).strip(),
            "seconds": seconds, "timing": (timing or "").split("timing:")[-1].strip()}


def main():
    # The Windows console is cp1252; Hindi questions would crash print() mid-run.
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    args = sys.argv[1:]
    only = set(args[args.index("--only") + 1].split(",")) if "--only" in args else None
    label = args[args.index("--label") + 1] if "--label" in args else ""
    # --questions general_questions.json: everyday questions that no document answers (2026-11-25).
    source = HERE / args[args.index("--questions") + 1] if "--questions" in args else QUESTIONS
    questions = json.loads(source.read_text(encoding="utf-8"))
    if only:
        questions = [q for q in questions if q["id"] in only]
    # Put back whatever stay-awake setting was there before. Switching it off at the end of a run
    # turned the screen off at once (it had been idle past the 5-minute timeout), so the phone
    # locked and the next model in ab_models.sh never started (2026-11-23).
    stay_on_before = adb("shell", "settings get global stay_on_while_plugged_in", check=False).strip() or "0"
    adb("shell", "svc power stayon usb")
    adb("shell", "am", "start", "-n", f"{PKG}/app.m0.MainActivity")
    time.sleep(8)
    if "--skip-import" not in args:
        import_corpus()
    elif "--wait-indexing" in args:
        wait_for_indexing()
    results = []
    for q in questions:
        r = ask(q)
        r["ok"] = score(r["text"], q["expected_any"], q.get("kind", ""))
        results.append((q, r))
        print(f"{q['id']} {'PASS' if r['ok'] else 'FAIL'} {r['seconds']:>6}s {r['kind']:<20} "
              f"{q['question'][:60]!r} -> {r['text'][:90]!r}")
    adb("shell", f"settings put global stay_on_while_plugged_in {stay_on_before}")
    passed = sum(1 for _, r in results if r["ok"])
    REPORT_DIR.mkdir(exist_ok=True)
    stamp = datetime.now().strftime("%Y-%m-%d_%H%M")
    out = REPORT_DIR / f"synthetic_{stamp}{'_' + label if label else ''}.md"
    rows = ["| id | lang | kind | ok | s | answer kind | question | answer |", "|---|---|---|---|---|---|---|---|"]
    for q, r in results:
        rows.append(f"| {q['id']} | {q.get('lang','')} | {q.get('kind','')} | {'✅' if r['ok'] else '🔴'} | "
                    f"{r['seconds']} | {r['kind']} | {q['question']} | {r['text'][:160].replace('|', '/')} |")
    by = {}
    for q, r in results:
        key = q.get("lang", "?")
        by.setdefault(key, [0, 0])
        by[key][0] += r["ok"]
        by[key][1] += 1
    summary = ", ".join(f"{k} {v[0]}/{v[1]}" for k, v in sorted(by.items()))
    seconds = sorted(r["seconds"] for _, r in results)
    median = seconds[len(seconds) // 2] if seconds else 0
    out.write_text(f"# Synthetic corpus run {stamp} {label}\n\n**{passed} of {len(results)} correct** ({summary}), "
                   f"median {median} s per question.\n\n" + "\n".join(rows) + "\n", encoding="utf-8")
    print(f"\n{passed}/{len(results)} correct ({summary}), median {median} s; report {out}")


if __name__ == "__main__":
    main()
