#!/usr/bin/env python3
"""The languages of the project site and the checks that keep them in step (spec W9, issue #228).

check_site.py runs check(); the self-test is test_languages.py. Only the standard library.

LANGUAGES lists the languages in the order of the language switch; the first is x-default. German
is the source for facts: a translation says what the German page says. PAGES has one row per
page with its file in each language; a language missing from a row has no such page yet. The
legal pages (LEGAL_PAGES) stay English and German for good (owner's decision of 22 Dec 2026, issue
#262). A new language is a new entry in LANGUAGES, a new column in PAGES and its words for
"(in English)" in IN_ENGLISH; the checks then say which page lacks what.

For every page of the site (not 404.html, which holds all languages, nor the proof files of Google
Search Console):
- it is in exactly one row of PAGES, under its language's folder, and every file of a row exists;
- <html lang> is the language of its column;
- its hreflang alternates are exactly the languages of its row plus x-default, which is the page
  of the first language;
- no hreflang twice;
- a page with og:title has og:locale, its language's, and og:locale:alternate, the other
  languages of its row (in order);
- the language switch in the header (<li class="lang"><details>) has the summary
  <span class="visually-hidden">LABEL: </span>NAME in the page's language and links every
  language of LANGUAGES, in order, each with hreflang and lang set to its code and its own name
  as text, to the row's page in that language or, where the row has none, to that language's
  start page; the link of the page's own language carries aria-current="true";
- same facts as the German page: every run of digits (prices, times, limits, model names,
  steps) occurs as often in <main> as on the German page, and the head (title, description,
  og:title, og:description and the name, headline, text and description of the JSON-LD) names
  the same figures (how often may differ: titles are worded per language); there are as many safety notes (class="note") and status lines (class="status").
- legal pages: their rows have English and German only; every page in another language links each
  English legal page in its <footer> with hreflang="en" and that language's IN_ENGLISH in the
  link text, such as "Privacidad (en inglés)".
  Before counting, the strings in IGNORED are removed, each a named exception. Not checked:
  numbers written as words ("una semana", "sechs Schritte", "dreimal": the refund period is
  one of them), numbers in alt texts and the wording itself. That is the review of each
  translation.
"""

import html
import json
import posixpath
import re
from collections import Counter

# (code, folder under site/, og:locale, name in its own language)
LANGUAGES = [
    ("en", "", "en_GB", "English"),
    ("de", "de/", "de_DE", "Deutsch"),
    ("es", "es/", "es_ES", "Español"),
]
# The hidden word before the name in the switch's summary, in each language.
LABELS = {"en": "Language", "de": "Sprache", "es": "Idioma"}
SOURCE = "de"
# The legal pages (W2) and their languages: English and German only, for good (issue #262).
LEGAL_PAGES = {"privacy.html", "legal-notice.html"}
LEGAL_LANGUAGES = {"en", "de"}
# Every other language links the English legal pages with these words in the link text.
IN_ENGLISH = {"es": "(en inglés)"}
# Strings removed before the numbers are counted, with the reason.
IGNORED = {
    "IPv4": "a FRITZ!Box menu name; the en and es guides quote the German name besides their own",
}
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
    # Legal pages: English and German only, for good (owner's decision of 22 Dec 2026, issue #262).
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
FOOTER = re.compile(r"<footer>.*?</footer>", re.DOTALL)
HEAD_TEXT = re.compile(r"<title>(.*?)</title>|<meta (?:name=\"description\"|property=\"og:(?:title|description)\")"
                       r" content=\"([^\"]*)\">", re.DOTALL)
JSON_LD = re.compile(r"<script type=\"application/ld\+json\">(.*?)</script>", re.DOTALL)
JSON_TEXT_KEYS = {"name", "headline", "text", "description"}
OG_TITLE = re.compile(r"<meta property=\"og:title\"")
NOTE = re.compile(r"class=\"note\"")
STATUS = re.compile(r"class=\"status\"")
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


def numbers(text):
    """How often each run of digits occurs in a text, without the IGNORED strings."""
    for ignored in IGNORED:
        text = text.replace(ignored, " ")
    return Counter(DIGITS.findall(text))


def main_numbers(text):
    """The digit runs in the visible text of <main> (tags and their attributes removed)."""
    found = MAIN.search(text)
    body = re.sub(r"<[^>]+>", " ", found.group(0)) if found else ""
    return numbers(html.unescape(body))


def json_texts(value, key=None):
    if isinstance(value, dict):
        for k, v in value.items():
            yield from json_texts(v, k)
    elif isinstance(value, list):
        for v in value:
            yield from json_texts(v, key)
    elif isinstance(value, str) and key in JSON_TEXT_KEYS:
        yield value


def head_numbers(text):
    """The digit runs in title, description, og:title, og:description and the JSON-LD texts."""
    parts = [a or b for a, b in HEAD_TEXT.findall(text.split("<body", 1)[0])]
    for block in JSON_LD.findall(text):
        try:
            parts.extend(json_texts(json.loads(block)))
        except json.JSONDecodeError:
            pass  # check_site.py reports it
    return numbers(html.unescape(" ".join(parts)))


def difference(mine, theirs):
    """Readable difference of two counts: digit run -> (here, German)."""
    return ", ".join(f"{n}: {mine[n]} here, {theirs[n]} there"
                     for n in sorted(mine.keys() | theirs.keys(), key=lambda s: (len(s), s)) if mine[n] != theirs[n])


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
        pairs = ALTERNATE.findall(text)
        found = dict(pairs)
        if len(found) != len(pairs):
            errors.append(f"{path}: an hreflang appears twice")
        if found != alternates:
            wrong = sorted(k for k in found.keys() | alternates.keys() if found.get(k) != alternates.get(k))
            errors.append(f"{path}: hreflang alternates wrong or missing for {wrong};"
                          f" want {', '.join(f'{k} {v}' for k, v in alternates.items())}")
        og = OG_LOCALE.findall(text)
        needs_og = bool(og) or bool(OG_TITLE.search(text))
        if needs_og and og != [locales[code]]:
            errors.append(f"{path}: og:locale must be {locales[code]}, not {og}")
        if needs_og and OG_ALTERNATE.findall(text) != [locales[c] for c in order if c != code]:
            errors.append(f"{path}: og:locale:alternate must be {[locales[c] for c in order if c != code]}")
        check_switch(path, row[code], code, row, text, errors)
        if code not in LEGAL_LANGUAGES:
            check_legal_links(path, row[code], code, text, errors)

    if SOURCE in texts:
        source = texts[SOURCE]
        for code, text in texts.items():
            if code == SOURCE:
                continue
            path = site / row[code]
            for where, count in (("<main>", main_numbers), ("the head and JSON-LD", head_numbers)):
                mine, theirs = count(text), count(source)
                if where != "<main>":  # titles are worded per language: each figure, not how often
                    mine, theirs = Counter(set(mine)), Counter(set(theirs))
                if mine != theirs:
                    errors.append(f"{path}: the numbers in {where} differ from {row[SOURCE]} (same facts):"
                                  f" {difference(mine, theirs)}")
            for what, pattern in (("safety note(s) (class=\"note\")", NOTE), ("status line(s) (class=\"status\")", STATUS)):
                want = len(pattern.findall(source))
                if len(pattern.findall(text)) != want:
                    errors.append(f"{path}: {want} {what} like {row[SOURCE]}")


def check_switch(path, file, code, row, text, errors):
    found = SWITCH.search(text)
    if not found:
        errors.append(f"{path}: the header needs the language switch"
                      f" <li class=\"lang\"><details><summary>…</summary>…</details>")
        return
    summary, body = found.groups()
    name = next(n for c, _, _, n in LANGUAGES if c == code)
    want_summary = f'<span class="visually-hidden">{LABELS[code]}: </span>{name}'
    if summary != want_summary:
        errors.append(f"{path}: the <summary> of the language switch must be {want_summary}")
    expected = [(link(file, row.get(c, start_page(c))), c, c, ' aria-current="true"' if c == code else "", name)
                for c, _, _, name in LANGUAGES]
    got = SWITCH_LINK.findall(body)
    if got != expected:
        want = ", ".join(f"{name} -> {href}" for href, _, _, _, name in expected)
        errors.append(f"{path}: the language switch must link, in this order: {want}"
                      f" (each with hreflang and lang, aria-current=\"true\" on {code})")


def check_legal_links(path, file, code, text, errors):
    """A page in a language without legal pages links the English ones, saying they are English."""
    found = FOOTER.search(text)
    footer = found.group(0) if found else ""
    for legal in sorted(LEGAL_PAGES):
        href = re.escape(link(file, legal))
        words = re.escape(IN_ENGLISH.get(code, "(in English)"))
        if not re.search(rf"<a href=\"{href}\" hreflang=\"en\">[^<]*{words}</a>", footer):
            errors.append(f"{path}: the <footer> must link {link(file, legal)} with hreflang=\"en\" and"
                          f" \"{IN_ENGLISH.get(code, '(in English)')}\" in the link text (legal pages stay"
                          f" English and German, issue #262)")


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
        if code not in LABELS:
            errors.append(f"languages.py: LABELS needs the word for the switch in {code}")
        if code not in PAGES[0]:
            errors.append(f"languages.py: the first row (the start pages) needs a page in {code}")
        if code not in LEGAL_LANGUAGES and code not in IN_ENGLISH:
            errors.append(f"languages.py: IN_ENGLISH needs the words for \"(in English)\" in {code}")
    for row in PAGES:
        if row.get(LANGUAGES[0][0]) in LEGAL_PAGES and set(row) != LEGAL_LANGUAGES:
            errors.append(f"languages.py: the legal page {row.get(LANGUAGES[0][0])} stays in"
                          f" {' and '.join(sorted(LEGAL_LANGUAGES))} only (issue #262), not in {sorted(row)}")
    for page in pages:
        rel = page.relative_to(site).as_posix()
        if rel not in in_rows and rel not in MULTILINGUAL:
            errors.append(f"{page}: not in PAGES of .github/site/languages.py; add its row or column")
    if len(errors) > before:
        return  # the table itself is wrong; the page checks would only repeat it
    for row in PAGES:
        check_row(site, row, errors)
