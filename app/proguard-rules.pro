# The project's own rules for R8, which shrinks, optimises and obfuscates the release build of both
# variants (issue #417, spec R11). They come on top of proguard-android-optimize.txt and of the
# rules the libraries bring along (Media3 names the classes it loads by name, among them
# RtspMediaSource$Factory; Compose, AndroidX Startup, Lifecycle).
#
# Needs no rule, so none is here:
# - The activities, the service, the receivers and the providers: AAPT2 writes a rule for every
#   class the manifest names.
# - What the phone stores (cameras, settings, markers): plain preferences whose keys are string
#   constants, and values that are numbers, texts or the names of enum constants. R8 renames the
#   field of an enum constant, but never the text Enum.name() returns. The app has no serialised
#   object, no database and no Parcelable of its own.
# - The credentials: only classes of Android (Android Keystore, javax.crypto).
# - The app loads nothing by name, uses no reflection and has no native code of its own.
# The case update-to-minified of the big run (e2e/big-run/lifecycle.sh) proves the stored part on the
# APK as it ships: an update over the last release without R8.

# A stack trace of a release can be translated back with the mapping file of its build
# (docs/releasing.md, "Read a stack trace of a release").
-keepattributes SourceFile,LineNumberTable

# F43: after a crash the app keeps the first frame of its own code, and knows that frame by the
# app's package (CrashNote, CrashLine). R8 moves classes into other packages, and then no frame would
# ever be found. The packages keep their names; the classes in them are renamed.
-keeppackagenames io.github.sanieldous.napreceiver.**

# N4: the diagnostic log names the class of an error ("caused by SocketTimeoutException: ...", "file
# not written: ..."), and the connection test shows it to the user. Whoever reads a log that a user
# sent has to see which error it was; most lines hold no frame that a mapping file could translate.
# "allowaccessmodification": an exception that is visible only in its package may become public. Without
# it R8 could move the code that uses it to another package, and Android would refuse the access in the
# very moment of the error (.github/release/check_access.py looks for that in the finished code).
-keepnames,allowaccessmodification class * extends java.lang.Throwable
