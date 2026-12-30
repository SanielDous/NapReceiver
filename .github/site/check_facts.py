#!/usr/bin/env python3
"""Checks that the public texts say what the app does (review of the public texts, December 2026).

Run from the repository root: python3 -I .github/site/check_facts.py

App labels: a label of the app quoted on the site is marked <span class="app">label</span>, inside
the quotation marks of the language. Each marked label must be, word for word, a whole string of the
app in the language of the page: site/*.html against app/src/main/res/values/strings.xml,
site/<lang>/*.html against values-<lang>/strings.xml. A label the app no longer has fails, as do
names of other things (Android, the router, a manufacturer) marked by mistake: mark only what the
app itself shows.

Permissions: every page of the site that names <code>INTERNET</code> carries the table of the
privacy policy; the permissions in <code> there, the table in README.md and the list of the
instrumented test (LegalPagesUiTest, which compares it with what Android reports for the built app)
must each be exactly the <uses-permission> of app/src/main/AndroidManifest.xml.

Numbers: the defaults and limits the texts restate (the time until the alarm, the detection time,
the alarm ramp and repeat, the low battery warning, the silence hint) must be those of SettingsSpec
in core/.../settings/Settings.kt, and "Android 13 or newer" must be minSdk of app/build.gradle.kts.
Each rule below is a phrase with the number in it; every rule must be found at least once, so a
text reworded past its rule fails until the rule follows. Read are the site in English and German,
README.md and the English and German store listings (check_texts.py compares the other eight
listings with the English one).

French typography of the app: in values-fr/strings.xml no plain space stands before ; : ! or ?
after a word (the file's header asks for U+202F before ; ! ? and U+00A0 before :). A plain one
there broke a line before the mark; review of PR #309 found one the eye cannot see.
"""

import html
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.dont_write_bytecode = True

SITE = Path("site")
RES = Path("app/src/main/res")
MANIFEST = Path("app/src/main/AndroidManifest.xml")
README = Path("README.md")
SETTINGS = Path("core/src/main/kotlin/io/github/sanieldous/napreceiver/core/settings/Settings.kt")
GRADLE = Path("app/build.gradle.kts")
PERMISSION_TEST = Path("app/src/androidTest/kotlin/io/github/sanieldous/napreceiver/LegalPagesUiTest.kt")
LISTINGS = Path("fastlane/metadata/android")
VERIFICATION = re.compile(r"^google[0-9a-f]+\.html$")

APP_LABEL = re.compile(r"<span class=\"app\">(.*?)</span>", re.DOTALL)
TAG = re.compile(r"<[^>]+>")
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
CODE = re.compile(r"<code>([A-Z][A-Z0-9_]*)</code>")
TABLE = re.compile(r"<table\b.*?</table>", re.DOTALL)
README_ROW = re.compile(r"^\|\s*(`[A-Z][A-Z0-9_]*`(?:\s*,\s*`[A-Z][A-Z0-9_]*`)*)\s*\|", re.MULTILINE)
SPEC = re.compile(
    r"val (\w+): (?:Optional)?IntSetting = (?:Optional)?IntSetting\("
    r"default = (-?\d+|null), min = (-?\d+), max = (-?\d+)\)"
)
MIN_SDK = re.compile(r"\bminSdk = (\d+)")
# API level to Android version. A new minSdk needs its line here.
ANDROID_VERSION = {33: 13, 34: 14, 35: 15, 36: 16, 37: 17}
TEST_PERMISSIONS = re.compile(r"PERMISSIONS_OF_THE_PRIVACY_POLICY\s*=\s*setOf\((.*?)\)", re.DOTALL)

# (language, phrase with one group per number, the values it must have). A value is
# "setting.default|min|max" of SettingsSpec or "android" (the Android version of minSdk).
RULES = [
    ("en", r"(\d+) seconds by default", ["gracePeriodSeconds.default"]),
    ("en", r"adjustable from (\d+) to (\d+) seconds", ["gracePeriodSeconds.min", "gracePeriodSeconds.max"]),
    ("en", r"If they stop for (\d+) seconds", ["detectionTimeSeconds.default"]),
    ("en", r"grows louder over (\d+) seconds", ["alarmRampSeconds.default"]),
    ("en", r"the alarm repeats after (\d+) minutes", ["alarmRepeatMinutes.default"]),
    ("en", r"below (\d+) ?% by default", ["lowBatteryPercent.default"]),
    ("en", r"no sound came from the camera for (\d+) minutes", ["silenceHintMinutes.default"]),
    ("en", r"\((\d+) minutes by default\) the app shows a quiet hint", ["silenceHintMinutes.default"]),
    ("en", r"Android (\d+) or newer", ["android"]),
    ("de", r"(?:standardmäßig|voreingestellt) (\d+) Sekunden", ["gracePeriodSeconds.default"]),
    ("de", r"einstellbar von (\d+) bis (\d+) Sekunden", ["gracePeriodSeconds.min", "gracePeriodSeconds.max"]),
    ("de", r"Bleiben sie (\d+) Sekunden aus", ["detectionTimeSeconds.default"]),
    ("de", r"wird über (\d+) Sekunden lauter", ["alarmRampSeconds.default"]),
    ("de", r"wiederholt sich der Alarm nach (\d+) Minuten", ["alarmRepeatMinutes.default"]),
    ("de", r"(\d+) Minuten lang kein Geräusch", ["silenceHintMinutes.default"]),
    ("de", r"Android (\d+) oder neuer", ["android"]),
    ("de", r"(?:Android-App|Android-Handy|Google Play), ab Android (\d+)", ["android"]),
    ("de", r"Android-Handy ab Android (\d+)", ["android"]),
]


def plain(text):
    """Text as a reader sees it: tags removed, entities resolved, spaces collapsed."""
    return re.sub(r"\s+", " ", html.unescape(TAG.sub("", text)).replace("\xa0", " ")).strip()


def android_text(element):
    """A string resource as the app shows it: escapes resolved, outer quotes removed."""
    raw = "".join(element.itertext())
    raw = raw.strip()
    if len(raw) >= 2 and raw[0] == raw[-1] == '"':
        raw = raw[1:-1]
    raw = re.sub(r"\\n", " ", raw)
    raw = re.sub(r"\\(.)", r"\1", raw)
    return re.sub(r"\s+", " ", raw).strip()


def app_strings(path):
    root = ET.parse(path).getroot()
    texts = set()
    for element in root.iter():
        if element.tag in ("string", "item"):
            texts.add(android_text(element))
    return texts


def pages(site):
    return [p for p in sorted(site.rglob("*.html")) if not (p.parent == site and VERIFICATION.match(p.name))]


def language_of(page, site):
    rel = page.relative_to(site)
    return rel.parts[0] if len(rel.parts) > 1 else "en"


def strings_file(res, language):
    return res / ("values" if language == "en" else f"values-{language}") / "strings.xml"


def check_app_labels(site, res, errors):
    cache = {}
    marked = 0
    for page in pages(site):
        labels = APP_LABEL.findall(page.read_text(encoding="utf-8"))
        if not labels:
            continue
        language = language_of(page, site)
        if language not in cache:
            path = strings_file(res, language)
            if not path.is_file():
                errors.append(f"{page}: quotes app labels, but the app has no {path}")
                cache[language] = None
                continue
            cache[language] = app_strings(path)
        texts = cache[language]
        if texts is None:
            continue
        for label in labels:
            marked += 1
            text = plain(label)
            if text not in texts:
                errors.append(f"{page}: “{text}” is marked as a label of the app, but no string in "
                              f"{strings_file(res, language)} is exactly that")
    return marked


def manifest_permissions(path):
    root = ET.parse(path).getroot()
    names = set()
    for element in root.iter("uses-permission"):
        name = element.get(f"{ANDROID_NS}name", "")
        names.add(name.removeprefix("android.permission."))
    return names


def compare(where, found, expected, errors):
    if found != expected:
        missing = ", ".join(sorted(expected - found)) or "none"
        extra = ", ".join(sorted(found - expected)) or "none"
        errors.append(f"{where}: the permissions differ from the manifest; missing: {missing}; "
                      f"not in the manifest: {extra}")


def check_permissions(site, manifest, readme, test, errors):
    expected = manifest_permissions(manifest)
    tables = 0
    for page in pages(site):
        text = page.read_text(encoding="utf-8")
        if "<code>INTERNET</code>" not in text:
            continue
        found = set()
        for table in TABLE.findall(text):
            found |= set(CODE.findall(table))
        tables += 1
        compare(f"{page} (the table of permissions)", found, expected, errors)
    if tables == 0:
        errors.append(f"{site}: no page with the table of permissions (<code>INTERNET</code>) found")
    rows = README_ROW.findall(readme.read_text(encoding="utf-8"))
    compare(f"{readme} (the table of permissions)", {n for row in rows for n in re.findall(r"`([A-Z0-9_]+)`", row)},
            expected, errors)
    match = TEST_PERMISSIONS.search(test.read_text(encoding="utf-8")) if test.is_file() else None
    if not match:
        errors.append(f"{test}: no PERMISSIONS_OF_THE_PRIVACY_POLICY = setOf(...) found")
    else:
        listed = {n.removeprefix("android.permission.") for n in re.findall(r"\"([A-Za-z0-9_.]+)\"", match.group(1))}
        compare(f"{test} (PERMISSIONS_OF_THE_PRIVACY_POLICY)", listed, expected, errors)
    return tables


def source_values(settings, gradle, errors):
    values = {}
    for name, default, low, high in SPEC.findall(settings.read_text(encoding="utf-8")):
        values[f"{name}.default"] = None if default == "null" else int(default)
        values[f"{name}.min"] = int(low)
        values[f"{name}.max"] = int(high)
    match = MIN_SDK.search(gradle.read_text(encoding="utf-8"))
    if not match:
        errors.append(f"{gradle}: no minSdk found")
    else:
        level = int(match.group(1))
        if level in ANDROID_VERSION:
            values["android"] = ANDROID_VERSION[level]
        else:
            errors.append(f"{gradle}: minSdk {level} is not in ANDROID_VERSION of check_facts.py; add it")
    return values


def texts(site, readme, listings):
    """(language, name, plain text) of every text the numbers are read from."""
    found = []
    for page in pages(site):
        language = language_of(page, site)
        if language in ("en", "de"):
            found.append((language, str(page), plain(page.read_text(encoding="utf-8"))))
    found.append(("en", str(readme), plain(readme.read_text(encoding="utf-8"))))
    for language, folder in (("en", "en-US"), ("de", "de-DE")):
        for name in ("full_description.txt", "short_description.txt"):
            path = listings / folder / name
            if path.is_file():
                found.append((language, str(path), plain(path.read_text(encoding="utf-8"))))
    return found


def check_numbers(corpus, values, errors, rules=RULES):
    for language, phrase, keys in rules:
        pattern = re.compile(phrase)
        hits = 0
        for text_language, name, text in corpus:
            if text_language != language:
                continue
            for match in pattern.finditer(text):
                hits += 1
                numbers = [g for g in match.groups() if g is not None]
                for key, number in zip(keys, numbers):
                    if key not in values:
                        errors.append(f"check_facts.py: no source value {key}")
                    elif values[key] is None or int(number) != values[key]:
                        errors.append(f"{name}: “{match.group(0)}” says {number}, but {key} is {values[key]}")
        if hits == 0:
            errors.append(f"check_facts.py: the phrase /{phrase}/ ({language}) is in no text any more; "
                          "make the rule follow the new wording")


FRENCH_PLAIN_SPACE = re.compile(r"(?<=[\w»)]) (?=[;:!?])")


def check_french_spaces(res, errors):
    """A plain space before ; : ! or ? in the French strings of the app; returns the strings read."""
    path = strings_file(res, "fr")
    if not path.exists():
        return 0
    count = 0
    for element in ET.parse(path).getroot().iter():
        if element.tag in ("string", "item"):
            count += 1
            text = "".join(element.itertext())
            for match in FRENCH_PLAIN_SPACE.finditer(text):
                errors.append(f"{path}: {element.get('name') or element.get('quantity')}: a plain space before "
                              f"“{text[match.end()]}” (“…{text[max(0, match.start() - 20):match.end() + 1]}”); "
                              "use U+202F before ; ! ? and U+00A0 before :")
    return count


def main(argv):
    errors = []
    marked = check_app_labels(SITE, RES, errors)
    tables = check_permissions(SITE, MANIFEST, README, PERMISSION_TEST, errors)
    values = source_values(SETTINGS, GRADLE, errors)
    check_numbers(texts(SITE, README, LISTINGS), values, errors)
    french = check_french_spaces(RES, errors)
    for error in errors:
        print(error)
    if not errors:
        print(f"{marked} app labels, {tables} tables of permissions, {len(RULES)} rules for numbers and "
              f"{french} French strings checked.")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
