package com.flair.personal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flair.personal.FlairUsagePoint
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ActivityChart(points: List<FlairUsagePoint>) {
    if (points.isEmpty()) return
    val palette = LocalFlairPalette.current
    var selected by remember(points) { mutableIntStateOf(points.lastIndex) }
    val motion = LocalFlairMotion.current
    val cursor by animateFloatAsState(
        selected.toFloat(),
        if (motion) spring(0.82f, Spring.StiffnessMediumLow) else snap(),
        label = "magnetic activity cursor"
    )
    val count = points[selected].count
    GlassCard(modifier = Modifier.fillMaxWidth(), tilt = false) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("近七日任务", color = Pearl, style = MaterialTheme.typography.titleMedium)
                Text(points[selected].day, color = Mist, style = MaterialTheme.typography.bodySmall)
            }
            RollingCount(count, motion)
        }
        Spacer(Modifier.height(14.dp))
        Canvas(
            Modifier.fillMaxWidth().height(86.dp)
                .pointerInput(points.size) {
                    detectTapGestures { position ->
                        val inset = 7.dp.toPx()
                        val span = (size.width - 2 * inset).coerceAtLeast(1f)
                        selected = ((position.x - inset) / span * points.lastIndex)
                            .roundToInt().coerceIn(points.indices)
                    }
                }
                .pointerInput(points.size) {
                    detectHorizontalDragGestures(
                        onDragStart = { position ->
                            val inset = 7.dp.toPx()
                            val span = (size.width - 2 * inset).coerceAtLeast(1f)
                            selected = ((position.x - inset) / span * points.lastIndex)
                                .roundToInt().coerceIn(points.indices)
                        }
                    ) { change, _ ->
                        val inset = 7.dp.toPx()
                        val span = (size.width - 2 * inset).coerceAtLeast(1f)
                        selected = ((change.position.x - inset) / span * points.lastIndex)
                            .roundToInt().coerceIn(points.indices)
                    }
                }
                .clearAndSetSemantics { contentDescription = "任务折线图，${points[selected].day} ${count} 项" }
        ) {
            val inset = 7.dp.toPx()
            val span = (size.width - inset * 2).coerceAtLeast(1f)
            val chartHeight = (size.height - inset * 2).coerceAtLeast(1f)
            val maximum = (points.maxOfOrNull { it.count } ?: 0).coerceAtLeast(1)
            val step = span / points.lastIndex.coerceAtLeast(1)
            val samples = points.mapIndexed { index, point ->
                Offset(inset + index * step, inset + chartHeight * (1f - point.count.toFloat() / maximum))
            }
            repeat(3) { guide ->
                val y = inset + (chartHeight / 2) * guide
                drawLine(palette.border.copy(alpha = 0.75f), Offset(inset, y), Offset(size.width - inset, y), 1.dp.toPx())
            }
            val path = Path().apply {
                moveTo(samples.first().x, samples.first().y)
                for (index in 1..samples.lastIndex) {
                    val left = samples[index - 1]
                    val right = samples[index]
                    val middle = (left.x + right.x) / 2
                    cubicTo(middle, left.y, middle, right.y, right.x, right.y)
                }
            }
            val area = Path().apply {
                addPath(path)
                lineTo(samples.last().x, size.height)
                lineTo(samples.first().x, size.height)
                close()
            }
            drawPath(area, Brush.verticalGradient(listOf(palette.chart.copy(alpha = 0.27f), Color.Transparent)))
            drawPath(path, palette.chart, style = Stroke(2.dp.toPx()))
            samples.forEach { drawCircle(palette.chart.copy(alpha = 0.64f), 2.5.dp.toPx(), it) }
            val cursorIndex = cursor.coerceIn(0f, points.lastIndex.toFloat())
            val left = cursorIndex.toInt()
            val right = (left + 1).coerceAtMost(samples.lastIndex)
            val x = inset + cursorIndex * step
            val fraction = cursorIndex - left
            val eased = fraction * fraction * (3f - 2f * fraction)
            val y = samples[left].y + (samples[right].y - samples[left].y) * eased
            drawLine(palette.chart.copy(alpha = 0.46f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            drawCircle(palette.chart.copy(alpha = 0.25f), 7.dp.toPx(), Offset(x, y))
            drawCircle(palette.text, 3.5.dp.toPx(), Offset(x, y))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            points.forEachIndexed { index, point ->
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { selected = index },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        point.day,
                        color = if (index == selected) Lilac else Mist,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun RollingCount(count: Int, motion: Boolean) {
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "${count} 项任务" },
        verticalAlignment = Alignment.Bottom
    ) {
        if (motion) {
            AnimatedContent(
                targetState = count,
                modifier = Modifier.clipToBounds(),
                transitionSpec = {
                    val direction = if (targetState >= initialState) 1 else -1
                    (slideInVertically(tween(210)) { it * direction } + fadeIn(tween(160)))
                        .togetherWith(slideOutVertically(tween(210)) { -it * direction } + fadeOut(tween(160)))
                        .using(SizeTransform(clip = true))
                },
                label = "scrolling task count"
            ) {
                Text(it.toString(), color = Pearl, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
            }
        } else {
            Text(count.toString(), color = Pearl, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.width(6.dp))
        Text("项", color = Mist, modifier = Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun SpringDrawer(
    onDismiss: () -> Unit,
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        BackHandler(onBack = onDismiss)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            val drawerHeight = maxHeight.coerceAtMost(416.dp)
            Box(Modifier.fillMaxSize().clickable(onClick = onDismiss).clearAndSetSemantics {})
            val motion = LocalFlairMotion.current
            val density = LocalDensity.current
            val collapsed = with(density) { (drawerHeight * 0.34f).toPx() }
            val closed = with(density) { (drawerHeight + 24.dp).toPx() }
            val distance = rememberDrawerAnimation(motion, closed)
            var drag by remember { mutableStateOf<Float?>(null) }
            var target by remember { mutableFloatStateOf(0f) }
            var velocity by remember { mutableFloatStateOf(0f) }
            var settlement by remember { mutableIntStateOf(0) }
            LaunchedEffect(settlement) {
                val start = drag
                if (start != null) distance.snapTo(start)
                drag = null
                if (motion) distance.animateTo(
                    target, spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessMediumLow),
                    initialVelocity = velocity
                )
                else distance.snapTo(target)
                if (target == closed) onDismiss()
            }
            LiquidSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .height(drawerHeight)
                    .navigationBarsPadding()
                    .then(Modifier.drawerOffset { drag ?: distance.value }),
                radius = 30.dp
            ) {
                Column(Modifier.fillMaxWidth()) {
                    val handle = Modifier.pointerInput(collapsed, closed, motion) {
                        val tracker = VelocityTracker()
                        var raw = 0f
                        detectVerticalDragGestures(
                            onDragStart = {
                                tracker.resetTracking()
                                raw = drag ?: distance.value
                                drag = raw
                            },
                            onDragCancel = {
                                velocity = 0f
                                target = if (raw < collapsed / 2) 0f else collapsed
                                settlement++
                            },
                            onDragEnd = {
                                val speed = tracker.calculateVelocity().y.coerceIn(-7_000f, 7_000f)
                                val projected = raw + speed * 0.17f
                                val anchors = listOf(0f, collapsed, closed)
                                velocity = speed
                                target = anchors.minBy { abs(projected - it) }
                                settlement++
                            }
                        ) { change, delta ->
                            raw += delta
                            tracker.addPosition(change.uptimeMillis, Offset(0f, raw))
                            drag = when {
                                !motion -> raw.coerceIn(0f, closed)
                                raw < 0f -> raw * 0.25f
                                raw > collapsed -> collapsed + (raw - collapsed) * 0.54f
                                else -> raw
                            }
                        }
                    }
                    Box(
                        Modifier.fillMaxWidth().height(40.dp).then(handle)
                            .clickable(role = Role.Button) {
                                target = if (target == 0f) collapsed else 0f
                                velocity = 0f
                                settlement++
                            }
                            .semantics { contentDescription = "展开或收起抽屉" },
                        contentAlignment = Alignment.Center
                    ) {
                        Spacer(Modifier.size(width = 36.dp, height = 4.dp).background(Mist, CircleShape))
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(title, color = Pearl, style = MaterialTheme.typography.titleLarge)
                        ElasticButton("关闭", onClick = {
                            velocity = 0f
                            target = closed
                            settlement++
                        })
                    }
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberDrawerAnimation(motion: Boolean, closed: Float) = remember {
    Animatable(if (motion) closed else 0f)
}

private fun Modifier.drawerOffset(offset: () -> Float): Modifier =
    this.then(Modifier.offset { IntOffset(0, offset().roundToInt()) })
