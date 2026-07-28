package org.ushastoe.atvremote.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.withTimeoutOrNull

private const val INITIAL_REPEAT_DELAY_MS = 380L
private const val REPEAT_INTERVAL_MS = 110L

enum class Arrow { Up, Down, Left, Right }

/**
 * A remote button.
 *
 * Presses fire on touch-down rather than on release: a remote that waits for you to lift
 * your finger feels broken, and holding a direction should scroll, so [repeat] keeps
 * firing while the finger stays down.
 */
@Composable
fun RemoteKey(
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    container: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    repeat: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, spring(), label = "keyScale")
    val background by animateColorAsState(
        if (pressed) MaterialTheme.colorScheme.primaryContainer else container,
        label = "keyColor",
    )

    Box(
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .background(background)
            .pointerInput(repeat) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onPress()

                    if (repeat) {
                        var interval = INITIAL_REPEAT_DELAY_MS
                        var released = false
                        while (!released) {
                            withTimeoutOrNull(interval) {
                                waitForUpOrCancellation()
                                released = true
                            }
                            if (!released) {
                                onPress()
                                interval = REPEAT_INTERVAL_MS
                            }
                        }
                    } else {
                        waitForUpOrCancellation()
                    }
                    pressed = false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides contentColor,
            content = { content() },
        )
    }
}

/** A labelled key for the rows below the pad. */
@Composable
fun LabelKey(
    label: String,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    repeat: Boolean = false,
) {
    RemoteKey(
        onPress = onPress,
        modifier = modifier,
        container = container,
        contentColor = contentColor,
        repeat = repeat,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * The directional pad: one circular surface with four arrow zones around a central OK.
 */
@Composable
fun DPad(
    onDirection: (Arrow) -> Unit,
    onCenter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val arrowColor = MaterialTheme.colorScheme.onSurfaceVariant

        ArrowKey(Arrow.Up, arrowColor, Modifier.align(Alignment.TopCenter)) { onDirection(Arrow.Up) }
        ArrowKey(Arrow.Down, arrowColor, Modifier.align(Alignment.BottomCenter)) { onDirection(Arrow.Down) }
        ArrowKey(Arrow.Left, arrowColor, Modifier.align(Alignment.CenterStart)) { onDirection(Arrow.Left) }
        ArrowKey(Arrow.Right, arrowColor, Modifier.align(Alignment.CenterEnd)) { onDirection(Arrow.Right) }

        RemoteKey(
            onPress = onCenter,
            modifier = Modifier.size(104.dp),
            container = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
            Text("OK", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ArrowKey(
    arrow: Arrow,
    color: Color,
    modifier: Modifier,
    onPress: () -> Unit,
) {
    RemoteKey(
        onPress = onPress,
        modifier = modifier.size(76.dp),
        container = Color.Transparent,
        repeat = true,
    ) {
        Canvas(Modifier.size(20.dp)) { drawArrow(arrow, color) }
    }
}

private fun DrawScope.drawArrow(arrow: Arrow, color: Color) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        when (arrow) {
            Arrow.Up -> {
                moveTo(w * 0.1f, h * 0.72f); lineTo(w * 0.5f, h * 0.28f); lineTo(w * 0.9f, h * 0.72f)
            }

            Arrow.Down -> {
                moveTo(w * 0.1f, h * 0.28f); lineTo(w * 0.5f, h * 0.72f); lineTo(w * 0.9f, h * 0.28f)
            }

            Arrow.Left -> {
                moveTo(w * 0.72f, h * 0.1f); lineTo(w * 0.28f, h * 0.5f); lineTo(w * 0.72f, h * 0.9f)
            }

            Arrow.Right -> {
                moveTo(w * 0.28f, h * 0.1f); lineTo(w * 0.72f, h * 0.5f); lineTo(w * 0.28f, h * 0.9f)
            }
        }
    }
    drawPath(path, color, style = Stroke(width = w * 0.16f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
}

enum class MediaIcon { Power, PlayPause, Rewind, Forward }

/** A key showing one of the drawn glyphs. Avoids pulling in an icon font dependency. */
@Composable
fun IconKey(
    icon: MediaIcon,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    RemoteKey(onPress = onPress, modifier = modifier, container = container, contentColor = contentColor) {
        Canvas(Modifier.size(24.dp)) { drawMediaIcon(icon, contentColor) }
    }
}

private fun DrawScope.drawMediaIcon(icon: MediaIcon, color: Color) {
    val w = size.width
    val h = size.height
    when (icon) {
        MediaIcon.Power -> {
            drawArc(
                color = color,
                startAngle = -60f,
                sweepAngle = 300f,
                useCenter = false,
                topLeft = Offset(w * 0.15f, h * 0.15f),
                size = androidx.compose.ui.geometry.Size(w * 0.7f, h * 0.7f),
                style = Stroke(width = w * 0.12f, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
            drawLine(
                color = color,
                start = Offset(w * 0.5f, h * 0.08f),
                end = Offset(w * 0.5f, h * 0.45f),
                strokeWidth = w * 0.12f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }

        MediaIcon.PlayPause -> {
            drawPath(
                Path().apply {
                    moveTo(w * 0.08f, h * 0.18f); lineTo(w * 0.48f, h * 0.5f); lineTo(w * 0.08f, h * 0.82f); close()
                },
                color,
            )
            drawRect(color, Offset(w * 0.62f, h * 0.18f), androidx.compose.ui.geometry.Size(w * 0.1f, h * 0.64f))
            drawRect(color, Offset(w * 0.82f, h * 0.18f), androidx.compose.ui.geometry.Size(w * 0.1f, h * 0.64f))
        }

        MediaIcon.Rewind, MediaIcon.Forward -> {
            val flip = icon == MediaIcon.Rewind
            fun triangle(offsetX: Float) = Path().apply {
                if (flip) {
                    moveTo(w * (offsetX + 0.42f), h * 0.18f)
                    lineTo(w * offsetX, h * 0.5f)
                    lineTo(w * (offsetX + 0.42f), h * 0.82f)
                } else {
                    moveTo(w * offsetX, h * 0.18f)
                    lineTo(w * (offsetX + 0.42f), h * 0.5f)
                    lineTo(w * offsetX, h * 0.82f)
                }
                close()
            }
            drawPath(triangle(0.08f), color)
            drawPath(triangle(0.5f), color)
        }
    }
}

/** A row of equally sized keys. */
@Composable
fun KeyRow(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Small coloured dot used to show connection state. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(10.dp)) {
        drawCircle(color, radius = size.minDimension / 2, center = Offset(size.width / 2, size.height / 2))
    }
}

@Composable
fun FillBox(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center, content = content)
}
