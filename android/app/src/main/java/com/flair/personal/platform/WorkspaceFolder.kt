package com.flair.personal.platform

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.flair.personal.documents.ArtifactFiles
import com.flair.personal.documents.GeneratedArtifact
import com.flair.personal.documents.SourceFiles
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class WorkspaceInfo(val name: String, val uri: Uri, val writable: Boolean)
data class WorkspaceItem(
    val documentId: String, val name: String, val mimeType: String, val bytes: Long?, val directory: Boolean,
    val relativePath: String = name
)
data class WorkspaceText(
    val name: String, val text: String, val truncated: Boolean, val sha256: String? = null,
    val relativePath: String = name
)
data class WorkspaceExport(val uri: Uri, val name: String, val bytes: Long)
data class WorkspaceMatch(
    val documentId: String, val name: String, val line: Int, val excerpt: String, val relativePath: String = name
)
data class WorkspaceEdit(
    val name: String,
    val sha256: String,
    val bytes: Long,
    val changed: Boolean,
    val backup: GeneratedArtifact? = null,
    val alreadyApplied: Boolean = false,
    val relativePath: String = name
)

class WorkspaceEditFailure(
    message: String, val backup: GeneratedArtifact, cause: Throwable
) : IOException(message, cause)

class WorkspaceFolder(context: Context) {
    private val app = context.applicationContext
    private val resolver: ContentResolver = app.contentResolver
    private val files = ArtifactFiles(app)
    private val writes = Mutex()

    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    )

    suspend fun persist(uri: Uri): WorkspaceInfo = withContext(Dispatchers.IO) {
        requireTree(uri)
        val alreadyHeld = grant(uri)?.isReadPermission == true
        try {
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: SecurityException) {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            inspectTree(uri)
        } catch (failure: Exception) {
            if (!alreadyHeld) releaseGrant(uri)
            throw failure
        }
    }

    suspend fun inspect(uri: Uri): WorkspaceInfo = withContext(Dispatchers.IO) { inspectTree(uri) }

    suspend fun release(uri: Uri) = withContext(Dispatchers.IO) { releaseGrant(uri) }

    suspend fun list(uri: Uri, parentDocumentId: String? = null): List<WorkspaceItem> = withContext(Dispatchers.IO) {
        inspectTree(uri)
        val rootId = DocumentsContract.getTreeDocumentId(uri)
        val parent = parentDocumentId?.takeUnless { it == rootId }?.let {
            val folder = findEntry(uri, it, directory = true) ?: error("所选工作区内找不到该目录")
            require(folder.depth < MAX_TREE_DEPTH) { "该目录超过可浏览层级" }
            folder
        }
        val parentId = parent?.item?.documentId ?: rootId
        children(uri, MAX_ITEMS, hideSensitive = true, parentId = parentId,
            parentPath = parent?.item?.relativePath.orEmpty())
            .filter { it.documentId != rootId && it.documentId != parentId }
            .distinctBy(WorkspaceItem::documentId)
            .filter { providerPathMatches(uri, it, (parent?.depth ?: 0) + 1) }
            .sortedWith(compareByDescending<WorkspaceItem> { it.directory }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    private suspend fun children(
        uri: Uri,
        limit: Int = Int.MAX_VALUE,
        hideSensitive: Boolean = false,
        parentId: String = DocumentsContract.getTreeDocumentId(uri),
        parentPath: String = ""
    ): List<WorkspaceItem> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parentId)
        return resolver.query(children, ITEM_COLUMNS, null, null, null)?.use { cursor ->
            val flagIndex = cursor.getColumnIndex(Document.COLUMN_FLAGS)
            buildList {
                var rows = 0
                val rowLimit = if (hideSensitive) MAX_DIRECTORY_ROWS else Int.MAX_VALUE
                while (size < limit && rows < rowLimit && cursor.moveToNext()) {
                    rows++
                    currentCoroutineContext().ensureActive()
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty().ifBlank { "application/octet-stream" }
                    val directory = mime == Document.MIME_TYPE_DIR
                    val flags = if (flagIndex < 0) 0 else cursor.getInt(flagIndex)
                    if (hideSensitive && !isVisibleEntry(id, name, mime, directory, flags)) continue
                    val sizeBytes = if (cursor.isNull(3)) null else cursor.getLong(3).takeIf { it >= 0 }
                    val relativePath = if (parentPath.isEmpty()) name else "$parentPath/$name"
                    add(WorkspaceItem(id, name, mime, sizeBytes, directory, relativePath))
                }
            }
        } ?: throw IOException("无法读取工作区目录")
    }

    private fun isVisibleEntry(id: String, name: String, mime: String, directory: Boolean, flags: Int): Boolean {
        var blocked = Document.FLAG_VIRTUAL_DOCUMENT
        if (Build.VERSION.SDK_INT >= 29) blocked = blocked or Document.FLAG_PARTIAL
        if (directory && Build.VERSION.SDK_INT >= 30) blocked = blocked or Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE
        return id.isNotBlank() && id.length <= 2048 && name.isNotBlank() && name.length <= 255 && name !in setOf(".", "..") &&
            name.none { it == '/' || it == '\\' || it.isISOControl() } && !SourceFiles.isSensitive(name) &&
            mime.lowercase(Locale.ROOT) !in LINK_MIMES && flags and blocked == 0
    }

    private data class Entry(val item: WorkspaceItem, val depth: Int)
    private data class Directory(val id: String, val relativePath: String, val depth: Int)

    private suspend fun findEntry(uri: Uri, documentId: String, directory: Boolean): Entry? {
        require(documentId.isNotBlank() && documentId.length <= 2048) { "工作区文件 ID 无效" }
        var entry: Entry? = null
        walk(uri, { it.documentId == documentId && it.directory == directory }) { child, depth ->
            if (child.documentId == documentId) entry = Entry(child, depth)
            entry != null
        }
        return entry
    }

    // Follow only provider-listed children, with a fresh traversal for every
    // read/edit so stale IDs cannot reopen a moved or hidden document.
    private suspend fun walk(
        uri: Uri, include: (WorkspaceItem) -> Boolean, visit: suspend (WorkspaceItem, Int) -> Boolean
    ) {
        val rootId = DocumentsContract.getTreeDocumentId(uri)
        val pending = ArrayDeque<Directory>().apply { add(Directory(rootId, "", 0)) }
        val seen = hashSetOf(rootId)
        var directories = 0
        var entries = 0
        while (pending.isNotEmpty() && directories < MAX_TREE_DIRECTORIES && entries < MAX_TREE_ENTRIES) {
            currentCoroutineContext().ensureActive()
            val parent = pending.removeFirst()
            directories++
            val limit = minOf(MAX_ITEMS, MAX_TREE_ENTRIES - entries)
            val children = try {
                children(uri, limit, hideSensitive = true, parentId = parent.id, parentPath = parent.relativePath)
            } catch (failure: Exception) {
                if (failure is CancellationException || parent.depth == 0) throw failure
                continue
            }
            entries += children.size
            for (child in children) {
                val depth = parent.depth + 1
                val visitChild = include(child)
                val descend = child.directory && depth < MAX_TREE_DEPTH
                if (!visitChild && !descend) continue
                if (child.documentId in seen || !providerPathMatches(uri, child, depth)) continue
                seen.add(child.documentId)
                if (visitChild && visit(child, depth)) return
                if (descend) {
                    pending.add(Directory(child.documentId, child.relativePath, depth))
                }
            }
        }
    }

    private fun providerPathMatches(uri: Uri, item: WorkspaceItem, depth: Int): Boolean {
        // The system filesystem provider resolves canonical paths. Comparing its
        // path with the listed IDs also excludes in-tree symlink aliases.
        if (uri.authority != EXTERNAL_STORAGE_AUTHORITY) return true
        val target = DocumentsContract.buildDocumentUriUsingTree(uri, item.documentId)
        return try {
            val path = DocumentsContract.findDocumentPath(resolver, target)?.path ?: return false
            path.size == depth + 1 && path.firstOrNull() == DocumentsContract.getTreeDocumentId(uri) &&
                path.lastOrNull() == item.documentId &&
                path.drop(1).map { it.substringAfter(':').substringAfterLast('/') } == item.relativePath.split('/')
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun readText(uri: Uri, documentId: String): WorkspaceText = withContext(Dispatchers.IO) {
        val item = listedFile(uri, documentId)
        val data = readBytes(DocumentsContract.buildDocumentUriUsingTree(uri, item.documentId))
        asWorkspaceText(item.name, data).copy(relativePath = item.relativePath)
    }

    suspend fun searchText(uri: Uri, query: String): List<WorkspaceMatch> = withContext(Dispatchers.IO) {
        require(query.isNotBlank() && query.length <= 200 && '\n' !in query && '\r' !in query) { "请输入 1 至 200 个字符的搜索词" }
        inspectTree(uri)
        val matches = mutableListOf<WorkspaceMatch>()
        var scanned = 0
        walk(uri, ::isPlainText) { item, _ ->
            scanned++
            val text = try {
                val target = DocumentsContract.buildDocumentUriUsingTree(uri, item.documentId)
                asWorkspaceText(item.name, readBytes(target)).text
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@walk scanned >= MAX_SEARCH_FILES
            }
            for ((index, line) in text.lineSequence().withIndex()) {
                val hit = line.indexOf(query, ignoreCase = true)
                if (hit < 0) continue
                val start = maxOf(0, hit - 80)
                val end = minOf(line.length, hit + query.length + 80)
                val excerpt = (if (start > 0) "…" else "") + line.substring(start, end) + (if (end < line.length) "…" else "")
                matches.add(WorkspaceMatch(item.documentId, item.name, index + 1, excerpt, item.relativePath))
                if (matches.size == MAX_SEARCH_RESULTS) return@walk true
            }
            scanned >= MAX_SEARCH_FILES
        }
        matches
    }

    suspend fun editText(
        uri: Uri,
        documentId: String,
        expectedSha256: String,
        oldText: String,
        newText: String,
        operationId: String? = null,
        expectedRelativePath: String? = null
    ): WorkspaceEdit = writes.withLock {
        withContext(Dispatchers.IO) {
            val edit = prepareEdit(uri, documentId, expectedSha256, oldText, newText, operationId ?: UUID.randomUUID().toString())
            require(expectedRelativePath == null || edit.result.relativePath == expectedRelativePath) {
                "文件位置已变化，请重新读取并确认"
            }
            if (edit.result.alreadyApplied || !edit.result.changed) return@withContext edit.result
            val backup = files.backupSource(edit.backupId, edit.result.name, edit.current)
            ensureActive()
            require(listedFile(uri, documentId).relativePath == edit.result.relativePath) { "文件位置已变化，请重新读取" }
            if (!readBytes(edit.target).contentEquals(edit.current)) throw IllegalArgumentException("文件已被其他应用修改，请重新读取")
            withContext(NonCancellable) {
                try {
                    writeBytes(edit.target, edit.updated)
                    check(readBytes(edit.target).contentEquals(edit.updated)) { "文件写入后校验失败" }
                } catch (failure: Exception) {
                    val restored = runCatching {
                        val found = readBytes(edit.target)
                        if (!found.contentEquals(edit.current) &&
                            (found.contentEquals(edit.updated) || isPartialWrite(found, edit.current, edit.updated))) {
                            writeBytes(edit.target, edit.current)
                        }
                        readBytes(edit.target).contentEquals(edit.current)
                    }.getOrDefault(false)
                    val message = if (restored) "保存失败，工作区文件已恢复。"
                        else "保存失败，无法确认工作区已恢复，原文备份仍可从 Carb 导出。"
                    throw WorkspaceEditFailure(message, backup, failure)
                }
            }
            edit.result.copy(backup = backup)
        }
    }

    suspend fun inspectEdit(
        uri: Uri, documentId: String, expectedSha256: String, oldText: String, newText: String, operationId: String? = null
    ): WorkspaceEdit = withContext(Dispatchers.IO) {
        prepareEdit(uri, documentId, expectedSha256, oldText, newText, operationId ?: UUID.randomUUID().toString()).result
    }

    private data class PreparedEdit(
        val target: Uri, val backupId: String, val current: ByteArray, val updated: ByteArray, val result: WorkspaceEdit
    )

    private suspend fun prepareEdit(
        uri: Uri, documentId: String, expectedSha256: String, oldText: String, newText: String, operationId: String
    ): PreparedEdit {
        require(expectedSha256.matches(Regex("[a-f0-9]{64}")) && oldText.isNotEmpty()) { "请先读取完整文件，并指定唯一的原文" }
        val item = listedFile(uri, documentId)
        require(grant(uri)?.isWritePermission == true) { "所选工作区没有写入权限" }
        val target = DocumentsContract.buildDocumentUriUsingTree(uri, item.documentId)
        val flags = resolver.query(target, arrayOf(Document.COLUMN_FLAGS), null, null, null)
            ?.use { if (it.moveToFirst()) it.getInt(0) else 0 } ?: 0
        require(flags and Document.FLAG_SUPPORTS_WRITE != 0 && flags and Document.FLAG_VIRTUAL_DOCUMENT == 0) {
            "此文件不支持安全写入"
        }
        val backupId = ArtifactFiles.sha256("$operationId\n$uri\n$documentId\n$expectedSha256".toByteArray(Charsets.UTF_8))
        val current = readBytes(target)
        val currentHash = ArtifactFiles.sha256(current)
        if (currentHash != expectedSha256) {
            val prior = files.lookupSourceBackup(backupId, item.name)
            if (prior != null) {
                val original = files.sourceBackupBytes(prior)
                if (ArtifactFiles.sha256(original) == expectedSha256 &&
                    replacement(original, oldText, newText).contentEquals(current)) {
                    val result = WorkspaceEdit(item.name, currentHash, current.size.toLong(), true, prior,
                        alreadyApplied = true, relativePath = item.relativePath)
                    return PreparedEdit(target, backupId, current, current, result)
                }
                throw WorkspaceEditFailure("文件在读取后已变化，原文备份仍可从 Carb 导出。", prior,
                    IllegalStateException("当前文件与本次编辑的已验证输出不同"))
            }
            throw IllegalArgumentException("文件在读取后已变化，请重新读取并确认")
        }
        val updated = replacement(current, oldText, newText)
        val result = WorkspaceEdit(item.name, ArtifactFiles.sha256(updated), updated.size.toLong(), !updated.contentEquals(current),
            relativePath = item.relativePath)
        return PreparedEdit(target, backupId, current, updated, result)
    }

    private suspend fun listedFile(uri: Uri, documentId: String): WorkspaceItem {
        inspectTree(uri)
        val item = findEntry(uri, documentId, directory = false)?.item
            ?: throw IllegalArgumentException("所选工作区内找不到该文件")
        require(isPlainText(item)) { "此文件不是受支持的工作区文本文件" }
        return item
    }

    private fun isPlainText(item: WorkspaceItem): Boolean = !item.directory && !SourceFiles.isSensitive(item.name) &&
        (SourceFiles.mimeType(item.name) != null ||
            (!item.name.startsWith('.') && item.mimeType.startsWith("text/")))

    private suspend fun readBytes(target: Uri): ByteArray =
        resolver.openInputStream(target)?.use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (bytes.size() < MAX_TEXT_BYTES + 1) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_TEXT_BYTES + 1 - bytes.size()))
                if (count == -1) break
                check(count > 0) { "无法读取工作区文件" }
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray()
        } ?: throw IOException("无法打开工作区文件")

    private fun asWorkspaceText(name: String, data: ByteArray): WorkspaceText {
        val truncated = data.size > MAX_TEXT_BYTES
        val text = decodeText(data, truncated)
        require(text.none { it.isISOControl() && it !in "\n\r\t" }) { "此文件包含二进制数据，无法按文本读取" }
        return WorkspaceText(name, text.removePrefix("\uFEFF"), truncated, if (truncated) null else ArtifactFiles.sha256(data))
    }

    private fun replacement(original: ByteArray, oldText: String, newText: String): ByteArray {
        val text = asWorkspaceText("工作区文件", original)
        require(!text.truncated) { "文件超过 64 KB，无法安全编辑" }
        val index = text.text.indexOf(oldText)
        require(index >= 0 && text.text.indexOf(oldText, index + 1) < 0) { "找不到唯一匹配的原文" }
        val updated = text.text.replaceRange(index, index + oldText.length, newText)
        val encoded = SourceFiles.encode(updated)
        val bytes = if (original.size >= BOM.size && original.copyOfRange(0, BOM.size).contentEquals(BOM)) BOM + encoded else encoded
        require(bytes.size <= MAX_TEXT_BYTES) { "编辑后的文件超过 64 KB" }
        return bytes
    }

    private fun writeBytes(target: Uri, bytes: ByteArray) {
        val stream = resolver.openOutputStream(target, "wt") ?: throw IOException("无法打开工作区文件进行写入")
        stream.use { output ->
            output.write(bytes)
            output.flush()
        }
    }

    private fun isPartialWrite(found: ByteArray, original: ByteArray, updated: ByteArray): Boolean {
        val common = minOf(found.size, updated.size)
        var written = 0
        while (written < common && found[written] == updated[written]) written++
        if (written == found.size && found.size < updated.size) return true
        return found.size == original.size && written > 0 &&
            (written until found.size).all { found[it] == original[it] }
    }

    suspend fun exportArtifact(uri: Uri, artifact: GeneratedArtifact, operationId: String? = null): WorkspaceExport = writes.withLock {
        withContext(Dispatchers.IO) {
            check(inspectTree(uri).writable) { "当前工作区没有新建文件权限" }
            val sourceUri = files.artifactUri(artifact)
            val existing = children(uri)
            val existingNames = existing.map { it.name.lowercase(Locale.ROOT) }.toSet()
            val existingIds = existing.mapTo(mutableSetOf()) { it.documentId }
            val parentId = DocumentsContract.getTreeDocumentId(uri)
            val parent = DocumentsContract.buildDocumentUriUsingTree(uri, parentId)
            val extensionIndex = artifact.fileName.lastIndexOf('.').takeIf { it > 0 } ?: artifact.fileName.length
            val base = artifact.fileName.substring(0, extensionIndex)
            val extension = artifact.fileName.substring(extensionIndex)
            val token = operationId?.let { ArtifactFiles.idFor(it, "workspace-export:$uri:${artifact.id}").take(12) }
            var safeName = if (token == null) artifact.fileName else "$base-$token$extension"
            if (token != null) {
                val prior = existing.singleOrNull { !it.directory && it.name.equals(safeName, ignoreCase = true) }
                if (prior != null) {
                    val target = DocumentsContract.buildDocumentUriUsingTree(uri, prior.documentId)
                    check(files.contentMatches(artifact, target)) { "此前的同名工作区文件有改动，请检查后再次保存" }
                    return@withContext WorkspaceExport(target, prior.name, artifact.bytes)
                }
                check(safeName.lowercase(Locale.ROOT) !in existingNames) { "工作区中已有同名目录或文件" }
            }
            while (safeName.lowercase(Locale.ROOT) in existingNames) {
                safeName = "$base-${UUID.randomUUID().toString().take(8)}$extension"
            }
            val destination = DocumentsContract.createDocument(resolver, parent, artifact.mimeType, safeName)
                ?: throw IOException("无法在工作区新建文件")
            val returnedId = if (destination.authority == uri.authority && DocumentsContract.isDocumentUri(app, destination)) {
                DocumentsContract.getDocumentId(destination)
            } else {
                null
            }
            require(destination != sourceUri && returnedId != null && returnedId != parentId && returnedId !in existingIds) {
                "文件提供方未返回新建的工作区文件"
            }
            val target = DocumentsContract.buildDocumentUriUsingTree(uri, returnedId)
            var confirmedNewFile = false
            var complete = false
            try {
                val item = children(uri).firstOrNull { it.documentId == returnedId }
                    ?: throw IOException("文件提供方返回的文件不在工作区")
                check(!item.directory) { "无法将文件写入工作区目录项" }
                confirmedNewFile = true
                val written = files.exportTo(artifact, target)
                check(written == artifact.bytes && files.contentMatches(artifact, target)) { "文件未完整写入工作区" }
                complete = true
                WorkspaceExport(target, item.name, written)
            } finally {
                if (confirmedNewFile && !complete) {
                    runCatching { DocumentsContract.deleteDocument(resolver, target) }
                }
            }
        }
    }

    private fun inspectTree(uri: Uri): WorkspaceInfo {
        requireTree(uri)
        val access = grant(uri)
        check(access?.isReadPermission == true) { "工作区访问权限已失效，请重新选择目录" }
        val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        return resolver.query(root, ROOT_COLUMNS, null, null, null)?.use { cursor ->
            check(cursor.moveToFirst() && cursor.getString(1) == Document.MIME_TYPE_DIR) { "所选工作区目录不可用" }
            val name = cursor.getString(0).orEmpty().ifBlank { "工作区" }
            require(!SourceFiles.isSensitive(name)) { "请选择项目目录，受保护的配置目录不能用作工作区" }
            val canCreate = cursor.getInt(2) and Document.FLAG_DIR_SUPPORTS_CREATE != 0
            WorkspaceInfo(name, uri, access.isWritePermission && canCreate)
        } ?: throw IOException("无法读取工作区目录信息")
    }

    private fun requireTree(uri: Uri) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrEmpty() &&
            DocumentsContract.isTreeUri(uri) && uri.pathSegments.size == 2 && uri.query == null && uri.fragment == null) {
            "请选择系统文件选择器提供的目录"
        }
    }

    private fun grant(uri: Uri) = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }

    private fun releaseGrant(uri: Uri) {
        val access = grant(uri) ?: return
        var modes = 0
        if (access.isReadPermission) modes = modes or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (access.isWritePermission) modes = modes or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (modes != 0) resolver.releasePersistableUriPermission(uri, modes)
    }

    private fun decodeText(data: ByteArray, truncated: Boolean): String {
        val limit = minOf(data.size, MAX_TEXT_BYTES)
        val offsets = if (truncated) 0..minOf(limit, 3) else 0..0
        for (ignoredSuffix in offsets) {
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            try {
                return decoder.decode(ByteBuffer.wrap(data, 0, limit - ignoredSuffix)).toString()
            } catch (_: CharacterCodingException) {
                // A byte cap can land inside the final UTF-8 sequence.
            }
        }
        throw IllegalArgumentException("请选择 UTF-8 编码的文本文件")
    }

    private companion object {
        const val MAX_TEXT_BYTES = SourceFiles.MAX_FILE_BYTES
        const val MAX_ITEMS = 250
        const val MAX_DIRECTORY_ROWS = 1000
        const val MAX_TREE_DEPTH = 8
        const val MAX_TREE_DIRECTORIES = 64
        const val MAX_TREE_ENTRIES = 2000
        const val MAX_SEARCH_FILES = 100
        const val MAX_SEARCH_RESULTS = 40
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
        val LINK_MIMES = setOf("inode/symlink", "application/x-symlink", "application/x-symbolic-link", "application/vnd.google-apps.shortcut")
        val BOM = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())
        val ROOT_COLUMNS = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        val ITEM_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS
        )
    }
}
