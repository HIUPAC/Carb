package com.flair.personal

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.webkit.WebViewCompat
import com.flair.personal.agent.AgentCheckpoint
import com.flair.personal.agent.AgentEvent
import com.flair.personal.agent.AgentRunner
import com.flair.personal.agent.ConversationMessage
import com.flair.personal.data.FlairDatabase
import com.flair.personal.data.ArtifactRow
import com.flair.personal.data.MessageRow
import com.flair.personal.data.PersonalSettings
import com.flair.personal.data.StepRow
import com.flair.personal.data.TaskRow
import com.flair.personal.data.TokenUsageRow
import com.flair.personal.documents.ArtifactFiles
import com.flair.personal.documents.DocumentFormat
import com.flair.personal.documents.DocumentService
import com.flair.personal.documents.GeneratedArtifact
import com.flair.personal.documents.SourceFiles
import com.flair.personal.model.ModelClient
import com.flair.personal.model.ModelSettings
import com.flair.personal.model.ProviderCatalog
import com.flair.personal.model.ProviderDirectory
import com.flair.personal.model.ProviderProtocol
import com.flair.personal.model.ReasoningEffort
import com.flair.personal.platform.CalendarBridge
import com.flair.personal.platform.IncomingFile
import com.flair.personal.platform.IncomingShare
import com.flair.personal.platform.WorkspaceFolder
import com.flair.personal.skills.PublicSkillCatalog
import com.flair.personal.skills.SkillRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal sealed interface ScreenRequest {
    data class Pick(val purpose: PickPurpose) : ScreenRequest
    data class PickWorkspace(val initial: Uri?) : ScreenRequest
    data object CalendarPermission : ScreenRequest
    data class Launch(val intent: Intent) : ScreenRequest
    data class Export(val intent: Intent) : ScreenRequest
}

internal enum class PickPurpose { TEXT, IMAGE, SKILL, AVATAR }

internal class ScreenCall(val request: ScreenRequest) {
    val reply = CompletableDeferred<Any?>()
    var launched = false
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class FlairViewModel(private val app: Application) : AndroidViewModel(app), FlairActions {
    private val settings = PersonalSettings(app)
    private val database = FlairDatabase.open(app)
    private val dao = database.dao()
    private val skillRegistry = SkillRegistry(app)
    private val modelClient = ModelClient()
    private val runner = AgentRunner(modelClient, skillRegistry)
    private val documentService = DocumentService(app)
    private val files = ArtifactFiles(app)
    private val calendar = CalendarBridge(app)
    private val workspace = WorkspaceFolder(app)
    private val incoming = IncomingShare(app)
    private val directory = ProviderDirectory()
    private val publicSkills = PublicSkillCatalog()
    private val platform = FlairToolExecutor(app, dao, settings, documentService, files, calendar, workspace,
        ::screen, ::confirmWorkspaceEdit)
    private val conversation = MutableStateFlow<String?>(null)
    private val mutableState = MutableStateFlow(FlairUiState(
        providerPresets = ProviderCatalog.presets.map {
            FlairProviderPreset(it.id, it.name, it.baseUrl, ModelProtocol.valueOf(it.protocol.name), it.defaultModel, it.region)
        },
        officeChecks = loadOfficeChecks(),
        appearanceMode = settings.appearanceMode,
        pageShimmer = settings.pageShimmer,
        onboardingComplete = settings.onboardingComplete,
        glassStyle = settings.glassStyle
    ))
    val state = mutableState.asStateFlow()
    private val pendingScreen = MutableStateFlow<ScreenCall?>(null)
    val screenRequests = pendingScreen.filterNotNull()
    private val screenMutex = Mutex()
    private val settingsMutex = Mutex()
    private val workspaceMutex = Mutex()
    private val providerQueries = mutableMapOf<String, Job>()
    private val shareMutex = Mutex()
    private var activeRun: Job? = null
    private var officeJob: Job? = null
    private var publicSkillSearch: Job? = null
    private var workspaceEditDecision: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch {
            attempt {
                withContext(Dispatchers.IO) {
                    dao.markInterrupted(System.currentTimeMillis())
                    dao.markStepsInterrupted()
                    conversation.value = settings.conversationId
                }
                refreshSettings()
                refreshSkills()
                refreshWorkspace()
            }
            mutableState.update { it.copy(loading = false, deviceInfo = deviceInformation()) }
        }
        viewModelScope.launch {
            conversation.filterNotNull().flatMapLatest { dao.observeMessages(it) }.collect { rows ->
                mutableState.update { ui ->
                    ui.copy(messages = rows.map { FlairMessage(it.id, it.isUser, it.text, it.taskId) })
                }
            }
        }
        viewModelScope.launch {
            combine(dao.observeTasks(), dao.observeSteps()) { tasks, steps -> tasks to steps }
                .collect { (tasks, steps) -> showTasks(tasks, steps) }
        }
        viewModelScope.launch {
            dao.observeArtifacts().collect { rows ->
                mutableState.update { ui ->
                    ui.copy(artifacts = rows.map {
                        FlairArtifact(it.id, it.name, it.mimeType, it.bytes, it.createdAt, it.taskId,
                            previewable = it.isGeneratedPdf() ||
                                (SourceFiles.mimeType(it.name) != null && !SourceFiles.isSensitive(it.name)))
                    })
                }
            }
        }
        viewModelScope.launch {
            dao.observeNotes().collect { rows ->
                mutableState.update { ui ->
                    ui.copy(notes = rows.map { FlairNote(it.id, it.title, it.body, it.status, it.createdAt) })
                }
            }
        }
        viewModelScope.launch {
            dao.observeTokenDays().collect { days ->
                mutableState.update { ui -> ui.copy(tokenDays = days.map {
                    FlairTokenDay(it.day, it.inputTokens, it.outputTokens, it.totalTokens, it.requests)
                }) }
            }
        }
    }

    fun completeScreenRequest(result: Any?) {
        pendingScreen.value?.takeIf { it.launched }?.reply?.complete(result)
    }

    fun beginScreenRequest(call: ScreenCall): Boolean {
        if (pendingScreen.value !== call || call.launched) return false
        call.launched = true
        return true
    }

    private suspend fun screen(request: ScreenRequest): Any? = screenMutex.withLock {
        val call = ScreenCall(request)
        pendingScreen.value = call
        try {
            call.reply.await()
        } catch (cancelled: CancellationException) {
            // An already-open picker must return before a different request can reuse its callback.
            if (call.launched && !call.reply.isCompleted) withContext(NonCancellable) { call.reply.join() }
            throw cancelled
        } finally {
            pendingScreen.value = null
        }
    }

    override fun saveAvatar(id: Int) {
        if (id !in 1..18) return
        settings.avatarId = id
        val previous = settings.customAvatar
        settings.customAvatar = null
        mutableState.update { it.copy(avatarId = id, customAvatarUri = null) }
        if (previous != null) viewModelScope.launch(Dispatchers.IO) { avatarFile(previous)?.delete() }
    }

    override fun completeOnboarding(name: String) {
        val value = name.trim()
        if (!validProfileName(value)) return notice("用户名最多支持 32 个字符。")
        settings.completeOnboarding(value)
        mutableState.update { it.copy(onboardingComplete = true, profileName = value, avatarId = settings.avatarId) }
    }

    override fun setGlassStyle(style: String) {
        if (style != "LIQUID" && style != "FROSTED") return
        settings.glassStyle = style
        mutableState.update { it.copy(glassStyle = style) }
    }

    private suspend fun confirmWorkspaceEdit(edit: FlairWorkspaceEdit): Boolean {
        val answer = CompletableDeferred<Boolean>()
        workspaceEditDecision = answer
        mutableState.update { it.copy(workspaceEdit = edit) }
        return try {
            answer.await()
        } finally {
            workspaceEditDecision = null
            mutableState.update { it.copy(workspaceEdit = null) }
        }
    }

    override fun resolveWorkspaceEdit(approved: Boolean) {
        workspaceEditDecision?.complete(approved)
    }

    override fun setNightGlow(enabled: Boolean) {
        settings.nightGlow = enabled
        mutableState.update { it.copy(nightGlow = enabled) }
    }

    override fun setAppearanceMode(value: String) {
        if (value !in setOf("DARK", "LIGHT", "SYSTEM")) return
        settings.appearanceMode = value
        mutableState.update { it.copy(appearanceMode = value) }
    }

    override fun setPageShimmer(enabled: Boolean) {
        settings.pageShimmer = enabled
        mutableState.update { it.copy(pageShimmer = enabled) }
    }

    override fun clearIncomingText() {
        mutableState.update { it.copy(incomingText = null) }
    }

    fun receiveShare(intent: Intent) {
        val request = try {
            incoming.parse(intent)
        } catch (_: RuntimeException) {
            notice("无法读取分享内容。")
            return
        } ?: return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            shareMutex.withLock {
                var rejected = request.rejectedCount
                var imported = 0
                var installedSkills = 0
                var skillError: String? = null
                val attachments = mutableListOf<FlairAttachment>()
                for (uri in request.uris) {
                    val result = providerQuery { incoming.importFile(uri, request.mimeType) }.getOrNull()
                    when (result) {
                        is IncomingFile.Artifact -> {
                            val file = result.file
                            dao.saveArtifact(ArtifactRow(file.id, "", file.fileName, file.mimeType, file.bytes, System.currentTimeMillis()))
                            imported++
                        }
                        is IncomingFile.Image -> attachments += FlairAttachment(result.file.id, result.file.displayName, "image")
                        is IncomingFile.Text -> attachments += FlairAttachment(result.id, result.name, "text")
                        is IncomingFile.Skill -> providerQuery { skillRegistry.importShared(result.bytes) }
                            .onSuccess { installedSkills++ }
                            .onFailure { skillError = it.message ?: "无法安装分享的 Skill。" }
                        null -> rejected++
                    }
                }
                val text = request.text
                if (installedSkills > 0) refreshSkills()
                if (text == null && attachments.isEmpty() && imported == 0 && installedSkills == 0) {
                    notice(skillError ?: "没有可导入的分享内容。请分享支持的文档、图片、文字或 Skill。")
                    return@withLock
                }
                mutableState.update { ui ->
                    val details = buildList {
                        if (text != null) add("收到分享文字")
                        if (request.textTruncated) add("长文本已截取到草稿长度上限")
                        if (imported > 0) add("导入 $imported 个文件")
                        if (installedSkills > 0) add("导入 $installedSkills 个 Skill，可在技能页启用")
                        if (attachments.isNotEmpty()) add("添加 ${attachments.size} 个附件")
                        if (rejected > 0) add("$rejected 项未能读取")
                        skillError?.let(::add)
                    }
                    ui.copy(attachments = (ui.attachments + attachments).takeLast(8),
                        incomingText = text ?: ui.incomingText, shareRevision = ui.shareRevision + 1,
                        shareHasDocuments = imported > 0 && text == null && attachments.isEmpty(),
                        shareHasSkills = installedSkills > 0 && imported == 0 && text == null && attachments.isEmpty(),
                        notice = details.joinToString(" · "))
                }
            }
        }
    }

    override fun dismissNotice() = notice(null)

    override fun newConversation() {
        if (activeRun?.isActive == true) return notice("请先结束正在执行的任务。")
        val id = UUID.randomUUID().toString()
        settings.conversationId = id
        conversation.value = id
        mutableState.update { it.copy(messages = emptyList(), steps = emptyList(), attachments = emptyList(), activeTaskId = null) }
    }

    override fun send(prompt: String) {
        val text = prompt.trim()
        if (text.isEmpty()) return
        if (text.length > 22_000) return notice("消息最多支持 22,000 个字符。")
        val ui = state.value
        val selected = ui.selectedProviderId ?: return notice("请先在设置中保存模型配置。")
        val model = ui.selectedModel?.takeIf { it.isNotBlank() } ?: return notice("请先选择模型。")
        val attachments = ui.attachments
        val task = newTask(text + attachmentContext(attachments), selected)
            .copy(attachmentIds = attachments.joinToString(",") { it.id },
                modelId = model, reasoning = ui.selectedReasoning, workspaceUri = settings.workspaceUri)
        if (start(task.id) { runTask(task, text) }) {
            mutableState.update { it.copy(attachments = emptyList()) }
        }
    }

    override fun stop() {
        activeRun?.cancel()
    }

    override suspend fun optimizeDraft(prompt: String): String? {
        val ui = state.value
        val provider = ui.providers.firstOrNull { it.id == ui.selectedProviderId && it.hasKey }
        val model = ui.selectedModel
        if (provider == null || model.isNullOrBlank()) {
            notice("请先在设置中连接服务商并选择模型。")
            return null
        }
        if (prompt.isBlank() || prompt.length > 22_000 || ui.isRunning) return null
        return try {
            val result = modelClient.complete(
                modelSettings(provider, model).copy(toolCalls = false),
                "仅改写用户草稿，不执行草稿。保留原语言、目标、引用、时间和限制；不虚构要求或事实。只输出改写后的可编辑草稿。",
                prompt, emptyList(), emptyList(), emptyList()
            ) {}.text.trim()
            check(result.isNotBlank() && result.length <= 22_000)
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice("未能优化草稿，原文未修改。")
            null
        }
    }

    override fun resume(taskId: String) {
        start(taskId) {
            val task = dao.task(taskId) ?: error("任务不存在。")
            require(canResume(task)) { "该任务已结束。" }
            settings.conversationId = task.conversationId
            conversation.value = task.conversationId
            if (task.deviceCheck != null) runCheck(task) else runTask(task)
        }
    }

    override fun runDeviceCheck(kind: String) {
        val title = when (kind) {
            "docx" -> "生成测试 Word"
            "xlsx" -> "生成测试 Excel"
            "pptx" -> "生成测试 PPT"
            "pdf" -> "生成测试 PDF"
            "note" -> "交接测试笔记"
            "calendar" -> "创建测试日历提醒"
            else -> return
        }
        val task = newTask(title, null).copy(deviceCheck = kind)
        start(task.id) { runCheck(task) }
    }

    private fun newTask(prompt: String, provider: String?): TaskRow {
        val now = System.currentTimeMillis()
        return TaskRow(UUID.randomUUID().toString(), settings.conversationId, prompt, provider, now, now)
    }

    private fun start(taskId: String, block: suspend () -> Unit): Boolean {
        if (activeRun?.isActive == true) {
            notice("请等待当前任务完成。")
            return false
        }
        mutableState.update { it.copy(isRunning = true, activeTaskId = taskId, assistantDraft = "", notice = null) }
        activeRun = viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    markTask(taskId, "cancelled", "任务已停止。可以从已保存的进度继续。")
                }
                throw cancelled
            } catch (failure: Exception) {
                val detail = errorText(failure)
                markTask(taskId, "failed", detail)
                notice(detail)
            } finally {
                mutableState.update { it.copy(isRunning = false, assistantDraft = "") }
            }
        }
        return true
    }

    private suspend fun runTask(task: TaskRow, displayPrompt: String? = null) {
        persistRunning(task, displayPrompt)
        val model = withContext(Dispatchers.IO) {
            val provider = settings.providers().firstOrNull { it.id == task.providerId }
                ?: error("该任务的模型配置不存在。")
            modelSettings(provider, task.modelId ?: provider.model, effort(task.reasoning))
        }
        val history = dao.priorMessages(task.conversationId, task.id).asReversed().map {
            ConversationMessage(if (it.isUser) "user" else "assistant", it.text)
        }
        val outcome = runner.run(
            taskId = task.id,
            prompt = task.prompt,
            settings = model,
            checkpoint = task.checkpoint?.let(AgentCheckpoint::fromJson),
            onCheckpoint = { checkpoint ->
                val row = dao.task(task.id) ?: task
                dao.saveTask(row.copy(checkpoint = checkpoint.toJson(), updatedAt = System.currentTimeMillis()))
            },
            onEvent = { event -> recordEvent(task.id, event) },
            context = history,
            workspaceAvailable = task.workspaceUri != null,
            onUsage = { requestId, usage ->
                withContext(NonCancellable) {
                    dao.recordUsage(TokenUsageRow(requestId, LocalDate.now().toString(),
                        usage.inputTokens, usage.outputTokens, usage.totalTokens))
                }
            }
        ) { actionId, call ->
            platform.execute(task.id, actionId, call, task.attachmentIds.split(',').toSet(), task.workspaceUri?.let(Uri::parse))
        }
        val paused = outcome.status == "needs_user_action" && outcome.checkpoint.hasPendingActions
        finishTask(task, outcome.status, outcome.answer, paused)
    }

    private suspend fun runCheck(task: TaskRow) {
        persistRunning(task, task.prompt)
        val kind = task.deviceCheck ?: error("没有可运行的检查。")
        val image = if (kind == "pptx") files.registerSampleImage(R.drawable.launcher_foreground) else null
        val call = deviceCheckCall(kind, image?.id)
        val actionId = "${task.id}:device-check"
        recordEvent(task.id, AgentEvent("tool_started", "正在执行设备检查", actionId, call.name))
        val result = platform.execute(task.id, actionId, call, setOfNotNull(image?.id))
        recordEvent(task.id, AgentEvent("tool_finished", result.summary, actionId, call.name, result))
        finishTask(task, when (result.status) {
            "failed", "unsupported", "partial" -> "failed"
            "handed_off", "needs_user_action" -> "needs_user_action"
            else -> "completed"
        }, result.summary, result.data.optBoolean("retryAfterUserAction"))
    }

    private suspend fun persistRunning(task: TaskRow, displayPrompt: String?) {
        database.withTransaction {
            dao.saveTask(task.copy(status = "running", detail = "", updatedAt = System.currentTimeMillis()))
            if (displayPrompt != null) {
                dao.saveMessage(MessageRow("${task.id}:user", task.conversationId, task.id, true, displayPrompt, task.createdAt))
            }
        }
    }

    private suspend fun finishTask(task: TaskRow, status: String, answer: String, awaitingInput: Boolean) {
        database.withTransaction {
            val now = System.currentTimeMillis()
            val latest = dao.task(task.id) ?: task
            dao.saveTask(latest.copy(status = status, detail = answer, updatedAt = now, awaitingInput = awaitingInput))
            if (answer.isNotBlank()) {
                dao.saveMessage(MessageRow("${task.id}:assistant", task.conversationId, task.id, false, answer, now))
            }
        }
    }

    private suspend fun markTask(id: String, status: String, detail: String) {
        val latest = dao.task(id) ?: return
        dao.saveTask(latest.copy(status = status, detail = detail, updatedAt = System.currentTimeMillis()))
    }

    private suspend fun recordEvent(taskId: String, event: AgentEvent) {
        when (event.phase) {
            "stream" -> mutableState.update { it.copy(assistantDraft = event.message) }
            "tool_started", "tool_finished" -> {
                val id = event.actionId ?: return
                val tool = event.toolName ?: return
                val result = event.result
                val previous = dao.step(id)
                dao.saveStep(StepRow(id, taskId, tool, result?.status ?: "running", result?.summary ?: event.message,
                    previous?.createdAt ?: System.currentTimeMillis()))
            }
        }
    }

    override fun addText() = launchAction {
        val uri = screen(ScreenRequest.Pick(PickPurpose.TEXT)) as? Uri ?: return@launchAction
        val attachment = withContext(Dispatchers.IO) { addTextAttachment(uri) }
        mutableState.update { it.copy(attachments = (it.attachments + attachment).takeLast(8)) }
    }

    override fun addImage() = launchAction {
        val uri = screen(ScreenRequest.Pick(PickPurpose.IMAGE)) as? Uri ?: return@launchAction
        val image = files.registerImage(uri)
        val attachment = FlairAttachment(image.id, image.displayName, "image")
        mutableState.update { it.copy(attachments = (it.attachments + attachment).takeLast(8)) }
    }

    override fun removeAttachment(id: String) {
        mutableState.update { it.copy(attachments = it.attachments.filterNot { item -> item.id == id }) }
    }

    private fun addTextAttachment(uri: Uri): FlairAttachment {
        val resolver = app.contentResolver
        require(uri.scheme == "content") { "请使用系统文件选择器。" }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }?.take(120) ?: "文本.txt"
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(64_001)
            var position = 0
            while (position < buffer.size) {
                val count = input.read(buffer, position, buffer.size - position)
                if (count < 0) break
                if (count == 0) error("无法读取文本。")
                position += count
            }
            buffer.copyOf(position)
        } ?: error("无法读取文本。")
        require(bytes.size in 1..64_000) { "请选择 64 KB 以内的 UTF-8 文本。" }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        require('\u0000' !in text && text.isNotBlank()) { "请选择有效的文本文件。" }
        val id = UUID.randomUUID().toString()
        val directory = File(app.filesDir, "selected-text")
        check(directory.isDirectory || directory.mkdirs()) { "无法保存所选文本。" }
        File(directory, id).writeText(text)
        return FlairAttachment(id, name, "text")
    }

    private fun attachmentContext(attachments: List<FlairAttachment>): String {
        if (attachments.isEmpty()) return ""
        return attachments.joinToString(prefix = "\n\n用户本次选择的附件（仅引用资源 ID）：\n", separator = "\n") {
            val name = it.name.replace('\n', ' ').replace('\r', ' ')
            val type = if (it.kind == "image") "图片" else "文本"
            "$type $name · ${it.id}"
        }
    }

    override fun openArtifact(id: String) = launchAction {
        val artifact = lookupArtifact(id)
        if (screen(ScreenRequest.Launch(files.openIntent(artifact))) != true) {
            check(dao.artifact(id)?.isGeneratedPdf() == true) { "手机上没有可打开此文件的应用。" }
            previewGeneratedPdf(artifact)
        }
    }

    private fun previewGeneratedPdf(artifact: GeneratedArtifact) {
        val preview = FlairArtifactPreview(artifact.fileName, "", false, files.artifactUri(artifact))
        mutableState.update { it.copy(artifactPreview = preview) }
    }

    override fun previewArtifact(id: String) = launchAction {
        val artifact = lookupArtifact(id)
        if (artifact.mimeType == DocumentFormat.PDF.mimeType) {
            check(dao.artifact(id)?.isGeneratedPdf() == true) { "请使用兼容的阅读器打开此文件。" }
            previewGeneratedPdf(artifact)
            return@launchAction
        }
        val text = files.readSourcePreview(artifact) ?: error("此文件可通过兼容应用打开。")
        val html = artifact.fileName.substringAfterLast('.').lowercase(Locale.ROOT) in setOf("html", "htm")
        mutableState.update { it.copy(artifactPreview = FlairArtifactPreview(artifact.fileName, text, html)) }
    }

    override fun closeArtifactPreview() {
        mutableState.update { it.copy(artifactPreview = null) }
    }

    override fun exportArtifact(id: String) = launchAction {
        val artifact = lookupArtifact(id)
        val destination = screen(ScreenRequest.Export(files.createDocumentIntent(artifact))) as? Uri ?: return@launchAction
        files.exportTo(artifact, destination)
        notice("已另存为 ${artifact.fileName}。")
    }

    override fun shareArtifact(id: String) = launchAction {
        val artifact = lookupArtifact(id)
        check(screen(ScreenRequest.Launch(files.shareIntent(artifact))) == true) { "系统分享不可用。" }
    }

    private suspend fun lookupArtifact(id: String): GeneratedArtifact =
        dao.artifact(id)?.let { GeneratedArtifact(it.id, it.name, it.mimeType, it.bytes) } ?: error("找不到该文件。")

    override fun importSkill() = launchAction {
        val uri = screen(ScreenRequest.Pick(PickPurpose.SKILL)) as? Uri ?: return@launchAction
        val skill = skillRegistry.importSkill(uri)
        refreshSkills()
        notice("已导入 ${skill.name}，可在技能页启用。")
    }

    override fun openDoubaoSkillSource() = openSkillPage("https://www.doubao.com/work/docs/zh-cn/articles/081010973544")

    override fun openPublicSkillCatalog() = openSkillPage("https://findskill.com/")

    override fun openProductPage(updates: Boolean) = openSkillPage(
        if (updates) "https://github.com/HIUPAC/Carb/releases" else "https://houpac.top/"
    )

    private fun openSkillPage(url: String) = launchAction {
        val result = screen(ScreenRequest.Launch(Intent(Intent.ACTION_VIEW, url.toUri())))
        check(result == true) { "无法打开浏览器，请手动访问：$url" }
    }

    override fun searchPublicSkills(query: String) {
        if (query.trim().length > 100) return notice("搜索词最多支持 100 个字符。")
        publicSkillSearch?.cancel()
        mutableState.update { it.copy(publicSkillSearching = true, publicSkillMessage = "") }
        publicSkillSearch = viewModelScope.launch {
            val result = providerQuery { publicSkills.search(query.trim()) }
            val matches = result.getOrNull()
            mutableState.update { it.copy(
                publicSkillSearching = false,
                publicSkills = matches.orEmpty().map { item ->
                    FlairPublicSkill(item.title, item.description, item.slug, item.downloadUrl)
                },
                publicSkillMessage = when {
                    matches == null -> "技能广场暂时无法查询，可以在浏览器中打开。"
                    matches.isEmpty() -> "没有找到匹配的公开 Skill。"
                    else -> ""
                }
            ) }
        }
    }

    override fun installSkillFromUrl(url: String) = launchAction {
        val skill = skillRegistry.installFromUrl(url)
        refreshSkills()
        notice("已安装 ${skill.name}，可在技能页启用。")
    }

    override fun syncSkill(id: String) = launchAction {
        val skill = skillRegistry.sync(id)
        refreshSkills()
        notice("已从原来源同步 ${skill.name}。")
    }

    override fun setSkillEnabled(id: String, enabled: Boolean) = launchAction {
        skillRegistry.setEnabled(id, enabled)
        refreshSkills()
    }

    override fun removeSkill(id: String) = launchAction {
        skillRegistry.remove(id)
        refreshSkills()
    }

    override fun saveProvider(form: ProviderForm, apiKey: String) = launchAction {
        val preset = ProviderCatalog.find(form.presetId)
        val normalized = if (preset == null) {
            form.copy(name = form.name.trim(), baseUrl = form.baseUrl.trim().trimEnd('/'),
                model = form.model.trim(), presetId = null)
        } else {
            form.copy(name = preset.name, baseUrl = preset.baseUrl,
                model = form.model.trim().ifBlank { preset.defaultModel }, protocol = ModelProtocol.valueOf(preset.protocol.name))
        }
        require(normalized.name.length in 1..80 && validModel(normalized.model, allowEmpty = true)) {
            "请填写有效的模型配置名称和模型 ID。"
        }
        require(validServiceUrl(normalized.baseUrl)) { "请输入有效的 HTTPS 模型 API 地址。" }
        val key = apiKey.trim()
        require(key.length <= 4096 && key.none { it.isISOControl() }) { "API Key 格式无效。" }
        val id = withContext(Dispatchers.IO) { settingsMutex.withLock { settings.saveProvider(normalized, key) } }
        providerQueries.remove(id)?.cancel()
        mutableState.update { it.copy(connections = it.connections - id) }
        refreshSettings()
        refreshProvider(id)
        notice("模型配置已保存。")
    }

    override fun selectProvider(id: String) = launchAction {
        require(state.value.providers.any { it.id == id }) { "找不到模型配置。" }
        settings.selectedProviderId = id
        refreshSettings()
        if (state.value.connections[id] == null) refreshProvider(id)
    }

    override fun removeProvider(id: String) = launchAction {
        withContext(Dispatchers.IO) { settingsMutex.withLock { settings.removeProvider(id) } }
        providerQueries.remove(id)?.cancel()
        mutableState.update { it.copy(connections = it.connections - id) }
        refreshSettings()
    }

    override fun refreshProvider(id: String) {
        val profile = state.value.providers.firstOrNull { it.id == id } ?: return
        providerQueries.remove(id)?.cancel()
        val preset = ProviderCatalog.find(profile.presetId)
        mutableState.update { ui -> ui.copy(connections = ui.connections + (id to
            (ui.connections[id] ?: FlairConnection()).copy(refreshing = true, quotaUrl = preset?.consoleUrl))) }
        providerQueries[id] = viewModelScope.launch {
            try {
                val model = withContext(Dispatchers.IO) { modelSettings(profile, profile.model) }
                val result = coroutineScope {
                    val models = async { providerQuery { directory.listModels(model) } }
                    val quota = async { providerQuery { directory.queryQuota(model) } }
                    val modelResult = models.await()
                    val quotaResult = quota.await()
                    val fetched = modelResult.getOrNull()
                    val quotaValue = quotaResult.getOrNull()
                    FlairConnection(
                        models = fetched ?: state.value.connections[id]?.models.orEmpty(),
                        modelsMessage = when {
                            fetched == null -> safeProviderError(modelResult.exceptionOrNull(), model.apiKey)
                            fetched.isEmpty() -> "服务未返回可用模型，可手动填写模型 ID。"
                            else -> "已查询到 ${fetched.size} 个模型"
                        },
                        quotaMessage = quotaValue?.let { value ->
                            (listOf(value.message) + value.items.map { "${it.label} ${it.value}" })
                                .filter(String::isNotBlank).joinToString("\n")
                        } ?: safeProviderError(quotaResult.exceptionOrNull(), model.apiKey),
                        quotaUrl = preset?.consoleUrl,
                        checkedAt = quotaValue?.checkedAt ?: System.currentTimeMillis()
                    )
                }
                mutableState.update { ui ->
                    val updated = ui.copy(connections = ui.connections + (id to result))
                    if (ui.selectedProviderId == id) withModel(updated, profile, ui.selectedModel, effort(ui.selectedReasoning)) else updated
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = safeProviderError(failure, "")
                mutableState.update { ui -> ui.copy(connections = ui.connections + (id to
                    (ui.connections[id] ?: FlairConnection()).copy(refreshing = false, modelsMessage = message, quotaMessage = message))) }
            }
        }
    }

    override fun selectModel(model: String) {
        val value = model.trim()
        if (!validModel(value)) return notice("模型 ID 格式无效。")
        mutableState.update { ui ->
            val provider = ui.providers.firstOrNull { it.id == ui.selectedProviderId } ?: return@update ui
            withModel(ui, provider, value, effort(ui.selectedReasoning))
        }
    }

    override fun selectReasoning(value: String) {
        mutableState.update { ui ->
            if (ui.reasoningOptions.none { it.value == value }) ui else ui.copy(selectedReasoning = value)
        }
    }

    private fun modelSettings(provider: ProviderForm, model: String, reasoning: ReasoningEffort = ReasoningEffort.AUTO) =
        ModelSettings(provider.baseUrl, model, settings.readKey(provider), ProviderProtocol.valueOf(provider.protocol.name),
            provider.toolCalls, presetId = provider.presetId, reasoning = reasoning)

    private fun withModel(ui: FlairUiState, provider: ProviderForm?, preferred: String?, reasoning: ReasoningEffort): FlairUiState {
        val model = preferred?.takeIf { validModel(it) } ?: provider?.model?.takeIf { validModel(it) }
            ?: provider?.let { ui.connections[it.id]?.models?.firstOrNull() }
        val options = if (provider == null || model == null) listOf(ReasoningEffort.AUTO)
            else ProviderCatalog.reasoningOptions(provider.presetId, model, ProviderProtocol.valueOf(provider.protocol.name))
        return ui.copy(selectedModel = model, selectedReasoning = (reasoning.takeIf { it in options } ?: ReasoningEffort.AUTO).name,
            reasoningOptions = options.map { FlairReasoning(it.name, it.label) })
    }

    private fun validModel(value: String, allowEmpty: Boolean = false): Boolean =
        value.length in (if (allowEmpty) 0 else 1)..200 && value.none { it.isISOControl() || it.isWhitespace() }

    private fun effort(value: String?): ReasoningEffort =
        ReasoningEffort.entries.firstOrNull { it.name == value } ?: ReasoningEffort.AUTO

    private suspend fun <T> providerQuery(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    private fun safeProviderError(failure: Throwable?, key: String): String {
        val message = failure?.message ?: return "查询失败。"
        return (if (key.isBlank()) message else message.replace(key, "•••")).take(300)
    }

    override fun chooseWorkspace() = launchAction {
        val current = settings.workspaceUri?.let(Uri::parse)
        val picked = screen(ScreenRequest.PickWorkspace(current)) as? Uri ?: return@launchAction
        workspaceMutex.withLock {
            require(activeRun?.isActive != true) { "请先结束正在执行的任务。" }
            val previous = settings.workspaceUri?.let(Uri::parse)
            val selected = workspace.persist(picked)
            settings.workspaceUri = selected.uri.toString()
            mutableState.update { it.copy(workspace = FlairWorkspace(selected.name, selected.writable)) }
            if (previous != null && previous != selected.uri) workspace.release(previous)
        }
    }

    override fun clearWorkspace() = launchAction {
        workspaceMutex.withLock {
            require(activeRun?.isActive != true) { "请先结束正在执行的任务。" }
            val previous = settings.workspaceUri?.let(Uri::parse) ?: return@withLock
            settings.workspaceUri = null
            mutableState.update { it.copy(workspace = null) }
            workspace.release(previous)
        }
    }

    private suspend fun refreshWorkspace() {
        val current = settings.workspaceUri?.let(Uri::parse) ?: return
        val inspected = providerQuery { workspace.inspect(current) }.getOrNull()
        if (inspected == null) {
            settings.workspaceUri = null
            notice("工作目录授权已失效，请重新选择。")
        } else mutableState.update { it.copy(workspace = FlairWorkspace(inspected.name, inspected.writable)) }
    }

    override fun exportArtifactToWorkspace(id: String) = launchAction {
        workspaceMutex.withLock {
            val folder = settings.workspaceUri?.let(Uri::parse) ?: error("请先选择工作目录。")
            val exported = workspace.exportArtifact(folder, lookupArtifact(id))
            notice("已保存到工作目录 · ${exported.name}")
        }
    }

    override fun saveProfileName(name: String) {
        val value = name.trim()
        if (!validProfileName(value)) {
            return notice("用户名最多支持 32 个字符。")
        }
        settings.profileName = value
        mutableState.update { it.copy(profileName = value) }
    }

    private fun validProfileName(name: String): Boolean =
        name.codePointCount(0, name.length) <= 32 && name.none(Char::isISOControl)

    override fun pickCustomAvatar() = launchAction {
        val uri = screen(ScreenRequest.Pick(PickPurpose.AVATAR)) as? Uri ?: return@launchAction
        val name = withContext(Dispatchers.IO) { storeAvatar(uri) }
        val previous = settings.customAvatar
        settings.customAvatar = name
        mutableState.update { it.copy(customAvatarUri = avatarFile(name)?.let(Uri::fromFile)?.toString()) }
        if (previous != null) withContext(Dispatchers.IO) { avatarFile(previous)?.delete() }
    }

    private fun avatarFile(name: String): File? =
        name.takeIf { it.matches(Regex("[a-f0-9-]{36}\\.jpg")) }?.let { File(File(app.filesDir, "profile"), it) }

    private fun storeAvatar(uri: Uri): String {
        require(uri.scheme == "content") { "请选择手机中的图片。" }
        val resolver = app.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth in 1..16_384 && bounds.outHeight in 1..16_384) { "无法读取头像图片或尺寸过大。" }
        val options = BitmapFactory.Options()
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1_024) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("无法解码头像图片。")
        val name = "${UUID.randomUUID()}.jpg"
        val file = checkNotNull(avatarFile(name))
        try {
            check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "无法保存头像。" }
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) { "无法保存头像。" } }
        } catch (failure: Exception) {
            file.delete()
            throw failure
        } finally {
            bitmap.recycle()
        }
        return name
    }

    @Suppress("DEPRECATION")
    override fun loadInstalledApps() {
        if (state.value.appsLoading) return
        mutableState.update { it.copy(appsLoading = true) }
        viewModelScope.launch {
            try {
                attempt {
                    val visible = withContext(Dispatchers.IO) {
                        val pm = app.packageManager
                        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                            .map { FlairInstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
                            .distinctBy(FlairInstalledApp::packageName)
                            .sortedWith(compareBy({ it.label.lowercase(Locale.getDefault()) }, { it.packageName }))
                    }
                    mutableState.update { it.copy(installedApps = visible) }
                }
            } finally {
                mutableState.update { it.copy(appsLoading = false) }
            }
        }
    }

    fun checkOfficeOnFirstLaunch() {
        if (settings.officeDiagnostic == null) runOfficeChecks()
    }

    override fun runOfficeChecks() {
        if (officeJob?.isActive == true) return
        officeJob = viewModelScope.launch {
            var results = OFFICE_FORMATS.map { FlairOfficeCheck(it.extension, "pending", "") }
            for (format in OFFICE_FORMATS) {
                results = results.map { if (it.format == format.extension) it.copy(status = "running") else it }
                mutableState.update { it.copy(officeChecks = results) }
                val outcome = providerQuery { documentService.checkOffice(format) }
                results = results.map {
                    if (it.format != format.extension) it
                    else if (outcome.isSuccess) it.copy(status = "passed", detail = "已生成并通过文件结构校验")
                    else it.copy(status = "failed", detail = safeProviderError(outcome.exceptionOrNull(), ""))
                }
                mutableState.update { it.copy(officeChecks = results) }
            }
            settings.officeDiagnostic = JSONArray(results.map {
                JSONObject().put("format", it.format).put("status", it.status).put("detail", it.detail)
            }).toString()
        }
    }

    private fun loadOfficeChecks(): List<FlairOfficeCheck> {
        val saved = runCatching { JSONArray(settings.officeDiagnostic ?: "[]") }.getOrElse { JSONArray() }
        val checks = (0 until saved.length()).mapNotNull(saved::optJSONObject).associateBy { it.optString("format") }
        return OFFICE_FORMATS.map { format ->
            val match = checks[format.extension]
            FlairOfficeCheck(format.extension, match?.optString("status") ?: "pending", match?.optString("detail").orEmpty())
        }
    }

    override fun loadCalendars() = launchAction {
        if (!hasCalendarPermission(app)) {
            screen(ScreenRequest.CalendarPermission)
            if (!hasCalendarPermission(app)) return@launchAction notice("日历权限未授予。创建提醒时可以改用系统日历编辑页。")
        }
        val calendars = calendar.writableCalendars().map { FlairCalendar(it.id, it.name, it.accountName) }
        mutableState.update { it.copy(calendars = calendars) }
        if (calendars.isEmpty()) notice("没有可写的系统日历。")
    }

    override fun selectCalendar(id: Long) {
        if (state.value.calendars.none { it.id == id }) return
        settings.defaultCalendarId = id
        mutableState.update { it.copy(defaultCalendarId = id) }
    }

    override fun shareNote(id: String) = launchAction {
        val result = platform.shareSavedNote(id)
        notice(result.summary)
    }

    override fun confirmNoteSaved(id: String) = launchAction {
        val note = dao.note(id) ?: error("找不到该笔记草稿。")
        require(note.status == "handed_off" || note.status == "confirmed") { "请先将草稿交给笔记应用。" }
        dao.saveNote(note.copy(status = "confirmed"))
        dao.step(id)?.let { dao.saveStep(it.copy(status = "created", detail = "已由你确认在笔记应用中保存。")) }
        notice("已记录你的保存确认。")
    }

    private suspend fun refreshSkills() {
        val values = skillRegistry.list().map {
            FlairSkill(it.id, it.name, it.description, it.enabled, it.builtIn, it.sourceUrl, it.omittedResources)
        }
        mutableState.update { it.copy(skills = values) }
    }

    private suspend fun refreshSettings() {
        val providers = withContext(Dispatchers.IO) { settings.providers() }
        val selected = settings.selectedProviderId?.takeIf { id -> providers.any { it.id == id } } ?: providers.firstOrNull()?.id
        val custom = settings.customAvatar?.let(::avatarFile)?.takeIf(File::isFile)?.let(Uri::fromFile)?.toString()
        mutableState.update { ui ->
            val existingModel = ui.selectedModel.takeIf { selected == ui.selectedProviderId &&
                ui.providers.firstOrNull { it.id == selected } == providers.firstOrNull { it.id == selected } }
            val updated = ui.copy(avatarId = settings.avatarId, nightGlow = settings.nightGlow, profileName = settings.profileName,
                customAvatarUri = custom, defaultCalendarId = settings.defaultCalendarId,
                providers = providers, selectedProviderId = selected)
            withModel(updated, providers.firstOrNull { it.id == selected }, existingModel, effort(ui.selectedReasoning))
        }
    }

    private fun showTasks(tasks: List<TaskRow>, steps: List<StepRow>) {
        val grouped = steps.groupBy { it.taskId }.mapValues { (_, rows) ->
            rows.map { FlairStep(it.id, toolLabel(it.tool), it.status, it.detail, it.taskId) }
        }
        val zone = ZoneId.systemDefault()
        val counts = tasks.groupingBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }.eachCount()
        val today = LocalDate.now(zone)
        val formatter = DateTimeFormatter.ofPattern("MM-dd")
        val usage = (6 downTo 0).map { today.minusDays(it.toLong()) }.map {
            FlairUsagePoint(it.format(formatter), counts[it] ?: 0)
        }
        mutableState.update { ui ->
            val current = ui.activeTaskId ?: tasks.firstOrNull { it.conversationId == conversation.value }?.id
            ui.copy(
                activeTaskId = current,
                steps = grouped[current].orEmpty(),
                tasks = tasks.map { FlairTask(it.id, it.prompt.substringBefore("\n\n用户本次选择的附件"), it.status, it.updatedAt,
                    it.detail, canResume(it), grouped[it.id].orEmpty()) },
                usage = usage
            )
        }
    }

    private fun deviceInformation(): String {
        val webView = WebViewCompat.getCurrentWebViewPackage(app)?.versionName ?: "未知"
        val system = Build.VERSION.INCREMENTAL
        return "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n系统 $system · WebView $webView"
    }

    private fun notice(message: String?) {
        mutableState.update { it.copy(notice = message) }
    }

    private fun launchAction(block: suspend () -> Unit) {
        viewModelScope.launch { attempt(block) }
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            notice(errorText(failure))
        }
    }

    override fun onCleared() {
        pendingScreen.value?.reply?.cancel()
        documentService.close()
        super.onCleared()
    }

    companion object {
        private val OFFICE_FORMATS = listOf(DocumentFormat.DOCX, DocumentFormat.XLSX, DocumentFormat.PPTX)
        private val RESUMABLE = setOf("cancelled", "interrupted", "failed")
        private fun canResume(task: TaskRow): Boolean = task.status in RESUMABLE ||
            (task.status == "needs_user_action" && task.awaitingInput)
    }
}

internal fun hasCalendarPermission(app: Application): Boolean =
    ContextCompat.checkSelfPermission(app, android.Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(app, android.Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

private fun errorText(failure: Exception): String =
    failure.localizedMessage?.take(320)?.takeIf { it.isNotBlank() } ?: "操作失败，请重试。"

private fun toolLabel(tool: String): String = when (tool) {
    "read_skill" -> "读取技能"
    "read_selected_text" -> "读取资料"
    "generate_docx" -> "生成 Word"
    "generate_xlsx" -> "生成 Excel"
    "generate_source_file" -> "生成源码文件"
    "generate_source_project" -> "打包源码项目"
    "search_workspace" -> "搜索工作目录"
    "edit_workspace_text" -> "编辑工作目录文件"
    "list_workspace" -> "查看工作目录"
    "read_workspace_text" -> "读取工作目录文本"
    "save_to_workspace" -> "保存到工作目录"
    "generate_pptx" -> "生成 PPT"
    "generate_pdf" -> "生成 PDF"
    "export_file" -> "另存文件"
    "open_file" -> "打开文件"
    "handoff_note" -> "交接笔记"
    "create_calendar_reminder" -> "创建日历提醒"
    "list_calendar_reminders" -> "查询 Carb 提醒"
    "update_calendar_reminder" -> "更新日历提醒"
    "cancel_calendar_reminder" -> "取消日历提醒"
    "set_alarm" -> "交接系统闹钟"
    else -> tool
}
