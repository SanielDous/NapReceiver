package io.github.sanieldous.napreceiver

import android.util.Log
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import org.junit.Assert.fail
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Issue #264: the checks every screen of the walk-throughs and of [ScreenMatrixTest] gets. Each
 * [ScreenChecks.check] looks at what is on the screen at that moment and returns its findings as
 * lines that name the screen ([where]: screen, language, size, font) and the text or tag; nothing
 * fails there, so that one run lists every finding of a configuration ([ScreenFindings]).
 *
 * 1. **Cut off or overlapped text**, for every placed text of the unmerged tree (not the editable
 *    text of a field, which scrolls inside its field):
 *    - a line ends in an ellipsis, or the text is larger than its own box ([TextLayoutResult.hasVisualOverflow]),
 *      or a line is wider than the box;
 *    - a word is broken inside it across two lines (letters on both sides of the break, no
 *      hyphenation asked for, no address or number in the word);
 *    - its box is clipped: where it is drawn ([SemanticsNode.boundsInRoot], clipped by every
 *      clipping ancestor, and by the frame of the screen) is less than where it is laid out
 *      (`Rect(positionInRoot, size)`). In a scrolling container that only means "scroll": the
 *      container is scrolled from its top down until the text stands whole in view (step 2 below);
 *      outside of one it is a finding at once;
 *    - it is covered by a [Cover], a surface pinned above scrolling content (the bottom of the home
 *      screen): at rest, no line of a text in the scrolling content may stand half above, half
 *      behind it (that is how the safety note of the home screen looked in the store pictures,
 *      half a line above "Acknowledge alarm"); a text wholly behind it must come out whole above it
 *      by scrolling;
 *    - two texts of the same layer draw their lines over each other.
 * 2. **Mandatory parts** ([Must]): present (placed), and whole in view and uncovered at rest, with
 *    their first line at rest, or reachable whole by scrolling.
 * 3. **Touch targets** of at least 48 x 48 dp for every node of the merged tree with a click
 *    action (clickable, toggleable, selectable, fields). Measured as the larger of the node's own
 *    size and the size of its layout node with all its modifiers ([LayoutInfo.width]): Material's
 *    `minimumInteractiveComponentSize` enlarges the layout, not the semantics node, and Compose
 *    lets a tap land in that room ("touch bounds"); `SemanticsNode.touchBoundsInRoot` is not public.
 * 4. **A label for TalkBack** on every such node: a content description, a text, an edited value or a field's hint text.
 *
 * Every scroll position is put back afterwards.
 */
internal class ScreenChecks(private val compose: ComposeTestRule) {

    fun check(where: String, rules: ScreenRules = ScreenRules()): List<String> {
        val findings = mutableListOf<String>()
        fun add(kind: String, what: String) {
            findings += "$where: $kind: $what"
        }
        compose.waitForIdle()
        val rootsAtRest = roots()
        val skipMain = rules.dialogOnly && rootsAtRest.size > 1
        // A cover whose tag is gone would turn its checks off without a word (review of #320).
        val tags = rootsAtRest.flatMap { it.all() }.mapNotNullTo(mutableSetOf()) { tagOf(it) }
        for (cover in rules.covers) {
            for (tag in listOf(cover.tag, cover.behind)) {
                if (tag !in tags) add("check not possible", "$tag of the cover ${cover.tag} is not on the screen, so nothing can be checked against it")
            }
        }
        val scrolled = mutableMapOf<LayoutInfo, Float>()
        try {
            val pending = mutableListOf<Pending>()
            for (root in rootsAtRest) {
                val nodes = root.all()
                val frame = frameOf(root, nodes, rules.frameTag)
                if (skipMain && nodes.any { tagOf(it) == rules.frameTag }) continue
                atRest(root, nodes, frame, rules, pending, ::add)
            }
            rules.moreBelow?.let { cue -> moreBelow(cue, ::add) }
            mustsAtRest(rules, pending, ::add)
            reach(pending, rules, scrolled, ::add)
            for (root in mergedRoots()) {
                val nodes = root.all()
                if (skipMain && roots().size > 1 && nodes.any { tagOf(it) == rules.frameTag }) continue
                actions(nodes, ::add)
            }
        } finally {
            putBack(scrolled)
        }
        findings.forEach { Log.w(LOG_TAG, it) }
        return findings
    }

    /**
     * O13, F8: at rest, the cue that more is below stands exactly while the scrolling content has
     * more below what is in view.
     */
    private fun moreBelow(cue: MoreBelow, add: (String, String) -> Unit) {
        // Without its content or its scrolling the cue could not be checked; that is a finding,
        // not a check that passes (review of #320).
        val container = compose.onAllNodesWithTag(cue.content).fetchSemanticsNodes().firstOrNull() ?: run {
            add("check not possible", "${cue.content} is not on the screen, so whether more is below cannot be told")
            return
        }
        val range = container.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: run {
            add("check not possible", "${cue.content} does not scroll, so whether more is below cannot be told")
            return
        }
        val more = range.value() < range.maxValue() - SLACK_PX
        val shown = compose.onAllNodesWithTag(cue.tag).fetchSemanticsNodes().isNotEmpty()
        Log.i(LOG_TAG, "more below: ${range.maxValue() - range.value()} px, cue ${if (shown) "shown" else "not shown"}")
        if (more && !shown) add("no cue that more is below", "${cue.content} has ${range.maxValue() - range.value()} px more below, but no ${cue.tag}")
        if (!more && shown) add("cue without more below", "${cue.tag} stands, but ${cue.content} has nothing more below")
    }

    // ---- 1. Texts at rest ----

    private fun atRest(
        root: SemanticsNode,
        nodes: List<SemanticsNode>,
        frame: Rect,
        rules: ScreenRules,
        pending: MutableList<Pending>,
        add: (String, String) -> Unit,
    ) {
        val covers = rules.covers.mapNotNull { cover ->
            val surface = nodes.firstOrNull { tagOf(it) == cover.tag && placed(it) } ?: return@mapNotNull null
            val behind = nodes.firstOrNull { tagOf(it) == cover.behind && placed(it) } ?: return@mapNotNull null
            val rect = surface.boundsInRoot.intersectOrEmpty(frame)
            if (rect.isEmpty) null else PlacedCover(cover, rect, behind.layoutInfo)
        }
        val cueShown = rules.moreBelow?.let { cue -> nodes.any { tagOf(it) == cue.tag && placed(it) } } == true
        val texts = nodes.filter { isText(it) && placed(it) }
        val shown = mutableListOf<Pair<SemanticsNode, List<Rect>>>()
        for (node in texts) {
            val layout = layoutOf(node) ?: continue
            val text = textOf(node, layout)
            if (text.isBlank()) continue
            val name = describe(node, text)
            // A text placed without room shows nothing to judge: said in the log, and a finding
            // where the text is one the screen must show (review of #320).
            if (node.size.width == 0 || node.size.height == 0) {
                Log.i(LOG_TAG, "not looked at: $name is placed without room, ${node.size}")
                if (mandatory(node, rules)) add("cut off", "$name, which the screen must show, is placed without room: ${node.size}")
                continue
            }
            layoutFindings(node, layout, name, rules, add)
            val outer = unclipped(node)
            val visible = node.boundsInRoot.intersectOrEmpty(frame)
            val lines = lineRects(node, layout)
            val cover = covers.firstOrNull { inside(node, it.behind) }
            val coveredLines = cover?.let { c -> lines.indices.filter { overlapShare(lines[it], c.rect) > LINE_SHARE } }.orEmpty()
            // Where the cue that more is below stands, a line at the fold is what it points at.
            cover?.takeIf { !cueShown }?.let { c ->
                for (line in lines.indices) {
                    if (cutBy(lines[line], c.rect)) {
                        add("cut off by ${c.cover.tag}", "line ${line + 1} of $name stands half behind it at rest (${dp(node, lines[line])} behind ${dp(node, c.rect)})")
                    }
                }
            }
            val whole = !visible.isEmpty && same(visible, outer)
            if (whole && coveredLines.isEmpty()) {
                shown += node to lines.map { it.intersectOrEmpty(visible) }.filter { !it.isEmpty }
                continue
            }
            if (coveredLines.size < lines.size && !visible.isEmpty) {
                // Partly in view: compared with the others for what is in view.
                shown += node to lines.filterIndexed { i, _ -> i !in coveredLines }.map { it.intersectOrEmpty(visible) }.filter { !it.isEmpty }
            }
            val container = scrollAncestor(node)
            if (container == null) {
                add("clipped", "$name is laid out at ${dp(node, outer)} but drawn only at ${dp(node, visible)}, with nothing to scroll")
            } else {
                pending += Pending(node.layoutInfo, root.layoutInfo, container.layoutInfo, cover?.cover, name)
            }
        }
        overlaps(shown, covers, add)
    }

    private fun layoutFindings(node: SemanticsNode, reported: TextLayoutResult, name: String, rules: ScreenRules, add: (String, String) -> Unit) {
        // The layout a text reports is its last measurement, which may be one of its intrinsic
        // sizes rather than the one drawn (run 51301180210: "Mute" 122 px wide in a box of 52 px,
        // the box of a measurement of the buttons, not the button). Such a text is measured again
        // in the box it is drawn in, and judged by that; it is never passed over (review of #320).
        val box = node.size
        val drawn = abs(reported.size.width - box.width) <= SLACK_PX && abs(reported.size.height - box.height) <= SLACK_PX
        val layout = if (drawn) {
            reported
        } else {
            val again = measureAgain(reported, box)
            Log.i(LOG_TAG, "measured again: $name reports a layout of ${reported.size}, drawn in $box${if (again == null) "; it could not be measured again" else ", ${again.lineCount} lines"}")
            if (again == null) {
                if (mandatory(node, rules)) add("not judged", "$name, which the screen must show, reports a layout of ${reported.size} and is drawn in $box; it could not be measured again")
                return
            }
            again
        }
        val ellipsized = (0 until layout.lineCount).filter { layout.isLineEllipsized(it) }
        val preview = (sequenceOf(node) + ancestors(node)).any { tagOf(it)?.let(PREVIEW::matches) == true }
        if (ellipsized.isNotEmpty()) {
            if (preview && ellipsized == listOf(PREVIEW_LINES - 1) && layout.lineCount == PREVIEW_LINES) {
                Log.i(LOG_TAG, "allowed: $name ends in an ellipsis in line $PREVIEW_LINES (S3)")
            } else {
                add("cut off", "$name ends in an ellipsis in line ${ellipsized.first() + 1}")
            }
            // On Android 13 a line ending in "…" reports itself wider than its box (run 51431681826:
            // 215 px in 210 px). The ellipsis is the finding, or allowed; only the height is judged.
            val bottom = layout.getLineBottom(layout.lineCount - 1)
            if (bottom > box.height + SLACK_PX) add("cut off", "$name does not fit its box: ${layout.lineCount} lines, ${bottom.toInt()} px high in $box")
        } else if (layout.hasVisualOverflow && overflows(layout, box)) {
            add("cut off", "$name does not fit its box: ${layout.lineCount} lines, ${layout.getLineBottom(layout.lineCount - 1).toInt()} px high, ${linesRight(layout).toInt()} px wide in $box")
        }
        for (line in 0 until layout.lineCount) {
            if (line in ellipsized) continue
            val first = layout.getLineStart(line)
            val last = layout.getLineEnd(line, visibleEnd = true) - 1
            if (last < first) continue
            val width = layout.getBoundingBox(last).right - layout.getBoundingBox(first).left
            if (abs(width) > box.width + SLACK_PX) add("cut off", "line ${line + 1} of $name is ${abs(width).toInt()} px wide in a box of ${box.width} px")
        }
        if (tagOf(node) in rules.technicalTags || ancestors(node).any { tagOf(it) in rules.technicalTags }) return
        if (layout.layoutInput.style.hyphens == Hyphens.Auto) return
        val all = layout.layoutInput.text.text
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            if (end <= 0 || end >= all.length) continue
            if (!all[end - 1].isLetter() || !all[end].isLetter()) continue
            val word = wordAround(all, end)
            if (word.any { it.isDigit() || it in ADDRESS_CHARS }) continue
            add("word broken", "\"$word\" of $name is broken across lines ${line + 1} and ${line + 2}")
        }
    }

    /** Lines of different texts of the same layer that stand on each other. */
    private fun overlaps(shown: List<Pair<SemanticsNode, List<Rect>>>, covers: List<PlacedCover>, add: (String, String) -> Unit) {
        fun layer(node: SemanticsNode) = covers.indexOfFirst { inside(node, it.behind) }
        for (i in shown.indices) {
            for (j in i + 1 until shown.size) {
                val (a, linesA) = shown[i]
                val (b, linesB) = shown[j]
                if (layer(a) != layer(b) || related(a, b)) continue
                val hit = linesA.any { la -> linesB.any { lb -> overlapping(la, lb) } }
                if (hit) add("overlapped", "${describe(a)} and ${describe(b)} draw over each other at ${dp(a, unclipped(a))} and ${dp(b, unclipped(b))}")
            }
        }
    }

    // ---- 2. Mandatory parts ----

    private fun mustsAtRest(rules: ScreenRules, pending: MutableList<Pending>, add: (String, String) -> Unit) {
        for (must in rules.musts) {
            val found = roots().flatMap { root -> root.all().filter { must.matcher.matches(it) && placed(it) }.map { root to it } }
            if (found.isEmpty()) {
                add("missing", "${must.name} is not on the screen")
                continue
            }
            val targets = if (must.eachText) {
                found.flatMap { (root, node) -> node.all().filter { isText(it) && placed(it) }.map { root to it } }
            } else {
                found
            }
            for ((root, node) in targets) {
                val nodes = root.all()
                val frame = frameOf(root, nodes, rules.frameTag)
                val outer = unclipped(node)
                val visible = node.boundsInRoot.intersectOrEmpty(frame)
                val cover = rules.covers.firstOrNull { c -> nodes.any { tagOf(it) == c.behind && inside(node, it.layoutInfo) } }
                val coverRect = cover?.let { c -> nodes.firstOrNull { tagOf(it) == c.tag }?.boundsInRoot?.intersectOrEmpty(frame) }
                val covered = coverRect != null && !coverRect.isEmpty && overlapShare(outer, coverRect) > 0f
                val name = "${must.name} (${describe(node)})"
                when (must.room) {
                    Room.WHOLE_AT_REST -> if (visible.isEmpty || !same(visible, outer) || covered) {
                        add("mandatory not whole in view", "$name is laid out at ${dp(node, outer)}, in view ${dp(node, visible)}${if (covered) ", covered by ${cover?.tag}" else ""}")
                    }
                    Room.FIRST_LINE_AT_REST -> {
                        val layout = if (isText(node)) layoutOf(node) else null
                        val first = layout?.let { lineRects(node, it).firstOrNull() } ?: outer
                        val firstCovered = coverRect != null && !coverRect.isEmpty && overlapShare(first, coverRect) > 0f
                        if (visible.isEmpty || !holds(visible, first) || firstCovered) {
                            add("mandatory not in view", "the first line of $name is at ${dp(node, first)}, in view ${dp(node, visible)}${if (firstCovered) ", covered by ${cover?.tag}" else ""}")
                        }
                        if (!same(visible, outer) || covered) markMust(node, root, cover, name, pending)
                    }
                    Room.REACHABLE -> {
                        // Issue #264: how much of a part reached by scrolling stands in view at rest,
                        // in whole lines, for the report (nothing on the screen says more follows).
                        if (covered && coverRect != null) {
                            val layout = if (isText(node)) layoutOf(node) else null
                            val lines = layout?.let { lineRects(node, it) }.orEmpty()
                            val inView = lines.count { holds(visible, it) && overlapShare(it, coverRect) <= 0f }
                            Log.i(LOG_TAG, "at rest: ${must.name}: $inView of ${lines.size} lines in view above ${cover?.tag} at ${dp(node, coverRect)}; laid out at ${dp(node, outer)}")
                            // Finding 1 of issue #264: behind what stays at the bottom, wholly or in
                            // part, and nothing says that more is below.
                            val cueShown = rules.moreBelow?.let { cue -> nodes.any { tagOf(it) == cue.tag && placed(it) } } == true
                            if (rules.moreBelow != null && !cueShown && inView < lines.size) {
                                add("mandatory behind ${cover?.tag}", "$inView of ${lines.size} lines of $name stand in view at rest, the rest behind ${cover?.tag} at ${dp(node, coverRect)}, and nothing says that more is below")
                            }
                        }
                        if (visible.isEmpty || !same(visible, outer) || covered) markMust(node, root, cover, name, pending)
                    }
                }
            }
        }
    }

    private fun markMust(node: SemanticsNode, root: SemanticsNode, cover: Cover?, name: String, pending: MutableList<Pending>) {
        val existing = pending.firstOrNull { it.node === node.layoutInfo }
        if (existing != null) {
            existing.must = name
            return
        }
        val container = scrollAncestor(node)
        if (container == null) {
            pending += Pending(node.layoutInfo, root.layoutInfo, null, cover, name, must = name)
        } else {
            pending += Pending(node.layoutInfo, root.layoutInfo, container.layoutInfo, cover, name, must = name)
        }
    }

    // ---- Scrolling into view ----

    /**
     * Brings each pending part into view: a vertical container is scrolled to its top and then down,
     * each time so that the first part not yet seen whole stands at the top of what is in view (above
     * a cover, for a part behind one). A part higher than that room counts as seen. Other containers
     * (sideways, drawn from the bottom up) use [performScrollTo] per part.
     */
    private fun reach(pending: List<Pending>, rules: ScreenRules, scrolled: MutableMap<LayoutInfo, Float>, add: (String, String) -> Unit) {
        for (alone in pending.filter { it.container == null }) {
            add(if (alone.must != null) "mandatory not reachable" else "clipped", "${alone.must ?: alone.name} cannot be scrolled into view")
        }
        for ((container, parts) in pending.filter { it.container != null }.groupBy { it.container!! }) {
            val node = find(container) ?: continue
            val axis = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            val open = if (axis != null && !axis.reverseScrolling) sweep(container, axis.value(), parts, rules, scrolled) else oneByOne(parts, rules)
            for (part in open) {
                add(
                    if (part.must != null) "mandatory not reachable" else "clipped",
                    "${part.must ?: part.name} cannot be brought whole into view by scrolling${part.seen?.let { ", at best $it" } ?: ""}",
                )
            }
        }
    }

    private fun sweep(container: LayoutInfo, start: Float, parts: List<Pending>, rules: ScreenRules, scrolled: MutableMap<LayoutInfo, Float>): List<Pending> {
        if (container !in scrolled) scrolled[container] = start
        scrollBy(container, -FAR)
        val open = parts.toMutableList()
        var steps = 0
        repeat(MAX_STEPS) {
            steps++
            val step = view(container, rules) ?: return open.also { explain(it, null, "sweep ended with no view", steps) }
            open.removeAll { part -> seenWhole(part, step) }
            if (open.isEmpty()) return open
            val next = open.mapNotNull { part -> step.nodes[part.node]?.let { unclipped(it).top - step.top(part) } }
                .filter { it > SLACK_PX }
                .minOrNull() ?: return open.also { explain(it, step, "sweep ended with nothing more below the top", steps) }
            val before = axisValue(container)
            scrollBy(container, next)
            if (abs(axisValue(container) - before) < 0.5f) return open.also { explain(it, view(container, rules), "sweep ended at the end of the scrolling", steps) }
        }
        return open.also { explain(it, view(container, rules), "sweep ended after $MAX_STEPS steps", steps) }
    }

    /** Why scrolling left [open] parts unseen: where each stands against the room, in px. */
    private fun explain(open: List<Pending>, step: Step?, why: String, steps: Int) {
        if (open.isEmpty()) return
        Log.i(LOG_TAG, "unseen: $why after $steps steps, ${open.size} parts open, room ${step?.room}")
        for (part in open.take(EXPLAINED_PARTS)) {
            val node = step?.nodes?.get(part.node)
            val tagged = node?.let { n -> (sequenceOf(n) + ancestors(n)).firstOrNull { tagOf(it) != null } }
            Log.i(LOG_TAG, "  open: ${part.name}: laid out ${node?.let { unclipped(it) }}, drawn ${node?.boundsInRoot}, room ${step?.let { Rect(it.room.left, it.top(part), it.room.right, it.bottom(part)) }}, in ${tagged?.let { tagOf(it) }} laid out ${tagged?.let { unclipped(it) }}")
        }
    }

    private fun oneByOne(parts: List<Pending>, rules: ScreenRules): List<Pending> = parts.filter { part ->
        val scrolled = runCatching { compose.onNode(matching(part.node), useUnmergedTree = true).performScrollTo() }
        compose.waitForIdle()
        val step = part.container?.let { view(it, rules) }
        if (step == null) {
            explain(listOf(part), null, "scrolled to one by one, without a view of its container", 1)
            return@filter true
        }
        (!seenWhole(part, step)).also { open ->
            if (open) {
                val container = step.nodes[part.container]
                val how = scrolled.exceptionOrNull()?.let { "scrolled to one by one, which failed: ${it.javaClass.simpleName}" } ?: "scrolled to one by one"
                explain(listOf(part), step, "$how in ${container?.let { tagOf(it) ?: it.config.joinToString(limit = 3) { (key, _) -> key.name } }} at ${container?.let { unclipped(it) }}", 1)
            }
        }
    }

    /** What a container shows now: its room, the covers over it, and the nodes of its root. */
    private inner class Step(val room: Rect, val covers: Map<Cover, Rect>, val nodes: Map<LayoutInfo, SemanticsNode>) {
        fun top(part: Pending) = room.top
        fun bottom(part: Pending): Float = part.cover?.let { covers[it] }?.top?.coerceAtMost(room.bottom) ?: room.bottom
    }

    private fun view(container: LayoutInfo, rules: ScreenRules): Step? {
        val root = roots().firstOrNull { r -> r.all().any { it.layoutInfo === container } } ?: return null
        val nodes = root.all()
        val frame = frameOf(root, nodes, rules.frameTag)
        val box = nodes.first { it.layoutInfo === container }
        val room = box.boundsInRoot.intersectOrEmpty(frame)
        val covers = rules.covers.mapNotNull { c ->
            nodes.firstOrNull { tagOf(it) == c.tag && placed(it) }?.let { c to it.boundsInRoot.intersectOrEmpty(frame) }
        }.filter { !it.second.isEmpty }.toMap()
        return Step(room, covers, nodes.associateBy { it.layoutInfo })
    }

    private fun seenWhole(part: Pending, step: Step): Boolean {
        val node = step.nodes[part.node] ?: return false
        val outer = unclipped(node)
        val top = step.top(part)
        val bottom = step.bottom(part)
        val room = Rect(step.room.left, top, step.room.right, bottom)
        part.seen = dp(node, node.boundsInRoot.intersectOrEmpty(room))
        // Higher than the room it has: it can only be read a part at a time, which is all scrolling gives.
        if (outer.height > room.height + SLACK_PX) return true
        val drawn = node.boundsInRoot.intersectOrEmpty(room)
        return !drawn.isEmpty && same(drawn, outer)
    }

    private fun putBack(scrolled: Map<LayoutInfo, Float>) {
        for ((container, value) in scrolled) {
            runCatching { scrollBy(container, value - axisValue(container)) }
        }
    }

    private fun axisValue(container: LayoutInfo): Float =
        find(container)?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke() ?: 0f

    private fun scrollBy(container: LayoutInfo, pixels: Float) {
        compose.onNode(matching(container), useUnmergedTree = true).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, pixels) }
        compose.waitForIdle()
    }

    // ---- 3. and 4. What can be tapped ----

    private fun actions(nodes: List<SemanticsNode>, add: (String, String) -> Unit) {
        for (node in nodes) {
            if (SemanticsActions.OnClick !in node.config || !placed(node)) continue
            val density = node.layoutInfo.density.density
            val width = max(node.size.width, node.layoutInfo.width) / density
            val height = max(node.size.height, node.layoutInfo.height) / density
            // One device pixel less is rounding, never more: 48 dp at the density of a simulated
            // window is no whole number of pixels (run 51290904635: the back arrow of the setup,
            // 48 dp, drawn at 0.44 px per dp in 21 px, 47.3 dp; rows of 48 dp at 2 px per dp in
            // 95 px, 47.5 dp).
            val slack = max(DP_SLACK, TOUCH_SLACK_PX / density)
            if (width < MIN_TOUCH_DP - slack || height < MIN_TOUCH_DP - slack) {
                add("touch target", "${describe(node)} is ${"%.1f".format(width)} x ${"%.1f".format(height)} dp, less than $MIN_TOUCH_DP x $MIN_TOUCH_DP dp")
            }
            val described = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.isNotBlank() }
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.isNotBlank() }
            val value = node.config.getOrNull(SemanticsProperties.EditableText)?.text?.isNotBlank() == true
            // A field whose label stands above it has its name as hint text (PR 331), which
            // Android hands to TalkBack as the field's hint, empty or not. Only a field's: TalkBack
            // does not read the hint of anything else.
            val hint = SemanticsProperties.EditableText in node.config &&
                node.config.getOrNull(SemanticsProperties.HintText)?.isNotBlank() == true
            if (!described && !texts && !value && !hint) add("no label", "${describe(node)} can be tapped but has no words for TalkBack")
        }
    }

    // ---- Helpers ----

    private fun roots(): List<SemanticsNode> = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()

    private fun mergedRoots(): List<SemanticsNode> = compose.onAllNodes(isRoot()).fetchSemanticsNodes()

    private fun find(info: LayoutInfo): SemanticsNode? =
        roots().firstNotNullOfOrNull { root -> root.all().firstOrNull { it.layoutInfo === info } }

    private fun matching(info: LayoutInfo) = SemanticsMatcher("the node checked") { it.layoutInfo === info }

    /** The frame of the screen under test in this root; a dialog's own window is its frame. */
    private fun frameOf(root: SemanticsNode, nodes: List<SemanticsNode>, tag: String): Rect =
        nodes.firstOrNull { tagOf(it) == tag }?.let { unclipped(it) } ?: unclipped(root)

    /**
     * What scrolls [node] into view. Not a text field: a field scrolls only the text typed into it,
     * sideways, never its label, which stands in its border above it. Taken as the container, the
     * field made a label in the border look cut whenever the field was below the fold (screens block
     * of run 51514408221: "Stream-Adresse (RTSP)" at font 1.3 on the small phone, in seven languages).
     */
    private fun scrollAncestor(node: SemanticsNode): SemanticsNode? =
        ancestors(node).firstOrNull { SemanticsActions.ScrollBy in it.config && SemanticsProperties.EditableText !in it.config }

    private fun inside(node: SemanticsNode, ancestor: LayoutInfo): Boolean = ancestors(node).any { it.layoutInfo === ancestor }

    private fun related(a: SemanticsNode, b: SemanticsNode): Boolean = inside(a, b.layoutInfo) || inside(b, a.layoutInfo)

    private fun lineRects(node: SemanticsNode, layout: TextLayoutResult): List<Rect> {
        val outer = unclipped(node)
        // Where the text's semantics node is larger than its text (a modifier between them), the
        // text is taken to stand in its middle.
        val dx = ((node.size.width - layout.size.width) / 2f).coerceAtLeast(0f)
        val dy = ((node.size.height - layout.size.height) / 2f).coerceAtLeast(0f)
        return (0 until layout.lineCount).map { line ->
            val left = (outer.left + dx + min(layout.getLineLeft(line), layout.getLineRight(line))).coerceIn(outer.left, outer.right)
            val right = (outer.left + dx + max(layout.getLineLeft(line), layout.getLineRight(line))).coerceIn(outer.left, outer.right)
            Rect(left, outer.top + dy + layout.getLineTop(line), right, outer.top + dy + layout.getLineBottom(line))
        }
    }

    private fun describe(node: SemanticsNode, text: String? = null): String {
        val words = text ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
        val tag = tagOf(node) ?: ancestors(node).firstNotNullOfOrNull { tagOf(it) }?.let { "in $it" }
        val quoted = words?.takeIf { it.isNotBlank() }?.let { "\"${if (it.length > EXCERPT) it.take(EXCERPT) + "…" else it}\"" }
        return listOfNotNull(quoted, tag?.let { "[$it]" }).joinToString(" ").ifEmpty { "a node without words or tag" }
    }

    private fun dp(node: SemanticsNode, rect: Rect): String {
        val d = node.layoutInfo.density.density
        if (rect.isEmpty) return "nothing"
        return "(${(rect.left / d).toInt()}, ${(rect.top / d).toInt()})–(${(rect.right / d).toInt()}, ${(rect.bottom / d).toInt()}) dp"
    }

    /** Where the parts that were scrolled into view or not stand, by their layout nodes. */
    private class Pending(
        val node: LayoutInfo,
        val root: LayoutInfo,
        val container: LayoutInfo?,
        val cover: Cover?,
        val name: String,
        var must: String? = null,
        var seen: String? = null,
    )

    private class PlacedCover(val cover: Cover, val rect: Rect, val behind: LayoutInfo)

    companion object {
        const val LOG_TAG = "ScreenChecks"
        const val MIN_TOUCH_DP = 48f
        const val DP_SLACK = 0.5f
        /**
         * A touch target may fall short of 48 dp by exactly one device pixel, never more: that is
         * the rounding of 48 dp to whole pixels. At the simulated density of a large window it is
         * visible in dp (setup_back in the low window at 0.44 px per dp: 21.3 px drawn as 21 px,
         * 47.3 dp); no phone has such a density, and on a real one the button is 96 px or more.
         * Decided by the coordinator of issue #264 as rounding, not a small button; narrower than
         * the 1.5 px allowed before.
         */
        const val TOUCH_SLACK_PX = 1f

        /**
         * Texts that preview, cut with an ellipsis by design, what a page shows whole: the values
         * of a category on the list of the settings, which end with "…" after three lines (S3).
         * Not the names under "Advanced": they are the only place that says what it holds, and
         * stand whole (big run 51431681826, Polish at font 1.3 on Android 13).
         */
        val PREVIEW = Regex("""settings_group_.*_value""")

        /** The line a [PREVIEW] may end with "…" in, and in no other (S3: "nach drei Zeilen"). */
        const val PREVIEW_LINES = 3

        /** Rounding of pixels between the bounds Compose reports. */
        const val SLACK_PX = 1.5f

        /** Share of a line's height that counts: less is the room between lines. */
        const val LINE_SHARE = 0.2f
        const val EXCERPT = 60
        const val FAR = 1_000_000f
        const val MAX_STEPS = 60

        /** How many unseen parts of a sweep the log explains. */
        const val EXPLAINED_PARTS = 5
        const val ADDRESS_CHARS = ":/._@\\-"

        private fun tagOf(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.TestTag)

        private fun ancestors(node: SemanticsNode): Sequence<SemanticsNode> = generateSequence(node.parent) { it.parent }

        private fun placed(node: SemanticsNode): Boolean =
            node.layoutInfo.isPlaced && ancestors(node).all { it.layoutInfo.isPlaced }

        private fun isText(node: SemanticsNode): Boolean =
            SemanticsActions.GetTextLayoutResult in node.config && SemanticsProperties.EditableText !in node.config

        /**
         * Whether the lines really stand outside the box. The flag of the layout alone is not
         * enough: under `DeviceConfigurationOverride` (CameraPicturesTest, run 51290904635) it is
         * set for single lines that fit their box exactly, by a fraction of a pixel.
         */
        private fun overflows(layout: TextLayoutResult, box: IntSize): Boolean =
            layout.getLineBottom(layout.lineCount - 1) > box.height + SLACK_PX || linesRight(layout) > box.width + SLACK_PX

        /** The text of [layout] measured again in [box], as it is drawn there. */
        private fun measureAgain(layout: TextLayoutResult, box: IntSize): TextLayoutResult? = runCatching {
            val input = layout.layoutInput
            TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection).measure(
                text = input.text,
                style = input.style,
                overflow = input.overflow,
                softWrap = input.softWrap,
                maxLines = input.maxLines,
                placeholders = input.placeholders,
                constraints = Constraints(maxWidth = box.width, maxHeight = box.height),
                layoutDirection = input.layoutDirection,
                density = input.density,
                fontFamilyResolver = input.fontFamilyResolver,
                skipCache = true,
            )
        }.getOrNull()?.takeIf { it.lineCount > 0 }

        /** Whether [node] is, or is a text inside, a part the screen must show ([ScreenRules.musts]). */
        private fun mandatory(node: SemanticsNode, rules: ScreenRules): Boolean = rules.musts.any { must ->
            must.matcher.matches(node) || (must.eachText && ancestors(node).any { must.matcher.matches(it) })
        }

        /**
         * The widest line, by its width and not its right edge: a centred text in a box as wide as
         * its words is laid out in a paragraph as wide as the room, so its lines stand centred far
         * right of the box although they fit it (run 51306813604: "Erlauben" 136 px "wide" in a
         * button label of 59 px, drawn whole).
         */
        private fun linesRight(layout: TextLayoutResult): Float = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }

        private fun layoutOf(node: SemanticsNode): TextLayoutResult? {
            val layouts = mutableListOf<TextLayoutResult>()
            runCatching { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) }
            return layouts.firstOrNull()?.takeIf { it.lineCount > 0 }
        }

        private fun textOf(node: SemanticsNode, layout: TextLayoutResult): String =
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() } ?: layout.layoutInput.text.text

        private fun SemanticsNode.all(): List<SemanticsNode> {
            val out = mutableListOf<SemanticsNode>()
            fun walk(node: SemanticsNode) {
                out += node
                node.children.forEach(::walk)
            }
            walk(this)
            return out
        }

        private fun unclipped(node: SemanticsNode): Rect = Rect(node.positionInRoot, node.size.toSize())

        private fun Rect.intersectOrEmpty(other: Rect): Rect {
            val cut = intersect(other)
            return if (cut.width <= 0f || cut.height <= 0f) Rect.Zero else cut
        }

        /** [inner] is drawn whole within [outer]. */
        private fun holds(outer: Rect, inner: Rect): Boolean =
            inner.left >= outer.left - SLACK_PX && inner.top >= outer.top - SLACK_PX &&
                inner.right <= outer.right + SLACK_PX && inner.bottom <= outer.bottom + SLACK_PX

        /** The part in view is the whole of what is laid out. */
        private fun same(visible: Rect, outer: Rect): Boolean = holds(visible, outer)

        /** How much of [line]'s height [cover] takes, where they meet side by side. */
        private fun overlapShare(line: Rect, cover: Rect): Float {
            if (line.height <= 0f) return 0f
            if (min(line.right, cover.right) - max(line.left, cover.left) <= SLACK_PX) return 0f
            val shared = min(line.bottom, cover.bottom) - max(line.top, cover.top)
            return (shared / line.height).coerceAtLeast(0f)
        }

        /** A line partly behind [cover] and partly not, each by a real part of its height. */
        private fun cutBy(line: Rect, cover: Rect): Boolean {
            val share = overlapShare(line, cover)
            return share > LINE_SHARE && share < 1f - LINE_SHARE
        }

        private fun overlapping(a: Rect, b: Rect): Boolean {
            val width = min(a.right, b.right) - max(a.left, b.left)
            val height = min(a.bottom, b.bottom) - max(a.top, b.top)
            return width > SLACK_PX && height > LINE_SHARE * 1.5f * min(a.height, b.height)
        }

        private fun wordAround(text: String, at: Int): String {
            var start = at
            while (start > 0 && !text[start - 1].isWhitespace()) start--
            var end = at
            while (end < text.length && !text[end].isWhitespace()) end++
            return text.substring(start, end)
        }
    }
}

/**
 * A surface pinned above scrolling content, such as the bottom of the home screen ([tag]) above
 * its content ([behind]): texts of the content must not stand half behind it at rest and must come
 * out whole above it by scrolling.
 */
internal class Cover(val tag: String, val behind: String)

/** A cue ([tag]) that more of a scrolling [content] is below what is in view. */
internal class MoreBelow(val tag: String, val content: String)

/** How much of a mandatory part must be in view. */
internal enum class Room { WHOLE_AT_REST, FIRST_LINE_AT_REST, REACHABLE }

/** A part a screen must show, found by [matcher]; with [eachText] each text inside it on its own. */
internal class Must(val name: String, val matcher: SemanticsMatcher, val room: Room, val eachText: Boolean = false) {
    companion object {
        fun tag(name: String, tag: String, room: Room, eachText: Boolean = false) = Must(name, hasTestTag(tag), room, eachText)

        fun text(name: String, text: String, room: Room) = Must(name, hasText(text), room)
    }
}

/**
 * What a screen is checked with besides the rules for all: its [covers], its mandatory parts
 * ([musts]), whether only its dialog counts ([dialogOnly]: the screen below is checked on its
 * own), tags of texts that may break anywhere ([technicalTags], the lines of the log), and the tag
 * of the box the screen is shown in ([frameTag]).
 */
internal class ScreenRules(
    val covers: List<Cover> = emptyList(),
    val musts: List<Must> = emptyList(),
    val dialogOnly: Boolean = false,
    val technicalTags: Set<String> = emptySet(),
    val frameTag: String = FRAME_TAG,
    val moreBelow: MoreBelow? = null,
) {
    companion object {
        const val FRAME_TAG = "test_screen"
    }
}

/** The findings of several checks, to fail once with all of them. */
internal class ScreenFindings {
    private val all = mutableListOf<String>()

    operator fun plusAssign(more: List<String>) {
        all += more
    }

    val isEmpty: Boolean get() = all.isEmpty()

    /** Every finding so far. */
    val list: List<String> get() = all.toList()

    fun assertNone(what: String) {
        if (all.isNotEmpty()) fail("${all.size} findings of the screen checks in $what:\n" + all.joinToString("\n"))
    }
}
