#!/usr/bin/env python3
"""Self-test of check_images.py. Run: python3 -I .github/store/test_check_images.py"""

import contextlib
import importlib.util
import io
import random
import struct
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("check_images", Path(__file__).with_name("check_images.py"))
check_images = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_images)

CHANNELS = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}


def _paeth(a, b, c):
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def _filtered(row, previous, kind, step):
    out = bytearray()
    for i, x in enumerate(row):
        a = row[i - step] if i >= step else 0
        b = previous[i]
        c = previous[i - step] if i >= step else 0
        predictor = [0, a, b, (a + b) >> 1, _paeth(a, b, c)][kind]
        out.append((x - predictor) & 0xFF)
    return bytes([kind]) + bytes(out)


def png(width, height, color_type=2, pixels=None, chunks=(), interlace=0, bit_depth=8):
    """
    A PNG as bytes. In a small one each row uses the next of the five filters, so that all are
    decoded; a large one, only for its header, is not filtered, which is quick.
    """
    channels = CHANNELS[color_type]
    stride = width * channels
    if pixels is None:
        pixels = bytes((x * 7 + y * 13 + c * 51) & 0xFF for y in range(height) for x in range(width) for c in range(channels))
    raw, previous = bytearray(), bytes(stride)
    for y in range(height):
        row = pixels[y * stride:(y + 1) * stride]
        raw += _filtered(row, previous, y % 5, channels) if width * height <= 10_000 else b"\0" + row
        previous = row

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    header = struct.pack(">IIBBBBB", width, height, bit_depth, color_type, 0, 0, interlace)
    body = b"".join(chunk(kind, data) for kind, data in chunks)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + body + chunk(b"IDAT", zlib.compress(bytes(raw))) + chunk(b"IEND", b"")


def jpeg(width, height):
    """The markers of a JPEG up to its frame header; enough for the size."""
    app0 = b"\xff\xe0" + struct.pack(">H", 16) + b"JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00"
    sof = b"\xff\xc0" + struct.pack(">HBHHB", 17, 8, height, width, 3) + b"\x01\x22\x00\x02\x11\x01\x03\x11\x01"
    return b"\xff\xd8" + app0 + sof + b"\xff\xd9"


class DecoderTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.path = Path(self.dir.name) / "p.png"

    def tearDown(self):
        self.dir.cleanup()

    def decode(self, data):
        self.path.write_bytes(data)
        return check_images.decode_png(self.path)

    def test_rgb_with_every_filter(self):
        random.seed(1)
        pixels = bytes(random.randrange(256) for _ in range(7 * 6 * 3))
        width, height, rgba = self.decode(png(7, 6, 2, pixels))
        self.assertEqual((width, height), (7, 6))
        expected = bytearray()
        for i in range(0, len(pixels), 3):
            expected += pixels[i:i + 3] + b"\xff"
        self.assertEqual(rgba, bytes(expected))

    def test_rgba_grey_and_grey_alpha(self):
        random.seed(2)
        rgba_pixels = bytes(random.randrange(256) for _ in range(5 * 5 * 4))
        self.assertEqual(self.decode(png(5, 5, 6, rgba_pixels))[2], rgba_pixels)
        grey = bytes(random.randrange(256) for _ in range(5 * 5))
        self.assertEqual(self.decode(png(5, 5, 0, grey))[2], b"".join(bytes([g, g, g, 255]) for g in grey))
        grey_alpha = bytes(random.randrange(256) for _ in range(5 * 5 * 2))
        expected = b"".join(bytes([grey_alpha[i]] * 3 + [grey_alpha[i + 1]]) for i in range(0, len(grey_alpha), 2))
        self.assertEqual(self.decode(png(5, 5, 4, grey_alpha))[2], expected)

    def test_palette_with_transparency(self):
        palette = bytes([10, 20, 30, 40, 50, 60])
        data = png(2, 1, 3, bytes([0, 1]), chunks=[(b"PLTE", palette), (b"tRNS", b"\x80")])
        self.assertEqual(self.decode(data)[2], bytes([10, 20, 30, 128, 40, 50, 60, 255]))

    def test_a_header_larger_than_play_takes_is_refused_before_inflating(self):
        data = png(4000, 1, 2, pixels=bytes(4000 * 3))
        with self.assertRaisesRegex(ValueError, "up to 3840"):
            self.decode(data)
        with self.assertRaisesRegex(ValueError, "up to 3840"):
            self.decode(png(1, 3841, 0, pixels=bytes(3841)))

    def test_a_bomb_is_not_inflated_beyond_the_picture(self):
        # 10 x 10 px in the header, 64 MB of zeros in the data: only the 310 bytes the header
        # promises are inflated, then the rest is refused.
        data = png(10, 10, 2, pixels=bytes(300))
        start = data.index(b"IDAT") - 4
        end = data.index(b"IEND") - 4
        body = zlib.compress(bytes(64 * 1024 * 1024), 9)
        idat = struct.pack(">I", len(body)) + b"IDAT" + body + struct.pack(">I", zlib.crc32(b"IDAT" + body))
        with self.assertRaisesRegex(ValueError, "does not match its size"):
            self.decode(data[:start] + idat + data[end:])

    def test_too_little_data_is_refused(self):
        data = png(10, 10, 2, pixels=bytes(300))
        start = data.index(b"IDAT") - 4
        end = data.index(b"IEND") - 4
        body = zlib.compress(bytes(100))
        idat = struct.pack(">I", len(body)) + b"IDAT" + body + struct.pack(">I", zlib.crc32(b"IDAT" + body))
        with self.assertRaisesRegex(ValueError, "does not match its size"):
            self.decode(data[:start] + idat + data[end:])

    def test_interlaced_and_16_bit_are_refused(self):
        with self.assertRaises(ValueError):
            self.decode(png(2, 2, 2, interlace=1))
        with self.assertRaises(ValueError):
            self.decode(png(1, 1, 2, pixels=bytes(6), bit_depth=16))


class CheckTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name) / "android"

    def tearDown(self):
        self.dir.cleanup()

    def put(self, relative, data):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return path

    def problems(self, icons=()):
        with contextlib.redirect_stdout(io.StringIO()):
            return check_images.check(self.root, icons)

    def shots(self, language, *sizes, color_type=2, folder="phoneScreenshots"):
        for number, (width, height) in enumerate(sizes, 1):
            self.put(f"{language}/images/{folder}/{number}.png", png(width, height, color_type, pixels=bytes(width * height * CHANNELS[color_type])))

    def test_missing_folder_and_no_images_pass(self):
        self.assertEqual(self.problems(), [])
        self.put("en-US/title.txt", b"NapReceiver")
        self.assertEqual(self.problems(), [])

    def test_portrait_and_landscape_at_9_16_pass(self):
        self.shots("de-DE", (1080, 1920), (1920, 1080), (1440, 2560))
        self.put("en-US/images/phoneScreenshots/1.jpg", jpeg(1080, 1920))
        self.put("en-US/images/phoneScreenshots/2.jpeg", jpeg(1920, 1080))
        self.assertEqual(self.problems(), [])

    def test_alpha_fails(self):
        # Each: an alpha channel, and not 24 bit.
        self.shots("de-DE", (1080, 1920), (1080, 1920), color_type=6)
        self.assertEqual(len(self.problems()), 4)

    def test_palette_with_transparency_counts_as_alpha(self):
        self.shots("de-DE", (1080, 1920))
        self.put("de-DE/images/phoneScreenshots/2.png", png(1080, 1920, 3, pixels=bytes(1080 * 1920), chunks=[(b"PLTE", bytes(3)), (b"tRNS", b"\x00")]))
        problems = self.problems()
        self.assertEqual(len(problems), 2, problems)
        self.assertIn("alpha", problems[0])

    def test_only_rgb_counts_as_24_bit(self):
        self.shots("de-DE", (1080, 1920), (1080, 1920), color_type=0)
        self.put("de-DE/images/phoneScreenshots/3.png", png(1080, 1920, 3, pixels=bytes(1080 * 1920), chunks=[(b"PLTE", bytes(3))]))
        problems = self.problems()
        self.assertEqual(len(problems), 3, problems)
        self.assertTrue(all("24-bit PNG (RGB)" in problem for problem in problems))

    def test_other_ratios_fail(self):
        # 20:9 is within Play's 2.3, but not 9:16.
        self.shots("de-DE", (1080, 2400), (1080, 1920))
        self.assertEqual(len(self.problems()), 1)

    def test_too_small_and_too_large_fail(self):
        self.shots("de-DE", (720, 1280), (1080, 1920))
        self.put("de-DE/images/phoneScreenshots/3.jpg", jpeg(2304, 4096))
        self.put("de-DE/images/phoneScreenshots/4.jpg", jpeg(180, 320))
        problems = self.problems()
        # 720 is below what Play recommends; 180 is below the minimum and below the recommendation.
        self.assertEqual(len(problems), 4, problems)

    def test_count_must_be_two_to_eight(self):
        self.shots("de-DE", (1080, 1920))
        self.assertEqual(len(self.problems()), 1)
        self.shots("en-US", *[(1080, 1920)] * 9)
        self.assertEqual(len(self.problems()), 2)

    def test_tablet_screenshots_at_16_9_pass(self):
        self.shots("de-DE", *[(2560, 1440)] * 6, folder="tenInchScreenshots")
        self.shots("en-US", (1440, 2560), (1920, 1080), (1080, 1920), (2560, 1440), folder="sevenInchScreenshots")
        self.assertEqual(self.problems(), [])

    def test_tablet_screenshots_need_four_to_eight(self):
        self.shots("de-DE", *[(2560, 1440)] * 3, folder="tenInchScreenshots")
        self.shots("en-US", *[(2560, 1440)] * 9, folder="tenInchScreenshots")
        problems = self.problems()
        self.assertEqual(len(problems), 2, problems)
        self.assertIn("3 screenshots, Play takes 4 to 8", problems[0])
        self.assertIn("9 screenshots, Play takes 4 to 8", problems[1])

    def test_tablet_screenshots_follow_the_rules_of_the_phone(self):
        # 16:10 (the Pixel Tablet's own screen), alpha, too small, too large.
        self.shots("de-DE", (2560, 1600), (2560, 1440), (2560, 1440), (2560, 1440), folder="tenInchScreenshots")
        self.shots("en-US", (2560, 1440), (2560, 1440), (2560, 1440), (2560, 1440), color_type=6, folder="tenInchScreenshots")
        self.put("de-DE/images/sevenInchScreenshots/1.jpg", jpeg(1280, 720))
        self.put("de-DE/images/sevenInchScreenshots/2.jpg", jpeg(7680, 4320))
        self.put("de-DE/images/sevenInchScreenshots/3.jpg", jpeg(1920, 1080))
        self.put("de-DE/images/sevenInchScreenshots/4.jpg", jpeg(1920, 1080))
        problems = self.problems()
        # 1 ratio, 4 x (alpha and not 24 bit), 1 below 1080, 1 above 3840.
        self.assertEqual(len(problems), 11, problems)
        self.assertTrue(any("2560 x 1600 is not 9:16 or 16:9" in problem for problem in problems), problems)

    def test_too_many_bytes_fail(self):
        self.shots("de-DE", (1080, 1920))
        big = png(1080, 1920, pixels=bytes(1080 * 1920 * 3))
        big = big[:-12] + struct.pack(">I", 9 * 1024 * 1024) + b"tEXt" + bytes(9 * 1024 * 1024) + b"\0\0\0\0" + big[-12:]
        self.put("de-DE/images/phoneScreenshots/2.png", big)
        self.assertEqual(len(self.problems()), 1)

    def test_a_file_that_is_no_picture_fails(self):
        self.shots("de-DE", (1080, 1920), (1080, 1920))
        self.put("de-DE/images/phoneScreenshots/notes.txt", b"x")
        self.put("de-DE/images/phoneScreenshots/3.png", b"not a png")
        self.assertEqual(len(self.problems()), 2)

    def test_es_419_and_fr_ca_are_copies_of_es_es_and_fr_fr(self):
        self.shots("es-ES", (1080, 1920), (1920, 1080))
        self.shots("es-419", (1080, 1920), (1920, 1080))
        self.shots("fr-FR", *[(2560, 1440)] * 4, folder="tenInchScreenshots")
        self.shots("fr-CA", *[(2560, 1440)] * 4, folder="tenInchScreenshots")
        # The originals alone are fine: the run of the workflow takes no copies.
        self.shots("it-IT", (1080, 1920), (1080, 1920))
        self.assertEqual(self.problems(), [])
        self.put("es-419/images/phoneScreenshots/2.png", png(1080, 1920, pixels=bytes(1080 * 1920 * 3)))
        self.put("es-419/images/phoneScreenshots/3.png", png(1080, 1920, pixels=bytes(1080 * 1920 * 3)))
        (self.root / "fr-CA/images/tenInchScreenshots/4.png").unlink()
        problems = self.problems()
        # es-419: 2 differs, 3 is not in es-ES; fr-CA: 4 is missing (3 pictures, too few for a tablet).
        self.assertEqual(len(problems), 4, problems)
        self.assertTrue(any("es-419/images/phoneScreenshots/2.png: differs" in p.replace("\\", "/") for p in problems), problems)
        self.assertTrue(any("3.png is not in" in p for p in problems), problems)
        self.assertTrue(any("4.png is missing" in p for p in problems), problems)
        self.assertTrue(any("3 screenshots, Play takes 4 to 8" in p for p in problems), problems)

    def test_a_copy_without_its_original_fails(self):
        self.shots("fr-CA", (1080, 1920), (1080, 1920))
        problems = self.problems()
        self.assertEqual(len(problems), 1, problems)
        self.assertIn("which does not exist", problems[0])

    def test_feature_graphic(self):
        self.put("de-DE/images/featureGraphic.png", png(1024, 500, pixels=bytes(1024 * 500 * 3)))
        self.put("en-US/images/featureGraphic.jpg", jpeg(1024, 500))
        self.assertEqual(self.problems(), [])
        self.put("de-DE/images/featureGraphic.png", png(1024, 500, 6, pixels=bytes(1024 * 500 * 4)))
        self.put("en-US/images/featureGraphic.jpg", jpeg(1024, 512))
        self.assertEqual(len(self.problems()), 2)

    def test_icon_is_a_32_bit_png(self):
        good = self.put("de-DE/images/icon.png", png(512, 512, 6, pixels=bytes(512 * 512 * 4)))
        self.assertEqual(self.problems(icons=[good]), [])
        flat = self.put("site/icon-512.png", png(512, 512, 2, pixels=bytes(512 * 512 * 3)))
        small = self.put("site/icon-256.png", png(256, 256, 6, pixels=bytes(256 * 256 * 4)))
        as_jpeg = self.put("site/icon.jpg", jpeg(512, 512))
        self.assertEqual(len(self.problems(icons=[flat, small, as_jpeg])), 3)

    def test_main_with_icons(self):
        icon = self.put("icon.png", png(512, 512, 6, pixels=bytes(512 * 512 * 4)))
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(check_images.main(["x", "check", str(self.root), "--icon", str(icon)]), 0)
            self.assertEqual(check_images.main(["x", "check", "--icon", str(icon), str(self.root)]), 0)


class CompareTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.base = Path(self.dir.name)

    def tearDown(self):
        self.dir.cleanup()

    def write(self, name, data):
        path = self.base / name
        path.write_bytes(data)
        return path

    def run_main(self, *args):
        with contextlib.redirect_stdout(io.StringIO()):
            return check_images.main(["check_images.py", *args])

    def test_same_pixels_in_other_bytes_are_the_same(self):
        pixels = bytes((i * 31) & 0xFF for i in range(100 * 100 * 3))
        old = self.write("old.png", png(100, 100, 2, pixels))
        new = self.write("new.png", png(100, 100, 6, b"".join(pixels[i:i + 3] + b"\xff" for i in range(0, len(pixels), 3))))
        self.assertNotEqual(old.read_bytes(), new.read_bytes())
        self.assertEqual(self.run_main("changed", str(old), str(new)), 0)

    def screenshot(self, name, pixels):
        return self.write(name, png(1080, 1920, 2, bytes(pixels)))

    def background(self):
        return bytearray(bytes([30, 32, 40]) * (1080 * 1920))

    def paint(self, pixels, left, top, width, height, colour):
        for y in range(top, top + height):
            for x in range(left, left + width):
                pixels[(y * 1080 + x) * 3:(y * 1080 + x) * 3 + 3] = colour

    def test_identical_pixels_are_the_same(self):
        pixels = self.background()
        self.assertEqual(self.run_main("changed", str(self.screenshot("old.png", pixels)), str(self.screenshot("new.png", pixels))), 0)

    def test_encoder_like_noise_is_the_same(self):
        # Measured between two runs: at most 2 levels in a few hundred pixels. Here up to 2 in
        # every pixel of the camera picture (1080 x 608 px of the home screen; a mean of about
        # 0.4 levels over the screen), and five single pixels far apart off by much.
        random.seed(3)
        pixels = self.background()
        self.paint(pixels, 0, 100, 1080, 608, bytes([120, 90, 60]))
        old = self.screenshot("old.png", pixels)
        for i in range(100 * 1080 * 3, 708 * 1080 * 3):
            pixels[i] += random.randrange(-2, 3)
        for n in range(5):
            self.paint(pixels, 100 + 200 * n, 1000 + 150 * n, 1, 1, b"\xff\xff\xff")
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertFalse(check_images.changed(old, self.screenshot("new.png", pixels)))
        self.assertIn("5 pixels off", output.getvalue())

    def test_a_changed_digit_is_changed(self):
        # One digit of the clock: about 250 pixels.
        pixels = self.background()
        old = self.screenshot("old.png", pixels)
        self.paint(pixels, 500, 30, 10, 25, b"\xee\xee\xee")
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertTrue(check_images.changed(old, self.screenshot("new.png", pixels)))
        self.assertIn("250 pixels off", output.getvalue())

    def test_a_few_pixels_together_are_changed(self):
        # A dot of 3 x 3 px: fewer than CHANGED_PIXELS, but in one block.
        pixels = self.background()
        old = self.screenshot("old.png", pixels)
        self.paint(pixels, 600, 900, 3, 3, b"\xee\xee\xee")
        self.assertEqual(self.run_main("changed", str(old), str(self.screenshot("new.png", pixels))), check_images.EXIT_CHANGED)

    def test_a_uniform_shift_is_changed(self):
        # 20 levels lighter everywhere: no pixel beyond the delta, but the mean.
        pixels = bytearray(bytes([30, 32, 40]) * (200 * 200))
        old = self.write("old.png", png(200, 200, 2, bytes(pixels)))
        new = self.write("new.png", png(200, 200, 2, bytes(p + 20 for p in pixels)))
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertTrue(check_images.changed(old, new))
        self.assertIn("0 pixels off", output.getvalue())
        self.assertIn("mean difference 20.0000", output.getvalue())

    def test_another_size_is_changed(self):
        old = self.write("old.png", png(10, 20, 2))
        new = self.write("new.png", png(20, 10, 2))
        self.assertEqual(self.run_main("changed", str(old), str(new)), check_images.EXIT_CHANGED)

    def test_same_render_tolerates_edges_and_ignores_hidden_colour(self):
        size = 50
        circle = bytearray()
        for y in range(size):
            for x in range(size):
                inside = (x - 25) ** 2 + (y - 25) ** 2 < 400
                circle += bytes([200, 100, 50, 255]) if inside else bytes([0, 0, 0, 0])
        exported = self.write("icon.png", png(size, size, 6, bytes(circle)))
        rendered = bytearray(circle)
        # The colour under transparent pixels does not count; one edge pixel softer does not either.
        for i in range(0, len(rendered), 4):
            if rendered[i + 3] == 0:
                rendered[i:i + 3] = b"\xff\xff\xff"
        edge = (25 * size + 45) * 4
        rendered[edge + 3] = 128
        self.assertEqual(self.run_main("same-render", str(exported), str(self.write("render.png", png(size, size, 6, bytes(rendered))))), 0)
        # Another colour is another picture.
        recoloured = bytearray(circle)
        for i in range(0, len(recoloured), 4):
            if recoloured[i + 3]:
                recoloured[i:i + 3] = bytes([50, 100, 200])
        self.assertEqual(self.run_main("same-render", str(exported), str(self.write("other.png", png(size, size, 6, bytes(recoloured))))), 1)
        self.assertEqual(self.run_main("same-render", str(exported), str(self.write("small.png", png(10, 10, 6)))), 1)


if __name__ == "__main__":
    unittest.main()
