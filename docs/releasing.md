# Releasing

NapReceiver is released by the workflow `.github/workflows/release.yml` with
[semantic-release](https://semantic-release.gitbook.io/). Background and decisions: spec
section 12.7 and issue #33.

## How it works

Pull requests are squash-merged, so their titles become the commits on `main`
(see [CONTRIBUTING.md](../CONTRIBUTING.md)). After every push to `main` the workflow:

1. Reads the commits since the last release tag and works out whether a new version is due.
2. If one is due, and only then: builds the `foss` release APK with that version, signs it with
   the release key and checks it (version, valid signature, not the debug key).
3. Tags the commit (`v0.4.1`), and creates a GitHub release with the release notes, the APK and
   its SHA-256 checksum.

Pushes without a release-relevant commit end after about half a minute and build nothing. The
debug build of every push to `main` stays in `ci.yml`.

| Pull request title | Next version | Release? |
|---|---|---|
| `fix: ...`, `perf: ...` | Patch: 0.4.1 → 0.4.2 | Yes |
| `feat: ...` | Minor: 0.4.1 → 0.5.0 | Yes |
| `feat!: ...` or `fix!: ...` | Major: 0.4.1 → 1.0.0 | Yes |
| `docs:`, `test:`, `ci:`, `build:`, `refactor:`, `chore:` | – | No |

Several commits since the last release give one release with the highest step. Use `fix:` and
`feat:` only for changes that reach the app; a fix of the pipeline is `ci:`. A revert of a
change that was already released is best titled `fix: ...`, so that it brings a release.

**Version numbers.** The versions start at 0.1.0 and stay at 0.x until a pull request with `!`
in its title declares the first stable version 1.0.0 (for example
`feat!: first stable release`). The `versionCode` is computed from the version (spec R3):
`major * 10000 + minor * 100 + patch`, so 0.4.1 → 401 and 1.4.2 → 10402. It only grows as long
as minor and patch stay below 100; the build fails rather than produce a smaller code.

**Release notes** are written in English from the pull request titles, grouped into Features,
Bug fixes, Performance and Reverts. They live in the GitHub release only. `CHANGELOG.md` is not
updated by the workflow, because that would need a commit of the pipeline on `main`.

**Builds without the pipeline** use the version 0.1.0 and stay unsigned (release) or use the
shared debug key (debug). The pipeline passes the version as `-PappVersion=1.4.2` and the key
through the environment variables `NAPRECEIVER_KEYSTORE_FILE`, `NAPRECEIVER_KEYSTORE_PASSWORD`,
`NAPRECEIVER_KEY_ALIAS` and `NAPRECEIVER_KEY_PASSWORD`. A release build never falls back to the
debug key.

## Safety: no release without the secrets

The release job checks first whether the four signing secrets are set and whether the base tag
exists. If either is missing it creates **no tag and no release**, writes a notice into the run
and ends green. So the workflow can stay on `main` until the owner sets it up.

## One-time set-up (owner)

### 1. Create the release key

On your own computer, not in the repository folder. `keytool` comes with every JDK.

```sh
keytool -genkeypair -v \
  -keystore napreceiver-release.jks -storetype PKCS12 \
  -alias napreceiver -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=NapReceiver"
```

`keytool` asks for a password. Use a long random one from a password manager. With PKCS12 the
key has the same password as the keystore.

Note the fingerprint of the certificate; F-Droid and users can compare it later:

```sh
keytool -list -v -keystore napreceiver-release.jks -alias napreceiver | grep SHA256
```

### 2. Back the key up

**If the key is lost, no update can be installed over an existing installation.** Every user
would have to uninstall the app and set it up again. If it leaks, someone else can publish
updates in your name.

- Store `napreceiver-release.jks` and its password in your password manager (as an attachment),
  and keep a second copy offline, for example on a USB stick in a drawer.
- Never commit the file. `.gitignore` excludes `*.jks` and `*.keystore` (except the debug key).
- Delete the Base64 file from step 3 once the secret is set.

### 3. Set the secrets

In GitHub: Settings → Secrets and variables → Actions → New repository secret.

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | The keystore file as Base64, on one line |
| `RELEASE_KEYSTORE_PASSWORD` | The password from step 1 |
| `RELEASE_KEY_ALIAS` | `napreceiver` |
| `RELEASE_KEY_PASSWORD` | The password from step 1 (the same, because of PKCS12) |

Base64 of the keystore:

```sh
base64 -w0 napreceiver-release.jks > napreceiver-release.jks.b64        # Linux
base64 -i napreceiver-release.jks -o napreceiver-release.jks.b64        # macOS
```

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\napreceiver-release.jks")) | Set-Content napreceiver-release.jks.b64   # Windows
```

With the GitHub CLI, which asks for the value instead of taking it from the command line:

```sh
gh secret set RELEASE_KEYSTORE_BASE64 < napreceiver-release.jks.b64
gh secret set RELEASE_KEYSTORE_PASSWORD
gh secret set RELEASE_KEY_ALIAS --body napreceiver
gh secret set RELEASE_KEY_PASSWORD
```

### 4. Test the key with a dry run

Actions → Release → Run workflow (branch `main`). The manual run makes a dry run: it shows the
next version and the release notes, builds the release APK with that version, signs it with the
key from the secrets and checks the signature. The signed APK is attached to the run for three
days, so you can install it on a phone. It creates no tag and no release.

Pull requests that change the release set-up run the same dry run, but never sign.

### 5. Set the base tag

semantic-release starts at 1.0.0 when there is no release tag. The tag `v0.0.0` on the first
commit makes it start at 0.1.0 instead. Without the tag the workflow releases nothing.

```sh
git fetch origin
git tag v0.0.0 "$(git rev-list --max-parents=0 origin/main)"
git push origin v0.0.0
```

The first release then lists every `feat` and `fix` merged so far. To start with an empty list
instead, put the tag on the current head of `main` (`git tag v0.0.0 origin/main`); then the next
`feat` or `fix` brings 0.1.0.

### What happens next

With the secrets and the tag in place, the next merge of a `feat`, `fix` or `perf` pull request
creates the first release 0.1.0: tag `v0.1.0`, a GitHub release with notes,
`NapReceiver-0.1.0-foss.apk` and its `.sha256` file. Merges of `docs`, `test` or `ci` pull
requests release nothing. The run of every push shows in its notices what it did and why.

## Not covered yet

- **Google Play (spec R4, R6, issue #33).** The App Bundle of the `play` variant is not built
  yet; its place is marked in the workflow. It needs the decision about the upload key for Play
  App Signing and comes with the Play workflows.
- **F-Droid.** F-Droid builds the app itself from the tag. Its build recipe will have to pass
  the version (`-PappVersion=…`, from the tag name), because the version is not written into
  `app/build.gradle.kts`. Whether F-Droid can publish our signed APK as a reproducible build has
  not been tried; that needs the same build tools on both sides. To check when the recipe is
  written.
- **Store texts and "What's new"** under `fastlane/metadata/android/` (spec R5) are not
  generated from the release notes.
