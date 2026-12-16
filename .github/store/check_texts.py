#!/usr/bin/env python3
"""Checks the lengths of the store texts in fastlane/metadata/android (spec 12.7, R5 and R8).

Run: python3 -I .github/store/check_texts.py [metadata folder]

Google Play's limits, in characters: title 30, short description 80, full description 4000,
"What's new" (changelogs/<versionCode>.txt) 500. A final line break does not count. A missing
folder is no error: the store listing may come later than this check.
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


def text_length(path):
    text = path.read_text(encoding="utf-8")
    return len(text.rstrip("\r\n"))


def check(root):
    """Returns the list of problems, one line each; empty when all texts fit."""
    problems = []
    for language in sorted(p for p in root.iterdir() if p.is_dir()):
        files = [(language / name, limit) for name, limit in LIMITS.items()]
        changelogs = language / "changelogs"
        if changelogs.is_dir():
            files += [(p, CHANGELOG_LIMIT) for p in sorted(changelogs.glob("*.txt"))]
        for path, limit in files:
            if not path.is_file():
                continue
            length = text_length(path)
            status = "ok" if length <= limit else "too long"
            print(f"{path.relative_to(root).as_posix()}: {length} of {limit} characters, {status}")
            if length > limit:
                problems.append(f"{path}: {length} characters, at most {limit} are allowed")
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
