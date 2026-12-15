package com.flair.personal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flair.personal.FlairActions
import com.flair.personal.FlairUiState

@Composable
internal fun PublicSkillSearch(state: FlairUiState, actions: FlairActions, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("搜索火山 Find Skill") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("结果来自火山引擎公开目录。", color = Mist, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            query, { if (it.length <= 80) query = it },
                            Modifier.weight(1f), label = { Text("搜索关键词") },
                            singleLine = true, colors = fieldColors()
                        )
                        TextButton(
                            onClick = { actions.searchPublicSkills(query.trim()) },
                            enabled = query.isNotBlank() && !state.publicSkillSearching
                        ) { Text("搜索") }
                    }
                }
                if (state.publicSkillSearching) item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Lilac)
                        Text("正在搜索…", color = Mist)
                    }
                } else if (state.publicSkillMessage.isNotBlank()) item {
                    Text(state.publicSkillMessage, color = Mist, style = MaterialTheme.typography.bodySmall)
                }
                if (!state.publicSkillSearching) items(state.publicSkills, key = { it.slug }) { skill ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(skill.name, color = Pearl, style = MaterialTheme.typography.titleSmall)
                                Text(skill.description, color = Mist, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = {
                                actions.installSkillFromUrl(skill.downloadUrl)
                                onClose()
                            }) { Text("安装") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
        dismissButton = { TextButton(onClick = actions::openPublicSkillCatalog) { Text("打开目录网页") } }
    )
}
