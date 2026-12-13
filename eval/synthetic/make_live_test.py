"""Made-up documents for a "show it live" rehearsal (2026-11-27).

Writes eval/synthetic/live_test/: three photos that look like phone-camera shots of paper (tilted,
on a table, uneven light, JPEG) and one text PDF. They belong to the same invented person as
corpus/ (Rohan Suresh Mehta); the institute and the doctor are invented too.
Usage: python -E -P eval/synthetic/make_live_test.py
"""
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT = Path(__file__).resolve().parent / "live_test"
NOTE = "SAMPLE - SYNTHETIC TEST DATA. Every name and number is invented."
random.seed(27)


def font(size, bold=False):
    return ImageFont.truetype(str(Path("C:/Windows/Fonts") / ("arialbd.ttf" if bold else "arial.ttf")), size)


def card(lines, width, height, title_size=40):
    """A white sheet with a title, key-value rows and a footer note."""
    img = Image.new("RGB", (width, height), (252, 252, 248))
    d = ImageDraw.Draw(img)
    y = 50
    for kind, *parts in lines:
        if kind == "title":
            d.text((width // 2, y), parts[0], font=font(title_size, True), fill=(20, 20, 20), anchor="ma")
            y += title_size + 22
        elif kind == "sub":
            d.text((width // 2, y), parts[0], font=font(26), fill=(70, 70, 70), anchor="ma")
            y += 50
        elif kind == "kv":
            d.text((70, y), parts[0] + ":", font=font(30, True), fill=(25, 25, 25))
            d.text((width // 2 - 40, y), parts[1], font=font(30), fill=(25, 25, 25))
            y += 52
        elif kind == "line":
            d.text((70, y), parts[0], font=font(30), fill=(25, 25, 25))
            y += 48
    d.text((width // 2, height - 50), NOTE, font=font(18), fill=(110, 110, 110), anchor="ma")
    return img


def camera_shot(sheet, angle):
    """Place the sheet on a table, tilt it, add uneven light, blur and JPEG-like softness."""
    w, h = sheet.size
    table = Image.new("RGB", (int(w * 1.35), int(h * 1.35)), (118, 92, 70))
    td = ImageDraw.Draw(table)
    for _ in range(4000):  # wood-like speckle
        x, y = random.randrange(table.width), random.randrange(table.height)
        c = random.randint(85, 135)
        td.point((x, y), fill=(c, int(c * 0.78), int(c * 0.6)))
    rotated = sheet.rotate(angle, expand=True, resample=Image.BICUBIC, fillcolor=(118, 92, 70))
    table.paste(rotated, ((table.width - rotated.width) // 2, (table.height - rotated.height) // 2))
    shade = Image.new("L", table.size)
    sd = ImageDraw.Draw(shade)
    for x in range(table.width):  # light from the left, darker to the right
        sd.line([(x, 0), (x, table.height)], fill=int(255 - 70 * x / table.width))
    lit = Image.composite(table, Image.new("RGB", table.size, (0, 0, 0)), shade)
    lit = lit.filter(ImageFilter.GaussianBlur(0.9))
    return lit.resize((1600, int(1600 * lit.height / lit.width)), Image.LANCZOS)


def pdf_escape(text):
    return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def text_pdf(lines, title):
    ops = ["BT", "/F1 13 Tf", "16 TL", "56 780 Td"]
    for k, line in enumerate(lines):
        if k == 0:
            ops += ["/F2 16 Tf", f"({pdf_escape(line)}) Tj", "/F1 13 Tf", "T*", "T*"]
        else:
            ops += [f"({pdf_escape(line)}) Tj", "T*"]
    ops.append("ET")
    stream = "\n".join(ops).encode("latin-1")
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
        b"/Resources << /Font << /F1 4 0 R /F2 5 0 R >> >> /Contents 6 0 R >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>",
        b"<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream",
        b"<< /Title (" + pdf_escape(title).encode("latin-1") + b") >>",
    ]
    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for i, body in enumerate(objects, 1):
        offsets.append(len(out))
        out += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode()
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += (f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R /Info {len(objects)} 0 R >>\n"
            f"startxref\n{xref}\n%%EOF\n").encode()
    return bytes(out)


ID_CARD = [
    ("title", "DEMO INSTITUTE OF TECHNOLOGY"),
    ("sub", "Student Identity Card"),
    ("kv", "Name", "Rohan Suresh Mehta"),
    ("kv", "Enrollment No.", "DIT2023CS0457"),
    ("kv", "Course", "B.Tech (CSE), 3rd Year"),
    ("kv", "Date of Birth", "14/03/1999"),
    ("kv", "Valid Till", "31/07/2027"),
    ("kv", "Emergency Contact", "98220 41537"),
]
VISITING_CARD = [
    ("title", "Dr. Kavita Rao"),
    ("sub", "MD (Cardiology), Sahyadri Heart Clinic, Pune"),
    ("kv", "Phone", "+91 98230 11842"),
    ("kv", "Clinic Hours", "Mon-Sat, 10 AM to 2 PM"),
    ("kv", "Email", "kavita.rao@example.com"),
]
VIVA_NOTICE = [
    ("title", "NOTICE"),
    ("sub", "Department of Computer Science and Engineering"),
    ("line", "The Mini Project viva voce for 5th semester students"),
    ("line", "will be held as follows."),
    ("kv", "Date", "28/11/2026"),
    ("kv", "Time", "10:30 AM"),
    ("kv", "Venue", "Lab 3, Block B"),
    ("kv", "Bring", "Project report and a working demo"),
]
FEE_RECEIPT = [
    "DEMO INSTITUTE OF TECHNOLOGY - FEE RECEIPT",
    "",
    "Receipt No.: DIT/FR/2026/11873",
    "Date: 20/11/2026",
    "Student Name: Rohan Suresh Mehta",
    "Enrollment No.: DIT2023CS0457",
    "Semester: 5",
    "Tuition Fee: Rs. 62,500.00",
    "Examination Fee: Rs. 2,500.00",
    "Total Paid: Rs. 65,000.00",
    "Payment Mode: UPI",
    "",
    NOTE,
]


def main():
    OUT.mkdir(exist_ok=True)
    camera_shot(card(ID_CARD, 1100, 720), 3.5).save(OUT / "01_College_ID_Card_photo.jpg", quality=78)
    (OUT / "02_Fee_Receipt_Nov2026.pdf").write_bytes(text_pdf(FEE_RECEIPT, "Fee receipt November 2026"))
    camera_shot(card(VISITING_CARD, 1000, 560, title_size=46), -4.0).save(OUT / "03_Visiting_Card_photo.jpg", quality=78)
    camera_shot(card(VIVA_NOTICE, 1100, 820), 2.5).save(OUT / "04_Viva_Notice_photo.jpg", quality=78)
    for p in sorted(OUT.iterdir()):
        print(p.name, p.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
