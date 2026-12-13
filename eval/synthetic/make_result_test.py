"""A made-up university result in the "One View" layout, for the semester-SGPA check (2026-11-27).

Writes eval/synthetic/result_test/Result_OneView.pdf (text layer) and Result_OneView_photo.jpg
(camera-like photo of the same sheet). Every name, roll number and mark is invented.
Usage: python -E -P eval/synthetic/make_result_test.py
"""
import sys
from pathlib import Path

from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))
from make_live_test import camera_shot, font, text_pdf  # noqa: E402

OUT = Path(__file__).resolve().parent / "result_test"
NOTE = "SAMPLE - SYNTHETIC TEST DATA. Every name and number is invented."
SEMESTERS = [
    (1, "ODD", 712, "8.50", [("KAS101T", "Engineering Physics", "B+"), ("KAS103T", "Mathematics-I", "A")]),
    (2, "EVEN", 664, "7.92", [("KAS102T", "Engineering Chemistry", "B"), ("KAS104T", "Mathematics-II", "B+")]),
    (3, "ODD", 698, "8.14", [("KCS301", "Data Structure", "A"), ("KCS302", "COA", "B+")]),
    (4, "EVEN", 705, "8.37", [("KCS401", "Operating Systems", "A"), ("KCS402", "Theory of Automata", "A")]),
]

LINES = ["DEMO TECHNICAL UNIVERSITY - ONE VIEW STUDENT RESULT", "",
         "Name: Rohan Suresh Mehta", "Roll No: 2300320100457", "Course: B.Tech (CSE)", ""]
for sem, eo, marks, sgpa, subjects in SEMESTERS:
    LINES.append(f"Semester : {sem}   Even/Odd : {eo}   Total Marks Obt. : {marks}   Result Status : PASS   SGPA : {sgpa}")
    for code, name, grade in subjects:
        LINES.append(f"    {code}   {name}   Grade {grade}")
    LINES.append("")
LINES.append(NOTE)


def sheet():
    img = Image.new("RGB", (1500, 1150), (252, 252, 248))
    d = ImageDraw.Draw(img)
    y = 40
    for k, line in enumerate(LINES):
        if k == 0:
            d.text((750, y), line, font=font(34, True), fill=(20, 20, 20), anchor="ma")
            y += 60
        elif line:
            d.text((50, y), line, font=font(24, line.startswith("Semester")), fill=(25, 25, 25))
            y += 36
        else:
            y += 14
    return img


def main():
    OUT.mkdir(exist_ok=True)
    (OUT / "Result_OneView.pdf").write_bytes(text_pdf(LINES, "One View result"))
    camera_shot(sheet(), 2.0).save(OUT / "Result_OneView_photo.jpg", quality=80)
    for p in sorted(OUT.iterdir()):
        print(p.name, p.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
