package com.flair.personal

import com.flair.personal.data.ArtifactRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedPdfTest {
    private val pdf = ArtifactRow("id", "task", "文档.pdf", "application/pdf", 256L, 0L)

    @Test
    fun onlyAppGeneratedDocumentsUseTheBuiltInReader() {
        assertTrue(pdf.isGeneratedPdf())
        assertFalse(pdf.copy(taskId = "").isGeneratedPdf())
        assertFalse(pdf.copy(name = "wrong.txt").isGeneratedPdf())
        assertFalse(pdf.copy(mimeType = "text/plain").isGeneratedPdf())
        assertFalse(pdf.copy(bytes = 0L).isGeneratedPdf())
        assertFalse(pdf.copy(bytes = 33L * 1024 * 1024).isGeneratedPdf())
    }

    @Test
    fun boundedPagesKeepTheirAspectRatio() {
        assertEquals(1200 to 1600, pdfPreviewSize(600, 800))
        assertEquals(1600 to 900, pdfPreviewSize(19200, 10800))
        assertEquals(1600 to 1600, pdfPreviewSize(Int.MAX_VALUE, Int.MAX_VALUE))
        assertThrows(IllegalArgumentException::class.java) { pdfPreviewSize(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { pdfPreviewSize(1, Int.MAX_VALUE) }
    }
}
