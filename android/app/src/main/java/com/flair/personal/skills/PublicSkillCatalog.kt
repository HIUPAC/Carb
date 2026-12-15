package com.flair.personal.skills

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

data class PublicSkill(
    val title: String,
    val slug: String,
    val description: String,
    val downloadUrl: String
)

class PublicSkillCatalog {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun search(query: String): List<PublicSkill> {
        val term = query.trim()
        require(term.length <= 100 && term.none(Char::isISOControl)) { "搜索词最多 100 个字符。" }
        // The public Find Skill website uses this service for catalog search and ZIP downloads.
        val url = CATALOG.newBuilder()
            .addQueryParameter("namespace", "public")
            .addQueryParameter("pageNumber", "1")
            .addQueryParameter("pageSize", PAGE_SIZE.toString())
            .apply { if (term.isNotEmpty()) addQueryParameter("query", term) }
            .build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(IOException("无法连接火山 Find Skill，请稍后重试。", e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val results = response.use { readResults(it) }
                        if (continuation.isActive) continuation.resume(results)
                    } catch (failure: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(failure)
                    }
                }
            })
        }
    }

    private fun readResults(response: Response): List<PublicSkill> {
        if (!response.isSuccessful) throw IOException("火山 Find Skill 返回 HTTP ${response.code}。")
        val body = response.body ?: throw IOException("火山 Find Skill 返回空内容。")
        val source = body.source()
        if (source.request(MAX_RESPONSE_BYTES + 1)) throw IOException("技能目录超出大小限制。")
        val document = try {
            JSONObject(source.readUtf8())
        } catch (failure: JSONException) {
            throw IOException("火山 Find Skill 返回了无法识别的目录。", failure)
        }
        val rows = document.optJSONArray("Skills")
        if (rows == null) {
            if (document.has("Skills") && document.isNull("Skills") && document.opt("Total") == 0) return emptyList()
            throw IOException("火山 Find Skill 返回了无法识别的目录。")
        }
        return buildList {
            for (index in 0 until rows.length().coerceAtMost(PAGE_SIZE)) {
                val row = rows.optJSONObject(index) ?: continue
                parseSkill(row)?.let(::add)
            }
        }.distinctBy(PublicSkill::slug)
    }

    private fun parseSkill(row: JSONObject): PublicSkill? {
        if (row.opt("Namespace") != "public" || row.opt("IsPrivate") != false || row.opt("Banned") != false) return null
        val slug = row.opt("Slug") as? String ?: return null
        if (slug.length !in 1..240 || slug.split('/').any { !PATH_PART.matches(it) || it == "." || it == ".." }) return null
        val title = (row.opt("Name") as? String)?.trim()?.takeIf(String::isNotEmpty) ?: slug.substringAfterLast('/')
        val description = (row.opt("Description") as? String).orEmpty().trim()
        val downloadUrl = CATALOG.newBuilder()
            .addPathSegment("download")
            .addPathSegment(slug)
            .addQueryParameter("namespace", "public")
            .build()
        return PublicSkill(title.take(120), slug, description.take(500), downloadUrl.toString())
    }

    private companion object {
        val CATALOG = "https://skills.volces.com/v1/skills".toHttpUrl()
        val PATH_PART = Regex("[a-zA-Z0-9_.-]+")
        const val PAGE_SIZE = 20
        const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024
    }
}
