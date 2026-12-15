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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flair.personal.FlairActions
import com.flair.personal.FlairConnection
import com.flair.personal.FlairProviderPreset
import com.flair.personal.FlairUiState
import com.flair.personal.ModelProtocol
import com.flair.personal.ProviderForm
import com.flair.personal.validServiceUrl

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ModelConnections(state: FlairUiState, actions: FlairActions) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var addingPresetId by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val active = state.providers.firstOrNull { it.id == state.selectedProviderId && it.hasKey }
    LaunchedEffect(active?.id) {
        if (active != null) {
            val connection = state.connections[active.id]
            if (connection?.refreshing != true && connection?.modelsMessage.isNullOrBlank()) {
                actions.refreshProvider(active.id)
            }
        }
    }
    GlassCard(Modifier.fillMaxWidth(), tilt = false) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("模型连接", Modifier.weight(1f), color = Pearl, style = MaterialTheme.typography.titleMedium)
            ElasticButton("添加", { adding = true }, primary = true)
        }
        if (state.providers.isEmpty()) {
            Text("选择服务商，填入 API Key 即可连接。", color = Mist, style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            state.providers.forEach { provider ->
                val selected = state.selectedProviderId == provider.id
                val connection = state.connections[provider.id]
                Column {
                    Row(
                        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                            actions.selectProvider(provider.id)
                        }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(provider.name, color = Pearl, style = MaterialTheme.typography.titleSmall)
                            Text(provider.baseUrl, color = Mist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (connection?.refreshing == true) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Lilac, strokeWidth = 2.dp)
                        }
                    }
                    if (!provider.hasKey) Text("未设置密钥", color = Lilac, style = MaterialTheme.typography.bodySmall)
                    ConnectionSummary(connection, provider.hasKey)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        ElasticButton(
                            if (connection?.refreshing == true) "查询中…" else "刷新模型和额度",
                            { actions.refreshProvider(provider.id) },
                            enabled = provider.hasKey && connection?.refreshing != true
                        )
                        connection?.quotaUrl?.let { url ->
                            ElasticButton("服务商控制台", { uriHandler.openUri(url) })
                        }
                        ElasticButton("编辑", { editId = provider.id })
                        ElasticButton("移除", { removeId = provider.id })
                    }
                }
            }
        }
    }
    if (adding) {
        ProviderPresetPicker(
            state.providerPresets,
            onClose = { adding = false },
            onSelect = { id ->
                adding = false
                addingPresetId = id.orEmpty()
            }
        )
    }
    val editing = editId?.let { id -> state.providers.firstOrNull { it.id == id } }
    if (addingPresetId != null || editing != null) {
        val presetId = editing?.presetId ?: addingPresetId
        val preset = state.providerPresets.firstOrNull { it.id == presetId }
        val provider = editing ?: if (preset == null) ProviderForm() else ProviderForm(
            name = preset.name,
            baseUrl = preset.baseUrl,
            model = preset.defaultModel,
            protocol = preset.protocol,
            presetId = preset.id
        )
        ProviderDialog(
            provider, preset, state.connections[provider.id],
            onClose = { editId = null; addingPresetId = null },
            onSave = { form, key ->
                actions.saveProvider(form, key)
                editId = null
                addingPresetId = null
            }
        )
    }
    removeId?.let { id ->
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text("移除模型连接？") },
            confirmButton = {
                TextButton(onClick = {
                    actions.removeProvider(id)
                    removeId = null
                }) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { removeId = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun ConnectionSummary(connection: FlairConnection?, hasKey: Boolean) {
    if (!hasKey) return
    val modelsMessage = connection?.modelsMessage?.takeIf(String::isNotBlank)
        ?: if (connection?.refreshing == true) "正在查询可用模型…" else "尚未查询模型列表。"
    val quotaMessage = connection?.quotaMessage?.takeIf(String::isNotBlank)
        ?: if (connection?.refreshing == true) "正在查询额度…" else "尚未查询额度。"
    Text(modelsMessage, color = Mist, style = MaterialTheme.typography.bodySmall)
    Text(quotaMessage, color = Pearl, style = MaterialTheme.typography.bodySmall)
    connection?.checkedAt?.let { time ->
        Text("最近查询 ${displayTime(time)}", color = Mist, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ProviderPresetPicker(
    presets: List<FlairProviderPreset>,
    onClose: () -> Unit,
    onSelect: (String?) -> Unit
) {
    val groups = presets.groupBy { it.region }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("选择服务商") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item { TextButton(onClick = { onSelect(null) }) { Text("自定义服务商") } }
                groups.forEach { (region, items) ->
                    item { Text(region, Modifier.padding(top = 7.dp), color = Lilac, style = MaterialTheme.typography.titleSmall) }
                    items(items, key = { it.id }) { preset ->
                        TextButton(onClick = { onSelect(preset.id) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(preset.name, color = Pearl, style = MaterialTheme.typography.bodyLarge)
                                Text(preset.baseUrl, color = Mist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } }
    )
}

@Composable
private fun ProviderDialog(
    provider: ProviderForm,
    preset: FlairProviderPreset?,
    connection: FlairConnection?,
    onClose: () -> Unit,
    onSave: (ProviderForm, String) -> Unit
) {
    var name by rememberSaveable(provider.id, provider.presetId) { mutableStateOf(provider.name) }
    var baseUrl by rememberSaveable(provider.id, provider.presetId) { mutableStateOf(provider.baseUrl) }
    var model by rememberSaveable(provider.id, provider.presetId) { mutableStateOf(provider.model) }
    var protocolName by rememberSaveable(provider.id, provider.presetId) { mutableStateOf(provider.protocol.name) }
    var toolCalls by rememberSaveable(provider.id, provider.presetId) { mutableStateOf(provider.toolCalls) }
    var key by remember(provider.id, provider.presetId) { mutableStateOf("") }
    val validUrl = validServiceUrl(baseUrl)
    val sameEndpoint = provider.sameEndpoint(baseUrl, protocolName)
    val canReuseKey = provider.hasKey && sameEndpoint
    val cleanName = name.trim()
    val cleanModel = model.trim()
    val cleanKey = key.trim()
    val validModel = cleanModel.length <= 200 && cleanModel.none { it.isISOControl() || it.isWhitespace() }
    val validKey = cleanKey.length <= 4096 && cleanKey.none(Char::isISOControl) &&
        (cleanKey.isNotBlank() || canReuseKey)
    val valid = cleanName.length in 1..80 && validUrl && validModel && validKey
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(preset?.name ?: if (provider.id.isBlank()) "自定义服务商" else "编辑模型连接") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                if (preset == null) {
                    OutlinedTextField(name, { if (it.length <= 80) name = it }, label = { Text("连接名称") }, singleLine = true, colors = fieldColors())
                    OutlinedTextField(
                        baseUrl, { baseUrl = it },
                        label = { Text("服务地址") },
                        placeholder = { Text("https://api.example.com/v1") },
                        supportingText = if (baseUrl.isNotBlank() && !validUrl) ({ Text("请输入有效的 HTTPS 服务地址。") }) else null,
                        isError = baseUrl.isNotBlank() && !validUrl,
                        singleLine = true, colors = fieldColors()
                    )
                } else {
                    Text("服务地址", color = Mist, style = MaterialTheme.typography.labelMedium)
                    Text(preset.baseUrl, color = Pearl, style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedTextField(
                    key, { if (it.length <= 4096 && it.none(Char::isISOControl)) key = it },
                    label = { Text("API Key") },
                    placeholder = if (canReuseKey) ({ Text("留空使用已保存的密钥") }) else null,
                    supportingText = if (provider.hasKey && !sameEndpoint) ({
                        Text("服务地址或调用协议已更改，请重新输入对应的 API Key。")
                    }) else null,
                    isError = provider.hasKey && !sameEndpoint && cleanKey.isBlank(),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true, colors = fieldColors()
                )
                if (preset == null || provider.id.isNotBlank()) {
                    OutlinedTextField(
                        model, { if (it.length <= 200) model = it },
                        label = { Text("默认模型 ID") },
                        supportingText = {
                            Text(if (!validModel) "模型 ID 不能包含空格。" else "可留空，从服务商返回的模型中选择。")
                        },
                        isError = !validModel,
                        singleLine = true, colors = fieldColors()
                    )
                    if (sameEndpoint && cleanKey.isBlank() && !connection?.models.isNullOrEmpty()) {
                        Text("已查询的模型", color = Mist, style = MaterialTheme.typography.labelMedium)
                        Column(Modifier.heightIn(max = 132.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                            connection?.models?.forEach { choice ->
                                ChoiceRow(choice, model == choice) { model = choice }
                            }
                        }
                    }
                }
                if (preset == null) {
                    Text("调用协议", color = Mist, style = MaterialTheme.typography.labelMedium)
                    Column(Modifier.selectableGroup()) {
                        ModelProtocol.entries.forEach { protocol ->
                            ChoiceRow(protocol.label, protocolName == protocol.name) { protocolName = protocol.name }
                        }
                    }
                }
                if (preset == null || provider.id.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用工具调用", color = Pearl, modifier = Modifier.weight(1f))
                        Switch(
                            checked = toolCalls,
                            onCheckedChange = { toolCalls = it },
                            modifier = Modifier.semantics { contentDescription = "启用工具调用" }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(provider.copy(
                        name = cleanName, baseUrl = baseUrl.trim(), model = cleanModel,
                        protocol = ModelProtocol.valueOf(protocolName), toolCalls = toolCalls
                    ), cleanKey)
                },
                enabled = valid
            ) { Text("保存并查询") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } }
    )
}

@Composable
internal fun TaskModelPicker(state: FlairUiState, actions: FlairActions, onClose: () -> Unit, onSettings: () -> Unit) {
    val provider = state.providers.firstOrNull { it.id == state.selectedProviderId }
    val connection = provider?.let { state.connections[it.id] }
    val models = (listOfNotNull(state.selectedModel, provider?.model) + connection?.models.orEmpty())
        .map(String::trim).filter(String::isNotEmpty).distinct()
    var filter by rememberSaveable(provider?.id) { mutableStateOf("") }
    var manualModel by rememberSaveable(provider?.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("本次任务的模型") },
        text = {
            LazyColumn(Modifier.heightIn(max = 450.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.providers.isEmpty()) item {
                    Text("请先添加模型连接。", color = Mist)
                } else {
                    item { Text("服务商", color = Lilac, style = MaterialTheme.typography.labelLarge) }
                    items(state.providers, key = { "provider-${it.id}" }) { item ->
                        ChoiceRow(item.name, item.id == provider?.id, enabled = item.hasKey) {
                            actions.selectProvider(item.id)
                        }
                    }
                    item {
                        Text("模型", Modifier.padding(top = 5.dp), color = Lilac, style = MaterialTheme.typography.labelLarge)
                        if (connection?.refreshing == true) Text("正在查询可用模型…", color = Mist, style = MaterialTheme.typography.bodySmall)
                        else if (models.isEmpty()) Text("请刷新模型，或在下方填写模型 ID。", color = Mist, style = MaterialTheme.typography.bodySmall)
                        else if (models.size > 8) OutlinedTextField(
                            filter, { filter = it }, Modifier.fillMaxWidth(),
                            label = { Text("搜索模型") }, singleLine = true, colors = fieldColors()
                        )
                    }
                    items(models.filter { it.contains(filter.trim(), ignoreCase = true) }, key = { "model-$it" }) { model ->
                        ChoiceRow(model, state.selectedModel == model) { actions.selectModel(model) }
                    }
                    if (provider?.hasKey == true) item {
                        val manualModelId = manualModel.trim()
                        OutlinedTextField(
                            manualModel, { if (it.length <= 200) manualModel = it }, Modifier.fillMaxWidth(),
                            label = { Text("手动输入模型 ID") }, singleLine = true, colors = fieldColors()
                        )
                        TextButton(
                            enabled = manualModelId.isNotEmpty() && manualModelId.none { it.isISOControl() || it.isWhitespace() },
                            onClick = {
                                actions.selectModel(manualModelId)
                                manualModel = ""
                            }
                        ) { Text("使用此模型") }
                    }
                    if (provider?.hasKey == true && connection?.refreshing != true) item {
                        TextButton(onClick = { actions.refreshProvider(provider.id) }) { Text("刷新模型列表") }
                    }
                    if (state.reasoningOptions.isNotEmpty()) {
                        item { Text("思考程度", Modifier.padding(top = 6.dp), color = Lilac, style = MaterialTheme.typography.labelLarge) }
                        items(state.reasoningOptions, key = { "reasoning-${it.value}" }) { option ->
                            ChoiceRow(option.label, state.selectedReasoning == option.value) { actions.selectReasoning(option.value) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("完成") } },
        dismissButton = { TextButton(onClick = { onClose(); onSettings() }) { Text("模型设置") } }
    )
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected, onClick = null, enabled = enabled, modifier = Modifier.padding(end = 8.dp))
        Text(label, color = if (enabled) Pearl else Mist, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium)
    }
}
