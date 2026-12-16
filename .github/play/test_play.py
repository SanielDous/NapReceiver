#!/usr/bin/env python3
"""Tests of play.py without a credential and without the network. Run: python3 -I .github/play/test_play.py

FakePlay stands in for the Google Play Developer API: it answers the requests play.py makes from a
small in-memory app, records every request, and fails a test that makes a request it does not
know. So the tests also show which commands write and which only read.
"""

import contextlib
import hashlib
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
from pathlib import Path
from unittest import mock

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("play", Path(__file__).with_name("play.py"))
play = importlib.util.module_from_spec(spec)
spec.loader.exec_module(play)

PREFIX = f"/androidpublisher/v3/applications/{play.PACKAGE}/"
UPLOAD_PREFIX = f"/upload/androidpublisher/v3/applications/{play.PACKAGE}/"


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="")


class Response(io.BytesIO):
    pass


class FakePlay:
    """A fake of the API with one app. `fail` maps (method, path suffix) to (status, message)."""

    def __init__(self, tracks=None, bundles=None, listings=None, images=None, fail=None):
        self.tracks = tracks if tracks is not None else [{"track": t, "releases": []} for t in ("internal", "alpha", "beta", "production")]
        self.bundles = bundles or []
        self.listings = listings or {}
        self.images = images or {}
        self.fail = fail or {}
        self.requests = []
        self.edits = 0
        self.open_edits = set()
        self.committed = []

    def writes(self):
        """Requests that change something in Google Play beyond opening and deleting an edit."""
        return [(m, p, q) for m, p, q, _ in self.requests if m not in ("GET",) and not p.endswith("edits") and m != "DELETE"]

    def __call__(self, request, timeout=None):
        url = urllib.parse.urlsplit(request.full_url)
        method = request.get_method()
        upload = url.path.startswith(UPLOAD_PREFIX)
        path = url.path[len(UPLOAD_PREFIX if upload else PREFIX):]
        query = dict(urllib.parse.parse_qsl(url.query))
        assert request.headers.get("Authorization") == "Bearer test-token", "token missing"
        body = request.data
        self.requests.append((method, path, query, body))
        for (fail_method, suffix), (status, message) in self.fail.items():
            if method == fail_method and path.endswith(suffix):
                raise urllib.error.HTTPError(request.full_url, status, "error", {}, io.BytesIO(json.dumps({"error": {"code": status, "message": message}}).encode()))
        return Response(json.dumps(self.answer(method, path, query, body, upload)).encode())

    def answer(self, method, path, query, body, upload):
        parts = path.split("/")
        if method == "POST" and path == "edits":
            self.edits += 1
            self.open_edits.add(str(self.edits))
            return {"id": str(self.edits), "expiryTimeSeconds": "1"}
        edit = parts[1].split(":")[0]
        assert edit in self.open_edits, f"request on an edit that is not open: {path}"
        rest = parts[2:]
        if method == "DELETE" and not rest:
            self.open_edits.discard(edit)
            return {}
        if method == "POST" and parts[1].endswith(":commit"):
            self.committed.append(query)
            self.open_edits.discard(edit)
            return {"id": edit}
        if method == "GET" and rest == ["details"]:
            return {"defaultLanguage": "en-US"}
        if method == "GET" and rest == ["tracks"]:
            return {"kind": "x", "tracks": self.tracks}
        if method == "GET" and rest == ["bundles"]:
            return {"bundles": self.bundles}
        if method == "GET" and rest == ["listings"]:
            return {"listings": [{"language": k, **v} for k, v in self.listings.items()]}
        if method == "GET" and len(rest) == 3 and rest[0] == "listings":
            return {"images": [{"id": str(i)} for i in range(self.images.get((rest[1], rest[2]), 0))]}
        if method in ("PATCH", "PUT") and len(rest) == 2 and rest[0] == "listings":
            return json.loads(body)
        if method == "POST" and upload and rest == ["bundles"]:
            return {"versionCode": self.upload_code, "sha256": hashlib.sha256(body).hexdigest()}
        if method == "PUT" and len(rest) == 2 and rest[0] == "tracks":
            return json.loads(body)
        raise AssertionError(f"unexpected request {method} {path}")


def quietly(function, *args, **kwargs):
    with contextlib.redirect_stdout(io.StringIO()) as out:
        result = function(*args, **kwargs)
    return result, out.getvalue()


def client(fake):
    return play.Client("test-token", opener=fake)


class VersionTest(unittest.TestCase):
    def test_version_codes(self):
        self.assertEqual(play.version_code("0.4.1"), 401)
        self.assertEqual(play.version_code("1.4.2"), 10402)
        self.assertEqual(play.version_code("0.0.1"), 1)

    def test_bad_versions(self):
        for version in ("1.4", "v1.4.2", "1.100.0", "1.0.100", "01.2.3", "", None):
            with self.subTest(version=version), self.assertRaises(play.Refusal):
                play.version_code(version)


class RefTest(unittest.TestCase):
    def fake_git(self, tags=None, commits=None, ancestors=None):
        tags = tags or {}
        commits = commits or {}
        ancestors = ancestors or set()

        def run(*args):
            if args[:3] == ("rev-parse", "--verify", "--quiet"):
                name = args[3].removesuffix("^{commit}")
                if name.startswith("refs/tags/"):
                    commit = tags.get(name[len("refs/tags/"):])
                else:
                    commit = commits.get(name)
                return (0, commit) if commit else (1, "")
            if args[0] == "merge-base":
                return (0, "") if args[2] in ancestors else (1, "")
            raise AssertionError(args)

        return run

    def test_tag_on_main(self):
        run = self.fake_git(tags={"v0.4.1": "a" * 40}, ancestors={"a" * 40})
        self.assertEqual(play.resolve_ref("v0.4.1", run), ("tag", "a" * 40, "0.4.1"))

    def test_commit_on_main(self):
        run = self.fake_git(commits={"abc1234": "b" * 40}, ancestors={"b" * 40})
        self.assertEqual(play.resolve_ref("abc1234", run), ("commit", "b" * 40, None))

    def test_refused_refs(self):
        run = self.fake_git(tags={"v0.4.1": "a" * 40}, commits={"abc1234": "b" * 40})
        for ref in ("", "v0.4.2", "v0.4.1", "abc1234", "main", "v1test", "refs/heads/x", "v0.4.1; rm -rf /"):
            with self.subTest(ref=ref), self.assertRaises(play.Refusal):
                play.resolve_ref(ref, run)


class GuardTest(unittest.TestCase):
    def test_tag_may_do_everything(self):
        for dry_run in (True, False):
            for keep in (True, False):
                play.check_bundle_request("tag", "internal", "draft", dry_run, keep)

    def test_commit_only_in_a_dry_run_that_keeps_nothing(self):
        play.check_bundle_request("commit", "internal", "draft", True, False)
        for dry_run, keep in ((False, False), (True, True), (False, True)):
            with self.subTest(dry_run=dry_run, keep=keep), self.assertRaises(play.Refusal):
                play.check_bundle_request("commit", "internal", "draft", dry_run, keep)

    def test_unknown_track_and_status(self):
        with self.assertRaises(play.Refusal):
            play.check_bundle_request("tag", "beta", "draft", True, False)
        with self.assertRaises(play.Refusal):
            play.check_bundle_request("tag", "internal", "inProgress", True, False)

    def test_production_needs_the_exact_confirmation(self):
        play.check_production("production", "0.4.1", "production 0.4.1", False, False)
        play.check_production("production", "0.4.1", "  production 0.4.1 ", False, False)
        for confirm in ("", "production", "production 0.4.2", "Production 0.4.1", "yes", None):
            with self.subTest(confirm=confirm), self.assertRaises(play.Refusal):
                play.check_production("production", "0.4.1", confirm, False, False)

    def test_production_confirmation_not_needed_without_upload(self):
        play.check_production("production", "0.4.1", "", True, False)
        play.check_production("production", "0.4.1", "", False, True)
        play.check_production("internal", "0.4.1", "", False, False)

    def test_listing_apply_needs_the_confirmation(self):
        play.check_listing_request("diff", "")
        play.check_listing_request("apply", "apply listing")
        for confirm in ("", "apply", "yes", None):
            with self.subTest(confirm=confirm), self.assertRaises(play.Refusal):
                play.check_listing_request("apply", confirm)
        with self.assertRaises(play.Refusal):
            play.check_listing_request("push", "apply listing")


class SigningAndAuthTest(unittest.TestCase):
    release = {name: True for name in play.SIGNING_SETS["release"]}
    upload = {name: True for name in play.SIGNING_SETS["upload"]}

    def test_release_key_is_the_fallback(self):
        self.assertEqual(play.choose_signing(self.release), "release")

    def test_upload_key_wins(self):
        self.assertEqual(play.choose_signing({**self.release, **self.upload}), "upload")
        self.assertEqual(play.choose_signing(self.upload), "upload")

    def test_half_an_upload_key_is_an_error(self):
        partial = {**self.release, "PLAY_UPLOAD_KEYSTORE_BASE64": True}
        with self.assertRaises(play.Refusal) as caught:
            play.choose_signing(partial)
        self.assertIn("PLAY_UPLOAD_KEY_ALIAS", str(caught.exception))

    def test_no_key_names_the_missing_secrets(self):
        with self.assertRaises(play.Refusal) as caught:
            play.choose_signing({"RELEASE_KEYSTORE_BASE64": True})
        self.assertIn("RELEASE_KEY_PASSWORD", str(caught.exception))

    def test_fingerprint(self):
        hex64 = "ab" * 32
        self.assertEqual(play.normalize_fingerprint(":".join(["AB"] * 32)), hex64.upper())
        self.assertEqual(play.normalize_fingerprint(hex64), hex64.upper())
        for bad in ("", None, "ab" * 31, "zz" * 32, "SHA256: " + hex64):
            with self.subTest(bad=bad), self.assertRaises(play.Refusal):
                play.normalize_fingerprint(bad)

    def test_auth(self):
        provider = "projects/123/locations/global/workloadIdentityPools/github/providers/napreceiver"
        account = "play-publisher@my-project.iam.gserviceaccount.com"
        self.assertEqual(play.choose_auth(provider, account, False), "wif")
        self.assertEqual(play.choose_auth(provider, account, True), "wif")
        self.assertEqual(play.choose_auth("", "", True), "key")
        cases = (("", "", False), (provider, "", True), ("", account, True), ("github", account, False), (provider, "someone@gmail.com", False))
        for case in cases:
            with self.subTest(case=case), self.assertRaises(play.Refusal):
                play.choose_auth(*case)

    def test_missing_credential_names_the_settings(self):
        with self.assertRaises(play.Refusal) as caught:
            play.choose_auth("", "", False)
        for name in ("PLAY_WIF_PROVIDER", "PLAY_SERVICE_ACCOUNT", "PLAY_SERVICE_ACCOUNT_JSON"):
            self.assertIn(name, str(caught.exception))


class PreflightTest(unittest.TestCase):
    def env(self, **extra):
        base = {f"HAS_{name}": "true" for name in play.SIGNING_SETS["release"]}
        base.update(
            INPUT_REF="v0.4.1", INPUT_TRACK="internal", INPUT_STATUS="draft", INPUT_DRY_RUN="true",
            INPUT_KEEP_BUNDLE="false", INPUT_CONFIRM="", PLAY_UPLOAD_CERT_SHA256="AB" * 32,
            PLAY_WIF_PROVIDER="", PLAY_SERVICE_ACCOUNT="", HAS_PLAY_SERVICE_ACCOUNT_JSON="true",
        )
        base.update(extra)
        return base

    def run_preflight(self, env):
        def run(*args):
            if args[0] == "rev-parse":
                return (0, "a" * 40) if args[3] == "refs/tags/v0.4.1^{commit}" else (1, "")
            return (0, "")

        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(os.environ, {**env, "GITHUB_OUTPUT": str(Path(tmp) / "out")}, clear=True):
            quietly(play.cmd_preflight_bundle, None, run)
            return dict(line.split("=", 1) for line in (Path(tmp) / "out").read_text().splitlines())

    def test_outputs(self):
        self.assertEqual(
            self.run_preflight(self.env()),
            {"kind": "tag", "commit": "a" * 40, "version": "0.4.1", "signing": "release", "auth": "key"},
        )

    def test_build_only_needs_no_credential(self):
        out = self.run_preflight(self.env(INPUT_KEEP_BUNDLE="true", HAS_PLAY_SERVICE_ACCOUNT_JSON="false"))
        self.assertEqual(out["auth"], "")

    def test_fails_closed(self):
        cases = {
            "fingerprint": self.env(PLAY_UPLOAD_CERT_SHA256=""),
            "credential": self.env(HAS_PLAY_SERVICE_ACCOUNT_JSON="false"),
            "signing": self.env(HAS_RELEASE_KEY_PASSWORD="false"),
            "production": self.env(INPUT_TRACK="production", INPUT_DRY_RUN="false"),
            "unknown tag": self.env(INPUT_REF="v9.9.9"),
        }
        for name, env in cases.items():
            with self.subTest(name=name), self.assertRaises(play.Refusal):
                self.run_preflight(env)


class NotesTest(unittest.TestCase):
    GITHUB_NOTES = (
        "## [0.2.0](https://github.com/SanielDous/NapReceiver/compare/v0.1.0...v0.2.0) (2026-12-20)\n\n"
        "### Features\n\n"
        "* add a full-screen picture ([#149](https://github.com/x/pull/149)) ([721e8fc](https://github.com/x/commit/721e8fc))\n\n"
        "### Bug fixes\n\n"
        "* **video:** stop losing the RTP packet ([#148](https://github.com/x/pull/148)) ([0a897b2](https://github.com/x/commit/0a897b2))\n"
    )

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name) / "android"

    def tearDown(self):
        self.dir.cleanup()

    def test_changelog_files_win(self):
        write(self.root / "en-US" / "changelogs" / "401.txt", "Fixed the alarm.\r\n")
        write(self.root / "de-DE" / "changelogs" / "401.txt", "Alarm repariert.\n")
        write(self.root / "de-DE" / "changelogs" / "400.txt", "Old.\n")
        notes, source = play.select_notes(self.root, 401, self.GITHUB_NOTES)
        self.assertEqual(source, "changelog files")
        self.assertEqual(notes, {"de-DE": "Alarm repariert.", "en-US": "Fixed the alarm."})

    def test_too_long_changelog_is_refused(self):
        write(self.root / "en-US" / "changelogs" / "401.txt", "x" * 501)
        with self.assertRaises(play.Refusal):
            play.select_notes(self.root, 401)

    def test_github_notes_as_plain_text(self):
        notes, source = play.select_notes(self.root, 200, self.GITHUB_NOTES)
        self.assertEqual(source, "GitHub release notes")
        self.assertEqual(
            notes["en-US"],
            "Features:\n\n- add a full-screen picture\n\nBug fixes:\n\n- video: stop losing the RTP packet",
        )

    def test_long_github_notes_are_shortened(self):
        markdown = "### Features\n\n" + "".join(f"* change number {i} with some words\n" for i in range(40))
        notes, _ = play.select_notes(None, 200, markdown)
        self.assertLessEqual(len(notes["en-US"]), 500)
        self.assertTrue(notes["en-US"].endswith("…"))

    def test_no_notes(self):
        self.assertEqual(play.select_notes(self.root, 200, ""), ({}, "none"))


class CheckTest(unittest.TestCase):
    def test_reads_and_deletes_its_edit(self):
        fake = FakePlay(
            tracks=[{"track": "internal", "releases": [{"name": "0.1.0", "status": "completed", "versionCodes": ["100"]}]}, {"track": "production"}],
            bundles=[{"versionCode": 100}],
            listings={"en-US": {"title": "NapReceiver"}},
        )
        result, out = quietly(play.run_check, client(fake), play.Report())
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertEqual(fake.committed, [])
        self.assertIn("| internal | 0.1.0 | completed | 100 |", out)
        self.assertIn("version codes): 100", out)

    def test_errors_carry_a_hint(self):
        fake = FakePlay(fail={("POST", "edits"): (404, "Package not found: io.github.sanieldous.napreceiver.")})
        with self.assertRaises(play.ApiError) as caught:
            quietly(play.run_check, client(fake), play.Report())
        self.assertEqual(caught.exception.status, 404)
        self.assertIn("first bundle", caught.exception.hint())
        self.assertIn("Users and permissions", play.ApiError(403, "x").hint())


class UploadTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.aab = Path(self.dir.name) / "app.aab"
        self.aab.write_bytes(b"bundle bytes")

    def tearDown(self):
        self.dir.cleanup()

    def upload(self, fake, dry_run, status="draft", track="internal", send_for_review=False, notes=None):
        fake.upload_code = 401
        return quietly(
            play.run_upload, client(fake), play.Report(), str(self.aab), "0.4.1", track, status,
            notes if notes is not None else {"en-US": "Fixed the alarm."}, dry_run, send_for_review,
        )

    def test_dry_run_uploads_nothing(self):
        fake = FakePlay()
        result, out = self.upload(fake, dry_run=True)
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("Dry run", out)

    def test_upload_draft_held_back_from_review(self):
        fake = FakePlay()
        result, _ = self.upload(fake, dry_run=False)
        self.assertEqual(result, 0)
        methods = [(m, p.split("/", 2)[-1]) for m, p, _ in fake.writes()]
        self.assertEqual(methods, [("POST", "bundles"), ("PUT", "tracks/internal"), ("POST", "1:commit")])
        track = json.loads([b for m, p, _, b in fake.requests if m == "PUT"][0])
        self.assertEqual(
            track,
            {"track": "internal", "releases": [{"name": "0.4.1", "versionCodes": ["401"], "status": "draft", "releaseNotes": [{"language": "en-US", "text": "Fixed the alarm."}]}]},
        )
        self.assertEqual(fake.committed, [{"changesNotSentForReview": "true"}])

    def test_send_for_review(self):
        fake = FakePlay()
        self.upload(fake, dry_run=False, send_for_review=True)
        self.assertEqual(fake.committed, [{}])

    def test_used_version_code_is_refused(self):
        fake = FakePlay(bundles=[{"versionCode": 401}])
        with self.assertRaises(play.Refusal):
            self.upload(fake, dry_run=True)
        self.assertEqual(fake.open_edits, set())

    def test_lower_than_the_track_is_refused(self):
        tracks = [{"track": "internal", "releases": [{"name": "0.5.0", "status": "completed", "versionCodes": ["500"]}]}]
        with self.assertRaises(play.Refusal):
            self.upload(FakePlay(tracks=tracks), dry_run=True)

    def test_a_draft_on_the_track_does_not_block(self):
        tracks = [{"track": "internal", "releases": [{"name": "0.5.0", "status": "draft", "versionCodes": ["500"]}]}]
        result, _ = self.upload(FakePlay(tracks=tracks), dry_run=True)
        self.assertEqual(result, 0)

    def test_unknown_track_is_refused(self):
        with self.assertRaises(play.Refusal):
            self.upload(FakePlay(tracks=[{"track": "production"}]), dry_run=True)

    def test_wrong_version_code_from_google_is_not_committed(self):
        fake = FakePlay()
        fake.upload_code = 999
        with self.assertRaises(play.Refusal):
            quietly(play.run_upload, client(fake), play.Report(), str(self.aab), "0.4.1", "internal", "draft", {}, False, False)
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())

    def test_commit_error_hint(self):
        message = "Changes are sent for review automatically. The query parameter changesNotSentForReview must not be set."
        fake = FakePlay(fail={("POST", ":commit"): (400, message)})
        with self.assertRaises(play.ApiError) as caught:
            self.upload(fake, dry_run=False)
        self.assertIn("send_for_review", caught.exception.hint())


class ListingTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name) / "android"
        write(self.root / "en-US" / "title.txt", "NapReceiver: RTSP Baby Monitor\n")
        write(self.root / "en-US" / "short_description.txt", "Short text\r\n")
        write(self.root / "en-US" / "full_description.txt", "Line one\nLine two\n")
        write(self.root / "de-DE" / "title.txt", "NapReceiver: RTSP-Babyphone\n")

    def tearDown(self):
        self.dir.cleanup()

    def run_listing(self, fake, mode, send_for_review=False):
        return quietly(play.run_listing, client(fake), play.Report(), self.root, mode, send_for_review)

    def play_listings(self):
        return {
            "en-US": {"title": "NapReceiver: RTSP Baby Monitor", "shortDescription": "Short text", "fullDescription": "Line one\nTyped in the console"},
            "fr-FR": {"title": "Moniteur"},
        }

    def test_diff_changes_nothing(self):
        fake = FakePlay(listings=self.play_listings(), images={("en-US", "phoneScreenshots"): 3})
        result, out = self.run_listing(fake, "diff")
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("| en-US | fullDescription | changed |", out)
        self.assertIn("| en-US | title | same |", out)
        self.assertIn("| de-DE | title | new |", out)
        self.assertIn("| fr-FR | title | only in Google Play |", out)
        self.assertIn("-Typed in the console", out)
        self.assertIn("+Line two", out)
        self.assertIn("| en-US | 0 | 0 | 3 |", out)

    def test_apply_writes_only_what_differs(self):
        fake = FakePlay(listings=self.play_listings())
        result, _ = self.run_listing(fake, "apply")
        self.assertEqual(result, 0)
        writes = [(m, p.split("/", 2)[-1], json.loads(b) if b else None) for m, p, _, b in fake.requests if m in ("PATCH", "PUT")]
        self.assertEqual(
            writes,
            [
                ("PUT", "listings/de-DE", {"language": "de-DE", "title": "NapReceiver: RTSP-Babyphone"}),
                ("PATCH", "listings/en-US", {"language": "en-US", "fullDescription": "Line one\nLine two"}),
            ],
        )
        self.assertEqual(fake.committed, [{"changesNotSentForReview": "true"}])

    def test_apply_with_nothing_to_do_commits_nothing(self):
        fake = FakePlay(listings={"en-US": {"title": "NapReceiver: RTSP Baby Monitor", "shortDescription": "Short text", "fullDescription": "Line one\nLine two"}, "de-DE": {"title": "NapReceiver: RTSP-Babyphone"}})
        self.run_listing(fake, "apply")
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.committed, [])

    def test_empty_file_never_blanks_google_play(self):
        write(self.root / "en-US" / "full_description.txt", "\n")
        fake = FakePlay(listings=self.play_listings())
        _, out = self.run_listing(fake, "apply")
        self.assertIn("| en-US | fullDescription | empty in the repository |", out)
        bodies = [json.loads(b) for m, _, _, b in fake.requests if m in ("PATCH", "PUT")]
        self.assertFalse(any("fullDescription" in b for b in bodies))

    def test_too_long_text_is_refused_before_writing(self):
        write(self.root / "en-US" / "title.txt", "x" * 31)
        fake = FakePlay(listings=self.play_listings())
        with self.assertRaises(play.Refusal):
            self.run_listing(fake, "apply")
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())

    def test_no_texts_in_the_repository(self):
        with self.assertRaises(play.Refusal):
            quietly(play.run_listing, client(FakePlay()), play.Report(), Path(self.dir.name) / "none", "diff", False)


class MainTest(unittest.TestCase):
    def test_no_token_fails_closed(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            result, out = quietly(play.main, ["play.py", "check"])
        self.assertEqual(result, 1)
        self.assertIn("PLAY_ACCESS_TOKEN", out)

    def test_token_is_never_printed(self):
        fake = FakePlay(fail={("POST", "edits"): (403, "The caller does not have permission")})
        with mock.patch.dict(os.environ, {"PLAY_ACCESS_TOKEN": "test-token"}, clear=True), mock.patch.object(play.urllib.request, "urlopen", fake):
            result, out = quietly(play.main, ["play.py", "check"])
        self.assertEqual(result, 1)
        self.assertIn("HTTP 403", out)
        self.assertNotIn("test-token", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
