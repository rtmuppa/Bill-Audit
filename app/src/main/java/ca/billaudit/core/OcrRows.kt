package ca.billaudit.core

import kotlin.math.abs

/**
 * One line of text as returned by the OCR engine.
 * [left]..[bottom] is the axis-aligned bounding box in image pixels.
 * [slope] is the tilt of the text baseline (dy/dx, from the line's corner points) and [textHeight]
 * the real height of the letters; both are optional but make tilted photos read correctly.
 */
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val slope: Float? = null,
    val textHeight: Float? = null,
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Float get() = textHeight ?: (bottom - top).coerceAtLeast(1).toFloat()
}

/**
 * OCR engines return a receipt as separate pieces: item names in one column and prices in another.
 * This rebuilds the printed rows ("MILK 2% 4L" + "5.49 H" -> "MILK 2% 4L   5.49 H").
 *
 * Photos are rarely perfectly straight: a small tilt moves the price column up or down relative to
 * the names, and after a few rows names get paired with the wrong price (or none). So the tilt is
 * measured from the text itself and removed before rows are matched.
 */
object OcrRows {

    fun group(input: List<OcrLine>): List<String> {
        val lines = input.filter { it.text.isNotBlank() }
        if (lines.isEmpty()) return emptyList()

        val slope = estimateSlope(lines)
        val lineHeight = median(lines.map { it.height })
        val originX = lines.minOf { it.left }.toFloat()
        // Height of each line as if the photo were straight.
        fun straightY(l: OcrLine) = l.centerY - slope * (l.centerX - originX)

        val tolerance = 0.6f * lineHeight
        val rows = mutableListOf<MutableList<OcrLine>>()
        val rowY = mutableListOf<Float>()

        for (line in lines.sortedBy { straightY(it) }) {
            val y = straightY(line)
            // Join the closest recent row that is level with this line and has no text in the same column.
            val target = rows.indices.reversed().take(3).filter { i ->
                abs(rowY[i] - y) <= tolerance && rows[i].none { overlapsHorizontally(it, line) }
            }.minByOrNull { abs(rowY[it] - y) }
            if (target != null) {
                rows[target].add(line)
                rowY[target] = rows[target].map { straightY(it) }.average().toFloat()
            } else {
                rows.add(mutableListOf(line))
                rowY.add(y)
            }
        }
        return rows.indices.sortedBy { rowY[it] }
            .map { i -> rows[i].sortedBy { it.left }.joinToString("   ") { it.text.trim() } }
    }

    /** Median baseline tilt of the longer lines; 0 if unknown. */
    fun estimateSlope(lines: List<OcrLine>): Float {
        val slopes = lines.filter { it.slope != null && it.width >= 3 * it.height }.map { it.slope!! }
            .filter { abs(it) < 0.35f } // ignore anything steeper than ~20°
        return if (slopes.size >= 2) median(slopes) else 0f
    }

    private fun overlapsHorizontally(a: OcrLine, b: OcrLine): Boolean {
        val overlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
        return overlap > 0.3f * minOf(a.width, b.width)
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 1f
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2f
    }
}
