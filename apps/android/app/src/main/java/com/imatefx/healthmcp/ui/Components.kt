package com.imatefx.healthmcp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.imatefx.healthmcp.relay.RelayPhase

val CardShape = RoundedCornerShape(24.dp)

/** A rounded surface section with an optional icon + title header. */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    trailing: @Composable (RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = CardShape, color = container) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        IconTile(icon, size = 36.dp)
                        Box(Modifier.size(12.dp))
                    }
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    trailing?.invoke(this)
                }
            }
            content()
        }
    }
}

/** Small rounded tile holding an icon, used in section headers. */
@Composable
fun IconTile(
    icon: ImageVector,
    size: Dp = 40.dp,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    tint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.32f))
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.55f))
    }
}

/** Inline banner for warnings and errors inside a card or on its own. */
@Composable
fun Banner(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = AppIcons.Warning,
    container: Color = MaterialTheme.colorScheme.errorContainer,
    content: Color = MaterialTheme.colorScheme.onErrorContainer,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(container)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = content)
    }
}

/** The app mark: a heart with a pulse line through it, on a gradient tile. */
@Composable
fun AppMark(size: Dp = 44.dp) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.3f))
            .background(Brush.linearGradient(listOf(scheme.primary, scheme.tertiary))),
        contentAlignment = Alignment.Center,
    ) {
        val onPrimary = scheme.onPrimary
        Canvas(Modifier.size(size * 0.62f)) {
            val w = this.size.width
            val h = this.size.height
            val heart = Path().apply {
                moveTo(w * 0.5f, h * 0.92f)
                cubicTo(w * 0.1f, h * 0.62f, -w * 0.02f, h * 0.38f, w * 0.12f, h * 0.2f)
                cubicTo(w * 0.26f, h * 0.02f, w * 0.44f, h * 0.08f, w * 0.5f, h * 0.24f)
                cubicTo(w * 0.56f, h * 0.08f, w * 0.74f, h * 0.02f, w * 0.88f, h * 0.2f)
                cubicTo(w * 1.02f, h * 0.38f, w * 0.9f, h * 0.62f, w * 0.5f, h * 0.92f)
                close()
            }
            drawPath(heart, onPrimary.copy(alpha = 0.28f))
            val pulse = Path().apply {
                moveTo(0f, h * 0.52f)
                lineTo(w * 0.3f, h * 0.52f)
                lineTo(w * 0.4f, h * 0.32f)
                lineTo(w * 0.54f, h * 0.72f)
                lineTo(w * 0.64f, h * 0.46f)
                lineTo(w, h * 0.46f)
            }
            drawPath(
                pulse,
                onPrimary,
                style = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

/** Status color for a relay phase. */
@Composable
fun RelayPhase.color(): Color {
    val c = LocalStatusColors.current
    return when (this) {
        RelayPhase.CONNECTED -> c.connected
        RelayPhase.CONNECTING -> c.connecting
        RelayPhase.OFFLINE -> c.offline
    }
}

/**
 * The big status indicator: a solid core with a ring that breathes while connected and ripples faster while
 * connecting. [color] is the phase color; [icon] sits on the core.
 */
@Composable
fun StatusOrb(color: Color, animate: Boolean, fast: Boolean, icon: ImageVector, size: Dp = 64.dp) {
    val tint by animateColorAsState(color, tween(400), label = "orbColor")
    val transition = rememberInfiniteTransition(label = "orb")
    val period = if (fast) 1_100 else 2_400
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Restart),
        label = "ripple",
    )
    val breathe by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(period / 2, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breathe",
    )
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val r = this.size.minDimension / 2
            val center = Offset(this.size.width / 2, this.size.height / 2)
            if (animate) {
                // Two staggered rings expanding outwards and fading.
                for (offset in listOf(0f, 0.5f)) {
                    val p = (progress + offset) % 1f
                    drawCircle(
                        color = tint.copy(alpha = 0.35f * (1f - p)),
                        radius = r * (0.55f + 0.45f * p),
                        center = center,
                    )
                }
            } else {
                drawCircle(tint.copy(alpha = 0.14f), radius = r, center = center)
            }
            drawCircle(tint, radius = r * 0.5f * (if (animate) breathe else 1f), center = center)
        }
        val onTint = if (tint.luminance() > 0.4f) Color(0xFF07170F) else Color.White
        Icon(icon, contentDescription = null, tint = onTint, modifier = Modifier.size(size * 0.3f))
    }
}

/** A pill-shaped label, e.g. a host name or a small status. */
@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    content: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    mono: Boolean = false,
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(container)
            .heightIn(min = 32.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            fontFamily = if (mono) Mono else null,
            maxLines = 1,
        )
    }
}

/** Full-width primary action, 56 dp tall. */
@Composable
fun BigButton(text: String, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = RoundedCornerShape(18.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.size(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * Opens a web or mailto link in the user's browser or mail app (ACTION_VIEW; no Custom Tabs dependency).
 * Does nothing when no app can handle the link.
 */
@Composable
fun rememberLinkOpener(): (String) -> Unit {
    val uriHandler = LocalUriHandler.current
    return remember(uriHandler) { { url -> runCatching { uriHandler.openUri(url) } } }
}
