#!/usr/bin/env python3
"""The Google Play side of the Play workflows (spec 12.7, R6 to R8; set-up in docs/releasing.md).

Run: python3 -I .github/play/play.py <command> [options]

  preflight-bundle  checks the inputs and the signing settings of play-bundle.yml (environment
                    release) before anything is built, and resolves the chosen ref to a commit
                    and a version; it knows nothing of the Google Play credential
  preflight-api     checks the Google Play settings (environment play) for play-check.yml,
                    play-listing.yml and play-bundle.yml
  notes             picks the release notes ("What's new") for a version code
  check             read-only: prints the tracks, releases, bundles and listings of the app
  upload            uploads a bundle into an edit and assigns it to a track (or, in a dry run,
                    only shows what it would do)
  listing           compares the store listing in fastlane/metadata/android with the one in
                    Google Play, and in mode "apply" writes the differences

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
import difflib
import hashlib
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
# Field of the API, file in fastlane/metadata/android/<language>/, limit in characters.
LISTING_FIELDS = (
    ("title", "title.txt", 30),
    ("shortDescription", "short_description.txt", 80),
    ("fullDescription", "full_description.txt", 4000),
)
IMAGE_TYPES = ("icon", "featureGraphic", "phoneScreenshots")
LISTING_CONFIRMATION = "apply listing"
BOM = b"\xef\xbb\xbf"

# The two answers of Google to the commit parameter changesNotSentForReview. The wording is the
# one fastlane supply relies on (supply/lib/supply/client.rb, commit_current_edit!).
MUST_NOT_BE_SET = "changesNotSentForReview must not be set"
PLEASE_SET = "Please set the query parameter changesNotSentForReview to true"
DRAFT_APP = "Only releases with status draft may be created on draft app"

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


def check_listing_request(mode, confirm):
    if mode not in ("diff", "apply"):
        raise Refusal("Unknown mode. Choose diff or apply.")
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


def cmd_preflight_bundle(args, run=git):
    kind, commit, version, tag = resolve_ref(os.environ.get("INPUT_REF"), run)
    track = os.environ.get("INPUT_TRACK", "")
    status = os.environ.get("INPUT_STATUS", "")
    dry_run = flag("INPUT_DRY_RUN")
    keep_bundle = flag("INPUT_KEEP_BUNDLE")
    check_bundle_request(kind, track, status, dry_run, keep_bundle)
    if version:
        version_code(version)
        check_production(track, version, os.environ.get("INPUT_CONFIRM"), dry_run, keep_bundle)
    signing = choose_signing({name: flag(f"HAS_{name}") for names in SIGNING_SETS.values() for name in names})
    normalize_fingerprint(os.environ.get("PLAY_UPLOAD_CERT_SHA256"))
    # The signed bundle leaves the build runner (as a run artifact) only for a real upload or with
    # keep_bundle; a dry run hands on only its SHA-256.
    handover = "true" if keep_bundle or not dry_run else "false"
    write_outputs({"kind": kind, "commit": commit, "version": version or "", "tag": tag, "signing": signing, "handover": handover})
    return 0


def cmd_preflight_api(args):
    if args.listing:
        check_listing_request(os.environ.get("INPUT_MODE", ""), os.environ.get("INPUT_CONFIRM"))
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


def cmd_notes(args):
    code = version_code(args.version)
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
    def __init__(self, status, message):
        super().__init__(f"HTTP {status}: {message}")
        self.status = status
        self.message = message

    def hint(self):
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
                f"Google Play does not know the app {PACKAGE} for this account. The app must exist in the Play Console and "
                "its first bundle must have been uploaded there by hand; the API works only on such an app."
            )
        return ""


class NetworkError(Exception):
    """No answer from Google: the request may or may not have arrived."""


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
            raw = error.read()
            try:
                message = json.loads(raw)["error"]["message"]
            except (ValueError, KeyError, TypeError):
                message = raw.decode("utf-8", "replace")[:500] or str(error.reason)
            raise ApiError(error.code, message) from None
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

    def _commit(self, hold):
        try:
            self.client.call("POST", f"edits/{self.id}:commit", query={"changesNotSentForReview": "true"} if hold else None)
        except NetworkError as error:
            self.committed = True  # it may have gone through: neither delete nor retry
            raise Refusal(
                f"No answer to the commit ({error}). The commit may have gone through: check the Play Console "
                "(Publishing overview, the track) before running again. Nothing is retried."
            ) from None
        self.committed = True

    def commit(self, allow_send_for_review):
        """Commits with changesNotSentForReview, so that the changes wait in the Play Console.

        Google refuses that parameter for apps whose changes are always sent for review
        automatically ("... must not be set"). Then the same edit is committed once more without
        it, but only if the run allows sending for review; otherwise nothing is committed and the
        edit is deleted on leaving. Returns "held" or "sent for review".
        """
        try:
            self._commit(hold=True)
            return "held"
        except ApiError as error:
            if MUST_NOT_BE_SET not in error.message:
                raise
            if not allow_send_for_review:
                raise Refusal(
                    "Google Play sends the changes of this app for review automatically and refuses to hold them back "
                    "(changesNotSentForReview must not be set). The run was not started with allow_send_for_review, so "
                    "nothing was committed and the edit is deleted. Run again with allow_send_for_review on; see "
                    "docs/releasing.md, step P11."
                ) from None
        annotate("notice", "Google Play does not hold changes of this app back; the same edit is committed once more and sent for review (allow_send_for_review is on).", "Sent for review")
        self._commit(hold=False)
        return "sent for review"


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


def run_upload(client, report, aab, version, track, status, notes, dry_run, allow_send_for_review, confirm="", sha256=""):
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
        outcome = edit.commit(allow_send_for_review)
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


def render_listing_diff(entries, images):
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
    if images:
        lines += ["", "#### Pictures in Google Play (not compared yet; the repository has none)", "", "| Language | " + " | ".join(IMAGE_TYPES) + " |", "|---|" + "---|" * len(IMAGE_TYPES)]
        for language in sorted(images):
            lines.append(f"| {cell(language)} | " + " | ".join(str(images[language].get(t, 0)) for t in IMAGE_TYPES) + " |")
    return lines


def run_listing(client, report, root, mode, allow_send_for_review, confirm=""):
    # The guard of the preflight once more, where the writing happens.
    check_listing_request(mode, confirm)
    if mode == "apply" and client.read_only:
        raise Refusal("Mode apply needs a client that may write.")
    repo = read_repo_listings(root)
    if not repo:
        raise Refusal(f"No store texts in {root}. They come with the store listing in fastlane/metadata/android (spec R5).")
    with Edit(client) as edit:
        play = {l["language"]: l for l in edit.call("GET", "listings").get("listings", []) if l.get("language")}
        images = {}
        for language in sorted(play):
            if not re.fullmatch(r"[A-Za-z]{2,3}(-[A-Za-z0-9]+)*", language):
                continue
            images[language] = {t: len(edit.call("GET", f"listings/{language}/{t}").get("images") or []) for t in IMAGE_TYPES}
        entries = compare_listings(repo, play)
        report.add(f"## Store listing: repository against Google Play ({'apply' if mode == 'apply' else 'diff, nothing changed'})")
        report.add()
        for line in render_listing_diff(entries, images):
            report.add(line)
        report.add()
        changes = changes_to_apply(entries)  # after the diff, so that it shows what is too long
        differing = sum(len(f) for f in changes.values())
        print(f"Compared {len(repo)} language(s) of the repository with Google Play: {differing} field(s) differ. Details in the run summary.")
        if not changes:
            report.add("The texts in the repository and in Google Play are the same. Nothing to apply.")
            return 0
        if mode != "apply":
            report.add(f"{differing} field(s) differ. Nothing was changed; run with mode apply to write them.")
            return 0
        for language, fields in sorted(changes.items()):
            method = "PATCH" if language in play else "PUT"
            edit.call(method, f"listings/{language}", body={"language": language, **fields})
        outcome = edit.commit(allow_send_for_review)
    report.add(f"Written and committed ({outcome}): {', '.join(f'{cell(l)} ({len(f)} field(s))' for l, f in sorted(changes.items()))}.")
    print(f"Written and committed ({outcome}): {differing} field(s).")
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
    notes.add_argument("--metadata", default="fastlane/metadata/android")
    notes.add_argument("--github-notes")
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
    listing = sub.add_parser("listing")
    listing.add_argument("--mode", required=True, choices=("diff", "apply"))
    listing.add_argument("--metadata", default="fastlane/metadata/android")
    listing.add_argument("--allow-send-for-review", choices=("true", "false"), required=True)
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
            )
        if args.command == "listing":
            return run_listing(
                client_from_env(read_only=args.mode != "apply"), report, args.metadata, args.mode,
                args.allow_send_for_review == "true", os.environ.get("INPUT_CONFIRM", ""),
            )
    except Refusal as refusal:
        annotate("error", refusal)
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
