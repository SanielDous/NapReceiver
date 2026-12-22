#!/usr/bin/env python3
"""Self-test of outside.py. Run from the repository root: python3 -I .github/site/test_outside.py"""

import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
sys.path.insert(0, str(Path(__file__).resolve().parent))
import outside  # noqa: E402

HEAD = (
    '<!DOCTYPE html><html lang="en"><head><meta charset="utf-8">'
    '<link rel="canonical" href="https://sanieldous.github.io/NapReceiver/guide.html">'
    '<link rel="alternate" hreflang="de" href="https://sanieldous.github.io/NapReceiver/de/anleitung.html">'
    '<link rel="stylesheet" href="style.css"><link rel="icon" href="icon.svg" type="image/svg+xml">'
    '<meta property="og:image" content="https://sanieldous.github.io/NapReceiver/og-en.jpg">'
)
BODY = (
    '</head><body><a href="https://play.google.com/store/apps/details?id=x">Google Play</a>'
    '<img src="img/app.png" srcset="img/app.png 1x, img/app@2x.png 2x" width="1" height="1" alt="">'
    '<svg><use href="#glyph"></use></svg><p style="background: url(img/dot.svg)">Text</p></body></html>'
)


def problems(head_extra="", body_extra=""):
    return outside.page_problems(HEAD + head_extra + BODY.replace("</body>", body_extra + "</body>"), "page.html")


class OutsideTest(unittest.TestCase):
    def test_the_site_as_it_is_passes(self):
        self.assertEqual([], problems())

    def test_a_stylesheet_from_elsewhere_fails(self):
        self.assertEqual(1, len(problems('<link rel="stylesheet" href="https://fonts.example.com/css?family=X">')))
        self.assertEqual(1, len(problems('<link rel="stylesheet" href="//cdn.example.com/x.css">')))
        self.assertEqual(1, len(problems('<link rel="preconnect" href="https://fonts.example.com">')))
        # An alternate of the site itself is fine, one elsewhere is not.
        self.assertEqual(1, len(problems('<link rel="alternate" type="application/rss+xml" href="https://example.com/feed">')))

    def test_import_and_url_from_elsewhere_fail(self):
        for css in (
            '@import url("https://fonts.example.com/x.css");',
            "@import 'https://fonts.example.com/x.css';",
            "@font-face { font-family: X; src: url(https://fonts.example.com/x.woff2); }",
            "body { background: url( '//example.com/x.png' ); }",
        ):
            found = outside.css_problems(css, "style.css")
            self.assertEqual(1, len(found), (css, found))
        self.assertEqual(1, len(problems("<style>@import 'https://example.com/x.css';</style>")))
        self.assertEqual(1, len(problems(body_extra='<p style="background:url(https://example.com/x.png)">x</p>')))
        # Local files, data: and a comment are fine.
        self.assertEqual([], outside.css_problems(
            "@import 'print.css'; a { background: url(img/x.svg) } b { background: url(data:image/png;base64,AA==) }"
            " /* url(https://example.com/old.png) */", "style.css"))

    def test_a_form_that_sends_elsewhere_fails(self):
        self.assertEqual(1, len(problems(body_extra='<form action="https://example.com/collect" method="post"></form>')))
        self.assertEqual(1, len(problems(body_extra='<form><button formaction="https://example.com/x">Go</button></form>')))
        self.assertEqual([], problems(body_extra='<form action="search.html"></form>'))

    def test_media_plugins_base_and_refresh_fail(self):
        for tag in ('<video src="v.mp4"></video>', '<audio></audio>', '<object></object>', '<embed src="x.swf">'):
            self.assertEqual(1, len(problems(body_extra=tag)), tag)
        self.assertTrue(problems('<base href="https://example.com/">'))
        self.assertTrue(problems('<base href="other/">'))
        self.assertEqual(1, len(problems('<meta http-equiv="refresh" content="0; url=https://example.com/">')))

    def test_sources_from_elsewhere_fail(self):
        self.assertEqual(1, len(problems(body_extra='<img src="https://example.com/pixel.gif" alt="">')))
        self.assertEqual(1, len(problems(body_extra='<img src="x.png" srcset="https://example.com/x.png 2x" alt="">')))
        self.assertEqual([], problems(body_extra='<img src="data:image/png;base64,AA==" alt="">'))

    def test_check_reads_pages_and_stylesheets(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder)
            (site / "index.html").write_text(HEAD + BODY, encoding="utf-8")
            (site / "style.css").write_text("@import url(https://example.com/x.css);", encoding="utf-8")
            errors = []
            outside.check(site, [site / "index.html"], errors)
            self.assertEqual(1, len(errors), errors)
            self.assertIn("style.css", errors[0])


if __name__ == "__main__":
    unittest.main()
