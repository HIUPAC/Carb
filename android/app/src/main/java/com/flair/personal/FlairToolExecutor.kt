package com.flair.personal

import android.app.Application
import android.net.Uri
import com.flair.personal.agent.ToolCall
import com.flair.personal.agent.ToolResult
import com.flair.personal.data.ActionResultRow
import com.flair.personal.data.ArtifactRow
import com.flair.personal.data.CalendarRow
import com.flair.personal.data.FlairDao
import com.flair.personal.data.NoteRow
import com.flair.personal.data.PersonalSettings
import com.flair.personal.documents.ArtifactFiles
import com.flair.personal.documents.DocumentFormat
import com.flair.personal.documents.DocumentService
import com.flair.personal.documents.GeneratedArtifact
import com.flair.personal.documents.ProjectSource
import com.flair.personal.platform.AlarmClockBridge
import com.flair.personal.platform.CalendarBridge
import com.flair.personal.platform.CalendarEntry
import com.flair.personal.platform.NotesBridge
import com.flair.personal.platform.WorkspaceEditFailure
import com.flair.personal.platform.WorkspaceFolder
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject

internal class FlairToolExecutor(
    private val app: Application,
    private val dao: FlairDao,
    private val settings: PersonalSettings,
    private val documents: DocumentService,
    private val files: ArtifactFiles,
    private val calendar: CalendarBridge,
    private val workspace: WorkspaceFolder,
    private val screen: suspend (ScreenRequest) -> Any?,
    private val confirmWorkspaceEdit: suspend (FlairWorkspaceEdit) -> Boolean
) {
    suspend fun execute(
        taskId: String,
        actionId: String,
        call: ToolCall,
        attachments: Set<String> = emptySet(),
        workspaceUri: Uri? = null
    ): ToolResult {
        dao.actionResult(actionId)?.let { previous ->
            val saved = JSONObject(previous)
            return ToolResult(saved.getString("status"), saved.getString("summary"), saved.getJSONObject("data"))
        }
        val args = call.arguments
        val result = when (call.name) {
            "read_selected_text" -> readSelectedText(args.getString("resourceId"), attachments)
            "generate_docx" -> generate(taskId, actionId, DocumentFormat.DOCX, args)
            "generate_xlsx" -> generate(taskId, actionId, DocumentFormat.XLSX, args)
            "generate_pptx" -> {
                val slides = args.getJSONArray("slides")
                for (index in 0 until slides.length()) {
                    val slide = slides.getJSONObject(index)
                    if (slide.has("imageId")) {
                        require(slide.getString("imageId") in attachments) { "请选择本次任务要使用的图片。" }
                    }
                }
                generate(taskId, actionId, DocumentFormat.PPTX, args)
            }
            "generate_pdf" -> generate(taskId, actionId, DocumentFormat.PDF, args)
            "generate_source_file" -> recordGenerated(taskId,
                files.createSource(actionId, args.getString("fileName"), args.getString("text")))
            "generate_source_project" -> {
                val entries = args.getJSONArray("files")
                val sources = List(entries.length()) { index ->
                    val entry = entries.getJSONObject(index)
                    ProjectSource(entry.getString("path"), entry.getString("text"))
                }
                recordGenerated(taskId, files.createProject(actionId, args.getString("name"), sources))
            }
            "list_workspace" -> {
                val uri = requireWorkspace(workspaceUri)
                val parent = args.optString("parentDocumentId").takeIf(String::isNotBlank)
                val items = workspace.list(uri, parent)
                ToolResult("read", "已读取工作目录列表。", JSONObject()
                    .put("items", JSONArray(items.take(100).map {
                        JSONObject().put("documentId", it.documentId).put("name", it.name).put("type", it.mimeType)
                            .put("path", it.relativePath).put("directory", it.directory)
                    })).put("truncated", items.size > 100))
            }
            "read_workspace_text" -> {
                val file = workspace.readText(requireWorkspace(workspaceUri), args.getString("documentId"))
                val offset = args.optInt("offset")
                require(offset in 0..file.text.length) { "文本偏移超出文件范围。" }
                var end = (offset + 16_000).coerceAtMost(file.text.length)
                if (end < file.text.length && file.text[end - 1].isHighSurrogate()) end--
                ToolResult("read", "已读取 ${file.relativePath}。", JSONObject().put("name", file.name).put("path", file.relativePath)
                    .put("text", file.text.substring(offset, end)).put("truncated", file.truncated)
                    .put("nextOffset", end.takeIf { it < file.text.length }).put("sha256", file.sha256))
            }
            "search_workspace" -> {
                val matches = workspace.searchText(requireWorkspace(workspaceUri), args.getString("query"))
                ToolResult("read", "在已扫描的工作目录中找到 ${matches.size} 条匹配。", JSONObject()
                    .put("matches", JSONArray(matches.map { match ->
                        JSONObject().put("documentId", match.documentId).put("name", match.name)
                            .put("path", match.relativePath).put("line", match.line).put("excerpt", match.excerpt)
                    })))
            }
            "edit_workspace_text" -> editWorkspace(taskId, actionId, workspaceUri, args)
            "save_to_workspace" -> {
                val uri = requireWorkspace(workspaceUri)
                val artifact = lookupArtifact(args.getString("artifactId"))
                val exported = workspace.exportArtifact(uri, artifact, actionId)
                ToolResult("exported", "已保存到工作目录 · ${exported.name}",
                    JSONObject().put("fileName", exported.name).put("bytes", exported.bytes))
            }
            "open_file" -> {
                val artifact = lookupArtifact(args.getString("artifactId"))
                if (launch(files.openIntent(artifact))) ToolResult("opened", "已打开 ${artifact.fileName}。")
                else ToolResult("unsupported", "手机上没有可打开此文件的应用。")
            }
            "export_file" -> {
                val artifact = lookupArtifact(args.getString("artifactId"))
                val destination = screen(ScreenRequest.Export(files.createDocumentIntent(artifact))) as? Uri
                if (destination == null) ToolResult("cancelled", "已取消另存为。")
                else {
                    files.exportTo(artifact, destination)
                    ToolResult("exported", "已另存为 ${artifact.fileName}。")
                }
            }
            "handoff_note" -> {
                val current = dao.note(actionId)
                if (current == null) {
                    val title = if (args.getString("kind") == "diary") {
                        "${LocalDate.now()} · 日记"
                    } else args.getString("title")
                    dao.saveNote(NoteRow(actionId, title, args.getString("body"), "draft", System.currentTimeMillis()))
                }
                shareSavedNote(actionId, reopen = false)
            }
            "create_calendar_reminder" -> createReminder(actionId, args)
            "list_calendar_reminders" -> listReminders()
            "update_calendar_reminder" -> updateReminder(args)
            "cancel_calendar_reminder" -> cancelReminder(args.getString("reminderId"))
            "set_alarm" -> {
                val title = args.optString("label", "Carb 闹钟")
                val repeat = args.optJSONArray("days")
                val days = if (repeat == null) emptyList() else List(repeat.length()) { repeat.getInt(it) }
                val intent = AlarmClockBridge.setIntent(title, args.getInt("hour"), args.getInt("minute"), days)
                if (launch(intent)) ToolResult("handed_off", "已打开系统时钟，请在时钟中确认闹钟。")
                else ToolResult("unsupported", "此设备未提供可用的系统时钟入口。")
            }
            else -> ToolResult("unsupported", "此能力当前不可用。")
        }
        if (result.status in DURABLE) withContext(NonCancellable) {
            dao.saveActionResult(ActionResultRow(actionId, result.toJson().toString()))
        }
        return result
    }

    private fun requireWorkspace(uri: Uri?): Uri {
        require(uri != null && uri.toString() == settings.workspaceUri) { "工作目录已更换或授权失效，请重新选择该目录。" }
        return uri
    }

    suspend fun shareSavedNote(id: String, reopen: Boolean = true): ToolResult {
        val note = dao.note(id) ?: error("找不到笔记草稿。")
        if (!reopen && note.status == "confirmed") return ToolResult("created", "笔记已由你确认保存。", noteData(note))
        if (!reopen && note.status == "handed_off") return noteHandoff(note)
        if (!launch(NotesBridge.shareIntent(note.title, note.body))) {
            return ToolResult("unsupported", "系统分享不可用。已保留笔记草稿。", noteData(note))
        }
        return withContext(NonCancellable) {
            if (note.status != "confirmed") dao.saveNote(note.copy(status = "handed_off"))
            noteHandoff(note)
        }
    }

    private fun noteData(note: NoteRow) = JSONObject().put("noteId", note.id).put("title", note.title)

    private fun noteHandoff(note: NoteRow) =
        ToolResult("handed_off", "已打开分享面板，请选择小米笔记并完成保存。", noteData(note))

    private suspend fun readSelectedText(id: String, attachments: Set<String>): ToolResult = withContext(Dispatchers.IO) {
        require(id in attachments && runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) {
            "请在本次任务中选择该文本。"
        }
        val file = File(File(app.filesDir, "selected-text"), id)
        check(file.isFile && file.length() in 1..64_000L) { "找不到已选文本。" }
        val contents = file.readText()
        ToolResult("read", "已读取选中的文本。", JSONObject().put("resourceId", id)
            .put("text", contents.take(28_000)).put("truncated", contents.length > 28_000))
    }

    private suspend fun generate(taskId: String, actionId: String, format: DocumentFormat, args: JSONObject): ToolResult {
        val artifact = documents.generate(actionId, format, Json.parseToJsonElement(args.toString()).jsonObject)
        return recordGenerated(taskId, artifact)
    }

    private suspend fun recordGenerated(taskId: String, artifact: GeneratedArtifact): ToolResult {
        saveArtifact(taskId, artifact)
        return ToolResult("created", "已生成 ${artifact.fileName}。", JSONObject()
            .put("artifactId", artifact.id).put("fileName", artifact.fileName).put("bytes", artifact.bytes))
    }

    private suspend fun saveArtifact(taskId: String, artifact: GeneratedArtifact) = withContext(NonCancellable) {
        if (dao.artifact(artifact.id) == null) {
            dao.saveArtifact(ArtifactRow(
                artifact.id, taskId, artifact.fileName, artifact.mimeType, artifact.bytes, System.currentTimeMillis()
            ))
        }
    }

    private suspend fun editWorkspace(taskId: String, actionId: String, workspaceUri: Uri?, args: JSONObject): ToolResult {
        val uri = requireWorkspace(workspaceUri)
        val documentId = args.getString("documentId")
        val sha256 = args.getString("sha256")
        val oldText = args.getString("oldText")
        val newText = args.getString("newText")
        val result = try {
            val inspected = workspace.inspectEdit(uri, documentId, sha256, oldText, newText, actionId)
            if (!inspected.changed) return ToolResult("read", "文件内容已经符合要求。")
            if (inspected.alreadyApplied) inspected else {
                if (!confirmWorkspaceEdit(FlairWorkspaceEdit(inspected.relativePath, oldText, newText))) {
                    return ToolResult("cancelled", "已取消修改工作区文件。")
                }
                workspace.editText(requireWorkspace(uri), documentId, sha256, oldText, newText, actionId,
                    expectedRelativePath = inspected.relativePath)
            }
        } catch (failure: WorkspaceEditFailure) {
            saveArtifact(taskId, failure.backup)
            return ToolResult("failed", failure.message.orEmpty(),
                JSONObject().put("backupArtifactId", failure.backup.id))
        }
        result.backup?.let { saveArtifact(taskId, it) }
        return ToolResult("updated", "已修改 ${result.relativePath}，原文备份已保存到文件页。", JSONObject()
            .put("fileName", result.name).put("path", result.relativePath).put("sha256", result.sha256).put("bytes", result.bytes)
            .put("backupArtifactId", result.backup?.id))
    }

    private suspend fun lookupArtifact(id: String): GeneratedArtifact =
        dao.artifact(id)?.let { GeneratedArtifact(it.id, it.name, it.mimeType, it.bytes) } ?: error("找不到该文件。")

    private suspend fun createReminder(actionId: String, args: JSONObject): ToolResult {
        val zone = ZoneId.of(args.optString("zoneId", ZoneId.systemDefault().id))
        val starts = resolveTime(args.getString("startsAt"), zone)
        val ends = starts.plusSeconds(args.optLong("durationMinutes", 30) * 60)
        val title = args.getString("title")
        val description = args.optString("description")
        val minutesBefore = args.getInt("minutesBefore")
        val permitted = requestCalendarPermission()
        if (permitted) {
            val writable = calendar.writableCalendars()
            val target = writable.firstOrNull { it.id == settings.defaultCalendarId }
                ?: writable.singleOrNull()
            if (target != null) {
                if (settings.defaultCalendarId != target.id) settings.defaultCalendarId = target.id
                val entry = calendar.create(actionId, target.id, title, description, starts, ends, zone, minutesBefore)
                withContext(NonCancellable) { dao.saveCalendarEntry(entry.row()) }
                return reminderResult(entry, "已创建", "created")
            }
            if (writable.isNotEmpty()) return ToolResult("needs_user_action", "请在设置中选择默认日历，再继续此任务。",
                JSONObject().put("retryAfterUserAction", true))
        }
        val intent = calendar.insertIntent(title, description, starts, ends)
        return if (launch(intent)) {
            ToolResult("handed_off", "已打开预填的日历页面。请确认提醒时间并保存。")
        } else ToolResult("unsupported", "未获得可写日历，也没有可用的日历编辑入口。")
    }

    private suspend fun listReminders(): ToolResult {
        val stored = dao.activeCalendarEntries()
        val rows = JSONArray()
        for (row in stored) {
            val entry = if (calendar.canRead()) calendar.find(row.entry()) ?: continue else row.entry()
            rows.put(reminderData(entry))
        }
        val source = if (calendar.canRead()) "已读取 Carb 创建的日历提醒。" else "已读取本地记录，系统日历状态待核对。"
        return ToolResult("read", source, JSONObject().put("reminders", rows))
    }

    private suspend fun updateReminder(args: JSONObject): ToolResult {
        val saved = dao.calendarEntry(args.getString("reminderId")) ?: error("找不到该 Carb 提醒。")
        require(!saved.cancelled) { "该提醒已取消。" }
        if (!requestCalendarPermission()) return waitForPermission()
        val entry = calendar.find(saved.entry()) ?: saved.entry()
        val zone = ZoneId.of(args.optString("zoneId", entry.zone.id))
        val starts = if (args.has("startsAt")) resolveTime(args.getString("startsAt"), zone)
            else if (zone != entry.zone) resolveTime(entry.startsAt.atZone(entry.zone).toLocalDateTime().toString(), zone)
            else entry.startsAt
        val duration = if (args.has("durationMinutes")) Duration.ofMinutes(args.getLong("durationMinutes"))
            else Duration.between(entry.startsAt, entry.endsAt)
        val updated = calendar.update(entry, args.optString("title", entry.title),
            args.optString("description", entry.description), starts, starts.plus(duration), zone,
            args.optInt("minutesBefore", entry.minutesBefore))
        withContext(NonCancellable) { dao.saveCalendarEntry(updated.row()) }
        return reminderResult(updated, "已修改", "updated")
    }

    private suspend fun cancelReminder(id: String): ToolResult {
        val saved = dao.calendarEntry(id) ?: error("找不到该 Carb 提醒。")
        if (saved.cancelled) return ToolResult("cancelled", "这条提醒已经取消。")
        if (!requestCalendarPermission()) return waitForPermission()
        val deleted = calendar.cancel(saved.entry())
        if (!deleted) {
            return ToolResult("failed", "无法核实这条日历事件已删除，请在系统日历中检查。")
        }
        withContext(NonCancellable) { dao.saveCalendarEntry(saved.copy(cancelled = true)) }
        return ToolResult("cancelled", "已取消日历提醒「${saved.title}」。")
    }

    private suspend fun requestCalendarPermission(): Boolean {
        if (!hasCalendarPermission(app)) screen(ScreenRequest.CalendarPermission)
        return hasCalendarPermission(app)
    }

    private fun waitForPermission() = ToolResult("needs_user_action", "请在系统设置中允许 Carb 访问日历，再继续此任务。",
        JSONObject().put("retryAfterUserAction", true))

    private suspend fun launch(intent: android.content.Intent): Boolean = screen(ScreenRequest.Launch(intent)) == true

    private fun resolveTime(value: String, zone: ZoneId): Instant {
        val local = LocalDateTime.parse(value)
        val offsets = zone.rules.getValidOffsets(local)
        require(offsets.size == 1) { "该时间处于时区切换区间，请指定另一个时间。" }
        return local.toInstant(offsets.single())
    }

    private fun reminderResult(entry: CalendarEntry, verb: String, status: String): ToolResult {
        val formatted = entry.startsAt.atZone(entry.zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        val lead = if (entry.minutesBefore == 0) "准点提醒" else "提前 ${entry.minutesBefore} 分钟提醒"
        return ToolResult(status, "$verb「${entry.title}」 · $formatted ${entry.zone.id} · $lead。", reminderData(entry))
    }

    private fun reminderData(entry: CalendarEntry) = JSONObject()
        .put("reminderId", entry.operationId).put("title", entry.title)
        .put("startsAt", entry.startsAt.atZone(entry.zone).toLocalDateTime().toString())
        .put("zoneId", entry.zone.id).put("minutesBefore", entry.minutesBefore)

    private fun CalendarEntry.row() = CalendarRow(operationId, calendarId, eventId, reminderId, title, description,
        startsAt.toEpochMilli(), endsAt.toEpochMilli(), zone.id, minutesBefore)

    private fun CalendarRow.entry() = CalendarEntry(operationId, calendarId, eventId, reminderId, title, description,
        Instant.ofEpochMilli(startMillis), Instant.ofEpochMilli(endMillis), ZoneId.of(zoneId), minutesBefore)

    private companion object {
        val DURABLE = setOf("created", "updated", "cancelled", "exported", "opened", "handed_off")
    }
}

internal fun deviceCheckCall(kind: String, imageId: String? = null): ToolCall {
    val tool = when (kind) {
        "docx", "xlsx", "pdf" -> "generate_$kind"
        "pptx" -> "generate_pptx"
        "note" -> "handoff_note"
        "calendar" -> "create_calendar_reminder"
        else -> error("未知的检查类型。")
    }
    val args = when (kind) {
        "docx", "pdf" -> JSONObject("""
            {"title":"Carb 中文文件测试","template":"report","sections":[
              {"heading":"验收内容","paragraphs":["在手机上生成可打开的文件，检查标题和正文的中文排版。"],
               "table":{"headers":["项目","验收方法"],"rows":[["中文段落","检查换行"],["表格","检查内容与列宽"]]}}
            ]}
        """.trimIndent())
        "xlsx" -> JSONObject("""
            {"title":"Carb 中文表格测试","sheets":[
              {"name":"示例","headers":["项目","数量","已验证"],"rows":[["中文数据",12,true],["另一个项目",7,false]]}
            ]}
        """.trimIndent())
        "pptx" -> {
            val slides = JSONArray("""
                [
                  {"layout":"cover","title":"Carb 演示文稿测试","subtitle":"验证中文和可编辑文字"},
                  {"layout":"two-column","title":"检查版面","bullets":["中文标题","左栏内容"],"rightBullets":["右栏内容","在办公软件中编辑"]}
                ]
            """.trimIndent())
            if (imageId != null) slides.put(JSONObject().put("layout", "image").put("title", "检查图片比例")
                .put("imageId", imageId).put("bullets", JSONArray(listOf("图片应完整显示"))))
            slides.put(JSONObject().put("layout", "summary").put("title", "验收结果")
                .put("bullets", JSONArray(listOf("打开成功", "中文无溢出", "内容可以编辑"))))
            JSONObject().put("title", "Carb 演示文稿测试").put("template", "tech-blue").put("slides", slides)
        }
        "note" -> JSONObject().put("title", "Carb 笔记测试").put("body", "这是一份来自 Carb 的笔记草稿。")
            .put("kind", "note")
        else -> {
            val zone = ZoneId.systemDefault()
            val start = LocalDateTime.now(zone).plusMinutes(3).withSecond(0).withNano(0)
            JSONObject().put("title", "Carb 锁屏提醒测试").put("description", "锁屏后检查系统日历通知。")
                .put("startsAt", start.toString()).put("zoneId", zone.id).put("minutesBefore", 0).put("durationMinutes", 10)
        }
    }
    return ToolCall(tool, args, "device-check")
}
