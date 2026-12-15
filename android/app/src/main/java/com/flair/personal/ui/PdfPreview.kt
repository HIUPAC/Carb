package com.flair.personal.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.flair.personal.pdfPreviewSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class RenderedPage(val image: Bitmap, val count: Int)

private fun renderPage(resolver: ContentResolver, uri: Uri, index: Int): RenderedPage {
    val descriptor = checkNotNull(resolver.openFileDescriptor(uri, "r"))
    descriptor.use {
        PdfRenderer(it).use { document ->
            require(index in 0 until document.pageCount)
            document.openPage(index).use { page ->
                val (width, height) = pdfPreviewSize(page.width, page.height)
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                image.eraseColor(Color.WHITE)
                page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return RenderedPage(image, document.pageCount)
            }
        }
    }
}

@Composable
internal fun PdfPreview(uri: Uri, modifier: Modifier) {
    val resolver = LocalContext.current.contentResolver
    var pageIndex by rememberSaveable(uri) { mutableIntStateOf(0) }
    var zoomed by rememberSaveable(uri) { mutableStateOf(false) }
    key(uri, pageIndex) {
        val index = pageIndex
        val result by produceState<Result<RenderedPage>?>(null, uri, index) {
            value = try {
                Result.success(withContext(Dispatchers.IO) { renderPage(resolver, uri, index) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result.failure(IllegalStateException("PDF 预览不可用"))
            }
        }
        val page = result?.getOrNull()
        if (page == null) {
            Box(modifier, contentAlignment = Alignment.Center) {
                if (result == null) CircularProgressIndicator()
                else Text("无法预览此页，请另存为后使用 PDF 阅读器打开。", color = Pearl)
            }
        } else {
            Column(modifier) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val displayWidth = if (zoomed) maxWidth * 2 else maxWidth
                    val aspect = page.image.width.toFloat() / page.image.height
                    key(zoomed) {
                        Box(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                        ) {
                            Image(
                                bitmap = page.image.asImageBitmap(),
                                contentDescription = "PDF 第 " + (index + 1) + " 页",
                                modifier = Modifier.width(displayWidth).aspectRatio(aspect)
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { pageIndex = index - 1 }, enabled = index > 0) { Text("上一页") }
                    Text((index + 1).toString() + " / " + page.count, color = Pearl)
                    TextButton(onClick = { pageIndex = index + 1 }, enabled = index + 1 < page.count) { Text("下一页") }
                    TextButton(onClick = { zoomed = !zoomed }) { Text(if (zoomed) "还原" else "放大") }
                }
            }
        }
    }
}
