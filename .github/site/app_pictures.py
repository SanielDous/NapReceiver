#!/usr/bin/env python3
"""The pictures of the app on the site: scaled-down copies of the store screenshots (spec W7).

Run from the repository root (only the standard library, so it runs on any runner):
  python3 -I .github/site/app_pictures.py build   writes the copies
  python3 -I .github/site/app_pictures.py check   compares them; also run by check_site.py

The site shows three store screenshots per language in the tiles of the three states (issue 207,
proposal 2): the app open (1), the notification (4) and the alarm (2); and the setup screen (6) in
step 4 of the guide (proposal 7). The store screenshots are
1080 x 1920; the copies are exactly a third of that, 360 x 640, each pixel the average of a block
of 3 x 3 (rounded half up), saved as full-colour PNG. Nothing is cropped, labelled or otherwise
changed (R5a). Palette reduction was tried and left out: 256 colours band the glow of the night
light in screenshot 1 visibly, which the owner's condition rules out.

The workflow "Store screenshots" runs build after it has taken new store screenshots, so its pull
request always carries matching copies. check computes the same average and wants exactly those
pixels; it compares decoded pixels, not bytes, so another zlib does not matter. When a store
screenshot changes without its copy, the site check fails.
"""

import struct
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / ".github" / "store"))
from check_images import decode_png  # noqa: E402  (the store check's own PNG decoder)

STORE = Path("fastlane/metadata/android")
SITE = Path("site/img")
# (store language folder, site language folder)
LANGUAGES = [("en-US", "en"), ("de-DE", "de")]
# (store screenshot, site file)
PICTURES = [("1.png", "app-open.png"), ("4.png", "app-notification.png"), ("2.png", "app-alarm.png"),
            ("6.png", "app-setup.png")]
FACTOR = 3
SIZE = (360, 640)


def pairs():
    """(store screenshot, site copy) for every picture in every language."""
    for store_lang, site_lang in LANGUAGES:
        for shot, name in PICTURES:
            yield STORE / store_lang / "images" / "phoneScreenshots" / shot, SITE / site_lang / name


def scaled(source):
    """The copy of a store screenshot: (width, height, RGB rows), each pixel a FACTOR x FACTOR average."""
    width, height, rgba = decode_png(source)
    w, h = width // FACTOR, height // FACTOR
    if (w, h) != SIZE or (width, height) != (w * FACTOR, h * FACTOR):
        raise ValueError(f"{source}: {width} x {height} does not scale to {SIZE[0]} x {SIZE[1]}")
    n = FACTOR * FACTOR
    row = width * 4
    rows = []
    for y in range(h):
        block = [rgba[(y * FACTOR + k) * row:(y * FACTOR + k + 1) * row] for k in range(FACTOR)]
        line = bytearray(w * 3)
        for c in range(3):
            col = [sum(r[i] for r in block) for i in range(c, row, 4)]
            for x in range(w):
                line[x * 3 + c] = (sum(col[x * FACTOR:(x + 1) * FACTOR]) + n // 2) // n
        rows.append(bytes(line))
    return w, h, rows


def _filtered(line, prev):
    """The PNG filter (none, sub, up, average, Paeth) with the smallest sum, as PNG encoders guess."""
    bpp = 3
    best = None
    for ftype in range(5):
        out = bytearray(len(line))
        for i, v in enumerate(line):
            a = line[i - bpp] if i >= bpp else 0
            b = prev[i]
            if ftype == 0:
                p = 0
            elif ftype == 1:
                p = a
            elif ftype == 2:
                p = b
            elif ftype == 3:
                p = (a + b) // 2
            else:
                c = prev[i - bpp] if i >= bpp else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                p = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
            out[i] = (v - p) & 0xFF
        cost = sum(v if v < 128 else 256 - v for v in out)
        if best is None or cost < best[0]:
            best = (cost, ftype, out)
    return bytes([best[1]]) + bytes(best[2])


def write_png(path, width, height, rows):
    """An 8-bit RGB PNG, no alpha, no metadata: the same rows always give the same bytes."""
    prev = bytes(width * 3)
    raw = bytearray()
    for line in rows:
        raw += _filtered(line, prev)
        prev = line

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
                     + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b""))


def build():
    for source, target in pairs():
        w, h, rows = scaled(source)
        target.parent.mkdir(parents=True, exist_ok=True)
        write_png(target, w, h, rows)
        print(f"{target}: {target.stat().st_size // 1024} KB")


def check(errors):
    for source, target in pairs():
        if not target.is_file():
            errors.append(f"{target}: missing; run python3 -I .github/site/app_pictures.py build")
            continue
        try:
            w, h, expected = scaled(source)
        except ValueError as e:
            errors.append(str(e))
            continue
        tw, th, got = decode_png(target)
        if (tw, th) != (w, h):
            errors.append(f"{target}: {tw} x {th}, must be {w} x {h}, a third of {source}")
            continue
        rgb = b"".join(expected)
        if bytes(v for i, v in enumerate(got) if i % 4 != 3) != rgb:
            errors.append(f"{target}: not the scaled-down copy of {source};"
                          f" run python3 -I .github/site/app_pictures.py build")


def main(argv):
    if argv[1:] == ["build"]:
        build()
    elif argv[1:] == ["check"]:
        errors = []
        check(errors)
        for e in errors:
            print(f"::error::{e}")
        if errors:
            sys.exit(1)
        print("The app pictures of the site are the copies of the store screenshots.")
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
