#!/usr/bin/env python3
"""Deterministic UI walk for the M0 Android app.

The test-loop method with an Android driver: build an inventory of every screen and every
interactive element from the live view hierarchy, act on each one, and record PASS / FAIL /
SKIPPED for every row. The clicking is a script so a full round costs no model time; a model is
spent only on a failure.

Two rules this script exists to obey:

* Re-derive, never replay. Pressing things renames them, so the hierarchy is dumped again after
  every action instead of reusing coordinates that were true a minute ago.
* Never press something destructive by accident. Anything whose label matches DESTRUCTIVE is
  recorded as SKIPPED with a reason, and tested deliberately elsewhere.

Usage:  python scripts/ui-walk.py [--rounds N] [--out DIR]
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from datetime import datetime

ADB = os.environ.get("M0_ADB", r"C:/Users/worki/AppData/Local/Android/Sdk/platform-tools/adb.exe")
PACKAGE = "app.m0.personal"
ACTIVITY = f"{PACKAGE}/app.m0.MainActivity"

# Labels that must never be pressed by an automated sweep. Deleting or resetting is tested on
# purpose, on data the run created, not as a side effect of walking past a button.
DESTRUCTIVE = re.compile(
    r"delete|reset|clear|erase|remove|wipe|forget|uninstall|purge|revoke", re.IGNORECASE
)
# Controls that leave the app entirely; pressing them ends the walk rather than testing it.
LEAVES_APP = re.compile(r"^(import \.gguf|import gguf|choose folders|attach|take photo)", re.IGNORECASE)

BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def sh(args, timeout=60):
    return subprocess.run(
        args, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout
    )


def adb(*args, timeout=60):
    return sh([ADB] + list(args), timeout=timeout)


def app_pid():
    out = adb("shell", "pidof", PACKAGE).stdout.strip()
    return out.split()[0] if out else None


def in_foreground():
    """Whether M0 is the window the user is actually looking at.

    Checking only that the process is alive is not enough: pressing Back out of the first screen
    sends M0 to the background while the process keeps running, and the walk then happily reports
    on the launcher's own search box. A round that tested "mars southern hemisphere subsurface
    heat" was testing Google, not this app.
    """
    out = adb("shell", "dumpsys", "window", "windows", timeout=40).stdout
    focus = [line for line in out.splitlines() if "mCurrentFocus" in line or "mFocusedApp" in line]
    return any(PACKAGE in line for line in focus) if focus else False


def ensure_foreground():
    if in_foreground():
        return True
    launch()
    return in_foreground()


def launch():
    adb("shell", "am", "start", "-n", ACTIVITY)
    time.sleep(3)


def dump():
    """The live view hierarchy, or None when the device would not produce one."""
    for _ in range(3):
        result = adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", timeout=40)
        if "dumped" in result.stdout:
            xml = adb("exec-out", "cat", "/sdcard/ui.xml", timeout=40).stdout
            if xml.strip().startswith("<?xml"):
                return xml
        time.sleep(1)
    return None


def label(node):
    """The name a person would use for this control.

    Compose puts the click on a container and the description on the icon or text inside it, so a
    button's own attributes are usually empty. Reading only the node itself reports every control
    as "View", which makes a walk both unreadable and unable to tell two buttons apart.
    """
    for candidate in node.iter():
        for key in ("content-desc", "text"):
            value = (candidate.get(key) or "").strip()
            if value:
                return value
    resource = (node.get("resource-id") or "").strip()
    return resource.split("/")[-1] if resource else node.get("class", "?").split(".")[-1]


def center(node):
    match = BOUNDS.match(node.get("bounds", ""))
    if not match:
        return None
    x1, y1, x2, y2 = (int(v) for v in match.groups())
    if x2 <= x1 or y2 <= y1:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


def clickables(xml):
    """Every element a person could press, in a stable order, with a readable identity."""
    found = []
    seen = set()
    for node in ET.fromstring(xml).iter("node"):
        if node.get("clickable") != "true" or node.get("enabled") != "true":
            continue
        point = center(node)
        if point is None:
            continue
        # A clickable inside a clickable is the same control twice; keep the innermost by position.
        if point in seen:
            continue
        seen.add(point)
        found.append(
            {
                "label": label(node),
                "id": node.get("resource-id") or "",
                "desc": node.get("content-desc") or "",
                "text": node.get("text") or "",
                "cls": node.get("class") or "",
                "x": point[0],
                "y": point[1],
            }
        )
    found.sort(key=lambda item: (item["y"], item["x"]))
    return found


def signature(xml):
    """What is on screen, reduced to something two dumps can be compared by."""
    texts = sorted(
        {
            (node.get("text") or node.get("content-desc") or "").strip()
            for node in ET.fromstring(xml).iter("node")
        }
        - {""}
    )
    return "|".join(texts)


def crash_lines(since):
    out = adb(
        "logcat", "-d", "-t", since, "-s", "AndroidRuntime:E", "DEBUG:F", timeout=40
    ).stdout
    return [
        line
        for line in out.splitlines()
        if ("FATAL EXCEPTION" in line or "beginning of crash" in line) and "app.m0" not in line[:20]
    ]


def app_errors(since):
    out = adb("logcat", "-d", "-t", since, "*:E", timeout=40).stdout
    keep = []
    for line in out.splitlines():
        if "app.m0" in line or "M0" in line:
            # Model files are large and llama.cpp is chatty at warning level; only real errors.
            if "FATAL" in line or "Exception" in line or " E " in line:
                keep.append(line.strip())
    return keep[:5]


def walk(rounds, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    all_rounds = []

    for round_no in range(1, rounds + 1):
        print(f"\n=== ROUND {round_no} ===", flush=True)
        ledger = []
        pid_before = app_pid()
        if pid_before is None:
            launch()
            pid_before = app_pid()

        # Screens are reached from the three bottom tabs; each one is dumped fresh.
        ensure_foreground()
        xml = dump()
        if xml is None:
            ledger.append({"level": "L0", "screen": "launch", "item": "hierarchy", "status": "FAIL",
                           "detail": "uiautomator produced no dump"})
            all_rounds.append(ledger)
            continue

        tabs = [item for item in clickables(xml) if item["label"] in ("Memory", "Chat", "Search")]
        if not tabs:
            tabs = [{"label": "Chat", "x": 540, "y": 2250}]

        for tab in tabs:
            ensure_foreground()
            adb("shell", "input", "tap", str(tab["x"]), str(tab["y"]))
            time.sleep(2)
            screen_xml = dump()
            screen = tab["label"]
            if screen_xml is None:
                ledger.append({"level": "L0", "screen": screen, "item": "render", "status": "FAIL",
                               "detail": "no hierarchy after opening the tab"})
                continue
            ledger.append({"level": "L0", "screen": screen, "item": "render", "status": "PASS",
                           "detail": f"{len(clickables(screen_xml))} controls"})

            for element in clickables(screen_xml):
                name = element["label"]
                row = {"level": "L1", "screen": screen, "item": name}

                if DESTRUCTIVE.search(name) or DESTRUCTIVE.search(element["desc"]):
                    row.update(status="SKIPPED", detail="destructive; tested deliberately, not by sweep")
                    ledger.append(row)
                    continue
                if LEAVES_APP.search(name):
                    row.update(status="SKIPPED", detail="opens a system picker outside the app")
                    ledger.append(row)
                    continue
                if name in ("Memory", "Chat", "Search"):
                    row.update(status="SKIPPED", detail="tab, covered at L0")
                    ledger.append(row)
                    continue

                before = signature(screen_xml)
                stamp = datetime.now().strftime("%m-%d %H:%M:%S.000")
                adb("shell", "input", "tap", str(element["x"]), str(element["y"]))
                time.sleep(2)

                after_xml = dump()
                pid_now = app_pid()
                crashes = crash_lines(stamp)

                if pid_now is None or pid_now != pid_before:
                    row.update(status="FAIL", detail="the app process died on this control")
                    ledger.append(row)
                    launch()
                    pid_before = app_pid()
                    screen_xml = dump() or screen_xml
                    continue
                if not in_foreground():
                    # The control left M0. That is information about the control, not a defect,
                    # but nothing after it may be attributed to this app.
                    row.update(status="SKIPPED", detail="leaves the app; not part of M0's surface")
                    ledger.append(row)
                    ensure_foreground()
                    adb("shell", "input", "tap", str(tab["x"]), str(tab["y"]))
                    time.sleep(2)
                    screen_xml = dump() or screen_xml
                    continue
                if crashes:
                    row.update(status="FAIL", detail=crashes[0][:200])
                    ledger.append(row)
                elif after_xml is None:
                    row.update(status="FAIL", detail="no hierarchy after pressing")
                    ledger.append(row)
                elif signature(after_xml) == before:
                    row.update(status="FAIL", detail="nothing observably changed")
                    ledger.append(row)
                else:
                    row.update(status="PASS", detail="screen changed")
                    ledger.append(row)

                # Re-derive rather than replay: pressing may have opened a sheet or a new screen.
                adb("shell", "input", "keyevent", "4")
                time.sleep(1.5)
                if not ensure_foreground():
                    row["detail"] += " (could not return to the app)"
                pid_before = app_pid()
                back_xml = dump()
                if back_xml is not None and signature(back_xml) != before:
                    # Back did not return us; go to the tab again so the next element is real.
                    adb("shell", "input", "tap", str(tab["x"]), str(tab["y"]))
                    time.sleep(2)
                    back_xml = dump()
                screen_xml = back_xml or screen_xml

        all_rounds.append(ledger)
        path = os.path.join(out_dir, f"round-{round_no}.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump(ledger, handle, indent=2)

        fails = [row for row in ledger if row["status"] == "FAIL"]
        counts = {}
        for row in ledger:
            counts[row["status"]] = counts.get(row["status"], 0) + 1
        print(f"round {round_no}: {counts}", flush=True)
        for row in fails:
            print(f"  FAIL {row['screen']} / {row['item']}: {row['detail']}", flush=True)
        if not fails:
            print(f"round {round_no} clean", flush=True)

    return all_rounds


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--rounds", type=int, default=1)
    parser.add_argument("--out", default=".claude/test-loop")
    args = parser.parse_args()
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    walk(args.rounds, args.out)


if __name__ == "__main__":
    main()
