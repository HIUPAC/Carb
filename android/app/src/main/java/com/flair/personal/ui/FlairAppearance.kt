package com.flair.personal.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

internal data class FlairPalette(
    val dark: Boolean,
    val ground: Color,
    val surface: Color,
    val raised: Color,
    val active: Color,
    val border: Color,
    val text: Color,
    val muted: Color,
    val primary: Color,
    val onPrimary: Color,
    val positive: Color,
    val negative: Color,
    val chart: Color,
    val glow: Color
) {
    fun colorScheme() = if (dark) darkColorScheme(
        primary = primary, onPrimary = onPrimary, secondary = positive,
        background = ground, onBackground = text, surface = surface, onSurface = text,
        surfaceVariant = raised, onSurfaceVariant = muted, outline = border, error = negative,
        primaryContainer = active, onPrimaryContainer = text, secondaryContainer = active, onSecondaryContainer = text,
        surfaceContainerLowest = ground, surfaceContainerLow = surface, surfaceContainer = raised,
        surfaceContainerHigh = raised, surfaceContainerHighest = active
    ) else lightColorScheme(
        primary = primary, onPrimary = onPrimary, secondary = positive,
        background = ground, onBackground = text, surface = surface, onSurface = text,
        surfaceVariant = raised, onSurfaceVariant = muted, outline = border, error = negative,
        primaryContainer = active, onPrimaryContainer = text, secondaryContainer = active, onSecondaryContainer = text,
        surfaceContainerLowest = ground, surfaceContainerLow = surface, surfaceContainer = raised,
        surfaceContainerHigh = raised, surfaceContainerHighest = active
    )
}

internal val DarkFlair = FlairPalette(
    dark = true,
    ground = Color(0xFF0F0F0F), surface = Color(0xFF1A1A1A),
    raised = Color(0xFF222222), active = Color(0xFF2B2B2B), border = Color(0xFF333333),
    text = Color(0xFFEDEDED), muted = Color(0xFFA3A3A3), primary = Color(0xFFF2F2F2),
    onPrimary = Color(0xFF101010), positive = Color(0xFF6FBF8E), negative = Color(0xFFE5687A),
    chart = Color(0xFF65B8FF), glow = Color(0xFF65B8FF)
)

internal val LightFlair = FlairPalette(
    dark = false,
    ground = Color(0xFFFDFDFD), surface = Color(0xFFFAFAFA),
    raised = Color(0xFFF5F5F6), active = Color(0xFFECECEF), border = Color(0xFFDEDEE2),
    text = Color(0xFF27272A), muted = Color(0xFF52525B), primary = Color(0xFF18181B),
    onPrimary = Color(0xFFFFFFFF), positive = Color(0xFF16803C), negative = Color(0xFFBE123C),
    chart = Color(0xFF2D72DC), glow = Color(0xFF2D72DC)
)

internal val LocalFlairPalette = compositionLocalOf { DarkFlair }

internal val Ink: Color @Composable get() = LocalFlairPalette.current.onPrimary
internal val Glass: Color @Composable get() = LocalFlairPalette.current.surface
internal val Mist: Color @Composable get() = LocalFlairPalette.current.muted
internal val Pearl: Color @Composable get() = LocalFlairPalette.current.text
internal val Lilac: Color @Composable get() = LocalFlairPalette.current.primary
internal val Cyan: Color @Composable get() = LocalFlairPalette.current.positive
internal val Line: Color @Composable get() = LocalFlairPalette.current.border

@Composable
internal fun PageShimmer(modifier: Modifier = Modifier) {
    if (!LocalFlairMotion.current) return
    val palette = LocalFlairPalette.current
    val transition = rememberInfiniteTransition(label = "page shimmer")
    val position by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(tween(6400, easing = LinearEasing), RepeatMode.Restart),
        label = "page shimmer sweep"
    )
    Box(modifier.drawBehind {
        val x = size.width * position
        val span = size.width * 0.27f
        val light = if (palette.dark) Color.White else palette.glow
        drawRect(Brush.linearGradient(
            0f to Color.Transparent,
            0.38f to palette.glow.copy(alpha = if (palette.dark) 0.06f else 0.04f),
            0.49f to light.copy(alpha = if (palette.dark) 0.13f else 0.08f),
            0.58f to palette.chart.copy(alpha = if (palette.dark) 0.07f else 0.04f),
            1f to Color.Transparent,
            start = Offset(x - span, size.height * 0.58f),
            end = Offset(x + span, size.height * 0.42f)
        ))
    })
}
