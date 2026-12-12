# Security

## Supported versions

Only the latest release gets fixes. There is no release yet; until then, the code on `main` is
what counts.

## Reporting a vulnerability

Please do not open a public issue. Use GitHub's private reporting instead: on the
**Security** tab of this repository, choose **Report a vulnerability**. Only the maintainers can
see the report. English or German are both fine.

Please describe what you found, how to reproduce it, and which version or commit you used. Do
not include real camera addresses, user names or passwords; make up examples like
`rtsp://user:password@192.0.2.10:554/stream1`.

## What counts

A baby monitor that fails silently is a security problem, not only a bug. Examples:

- Credentials of a camera appear in the diagnostic log, in a notification, in the settings file
  or anywhere else outside the encrypted store.
- The app connects to anything other than the camera address the user entered and the
  user's own network (see "Permissions and network behaviour" in the [README](README.md)), or
  sends a password to a device outside that network.
- Another app, a notification listener or a media controller can mute or stop monitoring,
  or suppress or silence an alarm, without the user.
- A lost connection does not lead to an alarm, or the app claims to receive sound when it
  does not.
- Exported components or intents that let other apps start, stop or change monitoring.

Not in scope: that RTSP inside a home network is unencrypted (a known limit, see the
[safety notice](README.md#important-safety-notice)), weaknesses of a camera's own firmware, and
the limits listed under "When NapReceiver stays silent" in the README.

## Signing keys

The repository contains a debug keystore, [`app/debug.keystore`](app/debug.keystore), with the
well-known password `android`. It exists so that debug builds from the pipeline and from any
developer machine can be installed over each other. It is public and protects nothing: an APK
signed with it proves nothing about who built it. Debug builds also have their own application
id (`io.github.sanieldous.napreceiver.debug`).

The key for release builds is not in the repository and never will be. Once the app is
published, install it only from the channel named in the README. GitHub releases carry no app
file; an APK offered elsewhere under this name did not come from the project.
