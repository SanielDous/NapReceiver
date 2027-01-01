# Counter-proof of the cases on the shipped APK (faults.txt, issue #417): R8 believes that playing the
# alarm tone does nothing and takes the calls out, as a wrong rule or a fault of R8 could. Nothing in the
# app fails or logs an error; only who listens notices. Only a job of the counter-proof builds with it.
-assumenosideeffects class android.media.Ringtone {
    public void play();
}
