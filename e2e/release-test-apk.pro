# Rules for the test APK of the release build with R8 (e2e/release-smoke.gradle, issue #417). The
# Android Gradle plugin runs it through R8 too, without shrinking, optimising or renaming, only to give
# it the app's new names. They never reach the app; its rules are in app/proguard-rules.pro.

# An annotation of Error Prone, in a library of the tests, names this class of the Java compiler.
-dontwarn javax.lang.model.element.Modifier
