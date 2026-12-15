package com.flair.personal.skills

import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class SkillSourceClient {
    private val client = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.isEmpty() || addresses.any { !it.isPublicAddress() }) {
                    throw UnknownHostException("Skill 来源必须是公网 HTTPS 地址。")
                }
                return addresses
            }
        })
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    fun source(value: String): HttpUrl = requirePublicHttps(value.trim())

    suspend fun download(url: HttpUrl, maxBytes: Int): ByteArray {
        var current = url
        repeat(5) {
            when (val reply = fetch(current, maxBytes)) {
                is Reply.Data -> return reply.bytes
                is Reply.Redirect -> {
                    val next = current.resolve(reply.location) ?: error("Skill 来源重定向无效。")
                    current = requirePublicHttps(next.toString())
                }
            }
        }
        error("Skill 来源重定向次数过多。")
    }

    private suspend fun fetch(url: HttpUrl, maxBytes: Int): Reply = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("Accept", "application/zip, application/octet-stream, text/markdown, text/plain")
            .build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("无法连接 Skill 来源。", e))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (it.isRedirect) {
                            Reply.Redirect(it.header("Location") ?: error("Skill 来源没有提供重定向地址。"))
                        } else {
                            check(it.isSuccessful) { "Skill 来源返回 HTTP ${it.code}。" }
                            val body = it.body ?: error("Skill 来源返回空内容。")
                            val type = body.contentType()
                            require(type?.subtype != "html") { "这是网页，请使用 SKILL.md 或技能包下载直链。" }
                            val stream = body.source()
                            require(!stream.request(maxBytes.toLong() + 1)) { "Skill 文件超出大小限制。" }
                            Reply.Data(stream.readByteArray())
                        }
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        })
    }

    private fun requirePublicHttps(value: String): HttpUrl {
        require(value.length in 1..2048) { "Skill 来源链接无效。" }
        val url = value.toHttpUrlOrNull() ?: error("请输入公开的 HTTPS Skill 下载地址。")
        require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.fragment == null && '.' in url.host && !url.host.endsWith(".local", ignoreCase = true)) {
            "请输入公开的 HTTPS Skill 下载地址。"
        }
        return url
    }

    private fun InetAddress.isPublicAddress(): Boolean {
        if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return false
        val first = address[0].toInt() and 0xff
        val second = address[1].toInt() and 0xff
        return if (address.size == 4) {
            first != 0 && first != 127 && first < 224 &&
                !(first == 100 && second in 64..127) && !(first == 198 && second in 18..19)
        } else first and 0xe0 == 0x20
    }

    private sealed interface Reply {
        data class Data(val bytes: ByteArray) : Reply
        data class Redirect(val location: String) : Reply
    }
}
