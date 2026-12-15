package com.flair.personal.documents

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class DocumentFormat(val extension: String, val mimeType: String, val mainEntry: String?) {
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "word/document.xml"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "ppt/presentation.xml"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xl/workbook.xml"),
    PDF("pdf", "application/pdf", null)
}

data class GeneratedArtifact(val id: String, val fileName: String, val mimeType: String, val bytes: Long)
data class SelectedImage(val id: String, val displayName: String)
internal data class RendererImage(val data: String, val width: Int, val height: Int)

class ArtifactFiles(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val artifacts = File(app.filesDir, "artifacts")
    private val images = File(app.filesDir, "selected-images")

    fun artifactUri(artifact: GeneratedArtifact): Uri =
        FileProvider.getUriForFile(app, "${app.packageName}.files", fileFor(artifact))

    fun openIntent(artifact: GeneratedArtifact): Intent {
        val uri = artifactUri(artifact)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, artifact.mimeType)
            clipData = ClipData.newRawUri(artifact.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun shareIntent(artifact: GeneratedArtifact): Intent {
        val uri = artifactUri(artifact)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = artifact.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(artifact.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "分享文件")
    }

    fun createDocumentIntent(artifact: GeneratedArtifact): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = artifact.mimeType
            putExtra(Intent.EXTRA_TITLE, artifact.fileName)
        }

    suspend fun createSource(operationId: String, fileName: String, text: String): GeneratedArtifact {
        SourceFiles.validatePath(fileName, nested = false)
        val mime = checkNotNull(SourceFiles.mimeType(fileName))
        return artifactWrites.withLock {
            withContext(Dispatchers.IO) {
                val id = idFor(operationId, "source")
                val bytes = SourceFiles.encode(text)
                val prior = existing(id, fileName, mime)
                if (prior == null) commitFile(id, fileName, mime, bytes) else {
                    check(fileFor(prior).readBytes().contentEquals(bytes)) { "此操作的源文件内容已变化，请重新生成" }
                    prior
                }
            }
        }
    }

    suspend fun createProject(operationId: String, projectName: String, sources: List<ProjectSource>): GeneratedArtifact {
        require(projectName.isNotBlank() && projectName.length <= 120) { "项目名称无效" }
        require(sources.size in 1..SourceFiles.MAX_PROJECT_FILES) { "项目最多包含 32 个文件" }
        val projectBase = if (projectName.endsWith(".zip", ignoreCase = true)) projectName.dropLast(4) else projectName
        val fileName = safeName(projectBase) + ".zip"
        SourceFiles.validatePath(fileName.removeSuffix(".zip") + ".txt", nested = false)
        return artifactWrites.withLock {
            withContext(Dispatchers.IO) {
                val id = idFor(operationId, "source-project")
                val names = linkedSetOf<String>()
                val entries = sources.map { source ->
                    ensureActive()
                    SourceFiles.validatePath(source.path, nested = true)
                    val normalized = source.path.lowercase(Locale.ROOT)
                    require(names.add(normalized)) { "项目内存在重复文件路径" }
                    source.path to SourceFiles.encode(source.text)
                }
                require(names.none { name ->
                    name.indices.any { index -> name[index] == '/' && name.substring(0, index) in names }
                }) { "项目内有目录和文件使用相同的路径" }
                require(entries.sumOf { it.second.size } <= SourceFiles.MAX_PROJECT_BYTES) { "项目文本总量超过 512 KB" }
                val prior = existing(id, fileName, ZIP_MIME)
                if (prior != null) {
                    val matches = ZipFile(fileFor(prior)).use { zip ->
                        zip.size() == entries.size && entries.all { (path, bytes) ->
                            val member = zip.getEntry(path)
                            member != null && member.size == bytes.size.toLong() &&
                                zip.getInputStream(member).use { it.readNBytesCompat(bytes.size + 1).contentEquals(bytes) }
                        }
                    }
                    check(matches) { "此操作的项目内容已变化，请重新生成" }
                    return@withContext prior
                }
                val output = ByteArrayOutputStream()
                ZipOutputStream(output).use { zip ->
                    entries.sortedBy { it.first }.forEach { (path, bytes) ->
                        ensureActive()
                        zip.putNextEntry(ZipEntry(path))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
                commitFile(id, fileName, ZIP_MIME, output.toByteArray())
            }
        }
    }

    suspend fun readSourcePreview(artifact: GeneratedArtifact): String? = withContext(Dispatchers.IO) {
        if (SourceFiles.mimeType(artifact.fileName) == null || SourceFiles.isSensitive(artifact.fileName)) return@withContext null
        val file = fileFor(artifact)
        if (file.length() > SourceFiles.MAX_FILE_BYTES + 3L) return@withContext null
        file.readText(Charsets.UTF_8).removePrefix("\uFEFF").let { text ->
            val preview = text.take(40_000).dropLastWhile(Char::isHighSurrogate)
            if (preview.length == text.length) preview else "$preview\n\n…（预览已截断）"
        }
    }

    suspend fun exportTo(artifact: GeneratedArtifact, destination: Uri): Long = withContext(Dispatchers.IO) {
        require(destination.scheme == "content") { "请选择系统提供的保存位置" }
        require(destination != artifactUri(artifact)) { "请选择不同的保存位置" }
        val source = fileFor(artifact)
        return@withContext copyTo(source, destination)
    }

    internal suspend fun contentMatches(artifact: GeneratedArtifact, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val source = fileFor(artifact)
        val output = resolver.openInputStream(uri) ?: return@withContext false
        output.buffered().use { actual ->
            source.inputStream().buffered().use { expected ->
                val expectedBuffer = ByteArray(32 * 1024)
                val actualBuffer = ByteArray(expectedBuffer.size)
                while (true) {
                    ensureActive()
                    val size = expected.read(expectedBuffer)
                    if (size == -1) return@withContext actual.read() == -1
                    var offset = 0
                    while (offset < size) {
                        val read = actual.read(actualBuffer, offset, size - offset)
                        if (read <= 0) return@withContext false
                        offset += read
                    }
                    if ((0 until size).any { expectedBuffer[it] != actualBuffer[it] }) return@withContext false
                }
            }
        }
        false
    }

    private suspend fun copyTo(source: File, destination: Uri): Long = withContext(Dispatchers.IO) {
        val output = resolver.openOutputStream(destination, "wt") ?: throw IOException("无法打开保存位置")
        output.use { target ->
            source.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    target.write(buffer, 0, count)
                    total += count
                }
                target.flush()
                total
            }
        }
    }

    suspend fun registerImage(uri: Uri): SelectedImage = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "请从系统选择一张图片" }
        val bytes = resolver.openInputStream(uri)?.use { it.readNBytesCompat(MAX_IMAGE_BYTES + 1) }
            ?: throw IOException("无法读取图片")
        require(bytes.size <= MAX_IMAGE_BYTES) { "请选择不超过 3 MB 的 JPG 或 PNG" }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val extension = when (options.outMimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            else -> throw IllegalArgumentException("请选择 JPG 或 PNG 图片")
        }
        require(options.outWidth in 1..4096 && options.outHeight in 1..4096) {
            "图片边长需在 4096 像素以内"
        }
        val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?.take(120) ?: "图片.$extension"
        val id = UUID.randomUUID().toString()
        ensureDirectory(images)
        val image = File(images, "$id.$extension")
        try {
            image.writeBytes(bytes)
        } catch (failure: IOException) {
            image.delete()
            throw failure
        }
        SelectedImage(id, displayName)
    }

    internal suspend fun registerSampleImage(resourceId: Int): SelectedImage = withContext(Dispatchers.IO) {
        val id = UUID.nameUUIDFromBytes("flair-ppt-device-check".toByteArray()).toString()
        ensureDirectory(images)
        val sample = File(images, "$id.png")
        val mark = checkNotNull(app.getDrawable(resourceId)) { "找不到检查图片。" }
        val bitmap = createBitmap(360, 240)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(20, 19, 34))
            mark.setBounds(72, 12, 288, 228)
            mark.draw(canvas)
            sample.outputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "无法保存检查图片。" }
            }
        } finally {
            bitmap.recycle()
        }
        SelectedImage(id, "Carb 测试图片.png")
    }

    internal fun importImage(bytes: ByteArray, name: String): SelectedImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..32_768 && bounds.outHeight in 1..32_768) { "无法识别分享的图片" }
        val rotation = if (bounds.outMimeType == "image/jpeg") jpegTransform(bytes) else null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        while (sample <= 32) {
            val bitmap = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: throw IllegalArgumentException("分享的图片无法解码")
            var normalized = bitmap
            try {
                if (rotation != null) normalized = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, rotation, true)
                val format = if (normalized.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val extension = if (format == Bitmap.CompressFormat.PNG) "png" else "jpg"
                val output = ByteArrayOutputStream()
                check(normalized.compress(format, 90, output)) { "无法转换分享的图片" }
                if (output.size() <= MAX_IMAGE_BYTES) {
                    val id = UUID.randomUUID().toString()
                    ensureDirectory(images)
                    val file = File(images, "$id.$extension")
                    try {
                        file.outputStream().use { output.writeTo(it) }
                    } catch (failure: IOException) {
                        file.delete()
                        throw failure
                    }
                    return SelectedImage(id, safeName(name.substringBeforeLast('.')) + ".$extension")
                }
            } finally {
                if (normalized !== bitmap) normalized.recycle()
                bitmap.recycle()
            }
            sample *= 2
        }
        throw IllegalArgumentException("分享的图片过大，无法导入")
    }

    private fun jpegTransform(bytes: ByteArray): Matrix? {
        val orientation = runCatching {
            ByteArrayInputStream(bytes).use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
                else -> return null
            }
        }
    }

    internal fun imageData(id: String): RendererImage {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) { "图片 ID 无效" }
        val png = File(images, "$id.png")
        val jpg = File(images, "$id.jpg")
        val image = listOf(png, jpg).firstOrNull { it.isFile }
            ?: throw IllegalArgumentException("图片不存在，请重新选择")
        check(image.length() in 1..MAX_IMAGE_BYTES.toLong()) { "图片文件大小无效" }
        val type = if (image.extension == "png") "png" else "jpeg"
        val bytes = image.readBytes()
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        check(options.outWidth in 1..4096 && options.outHeight in 1..4096) { "图片尺寸无效" }
        return RendererImage(
            "data:image/$type;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}",
            options.outWidth,
            options.outHeight
        )
    }

    internal fun existing(id: String, format: DocumentFormat): GeneratedArtifact? {
        val dir = artifactDirectory(id)
        val file = dir.listFiles()?.singleOrNull { it.isFile && it.extension == format.extension }
            ?: return null
        return GeneratedArtifact(id, file.name, format.mimeType, file.length())
    }

    internal fun commit(id: String, name: String, format: DocumentFormat, bytes: ByteArray): GeneratedArtifact {
        val fileName = safeName(name) + "." + format.extension
        return commitFile(id, fileName, format.mimeType, bytes)
    }

    internal fun backupSource(operationId: String, originalName: String, bytes: ByteArray): GeneratedArtifact {
        val descriptor = backupDescriptor(operationId, originalName)
        return existing(descriptor.id, descriptor.fileName, descriptor.mimeType)
            ?: commitFile(descriptor.id, descriptor.fileName, descriptor.mimeType, bytes)
    }

    internal fun lookupSourceBackup(operationId: String, originalName: String): GeneratedArtifact? {
        val descriptor = backupDescriptor(operationId, originalName)
        return existing(descriptor.id, descriptor.fileName, descriptor.mimeType)
    }

    private fun backupDescriptor(operationId: String, originalName: String): GeneratedArtifact {
        val extension = originalName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val suffix = if (extension.isNotBlank() && SourceFiles.mimeType("file.$extension") != null) extension else "txt"
        val base = safeName(originalName.substringBeforeLast('.'))
        val readable = if (SourceFiles.isSensitive("$base-修改前.$suffix")) "工作区原文" else base
        val name = "$readable-修改前.$suffix"
        val id = idFor(operationId, "source-backup")
        val mime = checkNotNull(SourceFiles.mimeType(name))
        return GeneratedArtifact(id, name, mime, 0)
    }

    internal fun sourceBackupBytes(artifact: GeneratedArtifact): ByteArray = fileFor(artifact).readBytes()

    private fun existing(id: String, fileName: String, mimeType: String): GeneratedArtifact? {
        val directory = artifactDirectory(id)
        val persisted = directory.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }.orEmpty()
        check(persisted.size <= 1) { "此操作的本地文件状态无效" }
        val artifact = persisted.singleOrNull() ?: return null
        require(artifact.name == fileName) { "此操作已创建同类文件，请使用新的操作重新生成" }
        return GeneratedArtifact(id, artifact.name, mimeType, artifact.length())
    }

    private fun commitFile(id: String, fileName: String, mimeType: String, bytes: ByteArray): GeneratedArtifact {
        val dir = artifactDirectory(id)
        ensureDirectory(dir)
        val destination = File(dir, fileName)
        val temporary = File.createTempFile("writing-", ".tmp", dir)
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            if (!temporary.renameTo(destination)) throw IOException("无法保存生成的文件")
        } finally {
            temporary.delete()
        }
        return GeneratedArtifact(id, fileName, mimeType, destination.length())
    }

    private fun fileFor(artifact: GeneratedArtifact): File {
        require(artifact.fileName.isNotBlank() && File(artifact.fileName).name == artifact.fileName &&
            '\\' !in artifact.fileName && artifact.fileName != "." && artifact.fileName != "..") {
            "文件名无效"
        }
        val file = File(artifactDirectory(artifact.id), artifact.fileName)
        check(file.isFile && file.length() == artifact.bytes) { "生成的文件不存在或已损坏" }
        return file
    }

    private fun artifactDirectory(id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}"))) { "文件 ID 无效" }
        return File(artifacts, id)
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建应用文件目录")
    }

    private fun safeName(name: String): String = name.trim()
        .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-")
        .trim(' ', '.')
        .codePoints().limit(40).toArray()
        .let { String(it, 0, it.size) }
        .ifBlank { "Carb 文档" }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (output.size() < limit) {
            val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count == -1) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    companion object {
        private const val MAX_IMAGE_BYTES = 3 * 1024 * 1024
        private const val ZIP_MIME = "application/zip"
        private val artifactWrites = Mutex()

        internal fun idFor(operationId: String, format: DocumentFormat): String = idFor(operationId, format.extension)

        internal fun idFor(operationId: String, scope: String): String {
            require(operationId.isNotBlank() && operationId.length <= 256) { "操作 ID 无效" }
            return sha256("$scope:$operationId".toByteArray(Charsets.UTF_8))
        }

        internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
