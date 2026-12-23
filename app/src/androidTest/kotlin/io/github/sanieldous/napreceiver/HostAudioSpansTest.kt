package io.github.sanieldous.napreceiver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rule of [HostAudioSpans]: which driver errors make a failure the host's. Plain logic, no emulator needed. */
class HostAudioSpansTest {

    private val from = 100_000L
    private val to = 104_000L

    @Test
    fun soundInSilenceIsTheHostsWhenTheErrorsBeganBeforeTheSpanAndWentOnIntoIt() {
        val errors = listOf(from - 900, from - 800, from - 100, from + 50, from + 1_000)
        assertTrue(HostAudioSpans.explainsSoundInSilence(errors, from, to))
    }

    @Test
    fun soundInSilenceStaysTheAppsWhenTheErrorsBeganOnlyInsideTheSpan() {
        val errors = listOf(from + 200, from + 300, to - 10)
        assertFalse(HostAudioSpans.explainsSoundInSilence(errors, from, to))
    }

    @Test
    fun soundInSilenceStaysTheAppsWhenTheErrorsEndedBeforeTheSpan() {
        assertFalse(HostAudioSpans.explainsSoundInSilence(listOf(from - 500, from - 400), from, to))
    }

    @Test
    fun soundInSilenceStaysTheAppsWhenTheEarlierErrorsAreOlderThanTheLookback() {
        val errors = listOf(from - HostAudioSpans.LOOKBACK_MS - 1, from + 100)
        assertFalse(HostAudioSpans.explainsSoundInSilence(errors, from, to))
    }

    @Test
    fun soundInSilenceStaysTheAppsWithoutAnyError() {
        assertFalse(HostAudioSpans.explainsSoundInSilence(emptyList(), from, to))
    }

    @Test
    fun aMissedSoundIsTheHostsWithAnErrorInsideTheSpan() {
        assertTrue(HostAudioSpans.explainsMissedSound(listOf(from + 300), from, to))
        assertTrue(HostAudioSpans.explainsMissedSound(listOf(from - 300, to), from, to))
    }

    @Test
    fun aMissedSoundStaysTheAppsWithErrorsOnlyOutsideTheSpan() {
        assertFalse(HostAudioSpans.explainsMissedSound(listOf(from - 300, to + 1), from, to))
        assertFalse(HostAudioSpans.explainsMissedSound(emptyList(), from, to))
    }
}
