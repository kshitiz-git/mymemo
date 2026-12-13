"""Rename the user-visible app name inside Kotlin/XML string literals (M0 -> MyMemo, 2026-11-27).

Only text inside string literals (Kotlin "..." and \"\"\"...\"\"\", XML text and attribute values) is
changed; comments, identifiers (M0Theme, app.m0.*), log tags (M0Sync) and file names are left alone,
because the standalone-token pattern needs a non-word character on both sides.

Usage: python -I scripts/rename_app_strings.py [--write] <dir> [<dir> ...]
Without --write it only prints what it would change.
"""
import re
import sys
from pathlib import Path

TOKEN = re.compile(r"(?<![A-Za-z0-9_.])M0(?![A-Za-z0-9_])")
KOTLIN_STRING = re.compile(r'"""(?:.|\n)*?"""|"(?:\\.|[^"\\\n])*"')
KOTLIN_COMMENT = re.compile(r"//[^\n]*|/\*(?:.|\n)*?\*/")
SKIP_PARTS = {"build", "worktrees", "third_party", ".gradle"}


def kotlin(text):
    out, pos, changes = [], 0, []
    # Walk comments and strings in source order so a quote inside a comment is not a string.
    pattern = re.compile(KOTLIN_COMMENT.pattern + "|" + KOTLIN_STRING.pattern)
    for m in pattern.finditer(text):
        out.append(text[pos:m.start()])
        chunk = m.group(0)
        if chunk.startswith('"') and TOKEN.search(chunk):
            new = TOKEN.sub("MyMemo", chunk)
            changes.append((text.count("\n", 0, m.start()) + 1, chunk, new))
            chunk = new
        out.append(chunk)
        pos = m.end()
    out.append(text[pos:])
    return "".join(out), changes


def xml(text):
    changes = []

    def repl(m):
        new = TOKEN.sub("MyMemo", m.group(0))
        if new != m.group(0):
            changes.append((text.count("\n", 0, m.start()) + 1, m.group(0), new))
        return new

    # Text between tags and attribute values; never tag or attribute names.
    return re.sub(r'>[^<]*<|"[^"]*"', repl, text), changes


def main():
    write = "--write" in sys.argv
    roots = [Path(a) for a in sys.argv[1:] if a != "--write"]
    total = 0
    for root in roots:
        for path in sorted(root.rglob("*")):
            if path.suffix not in (".kt", ".xml") or SKIP_PARTS & set(path.parts):
                continue
            raw = path.read_bytes().decode("utf-8")
            new, changes = (kotlin if path.suffix == ".kt" else xml)(raw)
            for line, old, rep in changes:
                total += 1
                print(f"{path}:{line}: {old.strip()[:110]}")
            if write and changes:
                path.write_bytes(new.encode("utf-8"))
    print(f"{'changed' if write else 'would change'} {total} literals")


if __name__ == "__main__":
    main()
