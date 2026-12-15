package com.flair.personal.ui

import android.content.Context
import android.database.ContentObserver
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.qmdeve.liquidglass.widget.LiquidGlassView
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

internal val LocalFlairMotion = compositionLocalOf { true }
internal val LocalFlairGlow = compositionLocalOf { false }
internal val LocalGlowPhase = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }
internal val LocalFlairGlassStyle = compositionLocalOf { GlassStyle.LIQUID }

internal enum class GlassStyle(
    val label: String,
    val blur: Float,
    val refractionHeight: Float,
    val refractionOffset: Float,
    val tintAlpha: Float,
    val dispersion: Float,
    val lightStrength: Float
) {
    LIQUID("液态玻璃", 12f, 21f, 62f, 0.25f, 0.28f, 0.23f),
    FROSTED("磨砂玻璃", 32f, 12f, 20f, 0.58f, 0f, 0.10f);

    companion object {
        fun fromPreference(value: String) = entries.firstOrNull { it.name == value } ?: LIQUID
    }
}

@Composable
internal fun systemMotionEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun readEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(true)
    var enabled by remember(resolver) { mutableStateOf(readEnabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = readEnabled()
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer
            )
        }.isSuccess
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

@Composable
internal fun rememberGlowPhase(animated: Boolean): State<Float> {
    if (!animated) return remember { mutableFloatStateOf(0f) }
    val transition = rememberInfiniteTransition(label = "Flair night glow")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(11_000, easing = LinearEasing), RepeatMode.Restart),
        label = "Flair glow phase"
    )
}

@Composable
internal fun GlassCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    radius: Dp = 24.dp,
    tilt: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalFlairPalette.current
    val motion = LocalFlairMotion.current
    val glow = LocalFlairGlow.current && highlighted
    val phase = LocalGlowPhase.current
    val shape = RoundedCornerShape(radius)
    var touch by remember { mutableStateOf<Offset?>(null) }
    val rotationX by animateFloatAsState(
        if (motion) (touch?.y ?: 0f) * -7f else 0f,
        if (touch == null) spring(0.62f, Spring.StiffnessMediumLow) else spring(stiffness = Spring.StiffnessHigh),
        label = "card pitch"
    )
    val rotationY by animateFloatAsState(
        if (motion) (touch?.x ?: 0f) * 8f else 0f,
        if (touch == null) spring(0.62f, Spring.StiffnessMediumLow) else spring(stiffness = Spring.StiffnessHigh),
        label = "card yaw"
    )
    val reflection by animateFloatAsState(
        if (touch == null) 0f else 1f,
        if (motion) spring(stiffness = Spring.StiffnessMedium) else snap(),
        label = "card reflection"
    )
    var lightCenter by remember { mutableStateOf(Offset.Zero) }
    val touchModifier = if (motion && tilt) Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fun update(position: Offset) {
                if (size.width == 0 || size.height == 0) return
                lightCenter = position
                touch = Offset(
                    (position.x / size.width * 2f - 1f).coerceIn(-1f, 1f),
                    (position.y / size.height * 2f - 1f).coerceIn(-1f, 1f)
                )
            }
            update(down.position)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.pressed) update(change.position)
                } while (change.pressed)
            } finally {
                touch = null
            }
        }
    } else Modifier

    Box(modifier.then(touchModifier).graphicsLayer {
        this.rotationX = rotationX
        this.rotationY = rotationY
        cameraDistance = 24.dp.toPx()
    }.glowingOutline(radius, phase, glow, palette)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Brush.linearGradient(listOf(palette.raised, palette.surface, palette.ground)))
                .drawWithContent {
                    drawContent()
                    if (reflection > 0f && size.minDimension > 0) {
                        drawRect(
                            Brush.radialGradient(
                                listOf(palette.glow.copy(alpha = 0.19f * reflection), Color.Transparent),
                                center = lightCenter,
                                radius = size.maxDimension * 0.69f
                            )
                        )
                    }
                }
                .padding(18.dp),
            content = content
        )
    }
}

private fun Modifier.glowingOutline(radius: Dp, phase: State<Float>, glow: Boolean, palette: FlairPalette) = drawWithCache {
    val stroke = 1.dp.toPx()
    val corner = radius.toPx()
    val center = Offset(size.width / 2f, size.height / 2f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke * 1.35f
    }
    val colors = intArrayOf(
        palette.border.toArgb(), palette.glow.copy(alpha = 0.75f).toArgb(), palette.border.toArgb(),
        palette.chart.copy(alpha = 0.66f).toArgb(), palette.border.toArgb()
    )
    val shader = SweepGradient(center.x, center.y, colors, null)
    val rotation = Matrix()
    val halo = Brush.radialGradient(
        listOf(palette.glow, palette.chart.copy(alpha = 0.32f), Color.Transparent),
        center = Offset(center.x, size.height),
        radius = (size.width * 0.50f).coerceAtLeast(1f)
    )
    onDrawWithContent {
        val angle = if (glow) phase.value else 0f
        if (glow) {
            val breath = 0.12f + 0.10f * (0.5f + 0.5f * sin(angle * 2 * PI).toFloat())
            drawOval(
                brush = halo,
                topLeft = Offset(-size.width * 0.06f, size.height - 44.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width * 1.12f, 74.dp.toPx()),
                alpha = breath
            )
        }
        drawContent()
        if (glow) {
            rotation.setRotate(360f * angle, center.x, center.y)
            shader.setLocalMatrix(rotation)
            paint.shader = shader
            drawContext.canvas.nativeCanvas.drawRoundRect(
                stroke / 2, stroke / 2, size.width - stroke / 2, size.height - stroke / 2,
                corner, corner, paint
            )
        } else {
            drawRoundRect(
                color = palette.border,
                cornerRadius = CornerRadius(corner),
                style = Stroke(stroke)
            )
        }
    }
}

@Composable
internal fun ElasticButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false
) {
    val palette = LocalFlairPalette.current
    val shape = RoundedCornerShape(50)
    Box(
        modifier.defaultMinSize(minHeight = 48.dp)
            .elasticClick(enabled = enabled, onClick = onClick)
            .clip(shape)
            .background(
                when {
                    !enabled -> Line.copy(alpha = 0.46f)
                    primary -> Lilac
                    else -> palette.active
                }
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (!enabled) Mist.copy(alpha = 0.68f) else if (primary) Ink else Pearl,
            style = MaterialTheme.typography.labelLarge
        )
    }
}

internal fun Modifier.elasticClick(
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = composed {
    val motion = LocalFlairMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && motion) 0.96f else 1f,
        if (motion) spring(
            dampingRatio = if (pressed) 0.78f else 0.52f,
            stiffness = Spring.StiffnessMedium
        ) else snap(),
        label = "button spring"
    )
    val shadow by animateFloatAsState(
        if (pressed) 0.34f else 0f,
        if (motion) tween(100, easing = FastOutSlowInEasing) else snap(),
        label = "button inset"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.clip(RoundedCornerShape(50))
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .drawWithContent {
            drawContent()
            if (shadow > 0f && size.height > 0f) {
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = shadow),
                        0.18f to Color.Transparent,
                        0.83f to Color.Transparent,
                        1f to Color.Black.copy(alpha = shadow * 0.56f)
                    )
                )
            }
        }
}

internal fun Modifier.stagger(index: Int): Modifier = composed {
    val motion = LocalFlairMotion.current
    val entrance = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (!motion) entrance.snapTo(1f)
        else if (entrance.value < 1f) {
            delay(index.coerceAtMost(9) * 23L)
            entrance.animateTo(1f, spring(0.67f, Spring.StiffnessLow))
        }
    }
    graphicsLayer {
        alpha = entrance.value.coerceIn(0f, 1f)
        translationY = 14.dp.toPx() * (1f - entrance.value)
    }
}

@Composable
internal fun LiquidSurface(
    modifier: Modifier,
    radius: Dp,
    content: @Composable BoxScope.() -> Unit
) {
    val glow = LocalFlairGlow.current
    val palette = LocalFlairPalette.current
    val style = LocalFlairGlassStyle.current
    val glassBackground = Brush.linearGradient(
        listOf(
            lerp(palette.raised, if (glow) palette.glow else palette.text, style.lightStrength * 0.42f),
            palette.raised,
            if (style == GlassStyle.LIQUID) palette.ground else palette.surface
        )
    )
    Box(
        modifier
            .clip(RoundedCornerShape(radius))
            .background(glassBackground)
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AndroidView(
                factory = { LiquidBackdrop(it) },
                update = { it.configure(radius.value, glow, palette, style) },
                modifier = Modifier.matchParentSize()
            )
        }
        Box(Modifier.matchParentSize().drawBehind {
            drawRoundRect(palette.border, cornerRadius = CornerRadius(radius.toPx()), style = Stroke(1.dp.toPx()))
        })
        content()
    }
}

private class LiquidBackdrop(context: Context) : FrameLayout(context) {
    private val gradient = AmbientSample(context)
    private val source = FrameLayout(context)
    private val glass = LiquidGlassView(context)
    private var lastRadius = Float.NaN
    private var lastTint: Color? = null
    private var lastStyle: GlassStyle? = null

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        source.addView(gradient, matchParent())
        addView(source, matchParent())
        addView(glass, matchParent())
        glass.bind(source)
    }

    fun configure(radius: Float, glow: Boolean, palette: FlairPalette, style: GlassStyle) {
        val density = resources.displayMetrics.density
        if (lastRadius != radius) {
            lastRadius = radius
            glass.setCornerRadius(radius * density)
        }
        if (lastTint != palette.raised) {
            lastTint = palette.raised
            glass.setTintColorRed(palette.raised.red)
            glass.setTintColorGreen(palette.raised.green)
            glass.setTintColorBlue(palette.raised.blue)
        }
        if (lastStyle != style) {
            lastStyle = style
            glass.setRefractionHeight(style.refractionHeight * density)
            glass.setRefractionOffset(style.refractionOffset * density)
            glass.setBlurRadius((style.blur * density).coerceAtMost(50f))
            glass.setTintAlpha(style.tintAlpha)
            glass.setDispersion(style.dispersion)
        }
        gradient.setAppearance(glow, palette, style)
    }

    private fun matchParent() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}

private class AmbientSample(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var glow = true
    private var palette = DarkFlair
    private var style = GlassStyle.LIQUID

    fun setAppearance(value: Boolean, colors: FlairPalette, newStyle: GlassStyle) {
        if (glow == value && palette == colors && style == newStyle) return
        glow = value
        palette = colors
        style = newStyle
        refresh()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = refresh()

    private fun refresh() {
        if (width <= 0 || height <= 0) return
        val tint = if (glow) lerp(
            palette.raised, palette.glow, style.lightStrength * (if (palette.dark) 1f else 0.70f)
        )
        else palette.raised
        val colors = intArrayOf(tint.toArgb(), palette.surface.toArgb(), palette.ground.toArgb())
        paint.shader = RadialGradient(width * 0.22f, height * 0.15f, maxOf(width, height) * 0.94f, colors, null, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) = canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
}
