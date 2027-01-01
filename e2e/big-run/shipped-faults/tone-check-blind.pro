# Counter-proof of block 10, the tests with switches on a build with R8 (faults.txt, issue #423): R8
# believes that the alarm tone always plays and takes the question out. The check of the tone then never
# finds one that stopped. An alarm still sounds as ever, so nothing outside the app shows it; only a test
# that can stop the tone does. Only a job of the counter-proof builds with it.
-assumenosideeffects class android.media.Ringtone {
    public boolean isPlaying() return true;
}
