#!/usr/bin/env python3
"""Self-test of languages.py. Run from the repository root: python3 -I .github/site/test_languages.py"""

import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_site  # noqa: E402
import languages  # noqa: E402

LANGUAGES = [("en", "", "en_GB", "English"), ("de", "de/", "de_DE", "Deutsch"), ("es", "es/", "es_ES", "Español")]
PAGES = [
    {"en": "index.html", "de": "de/index.html", "es": "es/index.html"},
    {"en": "guide.html", "de": "de/anleitung.html", "es": "es/guia.html"},
    {"en": "privacy.html", "de": "de/datenschutz.html"},
]


def page(row, code, main="<p>5 € and 30 seconds.</p>", notes=1, switch=None, alternates=None, lang=None,
         title="Monitor for 5 €", label=None, og=True, status=0, footer=None):
    """A minimal page as languages.py wants it, with parts to break."""
    file = row[code]
    if footer is None:
        footer = "" if code in ("en", "de") else (
            f'<footer><ul><li><a href="{languages.link(file, "privacy.html")}" hreflang="en">Privacidad (en inglés)</a>'
            f'</li></ul></footer>\n')
    order = [c for c, _, _, _ in LANGUAGES if c in row]
    if alternates is None:
        alternates = [(c, languages.url(row[c])) for c in order] + [("x-default", languages.url(row["en"]))]
    head = f"  <title>{title}</title>\n"
    head += "".join(f'  <link rel="alternate" hreflang="{c}" href="{u}">\n' for c, u in alternates)
    locales = {c: loc for c, _, loc, _ in LANGUAGES}
    head += f'  <meta property="og:title" content="{title}">\n'
    if og:
        head += f'  <meta property="og:locale" content="{locales[code]}">\n'
        head += "".join(f'  <meta property="og:locale:alternate" content="{locales[c]}">\n' for c in order if c != code)
    if switch is None:
        switch = [(languages.link(file, row.get(c, PAGES[0][c])), c, n) for c, _, _, n in LANGUAGES]
    links = "".join(f'<li><a href="{h}" hreflang="{c}" lang="{c}"{" aria-current=\"true\"" if c == code else ""}>'
                    f'{n}</a></li>\n' for h, c, n in switch)
    name = next(n for c, _, _, n in LANGUAGES if c == code)
    return (f'<!DOCTYPE html>\n<html lang="{lang or code}">\n<head>\n{head}</head>\n<body>\n<header>\n<nav><ul>\n'
            f'<li class="lang">\n<details>\n<summary><span class="visually-hidden">{label or languages.LABELS[code]}: </span>{name}</summary>\n'
            f'<ul>\n{links}</ul>\n</details>\n</li>\n</ul></nav>\n</header>\n<main>\n'
            + '<p class="status">Not available yet.</p>\n' * status
            + '<div class="note" role="note"><p>Not a medical device.</p></div>\n' * notes
            + f'{main}\n</main>\n{footer}</body>\n</html>\n')


class LanguagesTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.site = Path(self.dir.name)
        self.saved = languages.LANGUAGES, languages.PAGES, languages.MULTILINGUAL, languages.LEGAL_PAGES
        languages.LANGUAGES, languages.PAGES, languages.MULTILINGUAL = LANGUAGES, PAGES, {"404.html"}
        languages.LEGAL_PAGES = {"privacy.html"}
        for row in PAGES:
            for code in row:
                self.write(row[code], page(row, code))
        self.write("404.html", "<!DOCTYPE html>\n<html lang=\"en\"></html>\n")

    def tearDown(self):
        languages.LANGUAGES, languages.PAGES, languages.MULTILINGUAL, languages.LEGAL_PAGES = self.saved
        self.dir.cleanup()

    def write(self, rel, text):
        path = self.site / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")

    def errors(self):
        errors = []
        languages.check(self.site, sorted(self.site.rglob("*.html")), errors)
        return errors

    def assertError(self, fragment):
        errors = self.errors()
        self.assertTrue(any(fragment in e for e in errors), f"no error with {fragment!r} in {errors}")

    def test_consistent_site_passes(self):
        self.assertEqual(self.errors(), [])

    def test_links_are_relative_and_start_pages_are_folders(self):
        self.assertEqual(languages.link("index.html", "de/index.html"), "de/")
        self.assertEqual(languages.link("de/index.html", "index.html"), "../")
        self.assertEqual(languages.link("es/index.html", "es/index.html"), "./")
        self.assertEqual(languages.link("es/guia.html", "de/anleitung.html"), "../de/anleitung.html")
        self.assertEqual(languages.link("privacy.html", "es/index.html"), "es/")
        self.assertEqual(languages.url("es/index.html"), "https://sanieldous.github.io/NapReceiver/es/")

    def test_page_outside_the_table_fails(self):
        self.write("es/extra.html", page(PAGES[0], "es"))
        self.assertError("not in PAGES")

    def test_missing_translation_fails(self):
        (self.site / "es/guia.html").unlink()
        self.assertError("guia.html: missing")

    def test_wrong_html_lang_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", lang="en"))
        self.assertError("<html lang> must be \"es\"")

    def test_missing_hreflang_fails(self):
        row = PAGES[1]
        self.write("de/anleitung.html", page(row, "de", alternates=[
            ("en", languages.url(row["en"])), ("de", languages.url(row["de"])), ("x-default", languages.url(row["en"]))]))
        self.assertError("hreflang alternates")

    def test_switch_without_a_language_fails(self):
        row = PAGES[1]
        switch = [(languages.link(row["en"], row[c]), c, n) for c, _, _, n in LANGUAGES[:2]]
        self.write("guide.html", page(row, "en", switch=switch))
        self.assertError("the language switch must link")

    def test_switch_in_another_order_fails(self):
        row = PAGES[1]
        switch = [(languages.link(row["en"], row[c]), c, n) for c, _, _, n in reversed(LANGUAGES)]
        self.write("guide.html", page(row, "en", switch=switch))
        self.assertError("the language switch must link")

    def test_legal_page_without_spanish_links_the_spanish_start_page(self):
        text = (self.site / "privacy.html").read_text(encoding="utf-8")
        self.assertIn('<a href="es/" hreflang="es" lang="es">Español</a>', text)
        self.assertNotIn('hreflang="es" href=', text)  # no Spanish alternate: there is no such page
        self.assertEqual(self.errors(), [])

    def test_other_numbers_than_german_fail(self):
        self.write("es/guia.html", page(PAGES[1], "es", main="<p>7 € y 30 segundos.</p>"))
        self.assertError("the numbers in <main> differ from de/anleitung.html")

    def test_numbers_in_attributes_do_not_count(self):
        self.write("es/guia.html", page(PAGES[1], "es", main='<p data-n="9">5 € y 30 segundos.</p>'))
        self.assertEqual(self.errors(), [])

    def test_missing_safety_note_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", notes=0))
        self.assertError("safety note")

    def test_a_number_moved_to_another_figure_fails(self):
        # 30 occurs already, so only counting finds a price changed from 5 € to 30 €.
        self.write("es/guia.html", page(PAGES[1], "es", main="<p>30 € y 30 segundos.</p>"))
        self.assertError("5: 0 here, 1 there")

    def test_ignored_strings_do_not_count(self):
        self.write("es/guia.html", page(PAGES[1], "es", main="<p>5 € y 30 segundos (IPv4).</p>"))
        self.assertEqual(self.errors(), [])

    def test_other_price_in_the_title_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", title="Monitor por 7 €"))
        self.assertError("the numbers in the head and JSON-LD differ")

    def test_missing_status_line_fails(self):
        for code in ("en", "de"):
            self.write(PAGES[1][code], page(PAGES[1], code, status=1))
        self.assertError("status line")

    def test_missing_og_locale_fails_when_there_is_og_title(self):
        self.write("es/guia.html", page(PAGES[1], "es", og=False))
        self.assertError("og:locale must be es_ES")

    def test_hreflang_twice_fails(self):
        row = PAGES[1]
        alternates = [(c, languages.url(row[c])) for c in ("en", "de", "es")] + [
            ("es", languages.url(row["es"])), ("x-default", languages.url(row["en"]))]
        self.write("es/guia.html", page(row, "es", alternates=alternates))
        self.assertError("an hreflang appears twice")

    def test_summary_label_in_another_language_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", label="Language"))
        self.assertError("the <summary> of the language switch must be")

    def test_spanish_page_without_the_english_legal_link_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", footer="<footer><ul></ul></footer>\n"))
        self.assertError("the <footer> must link ../privacy.html")

    def test_spanish_legal_link_that_does_not_say_english_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", footer=(
            '<footer><ul><li><a href="../privacy.html" hreflang="en">Privacidad</a></li></ul></footer>\n')))
        self.assertError("(en inglés)")

    def test_language_without_its_words_for_in_english_fails(self):
        saved = languages.IN_ENGLISH
        languages.IN_ENGLISH = {}
        try:
            self.assertError("IN_ENGLISH needs the words")
        finally:
            languages.IN_ENGLISH = saved

    def test_spanish_legal_link_without_hreflang_fails(self):
        self.write("es/guia.html", page(PAGES[1], "es", footer=(
            '<footer><ul><li><a href="../privacy.html">Privacidad (en inglés)</a></li></ul></footer>\n')))
        self.assertError("the <footer> must link ../privacy.html")

    def test_translated_legal_page_fails(self):
        languages.PAGES = PAGES[:2] + [{"en": "privacy.html", "de": "de/datenschutz.html", "es": "es/privacidad.html"}]
        self.write("es/privacidad.html", page(languages.PAGES[2], "es"))
        self.assertError("stays in de and en only")

    def test_the_real_site_passes(self):
        languages.LANGUAGES, languages.PAGES, languages.MULTILINGUAL, languages.LEGAL_PAGES = self.saved
        site = Path(__file__).resolve().parents[2] / "site"
        errors = []
        languages.check(site, check_site.html_pages(site), errors)
        self.assertEqual(errors, [])


if __name__ == "__main__":
    unittest.main(verbosity=2)
