package com.flair.personal.documents

import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale

data class ProjectSource(val path: String, val text: String)

internal object SourceFiles {
    const val MAX_FILE_BYTES = 64_000
    const val MAX_PROJECT_FILES = 32
    const val MAX_PROJECT_BYTES = 512_000
    private val nameTypes = setOf(
        "dockerfile", "makefile", "cmakelists.txt", "gemfile", "rakefile", "procfile",
        ".gitignore", ".gitattributes", ".dockerignore", ".editorconfig", "license", "readme"
    )
    private val extensions = mapOf(
        "txt" to "text/plain", "log" to "text/plain", "md" to "text/markdown", "markdown" to "text/markdown",
        "rst" to "text/plain", "html" to "text/html", "htm" to "text/html", "css" to "text/css",
        "scss" to "text/plain", "sass" to "text/plain", "less" to "text/plain", "vue" to "text/plain",
        "svelte" to "text/plain", "js" to "text/javascript", "mjs" to "text/javascript", "cjs" to "text/javascript",
        "jsx" to "text/plain", "ts" to "text/plain", "tsx" to "text/plain", "json" to "application/json",
        "jsonc" to "text/plain", "csv" to "text/csv", "tsv" to "text/tab-separated-values",
        "xml" to "application/xml", "svg" to "image/svg+xml", "yaml" to "application/yaml", "yml" to "application/yaml",
        "toml" to "application/toml", "ini" to "text/plain", "conf" to "text/plain", "properties" to "text/plain",
        "gradle" to "text/plain", "java" to "text/x-java-source", "kt" to "text/plain", "kts" to "text/plain",
        "c" to "text/x-c", "h" to "text/x-c", "cc" to "text/x-c++", "cpp" to "text/x-c++",
        "cxx" to "text/x-c++", "hpp" to "text/x-c++", "hh" to "text/x-c++", "cs" to "text/plain",
        "py" to "text/x-python", "pyw" to "text/x-python", "ipynb" to "application/x-ipynb+json",
        "sql" to "application/sql", "sh" to "text/x-shellscript", "bash" to "text/x-shellscript", "zsh" to "text/x-shellscript",
        "ps1" to "text/plain", "bat" to "text/plain", "cmd" to "text/plain", "go" to "text/plain",
        "rs" to "text/plain", "php" to "text/plain", "rb" to "text/plain", "dart" to "text/plain",
        "swift" to "text/plain", "lua" to "text/plain", "r" to "text/plain", "proto" to "text/plain",
        "graphql" to "text/plain", "gql" to "text/plain", "cmake" to "text/plain", "gitignore" to "text/plain"
    )
    private val reservedWindowsNames = Regex("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])")
    private val forbiddenSegments = setOf(".git", ".svn", ".hg", ".ssh", ".aws", ".gnupg", ".android", "node_modules", ".gradle")

    fun mimeType(name: String): String? {
        val lower = name.lowercase(Locale.ROOT)
        if (lower in nameTypes) return "text/plain"
        if (lower.startsWith('.')) return null
        return extensions[lower.substringAfterLast('.', "")]
    }

    fun isSensitive(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower == ".env" || lower.startsWith(".env.") ||
            lower in forbiddenSegments || lower in setOf(".npmrc", ".netrc", ".gitconfig", "local.properties", "credentials.json") ||
            lower.substringAfterLast('.', "") in setOf("key", "pem", "p12", "pfx", "jks", "keystore")
    }

    fun validatePath(path: String, nested: Boolean): List<String> {
        require(path.length in 1..240 && path == Normalizer.normalize(path, Normalizer.Form.NFC)) { "文件路径无效" }
        val parts = path.split('/')
        require(parts.size <= if (nested) 8 else 1) { "文件路径层级过深" }
        require(parts.all { part ->
            part.length in 1..80 && part == part.trim() && !part.endsWith('.') &&
                part.toByteArray(Charsets.UTF_8).size <= 200 &&
                part.none { it in "\\:*?\"<>|" || it.isISOControl() } &&
                !reservedWindowsNames.matches(part.substringBefore('.').trimEnd()) &&
                !isSensitive(part)
        }) { "文件路径包含非法名称或受保护文件" }
        require(mimeType(parts.last()) != null) { "请选择支持的源代码或文本文件扩展名" }
        return parts
    }

    fun encode(text: String, limit: Int = MAX_FILE_BYTES): ByteArray {
        require(text.length <= limit && text.none { it.isISOControl() && it !in "\t\n\r" }) { "文本过长或包含无效控制字符" }
        val bytes = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
        require(bytes.remaining() <= limit) { "UTF-8 文件超过大小限制" }
        return ByteArray(bytes.remaining()).also { bytes.get(it) }
    }
}
