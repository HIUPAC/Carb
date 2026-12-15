package com.flair.personal.model

enum class ProviderProtocol {
    CHAT_COMPLETIONS,
    RESPONSES,
    ANTHROPIC
}

enum class ReasoningEffort(val label: String, internal val wireValue: String) {
    AUTO("自动", ""),
    OFF("关闭", "none"),
    LOW("低", "low"),
    MEDIUM("中", "medium"),
    HIGH("高", "high"),
    XHIGH("极高", "xhigh"),
    MAX("最大", "max")
}

data class ModelSettings(
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val protocol: ProviderProtocol = ProviderProtocol.CHAT_COMPLETIONS,
    val toolCalls: Boolean = true,
    val presetId: String? = null,
    val reasoning: ReasoningEffort = ReasoningEffort.AUTO
) {
    override fun toString(): String = "ModelSettings(protocol=$protocol, toolCalls=$toolCalls)"
}
