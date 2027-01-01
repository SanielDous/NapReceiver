#!/usr/bin/env python3
"""Checks that a release was built with R8 and that the mapping file at hand belongs to its code
(issue #417, spec R11). Without the right mapping file nobody can read a stack trace of the release.

Usage: check_mapping.py <bundle.aab>                 the mapping file inside the bundle, which Google
                                                     Play reads to translate crash reports
       check_mapping.py <app.apk> <mapping.txt>      the mapping file beside an APK
       ... --out <file>                              also writes the mapping file there

R8 writes the id of the mapping file (`pg_map_id`) into its head and, as "pg-map-id", into the
marker it leaves in every DEX file. Both must agree. The mapping must also rename classes of the app.
The cases are in .github/release/test_check_mapping.py. Prints one line, or an error and exits with 1.
"""

import argparse
import re
import sys
import zipfile

IN_BUNDLE = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"
PACKAGE = "io.github.sanieldous.napreceiver."
DEX = re.compile(r"(?:.*/)?classes\d*\.dex")
MARKER = re.compile(rb'~~R8\{[^}]*?"pg-map-id":"([0-9a-zA-Z]+)"')
MAP_ID = re.compile(r"^# pg_map_id: ([0-9a-zA-Z]+)$", re.M)
RENAMED = re.compile(r"^(" + re.escape(PACKAGE) + r"\S+) -> (\S+):$", re.M)


class Problem(Exception):
    pass


def check(package, mapping_file=None):
    """The mapping file's bytes and a line that says what was found; raises Problem."""
    with zipfile.ZipFile(package) as archive:
        names = archive.namelist()
        if mapping_file is None:
            if IN_BUNDLE not in names:
                raise Problem(f"the bundle holds no mapping file ({IN_BUNDLE}); Google Play could not translate crash reports. Was it built without R8?")
            data = archive.read(IN_BUNDLE)
        else:
            with open(mapping_file, "rb") as file:
                data = file.read()
        dex = [name for name in names if DEX.fullmatch(name)]
        if not dex:
            raise Problem("no DEX file found, nothing to compare the mapping file with")
        ids = {name: {found.decode() for found in MARKER.findall(archive.read(name))} for name in dex}
    text = data.decode("utf-8", errors="replace")
    head = MAP_ID.search(text)
    if not head:
        raise Problem("the mapping file has no pg_map_id; it is empty or not from R8")
    for name, found in ids.items():
        if not found:
            raise Problem(f"{name} has no marker of R8 with a mapping id; it was built without R8")
        if found != {head.group(1)}:
            raise Problem(f"the mapping file ({head.group(1)}) does not belong to {name} ({', '.join(sorted(found))})")
    classes = RENAMED.findall(text)
    renamed = sum(1 for old, new in classes if old != new)
    if not renamed:
        raise Problem("the mapping file renames no class of the app: the obfuscation is off")
    return data, f"R8 mapping {head.group(1)}: belongs to {len(dex)} DEX file(s), renames {renamed} of {len(classes)} classes of the app"


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("package")
    parser.add_argument("mapping", nargs="?")
    parser.add_argument("--out")
    arguments = parser.parse_args(argv)
    try:
        data, line = check(arguments.package, arguments.mapping)
    except (Problem, OSError, zipfile.BadZipFile) as error:
        print(f"::error::{arguments.package}: {error}")
        return 1
    if arguments.out:
        with open(arguments.out, "wb") as file:
            file.write(data)
    print(line)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
