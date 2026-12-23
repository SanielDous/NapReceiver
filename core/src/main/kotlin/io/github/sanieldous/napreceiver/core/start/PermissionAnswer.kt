package io.github.sanieldous.napreceiver.core.start

/**
 * O8, N5a, issue #261 (7): whether Android answered a request for a permission without asking,
 * because it no longer asks after two refusals. Then only the app's page in Android's settings
 * helps, and the app opens it. A refusal in a prompt that was shown is an answer and opens nothing.
 *
 * Two signs, either one is enough:
 * - the stopwatch: the answer came sooner than anybody can read and tap a prompt;
 * - the rationale: Android says whether it would show a reason for the permission
 *   (`shouldShowRequestPermissionRationale`). That is false before the first request, true after
 *   one refusal, and false again once Android no longer asks. So the app asked before, and neither
 *   before nor after this request would Android show a reason: no prompt came. A second refusal in
 *   a prompt makes it false as well, but then it was true before the request.
 *
 * The rationale alone does not depend on the speed of the phone; the stopwatch stays for the
 * first request after an update, when the app does not know yet whether it asked before.
 */
public object PermissionAnswer {

    /** Sooner than this, no prompt was on the screen. */
    public const val NO_PROMPT_MS: Long = 400L

    /**
     * [refused]: the answer says the permission is still missing (an empty answer, a request that
     * Android cut off, is no refusal). [answeredAfterMs]: from the request to the answer.
     * [askedBefore]: the app asked for this permission before this request, on this installation.
     * [rationaleBefore] and [rationaleAfter]: what Android said about a reason just before the
     * request and once the answer came. [noPromptMs] at zero switches the stopwatch off (tests).
     */
    public fun androidNoLongerAsks(
        refused: Boolean,
        answeredAfterMs: Long,
        askedBefore: Boolean,
        rationaleBefore: Boolean,
        rationaleAfter: Boolean,
        noPromptMs: Long = NO_PROMPT_MS,
    ): Boolean {
        if (!refused) return false
        val answeredAtOnce = answeredAfterMs in 0 until noPromptMs
        val noReasonEitherSide = askedBefore && !rationaleBefore && !rationaleAfter
        return answeredAtOnce || noReasonEitherSide
    }
}
