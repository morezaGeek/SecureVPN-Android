package com.vpnapp.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vpnapp.data.ConnectionState
import com.vpnapp.ui.theme.*
import kotlin.math.roundToInt

private data class CometSparkSpec(
    val yFraction: Float,
    val durationMs: Int,
    val offsetMs: Int,
    val radiusDp: Float,
    val tailDp: Float
)

private val CONNECTED_SPARKS = listOf(
    CometSparkSpec(0.22f, 2400,  150, 1.9f, 14f),
    CometSparkSpec(0.35f, 3100, 1300, 1.4f, 10f),
    CometSparkSpec(0.49f, 2100,  420, 2.2f, 17f),
    CometSparkSpec(0.58f, 2800, 1850, 1.6f, 12f),
    CometSparkSpec(0.72f, 2500,  780, 1.6f, 13f),
    CometSparkSpec(0.28f, 3300, 2600, 1.3f,  9f),
    CometSparkSpec(0.66f, 2900, 2350, 1.4f, 11f)
)

/**
 * Interactive sliding pill VPN toggle switch matching the SecureVPN Windows v2.0.51 design.
 * Supports tap/click, horizontal drag/swipe, and Android TV D-Pad focus + Enter activation.
 */
@Composable
fun ConnectionButton(
    connectionState: ConnectionState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    width: Dp = 136.dp,
    height: Dp = 68.dp
) {
    val dark = isAppInDarkTheme()
    val connected = connectionState == ConnectionState.CONNECTED
    val busy = connectionState == ConnectionState.CONNECTING ||
        connectionState == ConnectionState.DISCONNECTING

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val inset = 5.dp
    val thumbSize = height - inset * 2
    val maxTravelDp = width - thumbSize - inset * 2
    val density = LocalDensity.current
    val maxTravelPx = with(density) { maxTravelDp.toPx() }.coerceAtLeast(1f)

    val targetProgress = when {
        connected -> 1f
        busy -> 0.56f
        else -> 0f
    }
    var dragProgress by remember { mutableStateOf<Float?>(null) }
    val animatedProgress by animateFloatAsState(
        targetValue = dragProgress ?: targetProgress,
        animationSpec = if (dragProgress != null) snap() else spring(
            dampingRatio = 0.78f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "sliderThumb"
    )

    val pressScale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.97f
            focused -> 1.04f
            else -> 1f
        },
        animationSpec = tween(120),
        label = "sliderPress"
    )

    val trackStart by animateColorAsState(
        targetValue = when {
            connected -> Color(0xFF4785FF)
            busy -> Color(0xFF2B3B63)
            dark -> Color(0xFF1A202D)
            else -> Color(0xFFDCE3EE)
        },
        animationSpec = tween(320),
        label = "trackStart"
    )
    val trackEnd by animateColorAsState(
        targetValue = when {
            connected -> Color(0xFF7468F6)
            busy -> Color(0xFF4D589B)
            dark -> Color(0xFF252D3E)
            else -> Color(0xFFC7D2E2)
        },
        animationSpec = tween(320),
        label = "trackEnd"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> if (dark) Color.White else Color(0xFF0D47A1)
            connected -> Color(0xFFA5B4FC).copy(alpha = 0.72f)
            busy -> ConnectingAmber.copy(alpha = 0.72f)
            dark -> Color(0xFF94A3B8).copy(alpha = 0.28f)
            else -> Color(0xFF64748B).copy(alpha = 0.35f)
        },
        animationSpec = tween(220),
        label = "trackBorder"
    )

    val powerAlpha by animateFloatAsState(
        targetValue = if (connected) 0f else 1f,
        animationSpec = tween(220),
        label = "powerAlpha"
    )

    val actionLabel = when (connectionState) {
        ConnectionState.CONNECTED -> "Disconnect"
        ConnectionState.DISCONNECTING -> "Disconnecting..."
        ConnectionState.CONNECTING -> "Connecting..."
        else -> "Connect"
    }

    val latestConnected by rememberUpdatedState(connected)
    val latestEnabled by rememberUpdatedState(enabled && !busy)
    val latestOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = modifier
            .size(width = width, height = height)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .then(
                if (connected) {
                    Modifier.shadow(
                        elevation = 14.dp,
                        shape = RoundedCornerShape(999.dp),
                        ambientColor = Color(0xFF606CF8),
                        spotColor = Color(0xFF5B6CF9)
                    )
                } else Modifier
            )
            .clip(RoundedCornerShape(999.dp))
            .background(Brush.horizontalGradient(listOf(trackStart, trackEnd)))
            .border(
                width = if (focused) 3.dp else 1.5.dp,
                color = borderColor,
                shape = RoundedCornerShape(999.dp)
            )
            .semantics(mergeDescendants = true) {
                contentDescription = actionLabel
                stateDescription = if (connected) "Connected" else if (busy) actionLabel else "Disconnected"
            }
            .clickable(
                enabled = enabled && !busy,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onClickLabel = actionLabel,
                onClick = onClick
            )
            .pointerInput(maxTravelPx) {
                var startBase = 0f
                var totalDx = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        if (!latestEnabled) return@detectHorizontalDragGestures
                        startBase = if (latestConnected) 1f else 0f
                        totalDx = 0f
                        dragProgress = startBase
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (!latestEnabled || dragProgress == null) return@detectHorizontalDragGestures
                        change.consume()
                        totalDx += dragAmount
                        dragProgress = (startBase + totalDx / maxTravelPx).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        val finalPos = dragProgress
                        dragProgress = null
                        if (finalPos != null && latestEnabled) {
                            if (!latestConnected && finalPos >= 0.42f) {
                                latestOnClick()
                            } else if (latestConnected && finalPos <= 0.58f) {
                                latestOnClick()
                            }
                        }
                    },
                    onDragCancel = {
                        dragProgress = null
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        // Disconnected subtle slide chevrons cue
        if (!connected && !busy) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = (if (dark) Color(0xFF94A3B8) else Color(0xFF475569)).copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp)
                )
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = (if (dark) Color(0xFF94A3B8) else Color(0xFF475569)).copy(alpha = 0.32f),
                    modifier = Modifier
                        .offset(x = (-8).dp)
                        .size(18.dp)
                )
            }
        }

        // Connected comet / shooting-star sparkles gliding behind the glowing white orb
        if (connected) {
            ConnectedCometSparkles(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.62f)
                    .align(Alignment.CenterStart)
            )
        }

        // Sliding circular orb thumb
        Box(
            modifier = Modifier
                .padding(inset)
                .offset { IntOffset((animatedProgress * maxTravelPx).roundToInt(), 0) }
                .size(thumbSize)
                .shadow(
                    elevation = if (connected) 10.dp else 5.dp,
                    shape = CircleShape,
                    ambientColor = if (connected) Color.White else Color.Black,
                    spotColor = if (connected) Color.White else Color.Black
                )
                .clip(CircleShape)
                .background(
                    if (connected) {
                        Brush.radialGradient(listOf(Color.White, Color(0xFFF4F7FF)))
                    } else if (busy) {
                        Brush.radialGradient(listOf(Color.White, Color(0xFFFEF3C7)))
                    } else {
                        Brush.radialGradient(listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1)))
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            if (busy) {
                ConnectingThumbRing(Modifier.fillMaxSize())
            }
            if (powerAlpha > 0.02f) {
                Icon(
                    imageVector = Icons.Default.PowerSettingsNew,
                    contentDescription = null,
                    tint = if (busy) ConnectingAmber else Color(0xFF334155),
                    modifier = Modifier
                        .size(thumbSize * 0.44f)
                        .graphicsLayer {
                            alpha = powerAlpha
                            val s = 0.72f + 0.28f * powerAlpha
                            scaleX = s
                            scaleY = s
                        }
                )
            }
        }
    }
}

@Composable
private fun ConnectedCometSparkles(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "cometSparkles")
    // Each spark runs on its own independent 0f..1f cycle (with StartOffset) so it fades out
    // completely at 1f and re-enters invisibly at 0f with zero global loop reset or jump.
    val sparkProgresses = CONNECTED_SPARKS.mapIndexed { index, spark ->
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = spark.durationMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
                initialStartOffset = StartOffset(spark.offsetMs, StartOffsetType.FastForward)
            ),
            label = "cometSpark$index"
        )
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        CONNECTED_SPARKS.forEachIndexed { index, spark ->
            val t = sparkProgresses[index].value
            // Glide continuously from behind the white orb (right) leftward across the blue track.
            val headX = w * (0.98f - t * 0.92f)
            val y = h * spark.yFraction
            val fade = when {
                t < 0.18f -> {
                    val u = (t / 0.18f).coerceIn(0f, 1f)
                    u * u * (3f - 2f * u)
                }
                t > 0.74f -> {
                    val u = ((1f - t) / 0.26f).coerceIn(0f, 1f)
                    u * u * (3f - 2f * u)
                }
                else -> 1f
            }
            if (fade <= 0.005f) return@forEachIndexed

            val radiusPx = spark.radiusDp.dp.toPx()
            val tailPx = spark.tailDp.dp.toPx()

            // Luminous fading comet tail trailing behind the head (to the right)
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.82f * fade),
                        Color(0xFFDBEAFE).copy(alpha = 0.34f * fade),
                        Color.Transparent
                    ),
                    startX = headX,
                    endX = headX + tailPx
                ),
                start = Offset(headX, y),
                end = Offset(headX + tailPx, y),
                strokeWidth = radiusPx * 1.15f,
                cap = StrokeCap.Round
            )
            // Soft outer halo around spark head
            drawCircle(
                color = Color(0xFFE0E7FF).copy(alpha = 0.48f * fade),
                radius = radiusPx * 2.1f,
                center = Offset(headX, y)
            )
            // Bright pure-white spark head
            drawCircle(
                color = Color.White.copy(alpha = 0.96f * fade),
                radius = radiusPx,
                center = Offset(headX, y)
            )
        }
    }
}

@Composable
private fun ConnectingThumbRing(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "connectingThumb")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "thumbSpin"
    )
    Canvas(modifier.padding(3.dp).graphicsLayer { rotationZ = angle }) {
        drawArc(
            color = ConnectingAmber,
            startAngle = -90f,
            sweepAngle = 110f,
            useCenter = false,
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
