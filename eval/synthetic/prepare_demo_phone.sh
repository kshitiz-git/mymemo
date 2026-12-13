#!/usr/bin/env bash
# Put the "MyMemo Demo" copy (app.m0.personal.eval, made-up documents only) into a clean demo state:
# empty database, default models, the 40 corpus files imported and indexed, and the two "add live"
# files waiting in the phone's Download/MyMemo_Live folder for the presenter to import on stage.
# The owner's app (app.m0.personal) is never touched.
#
# Usage: ADB=<adb.exe> ANDROID_SERIAL=<serial> bash eval/synthetic/prepare_demo_phone.sh
set -u
export MSYS_NO_PATHCONV=1 PYTHONIOENCODING=utf-8
ADB="${ADB:-adb}"
SERIAL="${ANDROID_SERIAL:?set ANDROID_SERIAL}"
PKG=app.m0.personal.eval
EXT=/sdcard/Android/data/$PKG/files
a() { "$ADB" -s "$SERIAL" "$@"; }
cd "$(dirname "$0")/../.." || exit 1
TMP="$(cygpath -m "$(mktemp -d)")"

echo "1/5 clear the demo copy's data"
a shell am force-stop "$PKG"
a shell "run-as $PKG sh -c 'rm -rf databases shared_prefs cache code_cache no_backup files'"
left=$(a shell run-as "$PKG" ls -A 2>&1 | tr -d '\r')
[ -z "$left" ] || { echo "data not cleared: $left"; exit 1; }

echo "2/5 give it the default models"
a shell mkdir -p "$EXT/models"
a push models/gemma-3-1b-it-qat-Q4_0.gguf "$EXT/models/" | tail -1 || exit 1
a push models/embeddinggemma-300M-qat-Q4_0.gguf "$EXT/models/" | tail -1 || exit 1
a shell am start -n "$PKG/app.m0.MainActivity" >/dev/null
for _ in $(seq 1 120); do
  n=$(a shell run-as "$PKG" ls files/local_models 2>/dev/null | grep -c '\.gguf')
  [ "$n" -ge 2 ] && break
  sleep 3
done
echo "models: $(a shell run-as "$PKG" ls -l files/local_models 2>/dev/null | grep -c '\.gguf') of 2"

echo "3/5 import the 40 demo documents (not the two live files)"
a shell "rm -rf $EXT/corpus && mkdir -p $EXT/corpus"
for f in eval/synthetic/corpus/*; do a push "$f" "$EXT/corpus/" >/dev/null || exit 1; done
a shell am broadcast -a app.m0.debug.IMPORT -p "$PKG" >/dev/null

echo "4/5 wait until every document is read and indexed"
for _ in $(seq 1 60); do
  for f in m0.db m0.db-wal m0.db-shm; do a exec-out run-as "$PKG" cat "databases/$f" > "$TMP/$f" 2>/dev/null; done
  state=$(python -I - "$TMP/m0.db" <<'EOF'
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
docs = db.execute("select count(*), sum(pass_a_done_at is not null), sum(pass_b_done_at is not null) from documents").fetchone()
fails = db.execute("select count(*) from import_failures").fetchone()[0]
print(f"documents={docs[0]} read={docs[1]} indexed={docs[2]} import_failures={fails}")
EOF
)
  [[ "$state" == "documents=40 read=40 indexed=40"* ]] && break
  sleep 10
done
echo "state: $state"

echo "5/5 put the two live files in Download/MyMemo_Live"
a shell mkdir -p /sdcard/Download/MyMemo_Live
for f in eval/synthetic/new_files/*; do a push "$f" /sdcard/Download/MyMemo_Live/ | tail -1; done
rm -rf "$TMP"
echo "demo copy ready"
