#!/usr/bin/env python3
"""Self-test of check_facts.py. Run: python3 -I .github/site/test_check_facts.py"""

import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("check_facts", Path(__file__).with_name("check_facts.py"))
check_facts = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_facts)

STRINGS = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="action_setup_camera">Set up camera</string>
    <string name="setting">Picture-in-picture when leaving the app</string>
    <string name="quoted">\\"Search again\\" and the camera\\'s name</string>
    <plurals name="found"><item quantity="one">%d camera found</item></plurals>
</resources>
"""
STRINGS_DE = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="action_setup_camera">Kamera einrichten</string>
</resources>
"""
MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <application />
</manifest>
"""
TABLE = """<table><tbody>
<tr><td>Network (<code>INTERNET</code>)</td><td>x</td></tr>
<tr><td>Awake (<code>WAKE_LOCK</code>)</td><td>x</td></tr>
</tbody></table>"""
README = """# App

| Permission | What for |
|---|---|
| `INTERNET` | x |
| `WAKE_LOCK`, `VIBRATE` | x |
"""
TEST = """
val PERMISSIONS_OF_THE_PRIVACY_POLICY = setOf(
    "android.permission.INTERNET",
    "android.permission.WAKE_LOCK",
)
"""
SETTINGS = """
public val gracePeriodSeconds: IntSetting = IntSetting(default = 30, min = 10, max = 120)
public val noiseGateDbfs: OptionalIntSetting = OptionalIntSetting(default = null, min = -60, max = -20)
"""


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="")
    return path


class CheckFactsTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name)
        self.site = self.root / "site"
        self.res = self.root / "res"
        write(self.res / "values" / "strings.xml", STRINGS)
        write(self.res / "values-de" / "strings.xml", STRINGS_DE)

    def tearDown(self):
        self.dir.cleanup()

    def labels(self):
        errors = []
        marked = check_facts.check_app_labels(self.site, self.res, errors)
        return marked, errors

    # App labels

    def test_labels_of_the_app_pass_in_each_language(self):
        write(self.site / "index.html", '<p>Tap “<span class="app">Set up camera</span>” and '
              '“<span class="app">Picture-in-picture\n   when leaving the app</span>”.</p>')
        write(self.site / "de" / "index.html", '<p>Tippe auf „<span class="app">Kamera einrichten</span>“.</p>')
        self.assertEqual(self.labels(), (3, []))

    def test_android_escapes_and_plurals_are_resolved(self):
        write(self.site / "a.html", '<span class="app">"Search again" and the camera&#39;s name</span>'
              '<span class="app">%d camera found</span>')
        self.assertEqual(self.labels(), (2, []))

    def test_a_label_the_app_no_longer_has_fails(self):
        write(self.site / "guide.html", '<p>Tap “<span class="app">Search for cameras in the network</span>”.</p>')
        marked, errors = self.labels()
        self.assertEqual(marked, 1)
        self.assertEqual(len(errors), 1)
        self.assertIn("Search for cameras in the network", errors[0])

    def test_a_label_of_the_other_language_fails(self):
        write(self.site / "de" / "guide.html", '<span class="app">Set up camera</span>')
        self.assertEqual(len(self.labels()[1]), 1)

    def test_a_part_of_a_string_is_not_enough(self):
        write(self.site / "guide.html", '<span class="app">Set up</span>')
        self.assertEqual(len(self.labels()[1]), 1)

    def test_a_language_the_app_does_not_have_fails(self):
        write(self.site / "fr" / "guide.html", '<span class="app">Configurer</span>')
        self.assertEqual(len(self.labels()[1]), 1)

    def test_unmarked_quotes_and_the_proof_file_are_not_read(self):
        write(self.site / "guide.html", "<p>Tap “Search for cameras in the network”.</p>")
        write(self.site / "google0123abcd.html", '<span class="app">nothing</span>')
        self.assertEqual(self.labels(), (0, []))

    # Permissions

    def permissions(self, page=TABLE, readme=README, test=TEST):
        manifest = write(self.root / "AndroidManifest.xml", MANIFEST)
        write(self.site / "privacy.html", page)
        readme_path = write(self.root / "README.md", readme)
        test_path = write(self.root / "Test.kt", test)
        errors = []
        check_facts.check_permissions(self.site, manifest, readme_path, test_path, errors)
        return errors

    def test_permissions_equal_to_the_manifest_pass(self):
        readme = README.replace(", `VIBRATE`", "")
        self.assertEqual(self.permissions(readme=readme), [])

    def test_a_permission_missing_or_extra_fails(self):
        errors = self.permissions()  # the README has VIBRATE, the manifest does not
        self.assertEqual(len(errors), 1)
        self.assertIn("VIBRATE", errors[0])
        errors = self.permissions(page=TABLE.replace("<code>WAKE_LOCK</code>", "WAKE_LOCK"),
                                  readme=README.replace(", `VIBRATE`", ""))
        self.assertEqual(len(errors), 1)
        self.assertIn("missing: WAKE_LOCK", errors[0])

    def test_the_list_of_the_instrumented_test_is_compared_too(self):
        readme = README.replace(", `VIBRATE`", "")
        self.assertEqual(len(self.permissions(readme=readme, test=TEST.replace('"android.permission.WAKE_LOCK",', ""))), 1)
        self.assertEqual(len(self.permissions(readme=readme, test="val other = setOf()")), 1)

    def test_no_page_with_the_table_fails(self):
        errors = self.permissions(page="<p>No table.</p>", readme=README.replace(", `VIBRATE`", ""))
        self.assertEqual(len(errors), 1)

    # Numbers

    def values(self, gradle="minSdk = 33"):
        settings = write(self.root / "Settings.kt", SETTINGS)
        gradle_path = write(self.root / "build.gradle.kts", gradle)
        errors = []
        return check_facts.source_values(settings, gradle_path, errors), errors

    def test_source_values_are_read(self):
        values, errors = self.values()
        self.assertEqual(errors, [])
        self.assertEqual(values["gracePeriodSeconds.default"], 30)
        self.assertEqual(values["gracePeriodSeconds.max"], 120)
        self.assertIsNone(values["noiseGateDbfs.default"])
        self.assertEqual(values["android"], 13)

    def test_an_unknown_min_sdk_fails(self):
        self.assertEqual(len(self.values(gradle="minSdk = 99")[1]), 1)

    def numbers(self, *texts):
        values, _ = self.values()
        rules = [
            ("en", r"(\d+) seconds by default", ["gracePeriodSeconds.default"]),
            ("en", r"adjustable from (\d+) to (\d+) seconds", ["gracePeriodSeconds.min", "gracePeriodSeconds.max"]),
            ("de", r"Android (\d+) oder neuer", ["android"]),
        ]
        errors = []
        check_facts.check_numbers(list(texts), values, errors, rules)
        return errors

    def test_numbers_equal_to_the_source_pass(self):
        self.assertEqual(self.numbers(
            ("en", "a", "Alarm after 30 seconds by default, adjustable from 10 to 120 seconds."),
            ("de", "b", "Ein Handy mit Android 13 oder neuer."),
        ), [])

    def test_a_number_that_differs_fails(self):
        errors = self.numbers(
            ("en", "a", "Alarm after 45 seconds by default, adjustable from 10 to 90 seconds."),
            ("de", "b", "Ein Handy mit Android 14 oder neuer."),
        )
        self.assertEqual(len(errors), 3)

    def test_a_rule_found_nowhere_fails(self):
        errors = self.numbers(("en", "a", "Alarm after 30 seconds by default, adjustable from 10 to 120 seconds."))
        self.assertEqual(len(errors), 1)
        self.assertIn("in no text any more", errors[0])

    def test_a_rule_reads_only_its_language(self):
        errors = self.numbers(
            ("en", "a", "30 seconds by default, adjustable from 10 to 120 seconds. Android 14 oder neuer."),
            ("de", "b", "Android 13 oder neuer, 45 seconds by default."),
        )
        self.assertEqual(errors, [])

    # French spaces

    def test_narrow_spaces_in_french_pass(self):
        write(self.res / "values-fr" / "strings.xml", '<resources><string name="a">Trop lente\u202f; une '
              'adresse\u00a0: rtsp://192.0.2.10\u202f? Un mot de passe contenant /, ? ou #.</string></resources>')
        errors = []
        self.assertEqual(check_facts.check_french_spaces(self.res, errors), 1)
        self.assertEqual(errors, [])

    def test_a_plain_space_before_a_semicolon_in_french_fails(self):
        write(self.res / "values-fr" / "strings.xml",
              '<resources><string name="home_sound_delayed">trop lente pour son flux ; une</string></resources>')
        errors = []
        check_facts.check_french_spaces(self.res, errors)
        self.assertEqual(len(errors), 1)
        self.assertIn("home_sound_delayed", errors[0])

    def test_plain_removes_tags_and_entities(self):
        self.assertEqual(check_facts.plain("<b>30</b>&nbsp;seconds\n  by default"), "30 seconds by default")


if __name__ == "__main__":
    unittest.main()
