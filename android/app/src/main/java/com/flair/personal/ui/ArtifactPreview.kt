package com.flair.personal.ui

import android.graphics.Color
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flair.personal.FlairArtifactPreview
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

@Composable
internal fun ArtifactPreviewDialog(preview: FlairArtifactPreview, onClose: () -> Unit) {
    var showHtml by rememberSaveable(preview.title) { mutableStateOf(preview.html) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxSize(0.96f),
            shape = MaterialTheme.shapes.large,
            color = LocalFlairPalette.current.surface
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        preview.title, Modifier.weight(1f),
                        color = Pearl, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onClick = onClose) { Text("关闭") }
                }
                if (preview.html) {
                    Row {
                        TextButton(onClick = { showHtml = true }, enabled = !showHtml) { Text("静态网页预览") }
                        TextButton(onClick = { showHtml = false }, enabled = showHtml) { Text("源代码") }
                    }
                }
                if (preview.pdfUri != null) {
                    PdfPreview(preview.pdfUri, Modifier.fillMaxWidth().weight(1f))
                } else if (preview.html && showHtml) {
                    SandboxedHtmlPreview(preview.text, Modifier.fillMaxWidth().weight(1f))
                } else {
                    SelectionContainer(
                        modifier = Modifier.fillMaxWidth().weight(1f)
                            .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
                    ) {
                        Text(
                            preview.text, modifier = Modifier.padding(8.dp),
                            color = Pearl, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SandboxedHtmlPreview(html: String, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.WHITE)
                settings.apply {
                    javaScriptEnabled = false
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    blockNetworkImage = true
                    setSupportMultipleWindows(false)
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        if (request.url.scheme == "data") null
                        else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
            }
        },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                val policy = """<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; object-src 'none'; form-action 'none'; base-uri 'none'">"""
                val data = Base64.encodeToString((policy + html).toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                view.loadData(data, "text/html; charset=utf-8", "base64")
            }
        },
        onRelease = { view ->
            view.stopLoading()
            view.destroy()
        }
    )
}
