package com.flair.personal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flair.personal.FlairActions
import com.flair.personal.FlairOfficeCheck
import com.flair.personal.FlairUiState

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ProfileSettings(state: FlairUiState, actions: FlairActions, onAvatar: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth(), tilt = false) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AvatarImage(state.avatarId ?: 1, Modifier.size(48.dp), state.customAvatarUri)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(state.profileName.ifBlank { "个人资料" }, color = Pearl, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("用户名与头像", color = Mist, style = MaterialTheme.typography.bodySmall)
            }
            ElasticButton("改名", { editing = true })
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            ElasticButton("内置头像", onAvatar)
            ElasticButton("选择自定义头像", actions::pickCustomAvatar)
        }
    }
    if (editing) {
        var name by rememberSaveable { mutableStateOf(state.profileName) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("更改用户名") },
            text = {
                OutlinedTextField(
                    name,
                    { if (it.codePointCount(0, it.length) <= 32 && it.none(Char::isISOControl)) name = it },
                    label = { Text("用户名") },
                    singleLine = true, colors = fieldColors()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    actions.saveProfileName(name.trim())
                    editing = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } }
        )
    }
}

@Composable
internal fun AppearanceSettings(state: FlairUiState, actions: FlairActions, onboarding: Boolean = false) {
    GlassCard(Modifier.fillMaxWidth(), tilt = false) {
        Text(if (onboarding) "主题" else "外观", color = Pearl, style = MaterialTheme.typography.titleMedium)
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            listOf("SYSTEM" to "跟随系统", "DARK" to "黑色", "LIGHT" to "白色").forEach { (value, label) ->
                val selected = state.appearanceMode == value
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton) { actions.setAppearanceMode(value) },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected, onClick = null)
                    Text(label, color = Pearl)
                }
            }
        }
        Text("玻璃质感", color = Pearl, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            GlassStyle.entries.forEach { style ->
                val selected = GlassStyle.fromPreference(state.glassStyle) == style
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton) { actions.setGlassStyle(style.name) },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected, onClick = null)
                    Text(style.label, color = Pearl)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("动态夜光", color = Pearl, modifier = Modifier.weight(1f))
            Switch(
                checked = state.nightGlow,
                onCheckedChange = actions::setNightGlow,
                modifier = Modifier.semantics { contentDescription = "动态夜光" }
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("全页流光", color = Pearl, modifier = Modifier.weight(1f))
            Switch(
                checked = state.pageShimmer,
                onCheckedChange = actions::setPageShimmer,
                modifier = Modifier.semantics { contentDescription = "全页流光" }
            )
        }
    }
}

@Composable
internal fun InstalledAppsSettings(state: FlairUiState, actions: FlairActions) {
    var showing by rememberSaveable { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth(), tilt = false) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("已安装应用", color = Pearl, style = MaterialTheme.typography.titleMedium)
                Text("显示手机上可从启动器打开的应用。", color = Mist, style = MaterialTheme.typography.bodySmall)
            }
            ElasticButton("查看", {
                actions.loadInstalledApps()
                showing = true
            })
        }
    }
    if (showing) {
        AlertDialog(
            onDismissRequest = { showing = false },
            title = { Text("已安装应用") },
            text = {
                when {
                    state.appsLoading -> Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = Lilac, strokeWidth = 2.dp)
                        Text("正在读取应用列表…", color = Mist)
                    }
                    state.installedApps.isEmpty() -> Text("未发现可从启动器打开的应用。", color = Mist)
                    else -> LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.installedApps, key = { it.packageName }) { app ->
                            Column(Modifier.fillMaxWidth()) {
                                Text(app.label, color = Pearl, style = MaterialTheme.typography.bodyLarge)
                                Text(app.packageName, color = Mist, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showing = false }) { Text("关闭") } },
            dismissButton = {
                TextButton(onClick = actions::loadInstalledApps, enabled = !state.appsLoading) { Text("刷新") }
            }
        )
    }
}

@Composable
internal fun OfficeDiagnostics(checks: List<FlairOfficeCheck>) {
    listOf("docx" to "Word", "xlsx" to "Excel", "pptx" to "PowerPoint").forEach { (format, label) ->
        val check = checks.firstOrNull { it.format == format }
        val status = check?.status
        Row(
            Modifier.fillMaxWidth().padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, color = Pearl, style = MaterialTheme.typography.titleSmall)
                check?.detail?.takeIf(String::isNotBlank)?.let { detail ->
                    Text(detail, color = Mist, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (status == "running") CircularProgressIndicator(Modifier.size(16.dp), color = Lilac, strokeWidth = 2.dp)
            Text(
                when (status) {
                    "passed" -> "已通过"
                    "failed" -> "失败"
                    "running" -> "正在检查"
                    else -> "等待检查"
                },
                color = when (status) {
                    "passed" -> Cyan
                    "failed" -> MaterialTheme.colorScheme.error
                    else -> Mist
                },
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

@Composable
internal fun OnboardingDiagnostics(checks: List<FlairOfficeCheck>) {
    var showing by rememberSaveable { mutableStateOf(false) }
    val passed = checks.count { it.status == "passed" }
    val failed = checks.count { it.status == "failed" }
    val summary = when {
        passed + failed < 3 -> "本机 Office 自检进行中"
        failed > 0 -> "本机 Office 自检：${passed}/3 项通过"
        else -> "本机 Office 自检：3 项通过"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(summary, Modifier.weight(1f), color = Mist, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showing = true }) { Text("查看") }
    }
    if (showing) AlertDialog(
        onDismissRequest = { showing = false },
        title = { Text("本机 Office 自检") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { OfficeDiagnostics(checks) } },
        confirmButton = { TextButton(onClick = { showing = false }) { Text("关闭") } }
    )
}
