package com.flair.personal.documents

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject

internal class OfficeRenderer(context: Context) {
    private val app = context.applicationContext

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun render(format: DocumentFormat, payload: JsonObject): ByteArray = withContext(Dispatchers.Main.immediate) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val result = CompletableDeferred<ByteArray>()
            val requestId = UUID.randomUUID().toString()
            val transfer = Transfer(requestId, result)
            val request = withContext(Dispatchers.Default) { payload.toString() }
            val loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(app))
                .build()
            val webView = WebView(app)
            var rendererGone = false
            try {
                webView.settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    javaScriptCanOpenWindowsAutomatically = false
                    mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                webView.webViewClient = object : WebViewClientCompat() {
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        rendererGone = true
                        result.completeExceptionally(IOException("Office 文件生成进程已退出，请重试。"))
                        return true
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                        if (matchesOrigin(request.url) && request.url.path.orEmpty().startsWith(ASSET_ROOT)) {
                            loader.shouldInterceptRequest(request.url) ?: denied()
                        } else {
                            denied()
                        }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.url.toString() != RENDERER_PAGE
                }
                WebViewCompat.addWebMessageListener(webView, BRIDGE, setOf(ORIGIN)) { _, message, origin, isMainFrame, reply ->
                    if (isMainFrame && matchesOrigin(origin) && !result.isCompleted) {
                        try {
                            val data = message.data ?: throw IOException("文件生成器返回了空消息")
                            check(data.length <= MAX_MESSAGE_CHARS) { "文件生成器消息过大" }
                            val event = JSONObject(data)
                            if (event.getString("kind") == "ready") {
                                check(!transfer.started) { "文件生成器重复启动" }
                                transfer.started = true
                                reply.postMessage(JSONObject()
                                    .put("kind", "request")
                                    .put("requestId", requestId)
                                    .put("format", format.extension)
                                    .toString())
                                var offset = 0
                                while (offset < request.length) {
                                    var end = minOf(offset + REQUEST_CHUNK_CHARS, request.length)
                                    if (end < request.length && request[end - 1].isHighSurrogate()) end--
                                    reply.postMessage(request.substring(offset, end))
                                    offset = end
                                }
                                reply.postMessage("")
                            } else {
                                transfer.receive(event)
                            }
                        } catch (failure: Exception) {
                            result.completeExceptionally(failure)
                        }
                    }
                }
                webView.loadUrl(RENDERER_PAGE)
                withTimeoutOrNull(75_000) { result.await() } ?: throw IOException("Office 文件生成超时")
            } finally {
                result.cancel()
                try {
                    if (!rendererGone) {
                        webView.stopLoading()
                        WebViewCompat.removeWebMessageListener(webView, BRIDGE)
                    }
                } finally {
                    webView.destroy()
                }
            }
        } else {
            throw IOException("请更新系统 WebView 后再生成 Office 文件。")
        }
    }

    private class Transfer(private val requestId: String, private val result: CompletableDeferred<ByteArray>) {
        var started = false
        private val output = ByteArrayOutputStream()
        private var expectedBytes = 0
        private var nextPart = 0

        fun receive(event: JSONObject) {
            check(started && event.getString("requestId") == requestId) { "文件生成器响应不匹配" }
            when (event.getString("kind")) {
                "begin" -> {
                    val bytes = event.getInt("bytes")
                    check(expectedBytes == 0 && bytes in 1..MAX_DOCUMENT_BYTES) { "生成的文件太大或为空" }
                    expectedBytes = bytes
                }
                "part" -> {
                    check(expectedBytes > 0 && event.getInt("part") == nextPart) { "文件数据分段次序错误" }
                    val chunk = Base64.decode(event.getString("data"), Base64.NO_WRAP)
                    check(chunk.isNotEmpty() && output.size() + chunk.size <= expectedBytes) { "文件数据大小错误" }
                    output.write(chunk)
                    nextPart++
                }
                "end" -> {
                    check(expectedBytes > 0 && output.size() == expectedBytes) { "文件数据尚未接收完整" }
                    result.complete(output.toByteArray())
                }
                "error" -> result.completeExceptionally(IOException(event.optString("message", "Office 文件生成失败").take(300)))
                else -> throw IOException("文件生成器消息类型无效")
            }
        }
    }

    companion object {
        const val MAX_DOCUMENT_BYTES = 24 * 1024 * 1024
        private const val MAX_MESSAGE_CHARS = 90_000
        private const val REQUEST_CHUNK_CHARS = 48 * 1024
        private const val ORIGIN = "https://appassets.androidplatform.net"
        private const val ASSET_ROOT = "/assets/renderers/"
        private const val RENDERER_PAGE = ORIGIN + ASSET_ROOT + "index.html"
        private const val BRIDGE = "FlairRenderer"

        private fun matchesOrigin(uri: Uri): Boolean =
            uri.scheme == "https" && uri.host == "appassets.androidplatform.net" && uri.port in listOf(-1, 443)

        private fun denied() = WebResourceResponse(
            "text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0))
        )
    }
}
