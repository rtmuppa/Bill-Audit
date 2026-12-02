package ca.billaudit.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import ca.billaudit.core.AuditReport
import ca.billaudit.core.Money
import ca.billaudit.core.Severity
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Writes the month-end audit as a US-Letter PDF (the paper size used in Canada). */
object ReportPdf {
    private const val PAGE_W = 612
    private const val PAGE_H = 792
    private const val MARGIN = 48f
    private const val CONTENT_W = PAGE_W - 2 * MARGIN

    private val monthFmt = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.CANADA)
    private val dayFmt = DateTimeFormatter.ofPattern("MMM d", Locale.CANADA)

    fun write(context: Context, report: AuditReport): File {
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        val file = File(dir, "Bill-Audit-${report.month}.pdf")
        val doc = PdfDocument()
        Writer(doc, "Bill audit · ${report.month.format(monthFmt)}").apply {
            render(report)
            finish()
        }
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
        return file
    }

    private fun Writer.render(r: AuditReport) {
        title("Monthly Bill Audit")
        subtitle("${r.month.format(monthFmt)} · all amounts in CAD · generated ${LocalDate.now()}")
        space(10f)

        // Overview tiles
        val change = r.changePct?.let { (if (it >= 0) "+" else "") + "%.0f%%".format(it) + " vs last month" } ?: "no data for last month"
        tiles(
            listOf(
                "Total spent" to Money.format(r.totalCents),
                "Bills" to "${r.receiptCount}  (${r.itemCount} items)",
                "Sales tax paid" to Money.format(r.taxCents),
                "Daily average" to Money.format(r.dailyAverageCents),
            ),
        )
        small(change + (r.busiestDay?.let { " · highest day ${it.first.format(dayFmt)} (${Money.format(it.second)})" } ?: ""))
        space(14f)

        heading("Spending by category")
        val max = r.categories.maxOfOrNull { it.amountCents }?.coerceAtLeast(1) ?: 1
        tableHeader(listOf("Category" to 0f, "Amount" to 250f, "Share" to 315f, "Last month" to 400f, "Budget" to CONTENT_W))
        r.categories.forEach { line ->
            ensure(30f)
            val budget = line.category.budgetCents?.let { b ->
                if (line.overBudgetCents != null) "over by ${Money.format(line.overBudgetCents!!)}" else "${Money.format(b - line.amountCents)} left"
            } ?: "—"
            val prev = if (line.previousCents > 0) Money.format(line.previousCents) + (line.changePct?.let { " (" + (if (it >= 0) "+" else "") + "%.0f%%)".format(it) } ?: "") else "—"
            row(
                listOf(line.category.name to 0f, Money.format(line.amountCents) to 250f, "%.0f%%".format(line.sharePct) to 315f, prev to 400f, budget to CONTENT_W),
                dot = line.category.color.toInt(),
                alert = line.overBudgetCents != null,
            )
            bar(line.amountCents.toFloat() / max, line.category.color.toInt())
        }
        small("Category amounts are item prices before tax; sales tax is shown separately above.")
        space(14f)

        heading("Findings")
        if (r.findings.isEmpty()) paragraph("No issues found. Every bill adds up and nothing looks unusual.")
        r.findings.forEach { f ->
            val (label, color) = when (f.severity) {
                Severity.ALERT -> "ALERT" to Color.rgb(198, 40, 40)
                Severity.WARNING -> "CHECK" to Color.rgb(239, 108, 0)
                Severity.INFO -> "NOTE" to Color.rgb(21, 101, 192)
            }
            finding(label, color, f.title, f.detail)
        }
        space(14f)

        if (r.topItems.isNotEmpty()) {
            heading("Largest items")
            tableHeader(listOf("Item" to 0f, "Store" to 260f, "Date" to 390f, "Category" to 440f, "Price" to CONTENT_W))
            r.topItems.forEach { i ->
                row(listOf(i.name to 0f, i.store to 260f, i.date.format(dayFmt) to 390f, i.categoryName to 440f, Money.format(i.priceCents) to CONTENT_W))
            }
            space(14f)
        }

        if (r.stores.isNotEmpty()) {
            heading("Stores")
            tableHeader(listOf("Store" to 0f, "Visits" to 330f, "Total" to CONTENT_W))
            r.stores.forEach { s -> row(listOf(s.store to 0f, s.visits.toString() to 330f, Money.format(s.totalCents) to CONTENT_W)) }
        }
    }

    /** Minimal flowing-layout helper on top of PdfDocument: tracks the cursor and starts new pages. */
    private class Writer(private val doc: PdfDocument, private val footer: String) {
        private var pageNo = 0
        private lateinit var page: PdfDocument.Page
        private lateinit var c: Canvas
        private var y = 0f

        private val ink = Color.rgb(33, 33, 33)
        private val muted = Color.rgb(110, 110, 110)
        private val line = Color.rgb(224, 224, 224)

        private fun paint(size: Float, bold: Boolean = false, color: Int = ink) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color
            typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

        init { newPage() }

        private fun newPage() {
            if (pageNo > 0) closePage()
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            c = page.canvas
            y = MARGIN
        }

        private fun closePage() {
            c.drawText("$footer · page $pageNo", MARGIN, PAGE_H - 24f, paint(8f, color = muted))
            doc.finishPage(page)
        }

        fun finish() = closePage()

        fun ensure(h: Float) { if (y + h > PAGE_H - MARGIN - 20) newPage() }
        fun space(h: Float) { y += h }

        fun title(t: String) { ensure(30f); y += 22f; c.drawText(t, MARGIN, y, paint(22f, true)); y += 6f }
        fun subtitle(t: String) { y += 14f; c.drawText(t, MARGIN, y, paint(10f, color = muted)); y += 4f }
        fun heading(t: String) {
            ensure(40f); y += 16f
            c.drawText(t, MARGIN, y, paint(14f, true)); y += 6f
            c.drawLine(MARGIN, y, MARGIN + CONTENT_W, y, paint(1f, color = line)); y += 4f
        }
        fun small(t: String) { wrap(t, paint(8.5f, color = muted), 11f) }
        fun paragraph(t: String) { wrap(t, paint(10f), 13f) }

        private fun wrap(text: String, p: Paint, lineH: Float, x: Float = MARGIN, width: Float = CONTENT_W) {
            val words = text.split(' ')
            var current = ""
            fun flush() { ensure(lineH); y += lineH; c.drawText(current, x, y, p); current = "" }
            for (w in words) {
                val candidate = if (current.isEmpty()) w else "$current $w"
                if (p.measureText(candidate) > width && current.isNotEmpty()) { flush(); current = w } else current = candidate
            }
            if (current.isNotEmpty()) flush()
        }

        fun tiles(values: List<Pair<String, String>>) {
            ensure(60f)
            val gap = 10f
            val w = (CONTENT_W - gap * (values.size - 1)) / values.size
            values.forEachIndexed { i, (label, value) ->
                val x = MARGIN + i * (w + gap)
                c.drawRoundRect(RectF(x, y, x + w, y + 52f), 6f, 6f, paint(1f, color = Color.rgb(245, 245, 245)))
                c.drawText(label.uppercase(), x + 10f, y + 18f, paint(7.5f, true, muted))
                c.drawText(value, x + 10f, y + 38f, paint(if (value.length > 14) 11f else 14f, true))
            }
            y += 60f
        }

        /** Columns: text to x-offset. The last column is right-aligned at its offset. */
        fun tableHeader(cols: List<Pair<String, Float>>) {
            ensure(24f); y += 14f
            drawCols(cols, paint(8f, true, muted))
            y += 5f
            c.drawLine(MARGIN, y, MARGIN + CONTENT_W, y, paint(1f, color = line))
        }

        fun row(cols: List<Pair<String, Float>>, dot: Int? = null, alert: Boolean = false) {
            ensure(16f); y += 14f
            val p = paint(9.5f)
            val shifted = if (dot != null) {
                c.drawCircle(MARGIN + 4f, y - 3.5f, 3.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dot })
                cols.mapIndexed { i, col -> if (i == 0) col.first to 12f else col }
            } else cols
            drawCols(shifted, p, lastColor = if (alert) Color.rgb(198, 40, 40) else null)
        }

        private fun drawCols(cols: List<Pair<String, Float>>, p: Paint, lastColor: Int? = null) {
            cols.forEachIndexed { i, (text, x) ->
                val isLast = i == cols.lastIndex
                val nextX = cols.getOrNull(i + 1)?.second ?: CONTENT_W
                val maxW = (if (isLast) 120f else nextX - x - 8f).coerceAtLeast(30f)
                val paintFor = if (isLast && lastColor != null) Paint(p).apply { color = lastColor } else p
                val t = ellipsize(text, paintFor, maxW)
                if (isLast) {
                    paintFor.textAlign = Paint.Align.RIGHT
                    c.drawText(t, MARGIN + x, y, paintFor)
                    paintFor.textAlign = Paint.Align.LEFT
                } else c.drawText(t, MARGIN + x, y, paintFor)
            }
        }

        private fun ellipsize(text: String, p: Paint, maxW: Float): String {
            if (p.measureText(text) <= maxW) return text
            var t = text
            while (t.isNotEmpty() && p.measureText("$t…") > maxW) t = t.dropLast(1)
            return "$t…"
        }

        fun bar(fraction: Float, color: Int) {
            y += 4f
            val x = MARGIN + 12f
            val w = 220f
            c.drawRoundRect(RectF(x, y, x + w, y + 4f), 2f, 2f, paint(1f, color = Color.rgb(238, 238, 238)))
            c.drawRoundRect(RectF(x, y, x + w * fraction.coerceIn(0.01f, 1f), y + 4f), 2f, 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
            y += 4f
        }

        fun finding(label: String, color: Int, title: String, detail: String) {
            ensure(40f); y += 16f
            val tag = paint(7.5f, true, Color.WHITE)
            val tw = tag.measureText(label) + 10f
            c.drawRoundRect(RectF(MARGIN, y - 10f, MARGIN + tw, y + 3f), 3f, 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
            c.drawText(label, MARGIN + 5f, y - 1f, tag)
            c.drawText(ellipsize(title, paint(10f, true), CONTENT_W - tw - 8f), MARGIN + tw + 8f, y, paint(10f, true))
            wrap(detail, paint(9f, color = muted), 12f, MARGIN + tw + 8f, CONTENT_W - tw - 8f)
        }
    }
}
