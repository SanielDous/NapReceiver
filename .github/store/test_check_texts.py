#!/usr/bin/env python3
"""Self-test of check_texts.py. Run: python3 -I .github/store/test_check_texts.py"""

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("check_texts", Path(__file__).with_name("check_texts.py"))
check_texts = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_texts)


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="")


class CheckTextsTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name) / "android"

    def tearDown(self):
        self.dir.cleanup()

    def run_main(self, root, site=None):
        # Without a site folder of its own a test checks no addresses (the folder does not exist).
        site = site or Path(self.dir.name) / "no-site"
        with contextlib.redirect_stdout(io.StringIO()):
            return check_texts.main(["check_texts.py", str(root), str(site)])

    def test_missing_folder_passes(self):
        self.assertEqual(self.run_main(self.root), 0)

    def test_texts_at_the_limits_pass(self):
        write(self.root / "en-US" / "title.txt", "t" * 30 + "\n")
        write(self.root / "en-US" / "short_description.txt", "s" * 80 + "\r\n")
        write(self.root / "de-DE" / "title.txt", "ä" * 30)
        write(self.root / "de-DE" / "full_description.txt", "ä" * 4000)
        write(self.root / "de-DE" / "changelogs" / "100.txt", "c" * 500)
        self.assertEqual(self.run_main(self.root), 0)

    def test_emoji_counts_as_two(self):
        write(self.root / "en-US" / "title.txt", "t" * 29 + "\U0001F476")
        self.assertEqual(self.run_main(self.root), 1)

    def test_byte_order_mark_fails(self):
        path = self.root / "en-US" / "title.txt"
        path.parent.mkdir(parents=True)
        path.write_bytes(b"\xef\xbb\xbfNapReceiver")
        self.assertEqual(self.run_main(self.root), 1)

    def test_language_without_title_fails(self):
        write(self.root / "en-US" / "short_description.txt", "short")
        self.assertEqual(self.run_main(self.root), 1)

    def test_each_text_over_its_limit_fails(self):
        cases = {
            "title.txt": 31,
            "short_description.txt": 81,
            "full_description.txt": 4001,
            "changelogs/10402.txt": 501,
        }
        for name, length in cases.items():
            with self.subTest(name=name), tempfile.TemporaryDirectory() as other:
                root = Path(other) / "android"
                write(root / "en-US" / "title.txt", "title")
                write(root / "en-US" / name, "x" * length + "\n")
                self.assertEqual(self.run_main(root), 1)

    def test_line_breaks_inside_count(self):
        write(self.root / "en-US" / "title.txt", "a\n" * 15 + "b")  # 31 characters
        self.assertEqual(self.run_main(self.root), 1)

    def test_tags_count_towards_the_limit(self):
        write(self.root / "en-US" / "title.txt", "title")
        path = self.root / "en-US" / "full_description.txt"
        write(path, "<b>Price:</b>\n" + "x" * (4000 - 14))
        self.assertEqual(self.run_main(self.root), 0)
        write(path, "<b>Price:</b>\n" + "x" * (4000 - 13))
        self.assertEqual(self.run_main(self.root), 1)

    def test_only_the_full_description_may_have_tags(self):
        write(self.root / "en-US" / "title.txt", "title")
        for name in ("title.txt", "short_description.txt", "changelogs/100.txt"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as other:
                root = Path(other) / "android"
                write(root / "en-US" / "title.txt", "title")
                write(root / "en-US" / name, "<b>Price:</b>")
                self.assertEqual(self.run_main(root), 1)

    def test_only_whole_headings_are_bold(self):
        self.assertEqual(check_texts.markup("Text\n<b>Price:</b>\n- a < b, 1 > 0", True), [])
        for line in ("Price:", "<b>Price:", "Price:</b>", "<b>Price</b>:", "<b>Price</b>", "<b></b>", "<i>Price:</i>",
                     "- a <b>bold</b> word", "<b>Price:</b> once", "<b><i>Price:</i></b>", "<b"):
            with self.subTest(line=line):
                self.assertEqual(len(check_texts.markup("Text\n" + line, True)), 1)


LISTING = """Intro with NapReceiver and Tapo C110.*

- Alarm after 30 seconds.
- Android 13 or newer.

* Footnote: https://sanieldous.github.io/NapReceiver/guide.html#internet

<b>Price:</b>
Last line."""
GERMAN = """Einleitung mit NapReceiver und Tapo C110.*

- Alarm nach 30 Sekunden.
- Android 13 oder neuer.

* Fußnote: https://sanieldous.github.io/NapReceiver/de/anleitung.html#internet

<b>Preis:</b>
Letzte Zeile."""
CHANGELOG = "New:\n• one\n• two"


class ListingsAlikeTest(unittest.TestCase):
    """The ten listings against the English one, and the addresses of the site in them."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name) / "android"
        self.site = Path(self.dir.name) / "site"
        write(self.site / "guide.html", '<h2 id="internet">x</h2>')
        write(self.site / "de" / "anleitung.html", '<h2 id="internet">x</h2>')
        write(self.site / "index.html", "<p>x</p>")
        for language, text in (("en-US", LISTING), ("de-DE", GERMAN)):
            write(self.root / language / "title.txt", "NapReceiver")
            write(self.root / language / "full_description.txt", text + "\n")
            write(self.root / language / "changelogs" / "100.txt", CHANGELOG.replace("one", language))

    def tearDown(self):
        self.dir.cleanup()

    def problems(self):
        return check_texts.check_alike(self.root) + check_texts.check_urls(self.root, self.site)

    def german(self, text):
        write(self.root / "de-DE" / "full_description.txt", text)

    def test_alike_listings_pass(self):
        self.assertEqual(self.problems(), [])
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(check_texts.main(["check_texts.py", str(self.root), str(self.site)]), 0)

    def test_a_missing_bullet_fails(self):
        self.german(GERMAN.replace("- Android 13 oder neuer.", "Android 13 oder neuer."))
        self.assertEqual(len(self.problems()), 1)

    def test_a_missing_line_fails(self):
        self.german(GERMAN.replace("\nLetzte Zeile.", ""))
        self.assertEqual(len(self.problems()), 1)

    def test_a_heading_that_is_not_bold_fails(self):
        self.german(GERMAN.replace("<b>Preis:</b>", "Preis:"))
        self.assertEqual(len(self.problems()), 1)

    def test_another_number_fails(self):
        self.german(GERMAN.replace("30 Sekunden", "60 Sekunden"))
        problems = self.problems()
        self.assertEqual(len(problems), 1)
        self.assertIn("numbers", problems[0])

    def test_a_missing_model_or_name_fails(self):
        self.german(GERMAN.replace("Tapo C110", "C110"))
        self.assertEqual(len(self.problems()), 1)
        self.german(GERMAN.replace("C110", "Kamera"))
        self.assertEqual(len(self.problems()), 1)

    def test_numbers_in_addresses_do_not_count(self):
        self.german(GERMAN.replace("anleitung.html", "anleitung.html?v=2").replace("#internet", ""))
        self.assertEqual(check_texts.check_alike(self.root), [])

    def test_a_changelog_with_another_shape_fails(self):
        write(self.root / "de-DE" / "changelogs" / "100.txt", "Neu:\n• eins")
        self.assertEqual(len(self.problems()), 1)

    def test_an_address_without_page_or_id_fails(self):
        self.german(GERMAN.replace("#internet", "#internett"))
        self.assertEqual(len(self.problems()), 1)
        self.german(GERMAN.replace("de/anleitung.html", "de/fehlt.html"))
        self.assertEqual(len(self.problems()), 1)

    def test_the_home_page_of_the_site_is_its_index(self):
        self.german(GERMAN.replace("de/anleitung.html#internet", ""))
        self.assertEqual(check_texts.check_urls(self.root, self.site), [])
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(check_texts.main(["check_texts.py", str(self.root), str(self.site)]), 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
