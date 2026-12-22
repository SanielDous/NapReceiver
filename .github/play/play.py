#!/usr/bin/env python3
"""The Google Play side of the Play workflows (spec 12.7, R6 to R8; set-up in docs/releasing.md).

Run: python3 -I .github/play/play.py <command> [options]

  preflight-bundle  checks the inputs and the signing settings of play-bundle.yml (environment
                    release) before anything is built, and resolves the chosen ref to a commit
                    and a version; it knows nothing of the Google Play credential
  preflight-api     checks the Google Play settings (environment play) for play-check.yml,
                    play-listing.yml and play-bundle.yml
  notes             picks the release notes ("What's new") for a version code; a real upload
                    needs them in every store language (else only with notes_from_github)
  check             read-only: prints the tracks, releases, bundles and listings of the app
  upload            uploads a bundle into an edit and assigns it to a track (or, in a dry run,
                    only shows what it would do)
  listing           compares the store listing in fastlane/metadata/android (texts and pictures)
                    with the one in Google Play, and in mode "apply" writes the differences in one
                    edit

Only the standard library is used. The access token comes from the environment variable
PLAY_ACCESS_TOKEN (google-github-actions/auth, see .github/play/auth) and is never printed.
Everything that talks to Google goes through Client, so that the tests can replace the network
with fake answers (.github/play/test_play.py). Client is read-only unless the run is a real
upload or a confirmed apply: then, and only then, it lets requests through that change anything.

The Google Play Developer API works in edits: an edit is a draft copy of the app; changes in it
reach Google Play only when the edit is committed. A command that only reads deletes its edit.

Text from Google Play, from the repository and from release notes is not trusted: it goes only
into the run summary ($GITHUB_STEP_SUMMARY), never into the log, where a line starting with "::"
would be read as a workflow command.
"""

import argparse
import base64
import binascii
import contextlib
import difflib
import hashlib
import importlib.util
import io
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

PACKAGE = "io.github.sanieldous.napreceiver"
API = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications"
UPLOAD_API = "https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications"

# The tracks the bundle workflow offers. "alpha" is the closed testing track Google creates for
# every app; "internal" is internal testing.
TRACKS = ("internal", "alpha", "production")
STATUSES = ("draft", "completed")
NOTES_LIMIT = 500
# The store listing in the repository, relative to the checkout of main.
METADATA = "fastlane/metadata/android"
# Field of the API, file in fastlane/metadata/android/<language>/, limit in characters.
LISTING_FIELDS = (
    ("title", "title.txt", 30),
    ("shortDescription", "short_description.txt", 80),
    ("fullDescription", "full_description.txt", 4000),
)
# The image types of the store listing that play-listing compares and uploads (AppImageType of the
# API), in the folders of fastlane supply under fastlane/metadata/android/<language>/images/.
SINGLE_IMAGE_TYPES = ("icon", "featureGraphic")
SCREENSHOT_TYPES = ("phoneScreenshots", "sevenInchScreenshots", "tenInchScreenshots")
IMAGE_TYPES = SINGLE_IMAGE_TYPES + SCREENSHOT_TYPES
# The store icon is the same in every language: site/icon-512.png, which the store check keeps
# the render of docs/design/app-icon.svg. images/icon.png of a language would take precedence.
SHARED_ICON = "site/icon-512.png"
# edits.images.upload takes at most 15 MiB (maxSize of the API's discovery document).
MAX_UPLOAD_BYTES = 15 * 1024 * 1024
WHAT = ("texts and images", "texts", "images")
LISTING_CONFIRMATION = "apply listing"
BOM = b"\xef\xbb\xbf"

# The two answers of Google to the commit parameter changesNotSentForReview. The wording is the
# one fastlane supply relies on (supply/lib/supply/client.rb, commit_current_edit!).
MUST_NOT_BE_SET = "changesNotSentForReview must not be set"
PLEASE_SET = "Please set the query parameter changesNotSentForReview to true"
DRAFT_APP = "Only releases with status draft may be created on draft app"

# changesInReviewBehavior of edits.commit (Google's reference, read on 20 Dec 2026). Unset, Google
# uses CANCEL_IN_REVIEW_AND_SUBMIT: it cancels the changes that are in review and sends everything
# again. ERROR_IF_IN_REVIEW makes the commit fail instead, without invalidating the edit, while
# changes are in review. Every commit of these workflows names one of the two; none leaves it unset.
IN_REVIEW_BEHAVIOR = "changesInReviewBehavior"
ERROR_IF_IN_REVIEW = "ERROR_IF_IN_REVIEW"
CANCEL_IN_REVIEW = "CANCEL_IN_REVIEW_AND_SUBMIT"
# The refusal of ERROR_IF_IN_REVIEW, as the reference describes it: HTTP 400, status
# FAILED_PRECONDITION, ErrorInfo reason CHANGES_ALREADY_IN_REVIEW, message "You already have
# changes in review. Cancel this review or wait for it to complete before you try again."
# UNVERIFIED against the live API until the first real refusal is seen, so the reason is matched
# first and the status with the message second.
IN_REVIEW_REASON = "CHANGES_ALREADY_IN_REVIEW"
IN_REVIEW_STATUS = "FAILED_PRECONDITION"
IN_REVIEW_TEXT = "changes in review"

TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
VERSION = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
COMMIT = re.compile(r"[0-9a-f]{7,40}")
WIF_PROVIDER = re.compile(r"projects/[0-9]+/locations/global/workloadIdentityPools/[^/\s]+/providers/[^/\s]+")
SERVICE_ACCOUNT = re.compile(r"[a-z][a-z0-9-]*@[a-z][a-z0-9-]*\.iam\.gserviceaccount\.com")

SIGNING_SETS = {
    # A separate upload key (R6, option B, the documented alternative). Takes precedence when all
    # four are set.
    "upload": (
        "PLAY_UPLOAD_KEYSTORE_BASE64",
        "PLAY_UPLOAD_KEYSTORE_PASSWORD",
        "PLAY_UPLOAD_KEY_ALIAS",
        "PLAY_UPLOAD_KEY_PASSWORD",
    ),
    # The release key of docs/releasing.md, which is the upload key (R6, option A, decided).
    "release": (
        "RELEASE_KEYSTORE_BASE64",
        "RELEASE_KEYSTORE_PASSWORD",
        "RELEASE_KEY_ALIAS",
        "RELEASE_KEY_PASSWORD",
    ),
}


class Refusal(Exception):
    """A request the workflow must not carry out. The message says why and what to do."""


# ---------------------------------------------------------------------------------------------
# Log output
# ---------------------------------------------------------------------------------------------


def escape_data(text):
    """Escapes the message of a workflow command, as GitHub's toolkit does, so that it stays on
    one line and cannot start a second command."""
    return str(text).replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def annotate(kind, message, title=None):
    head = f"::{kind} title={escape_data(title).replace(':', '%3A').replace(',', '%2C')}::" if title else f"::{kind}::"
    print(head + escape_data(message))


# ---------------------------------------------------------------------------------------------
# Store texts: the rules of .github/store/check_texts.py
# ---------------------------------------------------------------------------------------------


def store_text(path):
    """The text as it is uploaded: the file's content, UTF-8 without a byte order mark, with line
    breaks at its end removed and nothing else stripped."""
    data = Path(path).read_bytes()
    if data.startswith(BOM):
        raise Refusal(f"{path} starts with a byte order mark; save it as UTF-8 without one.")
    try:
        return data.decode("utf-8").rstrip("\r\n")
    except UnicodeDecodeError:
        raise Refusal(f"{path} is not UTF-8.") from None


def length(text):
    """Characters as the store check counts them: UTF-16 code units (an emoji counts two)."""
    return len(text.encode("utf-16-le")) // 2


def blank(text):
    return not (text or "").strip()


# ---------------------------------------------------------------------------------------------
# Versions, refs and the guards of the inputs
# ---------------------------------------------------------------------------------------------


def version_code(version):
    """Spec R3: 1.4.2 -> 10402, as in app/build.gradle.kts."""
    match = VERSION.fullmatch(version or "")
    if not match:
        raise Refusal(f"'{version}' is not a version like 1.4.2.")
    major, minor, patch = (int(part) for part in match.groups())
    if minor >= 100 or patch >= 100:
        raise Refusal(f"Version {version} does not fit the versionCode scheme major * 10000 + minor * 100 + patch.")
    return major * 10000 + minor * 100 + patch


def production_confirmation(version):
    """What has to be typed into confirm_production to release a version to production."""
    return f"production {version}"


def git(*args):
    result = subprocess.run(["git", *args], capture_output=True, text=True)
    return result.returncode, result.stdout.strip()


def resolve_ref(ref, run=git):
    """Returns (kind, commit, version, tag) for a release tag ("tag") or a commit of main
    ("commit").

    Only code that is on main is ever built with a signing key: a tag must point to a commit in
    the history of HEAD, which is main in the Play workflows; so must a commit. The version of a
    commit is worked out later by the release logic (next-version.sh), so it is None here.
    """
    ref = (ref or "").strip()
    if not ref:
        raise Refusal("Input ref is empty. Give a release tag such as v0.4.1.")
    if TAG.fullmatch(ref):
        code, commit = run("rev-parse", "--verify", "--quiet", f"refs/tags/{ref}^{{commit}}")
        if code != 0 or not commit:
            raise Refusal(f"The tag {ref} does not exist. Release tags come from the release workflow (docs/releasing.md).")
        kind, version, tag = "tag", ref[1:], ref
    elif COMMIT.fullmatch(ref):
        code, commit = run("rev-parse", "--verify", "--quiet", f"{ref}^{{commit}}")
        if code != 0 or not commit:
            raise Refusal(f"The commit {ref} does not exist.")
        kind, version, tag = "commit", None, ""
    else:
        raise Refusal("The input ref is neither a release tag like v0.4.1 nor a commit SHA.")
    code, _ = run("merge-base", "--is-ancestor", commit, "HEAD")
    if code != 0:
        raise Refusal(f"{ref} is not in the history of main. Only reviewed code on main is signed and uploaded.")
    return kind, commit, version, tag


def check_bundle_request(kind, track, status, dry_run, keep_bundle):
    """The guards of play-bundle.yml that do not depend on the version. Raises Refusal."""
    if track not in TRACKS:
        raise Refusal(f"Unknown track. Choose one of: {', '.join(TRACKS)}.")
    if status not in STATUSES:
        raise Refusal(f"Unknown release status. Choose one of: {', '.join(STATUSES)}.")
    if kind != "tag" and keep_bundle:
        raise Refusal(
            "A bundle that leaves the runner must be built from a release tag. A bundle of another "
            "commit would take the version code of a coming release (a version code can be used only once)."
        )
    if kind != "tag" and not dry_run:
        raise Refusal("Only a release tag can be uploaded. A commit of main is allowed only with dry_run.")


def check_production(track, version, confirm, dry_run, keep_bundle):
    """A real upload to production needs the typed confirmation "production <version>"."""
    if track != "production" or dry_run or keep_bundle:
        return
    wanted = production_confirmation(version)
    if (confirm or "").strip() != wanted:
        raise Refusal(f"An upload to production needs the input confirm_production set to exactly '{wanted}'.")


def check_listing_request(mode, confirm, what="texts and images"):
    if mode not in ("diff", "apply"):
        raise Refusal("Unknown mode. Choose diff or apply.")
    if what not in WHAT:
        raise Refusal(f"Unknown input what. Choose one of: {', '.join(WHAT)}.")
    if mode == "apply" and (confirm or "").strip() != LISTING_CONFIRMATION:
        raise Refusal(f"Mode apply needs the input confirm set to exactly '{LISTING_CONFIRMATION}'.")


def choose_signing(present):
    """Which key signs the bundle: "upload" when all four PLAY_UPLOAD_* secrets are set, else
    "release" when all four RELEASE_* secrets are set. A half-set upload key is an error, not a
    reason to fall back silently. `present` maps secret names to whether they are set."""
    upload = SIGNING_SETS["upload"]
    have_upload = [name for name in upload if present.get(name)]
    if len(have_upload) == len(upload):
        return "upload"
    if have_upload:
        missing = [name for name in upload if not present.get(name)]
        raise Refusal(
            f"The separate upload key is only partly set; missing: {', '.join(missing)}. Set all four, "
            "or delete all four to sign with the release key."
        )
    missing = [name for name in SIGNING_SETS["release"] if not present.get(name)]
    if missing:
        raise Refusal(
            f"No signing key: missing {', '.join(missing)} (or all four of {', '.join(upload)}) in the environment release."
        )
    return "release"


def normalize_fingerprint(text):
    """'AB:cd:...' or 'abcd...' -> 'ABCD...'; raises Refusal if it is not a SHA-256 fingerprint."""
    value = re.sub(r"[\s:]", "", text or "").upper()
    if not re.fullmatch(r"[0-9A-F]{64}", value):
        raise Refusal(
            "The repository variable PLAY_UPLOAD_CERT_SHA256 is missing or is not a SHA-256 fingerprint "
            "(64 hexadecimal digits, colons allowed). See docs/releasing.md, step P1."
        )
    return value


def choose_auth(provider, service_account, has_key):
    """"wif" (Workload Identity Federation, preferred) or "key" (service account JSON key)."""
    provider = (provider or "").strip()
    service_account = (service_account or "").strip()
    if provider or service_account:
        if not provider:
            raise Refusal("PLAY_SERVICE_ACCOUNT is set but PLAY_WIF_PROVIDER is not. Set both variables in the environment play.")
        if not service_account:
            raise Refusal("PLAY_WIF_PROVIDER is set but PLAY_SERVICE_ACCOUNT is not. Set both variables in the environment play.")
        if not WIF_PROVIDER.fullmatch(provider):
            raise Refusal(
                "PLAY_WIF_PROVIDER must be the full provider name, "
                "projects/<project number>/locations/global/workloadIdentityPools/<pool>/providers/<provider>."
            )
        if not SERVICE_ACCOUNT.fullmatch(service_account):
            raise Refusal("PLAY_SERVICE_ACCOUNT must be the e-mail address of a service account, ending in .iam.gserviceaccount.com.")
        return "wif"
    if has_key:
        return "key"
    raise Refusal(
        "No credential for Google Play. Set the variables PLAY_WIF_PROVIDER and PLAY_SERVICE_ACCOUNT "
        "(preferred), or the secret PLAY_SERVICE_ACCOUNT_JSON, in the environment play, which you create "
        "yourself and restrict to the branch main before the first run. See docs/releasing.md, step P7."
    )


def flag(name):
    return os.environ.get(name, "").strip().lower() == "true"


def write_outputs(values):
    path = os.environ.get("GITHUB_OUTPUT")
    lines = "".join(f"{key}={value}\n" for key, value in values.items())
    if path:
        with open(path, "a", encoding="utf-8") as out:
            out.write(lines)
    print(lines, end="")


def auth_from_env():
    auth = choose_auth(
        os.environ.get("PLAY_WIF_PROVIDER"), os.environ.get("PLAY_SERVICE_ACCOUNT"), flag("HAS_PLAY_SERVICE_ACCOUNT_JSON")
    )
    if auth == "wif" and flag("HAS_PLAY_SERVICE_ACCOUNT_JSON"):
        annotate("notice", "Workload Identity Federation is used; the secret PLAY_SERVICE_ACCOUNT_JSON is not needed and should be deleted.", "Unused key")
    return auth


def cmd_preflight_bundle(args, run=git, metadata=METADATA):
    kind, commit, version, tag = resolve_ref(os.environ.get("INPUT_REF"), run)
    track = os.environ.get("INPUT_TRACK", "")
    status = os.environ.get("INPUT_STATUS", "")
    dry_run = flag("INPUT_DRY_RUN")
    keep_bundle = flag("INPUT_KEEP_BUNDLE")
    check_bundle_request(kind, track, status, dry_run, keep_bundle)
    if version:
        code = version_code(version)
        check_production(track, version, os.environ.get("INPUT_CONFIRM"), dry_run, keep_bundle)
        # A real upload without "What's new" in every store language stops here, before the build.
        # The dry run and keep_bundle leave the warning to the notes step of the upload job.
        if not dry_run and not keep_bundle:
            check_notes(metadata, version, code, dry_run=False, notes_from_github=flag("INPUT_NOTES_FROM_GITHUB"))
    signing = choose_signing({name: flag(f"HAS_{name}") for names in SIGNING_SETS.values() for name in names})
    normalize_fingerprint(os.environ.get("PLAY_UPLOAD_CERT_SHA256"))
    # The signed bundle leaves the build runner (as a run artifact) only for a real upload or with
    # keep_bundle; a dry run hands on only its SHA-256.
    handover = "true" if keep_bundle or not dry_run else "false"
    write_outputs({"kind": kind, "commit": commit, "version": version or "", "tag": tag, "signing": signing, "handover": handover})
    return 0


def cmd_preflight_api(args):
    if args.listing:
        check_listing_request(os.environ.get("INPUT_MODE", ""), os.environ.get("INPUT_CONFIRM"), os.environ.get("INPUT_WHAT", WHAT[0]))
    write_outputs({"auth": auth_from_env()})
    return 0


# ---------------------------------------------------------------------------------------------
# Release notes ("What's new")
# ---------------------------------------------------------------------------------------------


def markdown_to_text(markdown):
    """The GitHub release notes of semantic-release as plain text for Google Play.

    Drops the version heading and the links to commits and pull requests, keeps the section
    names and the entries as "- ..." lines.
    """
    lines = []
    for line in (markdown or "").replace("\r\n", "\n").split("\n"):
        stripped = line.strip()
        if stripped.startswith("## ") or stripped.startswith("# "):
            continue  # "## [0.2.0](compare link) (2026-12-20)"
        if stripped.startswith("### "):
            stripped = stripped[4:].strip() + ":"
        elif stripped[:2] in ("* ", "- "):
            stripped = "- " + stripped[2:].strip()
        stripped = re.sub(r"\s*\(\[[^\]]*\]\([^)]*\)\)", "", stripped)  # ([#149](url)) ([721e8fc](url))
        stripped = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", stripped)  # [text](url) -> text
        stripped = stripped.replace("**", "").replace("__", "")
        if stripped or (lines and lines[-1]):
            lines.append(stripped)
    return "\n".join(lines).strip("\n")


def cut(text, limit):
    """The longest start of `text` that is at most `limit` UTF-16 code units long."""
    out = []
    used = 0
    for char in text:
        used += length(char)
        if used > limit:
            break
        out.append(char)
    return "".join(out)


def shorten(text, limit=NOTES_LIMIT):
    """Cuts a text to at most `limit` characters (UTF-16 code units), ending with "…".

    It cuts at a line break when what remains still holds an entry ("- ..."); otherwise, so that
    it never leaves only a heading such as "Features:", it cuts inside the line.
    """
    if length(text) <= limit:
        return text
    start = cut(text, limit - 1)
    if "\n" in start:
        at_line = start[: start.rindex("\n")].rstrip()
        if any(line.startswith("- ") for line in at_line.split("\n")):
            return at_line + "…"
    return start.rstrip() + "…"


def select_notes(metadata_root, code, github_notes=None):
    """Returns (notes, source): notes maps a language to its text.

    1. fastlane/metadata/android/<language>/changelogs/<versionCode>.txt for every language that
       has one with text. A file over 500 characters is an error (the store check of pull
       requests, check_texts.py, says so already).
    2. Otherwise the GitHub release notes of the tag, as plain text, for en-US, shortened to 500.
    3. Otherwise no notes.
    """
    notes = {}
    root = Path(metadata_root) if metadata_root else None
    if root and root.is_dir():
        for language in sorted(p for p in root.iterdir() if p.is_dir()):
            path = language / "changelogs" / f"{code}.txt"
            if path.is_file():
                text = store_text(path)
                if length(text) > NOTES_LIMIT:
                    raise Refusal(f"{path} has {length(text)} characters; Google Play takes at most {NOTES_LIMIT}.")
                if not blank(text):
                    notes[language.name] = text
    if notes:
        return notes, "changelog files"
    text = markdown_to_text(github_notes or "")
    if not blank(text):
        return {"en-US": shorten(text)}, "GitHub release notes"
    return {}, "none"


def missing_notes(metadata_root, code):
    """The changelog files that a release of this version code still needs: changelogs/<code>.txt
    of every language folder of the store listing (repo_languages) that has none, or one with
    only white space. Sorted by language."""
    missing = []
    for language in repo_languages(metadata_root):
        path = Path(metadata_root) / language / "changelogs" / f"{code}.txt"
        if not path.is_file() or blank(store_text(path)):
            missing.append(path)
    return missing


def check_notes(metadata_root, version, code, dry_run, notes_from_github):
    """Every store language needs its "What's new" (version 0.10.0 went out with only the English
    GitHub notes, and ten languages had to be pasted by hand). Returns the missing files.

    A real upload is refused before anything is built or sent to Google Play; a dry run only
    warns. With notes_from_github the old fallback stays allowed on purpose: the files that exist
    are used, and only if there is none, the English GitHub release notes."""
    missing = missing_notes(metadata_root, code)
    if not missing:
        return missing
    languages = ", ".join(path.parent.parent.name for path in missing)
    files = " ".join(path.as_posix() for path in missing)
    if notes_from_github:
        annotate(
            "notice",
            f"notes_from_github is on: version {version} goes out without \"What's new\" of its own in {languages}. "
            "The changelog files that exist are used; if there is none, the English GitHub release notes.",
            "Notes from GitHub",
        )
        return missing
    if dry_run:
        annotate(
            "warning",
            f"\"What's new\" of version {version} (version code {code}) is missing or empty in {len(missing)} "
            f"language(s): {languages}. A real upload would stop. Add on main: {files}",
            "Release notes missing",
        )
        return missing
    raise Refusal(
        f"\"What's new\" of version {version} (version code {code}) is missing or empty in {len(missing)} store "
        f"language(s): {languages}. Nothing was sent to Google Play. Add these files on main (at most "
        f"{NOTES_LIMIT} characters each) and run again: {files}. See docs/releasing.md, \"Release notes\". "
        "To upload with the English GitHub release notes instead, run with notes_from_github on."
    )


def cmd_notes(args):
    code = version_code(args.version)
    check_notes(args.metadata, args.version, code, args.dry_run == "true", args.notes_from_github == "true")
    github_notes = Path(args.github_notes).read_text(encoding="utf-8") if args.github_notes and Path(args.github_notes).is_file() else ""
    notes, source = select_notes(args.metadata, code, github_notes)
    Path(args.out).write_text(json.dumps(notes, ensure_ascii=False, indent=2), encoding="utf-8")
    if notes:
        print(f"Release notes from {source} for {len(notes)} language(s); the texts are in the run summary of the upload step.")
    else:
        annotate("warning", f"Neither changelogs/{code}.txt nor GitHub release notes; the release has no \"What's new\".", "No release notes")
    return 0


# ---------------------------------------------------------------------------------------------
# The client of the Google Play Developer API
# ---------------------------------------------------------------------------------------------


class ApiError(Exception):
    def __init__(self, status, message, api_status="", reasons=()):
        super().__init__(f"HTTP {status}: {message}")
        self.status = status
        self.message = message
        self.api_status = api_status or ""  # "FAILED_PRECONDITION", "INVALID_ARGUMENT", ...
        self.reasons = tuple(reasons)  # the ErrorInfo reasons of the answer
        self.note = ""  # what the run adds to the hint, such as the parameters it sent

    def in_review(self):
        """Google refused the commit because changes of the app are in review
        (changesInReviewBehavior ERROR_IF_IN_REVIEW)."""
        if IN_REVIEW_REASON in self.reasons:
            return True
        return self.api_status == IN_REVIEW_STATUS and IN_REVIEW_TEXT in self.message.lower()

    def refuses_in_review_behavior(self):
        """A refusal of the parameter changesInReviewBehavior itself (for example together with
        changesNotSentForReview), not of the app's state."""
        message = self.message.lower()
        named = IN_REVIEW_BEHAVIOR.lower() in message or "changes_in_review_behavior" in message
        return self.status == 400 and not self.in_review() and named

    def hint(self):
        return " ".join(part for part in (self.known_hint(), self.note) if part)

    def known_hint(self):
        if DRAFT_APP in self.message:
            return "The app is not published yet, so Google Play accepts only draft releases. Run again with release_status draft."
        if PLEASE_SET in self.message:
            return "Google does not send this app's changes for review automatically; they have to be sent in the Play Console. Nothing was committed."
        if self.status == 401:
            return "The access token was not accepted. Check the credential (docs/releasing.md, Google Play)."
        if self.status == 403:
            return (
                "The service account may not do this. Check that the Google Play Android Developer API is enabled in the "
                "Cloud project and that the service account is invited in the Play Console (Users and permissions) with "
                "the permissions of docs/releasing.md. A new invitation can take a while (reports say up to a day) to work."
            )
        if self.status == 404:
            return (
                f"Google Play does not know the app {PACKAGE} for this account, or not the thing asked for. The app must "
                "exist in the Play Console with this package name; play-check worked before any bundle was uploaded "
                "(owner's first run, 17 Dec 2026), but uploads may need the first bundle uploaded there by hand."
            )
        return ""


class NetworkError(Exception):
    """No answer from Google: the request may or may not have arrived."""


def parse_error(raw, fallback):
    """(message, status, reasons) of an error answer of Google: the message, the status name and
    the reasons of its ErrorInfo details (and of the older "errors" list). Anything that is not
    the expected JSON gives the raw text as the message and no status or reasons."""
    try:
        error = json.loads(raw)["error"]
        message = str(error["message"])
    except (ValueError, KeyError, TypeError):
        return raw.decode("utf-8", "replace")[:500] or fallback, "", ()
    status = error.get("status") if isinstance(error.get("status"), str) else ""
    reasons = []
    for key in ("details", "errors"):
        items = error.get(key)
        for item in items if isinstance(items, list) else []:
            if isinstance(item, dict) and isinstance(item.get("reason"), str):
                reasons.append(item["reason"])
    return message, status, tuple(reasons)


def allowed_when_read_only(method, path):
    """The requests a read-only run may make: reading, opening an edit, deleting an edit."""
    if method == "GET":
        return True
    if method == "POST" and path == "edits":
        return True
    return method == "DELETE" and re.fullmatch(r"edits/[A-Za-z0-9_-]+", path) is not None


class Client:
    def __init__(self, token, package=PACKAGE, opener=None, read_only=True):
        self._token = token
        self._package = package
        self._open = opener or urllib.request.urlopen
        self.read_only = read_only

    def call(self, method, path, query=None, body=None, data=None, content_type=None, upload=False, timeout=120):
        if self.read_only and (upload or not allowed_when_read_only(method, path)):
            raise Refusal(f"Refused a writing request in a read-only run: {method} {path.split('/')[-1]}. Nothing was changed.")
        url = f"{UPLOAD_API if upload else API}/{self._package}/{path}"
        if query:
            url += "?" + urllib.parse.urlencode(query)
        headers = {"Authorization": f"Bearer {self._token}"}
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            content_type = "application/json"
        if content_type:
            headers["Content-Type"] = content_type
        request = urllib.request.Request(url, data=data, method=method, headers=headers)
        try:
            with self._open(request, timeout=timeout) as response:
                raw = response.read()
        except urllib.error.HTTPError as error:
            message, status, reasons = parse_error(error.read(), str(error.reason))
            raise ApiError(error.code, message, status, reasons) from None
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError) as error:
            raise NetworkError(f"{method} {path.split('/')[-1]}: {getattr(error, 'reason', error)}") from None
        return json.loads(raw) if raw else {}


class Edit:
    """An edit that is deleted on leaving unless it was committed (or may have been)."""

    def __init__(self, client):
        self.client = client
        self.id = None
        self.committed = False

    def __enter__(self):
        self.id = self.client.call("POST", "edits", body={})["id"]
        return self

    def __exit__(self, *exc):
        if self.id and not self.committed:
            try:
                self.client.call("DELETE", f"edits/{self.id}")
            except Exception as error:  # never hide the error that ended the block
                annotate("warning", f"Could not delete the edit (it expires by itself): {error}")
        return False

    def call(self, method, path="", **kwargs):
        return self.client.call(method, f"edits/{self.id}/{path}".rstrip("/"), **kwargs)

    def _commit(self, hold, behavior):
        query = {"changesNotSentForReview": "true"} if hold else {}
        query[IN_REVIEW_BEHAVIOR] = behavior  # never left unset: unset means cancel the review
        try:
            self.client.call("POST", f"edits/{self.id}:commit", query=query)
        except NetworkError as error:
            self.committed = True  # it may have gone through: neither delete nor retry
            raise Refusal(
                f"No answer to the commit ({error}). The commit may have gone through: check the Play Console "
                "(Publishing overview, the track) before running again. Nothing is retried."
            ) from None
        except ApiError as error:
            if error.in_review():
                raise InReview(replace_review=behavior == CANCEL_IN_REVIEW) from None  # nothing is retried
            raise
        self.committed = True

    def commit(self, allow_send_for_review, replace_review=False):
        """Commits with changesNotSentForReview, so that the changes wait in the Play Console.

        Google refuses that parameter for apps whose changes are always sent for review
        automatically ("... must not be set"). Then the same edit is committed once more without
        it, but only if the run allows sending for review; otherwise nothing is committed and the
        edit is deleted on leaving. Returns "held" or "sent for review".

        Every commit names changesInReviewBehavior: ERROR_IF_IN_REVIEW, so that a review that is
        running is never cancelled, or CANCEL_IN_REVIEW_AND_SUBMIT, only with replace_review. If
        changes are in review, Google refuses the commit and InReview (a Refusal) ends the run;
        the edit is deleted on leaving and no other commit is tried.

        The held attempt names it too. A held commit sends nothing to review, so the parameter
        should not matter there; but whether a held commit left at the cancelling default would
        cancel a running review is UNVERIFIED, and naming ERROR_IF_IN_REVIEW can only make Google
        refuse, never cancel. If Google refuses the parameter together with
        changesNotSentForReview (UNVERIFIED whether it does), the held attempt is NOT repeated
        without it, because that would be the cancelling default. The refusal counts as a refusal
        to hold back, like "must not be set": the same edit is sent for review only with
        allow_send_for_review, with the same changesInReviewBehavior, which the reference allows
        there; otherwise nothing is committed.
        """
        behavior = CANCEL_IN_REVIEW if replace_review else ERROR_IF_IN_REVIEW
        try:
            self._commit(hold=True, behavior=behavior)
            return "held"
        except ApiError as error:
            must_not_be_set = MUST_NOT_BE_SET in error.message
            combination = not must_not_be_set and error.refuses_in_review_behavior()
            if not must_not_be_set and not combination:
                if error.status == 400:
                    # Not widened into "cannot hold back": an unknown 400 stays a failure, but it
                    # says what this attempt sent that is not confirmed against the live API.
                    error.note = HELD_COMBINATION_NOTE
                raise
            if not allow_send_for_review:
                if combination:
                    raise Refusal(
                        f"Google Play refused {IN_REVIEW_BEHAVIOR} together with changesNotSentForReview, so the change "
                        "cannot be held back with the guard against cancelling a review. The run was not started with "
                        "allow_send_for_review, so nothing was committed and the edit is deleted. Run again with "
                        "allow_send_for_review on (a review that is running is still not cancelled unless replace_review "
                        "is on); see docs/releasing.md, step P11."
                    ) from None
                raise Refusal(
                    "Google Play sends the changes of this app for review automatically and refuses to hold them back "
                    "(changesNotSentForReview must not be set). The run was not started with allow_send_for_review, so "
                    "nothing was committed and the edit is deleted. Run again with allow_send_for_review on; see "
                    "docs/releasing.md, step P11."
                ) from None
            if combination:
                annotate("warning", f"Google Play refused {IN_REVIEW_BEHAVIOR} together with changesNotSentForReview; the change is not held back.", "Not held back")
        annotate("notice", "Google Play does not hold changes of this app back; the same edit is committed once more and sent for review (allow_send_for_review is on).", "Sent for review")
        self._commit(hold=False, behavior=behavior)
        return "sent for review"


HELD_COMBINATION_NOTE = (
    f"This attempt to hold the change back sent {IN_REVIEW_BEHAVIOR} together with changesNotSentForReview, a "
    "combination not confirmed against the live API, which may be the cause. Nothing was committed. Report this "
    "answer to the maintainers (docs/releasing.md, Changes in review)."
)


def in_review_message(replace_review=False):
    if replace_review:
        advice = (
            "Google answered as if changes were in review although replace_review asked it to cancel that review; "
            "report this answer to the maintainers (docs/releasing.md, Changes in review)."
        )
    else:
        advice = "To cancel the review on purpose and send everything again, run with replace_review on."
    return (
        f"Changes of this app are in review in Google Play, so Google refused the commit ({IN_REVIEW_BEHAVIOR} "
        f"{CANCEL_IN_REVIEW if replace_review else ERROR_IF_IN_REVIEW}). Nothing was committed; the edit is "
        "discarded. Wait until the Publishing overview in the Play Console shows nothing under \"Changes in "
        f"review\", then run again. {advice}"
    )


class InReview(Refusal):
    """Google refused the commit because changes of the app are in review."""

    def __init__(self, replace_review=False):
        super().__init__(in_review_message(replace_review))


# ---------------------------------------------------------------------------------------------
# Output
# ---------------------------------------------------------------------------------------------


class Report:
    """Collects Markdown for the run summary. In GitHub Actions it goes only into the summary,
    never into the log, because it carries text from Google Play and from the repository; run
    by hand, it is printed."""

    def __init__(self):
        self.parts = []

    def add(self, text=""):
        self.parts.append(text)
        if not os.environ.get("GITHUB_STEP_SUMMARY"):
            print(text)

    def write(self):
        path = os.environ.get("GITHUB_STEP_SUMMARY")
        if path and self.parts:
            with open(path, "a", encoding="utf-8") as out:
                out.write("\n".join(self.parts) + "\n")

    def text(self):
        return "\n".join(self.parts)


def cell(text):
    return str(text).replace("|", "\\|").replace("\n", " ").replace("`", "'")


def fence(text):
    """A code fence that the text cannot close."""
    longest = max((len(m) for m in re.findall(r"`+", text)), default=0)
    return "`" * max(3, longest + 1)


def describe_tracks(tracks):
    rows = ["| Track | Release | Status | Version codes | User fraction |", "|---|---|---|---|---|"]
    for track in sorted(tracks, key=lambda t: t.get("track", "")):
        releases = track.get("releases") or []
        if not releases:
            rows.append(f"| {cell(track.get('track'))} | – | – | – | – |")
        for release in releases:
            rows.append(
                f"| {cell(track.get('track'))} | {cell(release.get('name', '–'))} | {cell(release.get('status', '–'))} | "
                f"{cell(', '.join(release.get('versionCodes') or []) or '–')} | {cell(release.get('userFraction', '–'))} |"
            )
    return rows


# ---------------------------------------------------------------------------------------------
# check (read-only)
# ---------------------------------------------------------------------------------------------


def run_check(client, report):
    with Edit(client) as edit:
        details = edit.call("GET", "details")
        tracks = edit.call("GET", "tracks").get("tracks", [])
        bundles = edit.call("GET", "bundles").get("bundles", [])
        listings = edit.call("GET", "listings").get("listings", [])
    report.add(f"## Google Play: {PACKAGE}")
    report.add()
    report.add("The credential works: the app could be read. Nothing was changed; the edit used for reading was deleted.")
    report.add()
    report.add(f"- Default language: {cell(details.get('defaultLanguage', 'unknown'))}")
    report.add(f"- Store listings: {cell(', '.join(sorted(l.get('language', '?') for l in listings)) or 'none')}")
    codes = sorted(int(b.get("versionCode", 0)) for b in bundles)
    report.add(f"- Uploaded bundles (version codes): {', '.join(map(str, codes)) or 'none'}")
    report.add()
    report.add("### Tracks")
    report.add()
    for row in describe_tracks(tracks):
        report.add(row)
    print(f"Google Play answered: {len(tracks)} track(s), {len(bundles)} bundle(s), {len(listings)} listing(s). Details in the run summary.")
    return 0


# ---------------------------------------------------------------------------------------------
# upload
# ---------------------------------------------------------------------------------------------


def sha256_of(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def plan_release(version, status, notes):
    release = {"name": version, "versionCodes": [str(version_code(version))], "status": status}
    if notes:
        release["releaseNotes"] = [{"language": language, "text": text} for language, text in sorted(notes.items())]
    return release


def check_against_play(code, track, tracks, bundles):
    """Refuses a version code Google Play has seen, a track that does not exist, and a code that
    is not higher than the one users of the track already get."""
    used = {int(b.get("versionCode", 0)) for b in bundles}
    if code in used:
        raise Refusal(f"Version code {code} is already uploaded to Google Play. A version code can be used only once; release a new version.")
    names = {t.get("track") for t in tracks}
    if track not in names:
        known = ", ".join(sorted(cell(n) for n in names if n)) or "none"
        raise Refusal(f"Google Play has no track '{track}'. Tracks of this app: {known}.")
    live = [
        int(c)
        for t in tracks
        if t.get("track") == track
        for r in t.get("releases") or []
        if r.get("status") in ("completed", "inProgress", "halted")
        for c in r.get("versionCodes") or []
    ]
    if live and code <= max(live):
        raise Refusal(f"Version code {code} is not higher than {max(live)}, which the track '{track}' already serves.")


def review_handling(replace_review):
    if replace_review:
        return "**cancelled**, and everything is sent again (replace_review is on)"
    return "never cancelled; if changes are in review, nothing is committed (replace_review is off)"


def run_upload(client, report, aab, version, track, status, notes, dry_run, allow_send_for_review, confirm="", sha256="", replace_review=False):
    """sha256 is the SHA-256 of the bundle that the build job checked. In a dry run the bundle
    stays on the build runner and aab is empty; a real upload needs the file, with that SHA-256."""
    code = version_code(version)
    if track not in TRACKS or status not in STATUSES:
        raise Refusal("Unknown track or release status.")
    # The guard of the preflight once more, where the upload happens.
    check_production(track, version, confirm, dry_run, False)
    if not dry_run and client.read_only:
        raise Refusal("A real upload needs a client that may write.")
    release = plan_release(version, status, notes)
    local_sha256 = (sha256 or "").strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", local_sha256):
        raise Refusal("The SHA-256 of the bundle from the build job is missing or malformed.")
    if aab:
        if sha256_of(aab) != local_sha256:
            raise Refusal("The bundle handed over has another SHA-256 than the one the build job checked. Nothing was uploaded.")
    elif not dry_run:
        raise Refusal("A real upload needs the bundle file.")
    with Edit(client) as edit:
        tracks = edit.call("GET", "tracks").get("tracks", [])
        bundles = edit.call("GET", "bundles").get("bundles", [])
        check_against_play(code, track, tracks, bundles)
        report.add(f"## {'Dry run: would upload' if dry_run else 'Upload'} {version} (version code {code}) to {track}")
        report.add()
        report.add(
            f"- Bundle: SHA-256 `{local_sha256}`"
            + (", checked on the build runner, which it did not leave (dry run)" if dry_run else ", checked on the build runner and again here")
        )
        report.add(f"- Release status: **{status}**" + (" (the release waits in the Play Console until you roll it out)" if status == "draft" else ""))
        report.add(
            "- Review: held back in the Play Console if Google allows it; "
            + ("if not, sent for review (allow_send_for_review is on)" if allow_send_for_review else "if not, nothing is committed (allow_send_for_review is off)")
        )
        report.add(f"- A review that is running: {review_handling(replace_review)}")
        report.add(f"- Release notes: {', '.join(sorted(notes)) or 'none'}")
        for language, text in sorted(notes.items()):
            marks = fence(text)
            report.add()
            report.add(f"<details><summary>What's new, {cell(language)} ({length(text)} characters)</summary>")
            report.add()
            report.add(marks + "text")
            report.add(text)
            report.add(marks)
            report.add("</details>")
        report.add()
        report.add("Track before:")
        report.add()
        for row in describe_tracks([t for t in tracks if t.get("track") == track]):
            report.add(row)
        if dry_run:
            report.add()
            report.add("Dry run: nothing was uploaded; the edit was deleted.")
            print(f"Dry run: {version} ({code}) could be uploaded to {track} as {status}. Nothing was uploaded; details in the run summary.")
            return 0
        with open(aab, "rb") as stream:
            data = stream.read()
        uploaded = edit.call("POST", "bundles", upload=True, query={"uploadType": "media"}, data=data, content_type="application/octet-stream", timeout=900)
        if int(uploaded.get("versionCode", -1)) != code:
            raise Refusal(f"Google Play read another version code from the bundle than {code}. Nothing was committed.")
        if uploaded.get("sha256") and uploaded["sha256"].lower() != local_sha256:
            raise Refusal("Google Play received a bundle with another SHA-256 than the one built. Nothing was committed.")
        edit.call("PUT", f"tracks/{track}", body={"track": track, "releases": [release]})
        outcome = edit.commit(allow_send_for_review, replace_review)
    report.add()
    report.add(f"Committed: release {version} on track {track} with status {status}, {outcome}.")
    print(f"Committed: release {version} ({code}) on track {track} with status {status}, {outcome}.")
    return 0


# ---------------------------------------------------------------------------------------------
# listing
# ---------------------------------------------------------------------------------------------


def read_repo_listings(root):
    """{language: {field: text}} from fastlane/metadata/android, only the files that exist."""
    listings = {}
    root = Path(root)
    if not root.is_dir():
        return listings
    for language in sorted(p for p in root.iterdir() if p.is_dir()):
        fields = {}
        for field, name, _ in LISTING_FIELDS:
            path = language / name
            if path.is_file():
                fields[field] = store_text(path)
        if fields:
            listings[language.name] = fields
    return listings


def compare_listings(repo, play):
    """One entry per language and field: (language, field, state, repo_text, play_text).

    state: "same", "changed", "new" (the language or field is not in Google Play yet),
    "only in Google Play" (the repository has no file; never touched), or "empty in the
    repository" (a file with no text, or only spaces; never written, so that nothing is blanked
    by mistake).
    """
    entries = []
    for language in sorted(set(repo) | set(play)):
        mine = repo.get(language)
        theirs = play.get(language) or {}
        for field, _, _ in LISTING_FIELDS:
            live = (theirs.get(field) or "").replace("\r\n", "\n").rstrip("\r\n")
            if mine is None or field not in mine:
                if live:
                    entries.append((language, field, "only in Google Play", None, live))
                continue
            text = mine[field]
            if blank(text):
                state = "empty in the repository"
            elif text == live:
                state = "same"
            elif not live:
                state = "new"
            else:
                state = "changed"
            entries.append((language, field, state, text, live))
    return entries


def changes_to_apply(entries):
    """{language: {field: text}} of what mode apply writes. Refuses texts over the limits."""
    limits = {field: limit for field, _, limit in LISTING_FIELDS}
    changes = {}
    for language, field, state, text, _ in entries:
        if state not in ("changed", "new"):
            continue
        if length(text) > limits[field]:
            raise Refusal(f"{language}/{field} has {length(text)} characters; Google Play takes at most {limits[field]}. Nothing was written.")
        changes.setdefault(language, {})[field] = text
    return changes


def render_listing_diff(entries):
    lines = ["| Language | Field | State |", "|---|---|---|"]
    for language, field, state, _, _ in entries:
        lines.append(f"| {cell(language)} | {field} | {state} |")
    for language, field, state, text, live in entries:
        if state not in ("changed", "new"):
            continue
        diff = list(
            difflib.unified_diff(
                live.split("\n") if live else [],
                text.split("\n"),
                fromfile=f"Google Play {language}/{field}",
                tofile=f"repository {language}/{field}",
                lineterm="",
            )
        )
        marks = fence("\n".join(diff))
        lines += ["", f"#### {cell(language)} / {field}", "", marks + "diff", *diff, marks]
    return lines


# ---------------------------------------------------------------------------------------------
# listing: pictures
# ---------------------------------------------------------------------------------------------

LANGUAGE = re.compile(r"[A-Za-z]{2,3}(-[A-Za-z0-9]+)*")
PICTURE_SUFFIXES = (".png", ".jpg", ".jpeg")


def load_check_images():
    """The rules of the store check of pull requests (.github/store/check_images.py), so that
    nothing is uploaded that the check of a pull request would refuse."""
    path = Path(__file__).resolve().parents[1] / "store" / "check_images.py"
    spec = importlib.util.spec_from_file_location("check_images", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def repo_languages(root):
    """The language folders of the repository; only these are ever written."""
    root = Path(root)
    if not root.is_dir():
        return []
    return sorted(p.name for p in root.iterdir() if p.is_dir() and LANGUAGE.fullmatch(p.name))


def screenshot_files(folder):
    """The pictures of a screenshot folder in numeric order (1, 2, ..., 10, not 1, 10, 2): the
    order the store listing shows them in. The names must be exactly 1 to n (PNG or JPEG); any
    other file, a gap or a number given twice is refused."""
    numbered = {}
    for path in Path(folder).iterdir():
        if not path.is_file():
            continue
        if path.suffix.lower() not in PICTURE_SUFFIXES or not re.fullmatch(r"[1-9][0-9]{0,2}", path.stem):
            raise Refusal(f"{path}: screenshots are named by their position, 1.png, 2.png, ... (PNG or JPEG); no other files. Nothing was read or written.")
        number = int(path.stem)
        if number in numbered:
            raise Refusal(f"{folder}: two pictures for position {number}. Nothing was read or written.")
        numbered[number] = path
    if numbered and sorted(numbered) != list(range(1, len(numbered) + 1)):
        raise Refusal(f"{folder}: the screenshots must be numbered 1 to {len(numbered)} without gaps. Nothing was read or written.")
    return [numbered[n] for n in sorted(numbered)]


def single_file(images, name, suffixes=PICTURE_SUFFIXES):
    for other in PICTURE_SUFFIXES:
        if other not in suffixes and (images / f"{name}{other}").is_file():
            raise Refusal(f"{images / (name + other)}: the {name} must be a PNG, {name}.png. Nothing was read or written.")
    found = [images / f"{name}{suffix}" for suffix in suffixes if (images / f"{name}{suffix}").is_file()]
    if len(found) > 1:
        raise Refusal(f"{images}: more than one {name} ({', '.join(p.name for p in found)}). Nothing was read or written.")
    return found


def read_repo_images(root, languages):
    """{language: {image type: [paths in upload order]}}, only the types that have files.

    A type without files is left out, so it is never deleted in Google Play. The shared icon is
    added later (shared_icon), because where it goes depends on Google Play.
    """
    result = {}
    for language in languages:
        images = Path(root) / language / "images"
        types = {}
        if images.is_dir():
            for name in SINGLE_IMAGE_TYPES:
                found = single_file(images, name, (".png",) if name == "icon" else PICTURE_SUFFIXES)
                if found:
                    types[name] = found
            for name in SCREENSHOT_TYPES:
                if (images / name).is_dir():
                    files = screenshot_files(images / name)
                    if files:
                        types[name] = files
        result[language] = types
    return result


def validate_images(root, local, icon=None):
    """Problems of the pictures: the rules of check_images.py (the store check of pull requests)
    and the upload limit of the API. Empty when all are fine."""
    icons = [icon] if icon and Path(icon).is_file() else []
    if not any(local.values()) and not icons:
        return []
    checker = load_check_images()
    with contextlib.redirect_stdout(io.StringIO()):  # it prints a line per picture
        problems = list(checker.check(Path(root), icons))
    for path in [Path(i) for i in icons] + [p for types in local.values() for paths in types.values() for p in paths]:
        size = path.stat().st_size
        if size > MAX_UPLOAD_BYTES:
            problems.append(f"{path}: {size} bytes; Google Play takes at most {MAX_UPLOAD_BYTES} per picture")
    return problems


def shared_icon(local, icon, default_language, play_images):
    """Gives the shared icon to the languages that get it: the default language of the listing and
    languages that already have an icon of their own in Google Play. The others show the default
    language's icon; uploading one to them would make a translated icon of each. Returns those
    others. A language's own images/icon.png always counts."""
    others = []
    if not icon or not Path(icon).is_file():
        return others
    for language in sorted(local):
        if "icon" in local[language]:
            continue
        if language == default_language or (play_images.get(language) or {}).get("icon"):
            local[language]["icon"] = [Path(icon)]
        else:
            others.append(language)
    return others


def normalize_sha256(value):
    """Google's sha256 of an image as 64 lower-case hex digits, or None when it cannot be read.
    The reference does not say how the hash is written: hex is expected, base64 is accepted."""
    value = (value or "").strip()
    if re.fullmatch(r"[0-9A-Fa-f]{64}", value):
        return value.lower()
    try:
        padded = value + "=" * (-len(value) % 4)
        raw = base64.urlsafe_b64decode(padded) if ("-" in value or "_" in value) else base64.b64decode(padded, validate=True)
    except (ValueError, binascii.Error):
        return None
    return raw.hex() if len(raw) == 32 else None


def compare_images(local, play_images):
    """One entry per language and image type: (language, type, state, repository hashes, Google
    Play hashes, details).

    state: "same"; "changed" (also the same pictures in another order, because the listing shows
    screenshots in upload order); "new" (Google Play has none of the type); or "only in Google
    Play" (the repository has no file of the type, or no folder for the language: never touched).
    """
    entries = []
    for language in sorted(set(local) | set(play_images)):
        mine = local.get(language, {})
        theirs = play_images.get(language, {})
        for kind in IMAGE_TYPES:
            ours = [sha256_of(p) for p in mine.get(kind, [])]
            live = list(theirs.get(kind, []))
            if not ours and not live:
                continue
            if not ours:
                entries.append((language, kind, "only in Google Play", ours, live, ""))
            elif not live:
                entries.append((language, kind, "new", ours, live, ""))
            elif ours == live:
                entries.append((language, kind, "same", ours, live, ""))
            else:
                details = []
                if kind in SCREENSHOT_TYPES:
                    for position in range(1, max(len(ours), len(live)) + 1):
                        a = ours[position - 1] if position <= len(ours) else None
                        b = live[position - 1] if position <= len(live) else None
                        if a is None:
                            details.append(f"{position} only in Google Play")
                        elif position > len(live):
                            details.append(f"{position} new")
                        elif a != b:
                            details.append(f"{position} changed")
                    if sorted(ours) == sorted(h or "" for h in live):
                        details.append("the same pictures in another order")
                if any(h is None for h in live):
                    details.append("Google Play gave no readable SHA-256")
                entries.append((language, kind, "changed", ours, live, ", ".join(details)))
    return entries


def render_image_diff(entries):
    lines = ["| Language | Picture | State | Repository | Google Play | Positions that differ |", "|---|---|---|---|---|---|"]
    for language, kind, state, ours, live, details in entries:
        lines.append(f"| {cell(language)} | {kind} | {state} | {len(ours)} | {len(live)} | {cell(details) or '–'} |")
    return lines


def list_play_images(edit, language, kind):
    """[sha256 (None if unreadable)] of one language and image type, in the order Google lists them."""
    return [normalize_sha256(image.get("sha256")) for image in edit.call("GET", f"listings/{language}/{kind}").get("images") or []]


def read_play_images(edit, languages):
    return {language: {kind: list_play_images(edit, language, kind) for kind in IMAGE_TYPES} for language in languages}


def picture_type(data):
    return "image/png" if data.startswith(b"\x89PNG\r\n\x1a\n") else "image/jpeg"


def write_images(edit, local, entries):
    """Replaces every image type of a language that differs as a whole: deletes what Google Play
    has of it (edits.images.deleteall), then uploads the files in their order. The API can neither
    reorder nor replace a single screenshot. Returns the (language, type) written."""
    written = []
    for language, kind, state, _, live, _ in entries:
        if state not in ("changed", "new"):
            continue
        if live:
            edit.call("DELETE", f"listings/{language}/{kind}")
        for path in local[language][kind]:
            try:
                data = path.read_bytes()
            except OSError as error:
                raise Refusal(f"Could not read {path} ({error.strerror or error}). Nothing was committed; the edit is deleted.") from None
            edit.call(
                "POST", f"listings/{language}/{kind}", upload=True, query={"uploadType": "media"},
                data=data, content_type=picture_type(data), timeout=300,
            )
        written.append((language, kind))
    return written


def verify_images(edit, local, written):
    """Reads back every image type written and refuses the commit unless the edit holds as many
    pictures as the repository and, where Google gives a readable SHA-256, the same ones in the
    same order. Google answers some requests it does not carry out with success (the discovery
    document says so of languages it does not support), so an answer alone proves nothing."""
    problems = []
    for language, kind in written:
        expected = [sha256_of(p) for p in local[language][kind]]
        live = list_play_images(edit, language, kind)
        if len(live) != len(expected):
            problems.append(f"{language} {kind}: the edit holds {len(live)} picture(s), {len(expected)} were uploaded")
            continue
        wrong = [str(position) for position, (a, b) in enumerate(zip(expected, live), start=1) if b is not None and a != b]
        if wrong:
            problems.append(f"{language} {kind}: another picture than the file at position(s) {', '.join(wrong)}")
    if problems:
        raise Refusal(
            "Google Play's edit does not hold what was uploaded: " + "; ".join(problems) + ". Nothing was committed; "
            "the edit is deleted. If every picture differs only in its SHA-256, Google keeps a re-encoded copy and "
            "the comparison by SHA-256 cannot work (docs/releasing.md, Images)."
        )


# ---------------------------------------------------------------------------------------------
# listing: the run
# ---------------------------------------------------------------------------------------------


def run_listing(client, report, root, mode, allow_send_for_review, confirm="", what="texts and images", icon=None, replace_review=False):
    # The guard of the preflight once more, where the writing happens.
    check_listing_request(mode, confirm, what)
    if mode == "apply" and client.read_only:
        raise Refusal("Mode apply needs a client that may write.")
    texts = what in ("texts and images", "texts")
    pictures = what in ("texts and images", "images")
    repo = read_repo_listings(root) if texts else {}
    if texts and not repo:
        raise Refusal(f"No store texts in {root}. They come with the store listing in fastlane/metadata/android (spec R5).")
    local = {}
    if pictures:
        languages = repo_languages(root)
        if not languages:
            raise Refusal(f"No language folders in {root} (spec R5).")
        local = read_repo_images(root, languages)
        problems = validate_images(root, local, icon)
        if problems:
            # Before the first request to Google: nothing is read, nothing is written.
            for problem in problems:
                annotate("error", problem)
            raise Refusal(f"{len(problems)} problem(s) with the pictures (rules of .github/store/check_images.py). Nothing was read or written.")
    with Edit(client) as edit:
        play = {l["language"]: l for l in edit.call("GET", "listings").get("listings", []) if l.get("language")}
        report.add(f"## Store listing ({what}): repository against Google Play ({'apply' if mode == 'apply' else 'diff, nothing changed'})")
        report.add()
        changes = {}
        if texts:
            entries = compare_listings(repo, play)
            report.add("### Texts")
            report.add()
            for line in render_listing_diff(entries):
                report.add(line)
            report.add()
            changes = changes_to_apply(entries)  # after the diff, so that it shows what is too long
        image_entries = []
        unlisted = []
        if pictures:
            listed = {language for language in play if LANGUAGE.fullmatch(language)}
            created = set(changes) - set(play)  # listings this run's texts create
            # Pictures only for languages that have a listing, or get one in this run.
            unlisted = sorted(language for language in local if language not in listed | created)
            play_images = read_play_images(edit, sorted(listed))
            play_images.update({language: {} for language in created if language in local})
            reachable = {language: types for language, types in local.items() if language not in unlisted}
            default_language = edit.call("GET", "details").get("defaultLanguage")
            others = shared_icon(reachable, icon, default_language, play_images)
            image_entries = compare_images(reachable, play_images)
            order = {kind: i for i, kind in enumerate(IMAGE_TYPES)}
            extra = [(language, "icon", "uses the default language's icon", [], [], "") for language in others]
            extra += [(language, "all", "no listing in Google Play", [], [], "nothing read or written") for language in unlisted]
            image_entries = sorted(image_entries + extra, key=lambda e: (e[0], order.get(e[1], -1)))
            report.add("### Pictures")
            report.add()
            report.add(
                "Compared by SHA-256, screenshots also by position (the listing shows them in upload order). "
                "In mode apply an image type that differs is replaced as a whole; a type without files in the "
                "repository, and a language without a folder, are never touched. The icon (site/icon-512.png) goes "
                "to the default language and to languages that have an icon of their own in Google Play."
            )
            report.add()
            for line in render_image_diff(image_entries):
                report.add(line)
            report.add()
            if unlisted:
                report.add(
                    f"No listing in Google Play for {', '.join(cell(l) for l in unlisted)}: its pictures can be uploaded "
                    "only once the listing exists. Run with what 'texts and images' to create it with the texts."
                )
                report.add()
        differing = sum(len(f) for f in changes.values())
        differing_images = [e for e in image_entries if e[2] in ("changed", "new")]
        print(
            f"Compared the store listing ({what}) with Google Play: {differing} text field(s) and "
            f"{len(differing_images)} picture type(s) differ. Details in the run summary."
        )
        if mode == "apply" and unlisted:
            raise Refusal(
                f"{len(unlisted)} language folder(s) have no listing in Google Play (see the run summary). Run with what "
                "'texts and images' so that the texts create the listing first. Nothing was written."
            )
        if not changes and not differing_images:
            report.add("The repository and Google Play are the same. Nothing to apply.")
            return 0
        if mode != "apply":
            report.add(
                f"{differing} text field(s) and {len(differing_images)} picture type(s) differ. "
                "Nothing was changed; run with mode apply to write them."
            )
            return 0
        for language, fields in sorted(changes.items()):
            method = "PATCH" if language in play else "PUT"
            edit.call(method, f"listings/{language}", body={"language": language, **fields})
        written = write_images(edit, local, image_entries)
        verify_images(edit, local, written)
        report.add(f"A review that is running: {review_handling(replace_review)}.")
        report.add()
        outcome = edit.commit(allow_send_for_review, replace_review)  # one commit for texts and pictures
    parts = [f"{cell(language)} ({len(fields)} field(s))" for language, fields in sorted(changes.items())]
    parts += [f"{cell(e[0])} {e[1]} ({len(e[3])} picture(s))" for e in differing_images]
    report.add(f"Written, checked in the edit and committed in one edit ({outcome}): {', '.join(parts)}.")
    print(f"Written and committed in one edit ({outcome}): {differing} text field(s), {len(differing_images)} picture type(s).")
    return 0


# ---------------------------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------------------------


def client_from_env(read_only):
    token = os.environ.get("PLAY_ACCESS_TOKEN", "")
    if not token:
        raise Refusal("No access token (PLAY_ACCESS_TOKEN). The authentication step did not run or gave no token.")
    return Client(token, read_only=read_only)


def main(argv):
    parser = argparse.ArgumentParser(prog="play.py")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("preflight-bundle")
    api = sub.add_parser("preflight-api")
    api.add_argument("--listing", action="store_true")
    notes = sub.add_parser("notes")
    notes.add_argument("--version", required=True)
    notes.add_argument("--metadata", default=METADATA)
    notes.add_argument("--github-notes")
    # Off unless the workflow says so: a forgotten argument makes the check strict, not lax.
    notes.add_argument("--dry-run", choices=("true", "false"), default="false")
    notes.add_argument("--notes-from-github", choices=("true", "false"), default="false")
    notes.add_argument("--out", required=True)
    sub.add_parser("check")
    upload = sub.add_parser("upload")
    upload.add_argument("--aab", default="")
    upload.add_argument("--sha256", required=True)
    upload.add_argument("--version", required=True)
    upload.add_argument("--track", required=True, choices=TRACKS)
    upload.add_argument("--status", required=True, choices=STATUSES)
    upload.add_argument("--notes", required=True)
    upload.add_argument("--dry-run", choices=("true", "false"), required=True)
    upload.add_argument("--allow-send-for-review", choices=("true", "false"), required=True)
    upload.add_argument("--replace-review", choices=("true", "false"), default="false")
    listing = sub.add_parser("listing")
    listing.add_argument("--mode", required=True, choices=("diff", "apply"))
    listing.add_argument("--metadata", default=METADATA)
    listing.add_argument("--allow-send-for-review", choices=("true", "false"), required=True)
    listing.add_argument("--what", choices=WHAT, default=WHAT[0])
    listing.add_argument("--icon", default=SHARED_ICON)
    listing.add_argument("--replace-review", choices=("true", "false"), default="false")
    args = parser.parse_args(argv[1:])

    report = Report()
    try:
        if args.command == "preflight-bundle":
            return cmd_preflight_bundle(args)
        if args.command == "preflight-api":
            return cmd_preflight_api(args)
        if args.command == "notes":
            return cmd_notes(args)
        if args.command == "check":
            return run_check(client_from_env(read_only=True), report)
        if args.command == "upload":
            dry_run = args.dry_run == "true"
            notes_map = json.loads(Path(args.notes).read_text(encoding="utf-8"))
            return run_upload(
                client_from_env(read_only=dry_run), report, args.aab, args.version, args.track, args.status, notes_map,
                dry_run, args.allow_send_for_review == "true", os.environ.get("INPUT_CONFIRM", ""), args.sha256,
                args.replace_review == "true",
            )
        if args.command == "listing":
            return run_listing(
                client_from_env(read_only=args.mode != "apply"), report, args.metadata, args.mode,
                args.allow_send_for_review == "true", os.environ.get("INPUT_CONFIRM", ""), args.what, args.icon,
                args.replace_review == "true",
            )
    except Refusal as refusal:
        in_review = isinstance(refusal, InReview)
        if in_review:
            report.add()
            report.add("### Nothing was committed: changes are in review")
            report.add()
            report.add(str(refusal))
        annotate("error", refusal, "Changes in review" if in_review else None)
        return 1
    except ApiError as error:
        hint = error.hint()
        annotate("error", f"Google Play answered {error}" + (f" {hint}" if hint else ""))
        return 1
    except NetworkError as error:
        annotate("error", f"No answer from Google Play: {error}. Nothing was committed by this run.")
        return 1
    finally:
        report.write()
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
