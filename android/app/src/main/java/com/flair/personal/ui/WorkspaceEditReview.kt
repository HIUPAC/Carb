package com.flair.personal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.flair.personal.FlairWorkspaceEdit

@Composable
internal fun WorkspaceEditReview(edit: FlairWorkspaceEdit, onResolve: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onResolve(false) },
        title = { Text("确认修改工作目录文件") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(edit.fileName, color = Pearl, style = MaterialTheme.typography.titleSmall)
                Text("确认后将备份原内容，再写入修改。", color = Mist, style = MaterialTheme.typography.bodySmall)
                WorkspaceEditText("修改前", edit.oldText)
                WorkspaceEditText("修改后", edit.newText)
            }
        },
        confirmButton = { TextButton(onClick = { onResolve(true) }) { Text("备份并写入") } },
        dismissButton = { TextButton(onClick = { onResolve(false) }) { Text("取消") } }
    )
}

@Composable
private fun WorkspaceEditText(label: String, text: String) {
    Text(label, color = Mist, style = MaterialTheme.typography.labelLarge)
    Surface(
        Modifier.fillMaxWidth(), color = LocalFlairPalette.current.raised,
        shape = MaterialTheme.shapes.small
    ) {
        SelectionContainer {
            Text(
                text.ifEmpty { "（空文件）" }, Modifier.fillMaxWidth().padding(10.dp),
                color = Pearl, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace
            )
        }
    }
}
