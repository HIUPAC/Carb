package com.flair.personal.agent

import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import com.flair.personal.model.ModelTool
import com.flair.personal.skills.SkillInfo

data class ToolCall(val name: String, val arguments: JSONObject, val id: String)

data class ToolResult(
    val status: String,
    val summary: String,
    val data: JSONObject = JSONObject()
) {
    fun toJson(): JSONObject = JSONObject().put("status", status).put("summary", summary).put("data", data)
}

internal object ToolRegistry {
    private data class Entry(val skill: String?, val tool: ModelTool)

    private val title = string(120)
    private val identifier = string(160)
    private val template = choices("standard", "minimal", "tech-blue", "tech_blue", "report", "journal")
    private val localDateTime = string(32)
    private val zone = string(80)
    private val minutesBefore = integer(0, 10080)
    private val duration = integer(1, 1440)
    private val pageTitle = string(120)
    private val bullets = array(string(180), 6)
    private val table = obj("rows",
        "headers" to array(string(250), 8, 1),
        "rows" to array(array(string(250, 0), 8, 1), 60, 1)
    )
    private val section = obj("",
        "heading" to title,
        "paragraphs" to array(string(1500), 60),
        "bullets" to array(string(600), 60),
        "table" to table
    )
    private val slide = obj("layout,title",
        "layout" to choices("cover", "bullets", "two-column", "image", "summary"),
        "title" to pageTitle,
        "subtitle" to string(280),
        "bullets" to bullets,
        "rightBullets" to bullets,
        "imageId" to identifier
    )
    private val document = obj("title,sections",
        "title" to title, "template" to template, "sections" to array(section, 36, 1)
    )
    private val spreadsheetCell = JSONObject().put("anyOf", JSONArray(listOf(
        string(500, 0), JSONObject().put("type", "number"), JSONObject().put("type", "boolean"),
        JSONObject().put("type", "null")
    )))
    private val sheet = obj("name,rows", "name" to string(31),
        "headers" to array(string(500, 0), 24), "rows" to array(array(spreadsheetCell, 24, 1), 300))
    private val sourceFile = obj("path,text", "path" to string(240), "text" to string(55_000, 0))
    private val workspaceTools = setOf("list_workspace", "read_workspace_text", "save_to_workspace",
        "search_workspace", "edit_workspace_text")
    private val entries = listOf(
        entry(null, "read_skill", "读取已启用 Skill 的正文或文本参考资料，先读 SKILL.md。",
            obj("skillId", "skillId" to string(64), "document" to string(240), "offset" to integer(0, 256000))),
        entry("files", "read_selected_text", "读取用户已授权的文本资料，必须使用用户输入中提供的资源 ID。",
            obj("resourceId", "resourceId" to identifier)),
        entry("coding", "generate_source_file", "生成一个 UTF-8 源文件，如 HTML、CSS、C、Python，返回产物 ID。",
            obj("fileName,text", "fileName" to string(120), "text" to string(55_000, 0))),
        entry("coding", "generate_source_project", "将多份 UTF-8 源文件按相对路径打包为 ZIP，返回产物 ID。",
            obj("name,files", "name" to string(100), "files" to array(sourceFile, 32, 1))),
        entry("docx", "generate_docx", "生成可编辑的 Word 文件，并返回产物 ID。", document),
        entry("xlsx", "generate_xlsx", "根据工作表、表头与数据行生成可编辑的 Excel 文件。",
            obj("title,sheets", "title" to title, "template" to template, "sheets" to array(sheet, 12, 1))),
        entry("pptx", "generate_pptx", "按给定页数生成可编辑 PPT，图片只能引用用户已授权的资源 ID。",
            obj("title,slides", "title" to title, "template" to template, "slides" to array(slide, 30, 1))),
        entry("pdf", "generate_pdf", "根据结构化内容排版并生成 PDF。", document),
        entry("files", "export_file", "用户明确要求另存为时，用产物 ID 打开系统文件保存位置选择器。",
            obj("artifactId", "artifactId" to identifier)),
        entry("files", "open_file", "用户明确要求打开文件时，用产物 ID 打开兼容应用。",
            obj("artifactId", "artifactId" to identifier)),
        entry("files", "list_workspace", "列出工作区根目录，或传入上次返回的子目录 documentId。仅在用户请求处理该目录时使用。",
            obj("", "parentDocumentId" to string(2048))),
        entry("files", "read_workspace_text", "读取指定文本，使用 list_workspace 或 search_workspace 返回的 documentId，可按 nextOffset 继续读取。",
            obj("documentId", "documentId" to string(2048), "offset" to integer(0, 256000))),
        entry("coding", "search_workspace", "搜索工作目录内的源文件和文本，返回文件名、匹配行和 documentId。",
            obj("query", "query" to string(150))),
        entry("coding", "edit_workspace_text", "精确替换工作目录已有文件中的一段唯一匹配的原文。必须先读取文件并传入完整的 sha256，应用会在写入前展示修改。",
            obj("documentId,sha256,oldText,newText", "documentId" to string(2048), "sha256" to string(64),
                "oldText" to string(28_000, 1), "newText" to string(28_000, 0))),
        entry("files", "save_to_workspace", "仅在用户明确要求保存到所选工作目录时，将 Carb 成品另存到该目录。",
            obj("artifactId", "artifactId" to identifier)),
        entry("notes", "handoff_note", "保存笔记或日记草稿并交给系统分享。组合任务把此动作放到最后。",
            obj("title,body,kind", "title" to title, "body" to string(20000), "kind" to choices("note", "diary"))),
        entry("calendar", "create_calendar_reminder", "在用户选定的系统日历中创建日程与提醒。startsAt 为本地 ISO 日期时间，不含偏移。zoneId 为 IANA 时区。minutesBefore 是提前提醒的分钟数，准点为 0。",
            obj("title,startsAt,zoneId,minutesBefore", "title" to title, "description" to string(8000, 0),
                "startsAt" to localDateTime, "zoneId" to zone, "minutesBefore" to minutesBefore, "durationMinutes" to duration)),
        entry("calendar", "update_calendar_reminder", "修改一条由 Carb 创建的提醒，使用真实 reminderId，只传需要变更的字段。",
            obj("reminderId", "reminderId" to identifier, "title" to title, "description" to string(8000, 0),
                "startsAt" to localDateTime, "zoneId" to zone, "minutesBefore" to minutesBefore, "durationMinutes" to duration)),
        entry("calendar", "cancel_calendar_reminder", "取消由 Carb 创建的提醒，使用真实 reminderId。",
            obj("reminderId", "reminderId" to identifier)),
        entry("calendar", "list_calendar_reminders", "查找 Carb 创建的提醒及 reminderId，以便准确修改或取消。",
            obj("")),
        entry("calendar", "set_alarm", "仅在明确要求系统闹钟时使用。days 中 1=周一，7=周日。指定年月日的提醒使用日历。",
            obj("hour,minute", "hour" to integer(0, 23), "minute" to integer(0, 59),
                "label" to title, "days" to array(integer(1, 7), 7, 1)))
    )

    fun tools(skills: List<SkillInfo>, workspaceAvailable: Boolean = false): List<ModelTool> {
        val enabled = skills.filter(SkillInfo::enabled).map(SkillInfo::id).toSet()
        if (enabled.isEmpty()) return emptyList()
        return entries.filter { (it.skill == null || it.skill in enabled) &&
            (workspaceAvailable || it.tool.name !in workspaceTools) }.map(Entry::tool)
    }

    fun validate(tool: ModelTool, input: String): JSONObject {
        require(input.length <= 220_000) { "工具参数超出大小限制。" }
        require(Json.parseToJsonElement(input) is JsonObject) { "工具参数必须是 JSON 对象。" }
        val args = JSONObject(input)
        validateValue(tool.schema, args, "参数")
        if (args.has("startsAt")) LocalDateTime.parse(args.getString("startsAt"))
        if (args.has("zoneId")) ZoneId.of(args.getString("zoneId"))
        if (tool.name == "update_calendar_reminder") {
            require(args.length() > 1) { "请提供需要修改的提醒字段。" }
        }
        if (tool.name == "generate_pptx") {
            val slides = args.getJSONArray("slides")
            for (index in 0 until slides.length()) {
                val item = slides.getJSONObject(index)
                val isImage = item.getString("layout") == "image"
                require(isImage == item.has("imageId")) { "图片页需要用户提供的图片 ID。" }
            }
        }
        return args
    }

    fun priority(tool: String): Int = when (tool) {
        "read_skill", "read_selected_text", "list_calendar_reminders", "list_workspace", "read_workspace_text", "search_workspace" -> 0
        "generate_docx", "generate_xlsx", "generate_pptx", "generate_pdf", "generate_source_file", "generate_source_project" -> 1
        "create_calendar_reminder", "update_calendar_reminder", "cancel_calendar_reminder" -> 2
        "export_file", "open_file", "save_to_workspace", "set_alarm", "edit_workspace_text" -> 3
        "handoff_note" -> 4
        else -> 5
    }

    private fun validateValue(schema: JSONObject, value: Any?, path: String) {
        fun checkType(condition: Boolean) = require(condition) { "$path 的类型、长度或取值不符合要求。" }
        schema.optJSONArray("anyOf")?.let { options ->
            checkType((0 until options.length()).any { index ->
                runCatching { validateValue(options.getJSONObject(index), value, path) }.isSuccess
            })
            return
        }
        when (schema.getString("type")) {
            "object" -> {
                checkType(value is JSONObject)
                val objectValue = value as JSONObject
                val properties = schema.getJSONObject("properties")
                val required = schema.optJSONArray("required") ?: JSONArray()
                for (index in 0 until required.length()) {
                    require(objectValue.has(required.getString(index))) { "$path 缺少 ${required.getString(index)}。" }
                }
                objectValue.keys().forEach { key ->
                    require(properties.has(key)) { "$path 含有未定义的字段。" }
                    validateValue(properties.getJSONObject(key), objectValue.get(key), "$path.$key")
                }
            }
            "array" -> {
                checkType(value is JSONArray)
                val arrayValue = value as JSONArray
                checkType(arrayValue.length() in schema.getInt("minItems")..schema.getInt("maxItems"))
                for (index in 0 until arrayValue.length()) {
                    validateValue(schema.getJSONObject("items"), arrayValue.get(index), "$path[${index + 1}]")
                }
            }
            "string" -> {
                checkType(value is String)
                val text = value as String
                val choices = schema.optJSONArray("enum")
                if (choices != null) {
                    checkType((0 until choices.length()).any { choices.getString(it) == text })
                } else {
                    val min = schema.getInt("minLength")
                    checkType(text.length in min..schema.getInt("maxLength") && (min == 0 || text.isNotBlank()))
                }
            }
            "integer" -> {
                checkType(value is Int || value is Long)
                checkType((value as Number).toLong() in schema.getLong("minimum")..schema.getLong("maximum"))
            }
            "number" -> checkType(value is Number && value.toDouble().isFinite())
            "boolean" -> checkType(value is Boolean)
            "null" -> checkType(value == JSONObject.NULL)
        }
    }

    private fun entry(skill: String?, name: String, description: String, schema: JSONObject): Entry =
        Entry(skill, ModelTool(name, description, schema))

    private fun obj(required: String, vararg fields: Pair<String, JSONObject>): JSONObject {
        val schema = JSONObject().put("type", "object").put("properties", JSONObject(fields.toMap()))
            .put("additionalProperties", false)
        if (required.isNotEmpty()) schema.put("required", JSONArray(required.split(',')))
        return schema
    }

    private fun array(items: JSONObject, max: Int, min: Int = 0): JSONObject =
        JSONObject().put("type", "array").put("items", items).put("minItems", min).put("maxItems", max)

    private fun string(max: Int, min: Int = 1): JSONObject =
        JSONObject().put("type", "string").put("minLength", min).put("maxLength", max)

    private fun choices(vararg values: String): JSONObject =
        JSONObject().put("type", "string").put("enum", JSONArray(values.toList()))

    private fun integer(min: Int, max: Int): JSONObject =
        JSONObject().put("type", "integer").put("minimum", min).put("maximum", max)
}
