package com.michlind.packagetracker.ui.assistantsetup

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale

/** The pictures of "Connect your assistant". Drawn here, so they follow the theme and need no files. */
enum class AssistantArt { WELCOME, PERMISSIONS, PREPARING, PROBLEM, CONNECT, DONE }

private val Cardboard = Color(0xFFE2B77E)
private val CardboardDark = Color(0xFFC9955A)
private val Tape = Color(0xFFF3DDB8)
private val KeyGold = Color(0xFFF5B83D)
private val KeyGoldDark = Color(0xFFD9982A)
private val Good = Color(0xFF16A34A)
private val Warn = Color(0xFFF59E0B)

/**
 * One illustration on a soft round background. Purely decorative: the title
 * next to it says the same, so it carries no content description.
 */
@Composable
fun AssistantIllustration(art: AssistantArt, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val halo = scheme.primaryContainer
    val accent = scheme.primary
    val onAccent = scheme.onPrimary
    val soft = scheme.tertiary.copy(alpha = 0.35f)
    val ring = scheme.surface
    Canvas(modifier = modifier) {
        // Everything is laid out on a 200 x 200 board and scaled to the space given.
        val s = size.minDimension / 200f
        scale(s, s, pivot = Offset.Zero) {
            drawCircle(halo, radius = 92f, center = Offset(100f, 100f))
            drawCircle(soft, radius = 7f, center = Offset(30f, 62f))
            drawCircle(accent.copy(alpha = 0.25f), radius = 5f, center = Offset(172f, 138f))
            drawCircle(soft, radius = 4f, center = Offset(150f, 22f))
            when (art) {
                AssistantArt.WELCOME -> {
                    pack(Offset(86f, 124f), 92f, 70f)
                    bubble(Offset(132f, 66f), 76f, 50f, accent, onAccent, tailLeft = true)
                }
                AssistantArt.PERMISSIONS -> {
                    pack(Offset(96f, 118f), 96f, 74f)
                    toggle(Offset(140f, 60f), accent, onAccent, ring)
                }
                AssistantArt.PREPARING -> {
                    pack(Offset(100f, 112f), 96f, 74f)
                    cloudArrow(Offset(100f, 46f), accent)
                }
                AssistantArt.PROBLEM -> {
                    pack(Offset(96f, 116f), 96f, 74f)
                    badge(Offset(144f, 66f), 26f, Warn, ring)
                    // An exclamation mark.
                    drawLine(Color.White, Offset(144f, 53f), Offset(144f, 69f), strokeWidth = 6f, cap = StrokeCap.Round)
                    drawCircle(Color.White, radius = 3.4f, center = Offset(144f, 79f))
                }
                AssistantArt.CONNECT -> {
                    bubble(Offset(82f, 80f), 92f, 60f, accent, onAccent, tailLeft = true)
                    key(Offset(132f, 132f), ring)
                }
                AssistantArt.DONE -> {
                    pack(Offset(94f, 116f), 96f, 74f)
                    badge(Offset(144f, 66f), 26f, Good, ring)
                    val check = Path().apply {
                        moveTo(132f, 67f); lineTo(141f, 76f); lineTo(157f, 57f)
                    }
                    drawPath(check, Color.White, style = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/** A parcel seen from the front: body, lid, a strip of tape and a label. */
private fun DrawScope.pack(center: Offset, w: Float, h: Float) {
    val left = center.x - w / 2
    val top = center.y - h / 2
    val lid = h * 0.26f
    drawRoundRect(Cardboard, Offset(left, top), Size(w, h), CornerRadius(10f))
    drawRoundRect(CardboardDark, Offset(left - 4f, top), Size(w + 8f, lid), CornerRadius(8f))
    drawRect(Tape, Offset(center.x - 8f, top), Size(16f, h * 0.62f))
    drawRoundRect(Color.White.copy(alpha = 0.9f), Offset(left + w * 0.58f, top + h * 0.62f), Size(w * 0.3f, h * 0.22f), CornerRadius(3f))
    drawLine(CardboardDark, Offset(left + w * 0.63f, top + h * 0.7f), Offset(left + w * 0.83f, top + h * 0.7f), strokeWidth = 2.5f, cap = StrokeCap.Round)
    drawLine(CardboardDark, Offset(left + w * 0.63f, top + h * 0.77f), Offset(left + w * 0.76f, top + h * 0.77f), strokeWidth = 2.5f, cap = StrokeCap.Round)
}

/** A chat bubble with three dots. */
private fun DrawScope.bubble(center: Offset, w: Float, h: Float, fill: Color, dots: Color, tailLeft: Boolean) {
    val left = center.x - w / 2
    val top = center.y - h / 2
    val tailX = if (tailLeft) left + w * 0.22f else left + w * 0.78f
    val dir = if (tailLeft) -1f else 1f
    val tail = Path().apply {
        moveTo(tailX - 9f, top + h - 3f)
        lineTo(tailX + 9f, top + h - 3f)
        lineTo(tailX + dir * 10f, top + h + 14f)
        close()
    }
    drawPath(tail, fill)
    drawRoundRect(fill, Offset(left, top), Size(w, h), CornerRadius(h * 0.36f))
    for (i in -1..1) drawCircle(dots, radius = h * 0.085f, center = Offset(center.x + i * w * 0.2f, center.y))
}

/** A switch that is on. */
private fun DrawScope.toggle(center: Offset, fill: Color, knob: Color, ring: Color) {
    drawRoundRect(ring, Offset(center.x - 33f, center.y - 20f), Size(66f, 40f), CornerRadius(20f))
    drawRoundRect(fill, Offset(center.x - 29f, center.y - 16f), Size(58f, 32f), CornerRadius(16f))
    drawCircle(knob, radius = 11f, center = Offset(center.x + 13f, center.y))
}

private fun DrawScope.badge(center: Offset, radius: Float, fill: Color, ring: Color) {
    drawCircle(ring, radius + 4f, center)
    drawCircle(fill, radius, center)
}

/** An arrow going up into a line: "uploading". */
private fun DrawScope.cloudArrow(center: Offset, color: Color) {
    val stroke = Stroke(7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val arrow = Path().apply {
        moveTo(center.x, center.y + 16f); lineTo(center.x, center.y - 14f)
        moveTo(center.x - 12f, center.y - 3f); lineTo(center.x, center.y - 15f); lineTo(center.x + 12f, center.y - 3f)
    }
    drawPath(arrow, color, style = stroke)
}

/** A key, tilted, with a light edge so it reads on the bubble and on the halo. */
private fun DrawScope.key(center: Offset, ring: Color) {
    rotate(-38f, center) {
        fun shape(color: Color, grow: Float) {
            drawCircle(color, radius = 19f + grow, center = Offset(center.x - 26f, center.y))
            drawRoundRect(color, Offset(center.x - 12f, center.y - 5.5f - grow), Size(58f + grow, 11f + 2 * grow), CornerRadius(5f))
            drawRoundRect(color, Offset(center.x + 22f - grow, center.y), Size(8f + 2 * grow, 15f + grow), CornerRadius(3f))
            drawRoundRect(color, Offset(center.x + 36f - grow, center.y), Size(8f + 2 * grow, 11f + grow), CornerRadius(3f))
        }
        shape(ring, 4f)
        shape(KeyGold, 0f)
        drawCircle(KeyGoldDark, radius = 19f, center = Offset(center.x - 26f, center.y), style = Stroke(3f))
        drawCircle(ring, radius = 7f, center = Offset(center.x - 30f, center.y))
    }
}
