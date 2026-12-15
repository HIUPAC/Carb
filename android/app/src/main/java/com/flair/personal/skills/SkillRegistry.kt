package com.flair.personal.skills

import android.content.Context
import android.net.Uri
import com.flair.personal.documents.SourceFiles
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONTokener

data class SkillInfo(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val builtIn: Boolean,
    val sourceUrl: String? = null,
    val omittedResources: Int = 0
)

internal data class SkillDocument(
    val text: String,
    val nextOffset: Int?,
    val references: List<String>
)

class SkillRegistry(context: Context) {
    private data class SkillPackage(val files: Map<String, ByteArray>, val omittedResources: Int = 0)

    private val app = context.applicationContext
    private val directory = File(app.filesDir, "skills")
    private val settings = app.getSharedPreferences("skill_registry", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val sources = SkillSourceClient()

    suspend fun list(): List<SkillInfo> = withContext(Dispatchers.IO) {
        mutex.withLock { listSkills() }
    }

    suspend fun importSkill(uri: Uri): SkillInfo = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "请通过系统文件选择器导入 Skill。" }
        val payload = app.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_ARCHIVE_BYTES) }
            ?: error("无法打开选中的 Skill 文件。")
        install(payload)
    }

    suspend fun importShared(payload: ByteArray): SkillInfo = withContext(Dispatchers.IO) {
        require(payload.size in 1..MAX_ARCHIVE_BYTES) { "Skill 文件超出大小限制或为空。" }
        install(payload)
    }

    suspend fun installFromUrl(address: String): SkillInfo {
        val url = sources.source(address)
        return withContext(Dispatchers.IO) { install(sources.download(url, MAX_ARCHIVE_BYTES), url.toString()) }
    }

    suspend fun sync(id: String): SkillInfo = withContext(Dispatchers.IO) {
        val source = mutex.withLock { listSkills().firstOrNull { it.id == id }?.sourceUrl }
            ?: error("这个 Skill 没有绑定可同步的下载地址。")
        val payload = sources.download(sources.source(source), MAX_ARCHIVE_BYTES)
        install(payload, source, id)
    }

    private suspend fun install(payload: ByteArray, source: String? = null, updatingId: String? = null): SkillInfo {
        val bundle = if (payload.size >= 4 && payload[0] == 80.toByte() && payload[1] == 75.toByte()) {
            unpack(payload)
        } else {
            require(payload.size <= MAX_TEXT_BYTES) { "SKILL.md 超出大小限制。" }
            SkillPackage(mapOf("SKILL.md" to payload))
        }
        val entry = parse(bundle.files.getValue("SKILL.md").decodeUtf8(), builtIn = false)
        return mutex.withLock {
            val skills = listSkills()
            require(entry.id !in BUILT_INS) { "此名称已被 Carb 的内置 Skill 使用。" }
            check(directory.isDirectory || directory.mkdirs()) { "无法创建 Skill 存储目录。" }
            val destination = File(directory, entry.id)
            val old = skills.firstOrNull { it.id == entry.id }
            if (updatingId != null) {
                require(entry.id == updatingId && old != null && old.sourceUrl == source) {
                    "下载包的 Skill 名称或来源与已安装版本不一致。"
                }
            } else {
                require(!destination.exists()) { "已安装同名 Skill，可在已绑定的来源上同步更新。" }
                require(skills.count { !it.builtIn } < MAX_IMPORTED_SKILLS) { "已达到可导入 Skill 数量上限。" }
            }
            val staged = File(directory, ".import-${UUID.randomUUID()}")
            check(staged.mkdir()) { "无法创建 Skill 临时目录。" }
            try {
                bundle.files.forEach { (path, bytes) ->
                    val file = File(staged, path)
                    check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                    file.writeBytes(bytes)
                }
                if (source != null) File(staged, SOURCE_METADATA).writeText(source)
                if (bundle.omittedResources > 0) File(staged, OMITTED_METADATA).writeText(bundle.omittedResources.toString())
                if (old == null) {
                    setState(entry.id, false)
                    check(staged.renameTo(destination)) { "无法保存导入的 Skill。" }
                } else {
                    val backup = File(directory, "$BACKUP_PREFIX${entry.id}")
                    check(destination.renameTo(backup)) { "无法保留旧 Skill 版本。" }
                    if (!staged.renameTo(destination)) {
                        backup.renameTo(destination)
                        error("无法更新 Skill，旧版本已保留。")
                    }
                    backup.deleteRecursively()
                }
            } finally {
                staged.deleteRecursively()
            }
            entry.copy(enabled = old?.enabled ?: false, sourceUrl = source, omittedResources = bundle.omittedResources)
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(listSkills().any { it.id == id }) { "此 Skill 不存在。" }
            setState(id, enabled)
        }
    }

    suspend fun remove(id: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(validId(id) && id !in BUILT_INS) { "只可删除已导入的 Skill。" }
            recoverUpdates()
            val path = File(directory, id)
            check(path.deleteRecursively()) { "无法删除此 Skill。" }
            check(settings.edit().remove(id).commit()) { "无法保存 Skill 设置。" }
        }
    }

    internal suspend fun read(id: String, document: String, offset: Int): SkillDocument = withContext(Dispatchers.IO) {
        mutex.withLock {
            val skill = listSkills().firstOrNull { it.id == id && it.enabled }
                ?: throw IllegalArgumentException("此 Skill 未启用或不存在。")
            val relative = checkedPath(document)
            require(relative == "SKILL.md" || allowedReference(relative)) { "仅可读取 Skill 正文和文本参考资料。" }
            val root = File(directory, id)
            val text = if (skill.builtIn) {
                app.assets.open("skills/$id/$relative").use { it.readBounded(MAX_TEXT_BYTES).decodeUtf8() }
            } else {
                File(root, relative).inputStream().use { it.readBounded(MAX_TEXT_BYTES).decodeUtf8() }
            }
            require(offset in 0..text.length) { "读取偏移量超出文档范围。" }
            var end = (offset + MAX_READ_CHARS).coerceAtMost(text.length)
            if (end < text.length && end > offset && text[end - 1].isHighSurrogate()) end--
            val references = when {
                relative != "SKILL.md" -> emptyList()
                skill.builtIn -> assetReferences("skills/$id", "references").sorted()
                else -> root.walkTopDown().filter(File::isFile).map { it.relativeTo(root).invariantSeparatorsPath }
                    .filter(::allowedReference).sorted().toList()
            }
            SkillDocument(text.substring(offset, end), end.takeIf { it < text.length }, references)
        }
    }

    private fun setState(id: String, enabled: Boolean) {
        check(settings.edit().putBoolean(id, enabled).commit()) { "无法保存 Skill 设置。" }
    }

    private fun assetReferences(root: String, relative: String): List<String> {
        val children = app.assets.list("$root/$relative").orEmpty()
        return if (children.isEmpty()) listOf(relative).filter(::allowedReference)
        else children.flatMap { assetReferences(root, "$relative/$it") }
    }

    private fun listSkills(): List<SkillInfo> {
        recoverUpdates()
        val builtIns = BUILT_INS.map { id ->
            val text = app.assets.open("skills/$id/SKILL.md").use { it.readBounded(MAX_TEXT_BYTES).decodeUtf8() }
            val skill = checkNotNull(parse(text, builtIn = true).takeIf { it.id == id })
            if (id in CARB_WORKFLOWS) skill.copy(description = "桌面工作流参考（不执行桌面脚本）。${skill.description}") else skill
        }
        val imported = directory.listFiles().orEmpty().filter {
            it.isDirectory && validId(it.name) && it.name !in BUILT_INS
        }.sortedBy(File::getName).mapNotNull { folder ->
            runCatching {
                val text = File(folder, "SKILL.md").inputStream().use { it.readBounded(MAX_TEXT_BYTES).decodeUtf8() }
                parse(text, builtIn = false).takeIf { it.id == folder.name }
                    ?.copy(
                        sourceUrl = File(folder, SOURCE_METADATA).takeIf(File::isFile)?.readText(),
                        omittedResources = File(folder, OMITTED_METADATA).takeIf(File::isFile)
                            ?.readText()?.toIntOrNull() ?: 0
                    )
            }.getOrNull()
        }
        return (builtIns + imported).map { it.copy(enabled = settings.getBoolean(it.id, it.builtIn && it.id !in CARB_WORKFLOWS)) }
    }

    private fun recoverUpdates() {
        for (backup in directory.listFiles().orEmpty()) {
            val id = backup.name.removePrefix(BACKUP_PREFIX)
            if (id == backup.name || !validId(id) || id in BUILT_INS || !backup.isDirectory) continue
            val destination = File(directory, id)
            if (destination.isDirectory) backup.deleteRecursively() else backup.renameTo(destination)
        }
    }

    private fun unpack(payload: ByteArray): SkillPackage {
        val entries = linkedMapOf<String, ByteArray>()
        val names = mutableSetOf<String>()
        var expanded = 0
        ZipInputStream(ByteArrayInputStream(payload)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val path = checkedPath(entry.name.removeSuffix("/"))
                require(names.size < MAX_ENTRIES && names.add(path.lowercase(Locale.ROOT))) {
                    "Skill 压缩包包含过多条目或重复路径。"
                }
                if (!entry.isDirectory) {
                    val bytes = zip.readBounded(MAX_ARCHIVE_BYTES - expanded)
                    expanded += bytes.size
                    entries[path] = bytes
                } else {
                    require(zip.read() == -1) { "Skill 压缩包目录格式无效。" }
                }
                zip.closeEntry()
            }
        }
        val roots = entries.keys.filter { it.substringAfterLast('/') == "SKILL.md" }
        require(roots.size == 1) { "压缩包需包含一个 SKILL.md。" }
        val prefix = roots.single().removeSuffix("SKILL.md")
        require(prefix.count { it == '/' } <= 1) { "SKILL.md 应在压缩包根目录或唯一的技能目录内。" }
        val result = linkedMapOf<String, ByteArray>()
        var omitted = 0
        entries.forEach { (path, bytes) ->
            require(path.startsWith(prefix)) { "压缩包包含技能目录以外的文件。" }
            val relative = path.removePrefix(prefix)
            if (relative == "_meta.json") {
                bytes.decodeUtf8()
                return@forEach
            }
            if (relative == "SKILL.md" || allowedReference(relative)) {
                require(bytes.size <= MAX_TEXT_BYTES) { "Skill 文本超出大小限制。" }
                bytes.decodeUtf8()
                result[relative] = bytes
            } else {
                omitted++
            }
        }
        return SkillPackage(result, omitted)
    }

    private fun parse(text: String, builtIn: Boolean): SkillInfo {
        val lines = text.removePrefix("\uFEFF").lineSequence().toList()
        require(lines.firstOrNull()?.trimEnd() == "---") { "SKILL.md 需要 YAML 头部。" }
        val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" }
            ?: throw IllegalArgumentException("SKILL.md 的 YAML 头部未闭合。")
        require(end <= 128 && lines.drop(end + 1).any(String::isNotBlank)) { "SKILL.md 缺少正文或头部过长。" }
        val fields = mutableMapOf<String, String>()
        var index = 1
        while (index < end) {
            val line = lines[index++]
            if (line.isBlank() || line.trimStart().startsWith('#')) continue
            val match = FIELD.matchEntire(line)
                ?: throw IllegalArgumentException("SKILL.md 包含不受支持的 YAML 字段。")
            val key = match.groupValues[1]
            require(key in SUPPORTED_FIELDS && key !in fields) { "不受支持或重复的 Skill 字段：$key。" }
            val raw = match.groupValues[2].trim()
            val children = mutableListOf<String>()
            while (index < end && (lines[index].startsWith(' ') || lines[index].isBlank())) {
                children += lines[index++]
            }
            fields[key] = when {
                key in IGNORED_FIELDS -> ""
                raw in BLOCK_MARKERS -> children.joinToString(if (raw.startsWith('>')) " " else "\n") { it.trim() }.trim()
                else -> {
                    val value = scalar(raw)
                    val continuation = children.map(String::trim)
                        .filter { it.isNotEmpty() && !it.startsWith('#') }
                    require(continuation.isEmpty() || raw.firstOrNull() !in setOf('\'', '"')) {
                        "多行引用值请使用 YAML 块标量。"
                    }
                    (listOf(value) + continuation).joinToString(" ").trim()
                }
            }
        }
        val id = fields["name"].orEmpty()
        val description = fields["description"].orEmpty()
        require(validId(id)) { "Skill 名称需为 1–64 个小写字母、数字或连字符。" }
        require(description.isNotBlank() && description.length <= 1024) { "Skill 简介须为 1–1024 个字符。" }
        return SkillInfo(id, id, description, builtIn, builtIn)
    }

    private fun scalar(value: String): String = when {
        value.startsWith('"') -> {
            val token = JSONTokener(value)
            val result = token.nextValue() as? String ?: error("Skill 字段应为文本。")
            require(token.nextClean() == '\u0000') { "Skill 字段包含多余内容。" }
            result
        }
        value.startsWith('\'') -> {
            require(value.endsWith('\'') && value.length >= 2) { "Skill 字段引号未闭合。" }
            value.substring(1, value.length - 1).replace("''", "'")
        }
        else -> {
            require(value.firstOrNull() !in setOf('[', '{', '*', '&', '!')) { "Skill 字段应为简单文本。" }
            value.substringBefore(" #")
        }
    }

    private companion object {
        val CARB_WORKFLOWS = listOf("design-taste-frontend", "image-recognition", "ppt-master", "program-ui-design", "trae-programming", "cinetic", "cook")
        val BUILT_INS = listOf("docx", "xlsx", "pptx", "pdf", "files", "notes", "calendar", "coding") + CARB_WORKFLOWS
        val ID = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        val FIELD = Regex("([A-Za-z][A-Za-z0-9_-]*):[ \t]*(.*)")
        val IGNORED_FIELDS = setOf("metadata", "author", "tags", "allowed-tools")
        val SUPPORTED_FIELDS = setOf("name", "description", "license", "compatibility", "version") + IGNORED_FIELDS
        val BLOCK_MARKERS = setOf(">", ">-", ">+", "|", "|-", "|+")
        val TEXT_EXTENSIONS = setOf("md", "txt", "json", "csv", "tsv", "yaml", "yml")
        const val MAX_ENTRIES = 64
        const val MAX_IMPORTED_SKILLS = 24
        const val MAX_ARCHIVE_BYTES = 2_000_000
        const val MAX_TEXT_BYTES = 256_000
        const val MAX_READ_CHARS = 8000
        const val SOURCE_METADATA = ".source-url"
        const val OMITTED_METADATA = ".omitted-resources"
        const val BACKUP_PREFIX = ".previous-"

        fun validId(id: String): Boolean = id.length in 1..64 && ID.matches(id)

        fun checkedPath(path: String): String {
            require(path.length in 1..240 && '\\' !in path && ':' !in path
                && path.none(Char::isISOControl) && path.split('/').all { it.isNotBlank() && it !in setOf(".", "..") }) {
                "Skill 路径无效。"
            }
            return path
        }

        fun allowedReference(path: String): Boolean {
            if (path in setOf("LICENSE", "LICENSE.md", "LICENSE.txt", "NOTICE", "NOTICE.txt", "README.md")) return true
            return (path.startsWith("references/") || path.startsWith("assets/")) &&
                path.split('/').none { it.startsWith('.') || SourceFiles.isSensitive(it) } &&
                path.substringAfterLast('.').lowercase(Locale.ROOT) in TEXT_EXTENSIONS
        }

        fun InputStream.readBounded(limit: Int): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var count = 0
            while (true) {
                val read = read(buffer)
                if (read == -1) break
                count += read
                require(count <= limit) { "Skill 文件超出大小限制。" }
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }

        fun ByteArray.decodeUtf8(): String = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(this)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("Skill 文本必须使用 UTF-8 编码。")
        }
    }
}
