#!/usr/bin/env python3
"""The pictures of the app on the site: scaled-down copies of the store screenshots (spec W7).

Run from the repository root:
  python3 .github/site/app_pictures.py build   writes the copies (needs Pillow)
  python3 -I .github/site/app_pictures.py check  only the standard library; also run by check_site.py

The site shows three store screenshots per language in the tiles of the three states (issue 207,
proposal 2): the app open (1), the notification (4) and the alarm (2). The store screenshots are
1080 x 1920; the copies are exactly a third of that, 360 x 640, each pixel the average of a block
of 3 x 3 (Pillow's Image.reduce(3)), saved as full-colour PNG. Nothing is cropped, labelled or
otherwise changed (R5a). Palette reduction was tried and left out: 256 colours band the glow of
the night light in screenshot 1 visibly, which the owner's condition rules out.

check: each copy must be the 3 x 3 average of its store screenshot as it is now, within rounding
(at most CHECK_MAX_DELTA levels in any channel). So when the screenshot pipeline replaces a store
screenshot, the site check fails until the copies are built again. Pixels are compared, not bytes,
so another Pillow or zlib does not matter.
"""

import sys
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
PICTURES = [("1.png", "app-open.png"), ("4.png", "app-notification.png"), ("2.png", "app-alarm.png")]
FACTOR = 3
SIZE = (360, 640)
CHECK_MAX_DELTA = 1


def pairs():
    """(store screenshot, site copy) for every picture in every language."""
    for store_lang, site_lang in LANGUAGES:
        for shot, name in PICTURES:
            yield STORE / store_lang / "images" / "phoneScreenshots" / shot, SITE / site_lang / name


def build():
    from PIL import Image

    for source, target in pairs():
        with Image.open(source) as im:
            small = im.convert("RGB").reduce(FACTOR)
        if small.size != SIZE:
            sys.exit(f"{source}: {im.size} does not scale to {SIZE}")
        target.parent.mkdir(parents=True, exist_ok=True)
        small.save(target, "PNG", optimize=True)
        print(f"{target}: {target.stat().st_size // 1024} KB")


def box_average(width, height, rgba):
    """RGB rows of the FACTOR x FACTOR average of an RGBA picture, rounded half up."""
    w, h = width // FACTOR, height // FACTOR
    n = FACTOR * FACTOR
    out = []
    row = width * 4
    for y in range(h):
        rows = [rgba[(y * FACTOR + k) * row:(y * FACTOR + k + 1) * row] for k in range(FACTOR)]
        line = bytearray(w * 3)
        for c in range(3):
            # Sum the column of FACTOR rows for this channel, then FACTOR columns at a time.
            col = [sum(r[i] for r in rows) for i in range(c, row, 4)]
            for x in range(w):
                s = sum(col[x * FACTOR:(x + 1) * FACTOR])
                line[x * 3 + c] = (s + n // 2) // n
        out.append(bytes(line))
    return w, h, out


def check(errors):
    for source, target in pairs():
        if not target.is_file():
            errors.append(f"{target}: missing; run python3 .github/site/app_pictures.py build")
            continue
        sw, sh, src = decode_png(source)
        w, h, expected = box_average(sw, sh, src)
        tw, th, got = decode_png(target)
        if (tw, th) != (w, h) or (w, h) != SIZE:
            errors.append(f"{target}: {tw} x {th}, must be {SIZE[0]} x {SIZE[1]}, a third of {source}")
            continue
        worst = 0
        for y in range(h):
            exp = expected[y]
            line = got[y * w * 4:(y + 1) * w * 4]
            for x in range(w):
                for c in range(3):
                    d = abs(exp[x * 3 + c] - line[x * 4 + c])
                    if d > worst:
                        worst = d
        if worst > CHECK_MAX_DELTA:
            errors.append(f"{target}: not the scaled-down copy of {source} (a channel is off by {worst});"
                          f" run python3 .github/site/app_pictures.py build")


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
