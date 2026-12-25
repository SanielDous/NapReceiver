package io.github.sanieldous.napreceiver

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

/**
 * [EarDelayProbeTest] once more, after the classes of the shard (e2e/big-run/plan.py lists it
 * last), on the same emulator. A file of its own, so that plan.py finds it among the big run's
 * classes and keeps it out of the shard of "all others".
 */
@RunWith(AndroidJUnit4::class)
class EarDelayProbeLastTest : EarDelayProbeTest()
