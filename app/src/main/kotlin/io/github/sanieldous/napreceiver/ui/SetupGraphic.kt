package io.github.sanieldous.napreceiver.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import io.github.sanieldous.napreceiver.core.start.SetupStep
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Issue #114, setup B: whether the graphic of a step moves in a loop now. Only for tests, which
 * check that nothing moves while Android's "remove animations" is on; TalkBack does not read it.
 */
val StepGraphicMoving = SemanticsPropertyKey<Boolean>("StepGraphicMoving")
var SemanticsPropertyReceiver.stepGraphicMoving by StepGraphicMoving

/**
 * Issue #114, setup B: the large picture of a step, flat, in the colours and shapes of the app icon
 * (indigo, the face, amber arcs). The same in the dark and the light theme. It moves a little and
 * only where the mock-up says: once when the page comes (the arcs of the safety note, the bell of
 * the notifications, the moon over the battery), in a loop only while something happens (the
 * camera is still to be found, the test runs, the test alarm sounds), and a check mark draws itself
 * once the step is done. With Android's "remove animations" on, it stands still in its final state.
 *
 * [busy]: the thing that makes the graphic loop is happening. Decorative: TalkBack skips it, the
 * page says everything in words.
 */
@Composable
internal fun StepGraphic(step: SetupStep, done: Boolean, busy: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Read once per page on purpose: a page lasts seconds to minutes, and Android's setting rarely
    // changes meanwhile; the next page reads it again.
    val moves = remember { animationsOn(context) }
    val loop = moves && busy
    val phase: State<Float>? = if (loop) {
        rememberInfiniteTransition(label = "setup graphic").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(LOOP_MS, easing = LinearEasing)),
            label = "phase",
        )
    } else {
        null
    }
    // Once when the page comes; its end is the picture at rest.
    val intro = remember { Animatable(if (moves) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (moves) intro.animateTo(1f, tween(introMs(step), easing = LinearEasing))
    }
    val check = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(done, moves) {
        when {
            !done -> check.snapTo(0f)
            moves -> check.animateTo(1f, tween(CHECK_MS))
            else -> check.snapTo(1f)
        }
    }
    // The check that draws itself reuses one path instead of making one in every frame.
    val scratch = remember { CheckScratch() }
    Canvas(
        modifier = modifier
            .size(size)
            .semantics { stepGraphicMoving = loop }
            .testTag("setup_graphic"),
    ) {
        val u = this.size.minDimension / 100f
        drawCircle(INDIGO, radius = 50f * u)
        val p = phase?.value
        when (step) {
            SetupStep.SAFETY_NOTE -> safetyNote(u, intro.value)
            SetupStep.LOCAL_NETWORK -> localNetwork(u, p)
            SetupStep.CAMERA -> cameraToPhone(u, p)
            SetupStep.CONNECTION_TEST -> connectionTest(u, p)
            SetupStep.NOTIFICATIONS -> notifications(u, intro.value)
            SetupStep.BATTERY -> battery(u, intro.value)
            SetupStep.TEST_ALARM -> testAlarm(u, p)
        }
        if (step != SetupStep.SAFETY_NOTE && check.value > 0f) checkBadge(u, check.value, scratch)
    }
}

/** How long the movement takes that plays once when the page comes. */
private fun introMs(step: SetupStep): Int = when (step) {
    SetupStep.SAFETY_NOTE -> 1_500
    SetupStep.NOTIFICATIONS -> 1_200
    SetupStep.BATTERY -> 2_000
    else -> 1
}

/** The sleeping face of the app icon, its arcs pulsing once, and a shield. */
private fun DrawScope.safetyNote(u: Float, intro: Float) {
    // The icon is drawn on a grid of 108; its face and arcs fill about 54 of it.
    val scale = 1.25f * u
    val pulse = sin(PI.toFloat() * intro)
    translate(left = 46f * u - 55.5f * scale, top = 50f * u - 51.5f * scale) {
        scale(scale, pivot = Offset.Zero) {
            drawPath(ICON_FACE, MOON)
            drawPath(ICON_CURL, MOON)
            scale(1f + 0.08f * pulse, pivot = Offset(49f, 58f)) {
                drawPath(ICON_ARCS, AMBER, alpha = 1f - 0.6f * pulse)
            }
        }
    }
    shield(u)
}

private fun DrawScope.shield(u: Float) {
    scale(u, pivot = Offset.Zero) {
        drawPath(SHIELD, AMBER)
        drawPath(SHIELD_CHECK, INDIGO, style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** A house with the camera and the phone inside it; two dots run from one to the other. */
private fun DrawScope.localNetwork(u: Float, phase: Float?) {
    drawRoundRect(DEEP, topLeft = Offset(27f * u, 44f * u), size = Size(46f * u, 32f * u), cornerRadius = CornerRadius(4f * u))
    scale(u, pivot = Offset.Zero) {
        drawPath(ROOF, MOON, style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    camera(Offset(37f * u, 58f * u), 0.55f * u)
    phone(Offset(64f * u, 60f * u), Size(11f * u, 20f * u), u)
    dots(from = Offset(47f * u, 58f * u), to = Offset(54f * u, 58f * u), count = 2, phase = phase, u = u)
}

/** The camera at the left, the phone at the right; three dots run from one to the other. */
private fun DrawScope.cameraToPhone(u: Float, phase: Float?) {
    camera(Offset(30f * u, 48f * u), 1f * u)
    phone(Offset(74f * u, 50f * u), Size(18f * u, 32f * u), u)
    dots(from = Offset(46f * u, 48f * u), to = Offset(60f * u, 48f * u), count = 3, phase = phase, u = u)
}

/** The camera and its sound arcs; the arcs swing while the test runs. */
private fun DrawScope.connectionTest(u: Float, phase: Float?) {
    val at = Offset(40f * u, 48f * u)
    camera(at, 1.15f * u)
    soundArcs(at, u, radii = listOf(22f, 30f), start = -35f, sweep = 70f, phase = phase)
}

/** A phone with a notification on it, and a bell that swings once when the page comes. */
private fun DrawScope.notifications(u: Float, intro: Float) {
    val at = Offset(44f * u, 50f * u)
    phone(at, Size(30f * u, 52f * u), u, face = false)
    drawRoundRect(MOON, topLeft = Offset(32f * u, 31f * u), size = Size(24f * u, 9f * u), cornerRadius = CornerRadius(2.5f * u))
    drawCircle(INDIGO, radius = 2f * u, center = Offset(36f * u, 35.5f * u))
    drawLine(INDIGO, Offset(40f * u, 34f * u), Offset(52f * u, 34f * u), strokeWidth = 1.5f * u, cap = StrokeCap.Round)
    drawLine(INDIGO, Offset(40f * u, 37.5f * u), Offset(48f * u, 37.5f * u), strokeWidth = 1.5f * u, cap = StrokeCap.Round)
    drawRoundRect(SOFT, topLeft = Offset(32f * u, 43f * u), size = Size(24f * u, 5f * u), cornerRadius = CornerRadius(2.5f * u))
    // Damped: two swings that fade, still at the end.
    val swing = 18f * sin(4f * PI.toFloat() * intro) * (1f - intro)
    bell(Offset(64f * u, 64f * u), 9f * u, swing)
}

/** A full battery, and a moon that rises slowly once when the page comes. */
private fun DrawScope.battery(u: Float, intro: Float) {
    drawRoundRect(MOON, topLeft = Offset(45f * u, 25f * u), size = Size(10f * u, 5f * u), cornerRadius = CornerRadius(1.5f * u))
    drawRoundRect(DEEP, topLeft = Offset(39f * u, 29f * u), size = Size(22f * u, 46f * u), cornerRadius = CornerRadius(4f * u))
    drawRoundRect(
        MOON,
        topLeft = Offset(39f * u, 29f * u),
        size = Size(22f * u, 46f * u),
        cornerRadius = CornerRadius(4f * u),
        style = Stroke(width = 2.5f * u),
    )
    drawRoundRect(AMBER, topLeft = Offset(43f * u, 48f * u), size = Size(14f * u, 23f * u), cornerRadius = CornerRadius(2f * u))
    val rise = (1f - intro) * 12f * u
    val moon = Offset(69f * u, 34f * u + rise)
    drawCircle(AMBER, radius = 9f * u, center = moon, alpha = intro.coerceIn(0.2f, 1f))
    drawCircle(INDIGO, radius = 8f * u, center = moon + Offset(4.5f * u, -4f * u))
}

/** A phone with a bell, sound arcs on both sides; bell and arcs move only while the test alarm sounds. */
private fun DrawScope.testAlarm(u: Float, phase: Float?) {
    val at = Offset(50f * u, 50f * u)
    phone(at, Size(24f * u, 44f * u), u, face = false)
    val swing = phase?.let { 15f * sin(4f * PI.toFloat() * it) } ?: 0f
    bell(Offset(50f * u, 50f * u), 7f * u, swing)
    soundArcs(at, u, radii = listOf(20f, 27f), start = -35f, sweep = 70f, phase = phase)
    soundArcs(at, u, radii = listOf(20f, 27f), start = 145f, sweep = 70f, phase = phase)
}

/** The camera of the mock-ups: a round head with its lens on a small stand. */
private fun DrawScope.camera(at: Offset, k: Float) {
    drawRoundRect(SOFT, topLeft = Offset(at.x - 9f * k, at.y + 9f * k), size = Size(18f * k, 6f * k), cornerRadius = CornerRadius(3f * k))
    drawCircle(MOON, radius = 13f * k, center = at)
    drawCircle(INDIGO, radius = 6.5f * k, center = at)
    drawCircle(MOON, radius = 2f * k, center = at + Offset(-2f * k, -2f * k))
}

/** A phone, centred at [at], with the face of the app icon on its screen unless said otherwise. */
private fun DrawScope.phone(at: Offset, size: Size, u: Float, face: Boolean = true) {
    val topLeft = Offset(at.x - size.width / 2f, at.y - size.height / 2f)
    drawRoundRect(DEEP, topLeft = topLeft, size = size, cornerRadius = CornerRadius(3.5f * u))
    drawRoundRect(MOON, topLeft = topLeft, size = size, cornerRadius = CornerRadius(3.5f * u), style = Stroke(width = 2.2f * u))
    if (face) drawCircle(MOON, radius = size.width * 0.18f, center = at)
}

/** Dots from [from] to [to]; with a [phase] one after the other lights up, at rest all are lit. */
private fun DrawScope.dots(from: Offset, to: Offset, count: Int, phase: Float?, u: Float) {
    for (i in 0 until count) {
        val share = if (count == 1) 0.5f else i / (count - 1f)
        val at = from + (to - from) * share
        val alpha = phase?.let { 0.3f + 0.7f * wave(it - share / 2f) } ?: 1f
        drawCircle(AMBER, radius = 2.2f * u, center = at, alpha = alpha)
    }
}

/** Arcs around [at]: the inner one amber, the outer one soft; with a [phase] they pulse outward. */
private fun DrawScope.soundArcs(at: Offset, u: Float, radii: List<Float>, start: Float, sweep: Float, phase: Float?) {
    radii.forEachIndexed { index, radius ->
        val r = radius * u
        val alpha = phase?.let { 0.3f + 0.7f * wave(it - index * 0.25f) } ?: 1f
        drawArc(
            color = if (index == 0) AMBER else SOFT,
            startAngle = start,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = Offset(at.x - r, at.y - r),
            size = Size(2f * r, 2f * r),
            alpha = alpha,
            style = Stroke(width = 3f * u, cap = StrokeCap.Round),
        )
    }
}

/** A bell centred at [at] with the size [r], swung by [degrees] around its top. */
private fun DrawScope.bell(at: Offset, r: Float, degrees: Float) {
    rotate(degrees, pivot = Offset(at.x, at.y - r)) {
        drawCircle(AMBER, radius = 0.2f * r, center = Offset(at.x, at.y - 1.05f * r))
        translate(at.x, at.y) {
            scale(r, pivot = Offset.Zero) { drawPath(BELL_BODY, AMBER) }
        }
        drawCircle(AMBER, radius = 0.25f * r, center = Offset(at.x, at.y + 1.05f * r))
    }
}

/** The check mark of a step that is done, at the lower right; it draws itself as [progress] grows. */
private fun DrawScope.checkBadge(u: Float, progress: Float, scratch: CheckScratch) {
    drawCircle(AMBER, radius = 11f * u * (0.6f + 0.4f * progress), center = Offset(78f * u, 78f * u), alpha = (progress * 2f).coerceAtMost(1f))
    scratch.part.rewind()
    scratch.measure.getSegment(0f, scratch.measure.length * progress, scratch.part, true)
    scale(u, pivot = Offset.Zero) {
        drawPath(scratch.part, INDIGO, style = Stroke(width = 2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** What the check of one graphic needs in every frame, made once. */
private class CheckScratch {
    val measure = PathMeasure().apply { setPath(BADGE_CHECK, false) }
    val part = Path()
}

/** A check mark centred at [at] with the size [r]. */
private fun checkPath(at: Offset, r: Float): Path = Path().apply {
    moveTo(at.x - r, at.y)
    lineTo(at.x - 0.3f * r, at.y + 0.7f * r)
    lineTo(at.x + r, at.y - 0.7f * r)
}

/** 0 to 1 and back once per period, smooth. */
private fun wave(phase: Float): Float {
    val x = phase - floor(phase)
    return (1f - cos(2f * PI.toFloat() * x)) / 2f
}

private const val LOOP_MS = 1_200
private const val CHECK_MS = 300

/** The colours of the app icon (`ic_launcher_foreground`, `launcher_background`). */
private val INDIGO = Color(0xFF1A237E)
private val MOON = Color(0xFFE8EAF6)
private val AMBER = Color(0xFFFFD180)

/** A darker indigo for the screens of the phones, and a soft lilac for what stands behind. */
private val DEEP = Color(0xFF0E1452)
private val SOFT = Color(0xFF9FA8DA)

/** The paths of the app icon on its grid of 108 (`ic_launcher_foreground.xml`). */
private val ICON_FACE = PathParser().parsePathString(
    "M29,58a20,20 0 1,1 40,0a20,20 0 1,1 -40,0zM46.64,57.05A6,6 0 0,1 35.36,57.05A1.4,1.4 0 0,1 37.99,56.09A3.2,3.2 0 0,0 44.01,56.09" +
        "A1.4,1.4 0 0,1 46.64,57.05zM62.64,57.05A6,6 0 0,1 51.36,57.05A1.4,1.4 0 0,1 53.99,56.09A3.2,3.2 0 0,0 60.01,56.09" +
        "A1.4,1.4 0 0,1 62.64,57.05zM53.9,67.11A6.4,6.4 0 0,1 44.1,67.11A1.2,1.2 0 0,1 45.94,65.57A4,4 0 0,0 52.06,65.57A1.2,1.2 0 0,1 53.9,67.11z",
).toPath().apply { fillType = PathFillType.EvenOdd }
private val ICON_CURL = PathParser().parsePathString("M55.55,36.72A6,6 0 1,0 49.64,44.99A5.2,5.2 0 0,1 55.55,36.72z").toPath()
private val ICON_ARCS = PathParser().parsePathString(
    "M58.75,31.22A28.5,28.5 0 0,1 75.78,48.25A2.25,2.25 0 0,1 71.55,49.79A24,24 0 0,0 57.21,35.45A2.25,2.25 0 0,1 58.75,31.22z" +
        "M63.07,24.86A36,36 0 0,1 82.14,43.93A2.25,2.25 0 0,1 78,45.69A31.5,31.5 0 0,0 61.31,29A2.25,2.25 0 0,1 63.07,24.86z",
).toPath()

/** The shapes, made once on the grid of 100 of the graphic; the bell for a size of 1 around its centre. */
private val SHIELD = Path().apply {
    val at = Offset(72f, 70f)
    moveTo(at.x - 10f, at.y - 8f)
    lineTo(at.x, at.y - 12f)
    lineTo(at.x + 10f, at.y - 8f)
    lineTo(at.x + 10f, at.y)
    quadraticTo(at.x + 10f, at.y + 9f, at.x, at.y + 13f)
    quadraticTo(at.x - 10f, at.y + 9f, at.x - 10f, at.y)
    close()
}
private val SHIELD_CHECK = checkPath(Offset(72f, 70f), 6f)
private val BADGE_CHECK = checkPath(Offset(78f, 78f), 6.5f)
private val ROOF = Path().apply {
    moveTo(20f, 47f)
    lineTo(50f, 22f)
    lineTo(80f, 47f)
}
private val BELL_BODY = Path().apply {
    moveTo(-0.75f, 0.55f)
    lineTo(-0.75f, -0.1f)
    cubicTo(-0.75f, -1.05f, 0.75f, -1.05f, 0.75f, -0.1f)
    lineTo(0.75f, 0.55f)
    lineTo(1f, 0.8f)
    lineTo(-1f, 0.8f)
    close()
}
