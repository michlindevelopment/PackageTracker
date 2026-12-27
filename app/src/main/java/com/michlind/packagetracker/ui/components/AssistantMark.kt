package com.michlind.packagetracker.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.michlind.packagetracker.R

/** The badge's fill. One fixed blue that reads on light and dark cards. */
private val AssistantBlue = Color(0xFF2563EB)

/**
 * Marks a package the user's assistant added: a round blue badge with a white
 * robot head, ringed in the surface colour so it stands off any photo. Sits in
 * the bottom-right corner of the package image in lists.
 */
@Composable
fun AssistantMark(modifier: Modifier = Modifier, size: Dp = 22.dp) {
    val description = stringResource(R.string.assistant_mark_description)
    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = description }
            .background(MaterialTheme.colorScheme.surface, CircleShape)
            .padding(1.5.dp)
            .background(AssistantBlue, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        AssistantRobotIcon(modifier = Modifier.size(size * 0.62f), tint = Color.White)
    }
}

/**
 * How far [AssistantMark] sits from the image's bottom-right corner, so the
 * rounded clip of the image never cuts into it.
 */
fun assistantMarkInset(size: Dp): Dp = if (size < 20.dp) 2.dp else 4.dp

/**
 * The bare robot head of [AssistantMark], drawn here (no asset): antenna with
 * a dot, rounded head with ears, two eyes and a mouth cut out of it. Size it
 * with [modifier].
 */
@Composable
fun AssistantRobotIcon(modifier: Modifier = Modifier, tint: Color = Color.White) {
    Canvas(
        // Offscreen so the eyes and mouth can be cut out of the head.
        modifier = modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    ) {
        val s = this.size.minDimension
        val left = (this.size.width - s) / 2f
        val top = (this.size.height - s) / 2f
        fun at(x: Float, y: Float) = Offset(left + x * s, top + y * s)

        // Antenna
        drawCircle(color = tint, radius = 0.085f * s, center = at(0.5f, 0.115f))
        drawLine(
            color = tint,
            start = at(0.5f, 0.16f),
            end = at(0.5f, 0.32f),
            strokeWidth = 0.08f * s
        )
        // Ears
        drawRoundRect(
            color = tint,
            topLeft = at(0.03f, 0.47f),
            size = Size(0.94f * s, 0.22f * s),
            cornerRadius = CornerRadius(0.05f * s)
        )
        // Head
        drawRoundRect(
            color = tint,
            topLeft = at(0.13f, 0.30f),
            size = Size(0.74f * s, 0.58f * s),
            cornerRadius = CornerRadius(0.16f * s)
        )
        // Eyes
        drawCircle(
            color = Color.Black,
            radius = 0.085f * s,
            center = at(0.36f, 0.52f),
            blendMode = BlendMode.Clear
        )
        drawCircle(
            color = Color.Black,
            radius = 0.085f * s,
            center = at(0.64f, 0.52f),
            blendMode = BlendMode.Clear
        )
        // Mouth
        drawLine(
            color = Color.Black,
            start = at(0.39f, 0.72f),
            end = at(0.61f, 0.72f),
            strokeWidth = 0.065f * s,
            cap = StrokeCap.Round,
            blendMode = BlendMode.Clear
        )
    }
}
