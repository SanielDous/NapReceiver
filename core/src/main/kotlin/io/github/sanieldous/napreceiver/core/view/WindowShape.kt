package io.github.sanieldous.napreceiver.core.view

import kotlin.math.min

/**
 * Issue #161: how the screens use the window they get, from a phone to a tablet. All sizes in dp.
 *
 * A window is large from a smallest width of 600 dp on (Android's "sw600dp": a tablet in either
 * orientation, an unfolded foldable). Only there do forms and lists stand in a centred column of
 * their own; a phone keeps its layouts in every orientation, also in landscape, where it is as wide
 * as a tablet upright.
 */
public object WindowShape {

    /** From this smallest width on a window is large. */
    public const val LARGE_SMALLEST_WIDTH_DP: Int = 600

    /**
     * The setup, the pages of the camera assistant and the camera screen stand in a column at most
     * this wide on a large window: their fields, buttons, lists and the step indicator.
     */
    public const val FORM_COLUMN_DP: Int = 600

    /**
     * The settings, the log, and the home screen in one column stand in a column at most this wide
     * on a large window: their lines stay readable and their switches near their titles.
     */
    public const val READING_COLUMN_DP: Int = 840

    /** The home screen has two columns in a window wider than high from this width on. */
    public const val TWO_COLUMNS_MIN_WIDTH_DP: Int = 560

    /**
     * The level bar of the full screen takes this share of the shorter side of the screen, at least
     * [FULL_LEVEL_MIN_DP] and at most [FULL_LEVEL_MAX_DP], but only on a large window: every other
     * window (every phone, also a big one at the smallest display size) keeps [FULL_LEVEL_MIN_DP].
     */
    public const val FULL_LEVEL_SHARE: Float = 0.2f
    public const val FULL_LEVEL_MIN_DP: Int = 96
    public const val FULL_LEVEL_MAX_DP: Int = 200

    /** Whether a window of this smallest width is large (a tablet, an unfolded foldable). */
    public fun isLarge(smallestWidthDp: Int): Boolean = smallestWidthDp >= LARGE_SMALLEST_WIDTH_DP

    /**
     * Whether the home screen has two columns in a window of [widthDp] (without the insets at the
     * sides) by [heightDp]: only where it is wider than high and wide enough for both. A tablet or a
     * phone upright has one column, also when it is 600 dp wide or more; a phone in landscape has two.
     */
    public fun homeTwoColumns(widthDp: Float, heightDp: Float): Boolean =
        widthDp > heightDp && widthDp >= TWO_COLUMNS_MIN_WIDTH_DP

    /**
     * How wide the level bar of the full screen is on a screen of [widthDp] by [heightDp], in a
     * window of the smallest width [smallestWidthDp].
     */
    public fun fullScreenLevelDp(widthDp: Float, heightDp: Float, smallestWidthDp: Int): Float =
        if (!isLarge(smallestWidthDp)) {
            FULL_LEVEL_MIN_DP.toFloat()
        } else {
            (min(widthDp, heightDp) * FULL_LEVEL_SHARE).coerceIn(FULL_LEVEL_MIN_DP.toFloat(), FULL_LEVEL_MAX_DP.toFloat())
        }
}
