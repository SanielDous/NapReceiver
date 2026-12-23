package io.github.sanieldous.napreceiver.core.start

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PermissionAnswerTest {

    private fun noLongerAsks(
        refused: Boolean = true,
        answeredAfterMs: Long = SLOW_MS,
        askedBefore: Boolean = true,
        rationaleBefore: Boolean = false,
        rationaleAfter: Boolean = false,
        noPromptMs: Long = PermissionAnswer.NO_PROMPT_MS,
    ): Boolean = PermissionAnswer.androidNoLongerAsks(refused, answeredAfterMs, askedBefore, rationaleBefore, rationaleAfter, noPromptMs)

    @Test
    fun `a permission given opens nothing, however fast and whatever the rationale`() {
        assertFalse(noLongerAsks(refused = false, answeredAfterMs = 10))
        assertFalse(noLongerAsks(refused = false))
    }

    @Test
    fun `an answer at once without a prompt opens the settings, as before`() {
        assertTrue(noLongerAsks(answeredAfterMs = 50, askedBefore = false))
        assertTrue(noLongerAsks(answeredAfterMs = 399, askedBefore = false, rationaleBefore = true, rationaleAfter = true))
    }

    @Test
    fun `on a slow phone the rationale alone says that Android no longer asks`() {
        // Asked before, refused twice: Android neither asks nor would give a reason, both sides.
        assertTrue(noLongerAsks(answeredAfterMs = 1_500))
        assertTrue(noLongerAsks(answeredAfterMs = 30_000))
    }

    @Test
    fun `the first request is answered in a prompt, also when it is refused or dismissed`() {
        // Refused once in the prompt: Android would give a reason now.
        assertFalse(noLongerAsks(askedBefore = false, rationaleAfter = true))
        // Dismissed without an answer: no reason either side, but the app never asked before.
        assertFalse(noLongerAsks(askedBefore = false))
    }

    @Test
    fun `the second refusal in a prompt is an answer, not a reason to open the settings`() {
        // Before it Android would have given a reason, so it showed the prompt.
        assertFalse(noLongerAsks(rationaleBefore = true, rationaleAfter = false))
    }

    @Test
    fun `a first refusal after an earlier request is an answer`() {
        assertFalse(noLongerAsks(rationaleBefore = false, rationaleAfter = true))
    }

    @Test
    fun `a request that Android cut off opens nothing`() {
        assertFalse(noLongerAsks(refused = false, answeredAfterMs = 5))
    }

    @Test
    fun `the stopwatch can be switched off, the rationale still counts`() {
        assertFalse(noLongerAsks(answeredAfterMs = 0, askedBefore = false, noPromptMs = 0))
        assertTrue(noLongerAsks(answeredAfterMs = 0, noPromptMs = 0))
    }

    @Test
    fun `a clock that went backwards is no answer at once`() {
        assertFalse(noLongerAsks(answeredAfterMs = -1, askedBefore = false))
    }

    @Test
    fun `the limit itself is a prompt`() {
        assertFalse(noLongerAsks(answeredAfterMs = PermissionAnswer.NO_PROMPT_MS, askedBefore = false))
    }

    private companion object {
        const val SLOW_MS = 2_000L
    }
}
