#!/usr/bin/env python3
"""The Google Play side of the Play workflows (spec 12.7, R6 to R8; set-up in docs/releasing.md).

Run: python3 -I .github/play/play.py <command> [options]

  preflight-bundle  checks the inputs, secrets and variables of play-bundle.yml before anything
                    is built, and resolves the chosen ref to a commit and a version
  preflight-api     the same for play-check.yml and play-listing.yml
  notes             picks the release notes ("What's new") for a version code
  check             read-only: prints the tracks, releases, bundles and listings of the app
  upload            uploads a bundle into an edit and assigns it to a track (or, in a dry run,
                    only shows what it would do)
  listing           compares the store listing in fastlane/metadata/android with the one in
                    Google Play, and in mode "apply" writes the differences

Only the standard library is used. The access token comes from the environment variable
PLAY_ACCESS_TOKEN (google-github-actions/auth, see .github/play/auth) and is never printed.
Everything that talks to Google goes through Client, so that the tests can replace the network
with fake answers (.github/play/test_play.py).

The Google Play Developer API works in edits: an edit is a draft copy of the app; changes in it
reach Google Play only when the edit is committed. A command that only reads deletes its edit.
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

TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
VERSION = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
COMMIT = re.compile(r"[0-9a-f]{7,40}")
WIF_PROVIDER = re.compile(r"projects/[0-9]+/locations/global/workloadIdentityPools/[^/\s]+/providers/[^/\s]+")
SERVICE_ACCOUNT = re.compile(r"[a-z][a-z0-9-]*@[a-z][a-z0-9-]*\.iam\.gserviceaccount\.com")

SIGNING_SETS = {
    # A separate upload key (R6, option B). Takes precedence when all four are set.
    "upload": (
        "PLAY_UPLOAD_KEYSTORE_BASE64",
        "PLAY_UPLOAD_KEYSTORE_PASSWORD",
        "PLAY_UPLOAD_KEY_ALIAS",
        "PLAY_UPLOAD_KEY_PASSWORD",
    ),
    # The release key of docs/releasing.md (R6, option A), the fallback.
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
    """Returns (kind, commit, version) for a release tag ("tag") or a commit of main ("commit").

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
        kind, version = "tag", ref[1:]
    elif COMMIT.fullmatch(ref):
        code, commit = run("rev-parse", "--verify", "--quiet", f"{ref}^{{commit}}")
        if code != 0 or not commit:
            raise Refusal(f"The commit {ref} does not exist.")
        kind, version = "commit", None
    else:
        raise Refusal(f"'{ref}' is neither a release tag like v0.4.1 nor a commit SHA.")
    code, _ = run("merge-base", "--is-ancestor", commit, "HEAD")
    if code != 0:
        raise Refusal(f"{ref} is not in the history of main. Only reviewed code on main is signed and uploaded.")
    return kind, commit, version


def check_bundle_request(kind, track, status, dry_run, keep_bundle):
    """The guards of play-bundle.yml that do not depend on the version. Raises Refusal."""
    if track not in TRACKS:
        raise Refusal(f"Unknown track '{track}'. Choose one of: {', '.join(TRACKS)}.")
    if status not in STATUSES:
        raise Refusal(f"Unknown release status '{status}'. Choose one of: {', '.join(STATUSES)}.")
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
        raise Refusal(f"Unknown mode '{mode}'. Choose diff or apply.")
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
            "The variable PLAY_UPLOAD_CERT_SHA256 is missing or is not a SHA-256 fingerprint "
            "(64 hexadecimal digits, colons allowed). See docs/releasing.md."
        )
    return value


def choose_auth(provider, service_account, has_key):
    """"wif" (Workload Identity Federation, preferred) or "key" (service account JSON key)."""
    provider = (provider or "").strip()
    service_account = (service_account or "").strip()
    if provider or service_account:
        if not provider:
            raise Refusal("PLAY_SERVICE_ACCOUNT is set but PLAY_WIF_PROVIDER is not. Set both variables in the environment release.")
        if not service_account:
            raise Refusal("PLAY_WIF_PROVIDER is set but PLAY_SERVICE_ACCOUNT is not. Set both variables in the environment release.")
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
        "(preferred), or the secret PLAY_SERVICE_ACCOUNT_JSON, in the environment release. See docs/releasing.md."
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


def cmd_preflight_bundle(args, run=git):
    kind, commit, version = resolve_ref(os.environ.get("INPUT_REF"), run)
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
    # Building only and keeping the bundle needs no credential for Google Play.
    auth = "" if keep_bundle else choose_auth(
        os.environ.get("PLAY_WIF_PROVIDER"), os.environ.get("PLAY_SERVICE_ACCOUNT"), flag("HAS_PLAY_SERVICE_ACCOUNT_JSON")
    )
    if auth == "wif" and flag("HAS_PLAY_SERVICE_ACCOUNT_JSON"):
        print("::notice title=Unused key::Workload Identity Federation is used; the secret PLAY_SERVICE_ACCOUNT_JSON is not needed and can be deleted.")
    write_outputs({"kind": kind, "commit": commit, "version": version or "", "signing": signing, "auth": auth})
    return 0


def cmd_preflight_api(args):
    if args.listing:
        check_listing_request(os.environ.get("INPUT_MODE", ""), os.environ.get("INPUT_CONFIRM"))
    auth = choose_auth(
        os.environ.get("PLAY_WIF_PROVIDER"), os.environ.get("PLAY_SERVICE_ACCOUNT"), flag("HAS_PLAY_SERVICE_ACCOUNT_JSON")
    )
    if auth == "wif" and flag("HAS_PLAY_SERVICE_ACCOUNT_JSON"):
        print("::notice title=Unused key::Workload Identity Federation is used; the secret PLAY_SERVICE_ACCOUNT_JSON is not needed and can be deleted.")
    write_outputs({"auth": auth})
    return 0


# ---------------------------------------------------------------------------------------------
# Release notes ("What's new")
# ---------------------------------------------------------------------------------------------


def read_text(path):
    return path.read_text(encoding="utf-8").replace("\r\n", "\n").rstrip("\n")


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


def shorten(text, limit=NOTES_LIMIT):
    """Cuts a text to at most `limit` characters, at a line break if possible, ending with "…"."""
    if len(text) <= limit:
        return text
    cut = text[: limit - 1]
    if "\n" in cut:
        cut = cut[: cut.rindex("\n")]
    return cut.rstrip() + "…"


def select_notes(metadata_root, code, github_notes=None):
    """Returns (notes, source): notes maps a language to its text.

    1. fastlane/metadata/android/<language>/changelogs/<versionCode>.txt for every language that
       has one. A file over 500 characters is an error (check_texts.py of the store check says so
       in the pull request already).
    2. Otherwise the GitHub release notes of the tag, as plain text, for en-US, shortened to 500.
    3. Otherwise no notes.
    """
    notes = {}
    root = Path(metadata_root) if metadata_root else None
    if root and root.is_dir():
        for language in sorted(p for p in root.iterdir() if p.is_dir()):
            path = language / "changelogs" / f"{code}.txt"
            if path.is_file():
                text = read_text(path)
                if len(text) > NOTES_LIMIT:
                    raise Refusal(f"{path} has {len(text)} characters; Google Play takes at most {NOTES_LIMIT}.")
                if text:
                    notes[language.name] = text
    if notes:
        return notes, "changelog files"
    text = markdown_to_text(github_notes or "")
    if text:
        return {"en-US": shorten(text)}, "GitHub release notes"
    return {}, "none"


def cmd_notes(args):
    code = version_code(args.version)
    github_notes = Path(args.github_notes).read_text(encoding="utf-8") if args.github_notes and Path(args.github_notes).is_file() else ""
    notes, source = select_notes(args.metadata, code, github_notes)
    Path(args.out).write_text(json.dumps(notes, ensure_ascii=False, indent=2), encoding="utf-8")
    if notes:
        print(f"Release notes from {source} for: {', '.join(notes)}")
    else:
        print(f"::warning title=No release notes::Neither changelogs/{code}.txt nor GitHub release notes; the release has no \"What's new\".")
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
        if "changesNotSentForReview" in self.message:
            return "Run the workflow again with send_for_review switched on; this app does not accept changes held back from review."
        return ""


class Client:
    def __init__(self, token, package=PACKAGE, opener=None):
        self._token = token
        self._package = package
        self._open = opener or urllib.request.urlopen

    def call(self, method, path, query=None, body=None, data=None, content_type=None, upload=False, timeout=120):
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
                message = raw.decode("utf-8", "replace")[:500] or error.reason
            raise ApiError(error.code, message) from None
        return json.loads(raw) if raw else {}


class Edit:
    """An edit that is deleted on leaving unless it was committed."""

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
            except ApiError as error:
                print(f"::warning::Could not delete the edit: {error}")
        return False

    def call(self, method, path="", **kwargs):
        return self.client.call(method, f"edits/{self.id}/{path}".rstrip("/"), **kwargs)

    def commit(self, send_for_review):
        query = None if send_for_review else {"changesNotSentForReview": "true"}
        self.client.call("POST", f"edits/{self.id}:commit", query=query)
        self.committed = True


# ---------------------------------------------------------------------------------------------
# Output
# ---------------------------------------------------------------------------------------------


class Report:
    """Collects Markdown for the run summary and prints it as it goes."""

    def __init__(self):
        self.parts = []

    def add(self, text=""):
        print(text)
        self.parts.append(text)

    def write(self):
        path = os.environ.get("GITHUB_STEP_SUMMARY")
        if path:
            with open(path, "a", encoding="utf-8") as out:
                out.write("\n".join(self.parts) + "\n")


def cell(text):
    return str(text).replace("|", "\\|").replace("\n", " ")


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
    report.add(f"- Default language: {details.get('defaultLanguage', 'unknown')}")
    report.add(f"- Store listings: {', '.join(sorted(l.get('language', '?') for l in listings)) or 'none'}")
    codes = sorted(int(b.get("versionCode", 0)) for b in bundles)
    report.add(f"- Uploaded bundles (version codes): {', '.join(map(str, codes)) or 'none'}")
    report.add()
    report.add("### Tracks")
    report.add()
    for row in describe_tracks(tracks):
        report.add(row)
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
        raise Refusal(f"Google Play has no track '{track}'. Tracks of this app: {', '.join(sorted(n for n in names if n)) or 'none'}.")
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


def run_upload(client, report, aab, version, track, status, notes, dry_run, send_for_review):
    code = version_code(version)
    release = plan_release(version, status, notes)
    local_sha256 = sha256_of(aab)
    with Edit(client) as edit:
        tracks = edit.call("GET", "tracks").get("tracks", [])
        bundles = edit.call("GET", "bundles").get("bundles", [])
        check_against_play(code, track, tracks, bundles)
        report.add(f"## {'Dry run: would upload' if dry_run else 'Upload'} {version} (version code {code}) to {track}")
        report.add()
        report.add(f"- Bundle: `{Path(aab).name}`, SHA-256 `{local_sha256}`")
        report.add(f"- Release status: **{status}**" + (" (the release waits in the Play Console until you roll it out)" if status == "draft" else ""))
        report.add(f"- Sent for review on commit: {'yes' if send_for_review else 'no, the changes wait in the Play Console (Publishing overview)'}")
        report.add(f"- Release notes: {', '.join(sorted(notes)) or 'none'}")
        for language, text in sorted(notes.items()):
            report.add()
            report.add(f"<details><summary>What's new, {language} ({len(text)} characters)</summary>")
            report.add()
            report.add("```text")
            report.add(text)
            report.add("```")
            report.add("</details>")
        report.add()
        report.add("Track before:")
        report.add()
        for row in describe_tracks([t for t in tracks if t.get("track") == track]):
            report.add(row)
        if dry_run:
            report.add()
            report.add("Dry run: nothing was uploaded; the edit was deleted.")
            return 0
        with open(aab, "rb") as stream:
            data = stream.read()
        uploaded = edit.call("POST", "bundles", upload=True, query={"uploadType": "media"}, data=data, content_type="application/octet-stream", timeout=900)
        if int(uploaded.get("versionCode", -1)) != code:
            raise Refusal(f"Google Play read version code {uploaded.get('versionCode')} from the bundle, expected {code}. Nothing was committed.")
        if uploaded.get("sha256") and uploaded["sha256"].lower() != local_sha256:
            raise Refusal("Google Play received a bundle with another SHA-256 than the one built. Nothing was committed.")
        edit.call("PUT", f"tracks/{track}", body={"track": track, "releases": [release]})
        edit.commit(send_for_review)
    report.add()
    report.add(f"Committed: release {version} on track {track} with status {status}.")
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
                fields[field] = read_text(path)
        if fields:
            listings[language.name] = fields
    return listings


def compare_listings(repo, play):
    """One entry per language and field: (language, field, state, repo_text, play_text).

    state: "same", "changed", "new" (the language or field is not in Google Play yet),
    "only in Google Play" (the repository has no file; never touched), or "empty in the
    repository" (a file without text; never written, so that nothing is blanked by mistake).
    """
    entries = []
    for language in sorted(set(repo) | set(play)):
        mine = repo.get(language)
        theirs = play.get(language) or {}
        for field, _, _ in LISTING_FIELDS:
            live = (theirs.get(field) or "").replace("\r\n", "\n").rstrip("\n")
            if mine is None or field not in mine:
                if live:
                    entries.append((language, field, "only in Google Play", None, live))
                continue
            text = mine[field]
            if not text:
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
        if len(text) > limits[field]:
            raise Refusal(f"{language}/{field} has {len(text)} characters; Google Play takes at most {limits[field]}.")
        changes.setdefault(language, {})[field] = text
    return changes


def render_listing_diff(entries, images):
    lines = ["| Language | Field | State |", "|---|---|---|"]
    for language, field, state, _, _ in entries:
        lines.append(f"| {language} | {field} | {state} |")
    for language, field, state, text, live in entries:
        if state not in ("changed", "new"):
            continue
        diff = difflib.unified_diff(
            live.split("\n") if live else [],
            text.split("\n"),
            fromfile=f"Google Play {language}/{field}",
            tofile=f"repository {language}/{field}",
            lineterm="",
        )
        lines += ["", f"#### {language} / {field}", "", "````diff", *diff, "````"]
    if images:
        lines += ["", "#### Pictures in Google Play (not compared yet; the repository has none)", "", "| Language | " + " | ".join(IMAGE_TYPES) + " |", "|---|" + "---|" * len(IMAGE_TYPES)]
        for language in sorted(images):
            lines.append(f"| {language} | " + " | ".join(str(images[language].get(t, 0)) for t in IMAGE_TYPES) + " |")
    return lines


def run_listing(client, report, root, mode, send_for_review):
    repo = read_repo_listings(root)
    if not repo:
        raise Refusal(f"No store texts in {root}. They come with the store listing in fastlane/metadata/android (spec R5).")
    with Edit(client) as edit:
        play = {l["language"]: l for l in edit.call("GET", "listings").get("listings", []) if l.get("language")}
        images = {}
        for language in sorted(set(repo) | set(play)):
            if language not in play:
                continue
            images[language] = {t: len(edit.call("GET", f"listings/{language}/{t}").get("images") or []) for t in IMAGE_TYPES}
        entries = compare_listings(repo, play)
        changes = changes_to_apply(entries)
        report.add(f"## Store listing: repository against Google Play ({'apply' if mode == 'apply' else 'diff, nothing changed'})")
        report.add()
        for line in render_listing_diff(entries, images):
            report.add(line)
        report.add()
        if not changes:
            report.add("The texts in the repository and in Google Play are the same. Nothing to apply.")
            return 0
        if mode != "apply":
            report.add(f"{sum(len(f) for f in changes.values())} field(s) differ. Nothing was changed; run with mode apply to write them.")
            return 0
        for language, fields in sorted(changes.items()):
            if language in play:
                edit.call("PATCH", f"listings/{language}", body={"language": language, **fields})
            else:
                edit.call("PUT", f"listings/{language}", body={"language": language, **fields})
        edit.commit(send_for_review)
    report.add(f"Written and committed: {', '.join(f'{l} ({len(f)} field(s))' for l, f in sorted(changes.items()))}.")
    return 0


# ---------------------------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------------------------


def client_from_env():
    token = os.environ.get("PLAY_ACCESS_TOKEN", "")
    if not token:
        raise Refusal("No access token (PLAY_ACCESS_TOKEN). The authentication step did not run or gave no token.")
    return Client(token)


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
    upload.add_argument("--aab", required=True)
    upload.add_argument("--version", required=True)
    upload.add_argument("--track", required=True, choices=TRACKS)
    upload.add_argument("--status", required=True, choices=STATUSES)
    upload.add_argument("--notes", required=True)
    upload.add_argument("--dry-run", choices=("true", "false"), required=True)
    upload.add_argument("--send-for-review", choices=("true", "false"), required=True)
    listing = sub.add_parser("listing")
    listing.add_argument("--mode", required=True, choices=("diff", "apply"))
    listing.add_argument("--metadata", default="fastlane/metadata/android")
    listing.add_argument("--send-for-review", choices=("true", "false"), required=True)
    args = parser.parse_args(argv[1:])

    report = Report()
    try:
        if args.command == "preflight-bundle":
            return cmd_preflight_bundle(args)
        if args.command == "preflight-api":
            return cmd_preflight_api(args)
        if args.command == "notes":
            return cmd_notes(args)
        client = client_from_env()
        if args.command == "check":
            return run_check(client, report)
        if args.command == "upload":
            notes_map = json.loads(Path(args.notes).read_text(encoding="utf-8"))
            return run_upload(
                client, report, args.aab, args.version, args.track, args.status, notes_map,
                args.dry_run == "true", args.send_for_review == "true",
            )
        if args.command == "listing":
            return run_listing(client, report, args.metadata, args.mode, args.send_for_review == "true")
    except Refusal as refusal:
        print(f"::error::{refusal}")
        return 1
    except ApiError as error:
        hint = error.hint()
        print(f"::error::Google Play answered {error}" + (f" {hint}" if hint else ""))
        return 1
    finally:
        report.write()
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
