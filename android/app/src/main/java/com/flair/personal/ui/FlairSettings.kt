package com.flair.personal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flair.personal.BuildConfig
import com.flair.personal.FlairActions
import com.flair.personal.FlairUiState

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun SettingsPanel(
    state: FlairUiState,
    actions: FlairActions,
    onClose: () -> Unit,
    onAvatar: () -> Unit,
    modifier: Modifier,
    radius: Dp
) {
    LiquidSurface(modifier.fillMaxSize(), radius) {
        Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("设置", color = Pearl, style = MaterialTheme.typography.headlineMedium)
                IconControl(Icons.Default.Close, "关闭设置", onClose)
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ProfileSettings(state, actions, onAvatar)
                AppearanceSettings(state, actions)
                ModelConnections(state, actions)
                GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                    Text("Carb ${BuildConfig.VERSION_NAME} · Android", color = Pearl, style = MaterialTheme.typography.titleMedium)
                    Text("使用你配置的模型和 Android 本地工具。模型用量和费用由所选服务商管理。", color = Mist)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ElasticButton("联系我们", { actions.openProductPage(false) })
                        ElasticButton("检查更新", { actions.openProductPage(true) })
                    }
                }
                TokenHeatmap(state.tokenDays)
                InstalledAppsSettings(state, actions)
                DefaultCalendar(state, actions)
                GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                    Text("设备验证", color = Pearl, style = MaterialTheme.typography.titleMedium)
                    if (state.deviceInfo.isNotBlank()) {
                        Text(state.deviceInfo, color = Mist, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(6.dp))
                    OfficeDiagnostics(state.officeChecks)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ElasticButton(
                            "重新检查 Office",
                            actions::runOfficeChecks,
                            enabled = !state.isRunning && state.officeChecks.none { it.status == "running" }
                        )
                        ElasticButton("生成 PDF", { actions.runDeviceCheck("pdf") }, enabled = !state.isRunning)
                        ElasticButton("发送笔记", { actions.runDeviceCheck("note") }, enabled = !state.isRunning)
                        ElasticButton("添加测试提醒", { actions.runDeviceCheck("calendar") }, enabled = !state.isRunning)
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultCalendar(state: FlairUiState, actions: FlairActions) {
    GlassCard(Modifier.fillMaxWidth(), tilt = false) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("默认日历", color = Pearl, style = MaterialTheme.typography.titleMedium)
            ElasticButton("选择日历", actions::loadCalendars)
        }
        if (state.calendars.isEmpty()) {
            Text("从手机的可写日历中选择一个。", color = Mist, style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.selectableGroup()) {
            state.calendars.forEach { calendar ->
                val selected = state.defaultCalendarId == calendar.id
                Row(
                    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                        actions.selectCalendar(calendar.id)
                    }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 8.dp))
                    Column {
                        Text(calendar.name, color = Pearl)
                        if (calendar.accountName.isNotBlank()) {
                            Text(calendar.accountName, color = Mist, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
