#!/usr/bin/env bash
# "Add a new image and a new PDF, then ask about them" on the evaluation copy (made-up data only).
# Run after fresh_eval.sh. Measures how long the app takes to read the two new files, then asks
# new_questions.json. Touches only app.m0.personal.eval.
#
# Usage: ADB=<adb.exe> ANDROID_SERIAL=<serial> bash eval/synthetic/new_files_test.sh
set -u
export MSYS_NO_PATHCONV=1 PYTHONIOENCODING=utf-8
ADB="${ADB:-adb}"
SERIAL="${ANDROID_SERIAL:?set ANDROID_SERIAL}"
PKG=app.m0.personal.eval
a() { "$ADB" -s "$SERIAL" "$@"; }
cd "$(dirname "$0")/../.." || exit 1
# Windows Python cannot open an MSYS /tmp path; hand it the Windows form.
TMP="$(cygpath -m "$(mktemp -d)")"

for f in eval/synthetic/new_files/*; do a push "$f" "/sdcard/Android/data/$PKG/files/corpus/" | tail -1; done
start=$(date +%s)
a logcat -c
a shell am broadcast -a app.m0.debug.IMPORT -p "$PKG" >/dev/null
echo "import broadcast at $(date +%H:%M:%S)"

# Poll the evaluation database until both new files have finished Pass A (read) and Pass B (vectors).
done_at=""
for _ in $(seq 1 90); do
  for f in m0.db m0.db-wal m0.db-shm; do a exec-out run-as "$PKG" cat "databases/$f" > "$TMP/$f" 2>/dev/null; done
  state=$(python -I - "$TMP/m0.db" <<'EOF'
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
rows = db.execute("select display_name, pass_a_done_at, pass_b_done_at from documents "
                  "where display_name in ('PUC_Certificate_Nov2026.jpg', 'Broadband_Bill_Nov2026.pdf')").fetchall()
fails = db.execute("select count(*) from import_failures").fetchone()[0]
read = sum(1 for r in rows if r[1]); vec = sum(1 for r in rows if r[2])
print(f"rows={len(rows)} read={read} vectors={vec} import_failures={fails}")
EOF
)
  if [[ "$state" == *"read=2 vectors=2"* ]]; then done_at=$(date +%s); break; fi
  sleep 10
done
echo "state: $state"
if [ -n "$done_at" ]; then echo "both new files read and indexed after $((done_at - start)) s"; else echo "NOT indexed within 15 min"; fi

python -I -u "$(cd eval/synthetic && (pwd -W 2>/dev/null || pwd))/run_on_phone.py" --skip-import \
  --questions new_questions.json --label newfiles
rm -rf "$TMP"
