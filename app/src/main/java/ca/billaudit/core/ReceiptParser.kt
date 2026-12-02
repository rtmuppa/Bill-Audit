package ca.billaudit.core

import java.time.LocalDate

/**
 * [code] is a barcode (UPC/EAN), produce PLU or store item number printed next to the item, if any.
 * [needsCheck] means the price couldn't be read reliably (missing or cut off) and the user should confirm it.
 */
data class ParsedItem(
    val name: String,
    val priceCents: Long,
    val quantity: Double? = null,
    val code: String? = null,
    val needsCheck: Boolean = false,
)

data class ParsedReceipt(
    val store: String?,
    val date: LocalDate?,
    val items: List<ParsedItem>,
    val subtotalCents: Long?,
    val taxCents: Long?,
    val totalCents: Long?,
) {
    val itemsSumCents: Long get() = items.sumOf { it.priceCents }
    val itemsToCheck: Int get() = items.count { it.needsCheck }
    /** What the items should add up to (subtotal, or total minus tax). */
    val expectedItemsCents: Long? get() = subtotalCents ?: totalCents?.let { it - (taxCents ?: 0) }
}

/**
 * Turns the text rows of a scanned bill into store, date, line items, subtotal, tax and total.
 * Written for typical Canadian and US till receipts (GST/HST/PST/QST lines, tax flags after prices,
 * "1.00-" style discounts, weighed produce on two lines) and tolerant of common OCR misreads.
 */
object ReceiptParser {

    // price at the end of a row, optionally followed by a tax flag such as H, G, GP, HC, T, X, * (or OCR noise like %)
    private val PRICE_AT_END = Regex("""(-)?\s?\$?\s?(\d{1,5})[.,](\d{2})(?!\d)\s*(-)?\s*(?:[A-Za-z%*#&]{1,3})?\s*$""")
    // a price cut short by the OCR, e.g. "2.9" for "2.97": kept as a starting point the user confirms
    private val PRICE_HINT = Regex("""(?<![\d.,])(\d{1,4})[.,](\d)\s*[A-Za-z%*]{0,3}\s*$""")
    private val TRAILING_INT = Regex("""(?<![\d.,])(\d{3,6})\s*$""")

    private val SUBTOTAL = Regex("""\bSUB\s*-?\s*TOTAL\b""")
    private val TOTAL = Regex("""\b(TOTAL|AMOUNT DUE|BALANCE DUE|MONTANT|TOTAL DUE)\b""")
    private val TAX = Regex("""\b(TAX|TAXES|GST|HST|PST|QST|TPS|TVQ|TVH|RST)\b""")
    private val PAYMENT = Regex(
        """\b(CHANGE|CASH|VISA|MASTERCARD|MASTER CARD|DEBIT|INTERAC|AMEX|AMERICAN EXPRESS|TENDER|TENDERED|TEND|""" +
            """ROUNDING|APPROVED|AUTHORIZATION|AUTH CODE|CREDIT CARD|PAYMENT|POINTS|OPTIMUM|REWARDS|REFUND|""" +
            """ACCOUNT|ACCT|TERMINAL|INVOICE|CASHIER)\b""",
    )
    private val SAVED_SUMMARY = Regex("""\b(YOU SAVED|TOTAL SAVINGS|SAVINGS TODAY|TOTAL DISCOUNT)\b""")
    private val DISCOUNT = Regex("""\b(DISCOUNT|COUPON|SAVINGS|INSTANT SAVINGS|MULTI-?BUY|PROMO|PRICE REDUCTION|MARKDOWN|REBATE|DEAL|SALE)\b""")
    // "2 @ 1.99", "1.170 kg @ $1.74/kg", "3 AT 1 FOR 5.67" (Walmart multi-buy)
    private val QTY_PREFIX = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*(?:@|X|KG|LB|EA|AT\b)""", RegexOption.IGNORE_CASE)
    private val ADDRESS = Regex("""^\d+\s+\w+.*\b(ST|STREET|AVE|AVENUE|RD|ROAD|BLVD|DR|DRIVE|WAY|HWY|CRES|PL|LANE|LN|UNIT|SUITE)\b""")
    private val POSTAL = Regex("""\b[A-Z]\d[A-Z]\s?\d[A-Z]\d\b""")
    private val PHONE = Regex("""\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}""")

    private val MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private val DATE_YMD = Regex("""\b(20\d{2})[-/.](\d{1,2})[-/.](\d{1,2})\b""")
    private val DATE_XXY = Regex("""\b(\d{1,2})[-/.](\d{1,2})[-/.](\d{4}|\d{2})\b""")
    private val DATE_MON_D_Y = Regex("""\b(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)[A-Z]*\.?\s+(\d{1,2}),?\s+(\d{4}|\d{2})\b""")
    private val DATE_D_MON_Y = Regex("""\b(\d{1,2})[\s-]+(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)[A-Z]*\.?[\s-]+(\d{4}|\d{2})\b""")

    private val NUMERIC_TOKEN = Regex("""(?<![A-Za-z0-9])[0-9oOlI]+(?![A-Za-z0-9])""")
    private val SPACED_DECIMAL = Regex("""(\d)\s*([.,])\s+(\d{2})(?!\d)""")

    /**
     * Fixes the most common OCR misreads in numbers: letter o/O for zero and l/I for one inside numbers
     * ("o07874237117" -> "007874237117", "120. o0" -> "120.00"). Words are left alone.
     */
    fun normalizeOcr(row: String): String {
        var s = NUMERIC_TOKEN.replace(row) { m ->
            val t = m.value
            val digits = t.count { it.isDigit() }
            if (digits >= 1 && digits >= t.length - digits) {
                t.replace('o', '0').replace('O', '0').replace('l', '1').replace('I', '1')
            } else t
        }
        s = SPACED_DECIMAL.replace(s) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] }
        return s
    }

    fun parse(rawRows: List<String>, today: LocalDate = LocalDate.now()): ParsedReceipt {
        val rows = rawRows.map { normalizeOcr(it.replace('\t', ' ').trim()) }.filter { it.isNotEmpty() }
        val items = mutableListOf<ParsedItem>()
        var subtotal: Long? = null
        var taxSum = 0L
        var taxTotal: Long? = null
        var sawTax = false
        val totals = mutableListOf<Long>()
        var pendingName: String? = null
        var pendingHint: Long? = null
        var pendingQty: Double? = null
        var pendingPrice: Long? = null
        var firstItemRow = -1
        var summaryStarted = false

        fun emit(item: ParsedItem, index: Int) {
            items += item
            if (firstItemRow < 0) firstItemRow = index
        }

        /**
         * The previous row looked like an item (it has a barcode) but its price was never read.
         * Keep it, flagged, instead of silently dropping it.
         */
        fun flushPending(index: Int) {
            val n = pendingName
            if (n != null) {
                val (clean, code) = splitCode(n)
                val name = clean.replace(Regex("""\s+\d{1,3}$"""), "") // stray digits of an unreadable price
                if (code != null && code.length >= 8 && name.count { it.isLetter() } >= 2) {
                    emit(ParsedItem(name, pendingHint ?: 0, pendingQty, code, needsCheck = true), index)
                    pendingQty = null
                }
            }
            pendingName = null
            pendingHint = null
        }

        rows.forEachIndexed { index, original ->
            val row = original.uppercase()
            val priceMatch = PRICE_AT_END.find(row)
            val isDateRow = findDateIn(row, today) != null

            if (priceMatch == null || isDateRow) {
                if (!isDateRow && (SUBTOTAL.containsMatchIn(row) || TOTAL.containsMatchIn(row)) && !SAVED_SUMMARY.containsMatchIn(row)) {
                    // "TOTAL 11372": the decimal point was lost; for totals the amount is still clear
                    TRAILING_INT.find(row)?.let { m ->
                        val cents = m.groupValues[1].toLong()
                        when {
                            SUBTOTAL.containsMatchIn(row) -> subtotal = cents
                            !TAX.containsMatchIn(row) -> totals += cents
                        }
                    }
                    flushPending(index)
                    summaryStarted = true
                    pendingPrice = null
                    return@forEachIndexed
                }
                // A row with no price: the name of an item whose price ended up on a neighbouring row
                // (weighed produce, or a tilted photo where the price slipped to the row above/below),
                // or an item whose price the OCR couldn't read.
                if (!isDateRow && !summaryStarted && index > 0 && looksLikeItemName(row)) {
                    val price = pendingPrice
                    if (price != null) {
                        flushPending(index)
                        val (clean, code) = splitCode(original)
                        emit(ParsedItem(clean, price, pendingQty, code), index)
                        pendingPrice = null; pendingQty = null
                    } else {
                        flushPending(index)
                        val hint = PRICE_HINT.find(row)
                        pendingName = if (hint != null) original.substring(0, hint.range.first) else original
                        pendingHint = hint?.let { m -> m.groupValues[1].toLong() * 100 + m.groupValues[2].toLong() * 10 }
                    }
                }
                return@forEachIndexed
            }

            val cents = priceToCents(priceMatch)
            val label = row.substring(0, priceMatch.range.first).trim()

            when {
                SUBTOTAL.containsMatchIn(row) -> { flushPending(index); subtotal = cents; summaryStarted = true; pendingPrice = null }
                SAVED_SUMMARY.containsMatchIn(row) -> Unit
                TAX.containsMatchIn(row) && !DISCOUNT.containsMatchIn(row) -> {
                    sawTax = true
                    if (TOTAL.containsMatchIn(row)) taxTotal = cents else taxSum += cents
                }
                TOTAL.containsMatchIn(row) -> { flushPending(index); totals += cents; summaryStarted = true; pendingPrice = null }
                PAYMENT.containsMatchIn(row) -> Unit
                summaryStarted -> Unit // anything after the totals block is payment / loyalty noise
                cents < 0 || DISCOUNT.containsMatchIn(row) -> {
                    // discount: subtract from the item it belongs to (the previous one)
                    val amount = -kotlin.math.abs(cents)
                    if (items.isNotEmpty()) {
                        val last = items.removeAt(items.lastIndex)
                        items += last.copy(priceCents = last.priceCents + amount)
                    }
                }
                isQuantityOnly(label) -> {
                    val qty = QTY_PREFIX.find(label)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
                    val name = pendingName
                    if (name != null) {
                        // e.g. "BANANAS" / "1.170 kg @ $1.74/kg   2.04"
                        val (clean, code) = splitCode(name)
                        emit(ParsedItem(clean, cents, qty, code), index)
                        pendingName = null; pendingHint = null
                    } else {
                        // e.g. "2 @ $1.99" printed above "COKE 591ML   3.98"; remember the quantity only
                        pendingQty = qty
                    }
                }
                else -> {
                    val (name, code) = splitCode(original.substring(0, priceMatch.range.first))
                    val waitingName = pendingName
                    when {
                        name.count { it.isLetter() } >= 2 -> {
                            flushPending(index)
                            emit(ParsedItem(name, cents, pendingQty, code), index)
                            pendingQty = null; pendingPrice = null
                        }
                        waitingName != null -> {
                            // price on its own row, name on the row before
                            val (clean, c2) = splitCode(waitingName)
                            emit(ParsedItem(clean, cents, pendingQty, code ?: c2), index)
                            pendingName = null; pendingHint = null; pendingQty = null; pendingPrice = null
                        }
                        // price on its own row, name probably on the next row
                        else -> pendingPrice = cents
                    }
                }
            }
        }
        flushPending(rows.size)

        val store = knownStore(rows) ?: findStore(rows, if (firstItemRow < 0) rows.size else firstItemRow)
        val date = rows.asSequence().mapNotNull { findDateIn(it.uppercase(), today) }.firstOrNull()
        val tax = taxTotal ?: if (sawTax) taxSum else null
        val total = totals.maxOrNull()
            ?: if (subtotal != null) subtotal!! + (tax ?: 0) else null

        val parsed = ParsedReceipt(
            store = store,
            date = date,
            items = items.filter { it.priceCents != 0L || it.needsCheck },
            subtotalCents = subtotal,
            taxCents = tax,
            totalCents = total,
        )
        return fillMissingPrices(parsed)
    }

    /**
     * Fills prices the OCR missed when the bill itself tells us what they are:
     *  - the same barcode appears on another line with a readable price (stores list each unit separately);
     *  - only one price is missing: it's whatever makes the items add up to the subtotal.
     */
    fun fillMissingPrices(r: ParsedReceipt): ParsedReceipt {
        val known = r.items.filter { !it.needsCheck && it.code != null }.groupBy { it.code!! }
            .mapValues { e -> e.value.first().priceCents }
        var items = r.items.map { i ->
            val p = i.code?.let { known[it] }
            if (i.needsCheck && p != null) i.copy(priceCents = p, needsCheck = false) else i
        }
        val missing = items.filter { it.needsCheck }
        val expected = r.expectedItemsCents
        if (missing.size == 1 && expected != null) {
            val rest = items.filter { !it.needsCheck }.sumOf { it.priceCents }
            val diff = expected - rest
            val hint = missing[0].priceCents
            // accept if positive, plausible, and consistent with any partial reading ("2.9" -> 2.90..2.99)
            if (diff in 1..100_000 && (hint == 0L || diff / 10 == hint / 10)) {
                items = items.map { if (it === missing[0]) it.copy(priceCents = diff, needsCheck = false) else it }
            }
        }
        return r.copy(items = items)
    }

    private val KNOWN_STORES = listOf(
        "Walmart", "Costco", "Loblaws", "No Frills", "Real Canadian Superstore", "Metro", "Sobeys", "FreshCo",
        "Food Basics", "Shoppers Drug Mart", "Rexall", "Dollarama", "Canadian Tire", "Home Depot", "Best Buy",
        "Giant Tiger", "Farm Boy", "Longo's", "Fortinos", "Zehrs", "Safeway", "Save-On-Foods", "IGA", "Maxi",
        "Provigo", "T&T Supermarket", "Whole Foods Market", "Winners", "HomeSense", "IKEA", "Staples", "Target",
        "Kroger", "Tim Hortons", "McDonald's", "Starbucks", "Subway", "London Drugs", "Jean Coutu", "Pharmaprix",
    )

    /** Recognises well-known chains even when the logo is half-read ("lmart" -> Walmart). */
    private fun knownStore(rows: List<String>): String? {
        val head = rows.take(6).map { it.uppercase() }
        if (head.any { it.contains("SAVE MONEY") || it.contains("LIVE BETTER") }) return "Walmart"
        fun letters(s: String) = s.uppercase().filter { it.isLetter() || it == '&' }
        for (row in head) {
            val r = letters(row)
            if (r.length < 3) continue
            for (store in KNOWN_STORES) {
                val k = letters(store)
                if (r == k || (r.contains(k) && k.length >= 4)) return store
                if (k.length >= 5 && k.contains(r) && r.length >= 4 && r.length * 10 >= k.length * 6) return store
                if (k.length >= 6 && kotlin.math.abs(r.length - k.length) <= 2 && editDistance(r, k) <= 1) return store
            }
        }
        return null
    }

    private fun editDistance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        return d[a.length][b.length]
    }

    private fun priceToCents(m: MatchResult): Long {
        val whole = m.groupValues[2].toLong()
        val cents = m.groupValues[3].toLong()
        val value = whole * 100 + cents
        val negative = m.groupValues[1] == "-" || m.groupValues[4] == "-"
        return if (negative) -value else value
    }

    /** "1.170 kg @ $1.74/kg", "2 @ 1.99", "3 X" -> true. Real product names -> false. */
    private fun isQuantityOnly(label: String): Boolean {
        if (!label.contains('@') && !QTY_PREFIX.containsMatchIn(label)) return false
        val leftover = label.uppercase()
            .replace(Regex("""[\d.,@$/*X×]"""), " ")
            .replace(Regex("""\b(KG|LB|LBS|G|EA|EACH|PER|FOR|AT)\b"""), " ")
            .trim()
        return leftover.count { it.isLetter() } <= 1
    }

    private fun looksLikeItemName(row: String): Boolean {
        if (row.count { it.isLetter() } < 3) return false
        if (TOTAL.containsMatchIn(row) || TAX.containsMatchIn(row) || PAYMENT.containsMatchIn(row)) return false
        if (PHONE.containsMatchIn(row) || POSTAL.containsMatchIn(row) || ADDRESS.containsMatchIn(row)) return false
        if (Regex("""^\d{1,3}\s*-\s*[A-Z &]+$""").matches(row.trim())) return false // department header, e.g. "22-DAIRY"
        return true
    }

    private val CODE_TOKEN = Regex("""(?<![\d.,])(\d{4,14})[A-Z]{0,2}(?![\d.,%])""")

    /**
     * Separates a product code from the item text: "06038318640 PC BNLS CHKN BRST" -> ("PC BNLS CHKN BRST", "06038318640"),
     * "BANANAS 000000004011KF" -> ("BANANAS", "4011"). Sizes like "4L" or "591ML" are left alone.
     */
    fun splitCode(raw: String): Pair<String, String?> {
        var code: String? = null
        val m = CODE_TOKEN.findAll(raw.trim()).lastOrNull()
        var text = raw
        if (m != null) {
            code = m.groupValues[1]
            text = raw.removeRange(m.range)
            // Walmart-style zero-padded PLU: 000000004011 -> 4011
            val trimmed = code.trimStart('0')
            if (code.length >= 10 && trimmed.length in 4..5) code = trimmed
        }
        return cleanName(text) to code
    }

    fun cleanName(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("""^\d{4,}\s+"""), "")        // leading SKU / UPC
        s = s.replace(Regex("""\s+[A-Za-z]\s*$"""), "")  // stray tax / food flag ("F", "E")
        s = s.replace(Regex("""\s+\d{5,}\s*$"""), "")     // trailing SKU / UPC (or a piece of one)
        s = s.replace(Regex("""\s{2,}"""), " ")
        s = s.trim(' ', '-', '*', '.', ':', '#')
        return s
    }

    private fun findStore(rows: List<String>, headerEnd: Int): String? {
        val candidates = rows.take(maxOf(1, minOf(headerEnd, 6)))
        for (row in candidates) {
            val up = row.uppercase()
            if (up.count { it.isLetter() } < 3) continue
            if (ADDRESS.containsMatchIn(up) || POSTAL.containsMatchIn(up) || PHONE.containsMatchIn(up)) continue
            if (findDateIn(up, LocalDate.now()) != null) continue
            if (Regex("""\b(RECEIPT|INVOICE|CUSTOMER COPY|STORE #|CASHIER)\b""").containsMatchIn(up)) continue
            val name = row.replace(Regex("""(?i)^welcome\s+to\s+"""), "").trim(' ', '*', '-', '=')
            if (name.isNotEmpty()) return name.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        }
        return null
    }

    /** Finds a plausible purchase date (not in the future, within the last 10 years). */
    fun findDateIn(row: String, today: LocalDate): LocalDate? {
        fun year(y: String) = if (y.length == 2) 2000 + y.toInt() else y.toInt()
        fun ok(d: LocalDate?) = d != null && !d.isAfter(today.plusDays(1)) && d.isAfter(today.minusYears(10))
        fun safe(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

        DATE_YMD.find(row)?.let { m ->
            val d = safe(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            if (ok(d)) return d
        }
        DATE_MON_D_Y.find(row)?.let { m ->
            val d = safe(year(m.groupValues[3]), MONTHS.indexOf(m.groupValues[1]) + 1, m.groupValues[2].toInt())
            if (ok(d)) return d
        }
        DATE_D_MON_Y.find(row)?.let { m ->
            val d = safe(year(m.groupValues[3]), MONTHS.indexOf(m.groupValues[2]) + 1, m.groupValues[1].toInt())
            if (ok(d)) return d
        }
        DATE_XXY.find(row)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            val y = year(m.groupValues[3])
            // Most North American tills print MM/DD; read DD/MM only when MM/DD is impossible (e.g. 25/11).
            return listOfNotNull(safe(y, a, b), safe(y, b, a)).firstOrNull { ok(it) }
        }
        return null
    }
}
