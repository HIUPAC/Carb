package com.flair.personal.documents

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

internal data class DocumentSpec(
    val title: String,
    val template: String,
    val sections: List<DocumentSection> = emptyList(),
    val slides: List<SlideSpec> = emptyList(),
    val sheets: List<SheetSpec> = emptyList()
) {
    fun payload(image: (String) -> RendererImage): JsonObject = buildJsonObject {
        put("title", title)
        put("template", template)
        put("sections", buildJsonArray {
            sections.forEach { section ->
                add(buildJsonObject {
                    put("heading", section.heading)
                    put("paragraphs", section.paragraphs.asJson())
                    put("bullets", section.bullets.asJson())
                    section.table?.let { table ->
                        put("table", buildJsonObject {
                            put("headers", table.headers.asJson())
                            put("rows", JsonArray(table.rows.map { it.asJson() }))
                        })
                    }
                })
            }
        })
        put("slides", buildJsonArray {
            val images = mutableMapOf<String, RendererImage>()
            slides.forEach { slide ->
                add(buildJsonObject {
                    put("layout", slide.layout)
                    put("title", slide.title)
                    put("subtitle", slide.subtitle)
                    put("bullets", slide.bullets.asJson())
                    put("rightBullets", slide.rightBullets.asJson())
                    slide.imageId?.let { id ->
                        val source = images.getOrPut(id) { image(id) }
                        put("imageData", source.data)
                        put("imageWidth", source.width)
                        put("imageHeight", source.height)
                    }
                })
            }
        })
        put("sheets", buildJsonArray {
            sheets.forEach { sheet ->
                add(buildJsonObject {
                    put("name", sheet.name)
                    put("headers", sheet.headers.asJson())
                    put("rows", JsonArray(sheet.rows.map(::JsonArray)))
                })
            }
        })
    }

    companion object {
        private val layouts = setOf("cover", "bullets", "two-column", "image", "summary")
        private val templates = setOf("standard", "minimal", "tech-blue", "report", "journal")

        fun parse(format: DocumentFormat, args: JsonObject): DocumentSpec {
            val title = args.text("title", 120, required = true)
            val template = args.text("template", 40).ifBlank { "standard" }.replace('_', '-')
            require(template in templates) { "未找到模板 $template" }
            return when (format) {
                DocumentFormat.PPTX -> {
                    val slides = args.list("slides", 30, required = true).map { parseSlide(it.asObject()) }
                    require(slides.count { it.imageId != null } <= 4) { "一份演示文稿最多添加 4 张图片" }
                    DocumentSpec(title, template, slides = slides)
                }
                DocumentFormat.XLSX -> {
                    val sheets = args.list("sheets", 12, required = true).map { parseSheet(it.asObject()) }
                    require(sheets.map { it.name.lowercase(Locale.ROOT) }.distinct().size == sheets.size) {
                        "工作表名称不能重复"
                    }
                    val cellCount = sheets.sumOf { sheet -> sheet.rows.sumOf { it.size } }
                    require(cellCount <= 20_000) { "工作簿最多包含 20,000 个数据单元格" }
                    DocumentSpec(title, template, sheets = sheets)
                }
                DocumentFormat.DOCX, DocumentFormat.PDF -> {
                    val sections = args.list("sections", 36, required = true).map { parseSection(it.asObject()) }
                    DocumentSpec(title, template, sections = sections)
                }
            }
        }

        private fun parseSheet(sheet: JsonObject): SheetSpec {
            val name = sheet.text("name", 31, required = true)
            require(name.none { it in "[]:*?/\\" || it < ' ' } &&
                !name.startsWith("'") && !name.endsWith("'") && !name.equals("History", ignoreCase = true)) {
                "工作表名称包含 Excel 不支持的字符或保留名称"
            }
            val headers = sheet.list("headers", 24).map { it.asText("列标题", 500) }
            require(sheet.containsKey("rows")) { "工作表缺少数据行" }
            val rows = sheet.list("rows", 300).map { row ->
                val cells = row as? JsonArray ?: throw IllegalArgumentException("工作表的每行必须是数组")
                require(cells.size in 1..24) { "工作表需要 1 至 24 列" }
                cells.map(::parseCell)
            }
            require(headers.isEmpty() || rows.all { it.size <= headers.size }) {
                "存在超出列标题范围的数据"
            }
            require(headers.isNotEmpty() || rows.isNotEmpty()) { "工作表需要表头或数据" }
            return SheetSpec(name, headers, rows)
        }

        private fun parseCell(cell: JsonElement): JsonElement {
            if (cell == JsonNull) return cell
            require(cell is JsonPrimitive) { "单元格仅接受文本、数字、布尔值或空值" }
            if (cell.isString) {
                val value = cell.content
                validateText(value, "工作表单元格", 500)
                return cell
            }
            require(cell.booleanOrNull != null || cell.doubleOrNull?.isFinite() == true) { "单元格数值无效" }
            return cell
        }

        private fun parseSection(section: JsonObject): DocumentSection {
            val heading = section.text("heading", 120)
            val paragraphs = section.strings("paragraphs", 60, 1500)
            val bullets = section.strings("bullets", 60, 600)
            val table = section["table"]?.asObject()?.let { source ->
                val headers = source.strings("headers", 8, 250)
                val rows = source.list("rows", 60, required = true).map { row ->
                    val cells = row as? JsonArray ?: throw IllegalArgumentException("表格的每行必须是数组")
                    require(cells.size in 1..8) { "表格需要 1 至 8 列" }
                    cells.map { it.asText("表格单元格", 250) }
                }
                val width = rows.first().size
                require(rows.all { it.size == width } && (headers.isEmpty() || headers.size == width)) {
                    "表格的标题和每行需保持相同列数"
                }
                TableSpec(headers, rows)
            }
            require(heading.isNotEmpty() || paragraphs.isNotEmpty() || bullets.isNotEmpty() || table != null) {
                "文档包含空章节"
            }
            return DocumentSection(heading, paragraphs, bullets, table)
        }

        private fun parseSlide(slide: JsonObject): SlideSpec {
            val layout = slide.text("layout", 24, required = true)
            require(layout in layouts) { "未找到幻灯片布局 $layout" }
            val title = slide.text("title", 120, required = true)
            val subtitle = slide.text("subtitle", 280)
            val bullets = slide.strings("bullets", 6, 180)
            val rightBullets = slide.strings("rightBullets", 6, 180)
            val imageId = slide.text("imageId", 160).ifBlank { null }
            require(layout != "image" || imageId != null) { "图文布局需要从系统选择图片" }
            require(layout == "image" || imageId == null) { "请用 image 布局放置图片" }
            require(layout == "two-column" || rightBullets.isEmpty()) { "请用 two-column 布局放置右栏" }
            return SlideSpec(layout, title, subtitle, bullets, rightBullets, imageId)
        }

        private fun JsonElement.asObject(): JsonObject = this as? JsonObject
            ?: throw IllegalArgumentException("文档内容必须为结构化对象")

        private fun JsonObject.text(field: String, maxLength: Int, required: Boolean = false): String {
            val value = this[field]?.asText(field, maxLength).orEmpty()
            require(!required || value.isNotBlank()) { "$field 不能为空" }
            return value
        }

        private fun JsonObject.list(field: String, maxItems: Int, required: Boolean = false): List<JsonElement> {
            val items = this[field]?.let { it as? JsonArray ?: throw IllegalArgumentException("$field 必须是数组") }
                ?: emptyList()
            require(items.size <= maxItems && (!required || items.isNotEmpty())) { "$field 数量无效" }
            return items
        }

        private fun JsonObject.strings(field: String, maxItems: Int, maxLength: Int): List<String> =
            list(field, maxItems).map { it.asText(field, maxLength) }.filter(String::isNotBlank)

        private fun JsonElement.asText(field: String, maxLength: Int): String {
            val item = this as? JsonPrimitive
            require(item != null && item.isString) { "$field 必须是文本" }
            val value = item.content.trim()
            validateText(value, field, maxLength)
            return value
        }

        private fun validateText(value: String, field: String, maxLength: Int) {
            require(value.length <= maxLength) { "$field 超过 $maxLength 字长度限制" }
            require(value.none { it < ' ' && it != '\n' && it != '\r' && it != '\t' }) { "$field 包含控制字符" }
        }
    }
}

internal data class DocumentSection(val heading: String, val paragraphs: List<String>, val bullets: List<String>, val table: TableSpec?)
internal data class TableSpec(val headers: List<String>, val rows: List<List<String>>)
internal data class SheetSpec(val name: String, val headers: List<String>, val rows: List<List<JsonElement>>)
internal data class SlideSpec(
    val layout: String,
    val title: String,
    val subtitle: String,
    val bullets: List<String>,
    val rightBullets: List<String>,
    val imageId: String?
)

private fun List<String>.asJson(): JsonArray = JsonArray(map { JsonPrimitive(it) })
