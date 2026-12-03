package com.extv.player.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Zap, le petit bonhomme blanc de l'assistant de dépannage, dessiné par l'appli (aucune image).
 * Chaque [ZapPose] règle les bras (épaule + coude), la tête, les yeux et la bouche ; les changements
 * de pose sont animés par des ressorts, et il respire, cligne des yeux, fait coucou ou saute de joie.
 * Le dessin est fait dans un repère de 300 × 430, mis à l'échelle de la place disponible.
 */
enum class ZapPose { WAVE, OPEN, POINT, THINK, SHRUG, SAD, JOY, PHONE, WOW, WORK }

private enum class Mouth { SMILE, BIG, SMALL, SIDE, FROWN, WOBBLE, O }

private class PoseSpec(
    val la: Float, val lf: Float, val ra: Float, val rf: Float,
    val headRot: Float = 0f, val headDy: Float = 0f,
    val eyeDx: Float? = null, val eyeDy: Float? = null, val eyeScale: Float = 1f,
    val brows: Boolean = false, val happy: Boolean = false, val sweat: Boolean = false,
    val phone: Boolean = false, val mouth: Mouth = Mouth.SMILE,
)

private fun spec(p: ZapPose) = when (p) {
    ZapPose.WAVE -> PoseSpec(-66f, -10f, -15f, -27f)
    ZapPose.OPEN -> PoseSpec(12f, 14f, -12f, -14f)
    ZapPose.POINT -> PoseSpec(-66f, -10f, -26f, -8f, headRot = 6f)
    ZapPose.THINK -> PoseSpec(-60f, -8f, 100f, 148f, headRot = -7f, eyeDx = 8f, eyeDy = -9f, mouth = Mouth.SIDE)
    ZapPose.SHRUG -> PoseSpec(-58f, 100f, 58f, -100f, headRot = -5f, headDy = 4f, brows = true, mouth = Mouth.WOBBLE)
    ZapPose.SAD -> PoseSpec(-80f, -4f, 80f, 4f, headRot = 4f, headDy = 8f, eyeDx = 0f, eyeDy = 6f, brows = true, sweat = true, mouth = Mouth.FROWN)
    ZapPose.JOY -> PoseSpec(30f, 35f, -30f, -35f, happy = true, mouth = Mouth.BIG)
    ZapPose.PHONE -> PoseSpec(-66f, -10f, -10f, -82f, headRot = 5f, phone = true)
    ZapPose.WOW -> PoseSpec(-20f, 40f, 20f, -40f, headDy = -6f, eyeScale = 1.18f, mouth = Mouth.O)
    ZapPose.WORK -> PoseSpec(-30f, 71f, 30f, -71f, eyeDx = 0f, eyeDy = 7f, mouth = Mouth.SMALL)
}

private val Outline = Color(0xFFC9CED7)
private val Limb = Color(0xFFF2F4F7)
private val Ink = Color(0xFF0A0A0C)
private val Gold = Color(0xFFE6B450)

/**
 * @param lookX, lookY regard (en unités du dessin) quand la pose ne l'impose pas : les yeux suivent
 * la réponse sélectionnée.
 */
@Composable
fun ZapCharacter(pose: ZapPose, modifier: Modifier = Modifier, lookX: Float = 6f, lookY: Float = 3f) {
    val s = spec(pose)
    val arm = spring<Float>(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow)
    val soft = tween<Float>(300)
    val la by animateFloatAsState(s.la, arm, label = "la")
    val lf by animateFloatAsState(s.lf, arm, label = "lf")
    val ra by animateFloatAsState(s.ra, arm, label = "ra")
    val rf by animateFloatAsState(s.rf, arm, label = "rf")
    val headRot by animateFloatAsState(s.headRot, arm, label = "hr")
    val headDy by animateFloatAsState(s.headDy, arm, label = "hd")
    val eyeDx by animateFloatAsState(s.eyeDx ?: lookX, tween(350), label = "ex")
    val eyeDy by animateFloatAsState(s.eyeDy ?: lookY, tween(350), label = "ey")
    val eyeScale by animateFloatAsState(s.eyeScale, arm, label = "es")
    val brows by animateFloatAsState(if (s.brows) 1f else 0f, soft, label = "b")
    val happy by animateFloatAsState(if (s.happy) 1f else 0f, soft, label = "h")
    val sweat by animateFloatAsState(if (s.sweat) 1f else 0f, soft, label = "sw")
    val phone by animateFloatAsState(if (s.phone) 1f else 0f, soft, label = "ph")

    // Horloge pour la respiration, le coucou, les sauts : lue seulement dans le dessin (pas de recomposition).
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { time = (it - start) / 1_000_000_000f }
    }
    var blink by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2400L + Random.nextLong(2600L))
            blink = true
            delay(130)
            blink = false
        }
    }

    Canvas(modifier) {
        val t = time
        val k = min(size.width / 300f, size.height / 430f)
        val left = (size.width - 300f * k) / 2f
        val top = size.height - 430f * k
        translate(left, top) {
            scale(k, k, pivot = Offset.Zero) {
                // Ombre au sol (elle rétrécit quand il saute).
                var bodyDy: Float
                var squash = 1f
                when (pose) {
                    ZapPose.JOY -> {
                        val p = (t % 0.7f) / 0.7f
                        bodyDy = when {
                            p < 0.12f -> 4f * (p / 0.12f)
                            p < 0.45f -> 4f - 32f * ((p - 0.12f) / 0.33f)
                            p < 0.8f -> -28f + 28f * ((p - 0.45f) / 0.35f)
                            else -> 0f
                        }
                        if (p < 0.12f) squash = 0.96f
                    }
                    ZapPose.WORK -> bodyDy = -2.5f + 2.5f * sin(t * 2f * PI.toFloat() / 0.7f)
                    else -> {
                        bodyDy = -1f + sin(t * 2f * PI.toFloat() / 3.2f)
                    }
                }
                val shadowW = 70f * (1f + bodyDy / 80f)
                drawOval(
                    Brush.radialGradient(listOf(Color(0x88000000), Color.Transparent), center = Offset(150f, 404f), radius = shadowW),
                    topLeft = Offset(150f - shadowW, 396f), size = Size(shadowW * 2, 18f),
                )

                // Mouvements continus ajoutés à la pose.
                var rfNow = rf
                var lfNow = lf
                if (pose == ZapPose.WAVE) rfNow += 22f * sin(t * 2f * PI.toFloat() / 1.1f)
                if (pose == ZapPose.WORK) {
                    lfNow += 11f * sin(t * 2f * PI.toFloat() / 0.6f)
                    rfNow -= 11f * sin(t * 2f * PI.toFloat() / 0.6f + 1.5f)
                }

                translate(0f, bodyDy) {
                    scale(1f, squash, pivot = Offset(150f, 400f)) {
                        drawLegs()
                        drawArm(Offset(114f, 204f), la, lfNow, -1f, 0f)
                        drawBody()
                        rotate(headRot, pivot = Offset(150f, 182f)) {
                            translate(0f, headDy) {
                                drawHead(eyeDx, eyeDy, eyeScale, blink && !s.happy, brows, happy, sweat, s.mouth)
                            }
                        }
                        drawArm(Offset(186f, 204f), ra, rfNow, 1f, phone)
                    }
                }
                if (happy > 0f) drawSparks(happy, t)
            }
        }
    }
}

private fun DrawScope.limb(a: Offset, b: Offset, outline: Float, fill: Float) {
    drawLine(Outline, a, b, strokeWidth = outline, cap = StrokeCap.Round)
    drawLine(Limb, a, b, strokeWidth = fill, cap = StrokeCap.Round)
}

private fun DrawScope.drawLegs() {
    for ((hip, foot, shoe) in listOf(
        Triple(Offset(128f, 300f), Offset(120f, 382f), Offset(112f, 392f)),
        Triple(Offset(172f, 300f), Offset(180f, 382f), Offset(188f, 392f)),
    )) {
        limb(hip, foot, 30f, 26f)
        drawOval(Color(0xFFE9ECF1), Offset(shoe.x - 26f, shoe.y - 13f), Size(52f, 26f))
        drawOval(Outline, Offset(shoe.x - 26f, shoe.y - 13f), Size(52f, 26f), style = Stroke(2f))
    }
}

/** side = -1 bras gauche (vers la gauche), +1 bras droit. Angles en degrés, positifs = sens horaire. */
private fun DrawScope.drawArm(shoulder: Offset, upper: Float, fore: Float, side: Float, phone: Float) {
    fun dir(deg: Float): Offset {
        val r = deg * PI.toFloat() / 180f
        return Offset(side * cos(r), side * sin(r))
    }
    val elbow = shoulder + dir(upper) * 42f
    val d2 = dir(upper + fore)
    val wrist = elbow + d2 * 36f
    val hand = elbow + d2 * 48f
    limb(shoulder, elbow, 24f, 20f)
    limb(elbow, wrist, 22f, 18f)
    if (phone > 0f) {
        // Téléphone tenu contre l'oreille.
        rotate(upper + fore + 90f, pivot = hand) {
            drawRoundRect(Color(0xFF1D1D22).copy(alpha = phone), Offset(hand.x - 6f, hand.y - 26f), Size(18f, 34f), CornerRadius(4f))
            drawRoundRect(Gold.copy(alpha = phone), Offset(hand.x - 6f, hand.y - 26f), Size(18f, 34f), CornerRadius(4f), style = Stroke(2f))
            drawRoundRect(Color(0xFF3B6FD8).copy(alpha = phone), Offset(hand.x - 3f, hand.y - 21f), Size(12f, 22f), CornerRadius(2f))
        }
    }
    if (side < 0f) {
        // Télécommande dans la main gauche, toujours tenue droite (pointée vers le haut de l'écran).
        val top = Offset(hand.x - 8f, hand.y - 30f)
        drawRoundRect(Color(0xFF26262C), top, Size(16f, 52f), CornerRadius(6f))
        drawRoundRect(Color(0xFF50505A), top, Size(16f, 52f), CornerRadius(6f), style = Stroke(1.5f))
        drawCircle(Color(0xFFE5484D), 2.6f, Offset(hand.x, hand.y - 24f))
        drawCircle(Gold, 4.2f, Offset(hand.x, hand.y - 14f))
        drawCircle(Color(0xFF8A8A96), 2f, Offset(hand.x - 3.5f, hand.y + 15f))
        drawCircle(Color(0xFF8A8A96), 2f, Offset(hand.x + 3.5f, hand.y + 15f))
    }
    // La main gauche serre la télécommande : un peu plus basse et plus plate, la télécommande dépasse au-dessus.
    val palmTop = if (side < 0f) Offset(hand.x - 14f, hand.y - 6f) else Offset(hand.x - 14f, hand.y - 12f)
    val palm = if (side < 0f) Size(28f, 18f) else Size(28f, 24f)
    drawOval(Color(0xFFF4F6F9), palmTop, palm)
    drawOval(Outline, palmTop, palm, style = Stroke(2f))
    // Pouce, vers le haut de la main.
    val thumb = hand + Offset(side * -4f, -12f)
    drawOval(Color(0xFFF4F6F9), Offset(thumb.x - 5f, thumb.y - 8f), Size(10f, 16f))
    drawOval(Outline, Offset(thumb.x - 5f, thumb.y - 8f), Size(10f, 16f), style = Stroke(2f))
}

private val bodyPath = Path().apply {
    moveTo(150f, 178f)
    cubicTo(188f, 178f, 198f, 214f, 197f, 250f)
    cubicTo(196f, 282f, 186f, 312f, 150f, 312f)
    cubicTo(114f, 312f, 104f, 282f, 103f, 250f)
    cubicTo(102f, 214f, 112f, 178f, 150f, 178f)
    close()
}

private fun DrawScope.drawBody() {
    drawPath(
        bodyPath,
        Brush.horizontalGradient(
            0f to Color(0xFFD4D9E1), 0.35f to Color(0xFFFBFCFD), 1f to Color(0xFFC7CDD6),
            startX = 103f, endX = 197f,
        ),
    )
    drawPath(bodyPath, Color(0xFFC4CAD3), style = Stroke(2f))
}

private fun quad(x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float) = Path().apply {
    moveTo(x0, y0)
    quadraticBezierTo(cx, cy, x1, y1)
}

private val mouthPaths = mapOf(
    Mouth.SMILE to quad(128f, 136f, 151f, 158f, 174f, 136f),
    Mouth.SMALL to quad(138f, 142f, 151f, 150f, 164f, 142f),
    Mouth.SIDE to quad(136f, 148f, 154f, 148f, 166f, 138f),
    Mouth.FROWN to quad(130f, 154f, 151f, 136f, 172f, 154f),
    Mouth.WOBBLE to quad(130f, 148f, 140f, 142f, 151f, 148f).apply { quadraticBezierTo(162f, 154f, 172f, 148f) },
)
private val bigMouth = quad(124f, 132f, 151f, 176f, 178f, 132f).apply {
    quadraticBezierTo(151f, 142f, 124f, 132f)
    close()
}
private val happyEyes = listOf(quad(108f, 100f, 124f, 80f, 140f, 100f), quad(162f, 100f, 178f, 80f, 194f, 100f))
private val browPaths = listOf(quad(106f, 70f, 122f, 64f, 138f, 58f), quad(162f, 58f, 178f, 64f, 194f, 70f))
private val dropPath = Path().apply {
    moveTo(222f, 70f)
    cubicTo(228f, 82f, 232f, 88f, 226f, 94f)
    cubicTo(220f, 98f, 214f, 92f, 216f, 86f)
    cubicTo(218f, 80f, 220f, 76f, 222f, 70f)
    close()
}

private fun DrawScope.drawHead(
    eyeDx: Float, eyeDy: Float, eyeScale: Float, blink: Boolean,
    brows: Float, happy: Float, sweat: Float, mouth: Mouth,
) {
    val c = Offset(150f, 104f)
    drawCircle(
        Brush.radialGradient(
            0f to Color.White, 0.62f to Color(0xFFEEF0F4), 1f to Color(0xFFC3C9D3),
            center = Offset(131f, 75f), radius = 120f,
        ),
        radius = 80f, center = c,
    )
    drawCircle(Color(0xFFC4CAD3), 80f, c, style = Stroke(2f))
    rotate(-30f, pivot = Offset(114f, 72f)) {
        drawOval(Color.White.copy(alpha = 0.7f), Offset(88f, 58f), Size(52f, 28f))
    }

    translate(eyeDx, eyeDy) {
        val open = 1f - happy
        if (open > 0f) {
            val sy = if (blink) 0.08f else 1f
            for (ex in listOf(124f, 178f)) {
                val rx = 16f * eyeScale
                val ry = 22f * eyeScale * sy
                drawOval(
                    Brush.radialGradient(listOf(Color(0xFF3A3A40), Color(0xFF050506)), center = Offset(ex - 4f, 96f - 8f), radius = 26f * eyeScale),
                    Offset(ex - rx, 96f - ry), Size(rx * 2, ry * 2), alpha = open,
                )
                if (!blink) drawOval(Color.White.copy(alpha = 0.9f * open), Offset(ex - 5f - 5f * eyeScale, 87f - 7f * eyeScale), Size(10f * eyeScale, 14f * eyeScale))
            }
        }
        if (happy > 0f) happyEyes.forEach { drawPath(it, Ink.copy(alpha = happy), style = Stroke(6f, cap = StrokeCap.Round)) }
        if (brows > 0f) browPaths.forEach { drawPath(it, Color(0xFF3A3A40).copy(alpha = brows), style = Stroke(4.5f, cap = StrokeCap.Round)) }
    }
    if (happy > 0f) {
        val blush = Color(0xFFFF8FA3).copy(alpha = 0.55f * happy)
        drawOval(blush, Offset(93f, 122f), Size(22f, 12f))
        drawOval(blush, Offset(187f, 122f), Size(22f, 12f))
    }
    when (mouth) {
        Mouth.BIG -> drawPath(bigMouth, Color(0xFF1A0A0C))
        Mouth.O -> drawOval(Color(0xFF1A0A0C), Offset(139f, 132f), Size(24f, 24f))
        else -> drawPath(mouthPaths.getValue(mouth), Ink, style = Stroke(5f, cap = StrokeCap.Round))
    }
    if (sweat > 0f) {
        drawPath(dropPath, Color(0xFF8FD3FF).copy(alpha = sweat))
        drawPath(dropPath, Color(0xFF5AA9DD).copy(alpha = sweat), style = Stroke(1.5f))
    }
}

private fun star(cx: Float, cy: Float, r: Float) = Path().apply {
    moveTo(cx, cy - r)
    lineTo(cx + r * 0.3f, cy - r * 0.3f)
    lineTo(cx + r, cy)
    lineTo(cx + r * 0.3f, cy + r * 0.3f)
    lineTo(cx, cy + r)
    lineTo(cx - r * 0.3f, cy + r * 0.3f)
    lineTo(cx - r, cy)
    lineTo(cx - r * 0.3f, cy - r * 0.3f)
    close()
}

private fun DrawScope.drawSparks(alpha: Float, t: Float) {
    listOf(Triple(45f, 77f, 17f), Triple(262f, 53f, 13f), Triple(271f, 180f, 10f)).forEachIndexed { i, (x, y, r) ->
        val pulse = 0.8f + 0.25f * sin(t * 6f + i * 2f)
        drawPath(star(x, y, r * pulse), Gold.copy(alpha = alpha))
    }
}

/**
 * Tête de Zap seule (bouton « Assistant Zap » de l'accueil, demande de JONATHAN 03/12/2026), qui cligne
 * des yeux. Seul le dessin est refait à chaque image : l'écran autour n'est pas recomposé.
 */
@Composable
fun ZapHead(modifier: Modifier = Modifier) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "zapHead")
    val cycle by t.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(tween(4600, easing = androidx.compose.animation.core.LinearEasing)),
        label = "blink",
    )
    Canvas(modifier) {
        // Tête : cercle de rayon 80 centré en (150, 104) dans le dessin de 300 × 430.
        val s = size.minDimension / 168f
        translate(size.width / 2 - 150f * s, size.height / 2 - 104f * s) {
            scale(s, s, pivot = Offset.Zero) {
                val blink = cycle in 0.93f..0.97f
                drawHead(0f, 0f, 1f, blink, 0f, 0f, 0f, Mouth.SMILE)
            }
        }
    }
}
