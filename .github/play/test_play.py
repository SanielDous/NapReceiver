#!/usr/bin/env python3
"""Tests of play.py without a credential and without the network. Run: python3 -I .github/play/test_play.py

FakePlay stands in for the Google Play Developer API: it answers the requests play.py makes from a
small in-memory app, records every request, and fails a test that makes a request it does not
know. So the tests also show which commands write and which only read.
"""

import base64
import contextlib
import hashlib
import importlib.util
import io
import json
import os
import re
import shutil
import struct
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
import zlib
from pathlib import Path
from unittest import mock

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("play", Path(__file__).with_name("play.py"))
play = importlib.util.module_from_spec(spec)
spec.loader.exec_module(play)

IMAGE_TYPE_NAMES = {"icon", "featureGraphic", "phoneScreenshots", "sevenInchScreenshots", "tenInchScreenshots", "tvScreenshots", "wearScreenshots", "tvBanner"}
PREFIX = f"/androidpublisher/v3/applications/{play.PACKAGE}/"
UPLOAD_PREFIX = f"/upload/androidpublisher/v3/applications/{play.PACKAGE}/"
MUST_NOT = "Changes are sent for review automatically. The query parameter changesNotSentForReview must not be set."
PLEASE = (
    "Changes cannot be sent for review automatically. Please set the query parameter changesNotSentForReview to true. "
    "Once committed, the changes in this edit can be sent for review from the Google Play Console UI."
)
# The queries of a commit: held back, and sent for review, both with the guard against cancelling
# a review that is running.
HELD = {"changesNotSentForReview": "true", "changesInReviewBehavior": "ERROR_IF_IN_REVIEW"}
SENT = {"changesInReviewBehavior": "ERROR_IF_IN_REVIEW"}
# Google's refusal of ERROR_IF_IN_REVIEW as the reference describes it (HTTP 400).
IN_REVIEW = {
    "code": 400,
    "message": "You already have changes in review. Cancel this review or wait for it to complete before you try again.",
    "status": "FAILED_PRECONDITION",
    "details": [
        {
            "@type": "type.googleapis.com/google.rpc.ErrorInfo",
            "reason": "CHANGES_ALREADY_IN_REVIEW",
            "domain": "androidpublisher.googleapis.com",
        }
    ],
}


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="")


class Response(io.BytesIO):
    pass


class NotFound(Exception):
    pass


class FakePlay:
    """A fake of the API with one app.

    `fail` maps (method, path suffix) to (status, message) for every such request;
    `commit_errors` is a list of answers for the next commits, one per commit (HTTP 400): a
    message, or the whole "error" object of Google's answer;
    `network` is a set of (method, path suffix) that get no answer at all.

    Pictures live per edit, as in Google Play: an edit starts with a copy of `images` (what Google
    Play shows), its deletes and uploads change only that copy, and only a commit makes the copy
    what Google Play shows. `drop_uploads` answers uploads with success without keeping them,
    `reorder_uploads` lists what an edit uploaded in reverse order, `on_upload` runs before each
    upload.
    """

    def __init__(self, tracks=None, bundles=None, listings=None, images=None, fail=None, commit_errors=None, network=None, default_language="en-US"):
        self.tracks = tracks if tracks is not None else [{"track": t, "releases": []} for t in ("internal", "alpha", "beta", "production")]
        self.bundles = bundles or []
        self.listings = listings or {}
        self.images = images or {}
        self.fail = fail or {}
        self.commit_errors = list(commit_errors or [])
        self.network = network or set()
        self.requests = []
        self.edits = 0
        self.open_edits = set()
        self.committed = []
        self.upload_code = 401
        self.created = set()
        self.uploads = []
        self.default_language = default_language
        self.drafts = {}
        self.draft_listings = {}
        self.uploaded = {}
        self.drop_uploads = False
        self.reorder_uploads = False
        self.on_upload = None

    def writes(self):
        """Requests that change something beyond opening and deleting an edit."""
        return [(m, p, q) for m, p, q, _ in self.requests if m not in ("GET", "DELETE") and p != "edits"]

    def __call__(self, request, timeout=None):
        url = urllib.parse.urlsplit(request.full_url)
        assert url.scheme == "https" and url.netloc == "androidpublisher.googleapis.com", request.full_url
        method = request.get_method()
        upload = url.path.startswith(UPLOAD_PREFIX)
        path = url.path[len(UPLOAD_PREFIX if upload else PREFIX):]
        query = dict(urllib.parse.parse_qsl(url.query))
        assert request.headers.get("Authorization") == "Bearer test-token", "token missing"
        body = request.data
        self.requests.append((method, path, query, body))
        for fail_method, suffix in self.network:
            if method == fail_method and path.endswith(suffix):
                raise urllib.error.URLError("timed out")
        for (fail_method, suffix), (status, message) in self.fail.items():
            if method == fail_method and path.endswith(suffix):
                raise self.http_error(request, status, message)
        if method == "POST" and path.endswith(":commit") and self.commit_errors:
            raise self.http_error(request, 400, self.commit_errors.pop(0))
        try:
            answer = self.answer(method, path, query, body, upload, request.get_header("Content-type"))
        except NotFound as missing:
            raise self.http_error(request, 404, str(missing)) from None
        return Response(json.dumps(answer).encode())

    @staticmethod
    def http_error(request, status, message):
        error = message if isinstance(message, dict) else {"code": status, "message": message}
        body = io.BytesIO(json.dumps({"error": error}).encode())
        return urllib.error.HTTPError(request.full_url, status, "error", {}, body)

    def answer_images(self, edit, method, key, query, body, upload, request_type):
        """edits.images: list, deleteall and upload (media upload on the /upload/ path with
        uploadType=media). `images` maps (language, image type) to the SHA-256s Google keeps, in
        order. A language without a listing answers 404."""
        language, kind = key
        assert kind in IMAGE_TYPE_NAMES, f"unknown image type {kind}"
        draft = self.drafts[edit]
        if language not in self.listings and language not in self.draft_listings[edit]:
            assert method == "GET", f"{method} on pictures of a language with no listing: {language}"
            raise NotFound(f"Listing for language {language} not found.")
        if method == "GET" and not upload:
            hashes = draft.get(key, [])
            if self.reorder_uploads and key in self.uploaded.get(edit, set()):
                hashes = list(reversed(hashes))
            return {"images": [{"id": f"{kind}-{i}", "url": "https://example.invalid/x", "sha1": "0" * 40, "sha256": h} for i, h in enumerate(hashes)]} if hashes else {}
        if method == "DELETE" and not upload:
            deleted = draft.pop(key, [])
            return {"deleted": [{"id": str(i), "sha256": h} for i, h in enumerate(deleted)]}
        if method == "POST" and upload:
            assert query == {"uploadType": "media"}, query
            assert request_type in ("image/png", "image/jpeg"), request_type
            if self.on_upload:
                self.on_upload(language, kind)
            stored = self.stored_sha256(body)
            if not self.drop_uploads:
                draft.setdefault(key, []).append(stored)
            self.uploaded.setdefault(edit, set()).add(key)
            self.uploads.append((language, kind, body))
            return {"image": {"id": f"{kind}-new", "sha1": hashlib.sha1(body).hexdigest(), "sha256": stored}}
        raise AssertionError(f"unexpected image request {method} {key}")

    def stored_sha256(self, body):
        return hashlib.sha256(body).hexdigest()

    def answer(self, method, path, query, body, upload, request_type=None):
        parts = path.split("/")
        if method == "POST" and path == "edits":
            self.edits += 1
            self.open_edits.add(str(self.edits))
            self.drafts[str(self.edits)] = {key: list(value) for key, value in self.images.items()}
            self.draft_listings[str(self.edits)] = set()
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
            self.images = self.drafts[edit]  # only now does Google Play show the edit's pictures
            self.created |= self.draft_listings[edit]
            return {"id": edit}
        if method == "GET" and rest == ["details"]:
            return {"defaultLanguage": self.default_language}
        if method == "GET" and rest == ["tracks"]:
            return {"kind": "x", "tracks": self.tracks}
        if method == "GET" and rest == ["bundles"]:
            return {"bundles": self.bundles}
        if method == "GET" and rest == ["listings"]:
            return {"listings": [{"language": k, **v} for k, v in self.listings.items()]}
        if len(rest) == 3 and rest[0] == "listings":
            return self.answer_images(edit, method, (rest[1], rest[2]), query, body, upload, request_type)
        if method in ("PATCH", "PUT") and len(rest) == 2 and rest[0] == "listings":
            self.draft_listings[edit].add(rest[1])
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


def client(fake, read_only=True):
    return play.Client("test-token", opener=fake, read_only=read_only)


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
        self.assertEqual(play.resolve_ref(" v0.4.1 ", run), ("tag", "a" * 40, "0.4.1", "v0.4.1"))

    def test_commit_on_main(self):
        run = self.fake_git(commits={"abc1234": "b" * 40}, ancestors={"b" * 40})
        self.assertEqual(play.resolve_ref("abc1234", run), ("commit", "b" * 40, None, ""))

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

    def test_release_key_is_the_default(self):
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
            INPUT_REF=" v0.4.1", INPUT_TRACK="internal", INPUT_STATUS="draft", INPUT_DRY_RUN="true",
            INPUT_KEEP_BUNDLE="false", INPUT_CONFIRM="", PLAY_UPLOAD_CERT_SHA256="AB" * 32,
        )
        base.update(extra)
        return base

    LANGUAGES = ("de-DE", "en-US", "fr-FR")

    def run_preflight(self, env, notes=LANGUAGES):
        """notes: the languages that have changelogs/401.txt; every one of LANGUAGES has a listing."""
        def run(*args):
            if args[0] == "rev-parse":
                return (0, "a" * 40) if args[3] == "refs/tags/v0.4.1^{commit}" else (1, "")
            return (0, "")

        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(os.environ, {**env, "GITHUB_OUTPUT": str(Path(tmp) / "out")}, clear=True):
            metadata = Path(tmp) / "android"
            for language in self.LANGUAGES:
                write(metadata / language / "title.txt", "NapReceiver\n")
                if language in notes:
                    write(metadata / language / "changelogs" / "401.txt", "Fixed the alarm.\n")
            quietly(play.cmd_preflight_bundle, None, run, metadata)
            return dict(line.split("=", 1) for line in (Path(tmp) / "out").read_text().splitlines())

    def test_a_real_upload_without_notes_in_every_language_stops_before_the_build(self):
        with self.assertRaises(play.Refusal) as caught:
            self.run_preflight(self.env(INPUT_DRY_RUN="false"), notes=("en-US",))
        message = str(caught.exception)
        self.assertIn("de-DE, fr-FR", message)
        self.assertIn("de-DE/changelogs/401.txt", message)
        self.assertIn("fr-FR/changelogs/401.txt", message)
        self.assertNotIn("en-US/changelogs", message)
        self.assertIn("notes_from_github", message)

    def test_the_notes_are_not_required_in_a_dry_run_or_with_keep_bundle_or_on_purpose(self):
        for name, env in {
            "dry run": self.env(),
            "keep bundle": self.env(INPUT_KEEP_BUNDLE="true"),
            "notes from github": self.env(INPUT_DRY_RUN="false", INPUT_NOTES_FROM_GITHUB="true"),
        }.items():
            with self.subTest(name=name):
                self.assertEqual(self.run_preflight(env, notes=())["version"], "0.4.1")

    def test_a_real_upload_with_notes_in_every_language_goes_on(self):
        self.assertEqual(self.run_preflight(self.env(INPUT_DRY_RUN="false"))["handover"], "true")

    def test_outputs_with_the_normalised_tag(self):
        self.assertEqual(
            self.run_preflight(self.env()),
            {"kind": "tag", "commit": "a" * 40, "version": "0.4.1", "tag": "v0.4.1", "signing": "release", "handover": "false"},
        )

    def test_the_bundle_leaves_the_runner_only_for_an_upload_or_when_kept(self):
        self.assertEqual(self.run_preflight(self.env())["handover"], "false")
        self.assertEqual(self.run_preflight(self.env(INPUT_DRY_RUN="false"))["handover"], "true")
        self.assertEqual(self.run_preflight(self.env(INPUT_KEEP_BUNDLE="true"))["handover"], "true")

    def test_the_build_preflight_ignores_the_play_credential(self):
        # The job that holds the signing key must not need, or read, any Google Play setting.
        out = self.run_preflight(self.env(PLAY_WIF_PROVIDER="x", HAS_PLAY_SERVICE_ACCOUNT_JSON="true"))
        self.assertNotIn("auth", out)
        source = Path(play.__file__).read_text(encoding="utf-8")
        body = source.split("def cmd_preflight_bundle", 1)[1].split("\ndef ", 1)[0]
        self.assertNotIn("auth", body)
        self.assertNotIn("PLAY_SERVICE_ACCOUNT", body)

    def test_fails_closed(self):
        cases = {
            "fingerprint": self.env(PLAY_UPLOAD_CERT_SHA256=""),
            "signing": self.env(HAS_RELEASE_KEY_PASSWORD="false"),
            "production": self.env(INPUT_TRACK="production", INPUT_DRY_RUN="false"),
            "unknown tag": self.env(INPUT_REF="v9.9.9"),
        }
        for name, env in cases.items():
            with self.subTest(name=name), self.assertRaises(play.Refusal):
                self.run_preflight(env)


class TextRulesTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name)

    def tearDown(self):
        self.dir.cleanup()

    def test_like_check_texts(self):
        path = self.root / "t.txt"
        path.write_bytes("Title\r\n\n".encode())
        self.assertEqual(play.store_text(path), "Title")
        path.write_bytes(" Title \n".encode())
        self.assertEqual(play.store_text(path), " Title ")

    def test_byte_order_mark_is_refused(self):
        path = self.root / "t.txt"
        path.write_bytes(b"\xef\xbb\xbfTitle\n")
        with self.assertRaises(play.Refusal):
            play.store_text(path)

    def test_utf16_length(self):
        self.assertEqual(play.length("abc"), 3)
        self.assertEqual(play.length("ä"), 1)
        self.assertEqual(play.length("\U0001F476"), 2)  # an emoji counts two

    def test_shorten_counts_utf16_and_keeps_an_entry(self):
        text = "Features:\n\n- " + "\U0001F476" * 400
        short = play.shorten(text)
        self.assertLessEqual(play.length(short), 500)
        self.assertIn("- ", short)
        self.assertTrue(short.endswith("…"))

    def test_shorten_never_leaves_only_a_heading(self):
        text = "Features:\n\n- " + "x" * 600
        short = play.shorten(text)
        self.assertNotEqual(short.rstrip("…").strip(), "Features:")
        self.assertIn("- xxx", short)
        self.assertLessEqual(play.length(short), 500)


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

    def test_whitespace_only_changelog_counts_as_none(self):
        write(self.root / "en-US" / "changelogs" / "401.txt", "  \n\t\n")
        notes, source = play.select_notes(self.root, 401, "")
        self.assertEqual((notes, source), ({}, "none"))

    def test_too_long_changelog_is_refused(self):
        write(self.root / "en-US" / "changelogs" / "401.txt", "\U0001F476" * 251)  # 502 code units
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
        self.assertLessEqual(play.length(notes["en-US"]), 500)
        self.assertTrue(notes["en-US"].endswith("…"))

    def test_no_notes(self):
        self.assertEqual(play.select_notes(self.root, 200, ""), ({}, "none"))


class NotesCheckTest(unittest.TestCase):
    """Every language folder of the store listing needs changelogs/<versionCode>.txt for a real
    upload; a dry run warns, notes_from_github allows the old fallback on purpose."""

    LANGUAGES = ("de-DE", "en-US", "es-419", "pl-PL")

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name) / "android"
        for language in self.LANGUAGES:
            write(self.root / language / "title.txt", "NapReceiver\n")
        (self.root / "not a language").mkdir()  # no store listing folder: never required

    def tearDown(self):
        self.dir.cleanup()

    def notes(self, languages, text="Picture in a small window.\n"):
        for language in languages:
            write(self.root / language / "changelogs" / "1000.txt", text)

    def check(self, dry_run, notes_from_github=False):
        return quietly(play.check_notes, self.root, "0.10.0", 1000, dry_run, notes_from_github)

    def test_complete_notes_pass_in_every_mode(self):
        self.notes(self.LANGUAGES)
        for dry_run in (True, False):
            for escape in (True, False):
                self.assertEqual(self.check(dry_run, escape), ([], ""))

    def test_missing_and_empty_notes_stop_a_real_upload(self):
        self.notes(("en-US", "es-419"))
        self.notes(("pl-PL",), " \n\t\n")  # only white space counts as missing
        write(self.root / "de-DE" / "changelogs" / "999.txt", "Another version.\n")
        with self.assertRaises(play.Refusal) as caught:
            self.check(dry_run=False)
        message = str(caught.exception)
        self.assertIn("version 0.10.0 (version code 1000)", message)
        self.assertIn("2 store language(s): de-DE, pl-PL", message)
        for language in ("de-DE", "pl-PL"):
            self.assertIn((self.root / language / "changelogs" / "1000.txt").as_posix(), message)
        for language in ("en-US", "es-419"):
            self.assertNotIn(f"{language}/changelogs", message)
        self.assertIn("Nothing was sent to Google Play", message)
        self.assertIn("notes_from_github", message)

    def test_a_dry_run_only_warns_and_names_the_languages(self):
        self.notes(("en-US",))
        missing, out = self.check(dry_run=True)
        self.assertEqual([path.parent.parent.name for path in missing], ["de-DE", "es-419", "pl-PL"])
        self.assertTrue(out.startswith("::warning title=Release notes missing::"), out)
        self.assertIn("de-DE, es-419, pl-PL", out)
        self.assertIn("A real upload would stop", out)
        self.assertEqual(out.count("\n"), 1)  # one workflow command on one line

    def test_notes_from_github_lets_a_real_upload_go_on(self):
        missing, out = self.check(dry_run=False, notes_from_github=True)
        self.assertEqual(len(missing), 4)
        self.assertIn("::notice title=Notes from GitHub::", out)
        # Then the old fallback picks the notes: the English GitHub release notes.
        notes, source = play.select_notes(self.root, 1000, NotesTest.GITHUB_NOTES)
        self.assertEqual((sorted(notes), source), (["en-US"], "GitHub release notes"))

    def run_notes(self, *extra):
        out = Path(self.dir.name) / "notes.json"
        github = Path(self.dir.name) / "github.md"
        github.write_text(NotesTest.GITHUB_NOTES, encoding="utf-8")
        argv = ["play.py", "notes", "--version", "0.10.0", "--metadata", str(self.root), "--github-notes", str(github), "--out", str(out), *extra]
        with mock.patch.dict(os.environ, {}, clear=True):
            result, log = quietly(play.main, argv)
        return result, log, json.loads(out.read_text(encoding="utf-8")) if out.is_file() else None

    def test_the_notes_command_is_strict_unless_told_otherwise(self):
        self.notes(("en-US",))
        for extra in ((), ("--dry-run", "false"), ("--dry-run", "false", "--notes-from-github", "false")):
            with self.subTest(extra=extra):
                result, log, written = self.run_notes(*extra)
                self.assertEqual(result, 1)
                self.assertIn("::error::", log)
                self.assertIsNone(written)

    def test_the_notes_command_in_a_dry_run_and_with_the_escape(self):
        self.notes(("en-US",))
        result, log, written = self.run_notes("--dry-run", "true")
        self.assertEqual(result, 0)
        self.assertIn("::warning title=Release notes missing::", log)
        self.assertEqual(sorted(written), ["en-US"])
        result, log, written = self.run_notes("--dry-run", "false", "--notes-from-github", "true")
        self.assertEqual(result, 0)
        self.assertEqual(sorted(written), ["en-US"])  # the file that exists, as before

    def test_the_notes_command_with_complete_notes(self):
        self.notes(self.LANGUAGES)
        result, log, written = self.run_notes("--dry-run", "false")
        self.assertEqual(result, 0)
        self.assertEqual(sorted(written), sorted(self.LANGUAGES))
        self.assertNotIn("::", log)

    def test_the_store_listing_of_the_repository_has_notes_for_the_last_release(self):
        # The ten languages of today; every one has the notes of 0.10.0.
        root = Path(__file__).resolve().parents[2] / "fastlane" / "metadata" / "android"
        self.assertGreaterEqual(len(play.repo_languages(root)), 10)
        self.assertEqual(play.missing_notes(root, 1000), [])


class ReadOnlyClientTest(unittest.TestCase):
    def test_refuses_everything_that_writes(self):
        fake = FakePlay()
        reader = client(fake)
        edit_id = reader.call("POST", "edits", body={})["id"]
        reader.call("GET", f"edits/{edit_id}/tracks")
        for method, path in (
            ("PUT", f"edits/{edit_id}/tracks/internal"),
            ("PATCH", f"edits/{edit_id}/listings/en-US"),
            ("POST", f"edits/{edit_id}:commit"),
            ("POST", f"edits/{edit_id}/bundles"),
            ("DELETE", f"edits/{edit_id}/listings/en-US"),
        ):
            with self.subTest(method=method, path=path), self.assertRaises(play.Refusal):
                reader.call(method, path)
        with self.assertRaises(play.Refusal):
            reader.call("POST", f"edits/{edit_id}/bundles", upload=True, data=b"x")
        reader.call("DELETE", f"edits/{edit_id}")
        self.assertEqual(fake.writes(), [])


class CheckTest(unittest.TestCase):
    def test_reads_and_deletes_its_edit(self):
        fake = FakePlay(
            tracks=[{"track": "internal", "releases": [{"name": "0.1.0", "status": "completed", "versionCodes": ["100"]}]}, {"track": "production"}],
            bundles=[{"versionCode": 100}],
            listings={"en-US": {"title": "NapReceiver"}},
        )
        report = play.Report()
        result, _ = quietly(play.run_check, client(fake), report)
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("| internal | 0.1.0 | completed | 100 |", report.text())
        self.assertIn("version codes): 100", report.text())

    def test_errors_carry_a_hint(self):
        fake = FakePlay(fail={("POST", "edits"): (404, "Package not found: io.github.sanieldous.napreceiver.")})
        with self.assertRaises(play.ApiError) as caught:
            quietly(play.run_check, client(fake), play.Report())
        self.assertEqual(caught.exception.status, 404)
        self.assertIn("first bundle", caught.exception.hint())
        self.assertIn("Users and permissions", play.ApiError(403, "x").hint())
        self.assertIn("release_status draft", play.ApiError(400, "Only releases with status draft may be created on draft app.").hint())

    def test_a_failing_delete_does_not_hide_the_error(self):
        fake = FakePlay(fail={("GET", "tracks"): (500, "Backend error")}, network={("DELETE", "edits/1")})
        with self.assertRaises(play.ApiError) as caught:
            quietly(play.run_check, client(fake), play.Report())
        self.assertIn("Backend error", str(caught.exception))


class UploadTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.aab = Path(self.dir.name) / "app.aab"
        self.aab.write_bytes(b"bundle bytes")

    def tearDown(self):
        self.dir.cleanup()

    def upload(self, fake, dry_run, status="draft", track="internal", allow=False, notes=None, confirm=""):
        self.report = play.Report()
        # A dry run gets no file: the bundle stays on the build runner.
        return quietly(
            play.run_upload, client(fake, read_only=dry_run), self.report, "" if dry_run else str(self.aab), "0.4.1", track, status,
            notes if notes is not None else {"en-US": "Fixed the alarm."}, dry_run, allow, confirm, self.sha256(),
        )

    def sha256(self):
        return hashlib.sha256(self.aab.read_bytes()).hexdigest()

    def test_the_sha256_of_the_build_job_is_checked(self):
        fake = FakePlay()
        with self.assertRaises(play.Refusal) as caught:
            quietly(
                play.run_upload, client(fake, read_only=False), play.Report(), str(self.aab), "0.4.1", "internal", "draft",
                {}, False, False, "", "0" * 64,
            )
        self.assertIn("another SHA-256", str(caught.exception))
        self.assertEqual(fake.writes(), [])

    def test_a_missing_sha256_or_file_is_refused(self):
        with self.assertRaises(play.Refusal):
            quietly(play.run_upload, client(FakePlay()), play.Report(), "", "0.4.1", "internal", "draft", {}, True, False, "", "")
        with self.assertRaises(play.Refusal):
            quietly(
                play.run_upload, client(FakePlay(), read_only=False), play.Report(), "", "0.4.1", "internal", "draft",
                {}, False, False, "", self.sha256(),
            )

    def test_dry_run_uploads_nothing(self):
        fake = FakePlay()
        result, out = self.upload(fake, dry_run=True)
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("Dry run", out)

    def test_real_upload_needs_a_writing_client(self):
        with self.assertRaises(play.Refusal):
            quietly(play.run_upload, client(FakePlay()), play.Report(), str(self.aab), "0.4.1", "internal", "draft", {}, False, False, "", self.sha256())

    def test_production_confirmation_is_checked_again(self):
        fake = FakePlay()
        with self.assertRaises(play.Refusal):
            self.upload(fake, dry_run=False, track="production", confirm="")
        self.assertEqual(fake.requests, [])
        self.upload(FakePlay(), dry_run=False, track="production", confirm="production 0.4.1")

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
        self.assertEqual(fake.committed, [HELD])

    def test_must_not_be_set_without_permission_commits_nothing(self):
        fake = FakePlay(commit_errors=[MUST_NOT])
        with self.assertRaises(play.Refusal) as caught:
            self.upload(fake, dry_run=False, allow=False)
        self.assertIn("allow_send_for_review", str(caught.exception))
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())  # the edit was deleted

    def test_must_not_be_set_with_permission_commits_the_same_edit_once_more(self):
        fake = FakePlay(commit_errors=[MUST_NOT])
        result, _ = self.upload(fake, dry_run=False, allow=True)
        self.assertEqual(result, 0)
        commits = [(p, q) for m, p, q, _ in fake.requests if p.endswith(":commit")]
        self.assertEqual(commits, [("edits/1:commit", HELD), ("edits/1:commit", SENT)])
        self.assertEqual(fake.committed, [SENT])
        self.assertIn("sent for review", self.report.text())

    def commits(self, fake):
        return [q for m, p, q, _ in fake.requests if m == "POST" and p.endswith(":commit")]

    def test_every_commit_names_the_guard_against_cancelling_a_review(self):
        for errors, allow in (([], False), ([MUST_NOT], True)):
            fake = FakePlay(commit_errors=errors)
            self.upload(fake, dry_run=False, allow=allow)
            self.assertTrue(self.commits(fake))
            for query in self.commits(fake):
                self.assertEqual(query.get("changesInReviewBehavior"), "ERROR_IF_IN_REVIEW", query)
        self.assertIn("never cancelled", self.report.text())

    def test_changes_in_review_commit_nothing_and_try_no_other_commit(self):
        for errors in ([IN_REVIEW], [MUST_NOT, IN_REVIEW]):
            fake = FakePlay(commit_errors=errors)
            with self.assertRaises(play.InReview) as caught:
                self.upload(fake, dry_run=False, allow=True)
            self.assertIn("Changes in review", str(caught.exception))
            self.assertIn("replace_review", str(caught.exception))
            self.assertEqual(fake.committed, [])
            self.assertEqual(len(self.commits(fake)), len(errors))  # no further commit after the refusal
            self.assertNotIn("CANCEL_IN_REVIEW_AND_SUBMIT", json.dumps(self.commits(fake)))
            self.assertEqual(fake.open_edits, set())  # the edit was deleted
            self.assertEqual(fake.requests[-1][0], "DELETE")

    def test_changes_in_review_are_recognised_without_the_reason(self):
        loose = {"code": 400, "status": "FAILED_PRECONDITION", "message": "You already have changes in review."}
        legacy = {"code": 400, "message": "Something", "errors": [{"reason": "CHANGES_ALREADY_IN_REVIEW"}]}
        for error in (loose, legacy):
            fake = FakePlay(commit_errors=[error])
            with self.assertRaises(play.InReview):
                self.upload(fake, dry_run=False, allow=True)
            self.assertEqual(len(self.commits(fake)), 1)
        # The words alone, with another status, are an ordinary error.
        fake = FakePlay(commit_errors=[{"code": 400, "status": "INVALID_ARGUMENT", "message": "No changes in review allowed here."}])
        with self.assertRaises(play.ApiError) as caught:
            self.upload(fake, dry_run=False, allow=True)
        self.assertNotIsInstance(caught.exception, play.InReview)

    def test_an_unknown_400_stays_an_ordinary_failure(self):
        fake = FakePlay(commit_errors=[{"code": 400, "status": "INVALID_ARGUMENT", "message": "Something else is wrong."}])
        with self.assertRaises(play.ApiError) as caught:
            self.upload(fake, dry_run=False, allow=True)
        self.assertFalse(caught.exception.in_review())
        self.assertEqual(len(self.commits(fake)), 1)
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())

    def test_replace_review_sends_the_cancelling_value_explicitly(self):
        for errors, allow in (([], False), ([MUST_NOT], True)):
            fake = FakePlay(commit_errors=errors)
            self.report = play.Report()
            quietly(
                play.run_upload, client(fake, read_only=False), self.report, str(self.aab), "0.4.1", "internal", "draft",
                {}, False, allow, "", self.sha256(), True,
            )
            for query in self.commits(fake):
                self.assertEqual(query.get("changesInReviewBehavior"), "CANCEL_IN_REVIEW_AND_SUBMIT", query)
            self.assertEqual(len(fake.committed), 1)
            self.assertIn("**cancelled**", self.report.text())

    COMBINATION = {
        "code": 400,
        "status": "INVALID_ARGUMENT",
        "message": "changesInReviewBehavior cannot be used together with changesNotSentForReview.",
    }

    def test_a_refused_combination_with_the_held_commit_never_falls_back_to_the_default(self):
        # Without allow_send_for_review: nothing is committed, and the held commit is not repeated.
        fake = FakePlay(commit_errors=[self.COMBINATION])
        with self.assertRaises(play.Refusal) as caught:
            self.upload(fake, dry_run=False, allow=False)
        self.assertIn("together with changesNotSentForReview", str(caught.exception))
        self.assertEqual(self.commits(fake), [HELD])
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())
        # With it: the same edit is sent for review, still with the guard; never without the parameter.
        fake = FakePlay(commit_errors=[self.COMBINATION])
        _, out = self.upload(fake, dry_run=False, allow=True)
        self.assertEqual(self.commits(fake), [HELD, SENT])
        self.assertEqual(fake.committed, [SENT])
        self.assertIn("Not held back", out)
        # And if a review is running then, nothing is committed.
        fake = FakePlay(commit_errors=[self.COMBINATION, IN_REVIEW])
        with self.assertRaises(play.InReview):
            self.upload(fake, dry_run=False, allow=True)
        self.assertEqual(self.commits(fake), [HELD, SENT])
        self.assertEqual(fake.committed, [])

    def test_an_unknown_400_on_the_held_attempt_names_the_combination(self):
        for message in ("Request contains an invalid argument.", "Bad request."):
            fake = FakePlay(commit_errors=[{"code": 400, "status": "INVALID_ARGUMENT", "message": message}])
            with self.assertRaises(play.ApiError) as caught:
                self.upload(fake, dry_run=False, allow=True)
            self.assertIn("together with changesNotSentForReview", caught.exception.hint())
            self.assertIn("Nothing was committed", caught.exception.hint())
            self.assertEqual(self.commits(fake), [HELD])  # not widened into "cannot hold back"
            self.assertEqual(fake.committed, [])
            self.assertEqual(fake.open_edits, set())
        # An unknown 400 on the second commit is not the combination.
        fake = FakePlay(commit_errors=[MUST_NOT, {"code": 400, "message": "Request contains an invalid argument."}])
        with self.assertRaises(play.ApiError) as caught:
            self.upload(fake, dry_run=False, allow=True)
        self.assertNotIn("together with", caught.exception.hint())

    def test_the_snake_case_name_counts_as_a_refused_combination(self):
        snake = {"code": 400, "status": "INVALID_ARGUMENT", "message": "Invalid value at 'changes_in_review_behavior' (TYPE_ENUM)"}
        fake = FakePlay(commit_errors=[snake])
        self.upload(fake, dry_run=False, allow=True)
        self.assertEqual(self.commits(fake), [HELD, SENT])
        self.assertEqual(fake.committed, [SENT])

    def test_replace_review_does_not_advise_replace_review(self):
        self.assertIn("run with replace_review on", str(play.InReview()))
        message = str(play.InReview(replace_review=True))
        self.assertNotIn("run with replace_review on", message)
        self.assertIn("CANCEL_IN_REVIEW_AND_SUBMIT", message)
        fake = FakePlay(commit_errors=[IN_REVIEW])
        with self.assertRaises(play.InReview) as caught:
            quietly(
                play.run_upload, client(fake, read_only=False), play.Report(), str(self.aab), "0.4.1", "internal", "draft",
                {}, False, True, "", self.sha256(), True,
            )
        self.assertNotIn("run with replace_review on", str(caught.exception))

    def test_a_failed_delete_after_the_refusal_does_not_hide_it(self):
        fake = FakePlay(commit_errors=[IN_REVIEW], fail={("DELETE", "edits/1"): (500, "Backend error")})
        out = io.StringIO()
        with self.assertRaises(play.InReview) as caught, contextlib.redirect_stdout(out):
            play.run_upload(
                client(fake, read_only=False), play.Report(), str(self.aab), "0.4.1", "internal", "draft",
                {}, False, True, "", self.sha256(),
            )
        self.assertIn("Changes of this app are in review", str(caught.exception))
        self.assertIn("Could not delete the edit", out.getvalue())
        self.assertEqual(fake.committed, [])
        self.assertEqual([m for m, p, _, _ in fake.requests if p == "edits/1"], ["DELETE"])

    def test_changes_in_review_through_main_for_the_upload(self):
        with tempfile.TemporaryDirectory() as tmp:
            summary = Path(tmp) / "summary.md"
            notes = Path(tmp) / "notes.json"
            notes.write_text("{}", encoding="utf-8")
            fake = FakePlay(commit_errors=[IN_REVIEW])
            fake.upload_code = 401
            env = {"GITHUB_STEP_SUMMARY": str(summary), "PLAY_ACCESS_TOKEN": "test-token"}
            with mock.patch.dict(os.environ, env, clear=True), mock.patch.object(play.urllib.request, "urlopen", fake):
                result, out = quietly(
                    play.main,
                    ["play.py", "upload", "--aab", str(self.aab), "--sha256", self.sha256(), "--version", "0.4.1", "--track", "internal",
                     "--status", "draft", "--notes", str(notes), "--dry-run", "false", "--allow-send-for-review", "false"],
                )
            self.assertEqual(result, 1)
            self.assertIn("::error title=Changes in review::", out)
            self.assertEqual(self.commits(fake), [HELD])
            self.assertEqual(fake.committed, [])
            self.assertEqual(fake.open_edits, set())
            written = summary.read_text(encoding="utf-8")
            self.assertIn("### Nothing was committed: changes are in review", written)
            self.assertIn("run with replace_review on", written)

    def test_the_error_body_is_read_tolerantly(self):
        self.assertEqual(play.parse_error(b"not json", "Bad Request"), ("not json", "", ()))
        self.assertEqual(play.parse_error(b"", "Bad Request"), ("Bad Request", "", ()))
        self.assertEqual(play.parse_error(b'{"error": {"message": "m", "status": 3, "details": "x"}}', ""), ("m", "", ()))
        self.assertEqual(
            play.parse_error(json.dumps({"error": IN_REVIEW}).encode(), ""),
            (IN_REVIEW["message"], "FAILED_PRECONDITION", ("CHANGES_ALREADY_IN_REVIEW",)),
        )

    def test_please_set_is_an_error_with_a_hint(self):
        fake = FakePlay(commit_errors=[MUST_NOT, PLEASE])
        with self.assertRaises(play.ApiError) as caught:
            self.upload(fake, dry_run=False, allow=True)
        self.assertIn("Play Console", caught.exception.hint())
        self.assertEqual(fake.committed, [])

    def test_commit_without_answer_is_not_retried(self):
        fake = FakePlay(network={("POST", ":commit")})
        with self.assertRaises(play.Refusal) as caught:
            self.upload(fake, dry_run=False, allow=True)
        self.assertIn("may have gone through", str(caught.exception))
        commits = [p for m, p, _, _ in fake.requests if p.endswith(":commit")]
        self.assertEqual(len(commits), 1)
        self.assertFalse(any(m == "DELETE" for m, _, _, _ in fake.requests))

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
            self.upload(fake, dry_run=False)
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())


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

    def run_listing(self, fake, mode, allow=False, confirm=None):
        self.report = play.Report()
        confirm = play.LISTING_CONFIRMATION if confirm is None and mode == "apply" else (confirm or "")
        return quietly(play.run_listing, client(fake, read_only=mode != "apply"), self.report, self.root, mode, allow, confirm)

    def play_listings(self):
        return {
            "en-US": {"title": "NapReceiver: RTSP Baby Monitor", "shortDescription": "Short text", "fullDescription": "Line one\nTyped in the console"},
            "fr-FR": {"title": "Moniteur"},
        }

    def test_diff_changes_nothing(self):
        fake = FakePlay(listings=self.play_listings(), images={("en-US", "phoneScreenshots"): ["ab" * 32] * 3})
        result, _ = self.run_listing(fake, "diff")
        text = self.report.text()
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("| en-US | fullDescription | changed |", text)
        self.assertIn("| en-US | title | same |", text)
        self.assertIn("| de-DE | title | new |", text)
        self.assertIn("| fr-FR | title | only in Google Play |", text)
        self.assertIn("-Typed in the console", text)
        self.assertIn("+Line two", text)
        # The repository has no pictures here: Google's are listed and left alone.
        self.assertIn("| en-US | phoneScreenshots | only in Google Play | 0 | 3 |", text)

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
        self.assertEqual(fake.committed, [HELD])

    def test_apply_while_changes_are_in_review_commits_nothing_and_says_so(self):
        with tempfile.TemporaryDirectory() as tmp:
            summary = Path(tmp) / "summary.md"
            fake = FakePlay(listings=self.play_listings(), commit_errors=[MUST_NOT, IN_REVIEW])
            env = {"GITHUB_STEP_SUMMARY": str(summary), "PLAY_ACCESS_TOKEN": "test-token", "INPUT_CONFIRM": play.LISTING_CONFIRMATION}
            with mock.patch.dict(os.environ, env, clear=True), mock.patch.object(play.urllib.request, "urlopen", fake):
                result, out = quietly(
                    play.main,
                    ["play.py", "listing", "--mode", "apply", "--what", "texts", "--metadata", str(self.root), "--allow-send-for-review", "true"],
                )
            self.assertEqual(result, 1)
            self.assertIn("::error title=Changes in review::", out)
            self.assertIn("Nothing was committed", out)
            self.assertEqual(fake.committed, [])
            self.assertEqual(fake.open_edits, set())
            written = summary.read_text(encoding="utf-8")
            self.assertIn("### Nothing was committed: changes are in review", written)
            self.assertIn("Changes in review", written)
            self.assertIn("replace_review", written)

    def test_replace_review_reaches_the_commit_of_the_listing(self):
        fake = FakePlay(listings=self.play_listings())
        with mock.patch.dict(os.environ, {"PLAY_ACCESS_TOKEN": "test-token", "INPUT_CONFIRM": play.LISTING_CONFIRMATION}, clear=True), mock.patch.object(play.urllib.request, "urlopen", fake):
            result, _ = quietly(
                play.main,
                ["play.py", "listing", "--mode", "apply", "--what", "texts", "--metadata", str(self.root), "--allow-send-for-review", "false", "--replace-review", "true"],
            )
        self.assertEqual(result, 0)
        self.assertEqual(fake.committed, [{"changesNotSentForReview": "true", "changesInReviewBehavior": "CANCEL_IN_REVIEW_AND_SUBMIT"}])

    def test_apply_needs_the_confirmation_again(self):
        fake = FakePlay(listings=self.play_listings())
        with self.assertRaises(play.Refusal):
            self.run_listing(fake, "apply", confirm="yes")
        self.assertEqual(fake.requests, [])

    def test_apply_needs_a_writing_client(self):
        with self.assertRaises(play.Refusal):
            quietly(play.run_listing, client(FakePlay()), play.Report(), self.root, "apply", False, play.LISTING_CONFIRMATION)

    def test_apply_with_nothing_to_do_commits_nothing(self):
        fake = FakePlay(listings={"en-US": {"title": "NapReceiver: RTSP Baby Monitor", "shortDescription": "Short text", "fullDescription": "Line one\nLine two"}, "de-DE": {"title": "NapReceiver: RTSP-Babyphone"}})
        self.run_listing(fake, "apply")
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.committed, [])

    def test_empty_or_blank_file_never_blanks_google_play(self):
        for content in ("\n", "   \n\t\n"):
            with self.subTest(content=content):
                write(self.root / "en-US" / "full_description.txt", content)
                fake = FakePlay(listings=self.play_listings())
                self.run_listing(fake, "apply")
                self.assertIn("| en-US | fullDescription | empty in the repository |", self.report.text())
                bodies = [json.loads(b) for m, _, _, b in fake.requests if m in ("PATCH", "PUT")]
                self.assertFalse(any("fullDescription" in b for b in bodies))

    def test_too_long_text_shows_the_diff_and_writes_nothing(self):
        write(self.root / "en-US" / "title.txt", "\U0001F476" * 16)  # 32 code units
        fake = FakePlay(listings=self.play_listings())
        with self.assertRaises(play.Refusal):
            self.run_listing(fake, "apply")
        self.assertIn("| en-US | title | changed |", self.report.text())
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())

    def test_byte_order_mark_is_refused(self):
        (self.root / "en-US" / "title.txt").write_bytes(b"\xef\xbb\xbfNapReceiver\n")
        with self.assertRaises(play.Refusal):
            self.run_listing(FakePlay(listings=self.play_listings()), "diff")

    def test_no_texts_in_the_repository(self):
        with self.assertRaises(play.Refusal):
            quietly(play.run_listing, client(FakePlay()), play.Report(), Path(self.dir.name) / "none", "diff", False)


def png(width, height, color_type=2, tag=b""):
    """A PNG header that check_images.py reads (it does not decode screenshots); `tag` makes the
    bytes, and so the SHA-256, of two pictures differ."""

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    header = struct.pack(">IIBBBBB", width, height, 8, color_type, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"tEXt", b"Comment\x00" + tag) + chunk(b"IEND", b"")


def sha(data):
    return hashlib.sha256(data).hexdigest()


class ListingImagesTest(unittest.TestCase):
    PHONE = (1080, 1920)
    TABLET = (2560, 1440)

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        base = Path(self.dir.name)
        self.root = base / "android"
        self.icon = base / "icon-512.png"
        self.icon.write_bytes(png(512, 512, color_type=6, tag=b"icon"))
        self.files = {}
        write(self.root / "en-US" / "title.txt", "NapReceiver: RTSP Baby Monitor\n")
        write(self.root / "de-DE" / "title.txt", "NapReceiver: RTSP-Babyphone\n")
        self.picture("en-US", "featureGraphic.png", png(1024, 500, tag=b"feature en"))
        for n in (1, 2, 3):
            self.picture("en-US", f"phoneScreenshots/{n}.png", png(*self.PHONE, tag=f"phone en {n}".encode()))
        for n in (1, 2, 3, 4):
            self.picture("en-US", f"tenInchScreenshots/{n}.png", png(*self.TABLET, tag=f"tablet en {n}".encode()))
        for n in (1, 2):
            self.picture("de-DE", f"phoneScreenshots/{n}.png", png(*self.PHONE, tag=f"phone de {n}".encode()))

    def tearDown(self):
        self.dir.cleanup()

    def picture(self, language, name, data):
        path = self.root / language / "images" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        self.files[(language, name)] = data

    def h(self, language, name):
        return sha(self.files[(language, name)])

    def phone(self, language, *numbers):
        return [self.h(language, f"phoneScreenshots/{n}.png") for n in numbers]

    def play_listings(self):
        return {
            "en-US": {"title": "NapReceiver: RTSP Baby Monitor"},
            "de-DE": {"title": "NapReceiver: RTSP-Babyphone"},
            "fr-FR": {"title": "Moniteur"},
        }

    def play_images(self):
        """Google Play: en-US icon and feature graphic the same, phone picture 2 different, no
        tablet pictures; de-DE phone the same, a feature graphic the repository lacks, no icon;
        fr-FR (no folder in the repository) has screenshots."""
        return {
            ("en-US", "icon"): [sha(self.icon.read_bytes())],
            ("en-US", "featureGraphic"): [self.h("en-US", "featureGraphic.png")],
            ("en-US", "phoneScreenshots"): [self.phone("en-US", 1)[0], "cd" * 32, self.phone("en-US", 3)[0]],
            ("de-DE", "phoneScreenshots"): self.phone("de-DE", 1, 2),
            ("de-DE", "featureGraphic"): ["ef" * 32],
            ("fr-FR", "phoneScreenshots"): ["01" * 32, "02" * 32],
        }

    def run_listing(self, fake, mode, what="texts and images", allow=False):
        self.report = play.Report()
        confirm = play.LISTING_CONFIRMATION if mode == "apply" else ""
        return quietly(
            play.run_listing, client(fake, read_only=mode != "apply"), self.report, self.root, mode, allow, confirm, what, str(self.icon)
        )

    def image_writes(self, fake):
        """(method, language, type) of every request that changes a picture, in order."""
        out = []
        for method, path, _, _ in fake.requests:
            parts = path.split("/")
            if method != "GET" and len(parts) == 5 and parts[2] == "listings":
                out.append((method, parts[3], parts[4]))
        return out

    def test_diff_shows_every_state_and_changes_nothing(self):
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        result, out = self.run_listing(fake, "diff")
        text = self.report.text()
        self.assertEqual(result, 0)
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("| en-US | icon | same | 1 | 1 | – |", text)
        self.assertIn("| en-US | featureGraphic | same | 1 | 1 | – |", text)
        self.assertIn("| en-US | phoneScreenshots | changed | 3 | 3 | 2 changed |", text)
        self.assertIn("| en-US | tenInchScreenshots | new | 4 | 0 | – |", text)
        # de-DE has no icon of its own in Google Play: it shows the default language's (en-US).
        self.assertIn("| de-DE | icon | uses the default language's icon | 0 | 0 | – |", text)
        self.assertIn("| de-DE | phoneScreenshots | same | 2 | 2 | – |", text)
        self.assertIn("| de-DE | featureGraphic | only in Google Play | 0 | 1 | – |", text)
        self.assertIn("| fr-FR | phoneScreenshots | only in Google Play | 0 | 2 | – |", text)
        self.assertIn("2 picture type(s) differ", out)

    def test_positions_more_and_fewer(self):
        play_images = self.play_images()
        play_images[("en-US", "phoneScreenshots")] = self.phone("en-US", 1, 2)
        play_images[("de-DE", "phoneScreenshots")] = self.phone("de-DE", 1, 2) + ["09" * 32]
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "diff", what="images")
        self.assertIn("| en-US | phoneScreenshots | changed | 3 | 2 | 3 new |", self.report.text())
        self.assertIn("| de-DE | phoneScreenshots | changed | 2 | 3 | 3 only in Google Play |", self.report.text())

    def test_another_order_is_a_change(self):
        play_images = self.play_images()
        play_images[("en-US", "phoneScreenshots")] = self.phone("en-US", 2, 1, 3)
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "diff", what="images")
        self.assertIn("| en-US | phoneScreenshots | changed | 3 | 3 | 1 changed, 2 changed, the same pictures in another order |", self.report.text())

    def test_sha256_is_compared_in_any_spelling_without_a_download(self):
        hex_upper = self.h("en-US", "featureGraphic.png").upper()
        b64 = base64.b64encode(bytes.fromhex(self.phone("de-DE", 1)[0])).decode()
        b64url = base64.urlsafe_b64encode(bytes.fromhex(self.phone("de-DE", 2)[0])).decode().rstrip("=")
        play_images = self.play_images()
        play_images[("en-US", "featureGraphic")] = [hex_upper]
        play_images[("de-DE", "phoneScreenshots")] = [b64, b64url]
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "diff", what="images")
        self.assertIn("| en-US | featureGraphic | same |", self.report.text())
        self.assertIn("| de-DE | phoneScreenshots | same |", self.report.text())
        # Only the API was asked (the fake refuses other hosts); no picture was fetched.
        self.assertTrue(all(m == "GET" or p.startswith("edits") for m, p, _, _ in fake.requests))
        self.assertEqual(play.normalize_sha256("not a hash"), None)
        self.assertEqual(play.normalize_sha256(""), None)

    def test_an_unreadable_sha256_counts_as_changed(self):
        play_images = self.play_images()
        play_images[("en-US", "featureGraphic")] = ["???"]
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "diff", what="images")
        self.assertIn("| en-US | featureGraphic | changed | 1 | 1 | Google Play gave no readable SHA-256 |", self.report.text())

    def test_apply_replaces_only_the_types_that_differ_in_one_commit(self):
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        result, _ = self.run_listing(fake, "apply")
        self.assertEqual(result, 0)
        self.assertEqual(
            self.image_writes(fake),
            [("DELETE", "en-US", "phoneScreenshots")]
            + [("POST", "en-US", "phoneScreenshots")] * 3
            + [("POST", "en-US", "tenInchScreenshots")] * 4,
        )
        uploads = [(language, kind, body) for language, kind, body in fake.uploads]
        self.assertEqual(
            [body for language, kind, body in uploads if kind == "phoneScreenshots"],
            [self.files[("en-US", f"phoneScreenshots/{n}.png")] for n in (1, 2, 3)],
        )
        self.assertFalse(any(kind == "icon" for _, kind, _ in uploads))
        self.assertEqual(fake.committed, [HELD])
        self.assertEqual(len([p for _, p, _, _ in fake.requests if p.endswith(":commit")]), 1)
        # Afterwards Google Play has what the repository has.
        self.assertEqual(fake.images[("en-US", "phoneScreenshots")], self.phone("en-US", 1, 2, 3))
        self.assertIn("committed in one edit (held)", self.report.text())

    def test_apply_never_deletes_a_type_without_files_nor_touches_another_language(self):
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        self.run_listing(fake, "apply")
        touched = {(language, kind) for _, language, kind in self.image_writes(fake)}
        self.assertNotIn(("de-DE", "featureGraphic"), touched)
        self.assertFalse(any(language == "fr-FR" for language, _ in touched))
        self.assertFalse(any("fr-FR" in p for m, p, _, _ in fake.requests if m != "GET"))
        self.assertEqual(fake.images[("de-DE", "featureGraphic")], ["ef" * 32])
        self.assertEqual(fake.images[("fr-FR", "phoneScreenshots")], ["01" * 32, "02" * 32])

    def test_apply_texts_and_pictures_together_commit_once(self):
        listings = self.play_listings()
        listings["de-DE"] = {"title": "Typed in the console"}
        fake = FakePlay(listings=listings, images=self.play_images())
        self.run_listing(fake, "apply")
        writes = [(m, p.split("/", 2)[-1]) for m, p, _ in fake.writes()]
        self.assertEqual(writes[0], ("PATCH", "listings/de-DE"))  # texts first, then pictures
        self.assertEqual(writes[-1], ("POST", "1:commit"))
        self.assertEqual(len(fake.committed), 1)

    def test_apply_with_only_pictures_differing_commits_once(self):
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        self.run_listing(fake, "apply")
        self.assertFalse(any(m in ("PATCH", "PUT") for m, _, _ in fake.writes()))
        self.assertEqual(fake.committed, [HELD])

    def test_apply_with_nothing_different_commits_nothing(self):
        play_images = self.play_images()
        play_images[("en-US", "phoneScreenshots")] = self.phone("en-US", 1, 2, 3)
        play_images[("en-US", "tenInchScreenshots")] = [self.h("en-US", f"tenInchScreenshots/{n}.png") for n in (1, 2, 3, 4)]
        play_images[("de-DE", "icon")] = [sha(self.icon.read_bytes())]
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "apply")
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())
        self.assertIn("Nothing to apply", self.report.text())

    def test_screenshots_go_up_in_numeric_order(self):
        folder = Path(self.dir.name) / "ten"
        folder.mkdir()
        for n in (10, 3, 1, 2, 9, 4, 8, 5, 7, 6):  # written in another order on purpose
            (folder / f"{n}.png").write_bytes(png(*self.PHONE, tag=str(n).encode()))
        self.assertEqual([p.name for p in play.screenshot_files(folder)], [f"{n}.png" for n in range(1, 11)])
        play_images = self.play_images()
        play_images[("en-US", "phoneScreenshots")] = []
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "apply", what="images")
        bodies = [body for language, kind, body in fake.uploads if (language, kind) == ("en-US", "phoneScreenshots")]
        self.assertEqual(bodies, [self.files[("en-US", f"phoneScreenshots/{n}.png")] for n in (1, 2, 3)])

    def test_screenshot_names_are_exactly_one_to_n(self):
        for name, files in {"gap": ("1.png", "2.png", "4.png"), "hidden file": ("1.png", "2.png", ".DS_Store"), "zero": ("0.png", "1.png")}.items():
            with self.subTest(name=name):
                folder = Path(self.dir.name) / name
                folder.mkdir()
                for file in files:
                    (folder / file).write_bytes(png(*self.PHONE))
                with self.assertRaises(play.Refusal) as caught:
                    play.screenshot_files(folder)
                if name == "hidden file":
                    self.assertIn(".DS_Store", str(caught.exception))
        self.picture("en-US", "phoneScreenshots/5.png", png(*self.PHONE))
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        with self.assertRaises(play.Refusal):
            self.run_listing(fake, "apply")
        self.assertEqual(fake.requests, [])

    def test_the_icon_must_be_a_png(self):
        self.picture("de-DE", "icon.jpg", png(512, 512, color_type=6))
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        with self.assertRaises(play.Refusal) as caught:
            self.run_listing(fake, "apply")
        self.assertIn("icon.png", str(caught.exception))
        self.assertEqual(fake.requests, [])

    def test_a_picture_that_breaks_the_rules_stops_before_any_request(self):
        cases = {
            "alpha": ("phoneScreenshots/2.png", png(*self.PHONE, color_type=6)),
            "size": ("featureGraphic.png", png(1024, 512)),
            "name": ("phoneScreenshots/first.png", png(*self.PHONE)),
            "two at one position": ("phoneScreenshots/1.jpg", png(*self.PHONE)),
        }
        for name, (file, data) in cases.items():
            with self.subTest(name=name):
                self.tearDown()
                self.setUp()
                self.picture("en-US", file, data)
                fake = FakePlay(listings=self.play_listings(), images=self.play_images())
                with self.assertRaises(play.Refusal):
                    self.run_listing(fake, "apply")
                self.assertEqual(fake.requests, [])

    def test_a_bad_shared_icon_stops_before_any_request(self):
        self.icon.write_bytes(png(512, 512, color_type=2))  # no alpha
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        with self.assertRaises(play.Refusal):
            self.run_listing(fake, "diff")
        self.assertEqual(fake.requests, [])

    def test_an_upload_error_commits_nothing_and_deletes_the_edit(self):
        for fail in ({"fail": {("POST", "tenInchScreenshots"): (500, "Backend error")}}, {"network": {("POST", "tenInchScreenshots")}}):
            with self.subTest(fail=fail):
                fake = FakePlay(listings=self.play_listings(), images=self.play_images(), **fail)
                with self.assertRaises((play.ApiError, play.NetworkError)):
                    self.run_listing(fake, "apply")
                self.assertEqual(fake.committed, [])
                self.assertFalse(any(p.endswith(":commit") for _, p, _, _ in fake.requests))
                self.assertEqual(fake.open_edits, set())  # deleted, so nothing of it reaches Google Play
                self.assertEqual(fake.images, self.play_images())
                self.assertEqual(sum(1 for m, p, _, _ in fake.requests if (m, p) == ("POST", "edits/1/listings/en-US/tenInchScreenshots")), 1)  # not retried

    def test_the_edit_is_read_back_before_the_commit(self):
        cases = {
            "accepted but not kept": lambda fake: setattr(fake, "drop_uploads", True),
            "listed in another order": lambda fake: setattr(fake, "reorder_uploads", True),
            "kept with another SHA-256": lambda fake: setattr(fake, "stored_sha256", lambda body: "ff" * 32),
        }
        for name, spoil in cases.items():
            with self.subTest(name=name):
                fake = FakePlay(listings=self.play_listings(), images=self.play_images())
                before = {key: list(value) for key, value in fake.images.items()}
                spoil(fake)
                with self.assertRaises(play.Refusal) as caught:
                    self.run_listing(fake, "apply", what="images")
                self.assertIn("does not hold what was uploaded", str(caught.exception))
                self.assertEqual(fake.committed, [])
                self.assertEqual(fake.open_edits, set())
                self.assertEqual(fake.images, before)  # nothing reached Google Play

    def test_unreadable_hashes_are_checked_by_count(self):
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        fake.stored_sha256 = lambda body: "not readable"
        result, _ = self.run_listing(fake, "apply", what="images")
        self.assertEqual(result, 0)
        self.assertEqual(len(fake.committed), 1)

    def test_the_shared_icon_goes_to_the_default_language_and_to_languages_with_their_own(self):
        icon = sha(self.icon.read_bytes())
        play_images = self.play_images()
        play_images[("en-US", "icon")] = ["aa" * 32]  # an older icon
        play_images[("de-DE", "icon")] = ["bb" * 32]  # de-DE has a translated icon
        fake = FakePlay(listings=self.play_listings(), images=play_images)
        self.run_listing(fake, "apply", what="images")
        self.assertIn("| en-US | icon | changed |", self.report.text())
        self.assertIn("| de-DE | icon | changed |", self.report.text())
        self.assertEqual(fake.images[("en-US", "icon")], [icon])
        self.assertEqual(fake.images[("de-DE", "icon")], [icon])
        # Without an icon of its own in Google Play, de-DE keeps showing the default language's.
        fake = FakePlay(listings=self.play_listings(), images={("en-US", "icon"): ["aa" * 32]}, default_language="en-US")
        self.run_listing(fake, "apply", what="images")
        self.assertNotIn(("de-DE", "icon"), fake.images)
        self.assertIn("| de-DE | icon | uses the default language's icon |", self.report.text())
        # The default language gets it also when Google Play has none yet.
        fake = FakePlay(listings=self.play_listings(), images={}, default_language="de-DE")
        self.run_listing(fake, "apply", what="images")
        self.assertEqual(fake.images[("de-DE", "icon")], [icon])
        self.assertNotIn(("en-US", "icon"), fake.images)

    def test_a_language_s_own_icon_is_uploaded(self):
        own = png(512, 512, color_type=6, tag=b"own")
        self.picture("de-DE", "icon.png", own)
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        self.run_listing(fake, "apply", what="images")
        self.assertIn("| de-DE | icon | new |", self.report.text())
        self.assertEqual(fake.images[("de-DE", "icon")], [sha(own)])

    def test_a_folder_without_a_listing(self):
        write(self.root / "it-IT" / "title.txt", "NapReceiver\n")
        self.picture("it-IT", "featureGraphic.png", png(1024, 500, tag=b"it"))
        # Pictures only: reported, never read or written; apply refuses before writing anything.
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        self.run_listing(fake, "diff", what="images")
        self.assertIn("| it-IT | all | no listing in Google Play |", self.report.text())
        self.assertFalse(any("it-IT" in p for _, p, _, _ in fake.requests))
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        before = {key: list(value) for key, value in fake.images.items()}
        with self.assertRaises(play.Refusal) as caught:
            self.run_listing(fake, "apply", what="images")
        self.assertIn("no listing", str(caught.exception))
        self.assertEqual(fake.writes(), [])
        self.assertEqual(fake.images, before)
        # With the texts, the run creates the listing first and then uploads its pictures.
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        self.run_listing(fake, "apply")
        writes = [(m, p.split("/", 2)[-1]) for m, p, _ in fake.writes()]
        self.assertEqual(writes[0], ("PUT", "listings/it-IT"))
        self.assertIn(("POST", "listings/it-IT/featureGraphic"), writes)
        self.assertEqual(fake.images[("it-IT", "featureGraphic")], [self.h("it-IT", "featureGraphic.png")])

    def test_a_file_that_cannot_be_read_during_the_upload(self):
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        before = {key: list(value) for key, value in fake.images.items()}
        doomed = self.root / "en-US" / "images" / "tenInchScreenshots" / "4.png"
        fake.on_upload = lambda language, kind: doomed.unlink() if doomed.exists() else None
        with self.assertRaises(play.Refusal) as caught:
            self.run_listing(fake, "apply", what="images")
        self.assertIn("Could not read", str(caught.exception))
        self.assertEqual(fake.committed, [])
        self.assertEqual(fake.open_edits, set())
        self.assertEqual(fake.images, before)

    def test_what_texts_reads_no_pictures_and_what_images_writes_no_texts(self):
        listings = self.play_listings()
        listings["de-DE"] = {"title": "Typed in the console"}
        fake = FakePlay(listings=listings, images=self.play_images())
        self.run_listing(fake, "apply", what="texts")
        self.assertFalse(any(len(p.split("/")) == 5 for _, p, _, _ in fake.requests))
        self.assertEqual(len(fake.committed), 1)
        fake = FakePlay(listings=listings, images=self.play_images())
        self.run_listing(fake, "apply", what="images")
        self.assertFalse(any(m in ("PATCH", "PUT") for m, _, _ in fake.writes()))
        self.assertNotIn("### Texts", self.report.text())

    def test_no_pictures_in_the_repository_touches_nothing(self):
        for language in ("en-US", "de-DE"):
            shutil.rmtree(self.root / language / "images")
        fake = FakePlay(listings=self.play_listings(), images=self.play_images())
        self.icon.unlink()
        self.run_listing(fake, "apply", what="images")
        self.assertEqual(fake.writes(), [])
        self.assertIn("| en-US | phoneScreenshots | only in Google Play | 0 | 3 |", self.report.text())

    def test_the_read_only_client_refuses_picture_writes(self):
        fake = FakePlay(listings=self.play_listings())
        reader = client(fake)
        edit_id = reader.call("POST", "edits", body={})["id"]
        for method, path, upload in (
            ("DELETE", f"edits/{edit_id}/listings/en-US/phoneScreenshots", False),
            ("DELETE", f"edits/{edit_id}/listings/en-US/phoneScreenshots/7", False),
            ("POST", f"edits/{edit_id}/listings/en-US/phoneScreenshots", True),
        ):
            with self.subTest(method=method, path=path), self.assertRaises(play.Refusal):
                reader.call(method, path, upload=upload, data=b"x")
        self.assertEqual(fake.writes(), [])

    def test_unknown_what_is_refused(self):
        with self.assertRaises(play.Refusal):
            play.check_listing_request("diff", "", "pictures")
        fake = FakePlay(listings=self.play_listings())
        with self.assertRaises(play.Refusal):
            self.run_listing(fake, "diff", what="everything")
        self.assertEqual(fake.requests, [])


class RepositoryPicturesTest(unittest.TestCase):
    """The pictures of this repository pass the checks that play-listing runs before an upload."""

    REPO = Path(__file__).resolve().parents[2]

    def test_the_repository_pictures_are_ready_to_upload(self):
        root = self.REPO / "fastlane" / "metadata" / "android"
        icon = self.REPO / play.SHARED_ICON
        local = play.read_repo_images(root, play.repo_languages(root))
        self.assertEqual(play.validate_images(root, local, icon), [])
        # Every language but the default one shows the default language's icon. A language may come
        # with texts only (as Spanish did, issue #228): it then has no pictures of its own.
        others = sorted(language for language in local if language != "en-US")
        self.assertIn("de-DE", others)
        self.assertEqual(play.shared_icon(local, icon, "en-US", {}), others)
        self.assertEqual(local["en-US"]["icon"], [icon])
        for language in ("de-DE", "en-US"):
            self.assertEqual(len(local[language]["featureGraphic"]), 1)
            self.assertEqual([p.name for p in local[language]["phoneScreenshots"]], [f"{n}.png" for n in range(1, 8)])
            self.assertEqual([p.name for p in local[language]["tenInchScreenshots"]], [f"{n}.png" for n in range(1, 8)])


class LogSafetyTest(unittest.TestCase):
    """Text from Google Play and the repository must never reach the log as a workflow command."""

    def test_untrusted_text_goes_only_to_the_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "android"
            write(root / "en-US" / "full_description.txt", "Hello\n::error::from the repository\n##[error]legacy\n")
            write(root / "en-US" / "changelogs" / "401.txt", "::warning::from a changelog\n")
            summary = Path(tmp) / "summary.md"
            fake = FakePlay(listings={"en-US": {"fullDescription": "::add-mask::x\n::stop-commands::y"}}, tracks=[{"track": "internal", "releases": [{"name": "::error::name", "status": "draft", "versionCodes": ["1"]}]}])
            with mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(summary), "PLAY_ACCESS_TOKEN": "test-token"}, clear=True), mock.patch.object(play.urllib.request, "urlopen", fake):
                _, out_listing = quietly(play.main, ["play.py", "listing", "--mode", "diff", "--metadata", str(root), "--allow-send-for-review", "false"])
                _, out_check = quietly(play.main, ["play.py", "check"])
                notes = Path(tmp) / "notes.json"
                _, out_notes = quietly(play.main, ["play.py", "notes", "--version", "0.4.1", "--metadata", str(root), "--out", str(notes)])
                _, out_upload = quietly(play.main, ["play.py", "upload", "--sha256", "ab" * 32, "--version", "0.4.1", "--track", "internal", "--status", "draft", "--notes", str(notes), "--dry-run", "true", "--allow-send-for-review", "false"])
            for out in (out_listing, out_check, out_notes, out_upload):
                for line in out.splitlines():
                    self.assertFalse(line.lstrip().startswith(("::error::from", "::warning::from", "##[", "::add-mask", "::stop-commands", "::error::name")), line)
            written = summary.read_text(encoding="utf-8")
            self.assertIn("::error::from the repository", written)
            self.assertIn("::warning::from a changelog", written)

    def test_annotations_stay_on_one_line(self):
        _, out = quietly(play.annotate, "error", "first\n::error::second\r%")
        self.assertEqual(out, "::error::first%0A::error::second%0D%25\n")

    def test_fence_is_longer_than_any_backticks_inside(self):
        self.assertEqual(play.fence("a ```` b"), "`````")
        self.assertEqual(play.fence("plain"), "```")


class WorkflowSeparationTest(unittest.TestCase):
    """The signing key (environment release) and the Google Play credential (environment play)
    never meet in one job. Read from the workflow files as text, job by job."""

    WORKFLOWS = Path(__file__).resolve().parents[1] / "workflows"

    def jobs(self, name):
        text = (self.WORKFLOWS / name).read_text(encoding="utf-8")
        body = text.split("\njobs:\n", 1)[1]
        pieces = re.split(r"^  ([a-z][a-z0-9_-]*):\n", body, flags=re.M)
        jobs = dict(zip(pieces[1::2], pieces[2::2]))
        self.assertTrue(jobs)
        return jobs

    PLAY_SETTINGS = ("PLAY_WIF_PROVIDER", "PLAY_SERVICE_ACCOUNT", "id-token", ".github/play/auth")
    SIGNING = ("RELEASE_", "KEYSTORE", "gradlew", "NAPRECEIVER_KEY")

    def test_the_bundle_jobs_keep_key_and_credential_apart(self):
        jobs = self.jobs("play-bundle.yml")
        self.assertEqual(set(jobs), {"settings", "build", "upload", "cleanup"})
        self.assertIn("environment: release", jobs["build"])
        for word in self.PLAY_SETTINGS:
            self.assertNotIn(word, jobs["build"], word)
        for job in ("settings", "upload"):
            self.assertIn("environment: play", jobs[job])
            for word in self.SIGNING:
                self.assertNotIn(word, jobs[job], (job, word))
        self.assertNotIn("environment:", jobs["cleanup"])

    def test_a_dry_run_hands_on_no_bundle(self):
        jobs = self.jobs("play-bundle.yml")
        self.assertIn("if: steps.pre.outputs.handover == 'true'", jobs["build"])
        self.assertIn("artifact-ids: ${{ needs.build.outputs.artifact_id }}", jobs["upload"])
        self.assertIn('=~ ^[0-9]+$', jobs["cleanup"])

    def test_a_bundle_without_its_mapping_file_stops_every_run(self):
        # Issue #417: verify-bundle.sh refuses it (check_mapping.py), in a dry run too: the step has
        # no condition, and it comes before the bundle is handed on.
        build = self.jobs("play-bundle.yml")["build"]
        step = build.split("      - name: Check the bundle\n", 1)[1].split("\n      - ", 1)[0]
        self.assertNotRegex(step, r"(?m)^        (if|continue-on-error):")
        self.assertIn("bash .github/play/verify-bundle.sh", step)
        script = Path(__file__).with_name("verify-bundle.sh").read_text(encoding="utf-8")
        self.assertRegex(script, r'(?m)^python3 -I "\$\(dirname "\$0"\)/\.\./release/check_mapping\.py" "\$aab" \|\| fail ')
        keep = build.index("name: Keep the mapping file")
        self.assertLess(build.index("name: Check the bundle"), keep)
        self.assertLess(keep, build.index("name: Hand on the bundle"))

    def test_check_and_listing_run_in_play(self):
        for name in ("play-check.yml", "play-listing.yml"):
            for job, body in self.jobs(name).items():
                self.assertIn("environment: play", body, (name, job))
                for word in self.SIGNING:
                    self.assertNotIn(word, body, (name, job, word))

    # The only jobs that may ask GitHub for an OIDC token: the three that talk to Google Play, and
    # the deployment of the project site to GitHub Pages, which needs it.
    OIDC_JOBS = {
        ("play-bundle.yml", "upload"),
        ("play-check.yml", "check"),
        ("play-listing.yml", "listing"),
        ("site.yml", "deploy"),
    }
    PLAY_WORKFLOWS = {"play-bundle.yml", "play-check.yml", "play-listing.yml"}

    def all_workflows(self):
        return sorted(path.name for path in self.WORKFLOWS.glob("*.yml"))

    def test_only_the_authenticating_jobs_get_an_oidc_token(self):
        found = set()
        for name in self.all_workflows():
            text = (self.WORKFLOWS / name).read_text(encoding="utf-8")
            # Not for the whole workflow: only per job (comments do not count).
            top = "\n".join(line for line in text.split("\njobs:\n", 1)[0].splitlines() if not line.lstrip().startswith("#"))
            self.assertNotIn("id-token", top, name)
            for job, body in self.jobs(name).items():
                if re.search(r"^\s+id-token:", body, flags=re.M):
                    found.add((name, job))
        self.assertEqual(found, self.OIDC_JOBS)

    def test_no_other_workflow_touches_play_or_passes_all_secrets(self):
        for name in self.all_workflows():
            text = (self.WORKFLOWS / name).read_text(encoding="utf-8")
            for word in ("secrets: inherit", "toJSON(secrets", "toJson(secrets", "tojson(secrets"):
                self.assertNotIn(word, text, (name, word))
            if name in self.PLAY_WORKFLOWS:
                continue
            for word in ("environment: play", "PLAY_WIF_PROVIDER", "PLAY_SERVICE_ACCOUNT", ".github/play/auth"):
                self.assertNotIn(word, text, (name, word))

    def test_the_order_of_the_bundle_jobs(self):
        jobs = self.jobs("play-bundle.yml")
        self.assertIn("needs: settings\n", jobs["build"])
        self.assertIn(
            "if: ${{ !cancelled() && (needs.settings.result == 'success' || (inputs.keep_bundle && needs.settings.result == 'skipped')) }}",
            jobs["build"],
        )
        self.assertIn("needs: [settings, build]\n", jobs["upload"])
        self.assertIn("if: ${{ !inputs.keep_bundle }}\n", jobs["upload"])
        self.assertIn("needs: [build, upload]\n", jobs["cleanup"])
        self.assertIn("if: ${{ always() && !inputs.keep_bundle && needs.build.result != 'skipped' }}\n", jobs["cleanup"])
        self.assertIn("if: ${{ !inputs.keep_bundle }}\n", jobs["settings"])

    def test_replace_review_is_an_input_that_is_off_by_default(self):
        for name, job in (("play-bundle.yml", "upload"), ("play-listing.yml", "listing")):
            text = (self.WORKFLOWS / name).read_text(encoding="utf-8")
            inputs = text.split("\njobs:\n", 1)[0]
            block = inputs.split("      replace_review:\n", 1)[1].split("\n\n", 1)[0]
            self.assertIn("type: boolean", block, name)
            self.assertIn("default: false", block, name)
            body = self.jobs(name)[job]
            self.assertIn("REPLACE_REVIEW: ${{ inputs.replace_review }}", body, name)
            self.assertIn('--replace-review "$REPLACE_REVIEW"', body, name)

    def input_block(self, name, key):
        inputs = (self.WORKFLOWS / name).read_text(encoding="utf-8").split("\njobs:\n", 1)[0]
        rest = inputs.split(f"\n      {key}:\n", 1)[1].split("\n\n", 1)[0]
        return re.split(r"\n      [a-z_]+:\n", rest, maxsplit=1)[0]  # up to the next input

    def test_allow_send_for_review_is_an_input_that_is_on_by_default(self):
        # Decided on 22 Dec 2026: Google sends every change of this app for review and refuses to
        # hold it back, so the switch is on unless a run turns it off.
        for name, job in (("play-bundle.yml", "upload"), ("play-listing.yml", "listing")):
            block = self.input_block(name, "allow_send_for_review")
            self.assertIn("type: boolean", block, name)
            self.assertIn("default: true", block, name)
            body = self.jobs(name)[job]
            self.assertIn("ALLOW_SEND_FOR_REVIEW: ${{ inputs.allow_send_for_review }}", body, name)
            self.assertIn('--allow-send-for-review "$ALLOW_SEND_FOR_REVIEW"', body, name)

    def test_notes_from_github_is_an_input_that_is_off_by_default(self):
        block = self.input_block("play-bundle.yml", "notes_from_github")
        self.assertIn("type: boolean", block)
        self.assertIn("default: false", block)
        jobs = self.jobs("play-bundle.yml")
        # Checked before the build (build job) and again before the token is fetched (upload job).
        build = jobs["build"]
        self.assertIn("INPUT_NOTES_FROM_GITHUB: ${{ inputs.notes_from_github }}", build)
        self.assertLess(build.index("preflight-bundle"), build.index("gradlew"))
        upload = jobs["upload"]
        self.assertIn("NOTES_FROM_GITHUB: ${{ inputs.notes_from_github }}", upload)
        self.assertIn('--dry-run "$DRY_RUN" --notes-from-github "$NOTES_FROM_GITHUB"', upload)
        self.assertLess(upload.index("play.py notes"), upload.index("./.github/play/auth"))

    def test_the_build_outputs_are_checked_before_the_download(self):
        upload = self.jobs("play-bundle.yml")["upload"]
        check = upload.index("Check the outputs of the build job")
        self.assertLess(check, upload.index("actions/download-artifact"))
        self.assertIn('[[ "$ARTIFACT_ID" =~ ^[0-9]+$ ]]', upload[check:])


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

    def test_network_error_is_reported(self):
        fake = FakePlay(network={("POST", "edits")})
        with mock.patch.dict(os.environ, {"PLAY_ACCESS_TOKEN": "test-token"}, clear=True), mock.patch.object(play.urllib.request, "urlopen", fake):
            result, out = quietly(play.main, ["play.py", "check"])
        self.assertEqual(result, 1)
        self.assertIn("No answer from Google Play", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
