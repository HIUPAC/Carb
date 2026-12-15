package com.flair.personal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.flair.personal.FlairTokenDay
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlin.math.ln

private val dayLabels = listOf("一", "二", "三", "四", "五", "六", "日")
private val dayFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", Locale.SIMPLIFIED_CHINESE)

@Composable
internal fun TokenHeatmap(days: List<FlairTokenDay>) {
    val palette = LocalFlairPalette.current
    val heatColors = remember(palette) {
        listOf(0f, 0.22f, 0.44f, 0.70f, 0.96f).map { lerp(palette.active, palette.chart, it) }
    }
    val today = LocalDate.now()
    val firstDay = today.minusWeeks(11).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val datedDays = remember(days) {
        days.associateBy(FlairTokenDay::date)
    }
    var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val shape = RoundedCornerShape(4.dp)
    val selected = selectedDate?.let(LocalDate::parse)?.takeIf { it in firstDay..today } ?: today
    val max = remember(datedDays, firstDay, today) {
        datedDays.values.filter { it.date >= firstDay.toString() && it.date <= today.toString() }
            .maxOfOrNull { it.totalTokens } ?: 0L
    }
    val countFormatter = remember { NumberFormat.getIntegerInstance(Locale.SIMPLIFIED_CHINESE) }
    LaunchedEffect(firstDay) {
        if (selectedDate == null) {
            val end = snapshotFlow { scroll.maxValue }.first { it != Int.MAX_VALUE }
            scroll.scrollTo(end)
        }
    }
    GlassCard(Modifier.fillMaxWidth(), tilt = false) {
        val selectedDay = datedDays[selected.toString()]
        Text("Token 用量", color = Pearl, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text("统计此手机上 Carb 收到的模型用量回执。点按日期查看明细。", color = Mist, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(10.dp))
        Text(selected.format(dayFormatter), color = Pearl, style = MaterialTheme.typography.titleSmall)
        if (selectedDay != null && selectedDay.requests > 0) {
            Text(
                "总计 ${countFormatter.format(selectedDay.totalTokens)} Token · ${selectedDay.requests} 次有用量回执的请求",
                color = Lilac, style = MaterialTheme.typography.bodyMedium
            )
            val input = selectedDay.inputTokens?.let { countFormatter.format(it) } ?: "未完整返回"
            val output = selectedDay.outputTokens?.let { countFormatter.format(it) } ?: "未完整返回"
            Text("输入 $input · 输出 $output", color = Mist, style = MaterialTheme.typography.bodySmall)
        } else {
            Text("当天暂无服务商返回的用量。", color = Mist, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Spacer(Modifier.height(18.dp))
                dayLabels.forEach { day ->
                    Box(Modifier.width(17.dp).height(29.dp), contentAlignment = Alignment.Center) {
                        Text(day, color = Mist, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Row(
                Modifier.weight(1f).horizontalScroll(scroll).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                repeat(12) { index ->
                    val monday = firstDay.plusWeeks(index.toLong())
                    val monthDay = (0L..6L).map { monday.plusDays(it) }.firstOrNull { it.dayOfMonth == 1 }
                    val monthLabel = monthDay?.let { "${it.monthValue}月" }
                        ?: if (index == 0) "${firstDay.monthValue}月" else ""
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.width(29.dp).height(18.dp), contentAlignment = Alignment.CenterStart) {
                            Text(monthLabel, color = Mist, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                        }
                        dayLabels.indices.forEach { row ->
                            val date = monday.plusDays(row.toLong())
                            val day = datedDays[date.toString()]
                            if (date > today) Spacer(Modifier.size(29.dp))
                            else {
                                val total = day?.totalTokens ?: 0L
                                val intensity = if (total <= 0L || max <= 0L) 0
                                else (1 + (ln(1.0 + total) / ln(1.0 + max) * 3).toInt())
                                    .coerceIn(1, heatColors.lastIndex)
                                val isSelected = selected == date
                                val amount = if (day == null) "暂无用量回执" else "${countFormatter.format(total)} Token"
                                Box(
                                    Modifier.size(29.dp).clip(shape)
                                        .background(heatColors[intensity])
                                        .border(if (isSelected) 2.dp else 1.dp, if (isSelected) palette.text else Color.Transparent, shape)
                                        .selectable(isSelected, role = Role.Button) { selectedDate = date.toString() }
                                        .semantics { contentDescription = "${date.format(dayFormatter)}，$amount" }
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("少", color = Mist, style = MaterialTheme.typography.labelSmall)
            heatColors.forEach { color ->
                Spacer(Modifier.width(4.dp))
                Box(Modifier.size(11.dp).background(color, shape))
            }
            Spacer(Modifier.width(4.dp))
            Text("多", color = Mist, style = MaterialTheme.typography.labelSmall)
        }
    }
}
