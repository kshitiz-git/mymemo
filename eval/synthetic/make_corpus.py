#!/usr/bin/env python3
"""Deterministic generator for M0's synthetic test corpus and golden question set.

Everything here is INVENTED: one fictional person ("Rohan Suresh Mehta") and a few
fictional relatives, with made-up numbers in Indian formats. No real person, no real ID.

Run:   python make_corpus.py          (Python 3, Pillow, openpyxl; nothing else)
Writes: corpus/<40 files>  and  questions.json  (next to this script).

Same inputs give the same bytes (fixed seed, fixed timestamps), except that the image
files also depend on the fonts installed on the machine (Arial/Consolas on Windows,
DejaVu on Linux).  The question set is built from the same constants as the documents,
and verify() checks every expected answer really occurs in its source document.
"""
from __future__ import annotations

import csv
import datetime as dt
import functools
import io
import json
import os
import random
import re
import textwrap
import zipfile
import zlib
from decimal import ROUND_HALF_UP, Decimal
from pathlib import Path

import openpyxl
from openpyxl.styles import Alignment, Font
from PIL import Image, ImageDraw, ImageFont

SEED = 20261122
RNG = random.Random(SEED)
HERE = Path(__file__).resolve().parent
CORPUS = HERE / "corpus"
FIXED_DT = (2026, 11, 22, 9, 0, 0)  # zip/pdf timestamps
D = dt.date

# --------------------------------------------------------------------------------------
# small helpers: money, dates
# --------------------------------------------------------------------------------------


def q2(x) -> Decimal:
    return Decimal(x).quantize(Decimal("0.01"), ROUND_HALF_UP)


def rupee(x) -> int:
    return int(Decimal(x).quantize(Decimal("1"), ROUND_HALF_UP))


def inr(x, dec: int = 2) -> str:
    """Indian digit grouping: 1234567.5 -> 12,34,567.50"""
    x = Decimal(x)
    neg = x < 0
    s = f"{abs(x):.{dec}f}"
    ip, _, fp = s.partition(".")
    if len(ip) > 3:
        head, tail = ip[:-3], ip[-3:]
        head = re.sub(r"(\d)(?=(\d\d)+$)", r"\1,", head)
        ip = head + "," + tail
    return ("-" if neg else "") + ip + ("." + fp if fp else "")


def numv(x) -> list[str]:
    """Acceptable spellings of an amount, as lowercase substrings."""
    x = Decimal(x)
    i = int(abs(x))
    out = [inr(i, 0), f"{i:,}", str(i)]
    if x != x.to_integral_value():
        out += [inr(x, 2), f"{x:,.2f}", f"{x:.2f}"]
    return list(dict.fromkeys(out))


MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August",
          "September", "October", "November", "December"]


def dmy(d: dt.date) -> str:
    return d.strftime("%d/%m/%Y")


def dlong(d: dt.date) -> str:
    return f"{d.day} {MONTHS[d.month - 1]} {d.year}"


def _ord(n: int) -> str:
    return f"{n}{'th' if 10 <= n % 100 <= 20 else {1: 'st', 2: 'nd', 3: 'rd'}.get(n % 10, 'th')}"


def dvars(d: dt.date) -> list[str]:
    m = MONTHS[d.month - 1]
    v = [dmy(d), f"{d.day}/{d.month}/{d.year}", d.strftime("%d-%m-%Y"), d.strftime("%d.%m.%Y"),
         f"{d.day} {m} {d.year}", f"{_ord(d.day)} {m} {d.year}", f"{m} {d.day}, {d.year}",
         f"{d.day} {m[:3]} {d.year}", d.isoformat(), f"{d.day}-{m[:3]}-{d.year}"]
    return [s.lower() for s in dict.fromkeys(v)]


def add_months(d: dt.date, n: int) -> dt.date:
    m = d.month - 1 + n
    return d.replace(year=d.year + m // 12, month=m % 12 + 1)


def verhoeff_check_digit(num: str) -> str:
    d = [[0, 1, 2, 3, 4, 5, 6, 7, 8, 9], [1, 2, 3, 4, 0, 6, 7, 8, 9, 5], [2, 3, 4, 0, 1, 7, 8, 9, 5, 6],
         [3, 4, 0, 1, 2, 8, 9, 5, 6, 7], [4, 0, 1, 2, 3, 9, 5, 6, 7, 8], [5, 9, 8, 7, 6, 0, 4, 3, 2, 1],
         [6, 5, 9, 8, 7, 1, 0, 4, 3, 2], [7, 6, 5, 9, 8, 2, 1, 0, 4, 3], [8, 7, 6, 5, 9, 3, 2, 1, 0, 4],
         [9, 8, 7, 6, 5, 4, 3, 2, 1, 0]]
    p = [[0, 1, 2, 3, 4, 5, 6, 7, 8, 9], [1, 5, 7, 6, 2, 8, 3, 0, 9, 4], [5, 8, 0, 3, 7, 9, 6, 1, 4, 2],
         [8, 9, 1, 6, 0, 4, 3, 5, 2, 7], [9, 4, 5, 3, 1, 2, 6, 8, 7, 0], [4, 2, 8, 6, 5, 7, 3, 9, 0, 1],
         [2, 7, 9, 3, 8, 0, 6, 4, 1, 5], [7, 0, 4, 6, 9, 1, 3, 2, 5, 8]]
    inv = [0, 4, 3, 2, 1, 5, 6, 7, 8, 9]
    c = 0
    for i, ch in enumerate(reversed(num)):
        c = d[c][p[(i + 1) % 8][int(ch)]]
    return str(inv[c])


# --------------------------------------------------------------------------------------
# document model: a list of items rendered to text / PDF text layer / image
#   ("title", s) ("sub", s) ("big", s) ("h", s) ("kv", [(label, value), ...]) ("p", s)
#   ("table", header, rows, char_widths, "llr..") ("rule",) ("gap",) ("note", s)
# --------------------------------------------------------------------------------------


def TITLE(s): return ("title", s)
def SUB(s): return ("sub", s)
def BIG(s): return ("big", s)
def H(s): return ("h", s)
def KV(*pairs): return ("kv", list(pairs))
def P(s): return ("p", s)
def TBL(hdr, rows, widths, aligns): return ("table", hdr, [[str(c) for c in r] for r in rows], widths, aligns)
RULE = ("rule",)
GAP = ("gap",)
PAGEBREAK = ("pagebreak",)
def NOTE(s): return ("note", s)


SYN = "SAMPLE - SYNTHETIC TEST DATA. Every name and number in this document is invented."


def table_lines(hdr, rows, widths, aligns):
    def fmt(cells):
        out = []
        for c, w, a in zip(cells, widths, aligns):
            c = str(c)
            if len(c) > w:
                raise ValueError(f"table cell {c!r} wider than {w}")
            out.append(c.rjust(w) if a == "r" else c.ljust(w))
        return "  ".join(out).rstrip()
    lines = [fmt(hdr), "-" * (sum(widths) + 2 * (len(widths) - 1))]
    lines += [fmt(r) for r in rows]
    return lines


def to_text(items) -> str:
    out: list[str] = []
    for it in items:
        k = it[0]
        if k in ("title", "sub", "big", "note"):
            out.append(it[1])
            if k == "title":
                out.append("")
        elif k == "h":
            out += ["", it[1], "-" * len(it[1])]
        elif k == "kv":
            out += [f"{l}: {v}" for l, v in it[1]]
        elif k == "p":
            out += textwrap.wrap(it[1], 92) or [""]
        elif k == "table":
            out += table_lines(*it[1:])
        elif k == "rule":
            out.append("-" * 60)
        elif k in ("gap", "pagebreak"):
            out.append("")
    return "\n".join(out).strip("\n") + "\n"


# ----------------------------------- PDF (text layer) ---------------------------------

def _pdf_esc(s: str) -> bytes:
    b = s.encode("cp1252")  # strict: raises if a character is outside WinAnsi
    return b.replace(b"\\", b"\\\\").replace(b"(", b"\\(").replace(b")", b"\\)")


def _tx(font: str, size: float, x: float, y: float, s: str, gray: float | None = None) -> bytes:
    pre = b"" if gray is None else f"{gray} g ".encode()
    post = b"" if gray is None else b" 0 g"
    return pre + f"BT /{font} {size} Tf {x:.2f} {y:.2f} Td (".encode() + _pdf_esc(s) + b") Tj ET" + post + b"\n"


def _assemble_pdf(streams: list[bytes], title: str) -> bytes:
    n = len(streams)
    bodies: list[bytes] = [b""] * (7 + 2 * n)
    bodies[0] = b"<< /Type /Catalog /Pages 2 0 R >>"
    kids = " ".join(f"{8 + 2 * i} 0 R" for i in range(n))
    bodies[1] = f"<< /Type /Pages /Kids [{kids}] /Count {n} >>".encode()
    for i, base in enumerate(["Helvetica", "Helvetica-Bold", "Courier", "Courier-Bold"]):
        bodies[2 + i] = (f"<< /Type /Font /Subtype /Type1 /BaseFont /{base} "
                         f"/Encoding /WinAnsiEncoding >>").encode()
    bodies[6] = (b"<< /Title (" + _pdf_esc(title) + b") /Producer (M0 synthetic corpus generator) "
                 b"/CreationDate (D:20261122090000Z) >>")
    for i, s in enumerate(streams):
        po, co = 8 + 2 * i, 9 + 2 * i
        bodies[po - 1] = (f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents {co} 0 R "
                          f"/Resources << /Font << /F1 3 0 R /F2 4 0 R /F3 5 0 R /F4 6 0 R >> >> >>").encode()
        z = zlib.compress(s, 9)
        bodies[co - 1] = f"<< /Length {len(z)} /Filter /FlateDecode >>\nstream\n".encode() + z + b"\nendstream"
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offs = []
    for i, b in enumerate(bodies, 1):
        offs.append(len(out))
        out += f"{i} 0 obj\n".encode() + b + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(bodies) + 1}\n0000000000 65535 f \n".encode()
    for o in offs:
        out += f"{o:010d} 00000 n \n".encode()
    out += (f"trailer\n<< /Size {len(bodies) + 1} /Root 1 0 R /Info 7 0 R >>\nstartxref\n{xref}\n%%EOF\n").encode()
    return bytes(out)


def to_pdf(items, title: str) -> bytes:
    ML, CX, BOTTOM, TOP = 48, 297.5, 62, 800.0
    pages: list[list[bytes]] = [[]]
    y = TOP

    def cur() -> list[bytes]:
        return pages[-1]

    def ensure(h: float):
        nonlocal y
        if y - h < BOTTOM:
            pages.append([])
            y = TOP

    def centered(s, font, size):
        w = len(s) * size * (0.58 if font == "F2" else 0.5)
        cur().append(_tx(font, size, max(ML, CX - w / 2), y, s))

    for it in items:
        k = it[0]
        if k in ("title", "big"):
            size = 15 if k == "title" else 22
            for ln in textwrap.wrap(it[1], int(500 / (size * 0.58))) or [""]:
                ensure(size + 8)
                centered(ln, "F2", size)
                y -= size + 6
            y -= 2
        elif k == "sub":
            for ln in textwrap.wrap(it[1], 95):
                ensure(16)
                centered(ln, "F1", 10)
                y -= 14
            y -= 2
        elif k == "h":
            ensure(34)
            y -= 6
            cur().append(_tx("F2", 11, ML, y, it[1]))
            y -= 4
            cur().append(f"0.6 w {ML} {y:.2f} m {595 - ML} {y:.2f} l S\n".encode())
            y -= 13
        elif k == "kv":
            for label, value in it[1]:
                lines = textwrap.wrap(value, 62) or [""]
                ensure(14 * len(lines))
                vx = max(ML + 175, ML + len(label + ":") * 5.9 + 12)
                cur().append(_tx("F2", 10, ML, y, label + ":"))
                for i, ln in enumerate(lines):
                    cur().append(_tx("F1", 10, vx, y, ln))
                    y -= 14
        elif k == "p":
            for ln in textwrap.wrap(it[1], 96):
                ensure(14)
                cur().append(_tx("F1", 10, ML, y, ln))
                y -= 14
            y -= 3
        elif k == "table":
            lines = table_lines(*it[1:])
            ensure(12 * min(len(lines), 6))
            for i, ln in enumerate(lines):
                ensure(12)
                if set(ln) == {"-"}:
                    cur().append(f"0.5 w {ML} {y + 9:.2f} m {ML + len(ln) * 5.1:.2f} {y + 9:.2f} l S\n".encode())
                else:
                    cur().append(_tx("F4" if i == 0 else "F3", 8.5, ML, y, ln))
                y -= 11.5
            y -= 4
        elif k == "rule":
            ensure(10)
            cur().append(f"0.8 w {ML} {y:.2f} m {595 - ML} {y:.2f} l S\n".encode())
            y -= 12
        elif k == "gap":
            y -= 9
        elif k == "pagebreak":
            pages.append([])
            y = TOP
        elif k == "note":
            for ln in textwrap.wrap(it[1], 110):
                ensure(11)
                cur().append(_tx("F1", 8, ML, y, ln, gray=0.4))
                y -= 10
    total = len(pages)
    streams = []
    for i, ops in enumerate(pages, 1):
        footer = _tx("F1", 8, CX - 30, 30, f"Page {i} of {total}", gray=0.4)
        streams.append(b"".join(ops) + footer)
    return _assemble_pdf(streams, title)


# --------------------------------------------------------------------------------------
# images (Pillow)
# --------------------------------------------------------------------------------------

_FONT_FILES = {
    ("sans", False): ["C:/Windows/Fonts/arial.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
                      "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/Library/Fonts/Arial.ttf"],
    ("sans", True): ["C:/Windows/Fonts/arialbd.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/Library/Fonts/Arial Bold.ttf"],
    ("mono", False): ["C:/Windows/Fonts/consola.ttf", "C:/Windows/Fonts/cour.ttf",
                      "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"],
    ("mono", True): ["C:/Windows/Fonts/consolab.ttf", "C:/Windows/Fonts/courbd.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf"],
}


@functools.lru_cache(maxsize=None)
def font(kind: str, size: int, bold: bool = False):
    for path in _FONT_FILES[(kind, bold)]:
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default(size)


def wrap_px(text: str, f, maxw: float) -> list[str]:
    lines, cur = [], ""
    for w in text.split(" "):
        t = (cur + " " + w).strip()
        if f.getlength(t) <= maxw or not cur:
            cur = t
        else:
            lines.append(cur)
            cur = w
    return lines + [cur]


def to_image(items, width=1240, min_h=1754, margin=80, bg=(255, 255, 255), ink=(25, 25, 25),
             mono=False, scale=1.0, border=True) -> Image.Image:
    def S(v): return int(round(v * scale))
    canvas = Image.new("RGB", (width, 5200), bg)
    d = ImageDraw.Draw(canvas)
    inner = width - 2 * margin
    y = float(margin)
    kind = "mono" if mono else "sans"

    def put(text, size, bold=False, align="left", color=None, gap=0.4):
        nonlocal y
        f = font(kind, S(size), bold)
        for ln in wrap_px(text, f, inner):
            w = f.getlength(ln)
            x = margin if align == "left" else margin + (inner - w) / 2
            d.text((x, y), ln, font=f, fill=color or ink)
            y += S(size) * (1 + gap)

    for it in items:
        k = it[0]
        if k == "title":
            put(it[1], 44, True, "center"); y += S(8)
        elif k == "big":
            put(it[1], 66, True, "center"); y += S(8)
        elif k == "sub":
            put(it[1], 26, False, "center"); y += S(6)
        elif k == "h":
            y += S(14)
            put(it[1], 30, True)
            d.line([(margin, y), (margin + inner, y)], fill=ink, width=2)
            y += S(14)
        elif k == "kv":
            fl, fv = font(kind, S(27), True), font(kind, S(27))
            lab_w = min(max(fl.getlength(l + ":") for l, _ in it[1]) + S(26), inner * 0.5)
            for l, v in it[1]:
                d.text((margin, y), l + ":", font=fl, fill=ink)
                for ln in wrap_px(v, fv, inner - lab_w):
                    d.text((margin + lab_w, y), ln, font=fv, fill=ink)
                    y += S(27) * 1.45
        elif k == "p":
            put(it[1], 27)
            y += S(8)
        elif k == "note":
            put(it[1], 20, False, "left", color=(90, 90, 90)); y += S(4)
        elif k == "rule":
            y += S(6)
            d.line([(margin, y), (margin + inner, y)], fill=ink, width=2)
            y += S(14)
        elif k == "gap":
            y += S(18)
        elif k == "table":
            hdr, rows, widths, aligns = it[1:]
            if mono:
                f = font(kind, S(24))
                for i, ln in enumerate(table_lines(hdr, rows, widths, aligns)):
                    d.text((margin, y), ln, font=font(kind, S(24), i == 0), fill=ink)
                    y += S(24) * 1.4
                y += S(8)
                continue
            f, fb = font(kind, S(25)), font(kind, S(25), True)
            tot = sum(widths)
            colw = [inner * w / tot for w in widths]
            rh = S(25) * 1.9
            for ri, cells in enumerate([hdr] + rows):
                x = float(margin)
                if ri == 0:
                    d.rectangle([margin, y, margin + inner, y + rh], fill=(228, 228, 228))
                for c, cw, a in zip(cells, colw, aligns):
                    ff = fb if ri == 0 else f
                    tw = ff.getlength(c)
                    if tw > cw - S(16):
                        raise ValueError(f"image table cell {c!r} too wide for its column")
                    tx = x + cw - S(10) - tw if a == "r" else x + S(10)
                    d.text((tx, y + (rh - S(25)) / 2 - 2), c, font=ff, fill=ink)
                    d.rectangle([x, y, x + cw, y + rh], outline=(120, 120, 120), width=1)
                    x += cw
                y += rh
            y += S(10)
    h = max(min_h, int(y + margin))
    out = canvas.crop((0, 0, width, h))
    if border:
        ImageDraw.Draw(out).rectangle([18, 18, width - 19, h - 19], outline=(110, 110, 110), width=3)
    return out


def png_bytes(img: Image.Image) -> bytes:
    b = io.BytesIO()
    img.save(b, "PNG", optimize=False, compress_level=9)
    return b.getvalue()


def jpg_bytes(img: Image.Image) -> bytes:
    b = io.BytesIO()
    img.save(b, "JPEG", quality=90)
    return b.getvalue()


def scan_pdf_bytes(img: Image.Image, title: str) -> bytes:
    """Image-only PDF (no text layer): the page is one grey-scale JPEG, like a flat-bed scan."""
    g = img.convert("L")
    b = io.BytesIO()
    g.save(b, "JPEG", quality=88)
    jpg = b.getvalue()
    w, h = g.size
    pw, ph = 595.0, 595.0 * h / w
    bodies = [b"<< /Type /Catalog /Pages 2 0 R >>",
              b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
              (f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {pw:.2f} {ph:.2f}] /Contents 4 0 R "
               f"/Resources << /XObject << /Im0 5 0 R >> >> >>").encode()]
    content = f"q {pw:.2f} 0 0 {ph:.2f} 0 0 cm /Im0 Do Q\n".encode()
    bodies.append(f"<< /Length {len(content)} >>\nstream\n".encode() + content + b"endstream")
    bodies.append((f"<< /Type /XObject /Subtype /Image /Width {w} /Height {h} /ColorSpace /DeviceGray "
                   f"/BitsPerComponent 8 /Filter /DCTDecode /Length {len(jpg)} >>\nstream\n").encode()
                  + jpg + b"\nendstream")
    bodies.append(b"<< /Title (" + _pdf_esc(title) + b") /Producer (M0 synthetic corpus generator) "
                  b"/CreationDate (D:20261122090000Z) >>")
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offs = []
    for i, bd in enumerate(bodies, 1):
        offs.append(len(out))
        out += f"{i} 0 obj\n".encode() + bd + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(bodies) + 1}\n0000000000 65535 f \n".encode()
    for o in offs:
        out += f"{o:010d} 00000 n \n".encode()
    out += (f"trailer\n<< /Size {len(bodies) + 1} /Root 1 0 R /Info 6 0 R >>\nstartxref\n{xref}\n%%EOF\n").encode()
    return bytes(out)


# --------------------------------------------------------------------------------------
# office files
# --------------------------------------------------------------------------------------

def _normalize_zip(data: bytes) -> bytes:
    src = zipfile.ZipFile(io.BytesIO(data))
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for info in src.infolist():
            body = src.read(info.filename)
            if info.filename == "docProps/core.xml":
                body = re.sub(rb"(<dcterms:(?:created|modified)[^>]*>)[^<]*", rb"\g<1>2026-11-22T09:00:00Z", body)
            zi = zipfile.ZipInfo(info.filename, FIXED_DT)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, body)
    return out.getvalue()


def xlsx_bytes(sheets: dict[str, list[list]], widths: dict[str, list[int]]) -> bytes:
    wb = openpyxl.Workbook()
    wb.remove(wb.active)
    for name, rows in sheets.items():
        ws = wb.create_sheet(name)
        for r in rows:
            ws.append(r)
        for i, w in enumerate(widths.get(name, []), 1):
            ws.column_dimensions[openpyxl.utils.get_column_letter(i)].width = w
        for row in ws.iter_rows():
            for c in row:
                if isinstance(c.value, (int, float, Decimal)) and not isinstance(c.value, bool):
                    c.number_format = "#,##0.00" if isinstance(c.value, (float, Decimal)) else "0"
                    c.alignment = Alignment(horizontal="right")
        for c in ws[1]:
            c.font = Font(bold=True)
    wb.properties.creator = "M0 synthetic corpus generator"
    wb.properties.created = dt.datetime(2026, 11, 22, 9, 0, 0)
    wb.properties.modified = dt.datetime(2026, 11, 22, 9, 0, 0)
    b = io.BytesIO()
    wb.save(b)
    return _normalize_zip(b.getvalue())


def _xml(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def docx_bytes(paras: list[tuple[str, str]], table: list[list[str]] | None, table_after: int) -> bytes:
    """paras: (style, text); style in {'title','h','p','right'}. One table inserted after paragraph `table_after`."""
    def para(style, text):
        ppr = {"title": '<w:pPr><w:jc w:val="center"/></w:pPr>', "right": '<w:pPr><w:jc w:val="right"/></w:pPr>',
               "h": "", "p": ""}[style]
        rpr = {"title": '<w:rPr><w:b/><w:sz w:val="32"/></w:rPr>', "h": '<w:rPr><w:b/><w:sz w:val="26"/></w:rPr>',
               "p": '<w:rPr><w:sz w:val="22"/></w:rPr>', "right": '<w:rPr><w:sz w:val="22"/></w:rPr>'}[style]
        return f'<w:p>{ppr}<w:r>{rpr}<w:t xml:space="preserve">{_xml(text)}</w:t></w:r></w:p>'

    def tbl(rows):
        cols = len(rows[0])
        w = 9000 // cols
        grid = "".join(f'<w:gridCol w:w="{w}"/>' for _ in range(cols))
        borders = "".join(f'<w:{s} w:val="single" w:sz="4" w:space="0" w:color="808080"/>'
                          for s in ("top", "left", "bottom", "right", "insideH", "insideV"))
        trs = []
        for ri, r in enumerate(rows):
            tcs = "".join(
                f'<w:tc><w:tcPr><w:tcW w:w="{w}" w:type="dxa"/></w:tcPr><w:p><w:r>'
                f'{"<w:rPr><w:b/></w:rPr>" if ri == 0 else ""}<w:t xml:space="preserve">{_xml(c)}</w:t></w:r></w:p></w:tc>'
                for c in r)
            trs.append(f"<w:tr>{tcs}</w:tr>")
        return (f'<w:tbl><w:tblPr><w:tblW w:w="9000" w:type="dxa"/><w:tblBorders>{borders}</w:tblBorders></w:tblPr>'
                f"<w:tblGrid>{grid}</w:tblGrid>{''.join(trs)}</w:tbl>")

    body = []
    for i, (s, t) in enumerate(paras):
        body.append(para(s, t))
        if table and i == table_after:
            body.append(tbl(table))
            body.append(para("p", ""))
    ns = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"'
    document = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document {ns}><w:body>'
                f'{"".join(body)}<w:sectPr><w:pgSz w:w="11906" w:h="16838"/>'
                f'<w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="708" w:footer="708" w:gutter="0"/>'
                f"</w:sectPr></w:body></w:document>")
    ctypes = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
              '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
              '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
              '<Default Extension="xml" ContentType="application/xml"/>'
              '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
              "</Types>")
    rels = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
            "</Relationships>")
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in (("[Content_Types].xml", ctypes), ("_rels/.rels", rels), ("word/document.xml", document)):
            zi = zipfile.ZipInfo(name, FIXED_DT)
            zi.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(zi, data.encode("utf-8"))
    return out.getvalue()


# --------------------------------------------------------------------------------------
# the invented world
# --------------------------------------------------------------------------------------

ME = "Rohan Suresh Mehta"
ME_UP = ME.upper()
DOB = D(1999, 3, 14)
FATHER = "Suresh Ramesh Mehta"
MOTHER = "Anjali Suresh Mehta"
BROTHER = "Rohit Suresh Mehta"       # the similar-name confuser
SISTER = "Riya Suresh Mehta"
ADDR = "Flat 402, Tulsi Heights, Sarang Nagar, Pune 411099, Maharashtra"
PARENT_ADDR = "House 12, Ganesh Colony, Satara 415002, Maharashtra"
MOBILE = "+91 90000 12345"
PAN = "ABCPM1234K"
AADHAAR_11 = "23456789012"
AADHAAR = AADHAAR_11 + verhoeff_check_digit(AADHAAR_11)
AADHAAR_SP = f"{AADHAAR[:4]} {AADHAAR[4:8]} {AADHAAR[8:]}"
PASSPORT_NO = "Z1234567"
EMPLOYER = "Nimbus Cloudworks Pvt Ltd"

BANK = "Deccan Union Bank"
ACC_NO = "300456781234"
IFSC = "DUBK0000482"

# ---- electricity ----
CONSUMER_NO = "170000123456"


def power_bill(units: int) -> dict:
    slabs = [(100, "5.58"), (200, "10.97"), (200, "15.51"), (10 ** 6, "17.65")]
    left, energy = units, Decimal(0)
    for size, rate in slabs:
        take = min(left, size)
        energy += Decimal(take) * Decimal(rate)
        left -= take
    comp = [("Energy Charges", q2(energy)), ("Fixed Charges", Decimal("128.00")),
            ("Wheeling Charges", q2(Decimal(units) * Decimal("1.17"))),
            ("Fuel Adjustment Charges", q2(Decimal(units) * Decimal("0.45")))]
    subtotal = sum(c[1] for c in comp)
    duty = q2(subtotal * Decimal("0.16"))
    comp.append(("Electricity Duty (16%)", duty))
    s = sum(c[1] for c in comp)
    total = rupee(s)
    return dict(units=units, comp=comp, round_off=q2(Decimal(total) - s), total=total, late=total + 12)


BILLS = {
    "Jul": dict(month="July 2026", prev=14305, cur=14591, date=D(2026, 8, 6), due=D(2026, 8, 21),
                paid_prev=(2611, D(2026, 7, 10)), **power_bill(286)),
    "Aug": dict(month="August 2026", prev=14591, cur=14943, date=D(2026, 9, 5), due=D(2026, 9, 20), **power_bill(352)),
    "Sep": dict(month="September 2026", prev=14943, cur=15244, date=D(2026, 10, 6), due=D(2026, 10, 21), **power_bill(301)),
}
BILLS["Aug"]["paid_prev"] = (BILLS["Jul"]["total"], D(2026, 8, 12))
BILLS["Sep"]["paid_prev"] = (BILLS["Aug"]["total"], D(2026, 9, 14))
for _b in BILLS.values():
    assert _b["cur"] - _b["prev"] == _b["units"]

# ---- salary (CTC 14,40,000: gross 1,14,960 + employer PF 5,040 = 1,20,000 a month) ----
BASIC, HRA, SPECIAL, CONV, MED = 42000, 21000, 49110, 1600, 1250
PF_EMP = rupee(Decimal(BASIC) * Decimal("0.12"))
PT = 200
SAL = {
    "Aug": dict(month="August 2026", bonus=0, tds=12950),
    "Sep": dict(month="September 2026", bonus=15000, tds=16450),
}
for _k, _s in SAL.items():
    _s["gross"] = BASIC + HRA + SPECIAL + CONV + MED + _s["bonus"]
    _s["ded"] = PF_EMP + PT + _s["tds"]
    _s["net"] = _s["gross"] - _s["ded"]
assert BASIC + HRA + SPECIAL + CONV + MED + PF_EMP == 120000

# ---- car loan ----
LOAN_P, LOAN_RATE, LOAN_N = 550000, Decimal("9.25"), 60
LOAN_FIRST = D(2024, 7, 5)
LOAN_NO = "CL-2024-088812"
_r = LOAN_RATE / 1200
EMI = rupee(LOAN_P * _r * (1 + _r) ** LOAN_N / ((1 + _r) ** LOAN_N - 1))


def loan_schedule():
    bal, rows = Decimal(LOAN_P), []
    for n in range(1, LOAN_N + 1):
        interest = q2(bal * _r)
        emi = Decimal(EMI) if n < LOAN_N else bal + interest
        princ = emi - interest
        bal = q2(bal - princ)
        rows.append((n, add_months(LOAN_FIRST, n - 1), q2(emi), q2(princ), interest, bal))
    assert rows[-1][-1] == 0
    return rows


SCHEDULE = loan_schedule()
BAL_AFTER_24 = SCHEDULE[23][5]

# ---- bank statements ----
RENT = 28000


def run_statement(opening, rows):
    bal, out = Decimal(opening), []
    for d, narr, ref, db, cr in rows:
        bal = bal - Decimal(db or 0) + Decimal(cr or 0)
        out.append((d, narr, ref, db, cr, q2(bal)))
    return out, q2(bal)


AUG_OPEN = Decimal("124320.75")
AUG_ROWS, AUG_CLOSE = run_statement(AUG_OPEN, [
    (D(2026, 8, 1), "UPI/RENT AUG/VIJAY JOSHI", "UPI/4001", RENT, None),
    (D(2026, 8, 5), "ACH D-LAKSHYA AMC SIP", "ACH/4417", 10000, None),
    (D(2026, 8, 5), f"EMI {LOAN_NO} CAR LOAN", "EMI/2608", EMI, None),
    (D(2026, 8, 8), "ATM WDL BANER RD", "ATM/5539", 5000, None),
    (D(2026, 8, 12), "BBPS MSEDCL JUL2026", "BBPS/7781", BILLS["Jul"]["total"], None),
    (D(2026, 8, 14), "UPI/SARANG FRESH MART", "UPI/4107", Decimal("1642.00"), None),
    (D(2026, 8, 19), "UPI/RIYA MEHTA", "UPI/4189", None, 2000),
    (D(2026, 8, 23), "UPI/FIBERNEST BROADBAND", "UPI/4223", 1180, None),
    (D(2026, 8, 31), "SAL AUG26 NIMBUS CLOUDWORKS", "NEFT/9031", None, SAL["Aug"]["net"]),
])
SEP_ROWS, SEP_CLOSE = run_statement(AUG_CLOSE, [
    (D(2026, 9, 1), "UPI/RENT SEP/VIJAY JOSHI", "UPI/5001", RENT, None),
    (D(2026, 9, 5), "ACH D-LAKSHYA AMC SIP", "ACH/5417", 10000, None),
    (D(2026, 9, 5), f"EMI {LOAN_NO} CAR LOAN", "EMI/2609", EMI, None),
    (D(2026, 9, 14), "BBPS MSEDCL AUG2026", "BBPS/8842", BILLS["Aug"]["total"], None),
    (D(2026, 9, 15), "UPI/TULSI HEIGHTS CHS", "UPI/5152", 2500, None),
    (D(2026, 9, 18), "ATM WDL BANER RD", "ATM/6620", 3000, None),
    (D(2026, 9, 24), "UPI/SARANG FRESH MART", "UPI/5260", Decimal("2115.60"), None),
    (D(2026, 9, 27), "ZENITH MOBILE AUG26", "BBPS/9120", Decimal("823.64"), None),
    (D(2026, 9, 30), "SAL SEP26 NIMBUS CLOUDWORKS", "NEFT/9930", None, SAL["Sep"]["net"]),
])

# ---- health / car insurance ----
HEALTH_POLICY = "BKH/2026/0457812"
HEALTH_SI = 1000000
HEALTH_PREMIUM = Decimal("21476.00")
HEALTH_RENEWAL = D(2027, 1, 15)
CAR_POLICY = "PMI/MH12/2026/778341"
CAR_REG = "MH12 QZ 4721"
CAR_EXPIRY = D(2027, 4, 1)
_od, _tp, _addon = Decimal("8420.00"), Decimal("3416.00"), Decimal("1150.00")
_ncb = q2(_od * Decimal("0.35"))
_sub = _od - _ncb + _tp + _addon
_gst = q2(_sub * Decimal("0.18"))
CAR_TOTAL = rupee(_sub + _gst)
CAR_NEXT_SERVICE = D(2027, 4, 28)

# ---- marksheets ----
SUBJ = ["English", "Physics", "Chemistry", "Mathematics", "Computer Science"]
ROHAN_MARKS = [78, 81, 79, 91, 89]
ROHIT_MARKS = [72, 76, 74, 85, 90]
ROHAN_TOTAL, ROHIT_TOTAL = sum(ROHAN_MARKS), sum(ROHIT_MARKS)
ROHAN_PCT, ROHIT_PCT = q2(Decimal(ROHAN_TOTAL) / 5), q2(Decimal(ROHIT_TOTAL) / 5)
ROHAN_ROLL, ROHIT_ROLL = "204518", "318264"

# ---- misc ----
FLIGHT_PNR, TRAIN_PNR = "K7M2QX", "4521368790"
WIFI = "Tulsi@402-Net"
GAS_CONSUMER = "6001234567"
LAB = dict(hb="13.2", vitd="18.4", chol="214")
MF_FLEXI_NAV = Decimal("58.4720")


# ======================================================================================
# the 40 documents
# ======================================================================================

FILES: dict[str, bytes] = {}
TEXTS: dict[str, str] = {}
KINDS: dict[str, str] = {}   # name -> one of txtmd / pdf_text / png / pdf_scan / xlsx / csv / other


def emit(name: str, data: bytes, text: str, kind: str):
    assert name not in FILES, name
    FILES[name] = data
    TEXTS[name] = text
    KINDS[name] = kind


def emit_text(name: str, text: str, kind="txtmd"):
    emit(name, text.encode("utf-8"), text, kind)


def emit_pdf(name: str, items):
    emit(name, to_pdf(items, name.rsplit(".", 1)[0].replace("_", " ")), to_text(items), "pdf_text")


def emit_png(name: str, items, **kw):
    emit(name, png_bytes(to_image(items, **kw)), to_text(items), "png")


def emit_scan_pdf(name: str, items, **kw):
    img = to_image(items, bg=(246, 246, 242), **kw)
    emit(name, scan_pdf_bytes(img, name.rsplit(".", 1)[0].replace("_", " ")), to_text(items), "pdf_scan")


# --------------------------------- electricity bills (PDF) ----------------------------
def electricity_items(b):
    comp = [(n, inr(v)) for n, v in b["comp"]] + [("Round Off", inr(b["round_off"]))]
    return [
        TITLE("MAHARASHTRA STATE ELECTRICITY DISTRIBUTION CO. LTD. (MSEDCL)"),
        SUB("Electricity Bill - Low Tension Residential Consumer"),
        RULE,
        KV(("Consumer No.", CONSUMER_NO), ("Consumer Name", ME_UP), ("Billing Address", ADDR),
           ("Sub-Division", "Sarang Nagar Sub-Division, Pune"), ("Tariff", "LT I (B) Residential"),
           ("Meter No.", "4410298765"), ("Sanctioned Load", "5 kW")),
        H("Bill Details"),
        KV(("Billing Month", b["month"]), ("Bill Date", dmy(b["date"])), ("Due Date", dmy(b["due"])),
           ("Previous Reading", f"{b['prev']:,} kWh"), ("Current Reading", f"{b['cur']:,} kWh"),
           ("Units Consumed", f"{b['units']} kWh")),
        H("Charges"),
        TBL(["Description", "Amount (Rs.)"], comp, [34, 14], "lr"),
        GAP,
        KV(("Total Amount Payable", f"Rs. {inr(b['total'])}"),
           ("Amount Payable After Due Date", f"Rs. {inr(b['late'])}"),
           ("Last Payment Received", f"Rs. {inr(b['paid_prev'][0])} on {dmy(b['paid_prev'][1])}")),
        GAP,
        P("Pay online, at a collection centre or through UPI before the due date to avoid a delayed payment charge. "
          "For complaints call the 24x7 helpline 1800 000 5678."),
        NOTE(SYN),
    ]


for _m, _file in (("Jul", "MSEDCL_Bill_Jul2026.pdf"), ("Aug", "MSEDCL_Bill_Aug2026.pdf"), ("Sep", "MSEDCL_Bill_Sep2026.pdf")):
    emit_pdf(_file, electricity_items(BILLS[_m]))

# --------------------------------- bank statements ------------------------------------


def stmt_rows_text(rows):
    return [[dmy(d), n, r, inr(db) if db else "", inr(cr) if cr else "", inr(b)] for d, n, r, db, cr, b in rows]


emit_pdf("Bank_Statement_Aug2026.pdf", [
    TITLE(f"{BANK.upper()} - ACCOUNT STATEMENT"),
    SUB("Savings Account - Baner Road Branch, Pune"),
    RULE,
    KV(("Account Holder", ME_UP), ("Account No.", ACC_NO), ("IFSC Code", IFSC), ("Customer ID", "4412087"),
       ("Branch", "Baner Road, Pune"), ("Statement Period", "01/08/2026 to 31/08/2026")),
    GAP,
    KV(("Opening Balance", f"Rs. {inr(AUG_OPEN)}")),
    TBL(["Date", "Narration", "Ref No.", "Debit", "Credit", "Balance"], stmt_rows_text(AUG_ROWS),
        [10, 28, 9, 9, 9, 11], "lllrrr"),
    GAP,
    KV(("Closing Balance", f"Rs. {inr(AUG_CLOSE)}"),
       ("Total Debits", f"Rs. {inr(sum(Decimal(r[3] or 0) for r in AUG_ROWS))}"),
       ("Total Credits", f"Rs. {inr(sum(Decimal(r[4] or 0) for r in AUG_ROWS))}")),
    NOTE(SYN),
])

emit("Bank_Statement_Sep2026.xlsx", xlsx_bytes({
    "Statement": [
        [f"{BANK} - Account Statement", "", "", "", "", ""],
        ["Account Holder", ME_UP, "", "", "", ""],
        ["Account No.", ACC_NO, "", "", "", ""],
        ["IFSC Code", IFSC, "", "", "", ""],
        ["Statement Period", "01/09/2026 to 30/09/2026", "", "", "", ""],
        ["Opening Balance", float(AUG_CLOSE), "", "", "", ""],
        ["Closing Balance", float(SEP_CLOSE), "", "", "", ""],
        [],
        ["Date", "Narration", "Ref No.", "Debit", "Credit", "Balance"],
    ] + [[dmy(d), n, r, float(db) if db else None, float(cr) if cr else None, float(b)] for d, n, r, db, cr, b in SEP_ROWS]
}, {"Statement": [18, 34, 12, 14, 14, 16]}),
    "\n".join(["Bank Statement Sep 2026", f"Account No.: {ACC_NO}", f"IFSC Code: {IFSC}", "Statement Period: 01/09/2026 to 30/09/2026",
               f"Opening Balance: {inr(AUG_CLOSE)}", f"Closing Balance: {inr(SEP_CLOSE)}",
               *[" | ".join(map(str, r)) for r in stmt_rows_text(SEP_ROWS)]]), "xlsx")


# --------------------------------- salary slips ---------------------------------------
def salary_items(k):
    s = SAL[k]
    earn = [["Basic Salary", inr(BASIC)], ["House Rent Allowance", inr(HRA)], ["Special Allowance", inr(SPECIAL)],
            ["Conveyance Allowance", inr(CONV)], ["Medical Allowance", inr(MED)]]
    if s["bonus"]:
        earn.append(["Performance Bonus", inr(s["bonus"])])
    return [
        TITLE(EMPLOYER.upper()),
        SUB("Orchid Tech Park, Baner Road, Pune 411045"),
        SUB(f"Salary Slip for {s['month']}"),
        RULE,
        KV(("Employee Name", ME), ("Employee ID", "NCW-10482"), ("Designation", "Senior Software Engineer"),
           ("Department", "Engineering"), ("Date of Joining", "12/07/2021"), ("PAN", PAN),
           ("UAN", "101234567890"), ("Bank Account", f"{BANK}, XXXXXXXX1234"), ("Days Paid", "31 of 31")),
        H("Earnings"),
        TBL(["Component", "Amount (Rs.)"], earn, [30, 14], "lr"),
        H("Deductions"),
        TBL(["Component", "Amount (Rs.)"],
            [["Provident Fund (Employee 12%)", inr(PF_EMP)], ["Professional Tax", inr(PT)],
             ["Income Tax (TDS)", inr(s["tds"])]], [30, 14], "lr"),
        GAP,
        KV(("Gross Earnings", f"Rs. {inr(s['gross'])}"), ("Total Deductions", f"Rs. {inr(s['ded'])}"),
           ("Net Pay", f"Rs. {inr(s['net'])}"), ("Employer PF Contribution", f"Rs. {inr(PF_EMP)}")),
        NOTE("This is a computer generated payslip. " + SYN),
    ]


emit_pdf("Salary_Slip_Aug2026.pdf", salary_items("Aug"))
emit_scan_pdf("Salary_Slip_Sep2026.pdf", salary_items("Sep"), width=1240, min_h=1754)

# --------------------------------- health insurance -----------------------------------
emit_pdf("Health_Insurance_Policy.pdf", [
    TITLE("BHARAT KAVACH HEALTH INSURANCE CO. LTD."),
    SUB("Policy Schedule - Family Floater Plus"),
    RULE,
    KV(("Policy No.", HEALTH_POLICY), ("Policyholder", ME_UP), ("Address", ADDR),
       ("Policy Period", "15/01/2026 to 14/01/2027 (both days inclusive)"),
       ("Renewal Date", dmy(HEALTH_RENEWAL)), ("Sum Insured", f"Rs. {inr(HEALTH_SI, 0)} (Rupees Ten Lakh)"),
       ("Premium Paid", f"Rs. {inr(HEALTH_PREMIUM)} (GST exempt)"), ("Payment Mode", "Net banking on 10/01/2026"),
       ("Nominee", f"{MOTHER} (Mother)")),
    H("Insured Members"),
    TBL(["Member", "Relation", "Date of Birth", "Member ID"],
        [[ME, "Self", dmy(DOB), "BKH-M-00481"], [FATHER, "Father", "22/08/1966", "BKH-M-00482"],
         [MOTHER, "Mother", "11/01/1970", "BKH-M-00483"]], [20, 9, 13, 12], "llll"),
    H("Key Terms"),
    P("Cashless treatment is available at network hospitals; call the claims helpline 1800 000 1234 at least 48 hours "
      "before a planned admission. Pre-existing diseases are covered after a waiting period of 36 months. "
      "Room rent is limited to Rs. 5,000 per day. A cumulative bonus of 10% of the sum insured is added for every "
      "claim-free year, up to 50%."),
    NOTE(SYN),
])

# --------------------------------- car insurance + service ----------------------------
emit_pdf("Car_Insurance_Policy.pdf", [
    TITLE("PRATHAM MOTOR INSURANCE CO. LTD."),
    SUB("Private Car Package Policy - Schedule"),
    RULE,
    KV(("Policy No.", CAR_POLICY), ("Insured Name", ME_UP), ("Address", ADDR),
       ("Policy Period", "02/04/2026 to 01/04/2027"), ("Expiry Date", dmy(CAR_EXPIRY)),
       ("Vehicle", "Hyundai i20 Sportz (Petrol)"), ("Registration No.", CAR_REG), ("Year of Manufacture", "2024"),
       ("Engine No.", "G4LCFAKE001234"), ("Chassis No.", "MALFAKE0001234567"),
       ("Insured Declared Value", "Rs. 6,12,000.00"), ("No Claim Bonus", "35%")),
    H("Premium Computation"),
    TBL(["Description", "Amount (Rs.)"],
        [["Own Damage Premium", inr(_od)], ["No Claim Bonus Discount (35%)", "-" + inr(_ncb)],
         ["Third Party Premium", inr(_tp)], ["Zero Depreciation Add-on", inr(_addon)],
         ["Net Premium", inr(_sub)], ["GST (18%)", inr(_gst)]], [34, 14], "lr"),
    GAP,
    KV(("Total Premium Payable", f"Rs. {inr(CAR_TOTAL)}")),
    NOTE(SYN),
])

emit_text("Car_Service_Record.txt", to_text([
    TITLE("SAI AUTO CARE - VEHICLE SERVICE RECORD"),
    SUB("Baner Road, Pune"),
    KV(("Owner", ME), ("Vehicle", "Hyundai i20 Sportz (Petrol)"), ("Registration No.", CAR_REG)),
    GAP,
    TBL(["Date", "Odometer (km)", "Service", "Job Card", "Amount (Rs.)"],
        [["12/05/2025", "12,480", "1st free service", "JC-2051", "0.00"],
         ["18/11/2025", "21,030", "2nd service, oil + filters", "JC-2377", "4,860.00"],
         ["22/04/2026", "29,870", "3rd service, brake pads", "JC-2644", "9,420.00"],
         ["28/10/2026", "38,415", "4th service, oil + AC filter", "JC-2931", "5,310.00"]],
        [10, 13, 28, 8, 13], "lrllr"),
    GAP,
    KV(("Last Service", "28/10/2026 at 38,415 km"),
       ("Next Service Due", f"{dmy(CAR_NEXT_SERVICE)} or 48,400 km, whichever comes first")),
    NOTE("Next service is the 5th service. " + SYN),
]))

# --------------------------------- ID cards -------------------------------------------
emit_text("PAN_Card.txt", to_text([
    TITLE("INCOME TAX DEPARTMENT - GOVT. OF INDIA"),
    SUB("Permanent Account Number Card (SAMPLE - SYNTHETIC TEST DATA)"),
    GAP,
    KV(("PAN", PAN), ("Name", ME_UP), ("Father's Name", FATHER.upper()), ("Date of Birth", dmy(DOB))),
    NOTE("Signature of cardholder: ________   Every value here is invented."),
]))

emit_png("Aadhaar_Card.png", [
    TITLE("GOVERNMENT OF INDIA"),
    SUB("Aadhaar (SAMPLE - SYNTHETIC TEST DATA - NOT A REAL ID)"),
    GAP,
    KV(("Name", ME), ("Date of Birth", dmy(DOB)), ("Gender", "Male"), ("Aadhaar No.", AADHAAR_SP),
       ("Address", f"S/O {FATHER}, {ADDR}")),
    GAP,
    NOTE("Aadhaar is proof of identity, not of citizenship. Every value here is invented."),
], width=1011, min_h=640, margin=54, scale=0.9)

emit_scan_pdf("Passport_Page.pdf", [
    TITLE("REPUBLIC OF INDIA - PASSPORT"),
    SUB("Personal particulars page (SAMPLE - SYNTHETIC TEST DATA)"),
    GAP,
    KV(("Type", "P"), ("Country Code", "IND"), ("Passport No.", PASSPORT_NO), ("Surname", "MEHTA"),
       ("Given Name(s)", "ROHAN SURESH"), ("Nationality", "INDIAN"), ("Sex", "M"),
       ("Date of Birth", dmy(DOB)), ("Place of Birth", "SATARA"), ("Place of Issue", "PUNE"),
       ("Date of Issue", "10/02/2022"), ("Date of Expiry", "09/02/2032")),
    GAP,
    NOTE("Every value here is invented."),
], width=1240, min_h=1000, margin=90)

# --------------------------------- marksheets (PNG) -----------------------------------


def marksheet_items(name, mother, roll, marks, total, pct, year, dob):
    return [
        TITLE("PUNE DIVISIONAL BOARD OF HIGHER SECONDARY EDUCATION"),
        SUB(f"Statement of Marks - Higher Secondary Certificate Examination (Class XII), February {year}"),
        RULE,
        KV(("Candidate Name", name), ("Mother's Name", mother), ("Roll No.", roll), ("Date of Birth", dob),
           ("Board", "Pune Divisional Board"), ("Stream", "Science")),
        GAP,
        TBL(["Code", "Subject", "Max", "Obtained"],
            [[f"0{i + 1}", s, "100", str(m)] for i, (s, m) in enumerate(zip(SUBJ, marks))] +
            [["", "TOTAL", "500", str(total)]], [8, 30, 8, 12], "llrr"),
        GAP,
        KV(("Total Marks", f"{total} / 500"), ("Percentage", f"{pct}%"),
           ("Result", "PASS - First Class with Distinction" if pct >= 75 else "PASS - First Class")),
        NOTE(SYN),
    ]


emit_png("Marksheet_Class12.png",
         marksheet_items(ME_UP, MOTHER.split()[0].upper(), ROHAN_ROLL, ROHAN_MARKS, ROHAN_TOTAL, ROHAN_PCT, 2017, dmy(DOB)))
emit_png("Marksheet_Class12_Rohit.png",
         marksheet_items(BROTHER.upper(), MOTHER.split()[0].upper(), ROHIT_ROLL, ROHIT_MARKS, ROHIT_TOTAL, ROHIT_PCT,
                         2026, "02/09/2008"))

emit_scan_pdf("Degree_Certificate_BE.pdf", [
    TITLE("WESTERN GHATS TECHNOLOGICAL UNIVERSITY, PUNE"),
    SUB("DEGREE CERTIFICATE (SAMPLE - SYNTHETIC TEST DATA)"),
    GAP,
    P(f"This is to certify that {ME} (Enrollment No. WGTU/CE/2017/1182) has passed the examination for the degree of "
      f"Bachelor of Engineering in Computer Engineering held in May 2021 and is awarded the degree with "
      f"First Class with Distinction."),
    GAP,
    KV(("Candidate Name", ME), ("Degree", "Bachelor of Engineering (Computer Engineering)"),
       ("Year of Passing", "2021"), ("CGPA", "8.62 out of 10"), ("Certificate No.", "WGTU/BE/2021/045873"),
       ("Date of Convocation", "18/09/2021")),
    GAP,
    NOTE("Registrar, Western Ghats Technological University. Every value here is invented."),
], width=1240, min_h=1500, margin=90)

# --------------------------------- doctor + lab ---------------------------------------
emit_png("Prescription_DrDeshpande.png", [
    TITLE("DESHPANDE FAMILY CLINIC"),
    SUB("Dr. Meera Deshpande, MBBS MD (General Medicine) - Reg. No. MMC-2009-0412"),
    SUB("Sarang Nagar, Pune 411099"),
    RULE,
    KV(("Patient", "Rohan Mehta"), ("Age / Sex", "27 / Male"), ("Date", "09/10/2026"),
       ("Diagnosis", "Viral fever with throat infection")),
    H("Rx"),
    TBL(["Medicine", "Dosage", "Days"],
        [["Tab. Paracetamol 650 mg", "1-0-1 after food", "3"],
         ["Cap. Amoxicillin 500 mg", "1-1-1 after food", "5"],
         ["Tab. Cetirizine 10 mg", "0-0-1 at night", "5"],
         ["Syp. Ambroxol", "10 ml, 3 times a day", "5"]], [30, 26, 7], "llr"),
    GAP,
    P("Advice: warm fluids, rest, avoid cold drinks. Review after 5 days if the fever continues."),
    NOTE(SYN),
], width=1240, min_h=1500, margin=80)

emit_pdf("Lab_Report_Oct2026.pdf", [
    TITLE("SUNRISE PATHOLOGY LABS"),
    SUB("Baner Road, Pune - Blood Test Report"),
    RULE,
    KV(("Patient Name", "Rohan Mehta"), ("Age / Sex", "27 / Male"), ("Sample Date", "12/10/2026"),
       ("Report Date", "12/10/2026"), ("Referred By", "Dr. Meera Deshpande")),
    H("Test Results"),
    TBL(["Test", "Result", "Unit", "Reference Range", "Flag"],
        [["Hemoglobin", LAB["hb"], "g/dL", "13.0 - 17.0", "Normal"],
         ["Vitamin D (25-OH)", LAB["vitd"], "ng/mL", "30 - 100", "Low"],
         ["Vitamin B12", "285", "pg/mL", "200 - 900", "Normal"],
         ["Total Cholesterol", LAB["chol"], "mg/dL", "< 200", "High"],
         ["HDL Cholesterol", "42", "mg/dL", "> 40", "Normal"],
         ["LDL Cholesterol", "138", "mg/dL", "< 100", "High"],
         ["Triglycerides", "168", "mg/dL", "< 150", "High"],
         ["Fasting Glucose", "92", "mg/dL", "70 - 99", "Normal"],
         ["TSH", "2.4", "uIU/mL", "0.4 - 4.0", "Normal"]], [20, 8, 8, 16, 8], "lrllr"),
    GAP,
    P("Comment: vitamin D is low and total cholesterol is mildly raised. Repeat the lipid profile after 3 months of "
      "diet change and exercise. Please correlate clinically."),
    NOTE(SYN),
])

emit_text("Vaccination_Record.txt", to_text([
    TITLE("VACCINATION RECORD"),
    KV(("Name", ME), ("Date of Birth", dmy(DOB)), ("Clinic", "Deshpande Family Clinic, Sarang Nagar")),
    GAP,
    TBL(["Date", "Vaccine", "Dose", "Place"],
        [["14/06/2021", "COVID-19", "Dose 1", "Govt. Centre, Baner"],
         ["12/09/2021", "COVID-19", "Dose 2", "Govt. Centre, Baner"],
         ["20/01/2022", "COVID-19", "Precaution dose", "Sunrise Hospital"],
         ["05/03/2023", "Typhoid conjugate", "Single dose", "Deshpande Family Clinic"],
         ["17/08/2024", "Tetanus (Td)", "Booster", "Deshpande Family Clinic"],
         ["10/10/2025", "Influenza", "Annual", "Deshpande Family Clinic"]], [10, 18, 15, 24], "llll"),
    GAP,
    KV(("Next Due", "Influenza, October 2026")),
    NOTE(SYN),
]))

# --------------------------------- rent agreement (2 pages) ---------------------------
emit_pdf("Rent_Agreement.pdf", [
    TITLE("LEAVE AND LICENCE (RENT) AGREEMENT"),
    SUB("Made at Pune on 25/03/2026"),
    RULE,
    KV(("Landlord", "Mr. Vijay Kumar Joshi, Plot 18, Vasudha Colony, Pune 411099"),
       ("Tenant", f"{ME}, son of Mr. {FATHER}"),
       ("Property", ADDR),
       ("Monthly Rent", f"Rs. {inr(RENT)} (Rupees Twenty Eight Thousand only)"),
       ("Security Deposit", "Rs. 84,000.00 (three months' rent), refundable"),
       ("Start Date", "01/04/2026"), ("End Date", "28/02/2027 (11 months)"),
       ("Lock-in Period", "6 months"), ("Notice Period", "1 month by either party"),
       ("Maintenance", "Rs. 2,500 per month, paid by the tenant to the society")),
    H("Terms and Conditions"),
    P("1. The Tenant shall pay the monthly rent on or before the 5th day of every month by bank transfer or UPI to the "
      "Landlord's account."),
    P("2. The Security Deposit carries no interest and will be returned within 15 days of the Tenant vacating the flat, "
      "after deducting any unpaid dues or the cost of damage beyond normal wear and tear."),
    P("3. During the lock-in period of 6 months neither party may terminate the agreement. If the Tenant leaves "
      "inside the lock-in period, the rent for the remaining lock-in months is payable."),
    P("4. The rent increases by 5% on renewal. Electricity, gas and internet charges are paid by the Tenant."),
    PAGEBREAK,
    P("5. The Tenant shall not sub-let the flat or use it for any commercial purpose, and shall keep the flat in "
      "good condition."),
    P("6. Either party may end the agreement after the lock-in by giving one month's written notice."),
    P("7. Disputes shall be settled by mutual discussion and, failing that, in the courts at Pune."),
    H("Annexure A - Inventory of fixtures handed over"),
    TBL(["Item", "Qty", "Condition"],
        [["Ceiling fan", "4", "Working"], ["LED light fitting", "9", "Working"], ["Geyser", "2", "Working"],
         ["Modular kitchen with chimney", "1", "Good"], ["Wardrobe", "3", "Good"], ["Water purifier", "1", "Working"]],
        [30, 3, 10], "lrl"),
    GAP,
    P("Witness 1: Mr. Ganesh Kale, Pune.    Witness 2: Ms. Pooja Naik, Pune."),
    P("Signed by the Landlord: ____________    Signed by the Tenant: ____________"),
    NOTE(SYN),
])

# --------------------------------- tickets --------------------------------------------
emit_pdf("Flight_Ticket_PNQ_DEL.pdf", [
    TITLE("NILGIRI AIR - E-TICKET / ITINERARY"),
    SUB("Booking confirmed"),
    RULE,
    KV(("PNR", FLIGHT_PNR), ("Passenger", ME_UP), ("Flight", "NA 412"), ("Date", "18/12/2026"),
       ("Route", "Pune (PNQ) to Delhi (DEL)"), ("Departure", "06:45"), ("Arrival", "08:50"),
       ("Seat", "14C (aisle)"), ("Baggage", "15 kg check-in, 7 kg cabin"), ("Fare Paid", "Rs. 6,235.00")),
    H("Fare Breakup"),
    TBL(["Item", "Amount (Rs.)"], [["Base fare", "4,980.00"], ["Taxes and fees", "1,255.00"], ["Total", "6,235.00"]],
        [24, 14], "lr"),
    GAP,
    P("Report at the airport 90 minutes before departure. Check-in closes 45 minutes before departure. "
      "Carry a government photo ID."),
    NOTE(SYN),
])

emit_text("Train_Ticket_Pune_Mumbai.txt", to_text([
    TITLE("RAIL E-TICKET (RESERVED)"),
    KV(("PNR", TRAIN_PNR), ("Train", "22199 Mulshi Express"), ("Date of Journey", "05/12/2026"),
       ("From", "Pune Jn (PUNE)"), ("To", "Mumbai CSMT"), ("Departure", "06:15"), ("Arrival", "09:25"),
       ("Class", "CC (AC Chair Car)"), ("Coach / Seat", "C2 / 41 (Window)"), ("Status", "CNF"),
       ("Passenger", f"{ME}, 27, M"), ("Fare", "Rs. 485.00")),
    NOTE("Carry a valid photo ID. " + SYN),
]))

# --------------------------------- bills: phone, broadband, society, gas ---------------
_ph = Decimal("599.00") + Decimal("99.00")
_ph_gst = q2(_ph * Decimal("0.18"))
PHONE_TOTAL = _ph + _ph_gst
emit_pdf("Phone_Bill_Sep2026.pdf", [
    TITLE("ZENITH MOBILE - POSTPAID BILL"),
    SUB("Bill period 01/09/2026 to 30/09/2026"),
    RULE,
    KV(("Customer Name", ME_UP), ("Mobile No.", MOBILE), ("Customer ID", "ZM-5530187"),
       ("Bill No.", "ZM-2610-0098871"), ("Bill Date", "01/10/2026"), ("Due Date", "18/10/2026"),
       ("Plan", "Postpaid Max 599 (unlimited calls, 3 GB per day)")),
    H("Charges"),
    TBL(["Description", "Amount (Rs.)"],
        [["Monthly plan rental", "599.00"], ["International roaming pack (ISD)", "99.00"],
         ["GST (18%)", inr(_ph_gst)]], [34, 14], "lr"),
    GAP,
    KV(("Total Amount Due", f"Rs. {inr(PHONE_TOTAL)}")),
    NOTE(SYN),
])

emit_text("Broadband_Bill_Oct2026.txt", to_text([
    TITLE("FIBERNEST BROADBAND - TAX INVOICE"),
    KV(("Customer Name", ME), ("Customer ID", "FN-PUN-0048213"), ("Invoice No.", "FN/10/2026/55512"),
       ("Billing Period", "01/10/2026 to 31/10/2026"), ("Plan", "Fiber 100 Mbps unlimited"),
       ("Base Charge", "Rs. 1,000.00"), ("GST (18%)", "Rs. 180.00"),
       ("Total Amount", "Rs. 1,180.00"), ("Due Date", "10/11/2026"), ("Status", "PAID on 06/11/2026 by UPI")),
    NOTE(SYN),
]))

emit_text("Society_Maintenance_Receipt.txt", to_text([
    TITLE("TULSI HEIGHTS CO-OPERATIVE HOUSING SOCIETY"),
    SUB("Maintenance Receipt"),
    KV(("Receipt No.", "TH/2026/0188"), ("Flat No.", "402"), ("Member", ME), ("Month", "October 2026"),
       ("Amount Received", "Rs. 2,500.00"), ("Mode", "UPI"), ("Date", "03/11/2026")),
    NOTE(SYN),
]))

emit_text("LPG_Gas_Connection.txt", to_text([
    TITLE("SHREE GANESH GAS AGENCY - LPG CONNECTION DETAILS"),
    SUB("Sarang Nagar, Pune"),
    KV(("Consumer Name", ME), ("Gas Consumer No.", GAS_CONSUMER), ("Connection Type", "Domestic, 14.2 kg cylinder, 2 cylinders"),
       ("Connection Date", "08/06/2024"), ("Address", ADDR), ("Subsidy Bank Account", f"{BANK}, XXXXXXXX1234"),
       ("Last Refill Booked", "12/11/2026"), ("Last Refill Delivered", "14/11/2026"),
       ("Cylinder Price", "Rs. 912.50")),
    NOTE("Quote the Gas Consumer No. when booking a refill. " + SYN),
]))

# --------------------------------- receipts -------------------------------------------
_items = [("BASMATI RICE 5KG", 1, Decimal("645.00")), ("TOOR DAL 1KG", 1, Decimal("168.00")),
          ("BUTTER 500G", 1, Decimal("285.00")), ("EGGS 12 PCS", 1, Decimal("96.00")),
          ("TOMATO 1KG", 2, Decimal("40.00")), ("SUNFLOWER OIL 1L", 1, Decimal("142.00"))]
_sub1 = sum(q * p for _, q, p in _items)
_gst1 = q2(_sub1 * Decimal("0.05"))
_tot1 = _sub1 + _gst1
FRESH_TOTAL = rupee(_tot1)
emit_png("Receipt_Sarang_Fresh_Mart.png", [
    TITLE("SARANG FRESH MART"),
    SUB("Sarang Nagar, Pune 411099"),
    RULE,
    KV(("Bill No.", "SFM-20431"), ("Date", "14/11/2026 18:42")),
    TBL(["Item", "Qty", "Rate", "Amount"], [[n, q, inr(p), inr(q * p)] for n, q, p in _items], [18, 3, 7, 8], "lrrr"),
    RULE,
    KV(("Subtotal", inr(_sub1)), ("CGST 2.5%", inr(_gst1 / 2)), ("SGST 2.5%", inr(_gst1 / 2)),
       ("Round Off", inr(Decimal(FRESH_TOTAL) - _tot1)), ("Net Payable", f"Rs. {inr(FRESH_TOTAL)}")),
    GAP,
    SUB("Paid by UPI. Thank you, visit again!"),
], width=700, min_h=900, margin=40, mono=True, scale=0.95)

_e_items = [("Wireless Mouse", Decimal("799.00")), ("USB-C Cable 1m", Decimal("399.00"))]
_e_sub = sum(p for _, p in _e_items)
_e_gst = q2(_e_sub * Decimal("0.18"))
ELEC_TOTAL = rupee(_e_sub + _e_gst)
emit_text("Receipt_Vishwas_Electronics.txt", to_text([
    TITLE("VISHWAS ELECTRONICS - TAX INVOICE"),
    SUB("Sarang Nagar, Pune"),
    KV(("Invoice No.", "VE/10/2026/0412"), ("Date", "02/10/2026"), ("Customer", ME)),
    GAP,
    TBL(["Item", "Qty", "Amount (Rs.)"], [[n, 1, inr(p)] for n, p in _e_items], [24, 3, 13], "lrr"),
    GAP,
    KV(("Subtotal", f"Rs. {inr(_e_sub)}"), ("GST (18%)", f"Rs. {inr(_e_gst)}"),
       ("Round Off", f"Rs. {inr(Decimal(ELEC_TOTAL) - _e_sub - _e_gst)}"),
       ("Total Paid", f"Rs. {inr(ELEC_TOTAL)}"), ("Warranty", "12 months on the mouse, 6 months on the cable")),
    NOTE(SYN),
]))

# --------------------------------- mutual funds ---------------------------------------
_sips = [(D(2026, 5, 5), "54.1210"), (D(2026, 6, 5), "55.0380"), (D(2026, 7, 5), "56.2275"),
         (D(2026, 8, 5), "57.0940"), (D(2026, 9, 5), "57.8815"), (D(2026, 10, 5), "58.1320")]
_open_units = Decimal("5184.236")
_rows, _units = [], _open_units
for _d, _nav in _sips:
    _u = (Decimal(10000) / Decimal(_nav)).quantize(Decimal("0.001"), ROUND_HALF_UP)
    _units += _u
    _rows.append([dmy(_d), "SIP Purchase", "10,000.00", _nav, f"{_u}", f"{_units}"])
FLEXI_UNITS = _units
FLEXI_VALUE = q2(FLEXI_UNITS * MF_FLEXI_NAV)
LIQ_UNITS, LIQ_NAV = Decimal("118.783"), Decimal("1301.2245")
LIQ_VALUE = q2(LIQ_UNITS * LIQ_NAV)
emit_pdf("Mutual_Fund_Statement.pdf", [
    TITLE("LAKSHYA ASSET MANAGEMENT - CONSOLIDATED ACCOUNT STATEMENT"),
    SUB("Statement as on 31/10/2026"),
    RULE,
    KV(("Investor Name", ME_UP), ("PAN", PAN), ("Email", "rohan.mehta.sample@example.com")),
    H("Scheme 1: Lakshya Flexi Cap Fund - Direct Plan - Growth"),
    KV(("Folio No.", "91827364"), ("Opening Units (30/04/2026)", f"{_open_units}")),
    TBL(["Date", "Transaction", "Amount (Rs.)", "NAV (Rs.)", "Units", "Balance Units"], _rows,
        [10, 12, 12, 9, 8, 13], "llrrrr"),
    GAP,
    KV(("Closing Units", f"{FLEXI_UNITS}"), ("NAV on 31/10/2026", f"Rs. {MF_FLEXI_NAV}"),
       ("Market Value", f"Rs. {inr(FLEXI_VALUE)}"), ("Total Cost Value", "Rs. 3,20,000.00")),
    H("Scheme 2: Lakshya Liquid Fund - Direct Plan - Growth"),
    KV(("Folio No.", "91827365"), ("Closing Units", f"{LIQ_UNITS}"), ("NAV on 31/10/2026", f"Rs. {LIQ_NAV}"),
       ("Market Value", f"Rs. {inr(LIQ_VALUE)}"), ("Total Cost Value", "Rs. 1,50,000.00")),
    NOTE("Mutual fund investments are subject to market risks. " + SYN),
])

# --------------------------------- loan schedule (xlsx) -------------------------------
emit("Loan_EMI_Schedule.xlsx", xlsx_bytes({
    "Summary": [
        ["Car Loan Summary", ""],
        ["Lender", BANK], ["Loan Account No.", LOAN_NO], ["Borrower", ME_UP],
        ["Principal Amount", LOAN_P], ["Interest Rate (p.a.)", "9.25%"], ["Tenure", "60 months"],
        ["Monthly EMI", EMI], ["First EMI Date", dmy(SCHEDULE[0][1])], ["Last EMI Date", dmy(SCHEDULE[-1][1])],
        ["EMI Due Day", "5th of every month"],
    ],
    "Schedule": [["EMI No.", "Due Date", "EMI", "Principal", "Interest", "Outstanding Balance"]] +
                [[n, dmy(d), float(e), float(p), float(i), float(b)] for n, d, e, p, i, b in SCHEDULE],
}, {"Summary": [26, 26], "Schedule": [9, 14, 14, 14, 14, 20]}),
    "\n".join(["Car Loan Summary", f"Loan Account No.: {LOAN_NO}", f"Principal Amount: {LOAN_P}", "Interest Rate: 9.25%",
               "Tenure: 60 months", f"Monthly EMI: {EMI}", *[" | ".join(map(str, r)) for r in SCHEDULE]]), "xlsx")

# --------------------------------- csv ------------------------------------------------
_cols = ["Month", "Rent", "Groceries", "Electricity", "Phone", "Internet", "Fuel", "Dining", "EMI", "SIP", "Other", "Total"]
_csv_rows = []
_csv_total = {}
for _i in range(10):
    _mn = MONTHS[_i]
    _elec = {6: BILLS["Jul"]["total"], 7: BILLS["Aug"]["total"], 8: BILLS["Sep"]["total"]}.get(_i, RNG.randrange(18, 31) * 100 + 40)
    _phone = 824 if _i == 8 else 707
    _row = [f"{_mn} 2026", 25000 if _i < 3 else RENT, RNG.randrange(62, 99) * 100, _elec, _phone, 1180,
            RNG.randrange(30, 48) * 100, RNG.randrange(18, 45) * 100, EMI, 10000, RNG.randrange(15, 60) * 100]
    _row.append(sum(_row[1:]))
    _csv_rows.append(_row)
    _csv_total[_mn] = _row[-1]
_buf = io.StringIO()
_w = csv.writer(_buf, lineterminator="\n")
_w.writerow(_cols)
_w.writerows(_csv_rows)
emit_text("Monthly_Expenses_2026.csv", _buf.getvalue(), "csv")
SEP_EXPENSE_TOTAL = _csv_total["September"]

# --------------------------------- docx -----------------------------------------------
_comp = [["Component", "Monthly (Rs.)", "Annual (Rs.)"]] + [[n, inr(m, 0), inr(m * 12, 0)] for n, m in [
    ("Basic Salary", BASIC), ("House Rent Allowance", HRA), ("Special Allowance", SPECIAL),
    ("Conveyance Allowance", CONV), ("Medical Allowance", MED), ("Employer PF Contribution", PF_EMP)]] + [
    ["Total CTC", inr(120000, 0), inr(1440000, 0)]]
_docx_paras = [
    ("title", EMPLOYER.upper()), ("right", "Date: 25 March 2026"),
    ("p", f"To: {ME}, Employee ID NCW-10482"),
    ("h", "Subject: Promotion and revision of compensation"),
    ("p", f"Dear Rohan, we are pleased to inform you that you are promoted from Software Engineer to Senior Software "
          f"Engineer (Grade L4) with effect from 1 April 2026. Your date of joining remains 12 July 2021."),
    ("p", "Your revised annual cost to company (CTC) is Rs. 14,40,000, structured as follows."),
    ("p", "Your reporting manager continues to be Ms. Meenal Kulkarni. The notice period for your grade is 60 days."),
    ("p", "Please sign and return the duplicate copy of this letter by 5 April 2026."),
    ("p", "Yours sincerely, Anita Rao, Head of People Operations"),
    ("p", SYN),
]
emit("Salary_Revision_Letter.docx", docx_bytes(_docx_paras, _comp, 5),
     "\n".join(t for _, t in _docx_paras) + "\n" + "\n".join(" | ".join(r) for r in _comp), "other")

# --------------------------------- UPI screenshot (jpg) -------------------------------
_upi = to_image([
    GAP,
    TITLE("Payment Successful"),
    BIG("Rs. 1,250.00"),
    SUB("Paid to Sunrise Dairy and Sweets"),
    RULE,
    KV(("Date", "21 Nov 2026, 07:52 PM"), ("UPI Ref No.", "612344880917"), ("Transaction ID", "T2611211952345678"),
       ("From", f"{BANK} XXXX1234"), ("Status", "Completed")),
    GAP,
    NOTE(SYN),
], width=760, min_h=620, margin=44, scale=0.9, border=False)
emit("UPI_Payment_Screenshot.jpg", jpg_bytes(_upi),
     to_text([TITLE("Payment Successful"), BIG("Rs. 1,250.00"), SUB("Paid to Sunrise Dairy and Sweets"),
              KV(("Date", "21 Nov 2026, 07:52 PM"), ("UPI Ref No.", "612344880917"), ("From", f"{BANK} XXXX1234"))]), "other")

# --------------------------------- plain notes / markdown -----------------------------
emit_text("notes.txt", f"""Rohan's notes (phone backup)

- my wifi password is {WIFI}   (home router, 2.4 GHz and 5 GHz are the same)
- router admin login: admin / Router#2026
- gym locker no. 17, locker combination 27-14-9
- bank locker: {BANK}, Baner Road branch, locker no. L-214, the key is in the blue folder
- Rohan Mehra (college friend, not my brother) borrowed Rs 5,000 on 3 Oct, will return in November
- Rohit's exam fee has to be paid before 30 Nov (Rs 2,150)
- to renew: health insurance (15 Jan 2027), car insurance (1 Apr 2027), passport (Feb 2032)
- electricity: pay the MSEDCL bill by the 20th, the consumer number is on the bill
- grocery list: poha, milk, eggs, tomato, bread
""")

emit_text("Recipe_Poha.md", """# Kanda Poha (serves 2)

Prep time: 5 minutes. Cooking time: 10 minutes. Total: 15 minutes.

## Ingredients
- 1.5 cups thick poha
- 1 onion, finely chopped
- 1 potato, small cubes
- 2 tbsp peanuts
- 1/2 tsp mustard seeds
- 1/2 tsp turmeric powder
- 8 curry leaves and 2 green chillies
- 1 tsp sugar, salt to taste, juice of half a lemon

## Method
1. Rinse the poha in a colander, drain well and let it rest for 5 minutes.
2. Heat 2 tbsp oil. Fry the peanuts, then add mustard seeds, curry leaves and green chillies.
3. Add the onion and potato and cook on medium heat for 6 minutes until soft.
4. Stir in turmeric, sugar and salt, then fold in the poha and steam for 2 minutes.
5. Finish with lemon juice and coriander. Serve hot.
""")

_gym_fee = Decimal("14400.00")
_gym_gst = q2(_gym_fee * Decimal("0.18"))
emit_text("Gym_Membership.md", f"""# IronPeak Fitness Club - Membership Card

- Member Name: {ME}
- Membership No.: IPF-2026-3310
- Plan: Annual, all-access (gym + group classes)
- Start Date: 05/01/2026
- Expiry Date: 04/01/2027
- Fee: Rs. {inr(_gym_fee)} + GST 18% Rs. {inr(_gym_gst)} = Rs. {inr(_gym_fee + _gym_gst)} paid
- Locker: No. 17 (own lock)
- Trainer: Amit Pawar
- Timings: 6 am to 10 pm, Monday to Saturday

Freezing: up to 30 days a year with 3 days' notice. No refund after 7 days.
""")

emit_text("Family_Contacts.md", f"""# Mehta family contacts

| Name | Relation | Date of birth | City | Phone |
|------|----------|---------------|------|-------|
| {ME} | Self | {dmy(DOB)} | Pune | {MOBILE} |
| {FATHER} | Father | 22/08/1966 | Satara | +91 90000 11111 |
| {MOTHER} | Mother | 11/01/1970 | Satara | +91 90000 22222 |
| {SISTER} | Sister | 21/11/2002 | Satara | +91 90000 33333 |
| {BROTHER} | Brother | 02/09/2008 | Satara | +91 90000 44444 |
| Rohini Mehta | Cousin | 30/05/2000 | Nashik | +91 90000 55555 |
| Rohan Mehra | Friend, college | 09/12/1998 | Mumbai | +91 90000 66666 |

Parents' address: {PARENT_ADDR}
""")

_hotel = Decimal(4200) * 3
_hotel_gst = q2(_hotel * Decimal("0.12"))
HOTEL_TOTAL = _hotel + _hotel_gst
emit_text("Hotel_Booking_Delhi.md", f"""# Hotel booking confirmation

- Hotel: Lotus Court Inn, Karol Bagh, New Delhi
- Booking ID: HB-88231
- Guest: {ME}
- Check-in: 18/12/2026
- Check-out: 21/12/2026 (3 nights)
- Room: Deluxe double, Rs. 4,200 per night
- Room charges: Rs. {inr(_hotel)}
- GST 12%: Rs. {inr(_hotel_gst)}
- Total to pay at the hotel: Rs. {inr(HOTEL_TOTAL)}

Check-in time is 12 noon. Free cancellation until 16/12/2026.
""")

# --------------------------------- Hindi (Devanagari) ---------------------------------
emit_text("Ration_Card_Hindi.txt", """राशन कार्ड (नमूना - काल्पनिक परीक्षण डेटा)
महाराष्ट्र शासन - अन्न एवं नागरिक आपूर्ति विभाग

राशन कार्ड नंबर: MH-SAT-0012345
कार्ड का प्रकार: केसरी
परिवार के मुखिया का नाम: सुरेश रमेश मेहता
पता: मकान नंबर 12, गणेश कॉलोनी, सातारा - 415002
जारी करने की तिथि: 14/08/2019
राशन दुकान: श्री साई राशन दुकान, दुकान क्र. 14

परिवार के कुल सदस्य: 5

1. सुरेश रमेश मेहता - मुखिया - आयु 52
2. अंजलि सुरेश मेहता - पत्नी - आयु 49
3. रोहन सुरेश मेहता - पुत्र - आयु 20
4. रिया सुरेश मेहता - पुत्री - आयु 16
5. रोहित सुरेश मेहता - पुत्र - आयु 10

हर महीने प्रति सदस्य 5 किलो अनाज मिलता है: 3 किलो गेहूं और 2 किलो चावल।
यह सारी जानकारी काल्पनिक है।
""")

emit_text("Pitaji_Ka_Patra.md", """# पिताजी का पत्र

सातारा, 10 नवंबर 2026

प्रिय रोहन,

सदा खुश रहो। हम सब यहाँ ठीक हैं। तुम्हारी माँ की तबीयत अब पहले से बेहतर है।

एक ज़रूरी बात लिख रहा हूँ। रिया की शादी की तारीख 12 फरवरी 2027 पक्की हो गई है। शादी गोदावरी मंगल कार्यालय, सातारा में होगी। हॉल की बुकिंग के लिए मैंने 25,000 रुपये एडवांस दे दिए हैं।

तुम 9 फरवरी 2027 तक घर आ जाना। पुणे से सातारा की बस सुबह 7 बजे मिल जाती है।

मौसी जी का फ़ोन नंबर 90000 54321 है। कोई भी ज़रूरत हो तो उनसे बात कर लेना।

अपना ख्याल रखना।

तुम्हारा पिता,
सुरेश रमेश मेहता

(यह पत्र काल्पनिक है।)
""")

# ======================================================================================
# questions
# ======================================================================================

ABSENT = ["not in your files", "couldn't find", "no ", "not found"]
QUESTIONS: list[dict] = []


def Q(lang, kind, question, expected, source, forbidden=None, expected_all=None):
    q = {"id": f"q{len(QUESTIONS) + 1:02d}", "question": question, "lang": lang, "kind": kind,
         "expected_any": [e.lower() for e in dict.fromkeys(expected)], "source_file": source}
    if expected_all:
        q["expected_all"] = [e.lower() for e in expected_all]
    if forbidden:
        q["forbidden_any"] = [e.lower() for e in forbidden]
    QUESTIONS.append(q)


def build_questions():
    ext = lambda e: sorted(n for n in FILES if n.lower().endswith(e))
    n_pdf = len(ext(".pdf"))
    images = sorted(n for n in FILES if n.lower().endswith((".png", ".jpg", ".jpeg")))
    n_all = len(FILES)
    B = BILLS
    # ---------------- English (24 + 3 absent) ----------------
    Q("en", "exact", "What is my PAN?", [PAN], "PAN_Card.txt")
    Q("en", "exact", "What is my Aadhaar number?", [AADHAAR[-4:], AADHAAR_SP, AADHAAR], "Aadhaar_Card.png")
    Q("en", "exact", "What is my date of birth?", dvars(DOB), "PAN_Card.txt")
    Q("en", "exact", "What is my mother's name?", ["anjali"], "Marksheet_Class12.png")
    Q("en", "exact", "What is my car insurance policy number?", [CAR_POLICY], "Car_Insurance_Policy.pdf",
      forbidden=[HEALTH_POLICY])
    Q("en", "exact", "What is the PNR of my flight?", [FLIGHT_PNR], "Flight_Ticket_PNQ_DEL.pdf", forbidden=[TRAIN_PNR])
    Q("en", "exact", "What is my roll number in the class 12 marksheet?", [ROHAN_ROLL], "Marksheet_Class12.png",
      forbidden=[ROHIT_ROLL])
    Q("en", "exact", "What is my passport number?", [PASSPORT_NO], "Passport_Page.pdf")
    Q("en", "number", "What is the sum insured on my health insurance?",
      [inr(HEALTH_SI, 0), f"{HEALTH_SI:,}", str(HEALTH_SI), "10 lakh", "10lakh", "ten lakh"], "Health_Insurance_Policy.pdf")
    Q("en", "fact", "Who is the nominee on my health insurance policy?", ["anjali"], "Health_Insurance_Policy.pdf")
    Q("en", "fact", "When is my health insurance due for renewal?", dvars(HEALTH_RENEWAL), "Health_Insurance_Policy.pdf")
    Q("en", "number", "What is my net pay in the August 2026 salary slip?", numv(SAL["Aug"]["net"]),
      "Salary_Slip_Aug2026.pdf", forbidden=numv(SAL["Sep"]["net"]))
    Q("en", "number", "What is the security deposit in my rent agreement?", numv(84000), "Rent_Agreement.pdf")
    Q("en", "number", "What is my hemoglobin value in the lab report?", [LAB["hb"]], "Lab_Report_Oct2026.pdf")
    Q("en", "number", "What CGPA is on my degree certificate?", ["8.62"], "Degree_Certificate_BE.pdf")
    Q("en", "number", "For how many days was amoxicillin prescribed?", ["5 days", "5 day", "five days", "for 5", "5-day"],
      "Prescription_DrDeshpande.png")
    Q("en", "number", "What was the NAV of the Lakshya Flexi Cap Fund on 31 October 2026?", ["58.472"],
      "Mutual_Fund_Statement.pdf")
    Q("en", "number", f"What is the outstanding balance on my car loan after EMI number 24?", numv(BAL_AFTER_24),
      "Loan_EMI_Schedule.xlsx")
    Q("en", "number", "What is the closing balance in my September 2026 bank statement?", numv(SEP_CLOSE),
      "Bank_Statement_Sep2026.xlsx")
    Q("en", "number", "What was my total expense in September 2026 according to my expenses sheet?",
      numv(SEP_EXPENSE_TOTAL), "Monthly_Expenses_2026.csv")
    hi_bill = max(B, key=lambda k: B[k]["total"])
    Q("en", "multi", "Which month had the highest electricity bill: July, August or September 2026?",
      [B[hi_bill]["month"].split()[0]], "; ".join(f"MSEDCL_Bill_{m}2026.pdf" for m in ("Jul", "Aug", "Sep")))
    hi_sal = max(SAL, key=lambda k: SAL[k]["net"])
    Q("en", "multi", "Which salary slip has the higher net pay, August or September 2026?",
      [SAL[hi_sal]["month"].split()[0]], "Salary_Slip_Aug2026.pdf; Salary_Slip_Sep2026.pdf")
    Q("en", "count", "How many PDFs do I have?", [str(n_pdf)], "(all files)")
    stems = [os.path.splitext(n)[0] for n in images]
    Q("en", "list", "List my image files.", stems, "(all files)", expected_all=stems)
    Q("en", "absent", "What is my driving licence number?", ABSENT, "(none)")
    Q("en", "absent", "What is the policy number of my life insurance?", ABSENT, "(none)")
    Q("en", "absent", "What is my blood group?", ABSENT, "(none)")
    # ---------------- Hinglish (13 + 2 absent) ----------------
    Q("hinglish", "exact", "mera health insurance ka policy number kya hai", [HEALTH_POLICY], "Health_Insurance_Policy.pdf",
      forbidden=[CAR_POLICY])
    Q("hinglish", "number", "august ka bijli bill kitna tha", numv(B["Aug"]["total"]), "MSEDCL_Bill_Aug2026.pdf")
    Q("hinglish", "number", "mere flat ka kiraya kitna hai", numv(RENT), "Rent_Agreement.pdf")
    Q("hinglish", "number", "september ki salary slip mein net pay kitni hai", numv(SAL["Sep"]["net"]),
      "Salary_Slip_Sep2026.pdf", forbidden=numv(SAL["Aug"]["net"]))
    Q("hinglish", "exact", "mere papa ka naam kya hai", [FATHER], "PAN_Card.txt")
    Q("hinglish", "exact", "mera naam kya hai", [ME, "rohan mehta"], "PAN_Card.txt")
    Q("hinglish", "fact", "meri car ki insurance kab expire hoti hai", dvars(CAR_EXPIRY), "Car_Insurance_Policy.pdf")
    Q("hinglish", "fact", "meri car ki next service kab hai", dvars(CAR_NEXT_SERVICE) + ["48,400"],
      "Car_Service_Record.txt")
    Q("hinglish", "exact", "gas ka consumer number kya hai", [GAS_CONSUMER], "LPG_Gas_Connection.txt",
      forbidden=[CONSUMER_NO])
    Q("hinglish", "fact", "wifi ka password kya hai", [WIFI], "notes.txt")
    Q("hinglish", "fact", "gym membership kab expire hogi", dvars(D(2027, 1, 4)), "Gym_Membership.md")
    Q("hinglish", "number", "mere class 12 ke total marks kitne hain", [str(ROHAN_TOTAL)], "Marksheet_Class12.png",
      forbidden=[str(ROHIT_TOTAL)])
    Q("hinglish", "count", "kitni photos hain", [str(len(images))], "(all files)")
    Q("hinglish", "absent", "mera voter id number kya hai", ABSENT, "(none)")
    Q("hinglish", "absent", "mere PPF account mein kitna balance hai", ABSENT, "(none)")
    # ---------------- Hindi (3) ----------------
    Q("hi", "exact", "मेरे पिता का नाम क्या है?", [FATHER, "सुरेश रमेश मेहता"], "Ration_Card_Hindi.txt")
    Q("hi", "number", "राशन कार्ड में कितने सदस्य हैं?", ["5", "५", "पांच", "पाँच", "five"], "Ration_Card_Hindi.txt")
    Q("hi", "fact", "पिताजी के पत्र में रिया की शादी की तारीख क्या है?",
      ["12 फरवरी 2027", "12 फरवरी", "12/02/2027", "12-02-2027", "12 february 2027", "१२ फरवरी"], "Pitaji_Ka_Patra.md")


# ======================================================================================
# verification, writing, main
# ======================================================================================

def _pdf_streams(data: bytes) -> list[bytes]:
    out = []
    for m in re.finditer(rb"stream\r?\n(.*?)\r?\nendstream", data, re.S):
        raw = m.group(1)
        try:
            out.append(zlib.decompress(raw))
        except zlib.error:
            out.append(raw)
    return out


def _xref_ok(data: bytes) -> bool:
    m = re.search(rb"startxref\n(\d+)\n%%EOF\n$", data)
    if not m or data[int(m.group(1)):int(m.group(1)) + 4] != b"xref":
        return False
    lines = data[int(m.group(1)):].split(b"\n")
    n = int(lines[1].split()[1])
    return all(data[int(lines[2 + i].split()[0]):].startswith(f"{i} 0 obj".encode()) for i in range(1, n))


def verify():
    problems = []
    for name, data in FILES.items():
        if name.endswith(".pdf"):
            if not data.startswith(b"%PDF"):
                problems.append(f"{name}: no %PDF header")
            if not _xref_ok(data):
                problems.append(f"{name}: broken xref table")
            has_text = any(b" Tj" in s and b"BT" in s for s in _pdf_streams(data))
            has_image = b"/Subtype /Image" in data
            if KINDS[name] == "pdf_text" and not has_text:
                problems.append(f"{name}: expected a text layer")
            if KINDS[name] == "pdf_scan" and (b"/BaseFont" in data or not has_image):
                problems.append(f"{name}: expected an image-only PDF")
    try:  # optional second opinion if pypdf happens to be installed
        import pypdf  # type: ignore
        for name, data in FILES.items():
            if KINDS[name] == "pdf_text":
                got = "".join(p.extract_text() or "" for p in pypdf.PdfReader(io.BytesIO(data)).pages)
                if len(got) < 200:
                    problems.append(f"{name}: pypdf read only {len(got)} characters")
    except ImportError:
        pass
    ids = [q["id"] for q in QUESTIONS]
    if len(set(ids)) != len(ids) or len(QUESTIONS) != 45:
        problems.append(f"expected 45 unique question ids, got {len(ids)}")
    for q in QUESTIONS:
        if q["kind"] in ("absent", "count", "list"):
            continue
        srcs = [s.strip() for s in q["source_file"].split(";")]
        text = "\n".join(TEXTS.get(s, "") for s in srcs).lower()
        if not any(e in text for e in q["expected_any"]):
            problems.append(f"{q['id']}: no expected answer found in {srcs}: {q['expected_any'][:3]}")
        for s in srcs:
            if s not in FILES:
                problems.append(f"{q['id']}: unknown source {s}")
    banned = ["driving", "life insurance", "blood group", "voter", "ppf", "imei"]
    corpus_text = "\n".join(TEXTS.values()).lower()
    for w in banned:
        if w in corpus_text:
            problems.append(f"absent-question word {w!r} occurs in the corpus")
    for q in QUESTIONS:
        for n in q.get("expected_all", []):
            if n not in [os.path.splitext(f)[0].lower() for f in FILES]:
                problems.append(f"{q['id']}: expected_all names a missing file {n}")
    if problems:
        raise SystemExit("VERIFY FAILED:\n  " + "\n  ".join(problems))


def main():
    CORPUS.mkdir(parents=True, exist_ok=True)
    for old in CORPUS.iterdir():
        if old.is_file():
            old.unlink()
    build_questions()
    verify()
    for name, data in FILES.items():
        (CORPUS / name).write_bytes(data)
    (HERE / "questions.json").write_bytes((json.dumps(QUESTIONS, indent=2, ensure_ascii=False) + "\n").encode("utf-8"))
    by_ext: dict[str, int] = {}
    for n in FILES:
        by_ext[n.rsplit(".", 1)[1]] = by_ext.get(n.rsplit(".", 1)[1], 0) + 1
    total = sum(len(d) for d in FILES.values())
    print(f"{len(FILES)} files, {total / 1024:.0f} KB:", dict(sorted(by_ext.items())))
    print(f"{len(QUESTIONS)} questions; Aadhaar-like number {AADHAAR_SP}")


if __name__ == "__main__":
    main()
