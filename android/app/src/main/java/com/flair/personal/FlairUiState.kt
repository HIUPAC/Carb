package com.flair.personal

import java.net.URI

internal fun validServiceUrl(value: String): Boolean = runCatching {
    val url = URI(value.trim())
    url.scheme.equals("https", ignoreCase = true) && !url.host.isNullOrBlank() &&
        url.userInfo == null && url.fragment == null && url.query == null &&
        (url.port == -1 || url.port in 1..65535) && !url.rawAuthority.endsWith(':')
}.getOrDefault(false)

enum class ModelProtocol(val label: String) {
    CHAT_COMPLETIONS("Chat Completions"),
    RESPONSES("Responses"),
    ANTHROPIC("Anthropic Messages")
}

data class ProviderForm(
    val id: String = "",
    val name: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val protocol: ModelProtocol = ModelProtocol.CHAT_COMPLETIONS,
    val hasKey: Boolean = false,
    val toolCalls: Boolean = true,
    val presetId: String? = null
) {
    internal fun sameEndpoint(url: String, protocolName: String) =
        protocol.name == protocolName && baseUrl.trim().trimEnd('/') == url.trim().trimEnd('/')

    // Bind new secrets to the exact connection they were saved for. This also
    // prevents a partial settings write from pairing a new key with an old URL.
    internal fun secretContext(): String =
        listOf("carb-v2", id, protocol.name, baseUrl.trim().trimEnd('/')).joinToString("\u0000")
}

data class FlairProviderPreset(val id: String, val name: String, val baseUrl: String, val protocol: ModelProtocol,
    val defaultModel: String, val region: String)
data class FlairConnection(val models: List<String> = emptyList(), val modelsMessage: String = "",
    val quotaMessage: String = "", val quotaUrl: String? = null, val refreshing: Boolean = false,
    val checkedAt: Long? = null)
data class FlairReasoning(val value: String, val label: String)
data class FlairWorkspace(val name: String, val writable: Boolean = true)
data class FlairInstalledApp(val packageName: String, val label: String)
data class FlairTokenDay(val date: String, val inputTokens: Long?, val outputTokens: Long?, val totalTokens: Long, val requests: Int)
data class FlairOfficeCheck(val format: String, val status: String, val detail: String)
data class FlairArtifactPreview(
    val title: String,
    val text: String,
    val html: Boolean,
    val pdfUri: android.net.Uri? = null
)
data class FlairWorkspaceEdit(val fileName: String, val oldText: String, val newText: String)
data class FlairPublicSkill(val name: String, val description: String, val slug: String, val downloadUrl: String)

data class FlairMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val taskId: String? = null
)

data class FlairStep(
    val id: String,
    val title: String,
    val status: String,
    val detail: String,
    val taskId: String
)

data class FlairTask(
    val id: String,
    val prompt: String,
    val status: String,
    val updatedAt: Long,
    val details: String,
    val resumable: Boolean = false,
    val steps: List<FlairStep> = emptyList()
)

data class FlairArtifact(
    val id: String,
    val name: String,
    val mimeType: String,
    val bytes: Long,
    val createdAt: Long,
    val taskId: String,
    val previewable: Boolean = false
)

data class FlairSkill(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val builtIn: Boolean,
    val sourceUrl: String? = null,
    val omittedResources: Int = 0
)

data class FlairAttachment(val id: String, val name: String, val kind: String)

data class FlairCalendar(val id: Long, val name: String, val accountName: String)

data class FlairNote(
    val id: String,
    val title: String,
    val body: String,
    val status: String,
    val createdAt: Long
)

data class FlairUsagePoint(val day: String, val count: Int)

data class FlairUiState(
    val loading: Boolean = true,
    val avatarId: Int? = null,
    val messages: List<FlairMessage> = emptyList(),
    val steps: List<FlairStep> = emptyList(),
    val tasks: List<FlairTask> = emptyList(),
    val artifacts: List<FlairArtifact> = emptyList(),
    val skills: List<FlairSkill> = emptyList(),
    val attachments: List<FlairAttachment> = emptyList(),
    val providers: List<ProviderForm> = emptyList(),
    val selectedProviderId: String? = null,
    val calendars: List<FlairCalendar> = emptyList(),
    val defaultCalendarId: Long? = null,
    val notes: List<FlairNote> = emptyList(),
    val usage: List<FlairUsagePoint> = emptyList(),
    val activeTaskId: String? = null,
    val isRunning: Boolean = false,
    val assistantDraft: String = "",
    val nightGlow: Boolean = true,
    val deviceInfo: String = "",
    val notice: String? = null,
    val providerPresets: List<FlairProviderPreset> = emptyList(),
    val connections: Map<String, FlairConnection> = emptyMap(),
    val selectedModel: String? = null,
    val selectedReasoning: String = "AUTO",
    val reasoningOptions: List<FlairReasoning> = emptyList(),
    val workspace: FlairWorkspace? = null,
    val profileName: String = "",
    val customAvatarUri: String? = null,
    val installedApps: List<FlairInstalledApp> = emptyList(),
    val appsLoading: Boolean = false,
    val tokenDays: List<FlairTokenDay> = emptyList(),
    val officeChecks: List<FlairOfficeCheck> = emptyList(),
    val appearanceMode: String = "SYSTEM",
    val pageShimmer: Boolean = false,
    val incomingText: String? = null,
    val shareRevision: Long = 0,
    val shareHasDocuments: Boolean = false,
    val shareHasSkills: Boolean = false,
    val onboardingComplete: Boolean = false,
    val glassStyle: String = "LIQUID",
    val artifactPreview: FlairArtifactPreview? = null,
    val workspaceEdit: FlairWorkspaceEdit? = null,
    val publicSkills: List<FlairPublicSkill> = emptyList(),
    val publicSkillSearching: Boolean = false,
    val publicSkillMessage: String = ""
)

interface FlairActions {
    fun saveAvatar(id: Int)
    fun send(prompt: String)
    suspend fun optimizeDraft(prompt: String): String?
    fun openProductPage(updates: Boolean)
    fun newConversation()
    fun stop()
    fun resume(taskId: String)
    fun addText()
    fun addImage()
    fun removeAttachment(id: String)
    fun openArtifact(id: String)
    fun exportArtifact(id: String)
    fun shareArtifact(id: String)
    fun importSkill()
    fun setSkillEnabled(id: String, enabled: Boolean)
    fun removeSkill(id: String)
    fun saveProvider(form: ProviderForm, apiKey: String)
    fun selectProvider(id: String)
    fun removeProvider(id: String)
    fun loadCalendars()
    fun selectCalendar(id: Long)
    fun shareNote(id: String)
    fun confirmNoteSaved(id: String)
    fun setNightGlow(enabled: Boolean)
    fun dismissNotice()
    fun runDeviceCheck(kind: String)
    fun refreshProvider(id: String)
    fun selectModel(model: String)
    fun selectReasoning(value: String)
    fun chooseWorkspace()
    fun clearWorkspace()
    fun pickCustomAvatar()
    fun saveProfileName(name: String)
    fun loadInstalledApps()
    fun runOfficeChecks()
    fun exportArtifactToWorkspace(id: String)
    fun setAppearanceMode(value: String)
    fun setPageShimmer(enabled: Boolean)
    fun clearIncomingText()
    fun completeOnboarding(name: String)
    fun setGlassStyle(style: String)
    fun openDoubaoSkillSource()
    fun installSkillFromUrl(url: String)
    fun syncSkill(id: String)
    fun previewArtifact(id: String)
    fun closeArtifactPreview()
    fun resolveWorkspaceEdit(approved: Boolean)
    fun searchPublicSkills(query: String)
    fun openPublicSkillCatalog()
}
