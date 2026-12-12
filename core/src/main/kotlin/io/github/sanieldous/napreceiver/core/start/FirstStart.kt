package io.github.sanieldous.napreceiver.core.start

/** O8: the steps of the guided first start, in the order of the spec, one thing per screen. */
public enum class SetupStep {
    /** O13: read and acknowledged before anything else. */
    SAFETY_NOTE,

    /** N5a: only where Android has this permission (Android 17 and newer). */
    LOCAL_NETWORK,
    CAMERA,

    /**
     * Always counted, also without a camera: then it says so and offers to set one up. A step that
     * comes and goes made the total jump from "of 6" to "of 7" (issue #93).
     */
    CONNECTION_TEST,
    NOTIFICATIONS,
    BATTERY,
    TEST_ALARM,
    ;

    /**
     * Every step but the safety note can be skipped. What was skipped shows up again in the checks
     * before a start (F27 to F29, N5a), not as a reminder in between.
     */
    public val skippable: Boolean
        get() = this != SAFETY_NOTE
}

/** What decides which steps the guided first start has. */
public data class SetupSituation(
    /** N5a: Android asks for access to the local network (Android 17 and newer). */
    val localNetworkPermission: Boolean,
)

/** O8: which steps apply, and the way through them. */
public object FirstStart {

    /**
     * The guided first start opens by itself only while it was never finished and no camera is
     * stored. An install that already has a camera is not sent through it.
     */
    public fun opensByItself(finished: Boolean, hasCamera: Boolean): Boolean = !finished && !hasCamera

    public val first: SetupStep = SetupStep.SAFETY_NOTE

    public fun applies(step: SetupStep, situation: SetupSituation): Boolean = when (step) {
        SetupStep.LOCAL_NETWORK -> situation.localNetworkPermission
        else -> true
    }

    public fun steps(situation: SetupSituation): List<SetupStep> = SetupStep.entries.filter { applies(it, situation) }

    /** The step after [step], or null when the guided first start is done. */
    public fun next(step: SetupStep, situation: SetupSituation): SetupStep? =
        SetupStep.entries.drop(step.ordinal + 1).firstOrNull { applies(it, situation) }

    /** The step before [step], or null on the first one. */
    public fun previous(step: SetupStep, situation: SetupSituation): SetupStep? =
        SetupStep.entries.take(step.ordinal).lastOrNull { applies(it, situation) }

    /**
     * Where to go on with [step] after the situation changed, for example after a restart of the
     * app: the step itself if it still applies, otherwise the next one that does.
     */
    public fun resume(step: SetupStep, situation: SetupSituation): SetupStep =
        if (applies(step, situation)) step else next(step, situation) ?: SetupStep.entries.last()

    /** The place of [step] counted from 1, for "step 2 of 6". */
    public fun number(step: SetupStep, situation: SetupSituation): Int =
        steps(situation).indexOf(resume(step, situation)) + 1
}
