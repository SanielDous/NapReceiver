package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.start.BatteryWatch.Warning
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BatteryWatchTest {

    @Test
    fun `it warns once when the level falls below the threshold`() {
        val watch = BatteryWatch(15)
        assertNull(watch.update(40, charging = false))
        assertNull(watch.update(15, charging = false))
        assertEquals(Warning.LOW, watch.update(14, charging = false))
        assertNull(watch.update(14, charging = false))
        assertNull(watch.update(10, charging = false))
    }

    @Test
    fun `it warns once more when the battery is nearly empty`() {
        val watch = BatteryWatch(15)
        assertEquals(Warning.LOW, watch.update(12, charging = false))
        assertEquals(Warning.NEARLY_EMPTY, watch.update(5, charging = false))
        assertNull(watch.update(4, charging = false))
        assertNull(watch.update(6, charging = false))
    }

    @Test
    fun `a start with a nearly empty battery warns once, with the stronger warning`() {
        val watch = BatteryWatch(15)
        assertEquals(Warning.NEARLY_EMPTY, watch.update(3, charging = false))
        assertNull(watch.update(8, charging = false))
    }

    @Test
    fun `on the charger there is no warning, and unplugging warns again`() {
        val watch = BatteryWatch(15)
        assertNull(watch.update(8, charging = true))
        assertEquals(Warning.LOW, watch.update(8, charging = false))
        assertNull(watch.update(9, charging = true))
        assertEquals(Warning.LOW, watch.update(9, charging = false))
    }

    @Test
    fun `a level that hovers around the threshold does not warn again and again`() {
        val watch = BatteryWatch(15)
        assertEquals(Warning.LOW, watch.update(14, charging = false))
        assertNull(watch.update(15, charging = false))
        assertNull(watch.update(14, charging = false))
        assertNull(watch.update(17, charging = false))
        assertNull(watch.update(14, charging = false))
        assertNull(watch.update(18, charging = false))
        assertEquals(Warning.LOW, watch.update(14, charging = false))
    }

    @Test
    fun `switched off or without a known level it says nothing`() {
        assertNull(BatteryWatch(null).update(1, charging = false))
        assertNull(BatteryWatch(15).update(null, charging = false))
    }

    @Test
    fun `the lowest threshold still warns`() {
        val watch = BatteryWatch(5)
        assertNull(watch.update(5, charging = false))
        assertEquals(Warning.NEARLY_EMPTY, watch.update(4, charging = false))
    }
}
