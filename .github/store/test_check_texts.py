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

    def run_main(self, root):
        with contextlib.redirect_stdout(io.StringIO()):
            return check_texts.main(["check_texts.py", str(root)])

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


if __name__ == "__main__":
    unittest.main(verbosity=2)
