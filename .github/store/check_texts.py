#!/usr/bin/env python3
"""Checks the store texts in fastlane/metadata/android (spec 12.7, R5 and R8).

Run: python3 -I .github/store/check_texts.py [metadata folder] [site folder]

Google Play's limits, in characters: title 30, short description 80, full description 4000,
"What's new" (changelogs/<versionCode>.txt) 500. How Play counts characters outside the Basic
Multilingual Plane is not documented, so this check counts conservatively in UTF-16 code units:
an emoji counts as two.

The rule for whatever uploads these texts (the Play workflows, R7): a text is the content of its
file, UTF-8 without a byte order mark, with line breaks (\\n or \\r\\n) at its end removed; nothing
else is stripped. This check measures exactly that, so a title of 30 characters plus a final line
break fits. Tags count like any other characters.

Markup (issue #376): the headings of full_description.txt are bold, each a line of its own of the
form <b>Heading:</b>. No other tag is allowed there, and none at all in the other texts, which
Google Play shows as they are.

Each language folder needs a title.txt. A missing metadata folder is no error: the store listing
may come later than this check.

The languages against each other (review of the public texts, December 2026): every
full_description.txt has the shape of the English one (en-US), line by line: an empty line, a
bullet ("- "), a footnote ("* "), a bold heading or other text in the same places. It holds the same numbers, as
often (C110, 30 seconds, Android 13; the numbers of a web address do not count), and every name of
NAMES the English one holds. A changelog has as many lines and bullets ("•" or "- ") as the English
one of the same version code. Every address of the project site in a store text leads to a page
under the site folder (default: site, skipped if it does not exist) and, with #, to an id there.
.github/site/check_facts.py compares the numbers of the English and German texts with the code.
"""

import html
import os
import re
import sys
from collections import Counter
from pathlib import Path

LIMITS = {
    "title.txt": 30,
    "short_description.txt": 80,
    "full_description.txt": 4000,
}
CHANGELOG_LIMIT = 500
BOM = b"\xef\xbb\xbf"
REFERENCE = "en-US"
NAMES = ["NapReceiver", "TP-Link", "Tapo", "Reolink", "Ring", "Blink", "Arlo", "Google Nest", "Google Play",
         "ONVIF", "RTSP", "E1 Pro", "Android"]
SITE_URL = "https://sanieldous.github.io/NapReceiver/"
URL = re.compile(r"https?://\S+")
NUMBER = re.compile(r"\d+")
HEADING = re.compile(r"<b>[^<>\s][^<>]*:</b>")
TAG = re.compile(r"</?[A-Za-z][^>\n]*>?")
ID = re.compile(r"\bid=\"([^\"]+)\"")


def store_text(path):
    """The text as the uploader sends it; raises ValueError for a byte order mark."""
    data = path.read_bytes()
    if data.startswith(BOM):
        raise ValueError("starts with a byte order mark; save it as UTF-8 without one")
    return data.decode("utf-8").rstrip("\r\n")


def length(text):
    return len(text.encode("utf-16-le")) // 2


def check(root):
    """Returns the list of problems, one line each; empty when all texts fit."""
    problems = []
    for language in sorted(p for p in root.iterdir() if p.is_dir()):
        if not (language / "title.txt").is_file():
            problems.append(f"{language}: no title.txt")
        files = [(language / name, limit) for name, limit in LIMITS.items()]
        changelogs = language / "changelogs"
        if changelogs.is_dir():
            files += [(p, CHANGELOG_LIMIT) for p in sorted(changelogs.glob("*.txt"))]
        for path, limit in files:
            if not path.is_file():
                continue
            try:
                text = store_text(path)
            except (ValueError, UnicodeDecodeError) as error:
                problems.append(f"{path}: {error}")
                continue
            count = length(text)
            status = "ok" if count <= limit else "too long"
            print(f"{path.relative_to(root).as_posix()}: {count} of {limit} characters, {status}")
            if count > limit:
                problems.append(f"{path}: {count} characters, at most {limit} are allowed")
            problems += [f"{path}: {problem}" for problem in markup(text, path.name == "full_description.txt")]
    return problems


def markup(text, headings):
    """Tags that are not allowed and, where headings are bold, headings that are not."""
    problems = []
    for number, line in enumerate(text.split("\n"), 1):
        line = line.rstrip("\r")
        if headings and HEADING.fullmatch(line):
            continue
        tag = TAG.search(line)
        if tag:
            allowed = "only a whole line <b>Heading:</b> may have tags" if headings else "this text must stay plain"
            problems.append(f"line {number} holds the tag {tag.group()}; {allowed}")
        elif headings and shape(line) == "t" and line.rstrip().endswith(":"):
            problems.append(f"line {number} is a heading without <b>…</b>: {line}")
    return problems


def read(path):
    try:
        return store_text(path)
    except (ValueError, UnicodeDecodeError):
        return None  # check() reports it


def shape(text):
    """One letter per line: e empty, b bullet, f footnote, h bold heading, t other text."""
    kinds = []
    for line in text.split("\n"):
        line = line.rstrip("\r")
        if not line.strip():
            kinds.append("e")
        elif line.startswith(("- ", "• ")):
            kinds.append("b")
        elif line.startswith("* "):
            kinds.append("f")
        elif HEADING.fullmatch(line):
            kinds.append("h")
        else:
            kinds.append("t")
    return "".join(kinds)


def numbers(text):
    return Counter(NUMBER.findall(URL.sub("", text)))


def check_alike(root):
    """The listings of all languages against the English one; returns the list of problems."""
    problems = []
    reference = root / REFERENCE
    english = read(reference / "full_description.txt") if (reference / "full_description.txt").is_file() else None
    languages = sorted(p for p in root.iterdir() if p.is_dir() and p.name != REFERENCE)
    if english is not None:
        names = [n for n in NAMES if n in english]
        for language in languages:
            path = language / "full_description.txt"
            text = read(path) if path.is_file() else None
            if text is None:
                continue
            if shape(text) != shape(english):
                problems.append(f"{path}: the lines differ in kind from {REFERENCE} "
                                f"(empty, bullet, footnote, heading, text): {shape(text)} instead of {shape(english)}")
            if numbers(text) != numbers(english):
                problems.append(f"{path}: the numbers differ from {REFERENCE}: "
                                f"{sorted(numbers(text).elements())} instead of {sorted(numbers(english).elements())}")
            missing = [n for n in names if n not in text]
            if missing:
                problems.append(f"{path}: {', '.join(missing)} missing, which {REFERENCE} names")
    changelogs = reference / "changelogs"
    if changelogs.is_dir():
        for english_log in sorted(changelogs.glob("*.txt")):
            english_text = read(english_log)
            if english_text is None:
                continue
            for language in languages:
                path = language / "changelogs" / english_log.name
                text = read(path) if path.is_file() else None
                if text is not None and shape(text) != shape(english_text):
                    problems.append(f"{path}: the lines differ in kind from {REFERENCE} "
                                    f"(empty, bullet, text): {shape(text)} instead of {shape(english_text)}")
    return problems


def check_urls(root, site):
    """Every address of the project site in a store text leads to a page and, with #, to its id."""
    problems = []
    ids = {}
    for path in sorted(root.rglob("*.txt")):
        text = read(path)
        if text is None:
            continue
        for url in URL.findall(text):
            url = url.rstrip(".,;:)")
            if not url.startswith(SITE_URL):
                continue
            rel, _, fragment = url[len(SITE_URL):].partition("#")
            page = site / (rel + "index.html" if rel == "" or rel.endswith("/") else rel)
            if not page.is_file():
                problems.append(f"{path}: {url} leads to no page ({page})")
                continue
            if fragment:
                if page not in ids:
                    ids[page] = set(ID.findall(html.unescape(page.read_text(encoding="utf-8"))))
                if fragment not in ids[page]:
                    problems.append(f"{path}: {url} leads to no id {fragment!r} in {page}")
    return problems


def main(argv):
    root = Path(argv[1] if len(argv) > 1 else "fastlane/metadata/android")
    site = Path(argv[2] if len(argv) > 2 else "site")
    if not root.is_dir():
        print(f"No store texts in {root}; nothing to check.")
        return 0
    problems = check(root) + check_alike(root)
    if site.is_dir():
        problems += check_urls(root, site)
    in_actions = os.environ.get("GITHUB_ACTIONS") == "true"
    for problem in problems:
        print(f"::error::{problem}" if in_actions else problem)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
