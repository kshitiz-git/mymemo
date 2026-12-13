#!/usr/bin/env bash
# Answer-model A/B on a real phone: for each GGUF given, make it the evaluation copy's answer model
# (sideload push; the app swaps it in at start) and run the 45 made-up questions against the corpus
# already imported. One report per model in eval/report/, plus the runtime log lines
# (eval/report/ab_<label>_runtime.log: prompt token and BOS counts, timings; never prompt text).
#
# Usage: ADB=<adb.exe> bash eval/synthetic/ab_models.sh label1=path/one.gguf label2=path/two.gguf ...
# The previous answer model is deleted from the phone by the swap: keep a copy on the laptop and
# pass it last to put it back.
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-adb}"
SERIAL="${ANDROID_SERIAL:-4cd2aaac}"
PKG=app.m0.personal.eval
# pwd -W gives S:/... in Git Bash: with MSYS_NO_PATHCONV set, Windows python got "/s/M0/..." and
# read it as S:\s\M0\... (every run failed with "can't open file").
HERE="$(cd "$(dirname "$0")" && (pwd -W 2>/dev/null || pwd))"
REPORT="$HERE/../report"
SIDELOAD="/sdcard/Android/data/$PKG/files/models"
a() { "$ADB" -s "$SERIAL" "$@"; }
# A locked or busy phone freezes the eval app (OnePlus Hans), and every question then waits out
# its 240 s timeout; the run also must never pull the app over whatever the owner is using.
locked() { a shell dumpsys window | grep -q "mDreamingLockscreen=true"; }
logpid=""
# The screen stays on for the whole run (each run_on_phone.py puts back what it found, which is
# this), and the owner's own setting comes back at the end.
stay_on_before="$(a shell settings get global stay_on_while_plugged_in | tr -d '\r')"
a shell svc power stayon usb
# Stopping this script must also stop its log reader: a killed shell leaves adb.exe running.
trap '[ -n "$logpid" ] && kill $logpid 2>/dev/null; a shell settings put global stay_on_while_plugged_in "${stay_on_before:-0}"' EXIT

for pair in "$@"; do
  label="${pair%%=*}"; file="${pair#*=}"; name="$(basename "$file")"
  if locked; then echo "phone locked: stopping before $label"; exit 1; fi
  echo "== $label ($name, $(stat -c %s "$file") bytes)"
  a shell mkdir -p "$SIDELOAD"
  a push "$file" "$SIDELOAD/$name" >/dev/null || { echo "push failed"; continue; }
  a shell am force-stop "$PKG"
  a logcat -c
  # Started without the function wrapper so $! is adb itself, which kill can reach.
  "$ADB" -s "$SERIAL" logcat -v time M0Llama:I LlamaCppLocalGenerator:I LocalModelManager:I AdaptiveRuntime:I '*:S' \
    > "$REPORT/ab_${label}_runtime.log" 2>&1 &
  logpid=$!
  a shell am start -n "$PKG/app.m0.MainActivity" >/dev/null
  # The swap copies the file into private storage and removes the pushed one.
  for _ in $(seq 1 90); do
    a shell "[ -f $SIDELOAD/$name ]" 2>/dev/null || break
    sleep 2
  done
  if a shell "[ -f $SIDELOAD/$name ]" 2>/dev/null; then echo "swap did not happen in 180 s"; kill $logpid; continue; fi
  a shell run-as "$PKG" ls -l files/local_models/ | grep -i gguf
  sleep 10
  # RUN_ARGS="--questions general_questions.json" asks the everyday set instead of the 45.
  python -I -u "$HERE/run_on_phone.py" --skip-import --label "$label" ${RUN_ARGS:-} | tee "$REPORT/ab_${label}_progress.txt" | tail -n 2
  status=${PIPESTATUS[0]}
  kill $logpid 2>/dev/null; logpid=""
  [ "$status" -eq 0 ] || { echo "run for $label stopped (exit $status)"; exit "$status"; }
done
