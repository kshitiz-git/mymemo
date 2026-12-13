#!/usr/bin/env bash
# Fresh evaluation run: install the eval build, empty its database, give it the default models,
# import the made-up corpus and ask the 45 questions with Gemma 3 1B.
# Touches only the evaluation copy (app.m0.personal.eval); the owner's app is never involved.
#
# Usage: ADB=<adb.exe> bash eval/synthetic/fresh_eval.sh   (phone connected and unlocked)
# Needs: app/build/outputs/apk/personal/eval/app-personal-eval.apk (gradlew assemblePersonalEval)
#        models/gemma-3-1b-it-qat-Q4_0.gguf and models/embeddinggemma-300M-qat-Q4_0.gguf
set -u
export MSYS_NO_PATHCONV=1 PYTHONIOENCODING=utf-8
ADB="${ADB:-adb}"
SERIAL="${ANDROID_SERIAL:-4cd2aaac}"
export ADB ANDROID_SERIAL="$SERIAL"
PKG=app.m0.personal.eval
SIDE=/sdcard/Android/data/$PKG/files/models
a() { "$ADB" -s "$SERIAL" "$@"; }
cd "$(dirname "$0")/../.." || exit 1

a get-state >/dev/null 2>&1 || { echo "phone not connected"; exit 1; }
echo "step 1/5 install $(date +%H:%M)"
# OnePlus asks on screen before every adb install. SKIP_INSTALL=1 when the same APK is already on
# the phone (compare md5 of `pm path` with the local APK first).
if [ "${SKIP_INSTALL:-0}" != 1 ]; then
  a install -r app/build/outputs/apk/personal/eval/app-personal-eval.apk | tail -1 || exit 1
fi
echo "step 2/5 clear the evaluation copy's data (made-up corpus only)"
# OnePlus refuses `pm clear` from the shell (SecurityException: no CLEAR_APP_USER_DATA), and on
# 2026-11-23 and -24 that failure went unnoticed, so the "fresh" run reused the 2026-11-22 database.
# run-as works on this debuggable build: stop the app, delete everything it stored, then check.
a shell am force-stop "$PKG"
# One string: adb joins its arguments with spaces, so quotes around a separate `sh -c` argument are lost.
a shell "run-as $PKG sh -c 'rm -rf databases shared_prefs cache code_cache no_backup files'"
left=$(a shell run-as "$PKG" ls -A 2>&1 | tr -d '\r')
[ -z "$left" ] || { echo "data not cleared: $left"; exit 1; }
echo "step 3/5 push the default models"
a shell mkdir -p "$SIDE"
a push models/gemma-3-1b-it-qat-Q4_0.gguf "$SIDE/" | tail -1 || exit 1
a push models/embeddinggemma-300M-qat-Q4_0.gguf "$SIDE/" | tail -1 || exit 1
a shell am start -n "$PKG/app.m0.MainActivity" >/dev/null
echo "step 4/5 wait for the app to take the models"
# Wait for these two files at their full size. Counting "any two .gguf" passed at once on
# 2026-11-24, while an old Qwen3 file was still there and Gemma was half copied.
want="gemma-3-1b-it-qat-Q4_0.gguf:$(wc -c < models/gemma-3-1b-it-qat-Q4_0.gguf | tr -d ' ')
embeddinggemma-300M-qat-Q4_0.gguf:$(wc -c < models/embeddinggemma-300M-qat-Q4_0.gguf | tr -d ' ')"
ok=no
for _ in $(seq 1 120); do
  have=$(a shell run-as "$PKG" ls -l files/local_models 2>/dev/null | tr -d '\r' | awk '/\.gguf$/ {print $NF ":" $5}' | sort)
  [ "$have" = "$(printf '%s\n' "$want" | sort)" ] && { ok=yes; break; }
  sleep 3
done
[ "$ok" = yes ] || { echo "models not taken in 360 s: $have"; exit 1; }
echo "step 5/5 import the corpus and ask the questions $(date +%H:%M)"
python -I -u "$(cd eval/synthetic && (pwd -W 2>/dev/null || pwd))/run_on_phone.py" --label gemma_fresh \
  | tee eval/report/fresh_gemma_progress.txt
echo "FRESH DONE $(date +%H:%M)"
