"""One-off patch (2026-11-27): answer "when does X expire" by copying the printed expiry date.
Run from the repository root: python -I scripts/patch_expiry_family.py
"""
from pathlib import Path


def patch(path, pairs):
    p = Path(path)
    s = p.read_bytes().decode("utf-8")
    nl = "\r\n" if "\r\n" in s else "\n"
    for a, b in pairs:
        a, b = a.replace("\n", nl), b.replace("\n", nl)
        assert s.count(a) == 1, (path, a[:70])
        s = s.replace(a, b)
    p.write_bytes(s.encode("utf-8"))
    print("patched", path)


patch("intelligence/src/main/java/app/m0/intelligence/engine/LabelledValues.kt", [
    ("""        Family("LICENCE NO", setOf("licence", "license", "dl"), listOf("licence number", "license number", "licence no", "license no", "dl no"))
    )""",
     """        Family("LICENCE NO", setOf("licence", "license", "dl"), listOf("licence number", "license number", "licence no", "license no", "dl no")),
        // "When does my car insurance expire?" was answered by the model with another policy's date,
        // and "When does my PUC certificate expire?" with a degree certificate's (emulator,
        // 2026-11-27), although each file prints its own "Expiry Date" / "Valid Till". Last in the
        // list, so "certificate number" still reaches CERTIFICATE NO first.
        Family(
            "EXPIRY DATE",
            setOf("expire", "expires", "expired", "expiring", "expiry", "validity"),
            listOf("expiry date", "date of expiry", "valid till", "valid until", "valid upto", "valid up to", "expires on", "expiry")
        )
    )"""),
    ("""    private val SELF_NAMED = setOf("PNR", "PATIENT ID")""",
     """    private val SELF_NAMED = setOf("PNR", "PATIENT ID", "EXPIRY DATE")"""),
])

patch("intelligence/src/main/java/app/m0/intelligence/engine/QuestionQualifiers.kt", [
    ("""        "car" to setOf("car", "motor", "vehicle", "gaadi"),
""",
     """        "car" to setOf("car", "motor", "vehicle", "gaadi"),
        "puc" to setOf("puc", "pollution"),
"""),
])
