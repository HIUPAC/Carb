package com.flair.personal.documents

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.graphics.text.LineBreaker
import androidx.core.graphics.withClip
import android.text.StaticLayout
import android.text.TextPaint
import java.io.ByteArrayOutputStream

internal object PdfRenderer {
    fun render(spec: DocumentSpec, checkActive: () -> Unit): ByteArray {
        val document = PdfDocument()
        val pages = PageWriter(document, spec.template)
        try {
            pages.text(spec.title, pages.title, after = 18)
            spec.sections.forEach { section ->
                checkActive()
                if (section.heading.isNotBlank()) {
                    pages.reserve(66)
                    pages.text(section.heading, pages.heading, before = 10, after = 7)
                }
                section.paragraphs.forEach { pages.text(it, pages.body, after = 8) }
                section.bullets.forEach { pages.text("•  $it", pages.body, indent = 12, after = 4) }
                section.table?.let(pages::table)
            }
            checkActive()
            pages.finish()
            return ByteArrayOutputStream().use { output ->
                document.writeTo(output)
                output.toByteArray()
            }
        } finally {
            try {
                pages.finish()
            } finally {
                document.close()
            }
        }
    }

    private class PageWriter(private val document: PdfDocument, template: String) {
        private val accent = when (template) {
            "minimal" -> Color.rgb(45, 53, 65)
            "report" -> Color.rgb(16, 104, 91)
            "journal" -> Color.rgb(119, 76, 104)
            else -> Color.rgb(40, 77, 153)
        }
        val title = textPaint(26f, accent, Typeface.BOLD)
        val heading = textPaint(16f, accent, Typeface.BOLD)
        val body = textPaint(11f, Color.rgb(28, 35, 49), Typeface.NORMAL)
        private val tableBody = textPaint(10f, body.color, Typeface.NORMAL)
        private val tableHeader = textPaint(10f, accent, Typeface.BOLD)
        private val footer = textPaint(9f, Color.rgb(97, 110, 126), Typeface.NORMAL)
        private val fills = Paint(Paint.ANTI_ALIAS_FLAG)
        private var number = 1
        private var currentPage: PdfDocument.Page? = newPage()
        private val page get() = checkNotNull(currentPage)
        private var cursor = TOP

        fun reserve(height: Int) {
            if (cursor + height > BOTTOM) nextPage()
        }

        fun text(value: String, paint: TextPaint, indent: Int = 0, before: Int = 0, after: Int = 0) {
            if (value.isBlank()) return
            val layout = layout(value, paint, CONTENT_WIDTH - indent)
            cursor += before
            var first = 0
            while (first < layout.lineCount) {
                val firstLineHeight = layout.getLineBottom(first) - layout.getLineTop(first)
                reserve(firstLineHeight)
                val top = layout.getLineTop(first)
                var end = first + 1
                while (end < layout.lineCount && cursor + layout.getLineBottom(end) - top <= BOTTOM) end++
                val height = layout.getLineBottom(end - 1) - top
                draw(page.canvas, layout, LEFT + indent, cursor, top, height)
                cursor += height
                first = end
            }
            cursor += after
        }

        fun table(table: TableSpec) {
            val columns = table.rows.first().size
            val columnWidth = CONTENT_WIDTH / columns
            val contentWidth = columnWidth - CELL_PADDING * 2
            val rowLayout: (List<String>, TextPaint) -> List<StaticLayout> = { cells, paint ->
                cells.map { layout(it, paint, contentWidth) }
            }
            val headers = table.headers.takeIf { it.isNotEmpty() }?.let { rowLayout(it, tableHeader) }
            val headerHeight = headers?.let(::rowHeight) ?: 0
            require(headerHeight + 30 <= BOTTOM - TOP) { "PDF 表头过长，请缩短表头文字" }
            cursor += 5
            reserve(headerHeight + 30)
            if (headers != null) drawRow(headers, columnWidth, 0, headerHeight, true, false)

            table.rows.forEachIndexed { index, row ->
                val layouts = rowLayout(row, tableBody)
                val longest = layouts.maxOf(StaticLayout::getLineCount)
                var line = 0
                while (line < longest) {
                    if (cursor + rowContentHeight(layouts, line, 1) + CELL_PADDING * 2 > BOTTOM) {
                        nextPage()
                        if (headers != null) drawRow(headers, columnWidth, 0, headerHeight, true, false)
                    }
                    val available = BOTTOM - cursor - CELL_PADDING * 2
                    var count = 1
                    while (line + count < longest && rowContentHeight(layouts, line, count + 1) <= available) count++
                    val height = rowContentHeight(layouts, line, count) + CELL_PADDING * 2
                    drawRow(layouts, columnWidth, line, height, false, index % 2 == 0, count)
                    line += count
                }
            }
            cursor += 9
        }

        fun finish() {
            val finished = currentPage ?: return
            val canvas = finished.canvas
            fills.color = Color.rgb(220, 226, 236)
            canvas.drawRect(LEFT.toFloat(), 794f, (WIDTH - LEFT).toFloat(), 795f, fills)
            canvas.drawText("Carb", LEFT.toFloat(), 811f, footer)
            val label = number.toString()
            canvas.drawText(label, WIDTH - LEFT - footer.measureText(label), 811f, footer)
            document.finishPage(finished)
            currentPage = null
        }

        private fun drawRow(
            layouts: List<StaticLayout>,
            columnWidth: Int,
            line: Int,
            height: Int,
            header: Boolean,
            striped: Boolean,
            count: Int = Int.MAX_VALUE
        ) {
            val canvas = page.canvas
            fills.color = when {
                header -> Color.rgb(229, 237, 251)
                striped -> Color.rgb(244, 247, 251)
                else -> Color.WHITE
            }
            val right = LEFT + columnWidth * layouts.size
            canvas.drawRect(LEFT.toFloat(), cursor.toFloat(), right.toFloat(), (cursor + height).toFloat(), fills)
            layouts.forEachIndexed { column, layout ->
                if (line < layout.lineCount) {
                    val lastLine = line + minOf(count, layout.lineCount - line) - 1
                    val top = layout.getLineTop(line)
                    val contentHeight = layout.getLineBottom(lastLine) - top
                    val cellX = LEFT + columnWidth * column + CELL_PADDING
                    draw(canvas, layout, cellX, cursor + CELL_PADDING, top, minOf(contentHeight, height - CELL_PADDING * 2))
                }
            }
            fills.color = Color.rgb(222, 229, 239)
            canvas.drawRect(LEFT.toFloat(), (cursor + height - 1).toFloat(), right.toFloat(), (cursor + height).toFloat(), fills)
            cursor += height
        }

        private fun rowHeight(layouts: List<StaticLayout>) = layouts.maxOf(StaticLayout::getHeight) + CELL_PADDING * 2

        private fun rowContentHeight(layouts: List<StaticLayout>, line: Int, count: Int): Int =
            layouts.maxOf { layout ->
                if (line < layout.lineCount) {
                    layout.getLineBottom(minOf(line + count, layout.lineCount) - 1) - layout.getLineTop(line)
                } else {
                    0
                }
            }

        private fun nextPage() {
            finish()
            number++
            check(number <= 150) { "PDF 超过 150 页，请缩短内容" }
            currentPage = newPage()
            cursor = TOP
        }

        private fun newPage(): PdfDocument.Page = document.startPage(
            PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, number).create()
        ).also {
            fills.color = accent
            it.canvas.drawRect(LEFT.toFloat(), 39f, (LEFT + 42).toFloat(), 42f, fills)
        }
    }

    private fun draw(canvas: Canvas, layout: StaticLayout, x: Int, y: Int, top: Int, height: Int) {
        canvas.withClip(x, y, x + layout.width, y + height) {
            translate(x.toFloat(), (y - top).toFloat())
            layout.draw(this)
        }
    }

    private fun layout(value: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.24f)
            .apply {
                if (Build.VERSION.SDK_INT >= 29) setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
                if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true)
            }
            .build()

    private fun textPaint(size: Float, tint: Int, style: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = tint
        typeface = Typeface.create("sans-serif", style)
    }

    private const val WIDTH = 595
    private const val HEIGHT = 842
    private const val LEFT = 46
    private const val TOP = 61
    private const val BOTTOM = 779
    private const val CONTENT_WIDTH = WIDTH - LEFT * 2
    private const val CELL_PADDING = 5
}
