package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.start.BatteryWatch.Warning
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BatteryWatchTest {

    private val fiveMinutes = 300_000L
    private var now = 0L

    private fun watch(threshold: Int?) = BatteryWatch(threshold, fiveMinutes)

    /** One look every half minute, like the service does. */
    private fun BatteryWatch.look(percent: Int?, onCharger: Boolean = false): Warning? {
        now += 30_000
        return update(percent, onCharger, now)
    }

    @Test
    fun `it warns once when the level falls below the threshold`() {
        val watch = watch(15)
        assertNull(watch.look(40))
        assertNull(watch.look(15))
        assertEquals(Warning.LOW, watch.look(14))
        repeat(30) { assertNull(watch.look(14)) }
        assertNull(watch.look(10))
    }

    @Test
    fun `it warns again when the battery is nearly empty and then keeps repeating`() {
        val watch = watch(15)
        assertEquals(Warning.LOW, watch.look(12))
        assertEquals(Warning.NEARLY_EMPTY, watch.look(5))
        repeat(9) { assertNull(watch.look(4)) }
        assertEquals(Warning.NEARLY_EMPTY, watch.look(4))
        repeat(9) { assertNull(watch.look(3)) }
        assertEquals(Warning.NEARLY_EMPTY, watch.look(3))
    }

    @Test
    fun `a level just above nearly empty does not bring the weaker warning back`() {
        val watch = watch(15)
        assertEquals(Warning.NEARLY_EMPTY, watch.look(3))
        repeat(30) { assertNull(watch.look(8)) }
    }

    @Test
    fun `on the charger there is no warning, and unplugging warns again`() {
        val watch = watch(15)
        assertNull(watch.look(8, onCharger = true))
        assertEquals(Warning.LOW, watch.look(8))
        assertNull(watch.look(9, onCharger = true))
        assertEquals(Warning.LOW, watch.look(9))
    }

    @Test
    fun `plugging in ends the repeats of a nearly empty battery`() {
        val watch = watch(15)
        assertEquals(Warning.NEARLY_EMPTY, watch.look(4))
        repeat(30) { assertNull(watch.look(4, onCharger = true)) }
    }

    @Test
    fun `a level that hovers around the threshold does not warn again and again`() {
        val watch = watch(15)
        assertEquals(Warning.LOW, watch.look(14))
        assertNull(watch.look(15))
        assertNull(watch.look(14))
        assertNull(watch.look(17))
        assertNull(watch.look(14))
        assertNull(watch.look(18))
        assertEquals(Warning.LOW, watch.look(14))
    }

    @Test
    fun `switched off or without a known level it says nothing`() {
        assertNull(watch(null).look(1))
        assertNull(watch(15).look(null))
    }

    @Test
    fun `the lowest threshold still warns`() {
        val watch = watch(5)
        assertNull(watch.look(5))
        assertEquals(Warning.NEARLY_EMPTY, watch.look(4))
    }
}
