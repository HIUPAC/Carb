@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package com.flair.personal.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.flair.personal.FlairActions
import com.flair.personal.FlairArtifact
import com.flair.personal.FlairNote
import com.flair.personal.FlairStep
import com.flair.personal.FlairTask
import com.flair.personal.FlairUiState
import com.flair.personal.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class Avatar(val name: String, val image: Int)

private val avatars = listOf(
    Avatar("透明投影", R.drawable.avatar_01),
    Avatar("咪咪咪", R.drawable.avatar_02),
    Avatar("简约水投影", R.drawable.avatar_03),
    Avatar("野餐懒羊羊", R.drawable.avatar_04),
    Avatar("翻滚外星猫", R.drawable.avatar_05),
    Avatar("飞鸡", R.drawable.avatar_06),
    Avatar("初梦若雨", R.drawable.avatar_07),
    Avatar("碧蓝晴空", R.drawable.avatar_08),
    Avatar("匿名小兔", R.drawable.avatar_09),
    Avatar("透明人群", R.drawable.avatar_10),
    Avatar("蛋蛋", R.drawable.avatar_11),
    Avatar("呆猫迷糊脸", R.drawable.avatar_12),
    Avatar("洛天依", R.drawable.avatar_13),
    Avatar("呆萌蓝毛", R.drawable.avatar_14),
    Avatar("丹青渡", R.drawable.avatar_15),
    Avatar("透明花蚊子", R.drawable.avatar_16),
    Avatar("开心呆猫脸", R.drawable.avatar_17),
    Avatar("简约小透明", R.drawable.avatar_18)
)

private enum class Tab(val label: String, val icon: ImageVector) {
    ASSISTANT("助手", Icons.Default.Home),
    FILES("文件", Icons.AutoMirrored.Filled.List),
    HISTORY("记录", Icons.Default.DateRange),
    SKILLS("技能", Icons.Default.Star)
}

private const val HomeRoute = "home"
private const val SettingsRoute = "settings"
private const val TaskPrefix = "task/"

@Composable
internal fun FlairApp(
    state: FlairUiState,
    actions: FlairActions
) {
    val motion = systemMotionEnabled()
    val dark = when (state.appearanceMode) {
        "DARK" -> true
        "LIGHT" -> false
        else -> isSystemInDarkTheme()
    }
    val palette = if (dark) DarkFlair else LightFlair
    val view = LocalView.current
    val activity = view.context as? Activity
    SideEffect {
        if (activity != null) WindowCompat.getInsetsController(activity.window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val phase = rememberGlowPhase(motion && state.nightGlow)
    var tabName by rememberSaveable { mutableStateOf(Tab.ASSISTANT.name) }
    var route by rememberSaveable { mutableStateOf(HomeRoute) }
    // An older saved task may refer to a destination that was removed in an upgrade.
    LaunchedEffect(route) {
        if (route != HomeRoute && route != SettingsRoute && !route.startsWith(TaskPrefix)) {
            route = HomeRoute
        }
    }
    var changeAvatar by rememberSaveable { mutableStateOf(false) }
    var drawer by rememberSaveable { mutableStateOf(false) }
    var workspacePanel by rememberSaveable { mutableStateOf(false) }
    var modelPicker by rememberSaveable { mutableStateOf(false) }
    var prompt by rememberSaveable { mutableStateOf("") }
    var handledShareRevision by rememberSaveable { mutableLongStateOf(0L) }
    val historyScroll = rememberLazyListState()
    val backgroundScale by animateFloatAsState(
        if (route == HomeRoute) 1f else 1.07f,
        if (motion) spring(0.91f, Spring.StiffnessMediumLow) else snap(),
        label = "shared transition background"
    )

    LaunchedEffect(state.shareRevision) {
        if (state.shareRevision != 0L && state.shareRevision != handledShareRevision) {
            tabName = when {
                state.shareHasSkills -> Tab.SKILLS.name
                state.shareHasDocuments -> Tab.FILES.name
                else -> Tab.ASSISTANT.name
            }
            route = HomeRoute
            drawer = false
            modelPicker = false
            workspacePanel = false
            handledShareRevision = state.shareRevision
        }
    }

    MaterialTheme(colorScheme = palette.colorScheme()) {
        CompositionLocalProvider(
            LocalFlairPalette provides palette,
            LocalFlairGlassStyle provides GlassStyle.fromPreference(state.glassStyle),
            LocalFlairMotion provides motion,
            LocalFlairGlow provides state.nightGlow,
            LocalGlowPhase provides phase
        ) {
            Box(Modifier.fillMaxSize().background(palette.ground)) {
                Box(Modifier.matchParentSize().graphicsLayer {
                    scaleX = backgroundScale
                    scaleY = backgroundScale
                }.drawBehind {
                    if (!state.nightGlow || size.minDimension <= 0f) return@drawBehind
                    val orbit = phase.value * 2 * PI
                    val x = (0.74f + 0.10f * cos(orbit).toFloat()) * size.width
                    val y = (0.16f + 0.07f * sin(orbit).toFloat()) * size.height
                    drawRect(Brush.radialGradient(
                        listOf(palette.glow.copy(alpha = if (dark) 0.17f else 0.075f), Color.Transparent),
                        center = Offset(x, y),
                        radius = size.maxDimension * 0.63f
                    ))
                    drawRect(Brush.radialGradient(
                        listOf(palette.chart.copy(alpha = if (dark) 0.10f else 0.045f), Color.Transparent),
                        center = Offset(0f, size.height * 0.82f),
                        radius = size.maxDimension * 0.49f
                    ))
                })
                Box(
                    Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                    contentAlignment = Alignment.Center
                ) {
                    val focus = LocalFocusManager.current
                    val onboardingDraft = if (!state.loading && !state.onboardingComplete) {
                        rememberOnboardingDraft(state.profileName)
                    } else null
                    when {
                        state.loading -> CircularProgressIndicator(color = Lilac)
                        changeAvatar -> {
                            BackHandler { changeAvatar = false }
                            AvatarSelection(
                                currentId = state.avatarId,
                                onClose = { changeAvatar = false },
                                onSave = { id ->
                                    actions.saveAvatar(id)
                                    changeAvatar = false
                                }
                            )
                        }
                        onboardingDraft != null -> Onboarding(
                            state, actions, onboardingDraft,
                            onBuiltInAvatar = {
                                focus.clearFocus()
                                changeAvatar = true
                            },
                            onComplete = { name, openSettings ->
                                focus.clearFocus()
                                actions.completeOnboarding(name)
                                if (openSettings) route = SettingsRoute
                            }
                        )
                        else -> {
                            val tab = Tab.entries.find { it.name == tabName } ?: Tab.ASSISTANT
                            BackHandler(enabled = route != HomeRoute) {
                                route = HomeRoute
                            }
                            val transition = updateTransition(route, label = "Flair destination")
                            val settingsRadius by transition.animateDp(
                                transitionSpec = { if (motion) spring(0.94f, Spring.StiffnessMediumLow) else snap() },
                                label = "liquid capsule radius"
                            ) { destination -> if (destination == SettingsRoute) 29.dp else 25.dp }
                            val bounds = remember(motion) {
                                BoundsTransform { _, _ ->
                                    if (motion) spring(0.91f, Spring.StiffnessMediumLow) else snap()
                                }
                            }
                            SharedTransitionLayout(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                                val sharedScope = this
                                transition.AnimatedContent(
                                    transitionSpec = {
                                        if (motion) fadeIn().togetherWith(fadeOut())
                                        else EnterTransition.None.togetherWith(ExitTransition.None)
                                    }
                                ) { target ->
                                    val visibility = this
                                    val sharedSettings = with(sharedScope) {
                                        Modifier.sharedBounds(
                                            rememberSharedContentState("flair-settings"),
                                            visibility,
                                            enter = if (motion) fadeIn() else EnterTransition.None,
                                            exit = if (motion) fadeOut() else ExitTransition.None,
                                            boundsTransform = bounds
                                        )
                                    }
                                    val sharedTask: @Composable (String) -> Modifier = { id ->
                                        with(sharedScope) {
                                            Modifier.sharedBounds(
                                                rememberSharedContentState("flair-task-$id"),
                                                visibility,
                                                enter = if (motion) fadeIn() else EnterTransition.None,
                                                exit = if (motion) fadeOut() else ExitTransition.None,
                                                boundsTransform = bounds
                                            )
                                        }
                                    }
                                    when {
                                        target == SettingsRoute -> SettingsPanel(
                                            state = state,
                                            actions = actions,
                                            onClose = { route = HomeRoute },
                                            onAvatar = { changeAvatar = true },
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).then(sharedSettings),
                                            radius = settingsRadius
                                        )
                                        target.startsWith(TaskPrefix) -> {
                                            val taskId = target.removePrefix(TaskPrefix)
                                            val task = state.tasks.firstOrNull { it.id == taskId }
                                            if (task == null) {
                                                Column(Modifier.fillMaxSize().padding(20.dp)) {
                                                    ElasticButton("返回", { route = HomeRoute })
                                                    Spacer(Modifier.height(12.dp))
                                                    Text("找不到这条任务记录。", color = Mist)
                                                }
                                            } else TaskDetail(
                                                task = task,
                                                artifacts = state.artifacts.filter { it.taskId == taskId },
                                                actions = actions,
                                                workspaceSelected = state.workspace?.writable == true,
                                                modifier = sharedTask(taskId),
                                                onClose = { route = HomeRoute }
                                            )
                                        }
                                        else -> MainScreen(
                                            state = state,
                                            actions = actions,
                                            tab = tab,
                                            selectTab = { tabName = it.name },
                                            onAvatar = { changeAvatar = true },
                                            onSettings = { route = SettingsRoute },
                                            onDrawer = {
                                                focus.clearFocus()
                                                drawer = true
                                            },
                                            onWorkspace = {
                                                focus.clearFocus()
                                                if (state.workspace == null) actions.chooseWorkspace()
                                                else workspacePanel = true
                                            },
                                            onModelPicker = {
                                                focus.clearFocus()
                                                modelPicker = true
                                            },
                                            onNewConversation = {
                                                prompt = ""
                                                actions.newConversation()
                                            },
                                            onTask = { route = TaskPrefix + it },
                                            sharedTask = sharedTask,
                                            modifier = sharedSettings,
                                            historyScroll = historyScroll,
                                            settingsRadius = settingsRadius,
                                            prompt = prompt,
                                            onPrompt = { prompt = it },
                                            onInsertShare = { text ->
                                                val combined = if (prompt.isBlank()) text else "$prompt\n\n$text"
                                                if (combined.length <= 22_000) {
                                                    prompt = combined
                                                    actions.clearIncomingText()
                                                }
                                            },
                                            onSend = {
                                                if (state.isRunning) actions.stop()
                                                else if (state.providers.none { it.id == state.selectedProviderId && it.hasKey }) {
                                                    focus.clearFocus()
                                                    route = SettingsRoute
                                                } else if (state.selectedModel.isNullOrBlank()) {
                                                    focus.clearFocus()
                                                    modelPicker = true
                                                } else if (prompt.isNotBlank() && prompt.length <= 22_000) {
                                                    focus.clearFocus()
                                                    actions.send(prompt.trim())
                                                    prompt = ""
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    state.notice?.let { notice ->
                        Surface(
                            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).widthIn(max = 600.dp),
                            shape = RoundedCornerShape(18.dp),
                            color = palette.active
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(notice, Modifier.weight(1f), color = Pearl, style = MaterialTheme.typography.bodyMedium)
                                IconControl(Icons.Default.Close, "关闭提示", actions::dismissNotice)
                            }
                        }
                    }
                }
                if (state.pageShimmer) PageShimmer(Modifier.matchParentSize())
            }
            if (drawer && state.onboardingComplete) {
                SpringDrawer(onDismiss = { drawer = false }, title = "添加到对话") {
                    ElasticButton("选择文本文件", {
                        drawer = false
                        actions.addText()
                    }, Modifier.fillMaxWidth())
                    ElasticButton("选择图片", {
                        drawer = false
                        actions.addImage()
                    }, Modifier.fillMaxWidth())
                    if (state.attachments.isNotEmpty()) {
                        Text("已附加", color = Mist, style = MaterialTheme.typography.labelMedium)
                        state.attachments.forEach { attachment ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    attachment.name,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = Pearl
                                )
                                IconControl(
                                    Icons.Default.Close, "移除 ${attachment.name}",
                                    { actions.removeAttachment(attachment.id) }
                                )
                            }
                        }
                    }
                    ElasticButton("开始新对话", {
                        drawer = false
                        prompt = ""
                        actions.newConversation()
                    }, Modifier.fillMaxWidth(), enabled = !state.isRunning)
                }
            }
            val workspace = state.workspace
            if (workspacePanel && workspace != null) AlertDialog(
                onDismissRequest = { workspacePanel = false },
                title = { Text("当前工作目录") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(workspace.name)
                        if (!workspace.writable) Text("此目录已授权只读访问。", color = Mist, style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        workspacePanel = false
                        actions.chooseWorkspace()
                    }) { Text("更换目录") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        workspacePanel = false
                        actions.clearWorkspace()
                    }) { Text("移除目录") }
                }
            )
            if (modelPicker && state.onboardingComplete) TaskModelPicker(
                state, actions,
                onClose = { modelPicker = false },
                onSettings = { route = SettingsRoute }
            )
            state.artifactPreview?.let { ArtifactPreviewDialog(it, actions::closeArtifactPreview) }
            state.workspaceEdit?.let { WorkspaceEditReview(it, actions::resolveWorkspaceEdit) }
        }
    }
}

@Composable
private fun AvatarSelection(
    currentId: Int?,
    onClose: () -> Unit,
    onSave: (Int) -> Unit
) {
    val palette = LocalFlairPalette.current
    var selected by rememberSaveable(currentId) { mutableIntStateOf(currentId ?: 0) }
    Column(
        Modifier.widthIn(max = 580.dp).fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BrandWordmark()
            IconControl(Icons.Default.Close, "返回", onClose)
        }
        Text("选择你的头像", color = Pearl, style = MaterialTheme.typography.headlineMedium)
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.weight(1f).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 2.dp, bottom = 8.dp)
        ) {
            itemsIndexed(avatars, key = { index, _ -> index + 1 }) { index, avatar ->
                val id = index + 1
                val checked = selected == id
                val shape = RoundedCornerShape(18.dp)
                Column(
                    Modifier.stagger(index).clip(shape)
                        .background(if (checked) palette.active else Glass)
                        .border(1.dp, if (checked) Lilac else Line, shape)
                        .selectable(checked, role = Role.RadioButton) { selected = id }
                        .padding(vertical = 9.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(Modifier.fillMaxWidth(0.72f).aspectRatio(1f)) {
                        AvatarImage(id, Modifier.fillMaxSize())
                        if (checked) Box(
                            Modifier.align(Alignment.BottomEnd).size(19.dp).background(Lilac, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Check, null, tint = Ink, modifier = Modifier.size(13.dp))
                        }
                    }
                    Text(avatar.name, color = Pearl, style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        ElasticButton(
            "保存头像",
            { if (selected in 1..avatars.size) onSave(selected) },
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            enabled = selected in 1..avatars.size,
            primary = true
        )
    }
}

@Composable
private fun MainScreen(
    state: FlairUiState,
    actions: FlairActions,
    tab: Tab,
    selectTab: (Tab) -> Unit,
    onAvatar: () -> Unit,
    onSettings: () -> Unit,
    onDrawer: () -> Unit,
    onWorkspace: () -> Unit,
    onModelPicker: () -> Unit,
    onNewConversation: () -> Unit,
    onTask: (String) -> Unit,
    sharedTask: @Composable (String) -> Modifier,
    modifier: Modifier,
    historyScroll: LazyListState,
    settingsRadius: androidx.compose.ui.unit.Dp,
    prompt: String,
    onPrompt: (String) -> Unit,
    onInsertShare: (String) -> Unit,
    onSend: () -> Unit
) {
    val palette = LocalFlairPalette.current
    val scope = rememberCoroutineScope()
    var optimizeJob by remember { mutableStateOf<Job?>(null) }
    var optimized by remember { mutableStateOf<Pair<String, String>?>(null) }
    var voiceUnavailable by remember { mutableStateOf(false) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrBlank()) {
                val combined = if (prompt.isBlank()) text else "$prompt\n$text"
                if (combined.length <= 22_000) onPrompt(combined)
            }
        }
    }
    optimized?.let { (original, draft) ->
        AlertDialog(
            onDismissRequest = { optimized = null },
            title = { Text("优化后的草稿") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text("原文：\n$original\n\n优化后：\n$draft")
                    if (prompt != original) Text("草稿已变化，请关闭后重新优化。")
                }
            },
            confirmButton = {
                TextButton(enabled = prompt == original, onClick = { onPrompt(draft); optimized = null }) { Text("替换草稿") }
            },
            dismissButton = { TextButton(onClick = { optimized = null }) { Text("保留原文") } }
        )
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(48.dp).elasticClick(onClick = onAvatar).semantics {
                contentDescription = "更换头像"
            }.padding(5.dp)) {
                AvatarImage(state.avatarId ?: 1, Modifier.fillMaxSize(), state.customAvatarUri)
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                BrandWordmark()
                if (state.profileName.isNotBlank()) {
                    Text(state.profileName, color = Mist, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            LiquidSurface(
                modifier = modifier.height(48.dp).width(86.dp)
                    .elasticClick(onClick = onSettings),
                radius = settingsRadius
            ) {
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Settings, null, modifier = Modifier.size(16.dp), tint = Lilac)
                    Text("设置", color = Pearl, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                Tab.ASSISTANT -> AssistantScreen(state, onNewConversation, onSettings, onTask, onPrompt)
                Tab.FILES -> FilesScreen(state, actions)
                Tab.HISTORY -> HistoryScreen(state, onTask, sharedTask, historyScroll)
                Tab.SKILLS -> SkillsScreen(state, actions)
            }
        }
        if (tab == Tab.ASSISTANT) {
            state.incomingText?.let { text ->
                IncomingText(
                    text, room = if (prompt.isBlank()) 22_000 else (22_000 - prompt.length - 2).coerceAtLeast(0),
                    onInsert = { onInsertShare(text) },
                    onDismiss = actions::clearIncomingText
                )
            }
            ComposerControls(state, onWorkspace, onModelPicker)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ElasticButton(if (optimizeJob != null) "取消优化" else "优化提示词", {
                    if (optimizeJob != null) optimizeJob?.cancel()
                    else {
                        val original = prompt
                        val job = scope.launch(start = CoroutineStart.LAZY) {
                            try {
                                optimized = actions.optimizeDraft(original)?.let { original to it }
                            } finally {
                                optimizeJob = null
                            }
                        }
                        optimizeJob = job
                        job.start()
                    }
                }, enabled = !state.isRunning && (prompt.isNotBlank() || optimizeJob != null))
                ElasticButton("语音输入", {
                    voiceUnavailable = runCatching {
                        speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
                    }.isFailure
                }, enabled = !state.isRunning && optimizeJob == null)
            }
            if (voiceUnavailable) Text("此设备没有可用的语音识别应用。", color = Mist)
            if (state.attachments.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "已附加 ${state.attachments.size} 项",
                        modifier = Modifier.align(Alignment.CenterVertically),
                        color = Mist,
                        style = MaterialTheme.typography.labelMedium
                    )
                    ElasticButton("管理", onClick = onDrawer)
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                IconControl(Icons.Default.Add, "添加附件", onDrawer)
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { if (it.length <= 22_000) onPrompt(it) },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("交给 Carb…", color = Mist) },
                    minLines = 1,
                    maxLines = 4,
                    shape = RoundedCornerShape(22.dp),
                    colors = fieldColors()
                )
                IconControl(
                    if (state.isRunning) Icons.Default.Close else Icons.AutoMirrored.Filled.Send,
                    if (state.isRunning) "停止任务" else "发送",
                    onSend,
                    enabled = state.isRunning || (prompt.isNotBlank() && optimizeJob == null),
                    primary = true
                )
            }
        }

        LiquidSurface(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            radius = 24.dp
        ) {
            Row(Modifier.fillMaxWidth().selectableGroup().padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
                Tab.entries.forEach { destination ->
                    val selected = destination == tab
                    Column(
                        Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(20.dp))
                            .background(if (selected) palette.active else Color.Transparent)
                            .selectable(selected, role = Role.Tab) { selectTab(destination) }.padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(destination.icon, null, tint = if (selected) Lilac else Mist, modifier = Modifier.size(18.dp))
                        Text(destination.label, color = if (selected) Pearl else Mist, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

private val FolderIcon = ImageVector.Builder("Folder", 24.dp, 24.dp, 24f, 24f)
    .path(fill = SolidColor(Color.White)) {
        moveTo(2f, 6f)
        quadTo(2f, 4f, 4f, 4f)
        lineTo(10f, 4f)
        lineTo(12f, 6f)
        lineTo(20f, 6f)
        quadTo(22f, 6f, 22f, 8f)
        lineTo(22f, 18f)
        quadTo(22f, 20f, 20f, 20f)
        lineTo(4f, 20f)
        quadTo(2f, 20f, 2f, 18f)
        close()
    }.build()

@Composable
private fun ComposerControls(state: FlairUiState, onWorkspace: () -> Unit, onModelPicker: () -> Unit) {
    val palette = LocalFlairPalette.current
    val workspace = state.workspace
    val model = state.selectedModel?.takeIf(String::isNotBlank)
    val reasoning = state.reasoningOptions.firstOrNull { it.value == state.selectedReasoning }?.label
    val modelText = model ?: "选择模型"
    val accessibleModel = listOfNotNull(modelText, reasoning?.let { "思考程度 $it" }).joinToString("，")
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(0.85f).heightIn(min = 48.dp)
                .elasticClick(enabled = !state.isRunning, onClick = onWorkspace)
                .background(palette.active, RoundedCornerShape(50))
                .semantics { contentDescription = workspace?.let { "工作目录，${it.name}" } ?: "选择工作目录" }
                .padding(horizontal = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(FolderIcon, null, tint = if (workspace == null) Mist else Cyan, modifier = Modifier.size(17.dp))
            Text(workspace?.name ?: "工作目录", color = Pearl, style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier.weight(1.15f).heightIn(min = 48.dp)
                .elasticClick(enabled = !state.isRunning, onClick = onModelPicker)
                .background(palette.active, RoundedCornerShape(50))
                .semantics { contentDescription = accessibleModel }
                .padding(horizontal = 11.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(modelText, color = Pearl, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (reasoning != null) {
                    Text("思考 $reasoning", color = Mist, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Icons.Default.KeyboardArrowDown, null, tint = Mist, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun BrandWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Image(
            painterResource(R.drawable.desktop_brand_mark),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            colorFilter = ColorFilter.tint(Pearl)
        )
        Text("Carb", color = Pearl, fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun IncomingText(text: String, room: Int, onInsert: () -> Unit, onDismiss: () -> Unit) {
    val fits = text.length <= room
    val palette = LocalFlairPalette.current
    Surface(shape = RoundedCornerShape(16.dp), color = palette.raised) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("收到共享文本", color = Pearl, style = MaterialTheme.typography.titleSmall)
                    Text(text, color = Mist, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = onInsert, enabled = fits) { Text("插入") }
                IconControl(Icons.Default.Close, "忽略共享文本", onDismiss)
            }
            if (!fits) Text("请缩短输入框里的草稿，再插入共享文本。", color = Mist,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AssistantScreen(
    state: FlairUiState,
    onNewConversation: () -> Unit,
    onSettings: () -> Unit,
    onTask: (String) -> Unit,
    onPrompt: (String) -> Unit
) {
    val palette = LocalFlairPalette.current
    val messages = state.messages
    val list = rememberLazyListState()
    val provider = state.providers.firstOrNull { it.id == state.selectedProviderId }
    val showHistory = messages.isNotEmpty() || state.steps.isNotEmpty() || state.assistantDraft.isNotBlank()
    val scrollTarget = messages.size + state.steps.size + if (state.assistantDraft.isNotBlank()) 1 else 0
    LaunchedEffect(scrollTarget) {
        if (showHistory) list.scrollToItem(scrollTarget)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = list,
        contentPadding = PaddingValues(vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        item(key = "assistant-heading") {
            if (!showHistory) {
                GlassCard(Modifier.fillMaxWidth(), highlighted = true, radius = 29.dp) {
                    Text(
                        "今天想完成什么？",
                        color = Pearl,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(7.dp))
                    Text("生成文档和源代码、整理笔记，或设置提醒。", color = Mist, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(18.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ElasticButton("Word", { onPrompt("帮我生成一份 Word 学习报告") })
                        ElasticButton("PPT", { onPrompt("生成一份 10 页的课程汇报 PPT") })
                        ElasticButton("Excel", { onPrompt("生成一份可编辑的 Excel 学习计划表") })
                        ElasticButton("HTML", { onPrompt("生成一个适合手机浏览的单文件 HTML 页面") })
                        ElasticButton("提醒", { onPrompt("明天晚上八点提醒我复习") })
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("对话", color = Pearl, style = MaterialTheme.typography.titleLarge)
                    ElasticButton("新对话", onNewConversation, enabled = !state.isRunning)
                }
            }
        }
        if (!showHistory && (provider == null || !provider.hasKey)) item(key = "model-action") {
            GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                Text("连接模型", color = Pearl, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(5.dp))
                Text("填写你的模型地址和 API Key 后即可开始对话。", color = Mist, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                ElasticButton("模型设置", onSettings, primary = true)
            }
        }
        items(messages, key = { "message-${it.id}" }) { message ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start) {
                Surface(
                    modifier = Modifier.fillMaxWidth(if (message.isUser) 0.88f else 1f),
                    color = if (message.isUser) palette.active else Glass,
                    shape = RoundedCornerShape(19.dp)
                ) {
                    Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(message.text, color = Pearl, style = MaterialTheme.typography.bodyLarge)
                        if (!message.isUser && message.taskId != null) {
                            ElasticButton("任务详情", { onTask(message.taskId) })
                        }
                    }
                }
            }
        }
        items(state.steps, key = { "step-${it.id}" }) { step -> StepCard(step) }
        if (state.assistantDraft.isNotBlank()) {
            item(key = "assistant-draft") {
                GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                    Text(state.assistantDraft, color = Pearl, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun FilesScreen(state: FlairUiState, actions: FlairActions) {
    LazyColumn(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 6.dp)
    ) {
        item { Text("文件", color = Pearl, style = MaterialTheme.typography.headlineMedium) }
        if (state.artifacts.isEmpty()) item {
            Text("生成的 Office、PDF、网页和源代码文件会显示在这里。", color = Mist)
        }
        itemsIndexed(state.artifacts, key = { _, item -> "file-${item.id}" }) { index, artifact ->
            ArtifactCard(artifact, actions, state.workspace?.writable == true, Modifier.stagger(index))
        }
        if (state.notes.isNotEmpty()) {
            item { Text("笔记草稿", color = Pearl, style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(state.notes, key = { _, item -> "note-${item.id}" }) { index, note ->
                NoteCard(note, actions, Modifier.stagger(index))
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ArtifactCard(
    artifact: FlairArtifact,
    actions: FlairActions,
    workspaceSelected: Boolean,
    modifier: Modifier = Modifier
) {
    GlassCard(modifier.fillMaxWidth(), highlighted = true) {
        Text(artifact.name, color = Pearl, style = MaterialTheme.typography.titleMedium)
        Text("${displayBytes(artifact.bytes)} · ${displayTime(artifact.createdAt)}", color = Mist, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(9.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (artifact.previewable) {
                ElasticButton("预览", { actions.previewArtifact(artifact.id) }, primary = true)
            }
            ElasticButton("打开", { actions.openArtifact(artifact.id) })
            ElasticButton("另存为", { actions.exportArtifact(artifact.id) })
            if (workspaceSelected) ElasticButton("保存到工作目录", { actions.exportArtifactToWorkspace(artifact.id) })
            ElasticButton("分享", { actions.shareArtifact(artifact.id) })
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun NoteCard(note: FlairNote, actions: FlairActions, modifier: Modifier = Modifier) {
    val clipboard = LocalContext.current.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    GlassCard(modifier.fillMaxWidth(), tilt = false) {
        Text(note.title, color = Pearl, style = MaterialTheme.typography.titleMedium)
        Text(note.body, color = Mist, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        Text(statusName(note.status), color = statusColor(note.status), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ElasticButton("交给笔记", { actions.shareNote(note.id) })
            ElasticButton("复制", { clipboard.setPrimaryClip(ClipData.newPlainText(note.title, "${note.title}\n\n${note.body}")) })
            if (note.status == "handed_off") ElasticButton("我已保存", { actions.confirmNoteSaved(note.id) }, primary = true)
        }
    }
}

@Composable
private fun HistoryScreen(
    state: FlairUiState,
    onTask: (String) -> Unit,
    sharedTask: @Composable (String) -> Modifier,
    historyScroll: LazyListState
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        state = historyScroll,
        contentPadding = PaddingValues(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        item { Text("任务记录", color = Pearl, style = MaterialTheme.typography.headlineMedium) }
        if (state.usage.isNotEmpty()) item { ActivityChart(state.usage) }
        if (state.tasks.isEmpty()) item { Text("完成或中断的任务会保存在这里。", color = Mist) }
        itemsIndexed(state.tasks, key = { _, task -> task.id }) { index, task ->
            GlassCard(
                sharedTask(task.id).fillMaxWidth().stagger(index)
                    .clickable(role = Role.Button) { onTask(task.id) },
                highlighted = task.status == "running"
            ) {
                TaskHeading(task, compact = true)
            }
        }
    }
}

@Composable
private fun TaskDetail(
    task: FlairTask,
    artifacts: List<FlairArtifact>,
    actions: FlairActions,
    workspaceSelected: Boolean,
    modifier: Modifier,
    onClose: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconControl(Icons.AutoMirrored.Filled.ArrowBack, "返回", onClose)
            Text("任务详情", Modifier.padding(start = 8.dp), color = Pearl, style = MaterialTheme.typography.titleLarge)
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(11.dp),
            contentPadding = PaddingValues(bottom = 12.dp)
        ) {
            item {
                GlassCard(modifier.fillMaxWidth(), highlighted = true, radius = 28.dp) {
                    TaskHeading(task, compact = false)
                    if (task.details.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(task.details, color = Pearl)
                    }
                    if (task.resumable) {
                        Spacer(Modifier.height(12.dp))
                        ElasticButton("继续任务", { actions.resume(task.id) }, primary = true)
                    }
                }
            }
            itemsIndexed(task.steps, key = { _, step -> "step-${step.id}" }) { index, step ->
                StepCard(step, Modifier.stagger(index))
            }
            itemsIndexed(artifacts, key = { _, artifact -> "file-${artifact.id}" }) { index, artifact ->
                ArtifactCard(artifact, actions, workspaceSelected, Modifier.stagger(index))
            }
        }
    }
}

@Composable
private fun ColumnScope.TaskHeading(task: FlairTask, compact: Boolean) {
    Text(statusName(task.status), color = statusColor(task.status), style = MaterialTheme.typography.labelMedium)
    Spacer(Modifier.height(5.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            task.prompt,
            Modifier.weight(1f),
            color = Pearl,
            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
            maxLines = if (compact) 2 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis
        )
        if (compact) Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Mist, modifier = Modifier.size(16.dp))
    }
    Spacer(Modifier.height(4.dp))
    Text(displayTime(task.updatedAt), color = Mist, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun StepCard(step: FlairStep, modifier: Modifier = Modifier) {
    GlassCard(modifier.fillMaxWidth(), tilt = false) {
        Text(statusName(step.status), color = statusColor(step.status), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(4.dp))
        Text(step.title, color = Pearl, style = MaterialTheme.typography.titleMedium)
        if (step.detail.isNotBlank()) Text(step.detail, color = Mist, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SkillsScreen(state: FlairUiState, actions: FlairActions) {
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    var installUrl by rememberSaveable { mutableStateOf(false) }
    var searchPublic by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 6.dp)
    ) {
        item {
            Text("技能", color = Pearl, style = MaterialTheme.typography.headlineMedium)
        }
        item {
            GlassCard(Modifier.fillMaxWidth(), tilt = false) {
                Text("安装 Skill", color = Pearl, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(5.dp))
                Text("可选择本地技能包，或输入公开可下载的链接。", color = Mist, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ElasticButton("导入本地文件", actions::importSkill, primary = true)
                    ElasticButton("通过链接安装", { installUrl = true })
                    ElasticButton("搜索火山 Find Skill", { searchPublic = true })
                    ElasticButton("豆包技能使用指南", actions::openDoubaoSkillSource)
                }
            }
        }
        itemsIndexed(state.skills, key = { _, item -> item.id }) { index, skill ->
            GlassCard(Modifier.fillMaxWidth().stagger(index), highlighted = skill.enabled) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(skill.name, color = Pearl, style = MaterialTheme.typography.titleMedium)
                        Text(skill.description, color = Mist, style = MaterialTheme.typography.bodyMedium)
                    }
                    Switch(
                        checked = skill.enabled,
                        onCheckedChange = { actions.setSkillEnabled(skill.id, it) },
                        modifier = Modifier.semantics { contentDescription = skill.name }
                    )
                }
                if (!skill.builtIn) {
                    Spacer(Modifier.height(6.dp))
                    if (!skill.sourceUrl.isNullOrBlank()) {
                        Text(skill.sourceUrl.substringBefore('?'), color = Mist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (skill.omittedResources > 0) {
                        Text("已导入说明与文本参考资料，跳过 ${skill.omittedResources} 个其他文件。",
                            color = Mist, style = MaterialTheme.typography.bodySmall)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!skill.sourceUrl.isNullOrBlank()) ElasticButton("同步更新", { actions.syncSkill(skill.id) })
                        ElasticButton("移除", { removeId = skill.id })
                    }
                }
            }
        }
    }
    if (searchPublic) PublicSkillSearch(state, actions) { searchPublic = false }
    if (installUrl) SkillUrlDialog(
        onDismiss = { installUrl = false },
        onInstall = { url ->
            actions.installSkillFromUrl(url)
            installUrl = false
        }
    )
    removeId?.let { id ->
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text("移除这个 Skill？") },
            confirmButton = { TextButton(onClick = {
                actions.removeSkill(id)
                removeId = null
            }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { removeId = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun SkillUrlDialog(onDismiss: () -> Unit, onInstall: (String) -> Unit) {
    var link by rememberSaveable { mutableStateOf("") }
    val url = link.trim()
    val valid = runCatching {
        val uri = java.net.URI(url)
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null
    }.getOrDefault(false)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("通过链接安装 Skill") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("填写公开可下载的 HTTPS 链接，支持 ZIP、.skill 或 SKILL.md。安装后可从同一链接同步。", color = Mist)
                OutlinedTextField(
                    value = link,
                    onValueChange = { if (it.length <= 2_048) link = it },
                    label = { Text("技能包下载链接") },
                    placeholder = { Text("https://…") },
                    singleLine = true,
                    isError = url.isNotBlank() && !valid,
                    colors = fieldColors()
                )
            }
        },
        confirmButton = { TextButton(onClick = { onInstall(url) }, enabled = valid) { Text("安装") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun AvatarImage(id: Int, modifier: Modifier = Modifier, customAvatarUri: String? = null) {
    val avatar = avatars.getOrNull(id - 1) ?: avatars.first()
    val customBitmap by produceState<ImageBitmap?>(null, customAvatarUri) {
        value = null
        val uri = customAvatarUri?.let(Uri::parse)
        if (uri?.scheme == "file") {
            value = withContext(Dispatchers.IO) {
                uri.path?.let { path -> BitmapFactory.decodeFile(path)?.asImageBitmap() }
            }
        }
    }
    val background = modifier.clip(CircleShape).background(LocalFlairPalette.current.raised)
    val bitmap = customBitmap
    if (bitmap == null) Image(painterResource(avatar.image), null, background, contentScale = ContentScale.Crop)
    else Image(bitmap, null, background, contentScale = ContentScale.Crop)
}

@Composable
internal fun IconControl(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false
) {
    val palette = LocalFlairPalette.current
    Box(
        Modifier.size(48.dp).elasticClick(enabled, onClick)
            .background(if (primary && enabled) Lilac else palette.active, CircleShape)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, modifier = Modifier.size(20.dp), tint = if (primary && enabled) Ink else Mist)
    }
}

@Composable
internal fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Pearl,
    unfocusedTextColor = Pearl,
    focusedContainerColor = LocalFlairPalette.current.raised,
    unfocusedContainerColor = LocalFlairPalette.current.raised,
    focusedBorderColor = Lilac,
    unfocusedBorderColor = Line,
    cursorColor = Lilac
)

private fun statusName(status: String) = when (status) {
    "running" -> "执行中"
    "completed", "created" -> "已完成"
    "failed" -> "失败"
    "cancelled" -> "已取消"
    "interrupted" -> "已中断"
    "needs_user_action" -> "等待你的操作"
    "limit" -> "达到任务限制"
    "handed_off" -> "已打开交接，等待确认"
    "unsupported" -> "当前设备不支持"
    "partial" -> "部分完成"
    "draft" -> "草稿"
    "confirmed" -> "已确认保存"
    else -> "待处理"
}

@Composable
private fun statusColor(status: String) = when (status) {
    "completed", "created", "confirmed" -> Cyan
    "failed", "partial" -> LocalFlairPalette.current.negative
    else -> Lilac
}

private val timeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)
internal fun displayTime(value: Long): String = Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).format(timeFormat)
private fun displayBytes(value: Long): String = when {
    value < 1024L -> "$value B"
    value < 1024L * 1024L -> String.format(Locale.ROOT, "%.1f KB", value / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", value / (1024.0 * 1024))
}
