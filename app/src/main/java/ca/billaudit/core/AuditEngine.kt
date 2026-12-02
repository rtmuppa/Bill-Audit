package ca.billaudit.core

import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

data class AuditCategory(val id: Long, val name: String, val color: Long, val budgetCents: Long?, val isOther: Boolean = false)
data class AuditItem(val name: String, val receiptText: String, val priceCents: Long, val categoryId: Long)
data class AuditReceipt(
    val id: Long,
    val store: String,
    val date: LocalDate,
    val subtotalCents: Long?,
    val taxCents: Long?,
    val totalCents: Long,
    val items: List<AuditItem>,
)

data class CategoryLine(
    val category: AuditCategory,
    val amountCents: Long,
    val sharePct: Double,
    val previousCents: Long,
    val changePct: Double?,
    val itemCount: Int,
) {
    val overBudgetCents: Long? get() = category.budgetCents?.let { amountCents - it }?.takeIf { it > 0 }
}

enum class Severity { ALERT, WARNING, INFO }
data class Finding(val severity: Severity, val title: String, val detail: String)
data class RankedItem(val name: String, val store: String, val date: LocalDate, val priceCents: Long, val categoryName: String)
data class StoreTotal(val store: String, val visits: Int, val totalCents: Long)

data class AuditReport(
    val month: YearMonth,
    val totalCents: Long,
    val itemsCents: Long,
    val taxCents: Long,
    val receiptCount: Int,
    val itemCount: Int,
    val dailyAverageCents: Long,
    val previousTotalCents: Long,
    val categories: List<CategoryLine>,
    val topItems: List<RankedItem>,
    val stores: List<StoreTotal>,
    val busiestDay: Pair<LocalDate, Long>?,
    val findings: List<Finding>,
) {
    val changePct: Double? get() = if (previousTotalCents > 0) (totalCents - previousTotalCents) * 100.0 / previousTotalCents else null
}

/**
 * Builds the month-end audit: where the money went, how it compares with last month and the budgets,
 * and anything that looks wrong (duplicate bills, bills that don't add up, price increases, odd tax).
 */
object AuditEngine {

    fun build(
        month: YearMonth,
        receipts: List<AuditReceipt>,
        previousMonth: List<AuditReceipt>,
        history: List<AuditReceipt>,
        categories: List<AuditCategory>,
        today: LocalDate = LocalDate.now(),
    ): AuditReport {
        val catById = categories.associateBy { it.id }
        val other = categories.firstOrNull { it.isOther }
        fun catName(id: Long) = catById[id]?.name ?: other?.name ?: "Other"

        val items = receipts.flatMap { r -> r.items.map { r to it } }
        val itemsCents = items.sumOf { it.second.priceCents }
        val taxCents = receipts.sumOf { it.taxCents ?: 0 }
        val totalCents = receipts.sumOf { it.totalCents }
        val previousTotal = previousMonth.sumOf { it.totalCents }

        val byCat = items.groupBy { it.second.categoryId }
        val prevByCat = previousMonth.flatMap { it.items }.groupBy { it.categoryId }.mapValues { e -> e.value.sumOf { it.priceCents } }
        val categoryLines = categories.map { c ->
            val list = byCat[c.id].orEmpty()
            val amount = list.sumOf { it.second.priceCents }
            val prev = prevByCat[c.id] ?: 0
            CategoryLine(
                category = c,
                amountCents = amount,
                sharePct = Money.percent(amount, itemsCents),
                previousCents = prev,
                changePct = if (prev > 0) (amount - prev) * 100.0 / prev else null,
                itemCount = list.size,
            )
        }.filter { it.amountCents != 0L || it.previousCents != 0L || it.category.budgetCents != null }
            .sortedByDescending { it.amountCents }

        val daysCounted = if (month == YearMonth.from(today)) today.dayOfMonth else month.lengthOfMonth()
        val byDay = receipts.groupBy { it.date }.mapValues { e -> e.value.sumOf { it.totalCents } }

        val report = AuditReport(
            month = month,
            totalCents = totalCents,
            itemsCents = itemsCents,
            taxCents = taxCents,
            receiptCount = receipts.size,
            itemCount = items.size,
            dailyAverageCents = if (daysCounted > 0) totalCents / daysCounted else 0,
            previousTotalCents = previousTotal,
            categories = categoryLines,
            topItems = items.sortedByDescending { it.second.priceCents }.take(10).map { (r, i) ->
                RankedItem(i.name, r.store, r.date, i.priceCents, catName(i.categoryId))
            },
            stores = receipts.groupBy { storeKey(it.store) }.map { (_, rs) ->
                StoreTotal(rs.first().store, rs.size, rs.sumOf { it.totalCents })
            }.sortedByDescending { it.totalCents },
            busiestDay = byDay.maxByOrNull { it.value }?.toPair(),
            findings = emptyList(),
        )
        return report.copy(findings = findings(report, receipts, history, other?.id))
    }

    private fun storeKey(s: String) = Categorizer.normalize(s).replace(Regex("""\s*\d+$"""), "")

    private fun findings(report: AuditReport, receipts: List<AuditReceipt>, history: List<AuditReceipt>, otherId: Long?): List<Finding> {
        val out = mutableListOf<Finding>()

        // 1. Same store, same day, same total -> probably scanned twice (or charged twice).
        receipts.groupBy { Triple(storeKey(it.store), it.date, it.totalCents) }.values.filter { it.size > 1 }.forEach { dup ->
            val r = dup.first()
            out += Finding(
                Severity.ALERT, "Possible duplicate bill",
                "${dup.size} bills from ${r.store} on ${r.date} for ${Money.format(r.totalCents)}. Delete the extra copy if it was scanned twice, or check your statement for a double charge.",
            )
        }

        // 2. Items don't add up to the bill -> an item was missed or misread.
        receipts.forEach { r ->
            if (r.items.isEmpty()) return@forEach
            val itemsSum = r.items.sumOf { it.priceCents }
            val expected = r.subtotalCents ?: (r.totalCents - (r.taxCents ?: 0))
            val diff = expected - itemsSum
            if (abs(diff) > 5) {
                out += Finding(
                    Severity.WARNING, "Bill doesn't add up: ${r.store} (${r.date})",
                    "Items total ${Money.format(itemsSum)} but the bill says ${Money.format(expected)} before tax (difference ${Money.format(diff)}). Open the bill to fix or add the missing item.",
                )
            }
            // 3. Tax rate above anything charged in Canada (max 15% HST).
            val sub = r.subtotalCents ?: itemsSum
            val tax = r.taxCents ?: 0
            if (sub > 0 && tax * 100.0 / sub > 15.5) {
                out += Finding(
                    Severity.WARNING, "Unusually high tax: ${r.store} (${r.date})",
                    "Tax ${Money.format(tax)} is ${"%.1f".format(tax * 100.0 / sub)}% of ${Money.format(sub)}; the highest Canadian sales tax is 15%. Check the bill.",
                )
            }
        }

        // 4. Over budget.
        report.categories.forEach { line ->
            line.overBudgetCents?.let { over ->
                out += Finding(
                    Severity.ALERT, "${line.category.name} over budget",
                    "Spent ${Money.format(line.amountCents)} against a budget of ${Money.format(line.category.budgetCents!!)} (${Money.format(over)} over).",
                )
            }
        }

        // 5. Big jumps versus last month.
        report.categories.forEach { line ->
            val change = line.changePct ?: return@forEach
            if (change >= 25 && line.amountCents - line.previousCents >= 5000) {
                out += Finding(
                    Severity.WARNING, "${line.category.name} up ${"%.0f".format(change)}%",
                    "${Money.format(line.amountCents)} this month vs ${Money.format(line.previousCents)} last month (+${Money.format(line.amountCents - line.previousCents)}).",
                )
            }
        }

        // 6. Price increases on things bought before.
        val past = history.flatMap { r -> r.items.map { r.date to it } }
            .groupBy { Categorizer.normalize(it.second.name) }
        val seen = mutableSetOf<String>()
        receipts.flatMap { r -> r.items.map { r to it } }.forEach { (r, item) ->
            val key = Categorizer.normalize(item.name)
            if (key.isBlank() || key in seen || item.priceCents <= 0) return@forEach
            val earlier = past[key]?.filter { it.first.isBefore(r.date) && it.second.priceCents > 0 } ?: return@forEach
            val low = earlier.minOfOrNull { it.second.priceCents } ?: return@forEach
            if (item.priceCents - low >= 25 && item.priceCents >= low * 1.10) {
                seen += key
                out += Finding(
                    Severity.INFO, "Price went up: ${item.name}",
                    "${Money.format(item.priceCents)} at ${r.store} on ${r.date}, previously as low as ${Money.format(low)} (+${"%.0f".format((item.priceCents - low) * 100.0 / low)}%).",
                )
            }
        }

        // 7. Things bought often.
        receipts.flatMap { it.items }.groupBy { Categorizer.normalize(it.name) }
            .filter { it.key.isNotBlank() && it.value.size >= 4 }
            .entries.sortedByDescending { e -> e.value.sumOf { it.priceCents } }.take(5)
            .forEach { (_, list) ->
                out += Finding(
                    Severity.INFO, "Bought ${list.size}× ${list.first().name}",
                    "${Money.format(list.sumOf { it.priceCents })} in total this month.",
                )
            }

        // 8. Large single items.
        receipts.forEach { r ->
            r.items.filter { it.priceCents >= 10000 }.forEach { i ->
                out += Finding(Severity.INFO, "Large purchase: ${i.name}", "${Money.format(i.priceCents)} at ${r.store} on ${r.date}.")
            }
        }

        // 9. Too much left uncategorized.
        if (otherId != null && report.itemsCents > 0) {
            val otherLine = report.categories.firstOrNull { it.category.id == otherId }
            if (otherLine != null && otherLine.sharePct >= 10) {
                out += Finding(
                    Severity.INFO, "${"%.0f".format(otherLine.sharePct)}% of spending is in \"Other\"",
                    "${otherLine.itemCount} items (${Money.format(otherLine.amountCents)}). Re-categorize them once and the app will remember next time.",
                )
            }
        }

        return out.sortedBy { it.severity.ordinal }
    }
}
