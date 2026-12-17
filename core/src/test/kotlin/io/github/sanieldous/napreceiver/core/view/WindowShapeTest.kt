package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowShapeTest {

    @Test
    fun `a phone upright and a phone in split screen have one column`() {
        assertFalse(WindowShape.homeTwoColumns(411f, 891f))
        assertFalse(WindowShape.homeTwoColumns(360f, 640f))
        // Upright in split screen: wider than high, but too narrow for two columns.
        assertFalse(WindowShape.homeTwoColumns(411f, 300f))
        assertFalse(WindowShape.homeTwoColumns(559f, 300f))
    }

    @Test
    fun `a phone in landscape has two columns, as before issue 161`() {
        assertTrue(WindowShape.homeTwoColumns(915f, 412f))
        assertTrue(WindowShape.homeTwoColumns(731f, 411f))
        assertTrue(WindowShape.homeTwoColumns(560f, 300f))
    }

    @Test
    fun `a tablet has two columns in landscape and one upright`() {
        assertTrue(WindowShape.homeTwoColumns(1280f, 800f))
        assertTrue(WindowShape.homeTwoColumns(1280f, 720f))
        // Issue #161: upright the picture gets the whole width instead of half of it.
        assertFalse(WindowShape.homeTwoColumns(800f, 1280f))
        assertFalse(WindowShape.homeTwoColumns(720f, 1280f))
        // A square window, an unfolded foldable upright.
        assertFalse(WindowShape.homeTwoColumns(700f, 700f))
        assertFalse(WindowShape.homeTwoColumns(673f, 841f))
        assertTrue(WindowShape.homeTwoColumns(841f, 673f))
    }

    @Test
    fun `a window is large from a smallest width of 600 dp on`() {
        assertFalse(WindowShape.isLarge(411))
        assertFalse(WindowShape.isLarge(599))
        assertTrue(WindowShape.isLarge(600))
        assertTrue(WindowShape.isLarge(800))
    }

    @Test
    fun `the level bar of the full screen keeps its size on a phone and grows on a tablet`() {
        // Phones, upright and in landscape: the 96 dp the bar always had.
        assertEquals(96f, WindowShape.fullScreenLevelDp(411f, 891f, 411))
        assertEquals(96f, WindowShape.fullScreenLevelDp(731f, 411f, 411))
        assertEquals(96f, WindowShape.fullScreenLevelDp(915f, 412f, 412))
        assertEquals(96f, WindowShape.fullScreenLevelDp(932f, 480f, 480))
        // A big phone at the smallest display size: its shorter side is up to about 530 dp, still 96.
        assertEquals(96f, WindowShape.fullScreenLevelDp(485f, 1050f, 485))
        assertEquals(96f, WindowShape.fullScreenLevelDp(1150f, 530f, 530))
        // Tablets: a fifth of the shorter side.
        assertEquals(144f, WindowShape.fullScreenLevelDp(1280f, 720f, 720))
        assertEquals(160f, WindowShape.fullScreenLevelDp(800f, 1280f, 800))
        // Never more than 200 dp.
        assertEquals(200f, WindowShape.fullScreenLevelDp(1920f, 1200f, 1200))
    }
}
