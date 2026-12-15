package com.flair.personal.documents

import android.content.Context
import android.graphics.BitmapFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class DocumentService(context: Context) {
    private val files = ArtifactFiles(context)
    private val office = OfficeRenderer(context)
    private val cacheDir = context.applicationContext.cacheDir
    private val mutex = Mutex()
    @Volatile private var closed = false

    suspend fun generate(operationId: String, format: DocumentFormat, spec: JsonObject): GeneratedArtifact =
        mutex.withLock {
            check(!closed) { "文件生成器已关闭" }
            val id = ArtifactFiles.idFor(operationId, format)
            val previous = withContext(Dispatchers.IO) { files.existing(id, format) }
            if (previous != null) return@withLock previous
            val request = DocumentSpec.parse(format, spec)
            val bytes = render(format, request, files::imageData)
            withContext(Dispatchers.IO) {
                ensureActive()
                verify(format, bytes)
                ensureActive()
                files.commit(id, request.title, format, bytes)
            }
        }

    suspend fun checkOffice(format: DocumentFormat): Unit = mutex.withLock {
        check(!closed) { "文件生成器已关闭" }
        val fixture = OfficeCheck.fixture(format)
        val request = DocumentSpec.parse(format, Json.parseToJsonElement(fixture).jsonObject)
        val bytes = render(format, request) { OfficeCheck.image() }
        withContext(Dispatchers.IO) {
            ensureActive()
            verify(format, bytes)
            val file = File.createTempFile("office-check-", ".${format.extension}", cacheDir)
            try {
                FileOutputStream(file).use { output -> output.write(bytes) }
                OfficeCheck.verify(format, file)
            } finally {
                file.delete()
            }
        }
    }

    fun close() {
        closed = true
    }

    private suspend fun render(
        format: DocumentFormat, request: DocumentSpec, image: (String) -> RendererImage
    ): ByteArray = when (format) {
        DocumentFormat.PDF -> withContext(Dispatchers.Default) {
            PdfRenderer.render(request) { ensureActive() }
        }
        DocumentFormat.DOCX, DocumentFormat.PPTX, DocumentFormat.XLSX -> {
            val payload = withContext(Dispatchers.IO) { request.payload(image) }
            office.render(format, payload)
        }
    }

    private fun verify(format: DocumentFormat, bytes: ByteArray) {
        check(bytes.size in 1..OfficeRenderer.MAX_DOCUMENT_BYTES) { "文件生成失败或超出大小上限" }
        val mainEntry = format.mainEntry
        if (mainEntry == null) {
            val header = String(bytes, 0, minOf(8, bytes.size), Charsets.US_ASCII)
            val tailSize = minOf(32, bytes.size)
            val tail = String(bytes, bytes.size - tailSize, tailSize, Charsets.US_ASCII)
            check(header.startsWith("%PDF-") && tail.trimEnd().endsWith("%%EOF")) { "PDF 结构校验失败" }
            return
        }
        val missing = mutableSetOf("[Content_Types].xml", "_rels/.rels", mainEntry)
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            val buffer = ByteArray(32 * 1024)
            var bytesRead = 0L
            while (true) {
                val entry = zip.nextEntry ?: break
                val needed = entry.name in missing
                var entryBytes = 0
                while (true) {
                    val count = zip.read(buffer)
                    if (count == -1) break
                    entryBytes += count
                    bytesRead += count
                    if (bytesRead > MAX_UNCOMPRESSED_BYTES) throw IOException("Office 文件解压后过大")
                }
                if (needed && !entry.isDirectory && entryBytes > 0) missing.remove(entry.name)
                zip.closeEntry()
            }
        }
        check(missing.isEmpty()) { "Office 文件缺少核心内容" }
    }

    private companion object {
        const val MAX_UNCOMPRESSED_BYTES = 80L * 1024 * 1024
    }
}

private object OfficeCheck {
    fun fixture(format: DocumentFormat): String = when (format) {
        DocumentFormat.DOCX -> """
            {"title":"中文排版检查","template":"report","sections":[{"heading":"阅读进度",
             "paragraphs":["验证中文段落和表格。"],"table":{"headers":["项目","进度"],"rows":[["阅读","完成"]]}}]}
        """.trimIndent()
        DocumentFormat.XLSX -> """
            {"title":"中文工作簿检查","template":"report","sheets":[{"name":"进度","headers":["项目","得分","已完成"],
             "rows":[["阅读",92,true],["复习",84,false]]},{"name":"记录","rows":[["补充说明"]]}]}
        """.trimIndent()
        DocumentFormat.PPTX -> """
            {"title":"中文幻灯片检查","slides":[{"layout":"cover","title":"中文幻灯片检查"},
             {"layout":"image","title":"图片和文字","bullets":["阅读进度"],"imageId":"diagnostic-image"},
             {"layout":"summary","title":"总结","bullets":["检查完成"]}]}
        """.trimIndent()
        DocumentFormat.PDF -> throw IllegalArgumentException("请选择要检查的 Office 格式")
    }

    fun image() = RendererImage(
        "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAwAAAAICAIAAABChommAAAAIUlEQVR42mPwzjwLR1qzpsDRyvzbcMRAZ0W4JJA101kRACxQmYGttnHzAAAAAElFTkSuQmCC",
        12, 8
    )

    fun verify(format: DocumentFormat, file: File) = ZipFile(file).use { zip ->
        fun xml(path: String): String {
            val entry = zip.getEntry(path) ?: throw IOException("Office 检查缺少文件 $path")
            check(entry.size in 1..500_000L) { "Office 检查数据大小无效" }
            return zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        when (format) {
            DocumentFormat.DOCX -> {
                val content = xml("word/document.xml")
                check("验证中文段落和表格。" in content && "<w:tbl>" in content && "完成" in content) {
                    "Word 检查未找到预期的中文与表格"
                }
            }
            DocumentFormat.XLSX -> {
                val workbook = xml("xl/workbook.xml")
                val content = xml("xl/worksheets/sheet1.xml")
                val strings = xml("xl/sharedStrings.xml")
                check("进度" in workbook && "记录" in workbook &&
                    "已完成" in strings && "<v>92</v>" in content && "t=\"b\"" in content) {
                    "Excel 检查未找到预期的工作表、数字或布尔值"
                }
            }
            DocumentFormat.PPTX -> {
                val content = xml("ppt/slides/slide2.xml")
                val image = zip.entries().asSequence().firstOrNull { it.name.startsWith("ppt/media/") && !it.isDirectory }
                    ?: throw IOException("PowerPoint 检查未找到图片")
                val bitmap = zip.getInputStream(image).use { BitmapFactory.decodeStream(it) }
                    ?: throw IOException("PowerPoint 检查的内嵌图片无法解码")
                val imageMatches = bitmap.width == 12 && bitmap.height == 8
                bitmap.recycle()
                check("图片和文字" in content && "<p:pic>" in content && imageMatches &&
                    "检查完成" in xml("ppt/slides/slide3.xml")) {
                    "PowerPoint 检查未找到预期的文字、图片或总结页"
                }
            }
            DocumentFormat.PDF -> error("请选择要检查的 Office 格式")
        }
    }
}
