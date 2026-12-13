"""Two extra made-up documents for the "add a new file, then ask about it" test (2026-11-27).

They belong to the same invented person as corpus/ (Rohan Suresh Mehta) and are added to the phone
AFTER the corpus, so a question about them checks that a newly added image and PDF are answerable.
The November broadband bill is also a confuser for the October bill already in corpus/.

Usage: python -I eval/synthetic/make_new_files.py   (writes eval/synthetic/new_files/)
Needs Pillow. Every value is invented.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parent / "new_files"
NOTE = "SAMPLE - SYNTHETIC TEST DATA. Every name and number in this document is invented."

PUC_LINES = [
    ("title", "POLLUTION UNDER CONTROL CERTIFICATE"),
    ("sub", "Kothrud PUC Centre, Karve Road, Pune 411038"),
    ("kv", "PUC Certificate No.", "PUC/MH12/2026/0098431"),
    ("kv", "Vehicle Registration No.", "MH12 QZ 4721"),
    ("kv", "Owner Name", "Rohan Suresh Mehta"),
    ("kv", "Fuel Type", "Petrol"),
    ("kv", "Test Date", "24/11/2026"),
    ("kv", "Valid Till", "23/11/2027"),
    ("kv", "CO Reading", "0.12 %"),
    ("kv", "Result", "PASS"),
    ("kv", "Fee Paid", "Rs. 120.00"),
    ("note", NOTE),
]

BILL_LINES = [
    "FIBERNEST BROADBAND - TAX INVOICE",
    "",
    "Customer Name: Rohan Suresh Mehta",
    "Customer ID: FN-PUN-0048213",
    "Invoice No.: FN/11/2026/61877",
    "Billing Period: 01/11/2026 to 30/11/2026",
    "Plan: Fiber 200 Mbps unlimited (upgraded on 01/11/2026)",
    "Base Charge: Rs. 1,400.00",
    "GST (18%): Rs. 252.00",
    "Total Amount: Rs. 1,652.00",
    "Due Date: 10/12/2026",
    "Status: UNPAID",
    "",
    NOTE,
]


def font(size, bold=False):
    name = "arialbd.ttf" if bold else "arial.ttf"
    return ImageFont.truetype(str(Path("C:/Windows/Fonts") / name), size)


def puc_image():
    img = Image.new("RGB", (1240, 1000), (238, 236, 230))
    d = ImageDraw.Draw(img)
    d.rectangle([40, 40, 1200, 960], fill=(255, 255, 255), outline=(60, 60, 60), width=3)
    y = 80
    for item in PUC_LINES:
        if item[0] == "title":
            d.text((620, y), item[1], font=font(44, True), fill=(20, 20, 20), anchor="ma")
            y += 70
        elif item[0] == "sub":
            d.text((620, y), item[1], font=font(28), fill=(60, 60, 60), anchor="ma")
            y += 80
        elif item[0] == "kv":
            d.text((100, y), item[1] + ":", font=font(34, True), fill=(25, 25, 25))
            d.text((560, y), item[2], font=font(34), fill=(25, 25, 25))
            y += 62
        else:
            d.text((620, y + 30), item[1], font=font(22), fill=(90, 90, 90), anchor="ma")
    return img


def pdf_escape(text):
    return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def text_pdf(lines, title):
    """A one-page A4 PDF with a real text layer (Helvetica), so no OCR is needed."""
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
        b"<< /Title (" + pdf_escape(title).encode("latin-1") + b") /Producer (make_new_files.py) >>",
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


def main():
    OUT.mkdir(exist_ok=True)
    puc_image().save(OUT / "PUC_Certificate_Nov2026.jpg", "JPEG", quality=90)
    (OUT / "Broadband_Bill_Nov2026.pdf").write_bytes(text_pdf(BILL_LINES, "FiberNest invoice November 2026"))
    for p in sorted(OUT.iterdir()):
        print(p.name, p.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
