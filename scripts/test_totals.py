"""Sum JUnit XML results under every module's build/test-results (main checkout only)."""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
tests = failures = errors = files = 0
for x in ROOT.rglob("TEST-*.xml"):
    if {"worktrees", "wt", "third_party"} & set(x.parts) or "test-results" not in x.parts:
        continue
    head = x.read_text(encoding="utf-8", errors="replace")[:3000]
    m = re.search(r'tests="(\d+)" skipped="\d+" failures="(\d+)" errors="(\d+)"', head)
    if m:
        files += 1
        tests += int(m.group(1))
        failures += int(m.group(2))
        errors += int(m.group(3))
print(f"result files {files}, tests {tests}, failures {failures}, errors {errors}")
