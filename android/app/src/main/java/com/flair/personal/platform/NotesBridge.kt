package com.flair.personal.platform

import android.content.Intent

object NotesBridge {
    fun shareIntent(title: String, body: String): Intent {
        val heading = title.trim()
        val text = body.trim()
        require(heading.length <= 160 && text.isNotBlank() && text.length <= 32_000) { "笔记内容无效" }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, heading)
            putExtra(Intent.EXTRA_TEXT, listOf(heading, text).filter(String::isNotBlank).joinToString("\n\n"))
        }
        return Intent.createChooser(share, "选择笔记应用")
    }
}
