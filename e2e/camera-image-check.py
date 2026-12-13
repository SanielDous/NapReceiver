#!/usr/bin/env python3
"""Says whether Docker Hub has a newer release of the test camera image than the one pinned in
start-camera.sh. For the summary of the nightly run only: it changes nothing and never fails.

Usage: camera-image-check.py [--out FILE]
"""

import json
import re
import sys
import urllib.request
from pathlib import Path

SCRIPT = Path(__file__).with_name("start-camera.sh")
PINNED = re.compile(r"^image=([\w./-]+):(\d+)\.(\d+)\.(\d+)(-[\w-]+)?@", re.MULTILINE)
TAGS = "https://hub.docker.com/v2/repositories/{}/tags?page_size=100&ordering=last_updated&name={}"


def check():
    match = PINNED.search(SCRIPT.read_text(encoding="utf-8"))
    if not match:
        return "Test camera image: could not read the pinned tag from `e2e/start-camera.sh`."
    repository, suffix = match.group(1), match.group(5) or ""
    pinned = tuple(int(part) for part in match.group(2, 3, 4))
    pinned_tag = "{}.{}.{}{}".format(*pinned, suffix)
    try:
        with urllib.request.urlopen(TAGS.format(repository, suffix), timeout=20) as response:
            names = [tag["name"] for tag in json.load(response)["results"]]
    except Exception as error:  # noqa: BLE001 - information only, whatever went wrong
        return f"Test camera image: pinned `{pinned_tag}`; Docker Hub could not be asked ({error})."
    release = re.compile(r"(\d+)\.(\d+)\.(\d+)" + re.escape(suffix))
    versions = [tuple(int(p) for p in m.groups()) for m in map(release.fullmatch, names) if m]
    newest = max(versions, default=None)
    if newest and newest > pinned:
        return (f"Test camera image: pinned `{pinned_tag}`, Docker Hub has `{'.'.join(map(str, newest))}{suffix}`. "
                "Update tag and digest in `e2e/start-camera.sh` by hand when convenient.")
    return f"Test camera image: pinned `{pinned_tag}` is the newest release on Docker Hub."


def main():
    line = check()
    print(line)
    if len(sys.argv) == 3 and sys.argv[1] == "--out":
        with open(sys.argv[2], "a", encoding="utf-8") as out:
            out.write(line + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
