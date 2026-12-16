#!/usr/bin/env python3
"""Checks the store texts in fastlane/metadata/android (spec 12.7, R5 and R8).

Run: python3 -I .github/store/check_texts.py [metadata folder]

Google Play's limits, in characters: title 30, short description 80, full description 4000,
"What's new" (changelogs/<versionCode>.txt) 500. How Play counts characters outside the Basic
Multilingual Plane is not documented, so this check counts conservatively in UTF-16 code units:
an emoji counts as two.

The rule for whatever uploads these texts (the Play workflows, R7): a text is the content of its
file, UTF-8 without a byte order mark, with line breaks (\\n or \\r\\n) at its end removed; nothing
else is stripped. This check measures exactly that, so a title of 30 characters plus a final line
break fits.

Each language folder needs a title.txt. A missing metadata folder is no error: the store listing
may come later than this check.
"""

import os
import sys
from pathlib import Path

LIMITS = {
    "title.txt": 30,
    "short_description.txt": 80,
    "full_description.txt": 4000,
}
CHANGELOG_LIMIT = 500
BOM = b"\xef\xbb\xbf"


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
                count = length(store_text(path))
            except (ValueError, UnicodeDecodeError) as error:
                problems.append(f"{path}: {error}")
                continue
            status = "ok" if count <= limit else "too long"
            print(f"{path.relative_to(root).as_posix()}: {count} of {limit} characters, {status}")
            if count > limit:
                problems.append(f"{path}: {count} characters, at most {limit} are allowed")
    return problems


def main(argv):
    root = Path(argv[1] if len(argv) > 1 else "fastlane/metadata/android")
    if not root.is_dir():
        print(f"No store texts in {root}; nothing to check.")
        return 0
    problems = check(root)
    in_actions = os.environ.get("GITHUB_ACTIONS") == "true"
    for problem in problems:
        print(f"::error::{problem}" if in_actions else problem)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
