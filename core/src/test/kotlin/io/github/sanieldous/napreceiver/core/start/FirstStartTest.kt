package io.github.sanieldous.napreceiver.core.start

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirstStartTest {

    private val android17 = SetupSituation(localNetworkPermission = true)
    private val android16 = SetupSituation(localNetworkPermission = false)

    @Test
    fun `it opens by itself only for a new install`() {
        assertTrue(FirstStart.opensByItself(finished = false, hasCamera = false))
        assertFalse(FirstStart.opensByItself(finished = true, hasCamera = false))
        assertFalse(FirstStart.opensByItself(finished = false, hasCamera = true), "an install with a camera is not sent through it")
        assertFalse(FirstStart.opensByItself(finished = true, hasCamera = true))
    }

    @Test
    fun `the steps follow the order of the spec, the safety note first`() {
        assertEquals(
            listOf(
                SetupStep.SAFETY_NOTE,
                SetupStep.LOCAL_NETWORK,
                SetupStep.CAMERA,
                SetupStep.CONNECTION_TEST,
                SetupStep.NOTIFICATIONS,
                SetupStep.BATTERY,
                SetupStep.TEST_ALARM,
            ),
            FirstStart.steps(android17),
        )
        assertEquals(SetupStep.SAFETY_NOTE, FirstStart.first)
    }

    @Test
    fun `the local network step exists only where Android asks for it`() {
        assertTrue(SetupStep.LOCAL_NETWORK in FirstStart.steps(android17))
        assertFalse(SetupStep.LOCAL_NETWORK in FirstStart.steps(android16))
        assertEquals(SetupStep.CAMERA, FirstStart.next(SetupStep.SAFETY_NOTE, android16))
        assertEquals(SetupStep.LOCAL_NETWORK, FirstStart.next(SetupStep.SAFETY_NOTE, android17))
    }

    @Test
    fun `the connection test follows the camera, with or without one`() {
        assertEquals(SetupStep.CONNECTION_TEST, FirstStart.next(SetupStep.CAMERA, android17))
        assertEquals(SetupStep.CONNECTION_TEST, FirstStart.previous(SetupStep.NOTIFICATIONS, android17))
        assertEquals(SetupStep.CONNECTION_TEST, FirstStart.resume(SetupStep.CONNECTION_TEST, android16))
    }

    @Test
    fun `the test alarm is the last step and the safety note has nothing before it`() {
        assertNull(FirstStart.next(SetupStep.TEST_ALARM, android17))
        assertNull(FirstStart.previous(SetupStep.SAFETY_NOTE, android17))
        assertEquals(SetupStep.SAFETY_NOTE, FirstStart.previous(SetupStep.CAMERA, android16))
    }

    @Test
    fun `only the safety note cannot be skipped`() {
        assertEquals(listOf(SetupStep.SAFETY_NOTE), SetupStep.entries.filterNot { it.skippable })
    }

    @Test
    fun `a step that no longer applies goes on with the next one`() {
        assertEquals(SetupStep.CAMERA, FirstStart.resume(SetupStep.LOCAL_NETWORK, android16))
        assertEquals(SetupStep.BATTERY, FirstStart.resume(SetupStep.BATTERY, android16))
    }

    @Test
    fun `steps are counted among those that apply, and the total does not depend on the camera`() {
        assertEquals(6, FirstStart.steps(android16).size)
        assertEquals(7, FirstStart.steps(android17).size)
        assertEquals(1, FirstStart.number(SetupStep.SAFETY_NOTE, android16))
        assertEquals(2, FirstStart.number(SetupStep.CAMERA, android16))
        assertEquals(3, FirstStart.number(SetupStep.CONNECTION_TEST, android16))
        assertEquals(6, FirstStart.number(SetupStep.TEST_ALARM, android16))
        assertEquals(7, FirstStart.number(SetupStep.TEST_ALARM, android17))
    }

    /**
     * Issue #114: the step indicator counts the same list the pages walk through. Forward from the
     * safety note every page lights the next segment, back goes the same way, and the last page is
     * the last segment, on Android 17 (7 steps) as on Android 16 (6 steps).
     */
    @Test
    fun `the step indicator follows the pages forward and back on both Android versions`() {
        for (situation in listOf(android16, android17)) {
            val total = FirstStart.steps(situation).size
            val forward = generateSequence(FirstStart.first) { FirstStart.next(it, situation) }.toList()
            assertEquals(FirstStart.steps(situation), forward)
            assertEquals((1..total).toList(), forward.map { FirstStart.number(it, situation) })
            val back = generateSequence(forward.last()) { FirstStart.previous(it, situation) }.toList()
            assertEquals(forward.reversed(), back)
        }
    }
}
