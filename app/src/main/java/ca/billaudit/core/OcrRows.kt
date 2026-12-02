package ca.billaudit.core

/** One line of text as returned by the OCR engine, with its bounding box in image pixels. */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerY: Float get() = (top + bottom) / 2f
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

/**
 * OCR engines return a receipt as separate text blocks: item names in one column and prices in another.
 * This rebuilds the printed rows by grouping lines that sit at the same height, then reading each row
 * left-to-right, e.g. "MILK 2% 4L" + "5.49 H" -> "MILK 2% 4L   5.49 H".
 */
object OcrRows {
    fun group(lines: List<OcrLine>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val sorted = lines.filter { it.text.isNotBlank() }.sortedBy { it.centerY }
        val rows = mutableListOf<MutableList<OcrLine>>()
        for (line in sorted) {
            val row = rows.lastOrNull()
            if (row != null) {
                val rowCenter = row.map { it.centerY }.average().toFloat()
                val rowHeight = row.map { it.height }.average().toFloat()
                val tolerance = 0.55f * minOf(rowHeight, line.height.toFloat())
                if (kotlin.math.abs(line.centerY - rowCenter) <= tolerance) {
                    row.add(line); continue
                }
            }
            rows.add(mutableListOf(line))
        }
        return rows.map { row -> row.sortedBy { it.left }.joinToString("   ") { it.text.trim() } }
    }
}
