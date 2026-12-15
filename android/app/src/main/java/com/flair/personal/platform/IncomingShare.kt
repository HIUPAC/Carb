package com.flair.personal.platform

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import com.flair.personal.documents.ArtifactFiles
import com.flair.personal.documents.DocumentFormat
import com.flair.personal.documents.GeneratedArtifact
import com.flair.personal.documents.SelectedImage
import com.flair.personal.documents.SourceFiles
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class IncomingShareRequest(
    val text: String?,
    val uris: List<Uri>,
    val mimeType: String?,
    val rejectedCount: Int,
    val textTruncated: Boolean = false
)

sealed interface IncomingFile {
    data class Artifact(val file: GeneratedArtifact) : IncomingFile
    data class Image(val file: SelectedImage) : IncomingFile
    data class Text(val id: String, val name: String) : IncomingFile
    data class Skill(val bytes: ByteArray) : IncomingFile
}

class IncomingShare(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val files = ArtifactFiles(app)

    fun parse(intent: Intent): IncomingShareRequest? {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
        val candidates = linkedSetOf<Uri>()
        val seen = hashSetOf<Uri>()
        var badData = 0
        var ignoredFiles = 0
        fun accept(uri: Uri) {
            if (!seen.add(uri)) return
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
                badData++
            } else if (candidates.size < MAX_FILES) candidates.add(uri) else ignoredFiles++
        }
        val explicitUris = runCatching { intent.shareStreams() }.getOrElse {
            badData++
            emptyList()
        }
        explicitUris.take(MAX_INSPECTED_URIS).forEach(::accept)
        ignoredFiles += (explicitUris.size - MAX_INSPECTED_URIS).coerceAtLeast(0)
        val extra = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
        val extraText = extra?.sanitizeSharedText()
        var clipText: CharSequence? = null
        val clip = intent.clipData
        if (clip != null) {
            for (index in 0 until minOf(clip.itemCount, MAX_INSPECTED_URIS)) {
                val item = clip.getItemAt(index)
                item.uri?.let(::accept)
                if (clipText == null && item.text?.isNotBlank() == true) clipText = item.text
            }
            ignoredFiles += (clip.itemCount - MAX_INSPECTED_URIS).coerceAtLeast(0)
        }
        val originalText = if (extraText != null) extra else clipText
        return IncomingShareRequest(
            text = extraText ?: clipText?.sanitizeSharedText(),
            uris = candidates.toList(),
            mimeType = intent.type.normalizedMime(),
            rejectedCount = badData + ignoredFiles,
            textTruncated = (originalText?.length ?: 0) > MAX_SHARED_TEXT
        )
    }

    suspend fun importFile(uri: Uri, mimeHint: String?): IncomingFile = withContext(Dispatchers.IO) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank() &&
            uri.authority != "${app.packageName}.files") { "仅接收由其他 Android 应用提供的文件" }
        require(app.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            == PackageManager.PERMISSION_GRANTED) { "分享方未授予 Carb 文件读取权限，请重新分享" }
        val (displayName, declaredBytes) = providerMetadata {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIndex < 0) null else cursor.getString(nameIndex)
                    val size = if (sizeIndex < 0 || cursor.isNull(sizeIndex)) null else cursor.getLong(sizeIndex)
                    name to size
                }
        } ?: (null to null)
        val name = displayName?.filterNot(Char::isISOControl)?.take(120)?.ifBlank { null } ?: "分享文件"
        require(!SourceFiles.isSensitive(name)) { "分享文件包含受保护的配置或凭据" }
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val providerMime = providerMetadata { resolver.getType(uri).normalizedMime() }
        val actualMime = providerMime.takeUnless { it in GENERIC_MIMES } ?: mimeHint.normalizedMime()
        val exactFormat = DocumentFormat.entries.firstOrNull { providerMime == it.mimeType }
        val namedFormat = DocumentFormat.entries.firstOrNull { extension == it.extension }
        val hintedFormat = DocumentFormat.entries.firstOrNull { actualMime == it.mimeType }
        val format = exactFormat ?: namedFormat?.takeIf { providerMime in GENERIC_MIMES || providerMime in LEGACY_OFFICE_MIMES }
            ?: hintedFormat
        when {
            format != null -> {
                val bytes = readBytes(uri, declaredBytes, MAX_DOCUMENT_BYTES)
                validateDocument(format, bytes)
                val id = ArtifactFiles.idFor(UUID.randomUUID().toString(), format)
                val title = if (extension == format.extension) name.substringBeforeLast('.') else name
                IncomingFile.Artifact(files.commit(id, title, format, bytes))
            }
            name.equals("SKILL.md", ignoreCase = true) || extension == "skill" || extension == "zip" ||
                actualMime in SKILL_MIMES -> {
                val bytes = readBytes(uri, declaredBytes, MAX_SKILL_BYTES)
                if (bytes.size >= 4 && bytes[0] == 80.toByte() && bytes[1] == 75.toByte()) {
                    verifySkillArchive(bytes)
                } else {
                    require(extension != "zip" && actualMime != "application/zip") { "文件不是有效的 Skill 压缩包" }
                    checkSkillHeader(bytes)
                }
                IncomingFile.Skill(bytes)
            }
            (actualMime?.startsWith("image/") == true && actualMime != "image/svg+xml") ||
                (actualMime in GENERIC_MIMES && extension in IMAGE_EXTENSIONS) -> {
                val bytes = readBytes(uri, declaredBytes, MAX_IMAGE_BYTES)
                IncomingFile.Image(files.importImage(bytes, name))
            }
            actualMime in TEXT_MIMES || (actualMime in GENERIC_MIMES && extension in TEXT_EXTENSIONS) ||
                (SourceFiles.mimeType(name) != null && (actualMime in GENERIC_MIMES || actualMime?.startsWith("text/") == true ||
                    actualMime in SOURCE_MIMES)) -> {
                val bytes = readBytes(uri, declaredBytes, MAX_TEXT_BYTES)
                val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
                    .toString().removePrefix("\uFEFF")
                require(text.isNotBlank() && '\u0000' !in text) { "分享内容不是有效的 UTF-8 文本" }
                val directory = File(app.filesDir, "selected-text")
                check(directory.isDirectory || directory.mkdirs()) { "无法保存分享的文本" }
                val id = UUID.randomUUID().toString()
                val file = File(directory, id)
                try {
                    file.writeText(text)
                } catch (failure: IOException) {
                    file.delete()
                    throw failure
                }
                IncomingFile.Text(id, name)
            }
            else -> throw IllegalArgumentException("不支持此分享文件的格式：$name")
        }
    }

    private suspend fun readBytes(uri: Uri, declaredBytes: Long?, limit: Int): ByteArray {
        require(declaredBytes == null || declaredBytes <= limit) { "分享的文件超过大小限制" }
        return resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (output.size() <= limit) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                if (count < 0) break
                check(count > 0) { "无法读取分享的文件" }
                output.write(buffer, 0, count)
            }
            require(output.size() in 1..limit) { "分享的文件为空或超过大小限制" }
            output.toByteArray()
        } ?: throw IOException("无法打开分享的文件")
    }

    private suspend fun validateDocument(format: DocumentFormat, bytes: ByteArray) {
        val main = format.mainEntry
        if (main == null) {
            val start = String(bytes, 0, minOf(8, bytes.size), Charsets.US_ASCII)
            val tail = minOf(4096, bytes.size)
            val end = String(bytes, bytes.size - tail, tail, Charsets.US_ASCII)
            require(start.startsWith("%PDF-") && "%%EOF" in end) { "分享的文件不是有效的 PDF" }
            return
        }
        val expected = setOf(main, "[Content_Types].xml", "_rels/.rels")
        val matched = mutableSetOf<String>()
        var extracted = 0L
        var count = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                count++
                require(count <= MAX_ARCHIVE_ENTRIES) { "分享的 Office 文件内容过多" }
                var size = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val length = zip.read(buffer)
                    if (length < 0) break
                    size += length
                    extracted += length
                    require(extracted <= MAX_EXTRACTED_BYTES) { "分享的 Office 文件解压后过大" }
                }
                if (!entry.isDirectory && size > 0 && entry.name in expected) {
                    require(matched.add(entry.name)) { "分享的 Office 文件有重复结构" }
                }
                zip.closeEntry()
            }
        }
        require(matched == expected) { "分享的文件与 ${format.extension.uppercase(Locale.ROOT)} 格式不符" }
    }

    private suspend fun verifySkillArchive(bytes: ByteArray) {
        val seen = mutableSetOf<String>()
        val files = mutableListOf<String>()
        var main: String? = null
        var expanded = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val name = entry.name.removeSuffix("/")
                val parts = name.split('/')
                require(name.length <= 240 && parts.size <= 8 &&
                    parts.all { it.isNotBlank() && it !in setOf(".", "..") && it.none { ch -> ch == '\\' || ch == ':' || ch.isISOControl() } } &&
                    seen.size < MAX_SKILL_ENTRIES && seen.add(name.lowercase(Locale.ROOT))) {
                    "Skill 压缩包包含非法或重复路径"
                }
                val isMain = !entry.isDirectory && parts.last() == "SKILL.md"
                val metadata = if (isMain) ByteArrayOutputStream() else null
                if (!entry.isDirectory) files.add(name)
                var size = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val length = zip.read(buffer)
                    if (length < 0) break
                    size += length
                    expanded += length
                    require(!entry.isDirectory && size <= MAX_SKILL_ENTRY_BYTES && expanded <= MAX_SKILL_BYTES) {
                        "Skill 压缩包解压内容过大"
                    }
                    metadata?.write(buffer, 0, length)
                }
                if (metadata != null) {
                    require(main == null && parts.size <= 2) { "Skill 压缩包需要一个顶层 SKILL.md" }
                    checkSkillHeader(metadata.toByteArray())
                    main = name
                }
                zip.closeEntry()
            }
        }
        val prefix = main?.removeSuffix("SKILL.md") ?: throw IllegalArgumentException("压缩包未包含可导入的 SKILL.md")
        require(files.all { it.startsWith(prefix) }) { "压缩包包含技能目录以外的文件" }
    }

    private fun checkSkillHeader(bytes: ByteArray) {
        require(bytes.size in 1..MAX_SKILL_ENTRY_BYTES) { "SKILL.md 内容为空或过大" }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
            .toString().removePrefix("\uFEFF")
        val lines = text.lineSequence().take(130).toList()
        val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" }
        val header = if (end < 0) emptyList() else lines.drop(1).take(end)
        require(lines.firstOrNull()?.trimEnd() == "---" &&
            header.any { it.startsWith("name:") } && header.any { it.startsWith("description:") }) {
            "分享的文件缺少 Skill 名称或描述"
        }
    }

    private fun Intent.shareStreams(): List<Uri> = if (action == Intent.ACTION_SEND_MULTIPLE) {
        val values: List<*> = IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        values.filterIsInstance<Uri>()
    } else {
        listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
    }

    private fun String?.normalizedMime(): String? = this?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        ?.takeIf(String::isNotBlank)

    private fun CharSequence.sanitizeSharedText(): String? =
        take(MAX_SHARED_TEXT).toString().dropLastWhile(Char::isHighSurrogate)
            .filterNot { it.isISOControl() && it !in "\n\r\t" }.trim().takeIf(String::isNotBlank)

    private inline fun <T> providerMetadata(read: () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        const val MAX_FILES = 8
        const val MAX_INSPECTED_URIS = 64
        const val MAX_SHARED_TEXT = 22_000
        const val MAX_TEXT_BYTES = 64_000
        const val MAX_IMAGE_BYTES = 18 * 1024 * 1024
        const val MAX_DOCUMENT_BYTES = 24 * 1024 * 1024
        const val MAX_SKILL_BYTES = 2_000_000
        const val MAX_SKILL_ENTRY_BYTES = 256_000
        const val MAX_SKILL_ENTRIES = 64
        const val MAX_EXTRACTED_BYTES = 100L * 1024 * 1024
        const val MAX_ARCHIVE_ENTRIES = 5_000
        val GENERIC_MIMES = setOf(null, "*/*", "application/*", "application/octet-stream", "application/zip")
        val LEGACY_OFFICE_MIMES = setOf("application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint")
        val SKILL_MIMES = setOf("application/zip", "application/x-skill")
        val SOURCE_MIMES = setOf(
            "application/json", "application/xml", "application/yaml", "application/toml", "application/sql",
            "application/x-ipynb+json", "image/svg+xml"
        )
        val TEXT_MIMES = setOf(
            "text/plain", "text/markdown", "text/csv", "text/tab-separated-values", "text/uri-list", "application/json"
        )
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
        val TEXT_EXTENSIONS = setOf("txt", "md", "markdown", "csv", "tsv", "json", "log", "uri", "uris", "url")
    }
}
