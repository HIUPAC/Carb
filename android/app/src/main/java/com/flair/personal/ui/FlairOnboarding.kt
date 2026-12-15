package com.flair.personal.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.flair.personal.FlairActions
import com.flair.personal.FlairUiState

internal class OnboardingDraft(
    val page: MutableState<Int>,
    val name: MutableState<String>
)

@Composable
internal fun rememberOnboardingDraft(initialName: String) = OnboardingDraft(
    rememberSaveable { mutableIntStateOf(0) },
    rememberSaveable { mutableStateOf(initialName) }
)

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun Onboarding(
    state: FlairUiState,
    actions: FlairActions,
    draft: OnboardingDraft,
    onBuiltInAvatar: () -> Unit,
    onComplete: (name: String, openSettings: Boolean) -> Unit
) {
    val page = draft.page.value
    BackHandler(enabled = page == 1) { draft.page.value = 0 }
    Column(
        modifier = Modifier.widthIn(max = 550.dp).fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrandWordmark()
            Text("${page + 1} / 2", color = Mist, style = MaterialTheme.typography.labelMedium)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (page == 0) {
                Text("设置个人资料", color = Pearl, style = MaterialTheme.typography.headlineMedium)
                GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AvatarImage(state.avatarId ?: 1, Modifier.size(54.dp), state.customAvatarUri)
                        Text("头像", color = Pearl, style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(9.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ElasticButton("选择内置头像", onBuiltInAvatar)
                        ElasticButton("选择手机图片", actions::pickCustomAvatar)
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        draft.name.value,
                        { if (it.codePointCount(0, it.length) <= 32 && it.none(Char::isISOControl)) draft.name.value = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("用户名") },
                        placeholder = { Text("可留空，稍后在设置中修改") },
                        singleLine = true,
                        colors = fieldColors()
                    )
                }
                OnboardingDiagnostics(state.officeChecks)
            } else {
                Text("选择外观", color = Pearl, style = MaterialTheme.typography.headlineMedium)
                AppearanceSettings(state, actions, onboarding = true)
                LiquidSurface(Modifier.fillMaxWidth().height(56.dp), radius = 18.dp) {
                    Text("玻璃效果预览", Modifier.align(Alignment.Center), color = Pearl, style = MaterialTheme.typography.labelLarge)
                }
                GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                    Text("模型连接", color = Pearl, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "可现在配置模型服务商，也可稍后在设置中连接。手机上的 Office 文件自检可以直接运行。",
                        color = Mist, style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        if (page == 0) {
            ElasticButton("下一步", { draft.page.value = 1 }, Modifier.fillMaxWidth().padding(bottom = 12.dp), primary = true)
        } else {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ElasticButton("返回", { draft.page.value = 0 })
                ElasticButton("配置模型", { onComplete(draft.name.value.trim(), true) }, Modifier.weight(1f))
                ElasticButton("进入 Carb", { onComplete(draft.name.value.trim(), false) }, Modifier.weight(1f), primary = true)
            }
        }
    }
}
