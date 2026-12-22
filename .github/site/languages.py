#!/usr/bin/env python3
"""The languages of the project site and the checks that keep them in step (spec W8, issue #228).

check_site.py runs check(); the self-test is test_languages.py. Only the standard library.

LANGUAGES lists the languages in the order of the language switch; the first is x-default. German
is the source for facts: a translation says what the German page says. PAGES has one row per
page with its file in each language; a language missing from a row has no such page yet (the
legal pages stay English and German until the owner decides, issue #228). A new language is a
new entry in LANGUAGES and a new column in PAGES; the checks then say which page lacks what.

For every page of the site (not 404.html, which holds all languages, nor the proof files of Google
Search Console):
- it is in exactly one row of PAGES, under its language's folder, and every file of a row exists;
- <html lang> is the language of its column;
- its hreflang alternates are exactly the languages of its row plus x-default, which is the page
  of the first language;
- og:locale is its language's, og:locale:alternate the other languages of its row (in order);
- the language switch in the header (<li class="lang"><details>) links every language of
  LANGUAGES, in order, each with hreflang and lang set to its code and its own name as text, to
  the row's page in that language or, where the row has none, to that language's start page;
  the link of the page's own language carries aria-current="true";
- same facts as the German page: the numbers in <main> (every run of digits: prices, times,
  limits, model names, steps) are the same set, and there are as many safety notes
  (class="note"). Words are not compared: that is the review of each translation.
"""

import html
import posixpath
import re

# (code, folder under site/, og:locale, name in its own language)
LANGUAGES = [
    ("en", "", "en_GB", "English"),
    ("de", "de/", "de_DE", "Deutsch"),
    ("es", "es/", "es_ES", "Español"),
]
SOURCE = "de"
BASE = "https://sanieldous.github.io/NapReceiver/"

# One row per page: language code -> file under site/. The start pages come first.
PAGES = [
    {"en": "index.html", "de": "de/index.html", "es": "es/index.html"},
    {"en": "build-your-own-baby-monitor.html", "de": "de/babyphone-selbst-zusammenstellen.html",
     "es": "es/montar-monitor-de-bebe-con-camara-wifi.html"},
    {"en": "camera-clock-without-internet.html", "de": "de/kamera-uhrzeit-ohne-internet.html",
     "es": "es/camara-hora-sin-internet.html"},
    {"en": "tapo-sound-with-phone-locked.html", "de": "de/tapo-ton-bei-gesperrtem-handy.html",
     "es": "es/tapo-sonido-con-telefono-bloqueado.html"},
    {"en": "baby-monitor-without-cloud.html", "de": "de/babyphone-ohne-cloud.html",
     "es": "es/monitor-de-bebe-sin-nube.html"},
    {"en": "baby-monitor-app-faq.html", "de": "de/babyphone-app-haeufige-fragen.html",
     "es": "es/monitor-de-bebe-app-preguntas-frecuentes.html"},
    # Legal pages: a translation is the owner's decision (issue #228).
    {"en": "privacy.html", "de": "de/datenschutz.html"},
    {"en": "legal-notice.html", "de": "de/impressum.html"},
]
# Pages outside the rows: the 404 page carries every language itself.
MULTILINGUAL = {"404.html"}

HTML_LANG = re.compile(r"<html lang=\"([^\"]+)\">")
ALTERNATE = re.compile(r"<link\s+rel=\"alternate\"\s+hreflang=\"([^\"]+)\"\s+href=\"([^\"]+)\"\s*>")
OG_LOCALE = re.compile(r"<meta property=\"og:locale\" content=\"([^\"]*)\">")
OG_ALTERNATE = re.compile(r"<meta property=\"og:locale:alternate\" content=\"([^\"]*)\">")
SWITCH = re.compile(r"<header>.*?<li class=\"lang\">\s*<details>\s*<summary>(.*?)</summary>(.*?)</details>",
                    re.DOTALL)
SWITCH_LINK = re.compile(r"<a href=\"([^\"]*)\" hreflang=\"([^\"]*)\" lang=\"([^\"]*)\"( aria-current=\"true\")?>"
                         r"([^<]*)</a>")
MAIN = re.compile(r"<main\b.*?</main>", re.DOTALL)
NOTE = re.compile(r"class=\"note\"")
DIGITS = re.compile(r"\d+")


def folder(code):
    return next(f for c, f, _, _ in LANGUAGES if c == code)


def start_page(code):
    return PAGES[0][code]


def url(file):
    """The URL of a page; a start page is its folder, as in the canonical (W1d)."""
    return BASE + (file[:-len("index.html")] if file.endswith("index.html") else file)


def link(source, target):
    """The relative link from one page to another; a start page is linked as its folder (./, ../)."""
    here = posixpath.dirname(source) or "."
    if target.endswith("index.html"):
        rel = posixpath.relpath(posixpath.dirname(target) or ".", here)
        return "./" if rel == "." else rel + "/"
    return posixpath.relpath(target, here)


def main_numbers(text):
    """The set of digit runs in the visible text of <main> (tags and their attributes removed)."""
    found = MAIN.search(text)
    body = re.sub(r"<[^>]+>", " ", found.group(0)) if found else ""
    return set(DIGITS.findall(html.unescape(body)))


def check_row(site, row, errors):
    order = [c for c, _, _, _ in LANGUAGES if c in row]
    texts = {}
    for code in order:
        path = site / row[code]
        if not row[code].startswith(folder(code)) or "/" in row[code][len(folder(code)):]:
            errors.append(f"{path}: a page in {code} lies directly in the folder site/{folder(code)}")
        if not path.is_file():
            errors.append(f"{path}: missing; PAGES in languages.py lists it")
            continue
        texts[code] = path.read_text(encoding="utf-8")

    alternates = {code: url(row[code]) for code in order}
    alternates["x-default"] = url(row[LANGUAGES[0][0]])
    locales = {c: loc for c, _, loc, _ in LANGUAGES}
    for code, text in texts.items():
        path = site / row[code]
        lang = HTML_LANG.search(text)
        if not lang or lang.group(1) != code:
            errors.append(f"{path}: <html lang> must be \"{code}\"")
        found = dict(ALTERNATE.findall(text))
        if found != alternates:
            wrong = sorted(k for k in found.keys() | alternates.keys() if found.get(k) != alternates.get(k))
            errors.append(f"{path}: hreflang alternates wrong or missing for {wrong};"
                          f" want {', '.join(f'{k} {v}' for k, v in alternates.items())}")
        og = OG_LOCALE.findall(text)
        if og and og != [locales[code]]:
            errors.append(f"{path}: og:locale must be {locales[code]}, not {og}")
        if og and OG_ALTERNATE.findall(text) != [locales[c] for c in order if c != code]:
            errors.append(f"{path}: og:locale:alternate must be {[locales[c] for c in order if c != code]}")
        check_switch(path, row[code], code, row, text, errors)

    if SOURCE in texts:
        numbers = main_numbers(texts[SOURCE])
        notes = len(NOTE.findall(texts[SOURCE]))
        for code, text in texts.items():
            if code == SOURCE:
                continue
            path = site / row[code]
            mine = main_numbers(text)
            if mine != numbers:
                errors.append(f"{path}: the numbers differ from {row[SOURCE]} (same facts):"
                              f" only here {sorted(mine - numbers)}, only there {sorted(numbers - mine)}")
            if len(NOTE.findall(text)) != notes:
                errors.append(f"{path}: {notes} safety note(s) (class=\"note\") like {row[SOURCE]}")


def check_switch(path, file, code, row, text, errors):
    found = SWITCH.search(text)
    if not found:
        errors.append(f"{path}: the header needs the language switch"
                      f" <li class=\"lang\"><details><summary>…</summary>…</details>")
        return
    summary, body = found.groups()
    if not summary.endswith(next(n for c, _, _, n in LANGUAGES if c == code)):
        errors.append(f"{path}: the <summary> of the language switch ends with the name of the page's language")
    expected = [(link(file, row.get(c, start_page(c))), c, c, ' aria-current="true"' if c == code else "", name)
                for c, _, _, name in LANGUAGES]
    got = SWITCH_LINK.findall(body)
    if got != expected:
        want = ", ".join(f"{name} -> {href}" for href, _, _, _, name in expected)
        errors.append(f"{path}: the language switch must link, in this order: {want}"
                      f" (each with hreflang and lang, aria-current=\"true\" on {code})")


def check(site, pages, errors):
    """pages: every page of the site (check_site.html_pages)."""
    before = len(errors)
    in_rows = {}
    for row in PAGES:
        for code, file in row.items():
            if code not in {c for c, _, _, _ in LANGUAGES}:
                errors.append(f"languages.py: {file} has the unknown language {code}")
            if file in in_rows:
                errors.append(f"languages.py: {file} is in more than one row")
            in_rows[file] = code
    for code, _, _, _ in LANGUAGES:
        if code not in PAGES[0]:
            errors.append(f"languages.py: the first row (the start pages) needs a page in {code}")
    for page in pages:
        rel = page.relative_to(site).as_posix()
        if rel not in in_rows and rel not in MULTILINGUAL:
            errors.append(f"{page}: not in PAGES of .github/site/languages.py; add its row or column")
    if len(errors) > before:
        return  # the table itself is wrong; the page checks would only repeat it
    for row in PAGES:
        check_row(site, row, errors)
