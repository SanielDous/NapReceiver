package io.github.sanieldous.napreceiver.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.core.view.WindowShape

/**
 * Issue #161: on a large window (a tablet, an unfolded foldable; [WindowShape.isLarge]) the
 * content stands in a centred column at most [WindowShape.FORM_COLUMN_DP] wide: the setup, the
 * pages of the camera assistant and the camera screen. Elsewhere, and on every phone in every
 * orientation, nothing changes: the content is measured and placed exactly as without it.
 */
internal fun Modifier.formColumn(): Modifier = this then CappedColumn(WindowShape.FORM_COLUMN_DP)

/**
 * Issue #161: like [formColumn], at most [WindowShape.READING_COLUMN_DP] wide: the settings, the
 * log, and the home screen in one column. Without [enabled] nothing changes, so that a layout can
 * switch it on and off without changing its structure.
 */
internal fun Modifier.readingColumn(enabled: Boolean = true): Modifier =
    this then CappedColumn(if (enabled) WindowShape.READING_COLUMN_DP else NO_CAP)

private const val NO_CAP = 0

private data class CappedColumn(val maxDp: Int) : ModifierNodeElement<CappedColumnNode>() {
    override fun create(): CappedColumnNode = CappedColumnNode(maxDp)

    override fun update(node: CappedColumnNode) {
        node.maxDp = maxDp
        node.invalidateMeasurement()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "cappedColumn"
        properties["maxDp"] = maxDp
    }
}

/**
 * Where the window is large and wider than the cap, the content gets exactly the width of the cap
 * and stands in the middle; the node itself takes the whole width, so that a background, a scroll
 * or a tap beside the column still belongs to the screen. Otherwise it passes the content through.
 */
private class CappedColumnNode(var maxDp: Int) :
    Modifier.Node(),
    LayoutModifierNode,
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode {

    private var large = false

    override fun onAttach() {
        readLarge()
    }

    override fun onObservedReadsChanged() {
        readLarge()
        invalidateMeasurement()
    }

    private fun readLarge() {
        observeReads { large = WindowShape.isLarge(currentValueOf(LocalConfiguration).smallestScreenWidthDp) }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val cap = maxDp.dp.roundToPx()
        if (!large || maxDp == NO_CAP || !constraints.hasBoundedWidth || constraints.maxWidth <= cap) {
            val placeable = measurable.measure(constraints)
            return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val placeable = measurable.measure(constraints.copy(minWidth = cap, maxWidth = cap))
        return layout(constraints.maxWidth, placeable.height) { placeable.placeRelative((constraints.maxWidth - cap) / 2, 0) }
    }
}
