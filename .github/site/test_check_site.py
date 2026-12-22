#!/usr/bin/env python3
"""Self-test of the Google Play rules of check_site.py (spec W8).

Run from the repository root: python3 -I .github/site/test_check_site.py
"""

import importlib.util
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("check_site", Path(__file__).with_name("check_site.py"))
check_site = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_site)

STORE = check_site.STORE_URL
SITE = Path("site")
TRADEMARK = f'<p class="trademark">{check_site.TRADEMARK} {check_site.ANDROID_TRADEMARK}</p>'


def badge(lang, prefix="", href=STORE, alt=None, size=None):
    alt = check_site.BADGES[lang].alt if alt is None else alt
    width, height = size or ((186, 72) if lang == "en" else (160, 62))
    return (f'<a href="{href}"><img src="{prefix}img/{lang}/google-play-badge.png"'
            f' width="{width}" height="{height}" alt="{alt}"></a>')


def offer(price="5.00", url=STORE):
    return {"@type": "Offer", "price": price, "priceCurrency": "EUR", "url": url}


def page(body, canonical, json_ld=None, footer=TRADEMARK):
    block = ""
    if json_ld is not None:
        block = f'<script type="application/ld+json">{json.dumps(json_ld)}</script>'
    return (f'<!DOCTYPE html><html><head><link rel="canonical" href="{canonical}">{block}</head>'
            f"<body><main>{body}</main><footer><ul><li>x</li></ul>{footer}</footer></body></html>")


def app(url, offers):
    data = {"@context": "https://schema.org", "@type": "SoftwareApplication", "name": "NapReceiver",
            "url": url}
    if offers is not None:
        data["offers"] = offers
    return data


class GooglePlayTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name)
        self.site = self.root / "site"
        for lang in ("en", "de"):
            target = self.site / "img" / lang / "google-play-badge.png"
            target.parent.mkdir(parents=True)
            shutil.copyfile(SITE / "img" / lang / "google-play-badge.png", target)
        self.gradle = self.root / "build.gradle.kts"
        self.gradle.write_text('android {\n    defaultConfig {\n        applicationId = "io.github.sanieldous.napreceiver"\n'
                               "    }\n}\n", encoding="utf-8")
        self.write_site()

    def tearDown(self):
        self.dir.cleanup()

    def write(self, rel, text):
        path = self.site / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def write_site(self, en_start=None, de_offer=None, en_offer=None):
        base = check_site.BASE
        self.write("index.html", en_start or page(
            f"<p>It is on Google Play for €5.</p>{badge('en')}", base, app(base, en_offer or offer())))
        self.write("de/index.html", page(
            f"<p>Bei Google Play für 5&nbsp;€.</p>{badge('de', '../')}", base + "de/",
            app(base + "de/", de_offer or offer())))
        self.write("build-your-own-baby-monitor.html", page(f"<p>Get it.</p>{badge('en')}", base))
        self.write("de/babyphone-selbst-zusammenstellen.html", page(f"<p>Hol sie.</p>{badge('de', '../')}", base))
        self.write("camera-clock-without-internet.html", page("<p>No store here.</p>", base, footer=""))

    def errors(self):
        errors = []
        check_site.check_google_play(self.site, errors, gradle=self.gradle)
        return errors

    def assertError(self, part):
        errors = self.errors()
        self.assertTrue(any(part in e for e in errors), f"no error with {part!r} in {errors}")

    def test_the_real_site_passes(self):
        errors = []
        check_site.check_google_play(SITE, errors)
        self.assertEqual(errors, [])

    def test_the_fixture_passes(self):
        self.assertEqual(self.errors(), [])

    def test_store_url_with_tracking_parameters_fails(self):
        self.write("camera-clock-without-internet.html",
                   page(f'<a href="{STORE}&amp;utm_source=site">Google Play</a>', check_site.BASE))
        self.assertError("must be exactly")

    def test_market_link_fails(self):
        self.write("camera-clock-without-internet.html",
                   page('<a href="market://details?id=io.github.sanieldous.napreceiver">Google Play</a>',
                        check_site.BASE))
        self.assertError("must be exactly")

    def test_other_store_fails(self):
        self.write("camera-clock-without-internet.html",
                   page('<a href="https://f-droid.org/packages/x/">x</a>', check_site.BASE, footer=""))
        self.assertError("another app store")

    def test_app_file_fails(self):
        self.write("camera-clock-without-internet.html",
                   page('<a href="files/napreceiver.apk">x</a>', check_site.BASE, footer=""))
        self.assertError("app file")

    def test_missing_badge_on_a_guide_fails(self):
        self.write("build-your-own-baby-monitor.html", page("<p>Get it on Google Play.</p>", check_site.BASE))
        self.assertError("badge is missing")

    def test_badge_of_the_other_language_fails(self):
        self.write("build-your-own-baby-monitor.html", page(badge("de"), check_site.BASE))
        self.assertError("one of the page's language")

    def test_badge_without_link_fails(self):
        self.write("build-your-own-baby-monitor.html", page(
            '<img src="img/en/google-play-badge.png" width="186" height="72" alt="Get it on Google Play">',
            check_site.BASE))
        self.assertError("every Google Play badge is a link")

    def test_badge_with_another_link_fails(self):
        self.write("build-your-own-baby-monitor.html", page(badge("en", href="./"), check_site.BASE))
        self.assertError("the badge must link to")

    def test_wrong_alt_fails(self):
        self.write("build-your-own-baby-monitor.html", page(badge("en", alt="Google Play"), check_site.BASE))
        self.assertError('alt="Get it on Google Play"')

    def test_changed_badge_file_fails(self):
        path = self.site / "img" / "en" / "google-play-badge.png"
        path.write_bytes(path.read_bytes() + b"\0")
        self.assertError("not Google's badge file unchanged")

    def test_distorted_badge_fails(self):
        self.write("build-your-own-baby-monitor.html", page(badge("en", size=(186, 100)), check_site.BASE))
        self.assertError("distort")

    def test_too_small_badge_fails(self):
        self.write("build-your-own-baby-monitor.html", page(badge("en", size=(93, 36)), check_site.BASE))
        self.assertError("less than 28 px")

    def test_missing_trademark_line_fails(self):
        self.write("camera-clock-without-internet.html",
                   page("<p>The app is on Google Play.</p>", check_site.BASE, footer=""))
        self.assertError("trademark")

    def test_trademark_line_outside_the_footer_fails(self):
        self.write("camera-clock-without-internet.html",
                   page(f"<p>The app is on Google Play.</p>{TRADEMARK}", check_site.BASE, footer=""))
        self.assertError("trademark")

    def test_missing_android_line_fails(self):
        self.write("camera-clock-without-internet.html",
                   page("<p>An app for Android.</p>", check_site.BASE,
                        footer=f'<p class="trademark">{check_site.TRADEMARK}</p>'))
        self.assertError("names Android")

    def test_android_line_alone_passes_without_google_play(self):
        self.write("camera-clock-without-internet.html",
                   page("<p>An app for Android.</p>", check_site.BASE,
                        footer=f'<p class="trademark" lang="en">{check_site.ANDROID_TRADEMARK}</p>'))
        self.assertEqual(self.errors(), [])

    def test_missing_offer_fails(self):
        base = check_site.BASE
        self.write("index.html", page(f"<p>€5</p>{badge('en')}", base, app(base, None)))
        self.assertError("needs \"offers\"")

    def test_offer_with_another_url_fails(self):
        self.write_site(en_offer=offer(url=check_site.BASE))
        self.assertError("needs \"offers\"")

    def test_offers_that_differ_fail(self):
        self.write_site(de_offer=offer(price="6.00"))
        self.assertError("differ between the languages")

    def test_price_not_on_the_page_fails(self):
        base = check_site.BASE
        self.write("index.html", page(f"<p>It is on Google Play for €7.</p>{badge('en')}", base, app(base, offer())))
        self.assertError("not visible")

    def test_application_id_mismatch_fails(self):
        self.gradle.write_text('applicationId = "org.example.other"\n', encoding="utf-8")
        self.assertError("does not match the applicationId")


class StructuredDataUrlTest(unittest.TestCase):
    def run_check(self, url):
        with tempfile.TemporaryDirectory() as d:
            site = Path(d)
            base = check_site.BASE
            data = app(base, offer(url=url))
            (site / "index.html").write_text(page("<p>NapReceiver</p>", base, data), encoding="utf-8")
            errors = []
            check_site.check_structured_data(site, errors)
            return errors

    def test_store_url_is_allowed_in_json_ld(self):
        self.assertEqual(self.run_check(STORE), [])

    def test_other_outside_url_is_not(self):
        self.assertTrue(any("not under" in e for e in self.run_check("https://example.org/")))


if __name__ == "__main__":
    unittest.main()
