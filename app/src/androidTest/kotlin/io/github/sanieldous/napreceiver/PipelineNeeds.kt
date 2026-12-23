package io.github.sanieldous.napreceiver

import android.os.Build
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue

/** The API level of the emulator in the pipeline (`ci.yml`, and the nightly run's binding lane). */
internal const val PIPELINE_API_LEVEL = 36

/**
 * What a test needs of the emulator, which the pipeline's emulator provides: there a missing
 * [condition] fails the test, so that the test cannot switch itself off unseen (issue #183; the
 * summary of the run fails on any skip not listed in `e2e/expected-skips.txt` as well). On other
 * emulators and on phones the test is skipped without it, as an assumption.
 */
internal fun assumeOnPhonesRequireOnThePipeline(what: String, condition: Boolean) {
    if (Build.VERSION.SDK_INT == PIPELINE_API_LEVEL) {
        assertTrue("the pipeline's emulator provides it: $what", condition)
    } else {
        assumeTrue(what, condition)
    }
}
