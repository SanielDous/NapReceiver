#!/usr/bin/env python3
"""Checks the pictures of the store listing against Google Play's rules (spec 12.7, R8; issue #161).

Run:
  python3 -I .github/store/check_images.py check [metadata folder] [--icon PNG]...
  python3 -I .github/store/check_images.py same-render EXPORTED.png RENDERED.png
  python3 -I .github/store/check_images.py changed OLD NEW

check: every picture in fastlane/metadata/android/<language>/images/ and each --icon file against
Play's rules, as the Play Console help states them (https://support.google.com/googleplay/
android-developer/answer/9866151, read 16 Dec 2026; the tablet rules on 17 Dec 2026, UNVERIFIED
until a tablet picture has been uploaded):

- Phone screenshots (images/phoneScreenshots/): "JPEG or 24-bit PNG (no alpha)", "up to 8 MB
  each, with each side between 320 px and 3,840 px", "between 2 and 8 phone screenshots"; the long
  side "can't be more than 2.3 times as long as" the short one. On top, this project wants exactly
  9:16 or 16:9, which Play asks for when it recommends an app ("9:16 for portrait screenshots
  (minimum 1080x1920px)"), so each side is also at least 1080 px.
- Tablet screenshots (images/tenInchScreenshots/ and images/sevenInchScreenshots/, the folders of
  fastlane supply): the same format, and for "Chromebook and tablets ... a minimum of 4
  screenshots", "between 1,080 and 7,680px", "a 16:9 aspect ratio for landscape and a 9:16 aspect
  ratio for portrait"; at most 8 per device type. The page also gives a "Maximum dimension:
  3840px" for screenshots in general; this project keeps to the smaller limit and to 8 MB.
- Feature graphic (images/featureGraphic.png or .jpg): "JPEG or 24-bit PNG (no alpha)", 1024 by
  500 px.
- App icon (images/icon.png and every --icon): "32-bit PNG (with alpha)", 512 by 512 px, at most
  1024 KB.

On top: es-419 and fr-CA hold copies of the screenshots of es-ES and fr-FR (the app has one
Spanish and one French; e2e/store/take-changed.sh copies them). A screenshot folder of such a
language must hold exactly the files of the same folder of its original, byte for byte.

same-render: whether an exported PNG is the render of its source (the icon and its SVG, issue
#161) within a small tolerance for anti-aliasing: renderers differ along edges, not in colours.

changed: whether two screenshots differ in their decoded pixels, not in their bytes (exit 0 when
they are the same, 10 when changed, anything else when one cannot be read). See CHANGED_* for the
threshold.

Only the standard library: the PNG decoder below handles what the pipeline produces (8 bit per
channel, grey, RGB, palette, grey with alpha and RGBA, not interlaced). It decodes nothing larger
than Play takes (3840 px a side) and inflates no more than such a picture holds, so a crafted file
cannot make it use more memory than that.
"""

import os
import struct
import sys
import zlib
from pathlib import Path

MAX_SCREENSHOT_BYTES = 8 * 1024 * 1024
MIN_SIDE, MAX_SIDE = 320, 3840
MAX_RATIO = 2.3
RECOMMENDED_SHORT_SIDE = 1080
MIN_SCREENSHOTS, MAX_SCREENSHOTS = 2, 8
MIN_TABLET_SCREENSHOTS = 4
# The folders of the screenshots and how many each takes.
SCREENSHOT_FOLDERS = {
    "phoneScreenshots": (MIN_SCREENSHOTS, MAX_SCREENSHOTS),
    "sevenInchScreenshots": (MIN_TABLET_SCREENSHOTS, MAX_SCREENSHOTS),
    "tenInchScreenshots": (MIN_TABLET_SCREENSHOTS, MAX_SCREENSHOTS),
}
# Listing languages whose screenshots are copies of another's: {copy: original}.
SCREENSHOT_COPIES = {"es-419": "es-ES", "fr-CA": "fr-FR"}
FEATURE_SIZE = (1024, 500)
ICON_SIZE = (512, 512)
MAX_ICON_BYTES = 1024 * 1024
PICTURE_SUFFIXES = {".png", ".jpg", ".jpeg"}

# changed: a pixel counts as different when a channel differs by more than CHANGED_PIXEL_DELTA. The
# screenshot is changed when at least CHANGED_PIXELS pixels do, or CHANGED_BLOCK_PIXELS of one
# block of CHANGED_BLOCK x CHANGED_BLOCK px, or when the colours differ by more than CHANGED_MEAN
# levels on average (a faint shift of every colour, which no single pixel shows). Other sizes are
# always a change.
#
# PNG is lossless, so what could vary from run to run is the camera picture (the same drawing
# encoded in H.264 again and decoded on the emulator) and the anti-aliasing of the emulator's
# software renderer. Measured between two runs of the same code (49852079947 and 49853525159,
# en-US, pictures 1, 3, 5 and 6; the camera picture included): no channel off by more than 2
# levels, no pixel beyond the delta, a mean difference of at most 0.0002 levels. The level bar
# does not move, because the test camera sends a steady tone (e2e/store/mediamtx.yml). What a
# store picture must not miss is small: measured as pixels beyond the delta, the "30" in "Alarm
# nach 30 s" covers 474, "lädt" 892, one digit of the clock 248, the camera symbol 1,412. So a
# handful of pixels already counts, far above the noise and far below the smallest real change.
CHANGED_PIXEL_DELTA = 24
CHANGED_PIXELS = 20
CHANGED_BLOCK = 8
CHANGED_BLOCK_PIXELS = 8
CHANGED_MEAN = 0.5

# same-render: the mean difference over all channels (premultiplied by alpha, so that the colour
# under a transparent pixel does not count) at most RENDER_MEAN of 255, and at most RENDER_SHARE
# of the pixels off by more than RENDER_PIXEL_DELTA: edges may differ, shapes and colours not.
RENDER_MEAN = 2.0
RENDER_PIXEL_DELTA = 64
RENDER_SHARE = 0.01

EXIT_CHANGED = 10

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
MAX_DECODED_SIDE = MAX_SIDE
CHANNELS = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}


class Picture:
    """What the checks need to know about a picture file, read from its header."""

    def __init__(self, path):
        self.path = Path(path)
        self.size_bytes = self.path.stat().st_size
        data = self.path.read_bytes()
        if data.startswith(PNG_SIGNATURE):
            self.kind = "PNG"
            self.width, self.height, self.bit_depth, self.color_type, self.interlaced = _png_header(data)
            self.transparency = b"tRNS" in _png_chunk_types(data)
            self.alpha = self.color_type in (4, 6) or self.transparency
        elif data.startswith(b"\xff\xd8"):
            self.kind = "JPEG"
            self.width, self.height = _jpeg_size(data)
            self.bit_depth, self.color_type, self.interlaced, self.alpha = 8, None, False, False
        else:
            raise ValueError("neither PNG nor JPEG")

    @property
    def bits_per_pixel(self):
        if self.kind != "PNG":
            return 24
        return self.bit_depth * CHANNELS[self.color_type]


def _png_chunks(data):
    position = len(PNG_SIGNATURE)
    while position + 8 <= len(data):
        length, kind = struct.unpack(">I4s", data[position:position + 8])
        yield kind, data[position + 8:position + 8 + length]
        position += 12 + length
        if kind == b"IEND":
            return


def _png_chunk_types(data):
    return {kind for kind, _ in _png_chunks(data)}


def _png_header(data):
    kind, body = next(_png_chunks(data))
    if kind != b"IHDR" or len(body) != 13:
        raise ValueError("PNG without a header")
    width, height, bit_depth, color_type, _, _, interlace = struct.unpack(">IIBBBBB", body)
    if color_type not in CHANNELS:
        raise ValueError(f"PNG with an unknown colour type {color_type}")
    return width, height, bit_depth, color_type, interlace == 1


def _jpeg_size(data):
    position = 2
    while position + 4 <= len(data):
        if data[position] != 0xFF:
            raise ValueError("JPEG with a broken marker")
        marker = data[position + 1]
        if marker in (0xD8, 0x01) or 0xD0 <= marker <= 0xD7:
            position += 2
            continue
        (length,) = struct.unpack(">H", data[position + 2:position + 4])
        if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
            height, width = struct.unpack(">HH", data[position + 5:position + 9])
            return width, height
        position += 2 + length
    raise ValueError("JPEG without a frame header")


def decode_png(path):
    """Returns (width, height, rgba) with rgba as bytes, 4 per pixel, for 8-bit PNGs."""
    data = Path(path).read_bytes()
    if not data.startswith(PNG_SIGNATURE):
        raise ValueError(f"{path}: not a PNG")
    width, height, bit_depth, color_type, interlaced = _png_header(data)
    if bit_depth != 8 or interlaced:
        raise ValueError(f"{path}: only 8-bit PNGs without interlacing are decoded")
    if not (0 < width <= MAX_DECODED_SIDE and 0 < height <= MAX_DECODED_SIDE):
        raise ValueError(f"{path}: {width} x {height}; only pictures up to {MAX_DECODED_SIDE} px a side are decoded")
    palette, transparency, compressed = b"", b"", []
    for kind, body in _png_chunks(data):
        if kind == b"PLTE":
            palette = body
        elif kind == b"tRNS":
            transparency = body
        elif kind == b"IDAT":
            compressed.append(body)
    channels = CHANNELS[color_type]
    stride = width * channels
    # The header says how many bytes the picture holds; no more are inflated.
    expected = height * (1 + stride)
    inflater = zlib.decompressobj()
    raw = inflater.decompress(b"".join(compressed), expected)
    if len(raw) != expected or inflater.unconsumed_tail or inflater.decompress(b"", 1):
        raise ValueError(f"{path}: the picture data does not match its size")
    rows = _unfilter(raw, height, stride, channels)
    return width, height, _to_rgba(rows, width, color_type, palette, transparency)


def _unfilter(raw, height, stride, step):
    previous = bytearray(stride)
    out = bytearray()
    position = 0
    for _ in range(height):
        kind = raw[position]
        row = bytearray(raw[position + 1:position + 1 + stride])
        position += 1 + stride
        if kind == 1:
            for i in range(step, stride):
                row[i] = (row[i] + row[i - step]) & 0xFF
        elif kind == 2:
            row = bytearray((a + b) & 0xFF for a, b in zip(row, previous))
        elif kind == 3:
            for i in range(stride):
                left = row[i - step] if i >= step else 0
                row[i] = (row[i] + ((left + previous[i]) >> 1)) & 0xFF
        elif kind == 4:
            for i in range(stride):
                if i >= step:
                    a, c = row[i - step], previous[i - step]
                else:
                    a = c = 0
                b = previous[i]
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                if pa <= pb and pa <= pc:
                    predictor = a
                elif pb <= pc:
                    predictor = b
                else:
                    predictor = c
                row[i] = (row[i] + predictor) & 0xFF
        elif kind != 0:
            raise ValueError(f"PNG with an unknown filter {kind}")
        out += row
        previous = row
    return bytes(out)


def _to_rgba(pixels, width, color_type, palette, transparency):
    count = len(pixels) // CHANNELS[color_type]
    rgba = bytearray(count * 4)
    if color_type == 6:
        return pixels
    if color_type == 2:
        rgba[0::4], rgba[1::4], rgba[2::4] = pixels[0::3], pixels[1::3], pixels[2::3]
        rgba[3::4] = b"\xff" * count
    elif color_type == 0:
        rgba[0::4] = rgba[1::4] = rgba[2::4] = pixels
        rgba[3::4] = b"\xff" * count
    elif color_type == 4:
        rgba[0::4] = rgba[1::4] = rgba[2::4] = pixels[0::2]
        rgba[3::4] = pixels[1::2]
    else:
        alphas = transparency + b"\xff" * (256 - len(transparency))
        table = [palette[3 * i:3 * i + 3] + alphas[i:i + 1] for i in range(len(palette) // 3)]
        rgba = bytearray(b"".join(table[index] for index in pixels))
    return bytes(rgba)


def check_screenshots(folder, least=MIN_SCREENSHOTS, most=MAX_SCREENSHOTS):
    problems = []
    files = sorted(p for p in folder.iterdir() if p.is_file())
    pictures = [p for p in files if p.suffix.lower() in PICTURE_SUFFIXES]
    for other in sorted(set(files) - set(pictures)):
        problems.append(f"{other}: not a PNG or JPEG file")
    if not least <= len(pictures) <= most:
        problems.append(f"{folder}: {len(pictures)} screenshots, Play takes {least} to {most}")
    for path in pictures:
        try:
            picture = Picture(path)
        except ValueError as error:
            problems.append(f"{path}: {error}")
            continue
        short, long = sorted((picture.width, picture.height))
        print(f"{path.as_posix()}: {picture.kind}, {picture.width} x {picture.height}, {picture.bits_per_pixel} bit")
        if picture.alpha:
            problems.append(f"{path}: has an alpha channel; Play takes screenshots without one")
        if picture.kind == "PNG" and (picture.bit_depth != 8 or picture.color_type != 2):
            problems.append(f"{path}: a PNG of {picture.bits_per_pixel} bit; Play takes 24-bit PNG (RGB)")
        if picture.size_bytes > MAX_SCREENSHOT_BYTES:
            problems.append(f"{path}: {picture.size_bytes} bytes, at most {MAX_SCREENSHOT_BYTES}")
        if short < MIN_SIDE or long > MAX_SIDE:
            problems.append(f"{path}: {picture.width} x {picture.height}; each side must be {MIN_SIDE} to {MAX_SIDE} px")
        if long > MAX_RATIO * short:
            problems.append(f"{path}: the long side is more than {MAX_RATIO} times the short one")
        if long * 9 != short * 16:
            problems.append(f"{path}: {picture.width} x {picture.height} is not 9:16 or 16:9")
        elif short < RECOMMENDED_SHORT_SIDE:
            problems.append(f"{path}: short side {short} px; Play recommends apps with at least {RECOMMENDED_SHORT_SIDE}")
    return problems


def check_feature_graphic(path):
    try:
        picture = Picture(path)
    except ValueError as error:
        return [f"{path}: {error}"]
    print(f"{path.as_posix()}: {picture.kind}, {picture.width} x {picture.height}, {picture.bits_per_pixel} bit")
    problems = []
    if (picture.width, picture.height) != FEATURE_SIZE:
        problems.append(f"{path}: {picture.width} x {picture.height}, the feature graphic is 1024 x 500")
    if picture.alpha:
        problems.append(f"{path}: has an alpha channel; Play takes the feature graphic without one")
    if picture.kind == "PNG" and picture.bit_depth != 8:
        problems.append(f"{path}: {picture.bit_depth} bits per channel; Play takes 24-bit PNG")
    return problems


def check_icon(path):
    try:
        picture = Picture(path)
    except ValueError as error:
        return [f"{path}: {error}"]
    print(f"{path.as_posix()}: {picture.kind}, {picture.width} x {picture.height}, {picture.bits_per_pixel} bit")
    problems = []
    if picture.kind != "PNG" or picture.color_type != 6 or picture.bit_depth != 8:
        problems.append(f"{path}: {picture.kind} with {picture.bits_per_pixel} bit; the icon is a 32-bit PNG with alpha")
    if (picture.width, picture.height) != ICON_SIZE:
        problems.append(f"{path}: {picture.width} x {picture.height}, the icon is 512 x 512")
    if picture.size_bytes > MAX_ICON_BYTES:
        problems.append(f"{path}: {picture.size_bytes} bytes, at most {MAX_ICON_BYTES}")
    return problems


def check_copy(copy, original):
    """Problems of a screenshot folder that must be a copy of another: other names or other bytes."""
    if not original.is_dir():
        return [f"{copy}: a copy of {original}, which does not exist"]
    mine = {p.name: p for p in copy.iterdir()}
    theirs = {p.name: p for p in original.iterdir()}
    problems = [f"{copy}: {name} is missing; the folder is a copy of {original}" for name in sorted(theirs.keys() - mine.keys())]
    problems += [f"{copy}: {name} is not in {original}; the folder is a copy of it" for name in sorted(mine.keys() - theirs.keys())]
    for name in sorted(mine.keys() & theirs.keys()):
        if not mine[name].is_file() or not theirs[name].is_file() or mine[name].read_bytes() != theirs[name].read_bytes():
            problems.append(f"{copy / name}: differs from {theirs[name]}; the folder is a copy of {original}")
    return problems


def check(root, icons=()):
    """Returns the list of problems, one line each; empty when all pictures obey the rules."""
    problems = []
    if root.is_dir():
        for language in sorted(p for p in root.iterdir() if p.is_dir()):
            images = language / "images"
            if not images.is_dir():
                continue
            for name, (least, most) in SCREENSHOT_FOLDERS.items():
                if (images / name).is_dir():
                    problems += check_screenshots(images / name, least, most)
                    if language.name in SCREENSHOT_COPIES:
                        problems += check_copy(images / name, root / SCREENSHOT_COPIES[language.name] / "images" / name)
            for name in ("featureGraphic.png", "featureGraphic.jpg", "featureGraphic.jpeg"):
                if (images / name).is_file():
                    problems += check_feature_graphic(images / name)
            if (images / "icon.png").is_file():
                problems += check_icon(images / "icon.png")
    for icon in icons:
        problems += check_icon(Path(icon))
    return problems


def _premultiplied(rgba):
    out = bytearray(len(rgba))
    for i in range(0, len(rgba), 4):
        alpha = rgba[i + 3]
        out[i] = rgba[i] * alpha // 255
        out[i + 1] = rgba[i + 1] * alpha // 255
        out[i + 2] = rgba[i + 2] * alpha // 255
        out[i + 3] = alpha
    return out


def differences(first, second, delta):
    """(mean difference per channel, share of pixels with a channel off by more than delta)."""
    total, off = 0, 0
    for i in range(0, len(first), 4):
        worst = 0
        for j in range(i, i + 4):
            d = abs(first[j] - second[j])
            total += d
            if d > worst:
                worst = d
        if worst > delta:
            off += 1
    pixels = len(first) // 4
    return total / len(first), off / pixels


def same_render(exported, rendered):
    """Problems when the exported PNG is not the render of its source."""
    w1, h1, a = decode_png(exported)
    w2, h2, b = decode_png(rendered)
    if (w1, h1) != (w2, h2):
        return [f"{exported}: {w1} x {h1}, its render is {w2} x {h2}"]
    mean, share = differences(_premultiplied(a), _premultiplied(b), RENDER_PIXEL_DELTA)
    print(f"{exported} against its render: mean difference {mean:.2f} of 255, {share:.2%} of the pixels off")
    if mean > RENDER_MEAN or share > RENDER_SHARE:
        return [f"{exported}: not the render of its source (mean difference {mean:.2f}, {share:.2%} of the pixels off); export it again"]
    return []


def pixel_changes(first, second, width):
    """(pixels off by more than CHANGED_PIXEL_DELTA, most of them in one block, mean colour difference).

    Both are RGBA of the same size. Rows with the same bytes are skipped, which are nearly all of
    them for two runs of the same app.
    """
    row = width * 4
    height = len(first) // row
    off, total, blocks = 0, 0, {}
    for y in range(height):
        a, b = first[y * row:(y + 1) * row], second[y * row:(y + 1) * row]
        if a == b:
            continue
        for x in range(width):
            i = 4 * x
            worst = 0
            for j in range(i, i + 3):
                d = abs(a[j] - b[j])
                total += d
                if d > worst:
                    worst = d
            if worst > CHANGED_PIXEL_DELTA:
                off += 1
                key = (x // CHANGED_BLOCK, y // CHANGED_BLOCK)
                blocks[key] = blocks.get(key, 0) + 1
    return off, max(blocks.values(), default=0), total / (3 * width * height)


def changed(old, new):
    """Whether two screenshots differ in what they show; see CHANGED_*."""
    w1, h1, a = decode_png(old)
    w2, h2, b = decode_png(new)
    if (w1, h1) != (w2, h2):
        print(f"{new}: {w2} x {h2}, was {w1} x {h1}")
        return True
    if a == b:
        print(f"{new}: the same pixels")
        return False
    off, block, mean = pixel_changes(a, b, w1)
    print(
        f"{new}: {off} pixels off by more than {CHANGED_PIXEL_DELTA} levels (changed from {CHANGED_PIXELS}),"
        f" at most {block} in one block of {CHANGED_BLOCK} x {CHANGED_BLOCK} px (from {CHANGED_BLOCK_PIXELS}),"
        f" mean difference {mean:.4f} levels (changed above {CHANGED_MEAN})"
    )
    return off >= CHANGED_PIXELS or block >= CHANGED_BLOCK_PIXELS or mean > CHANGED_MEAN


def report(problems):
    in_actions = os.environ.get("GITHUB_ACTIONS") == "true"
    for problem in problems:
        print(f"::error::{problem}" if in_actions else problem)
    return 1 if problems else 0


def main(argv):
    command = argv[1] if len(argv) > 1 else "check"
    args = argv[2:]
    if command == "check":
        icons = [args[i + 1] for i, a in enumerate(args) if a == "--icon" and i + 1 < len(args)]
        rest = [a for i, a in enumerate(args) if a != "--icon" and (i == 0 or args[i - 1] != "--icon")]
        root = Path(rest[0] if rest else "fastlane/metadata/android")
        return report(check(root, icons))
    if command == "same-render" and len(args) == 2:
        return report(same_render(*args))
    if command == "changed" and len(args) == 2:
        return EXIT_CHANGED if changed(*args) else 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
