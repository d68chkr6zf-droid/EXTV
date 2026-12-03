package com.extv.player.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.min

/**
 * Dessin posé à droite de Zap pendant la question « On est bien sur… ? » (idée de JONATHAN) :
 * une télé et son boîtier, ou une tablette et un smartphone. Repère 220 × 220, mis à l'échelle.
 */
@Composable
fun ZapDevice(touch: Boolean, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "device")
    val float by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "f")
    Canvas(modifier) {
        val k = min(size.width / 220f, size.height / 220f)
        translate((size.width - 220f * k) / 2f, (size.height - 220f * k) / 2f - 4f * float * k) {
            scale(k, k, pivot = Offset.Zero) {
                if (touch) drawTouch(float) else drawTv(float)
            }
        }
    }
}

private val Frame = Color(0xFF1D1D22)
private val Edge = Color(0xFFE6B450)

private fun DrawScope.screen(topLeft: Offset, size: Size, radius: Float, glow: Float) {
    drawRoundRect(
        Brush.linearGradient(listOf(Color(0xFF8E1B2E), Color(0xFF3A0A12)), start = topLeft, end = topLeft + Offset(size.width, size.height)),
        topLeft, size, CornerRadius(radius),
    )
    // Logo lecture au centre de l'écran.
    val c = topLeft + Offset(size.width / 2f, size.height / 2f)
    val r = min(size.width, size.height) * 0.18f
    drawCircle(Edge.copy(alpha = 0.85f + 0.15f * glow), r, c)
    val tri = Path().apply {
        moveTo(c.x - r * 0.35f, c.y - r * 0.5f)
        lineTo(c.x + r * 0.55f, c.y)
        lineTo(c.x - r * 0.35f, c.y + r * 0.5f)
        close()
    }
    drawPath(tri, Color(0xFF5C101C))
}

private fun DrawScope.drawTv(glow: Float) {
    // Télé
    drawRoundRect(Frame, Offset(10f, 30f), Size(200f, 122f), CornerRadius(10f))
    drawRoundRect(Edge.copy(alpha = 0.6f), Offset(10f, 30f), Size(200f, 122f), CornerRadius(10f), style = Stroke(2f))
    screen(Offset(18f, 38f), Size(184f, 106f), 5f, glow)
    // Pied
    drawRoundRect(Frame, Offset(98f, 152f), Size(24f, 16f), CornerRadius(3f))
    drawRoundRect(Frame, Offset(64f, 166f), Size(92f, 7f), CornerRadius(4f))
    // Boîtier connecté devant, avec sa lumière
    drawRoundRect(Color(0xFF2A2A31), Offset(66f, 182f), Size(88f, 22f), CornerRadius(6f))
    drawRoundRect(Edge.copy(alpha = 0.6f), Offset(66f, 182f), Size(88f, 22f), CornerRadius(6f), style = Stroke(1.5f))
    drawCircle(Color(0xFF5BE38A).copy(alpha = 0.6f + 0.4f * glow), 3f, Offset(142f, 193f))
}

private fun DrawScope.drawTouch(glow: Float) {
    // Tablette (derrière)
    drawRoundRect(Frame, Offset(8f, 40f), Size(150f, 112f), CornerRadius(12f))
    drawRoundRect(Edge.copy(alpha = 0.6f), Offset(8f, 40f), Size(150f, 112f), CornerRadius(12f), style = Stroke(2f))
    screen(Offset(17f, 49f), Size(132f, 94f), 6f, glow)
    // Smartphone (devant)
    drawRoundRect(Frame, Offset(132f, 72f), Size(70f, 132f), CornerRadius(12f))
    drawRoundRect(Edge.copy(alpha = 0.6f), Offset(132f, 72f), Size(70f, 132f), CornerRadius(12f), style = Stroke(2f))
    screen(Offset(138f, 82f), Size(58f, 112f), 6f, glow)
    drawRoundRect(Color(0xFF55555E), Offset(155f, 76f), Size(24f, 3f), CornerRadius(2f))
}
