package com.flair.personal.model

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

enum class QuotaStatus { AVAILABLE, UNSUPPORTED, ERROR }

data class QuotaItem(val label: String, val value: String)

data class ProviderQuota(
    val status: QuotaStatus,
    val message: String,
    val items: List<QuotaItem> = emptyList(),
    val checkedAt: Long = System.currentTimeMillis()
)

class ProviderDirectory {
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun listModels(settings: ModelSettings): List<String> {
        val preset = requirePresetMatch(settings)
        if (preset?.supportsDiscovery == false) {
            throw IOException("此预设地址未提供可用的模型列表，请使用推荐模型或手动填写模型 ID。")
        }
        val base = providerBaseUrl(settings)
        val url = base.newBuilder().apply {
            if (base.pathSegments.last().isEmpty()) removePathSegment(base.pathSegments.lastIndex)
            if (base.pathSegments.all(String::isEmpty) && base.host in setOf("api.openai.com", "api.anthropic.com")) {
                addPathSegment("v1")
            }
            if (base.pathSegments.lastOrNull() != "models") addPathSegment("models")
            if (preset?.id == "siliconflow") addQueryParameter("sub_type", "chat")
            if (settings.protocol == ProviderProtocol.ANTHROPIC) addQueryParameter("limit", "1000")
        }.build()
        val body = get(url, settings)
        val models = body.optJSONArray("data") ?: throw IOException("服务商未返回兼容的模型列表。")
        val ids = linkedSetOf<String>()
        for (index in 0 until models.length()) {
            val model = models.optJSONObject(index) ?: continue
            val id = (model.opt("id") as? String)?.trim().orEmpty()
            if (id.isEmpty() || id.length > 200 || id.any(Char::isISOControl)) continue
            if (!isConversationModel(preset?.id, model, id)) continue
            ids.add(id)
            if (ids.size >= 1000) break
        }
        return ids.toList()
    }

    suspend fun queryQuota(settings: ModelSettings): ProviderQuota {
        return try {
            when (val preset = requirePresetMatch(settings)) {
                null -> ProviderQuota(QuotaStatus.UNSUPPORTED, "自定义接口没有统一的余额查询协议，请在服务商控制台查询。")
                else -> when (preset.id) {
                    "deepseek" -> deepSeekQuota(get("https://api.deepseek.com/user/balance".toHttpUrl(), settings))
                    "moonshot" -> kimiQuota(get("https://api.moonshot.cn/v1/users/me/balance".toHttpUrl(), settings))
                    "openrouter" -> openRouterQuota(get("https://openrouter.ai/api/v1/key".toHttpUrl(), settings))
                    "minimax" -> miniMaxQuota(settings)
                    else -> ProviderQuota(QuotaStatus.UNSUPPORTED, preset.quotaNote)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            ProviderQuota(QuotaStatus.ERROR, e.message ?: "余额查询失败。")
        } catch (_: Exception) {
            ProviderQuota(QuotaStatus.ERROR, "服务商未返回可识别的额度信息。")
        }
    }

    private fun deepSeekQuota(body: JSONObject): ProviderQuota {
        val rows = body.optJSONArray("balance_infos") ?: throw IOException("服务商未返回可识别的账户余额。")
        val items = buildList {
            for (index in 0 until rows.length().coerceAtMost(8)) {
                val row = rows.optJSONObject(index) ?: continue
                val currency = (row.opt("currency") as? String)?.takeIf { it in setOf("CNY", "USD") } ?: continue
                row.amount("total_balance", currency)?.let { add(QuotaItem("可用余额", it)) }
                row.amount("granted_balance", currency)?.let { add(QuotaItem("赠送余额", it)) }
                row.amount("topped_up_balance", currency)?.let { add(QuotaItem("充值余额", it)) }
            }
        }
        if (items.isEmpty()) throw IOException("服务商未返回可识别的账户余额。")
        val message = if (body.opt("is_available") == false) "当前余额不足以调用模型。" else "DeepSeek 账户余额"
        return ProviderQuota(QuotaStatus.AVAILABLE, message, items)
    }

    private fun kimiQuota(body: JSONObject): ProviderQuota {
        if (body.optInt("code", -1) != 0) throw IOException("Kimi 未返回账户余额，请在平台核对密钥与账户。")
        val data = body.optJSONObject("data") ?: throw IOException("服务商未返回可识别的账户余额。")
        val items = buildList {
            data.amount("available_balance", "CNY")?.let { add(QuotaItem("可用余额", it)) }
            data.amount("cash_balance", "CNY")?.let { add(QuotaItem("现金余额", it)) }
            data.amount("voucher_balance", "CNY")?.let { add(QuotaItem("代金券余额", it)) }
        }
        if (items.isEmpty()) throw IOException("服务商未返回可识别的账户余额。")
        return ProviderQuota(QuotaStatus.AVAILABLE, "Kimi 账户余额", items)
    }

    private fun openRouterQuota(body: JSONObject): ProviderQuota {
        val data = body.optJSONObject("data") ?: throw IOException("服务商未返回密钥限额信息。")
        val items = buildList {
            data.amount("limit_remaining", "USD")?.let { add(QuotaItem("剩余密钥限额", it)) }
            data.amount("limit", "USD")?.let { add(QuotaItem("密钥限额", it)) }
            data.amount("usage", "USD")?.let { add(QuotaItem("此密钥累计用量", it)) }
            when (data.opt("limit_reset")) {
                "daily" -> add(QuotaItem("限额重置", "每日"))
                "weekly" -> add(QuotaItem("限额重置", "每周"))
                "monthly" -> add(QuotaItem("限额重置", "每月"))
            }
        }
        if (items.isEmpty() && !data.has("limit")) throw IOException("服务商未返回密钥限额信息。")
        val message = if (data.has("limit") && data.isNull("limit")) "此密钥未设置消费上限。账户余额请在控制台查看。"
            else "当前密钥限额。账户余额请在控制台查看。"
        return ProviderQuota(QuotaStatus.AVAILABLE, message, items)
    }

    private suspend fun miniMaxQuota(settings: ModelSettings): ProviderQuota {
        // MiniMax's CLI documents different endpoints for metered API keys and plan keys.
        val metered = settings.apiKey.trim().startsWith("sk-api-")
        val path = if (metered) "/account/query_balance" else "/v1/token_plan/remains"
        val body = get("https://api.minimax.cn$path".toHttpUrl(), settings)
        val status = body.optJSONObject("base_resp")?.optInt("status_code", -1)
        if (status != null && status != 0) throw IOException("MiniMax 未返回额度，请在控制台核对密钥和计费方案。")
        if (metered) {
            val items = buildList {
                body.amount("available_amount")?.let { add(QuotaItem("可用余额", it)) }
                body.amount("cash_balance")?.let { add(QuotaItem("现金余额", it)) }
                body.amount("voucher_balance")?.let { add(QuotaItem("代金券余额", it)) }
                body.amount("credit_balance")?.let { add(QuotaItem("信用额度", it)) }
                body.amount("owed_amount")?.let { add(QuotaItem("欠费金额", it)) }
            }
            if (items.isEmpty()) throw IOException("MiniMax 未返回可识别的账户余额。")
            return ProviderQuota(QuotaStatus.AVAILABLE, "MiniMax 账户余额（以平台记账币种为准）", items)
        }
        val models = body.optJSONArray("model_remains") ?: throw IOException("MiniMax 未返回可识别的套餐额度。")
        val items = buildList {
            for (index in 0 until models.length().coerceAtMost(12)) {
                val model = models.optJSONObject(index) ?: continue
                val name = (model.opt("model_name") as? String)?.trim()?.takeIf { it.length in 1..80 && it.none(Char::isISOControl) }
                    ?: continue
                miniMaxWindow(model, "current_interval")?.let { add(QuotaItem("$name · 当前窗口", it)) }
                miniMaxWindow(model, "current_weekly")?.let { add(QuotaItem("$name · 本周", it)) }
            }
        }
        if (items.isEmpty()) throw IOException("此 MiniMax 密钥未返回可用的套餐额度。")
        return ProviderQuota(QuotaStatus.AVAILABLE, "MiniMax 套餐剩余额度", items)
    }

    private fun miniMaxWindow(row: JSONObject, prefix: String): String? {
        val total = row.optLong("${prefix}_total_count", -1)
        val percent = row.optDouble("${prefix}_remaining_percent")
        val modelInPlan = row.optLong("current_interval_total_count") > 0 || row.optLong("current_weekly_total_count") > 0
        val status = row.optInt("${prefix}_status")
        if (!modelInPlan && total <= 0) return null
        if (status == 2) return "已用完"
        if (status == 3) return "不限量"
        if (percent in 0.0..100.0) {
            val weeklyMultiplier = if (prefix == "current_weekly") {
                row.optInt("weekly_boost_permille", 1000).takeIf { it in 1000..10000 } ?: 1000
            } else 1000
            return "${(percent.toBigDecimal() * weeklyMultiplier.toBigDecimal()).movePointLeft(3).stripTrailingZeros().toPlainString()}%"
        }
        val reported = row.optLong("${prefix}_usage_count", -1)
        // The old API used these fields for remaining counts and newer versions may report consumed counts.
        // Without an explicit percentage or status, only show the definite window size.
        if (total > 0 && reported in 0..total) return "额度 $total（服务未返回明确剩余量）"
        return null
    }

    private fun requirePresetMatch(settings: ModelSettings): ProviderPreset? {
        val preset = ProviderCatalog.matches(settings)
        if (settings.presetId != null && preset == null) throw IOException("预设服务商的地址或协议与当前配置不符。")
        return preset
    }

    private suspend fun get(url: HttpUrl, settings: ModelSettings): JSONObject {
        val key = settings.apiKey.trim()
        require(key.isNotEmpty() && key.none(Char::isISOControl)) { "请填写有效的 API Key。" }
        val request = Request.Builder().url(url).header("Accept", "application/json")
        if (settings.protocol == ProviderProtocol.ANTHROPIC) {
            request.header("x-api-key", key).header("anthropic-version", "2023-06-01")
        } else {
            request.header("Authorization", "Bearer $key")
        }
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("服务商连接失败或超时。"))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) throw IOException(when (it.code) {
                                401, 403 -> "服务商拒绝此密钥，请检查密钥及接口权限。"
                                404, 405, 410, 501 -> "此地址未提供查询接口。"
                                429 -> "查询频率受限，请稍后重试。"
                                else -> "服务商返回 HTTP ${it.code}。"
                            })
                            val source = it.body?.source() ?: throw IOException("服务商未返回查询数据。")
                            if (source.request(MAX_BYTES + 1)) throw IOException("服务商查询响应过大。")
                            val json = JSONObject(source.readUtf8())
                            if (!json.isNull("error")) throw IOException("服务商报告查询失败。")
                            if (continuation.isActive) continuation.resume(json)
                        }
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(
                            if (e is IOException) e else IOException("服务商查询响应格式无效。")
                        )
                    }
                }
            })
        }
    }

    private fun isConversationModel(presetId: String?, model: JSONObject, id: String): Boolean {
        val key = id.lowercase()
        return when (presetId) {
            "qianfan" -> (model.opt("type") as? String).let { it == null || it == "chat" }
            "doubao" -> (model.opt("domain") as? String).let { it.isNullOrBlank() || it == "LLM" || it == "VLM" }
            "gemini" -> key.startsWith("gemini-") && listOf("image", "tts", "native-audio", "embedding", "live").none(key::contains)
            "openrouter" -> model.optJSONObject("architecture")?.optJSONArray("output_modalities")?.let { modalities ->
                (0 until modalities.length()).any { modalities.optString(it) == "text" }
            } ?: true
            "openai" -> listOf("gpt-", "o1", "o3", "o4", "gpt-oss").any(key::startsWith) &&
                listOf("realtime", "transcribe", "audio", "image", "tts", "search", "moderation", "instruct").none(key::contains)
            else -> true
        }
    }

    private fun JSONObject.amount(key: String, currency: String = ""): String? {
        val value = opt(key)
        if (value !is Number && value !is String) return null
        val raw = value.toString().takeIf { it.length <= 64 } ?: return null
        val decimal = raw.toBigDecimalOrNull()?.takeIf { it.scale() in -12..18 } ?: return null
        return listOf(decimal.stripTrailingZeros().toPlainString(), currency).filter(String::isNotEmpty).joinToString(" ")
    }

    private companion object {
        const val MAX_BYTES = 5_000_000L
    }
}

internal fun providerBaseUrl(settings: ModelSettings): HttpUrl {
    val suffix = when (settings.protocol) {
        ProviderProtocol.CHAT_COMPLETIONS -> "/chat/completions"
        ProviderProtocol.RESPONSES -> "/responses"
        ProviderProtocol.ANTHROPIC -> "/messages"
    }
    val address = settings.baseUrl.trim().trimEnd('/')
    val url = address.removeSuffix(suffix).toHttpUrlOrNull()
        ?: throw IllegalArgumentException("请输入有效的 HTTPS 模型 API 地址。")
    require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
        "模型 API 地址须为 HTTPS，且不含凭据、参数或片段。"
    }
    return url
}
