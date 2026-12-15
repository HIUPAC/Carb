package com.flair.personal

import com.flair.personal.data.ArtifactRow
import com.flair.personal.documents.DocumentFormat
import kotlin.math.roundToInt

// Files imported through ACTION_SEND have no task ID. Keep them in the external reader.
internal fun ArtifactRow.isGeneratedPdf(): Boolean =
    taskId.isNotBlank() && mimeType == DocumentFormat.PDF.mimeType &&
        name.endsWith(".pdf", ignoreCase = true) && bytes in 1L..32L * 1024 * 1024

internal fun pdfPreviewSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val longest = maxOf(width, height)
    require(longest.toLong() <= 12L * minOf(width, height))
    // At most one page per view, at most 10 MiB for an ARGB bitmap even on a tablet.
    val ratio = 1600.0 / longest
    return (width * ratio).roundToInt() to (height * ratio).roundToInt()
}
