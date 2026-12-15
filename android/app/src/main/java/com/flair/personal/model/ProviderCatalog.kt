package com.flair.personal.model

import com.flair.personal.model.ProviderProtocol.ANTHROPIC
import com.flair.personal.model.ProviderProtocol.CHAT_COMPLETIONS
import com.flair.personal.model.ProviderProtocol.RESPONSES
import com.flair.personal.model.ReasoningEffort.AUTO
import com.flair.personal.model.ReasoningEffort.HIGH
import com.flair.personal.model.ReasoningEffort.LOW
import com.flair.personal.model.ReasoningEffort.MAX
import com.flair.personal.model.ReasoningEffort.MEDIUM
import com.flair.personal.model.ReasoningEffort.OFF
import com.flair.personal.model.ReasoningEffort.XHIGH
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

data class ProviderPreset(
    val id: String,
    val name: String,
    val region: String,
    val baseUrl: String,
    val protocol: ProviderProtocol,
    val defaultModel: String,
    val consoleUrl: String,
    val quotaNote: String,
    val supportsDiscovery: Boolean = true
)

object ProviderCatalog {
    val presets = listOf(
        ProviderPreset("deepseek", "DeepSeek", "国内", "https://api.deepseek.com", CHAT_COMPLETIONS,
            "deepseek-flash", "https://platform.deepseek.com/usage", "查询账户可用余额。"),
        ProviderPreset("moonshot", "月之暗面 · Kimi", "国内", "https://api.moonshot.cn/v1", CHAT_COMPLETIONS,
            "kimi-k3.1-pro", "https://platform.kimi.com/console/account", "查询可用余额、现金和代金券。"),
        ProviderPreset("qwen", "阿里云百炼 · 通义千问", "国内", "https://dashscope.aliyuncs.com/compatible-mode/v1", CHAT_COMPLETIONS,
            "qwen3.8-flash", "https://bailian.console.aliyun.com/", "模型密钥没有云账户余额权限，请在百炼控制台查询。", false),
        ProviderPreset("doubao", "火山方舟 · 豆包", "国内", "https://ark.cn-beijing.volces.com/api/v3", CHAT_COMPLETIONS,
            "doubao-seed-2-1-lite-260915", "https://console.volcengine.com/ark", "模型密钥没有火山账户余额权限，请在方舟控制台查询。"),
        ProviderPreset("zhipu", "智谱 · GLM", "国内", "https://open.bigmodel.cn/api/paas/v4", CHAT_COMPLETIONS,
            "glm-5.3-flash", "https://bigmodel.cn/usercenter", "请在智谱开放平台查询账户余额或套餐用量。", false),
        ProviderPreset("minimax", "MiniMax", "国内", "https://api.minimax.cn/v1", CHAT_COMPLETIONS,
            "MiniMax-M3.1-Flash", "https://platform.minimax.cn/", "按量计费密钥查询账户余额，订阅密钥查询套餐剩余。"),
        ProviderPreset("hunyuan", "腾讯云 · TokenHub", "国内", "https://tokenhub.tencentmaas.com/v1", CHAT_COMPLETIONS,
            "hy4", "https://console.cloud.tencent.com/tokenhub", "普通模型密钥无法查询腾讯云账户余额，请在 TokenHub 控制台查看。"),
        ProviderPreset("qianfan", "百度智能云 · 千帆", "国内", "https://qianfan.baidubce.com/v2", CHAT_COMPLETIONS,
            "ernie-5.1", "https://console.bce.baidu.com/qianfan/overview", "普通模型密钥无法查询百度云账户余额，请在千帆控制台查看。"),
        ProviderPreset("siliconflow", "硅基流动 · SiliconFlow", "国内", "https://api.siliconflow.cn/v1", CHAT_COMPLETIONS,
            "deepseek-ai/DeepSeek-V4-Flash", "https://cloud.siliconflow.cn/", "余额查询接口已下线，请在硅基流动控制台查看。"),
        ProviderPreset("openai", "OpenAI", "国外", "https://api.openai.com/v1", RESPONSES,
            "gpt-6-luna", "https://platform.openai.com/settings/organization/billing/overview", "模型密钥不能读取账单或余额，组织费用查询需要管理员密钥。"),
        ProviderPreset("anthropic", "Anthropic · Claude", "国外", "https://api.anthropic.com/v1", ANTHROPIC,
            "claude-sonnet-5-5", "https://platform.claude.com/settings/billing", "模型密钥不能读取账户余额，组织费用查询需要管理员密钥。"),
        ProviderPreset("gemini", "Google · Gemini", "国外", "https://generativelanguage.googleapis.com/v1beta/openai", CHAT_COMPLETIONS,
            "gemini-2.5-flash", "https://aistudio.google.com/usage", "模型密钥不能读取项目计费余额，请在 Google AI Studio 查看限额和用量。"),
        ProviderPreset("openrouter", "OpenRouter", "国外", "https://openrouter.ai/api/v1", CHAT_COMPLETIONS,
            "openrouter/auto", "https://openrouter.ai/settings/credits", "查询当前密钥的消费限额，账户余额请在控制台查看。")
    )

    fun find(id: String?): ProviderPreset? = presets.firstOrNull { it.id == id }

    internal fun matches(settings: ModelSettings): ProviderPreset? {
        val preset = find(settings.presetId) ?: return null
        val selected = settings.baseUrl.trim().trimEnd('/').toHttpUrlOrNull()
        return preset.takeIf { selected == preset.baseUrl.toHttpUrlOrNull() && settings.protocol == preset.protocol }
    }

    fun reasoningOptions(presetId: String?, model: String, protocol: ProviderProtocol): List<ReasoningEffort> {
        val id = model.trim().lowercase().removePrefix("models/")
        val options = when (presetId) {
            "deepseek" -> if (id in setOf("deepseek-flash", "deepseek-v4-pro", "deepseek-v4-flash")) listOf(OFF, LOW, HIGH, MAX) else emptyList()
            "qwen" -> when {
                id.startsWith("qwen3.8-") || id.startsWith("qwen4-max") -> listOf(OFF, LOW, MEDIUM, XHIGH)
                id.startsWith("qwen3.5-") || id.startsWith("qwen3.6-") || id.startsWith("qwen3.7-") -> listOf(OFF, LOW, MEDIUM, HIGH)
                else -> emptyList()
            }
            "doubao" -> if (id.startsWith("doubao-seed-2-1-") || id == "doubao-seed-2-0-lite-260428") {
                listOf(OFF, LOW, MEDIUM, HIGH, XHIGH, MAX)
            } else emptyList()
            "moonshot" -> if (id.startsWith("kimi-k2.6")) listOf(OFF) else emptyList()
            "zhipu" -> when {
                id.startsWith("glm-5.3") -> listOf(OFF, LOW, HIGH, MAX)
                id.startsWith("glm-5.2") -> listOf(OFF, HIGH, MAX)
                else -> emptyList()
            }
            "minimax" -> when {
                id.startsWith("minimax-m3.1-flash") -> listOf(LOW, MEDIUM, HIGH, XHIGH, MAX)
                id == "minimax-m3" -> listOf(OFF)
                else -> emptyList()
            }
            "siliconflow" -> if (id in siliconFlowReasoningModels) listOf(OFF, HIGH, MAX) else emptyList()
            "hunyuan" -> if (id == "hy4" || id == "hy3") listOf(OFF, LOW, MEDIUM, HIGH) else emptyList()
            "openai" -> openAiOptions(id)
            "anthropic" -> when {
                id.startsWith("claude-sonnet-4-6") || id.startsWith("claude-opus-4-6") ->
                    listOf(OFF, LOW, MEDIUM, HIGH, MAX)
                id.startsWith("claude-sonnet-5-5") || id.startsWith("claude-opus-5-5") ||
                    id.startsWith("claude-haiku-5-5") || id.startsWith("claude-fable-5-2") -> listOf(LOW, MEDIUM, HIGH, XHIGH, MAX)
                else -> emptyList()
            }
            "gemini" -> when {
                id.startsWith("gemini-4-hydrogen") -> listOf(LOW, MEDIUM, HIGH, XHIGH)
                id.startsWith("gemini-4-") || id.startsWith("gemini-3.1-flash-lite") ||
                    id.startsWith("gemini-3-flash") || id.startsWith("gemini-3.5-flash") ||
                    id.startsWith("gemini-2.5-pro") -> listOf(LOW, MEDIUM, HIGH)
                id.startsWith("gemini-3.1-pro") || id.startsWith("gemini-3-pro") -> listOf(LOW, HIGH)
                id.startsWith("gemini-2.5-flash") -> listOf(OFF, LOW, MEDIUM, HIGH)
                else -> emptyList()
            }
            "openrouter" -> when {
                id.startsWith("openai/") -> openAiOptions(id.substringAfter('/')).filter { it != OFF }
                id.startsWith("google/") -> reasoningOptions("gemini", id.substringAfter('/'), CHAT_COMPLETIONS).filter { it != AUTO && it != OFF }
                id.startsWith("anthropic/") -> reasoningOptions("anthropic", id.substringAfter('/'), ANTHROPIC).filter { it != AUTO && it != OFF }
                else -> emptyList()
            }
            null -> if (protocol == ANTHROPIC) emptyList() else listOf(OFF, LOW, MEDIUM, HIGH, XHIGH, MAX)
            else -> emptyList()
        }
        return listOf(AUTO) + options
    }

    private fun openAiOptions(id: String): List<ReasoningEffort> = when {
        id.startsWith("gpt-6-luna") || id.startsWith("gpt-6-sol") || id.startsWith("gpt-6.1-terra") ||
            id.startsWith("gpt-5.6") -> listOf(OFF, LOW, MEDIUM, HIGH, XHIGH, MAX)
        id.startsWith("gpt-6-astra") || id.startsWith("gpt-6.1-sol") -> listOf(LOW, MEDIUM, HIGH, XHIGH, MAX)
        id.startsWith("gpt-5.5") || id.startsWith("gpt-5.4") ||
            id.startsWith("gpt-5.3-codex") || id.startsWith("gpt-5.2") -> listOf(LOW, MEDIUM, HIGH, XHIGH)
        id == "gpt-5" || id.startsWith("gpt-5-mini") || id.startsWith("gpt-5-nano") ||
            id.startsWith("gpt-5-20") || id in setOf("o1", "o3", "o4-mini") ||
            id.startsWith("o3-mini") || id.startsWith("o4-mini-") -> listOf(LOW, MEDIUM, HIGH)
        else -> emptyList()
    }

    internal fun applyThinking(settings: ModelSettings, body: JSONObject) {
        val effort = settings.reasoning
        if (effort == AUTO) return
        val preset = matches(settings)
        require(settings.presetId == null || preset != null) { "预设服务商的地址或协议与当前配置不符。" }
        require(effort in reasoningOptions(preset?.id, settings.model, settings.protocol)) { "该模型不支持所选思考强度。" }
        val wire = effort.wireValue
        when (preset?.id) {
            "anthropic" -> {
                body.put("thinking", JSONObject().put("type", if (effort == OFF) "disabled" else "adaptive"))
                if (effort != OFF) {
                    body.put("output_config", JSONObject().put("effort", wire))
                    if (effort in setOf(HIGH, XHIGH, MAX)) body.put("max_tokens", 32_768)
                }
            }
            "moonshot", "zhipu" -> {
                body.put("thinking", JSONObject().put("type", if (effort == OFF) "disabled" else "enabled"))
                if (preset.id == "zhipu" && effort != OFF) body.put("reasoning_effort", wire)
            }
            "minimax" -> if (effort == OFF) body.put("thinking", JSONObject().put("type", "disabled"))
                else body.put("reasoning_effort", wire)
            "siliconflow" -> {
                body.put("enable_thinking", effort != OFF)
                if (effort != OFF) body.put("reasoning_effort", wire)
            }
            "hunyuan" -> {
                val thinking = JSONObject().put("type", if (effort == OFF) "disabled" else "enabled")
                if (effort != OFF) thinking.put("budget_tokens", budget(effort))
                body.put("thinking", thinking)
            }
            "qwen" -> {
                body.put("enable_thinking", effort != OFF)
                val id = settings.model.lowercase()
                if (effort != OFF && (id.startsWith("qwen3.8-") || id.startsWith("qwen4-max"))) {
                    body.put("reasoning_effort", wire)
                } else if (effort != OFF) {
                    body.put("thinking_budget", budget(effort))
                }
            }
            "openrouter" -> body.put("reasoning", JSONObject().put("effort", wire))
            else -> when (settings.protocol) {
                CHAT_COMPLETIONS -> body.put("reasoning_effort", wire)
                RESPONSES -> body.put("reasoning", JSONObject().put("effort", wire))
                ANTHROPIC -> Unit
            }
        }
    }

    internal fun requestsChatUsage(settings: ModelSettings): Boolean = matches(settings)?.id in setOf(
        "openai", "deepseek", "moonshot", "qwen", "doubao", "minimax", "hunyuan", "qianfan"
    )

    private fun budget(effort: ReasoningEffort): Int = when (effort) {
        LOW -> 1024
        MEDIUM -> 4096
        else -> 8192
    }

    private val siliconFlowReasoningModels =
        setOf("pro/deepseek-ai/deepseek-v4", "deepseek-ai/deepseek-v4-flash", "pro/zai-org/glm-5.2")
}
