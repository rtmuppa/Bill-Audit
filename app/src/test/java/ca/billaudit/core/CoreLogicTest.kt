package ca.billaudit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class CoreLogicTest {
    private val today = LocalDate.of(2026, 12, 2)

    private val ids = DefaultCategory.entries.mapIndexed { i, c -> c.key to (i + 1L) }.toMap()
    private fun id(c: DefaultCategory) = ids.getValue(c.key)
    private val categorizer = Categorizer(ids, emptyMap(), id(DefaultCategory.OTHER))

    // ---------- parser ----------

    private val loblaws = listOf(
        "LOBLAWS",
        "60 CARLTON ST",
        "TORONTO ON M5B 1J2",
        "(416) 593-6154",
        "21-MEAT",
        "06038318640 PC BNLS SKNLS CHKN BRST   12.99 MRJ",
        "22-DAIRY",
        "06870031001 NN HOMO MLK 4L   6.49",
        "06038300000 PC GRK YOG PLN   5.99",
        "  SAVINGS   1.00-",
        "BANANAS",
        "  1.170 kg @ $1.74/kg   2.04",
        "2 @ $2.49",
        "06720000123 COKE 591ML   4.98 HC",
        "06700000999 TIDE PODS 42CT   19.99 H",
        "SUBTOTAL   51.48",
        "H=HST 13% 24.97 @ 13.000%   3.25",
        "TOTAL   54.73",
        "VISA   54.73",
        "12/01/26 14:32",
        "TOTAL NUMBER OF ITEMS SOLD = 6",
    )

    @Test fun parsesLoblawsStyleReceipt() {
        val r = ReceiptParser.parse(loblaws, today)
        assertEquals("Loblaws", r.store)
        assertEquals(LocalDate.of(2026, 12, 1), r.date)
        assertEquals(6, r.items.size)
        assertEquals("PC BNLS SKNLS CHKN BRST", r.items[0].name)
        assertEquals("06038318640", r.items[0].code)
        assertEquals(1299L, r.items[0].priceCents)
        assertEquals(499L, r.items[2].priceCents) // yogurt after 1.00 discount
        assertEquals("BANANAS", r.items[3].name)
        assertEquals(204L, r.items[3].priceCents)
        assertEquals(1.17, r.items[3].quantity!!, 0.001)
        assertEquals("COKE 591ML", r.items[4].name)
        assertEquals(2.0, r.items[4].quantity!!, 0.001)
        assertEquals(5148L, r.subtotalCents)
        assertEquals(325L, r.taxCents)
        assertEquals(5473L, r.totalCents)
        assertEquals(r.subtotalCents, r.itemsSumCents)
    }

    @Test fun parsesWalmartStyleReceiptWithPluAndGstPst() {
        val rows = listOf(
            "Walmart",
            "Save money. Live better.",
            "( 604 ) 555 - 0101",
            "BANANAS 000000004011KF   1.52 D",
            "GV SPRK WTR 062891502344   4.97 J",
            "USB C CABLE 068113107010   12.88 J",
            "SUBTOTAL   19.37",
            "GST 5.000 %   0.89",
            "PST 7.000 %   0.90",
            "TOTAL   21.16",
            "DEBIT TEND   21.16",
            "CHANGE DUE   0.00",
            "11/28/2026 18:04:11",
        )
        val r = ReceiptParser.parse(rows, today)
        assertEquals("Walmart", r.store)
        assertEquals(LocalDate.of(2026, 11, 28), r.date)
        assertEquals(listOf("BANANAS", "GV SPRK WTR", "USB C CABLE"), r.items.map { it.name })
        assertEquals("4011", r.items[0].code)
        assertEquals("062891502344", r.items[1].code)
        assertEquals(179L, r.taxCents)
        assertEquals(2116L, r.totalCents)
    }

    @Test fun parsesRestaurantBillWithMonthNameDate() {
        val rows = listOf("Tim Hortons #2231", "Dec 01, 2026  08:12", "1 MED DOUBLE DOUBLE   2.29", "1 BAGEL BELT   3.49", "Subtotal   5.78", "HST   0.75", "Total   6.53")
        val r = ReceiptParser.parse(rows, today)
        assertEquals(LocalDate.of(2026, 12, 1), r.date)
        assertEquals(2, r.items.size)
        assertEquals(653L, r.totalCents)
    }

    @Test fun ddmmDatesAreResolved() {
        assertEquals(LocalDate.of(2026, 11, 25), ReceiptParser.findDateIn("25/11/2026", today))
        assertEquals(LocalDate.of(2026, 11, 25), ReceiptParser.findDateIn("2026-11-25 10:00", today))
        assertNull(ReceiptParser.findDateIn("TOTAL 25.11", today))
    }

    @Test fun ocrRowsAreRebuiltFromColumns() {
        val lines = listOf(
            OcrLine("MILK 2% 4L", 10, 100, 200, 120),
            OcrLine("BREAD", 10, 130, 100, 150),
            OcrLine("5.49 H", 400, 102, 470, 121),
            OcrLine("3.29", 400, 131, 450, 151),
        )
        assertEquals(listOf("MILK 2% 4L   5.49 H", "BREAD   3.29"), OcrRows.group(lines))
    }

    /** Simulates ML Kit output for a photo tilted by [slope]: names on the left, prices in a right column. */
    private fun tiltedReceipt(slope: Float, items: List<Pair<String, String>>): List<OcrLine> {
        val lines = mutableListOf<OcrLine>()
        val textH = 22f
        fun line(text: String, x0: Int, x1: Int, rowY: Float): OcrLine {
            val yLeft = rowY + slope * x0
            val yRight = rowY + slope * x1
            val top = minOf(yLeft, yRight).toInt()
            val bottom = (maxOf(yLeft, yRight) + textH).toInt()
            return OcrLine(text, x0, top, x1, bottom, slope, textH)
        }
        lines += line("FRESHCO", 200, 420, 40f)
        items.forEachIndexed { i, (name, price) ->
            val y = 120f + i * 34f
            lines += line(name, 20, 20 + name.length * 16, y)
            lines += line(price, 620, 700, y)
        }
        val y = 120f + items.size * 34f
        lines += line("SUBTOTAL", 20, 160, y)
        lines += line(String.format(java.util.Locale.US, "%.2f", items.sumOf { it.second.toDouble() }), 620, 700, y)
        return lines.shuffled(java.util.Random(7))
    }

    private val twelveItems = listOf(
        "MILK 2% 4L" to "5.49", "BREAD WW" to "3.29", "EGGS LG 12" to "4.99", "BANANAS" to "1.52",
        "CHKN BRST" to "12.99", "CHEDDAR" to "7.49", "APPLES GALA" to "4.49", "PASTA" to "1.99",
        "TOMATO SCE" to "2.49", "YOGURT" to "3.99", "OJ 1.75L" to "4.29", "COFFEE" to "9.99",
    )

    @Test fun tiltedPhotoKeepsEveryItem() {
        for (slope in listOf(-0.10f, -0.06f, -0.03f, 0f, 0.03f, 0.06f, 0.10f)) {
            val rows = OcrRows.group(tiltedReceipt(slope, twelveItems))
            val r = ReceiptParser.parse(rows, today)
            assertEquals("slope $slope rows=$rows", 12, r.items.size)
            assertEquals("slope $slope", twelveItems.map { it.first }, r.items.map { it.name })
            assertEquals("slope $slope", r.subtotalCents, r.itemsSumCents)
        }
    }

    @Test fun pricesOnTheirOwnRowsArePaired() {
        val rows = listOf(
            "NO FRILLS", "21-PRODUCE", "BANANAS", "1.52", "4.99", "STRAWBERRIES 1LB",
            "PC BREAD   3.29", "SUBTOTAL   9.80", "TOTAL   9.80",
        )
        val r = ReceiptParser.parse(rows, today)
        assertEquals(listOf("BANANAS" to 152L, "STRAWBERRIES 1LB" to 499L, "PC BREAD" to 329L), r.items.map { it.name to it.priceCents })
    }

    @Test fun itemsWithFormerStopWordsAreKept() {
        val rows = listOf("METRO", "MC CAIN FRIES   4.99", "PHONE CASE   12.99", "CARD GAME   9.99", "SUBTOTAL   27.97")
        assertEquals(3, ReceiptParser.parse(rows, today).items.size)
    }

    /** The user's Walmart test receipt (28 items, subtotal 103.38). */
    private val walmartRows = listOf(
        "Walmart", "Save money. Live better.", "205-956-0416 Mgr:MICHAEL WATSON", "1600 MONTCLAIR RD",
        "BIRMINGHAM AL 35210", "ST# 01711 OP# 007178 TE# 05 TR# 03917",
        "NPT NMGLD100 002610000661",
        "3 AT 1 FOR 5.67   17.01 T",
        "GV TEA BAGS 007874235143 F   1.43 T", "SUGAR GRANU 007874237117 F   3.20 X",
        "GREAT VALUE 007874220146 F   0.98 X", "GREAT VALUE 007874220146 F   0.98 X",
        "SOFT CHEWY 007279905518 F   2.18 X", "SALAD BOWL 068113116079 F   2.98 X",
        "SALAD BOWL 068113116079 F   2.98 T", "SHRMP FRIED 007007781131 F   2.52 T",
        "SHARP CHED 007874203978 F   5.34 T", "2 MILK 007874235187 F   2.50 T",
        "GRT VALUE 007874207701 F   2.97 T", "GRT VALUE 007874207701 F   2.97 T",
        "GRT VALUE 007874208998 F   2.97 T", "GRT VALUE 007874208998 F   2.97 T",
        "KTX SUP TMP 003600042339   5.12 X", "PRETZEL SSG 007874235109 F   5.98 T",
        "BEEF BROCCO 007007781120 F   2.52 T", "SHRMP FRIED 007007781131 F   2.52 T",
        "CHK SWT SOUR 007007781127 F   2.52 T", "ORG DANISH 001800000526 F   2.18 T",
        "CINN ROLL 001800000512 F   2.18 T", "HAIR COLOR 007124908217   10.94 X",
        "WAX 084328311102   1.50 T", "WAX 087799100686   2.00 X", "WAX 087799100686   2.00 X",
        "LAH SH CLR12 007124920727   3.97 X", "AS GMMY 54CT 001650058254   5.97 X",
        "SUBTOTAL   103.38", "TAX 1 10.000 %   10.34", "TOTAL   113.72", "CASH TEND   120.00",
        "CHANGE DUE   6.28", "# ITEMS SOLD 30", "TC# 9067 9798 3585 9579 0498 0", "02/03/20 18:20:34",
    )

    @Test fun parsesUsersWalmartReceipt() {
        val r = ReceiptParser.parse(walmartRows, LocalDate.of(2020, 2, 10))
        assertEquals("Walmart", r.store)
        assertEquals(LocalDate.of(2020, 2, 3), r.date)
        assertEquals(r.items.map { it.name }.toString(), 28, r.items.size)
        assertEquals("NPT NMGLD100", r.items[0].name)
        assertEquals(1701L, r.items[0].priceCents)
        assertEquals("GV TEA BAGS", r.items[1].name)
        assertEquals("007874235143", r.items[1].code)
        assertEquals("AS GMMY 54CT", r.items.last().name)
        assertEquals(10338L, r.itemsSumCents)
        assertEquals(10338L, r.subtotalCents)
        assertEquals(1034L, r.taxCents)
        assertEquals(11372L, r.totalCents)
    }

    @Test fun usersWalmartReceiptSurvivesTiltedPhoto() {
        // Rebuild it as OCR pieces in three columns (name | code F | price flag), then tilt it.
        val split = Regex("""^(.*?)\s+(\d{12}(?: F)?)?\s*(\d+\.\d{2} [A-Z])$""")
        for (slope in listOf(-0.08f, -0.04f, 0f, 0.04f, 0.08f)) {
            val textH = 20f
            val lines = mutableListOf<OcrLine>()
            fun add(text: String, x0: Int, rowY: Float) {
                val x1 = x0 + text.length * 14
                val a = rowY + slope * x0
                val b = rowY + slope * x1
                lines += OcrLine(text, x0, minOf(a, b).toInt(), x1, (maxOf(a, b) + textH).toInt(), slope, textH)
            }
            walmartRows.forEachIndexed { i, row ->
                val y = 60f + i * 30f
                val m = split.find(row.replace("   ", " "))
                if (m != null && i in 8..35) {
                    add(m.groupValues[1], 30, y)
                    if (m.groupValues[2].isNotEmpty()) add(m.groupValues[2], 230, y)
                    add(m.groupValues[3], 470, y)
                } else {
                    val parts = row.split("   ")
                    add(parts[0], 30, y)
                    if (parts.size > 1) add(parts[1], 470, y)
                }
            }
            val rows = OcrRows.group(lines.shuffled(java.util.Random(3)))
            val r = ReceiptParser.parse(rows, LocalDate.of(2020, 2, 10))
            assertEquals("slope $slope: ${r.items.map { it.name }}", 28, r.items.size)
            assertEquals("slope $slope", 10338L, r.itemsSumCents)
        }
    }

    /** Exactly what the phone's OCR returned for the user's Walmart photo (Dec 2 screenshot). */
    private val walmartPhoneScan = """
        lmart
        Save money. Live better.
        205-956-0416 MgrMICHA EL WATSONT
        1600 MONTCLAIR RD
        BIRMINGHAM AL 352 0
        sT# 01711 OP 007178 TE# 05 TR# 03917
        NPT NMGLD100 002610000661
        3 AT 1 FOR   5.67   17.01 T
        GV TEA BAGS   00787 4235143 F   1,43
        SUGAR GRANU   o07874237117 E   3.20 X
        GREAT VALUE   007874220146 F   0.98 X
        GREAT VALUE   o07874220146 F   0.98 X
        SOFT CHEWY   007279905518 F   2.18 X
        SALAD BOWL   O68113116079 F   2.98 X
        SALAD BOWL   068113116079 F   2.98 %
        SHRMP FRIED   007007781131 F   2,52 T
        SHARP CHED   O07874203978 F   5.34 T
        2 MILK   O07874235187 F   2.50 T
        GRT VALUE   007874207701 F   2.9
        GRT VALUE   007874207701 F   2.9
        GRT VALUE   007874208998 F
        GRI VALUE   007874208998 F
        KTX SUP TMP 003600042339
        PRETZEL SSG   o07874235109 F   5.98
        BEEF BROCCo   007007781120   52
        SHRVP FRID   007007781131
        CHK SWT SOUR 007007781127 F   2.52 T
        ORG DANISH   o018o0000526
        CINN ROLL   001800000512   2.18 T
        HAIR COLOR   o07124908217   10.94 X
        WAX   084328311102   1.50 T
        WAX   087799100686   2.00 X
        WAX   087799100686   2.00X
        LAH SH CLR12 07124920727   3.97 X
        AS GMMY 54CT 0016500058254   5.97 x
        SUBTOTAL   103.38
        TAX 1 10,o00 %   10.34
        TOTAL   11372
        CASH TEND   120. o0
        CHANGE DUE   68
        #ITEMS BOLD 30
        TC# 9o67 9798 3585 9579 9498
        02/03/20   18120: 34
    """.trimIndent().lines()

    @Test fun usersPhoneScanKeepsEveryItemAndFlagsUnreadPrices() {
        val r = ReceiptParser.parse(walmartPhoneScan, LocalDate.of(2026, 12, 2))
        assertEquals("Walmart", r.store)
        assertEquals(LocalDate.of(2020, 2, 3), r.date)
        assertEquals(10338L, r.subtotalCents)
        assertEquals(1034L, r.taxCents)
        assertEquals(11372L, r.totalCents)
        assertEquals(r.items.joinToString { "${it.name}=${it.priceCents}${if (it.needsCheck) "?" else ""}" }, 28, r.items.size)
        assertEquals("GV TEA BAGS", r.items[1].name)
        assertEquals(143L, r.items[1].priceCents)
        // SHRVP FRID had no price but shares its barcode with SHRMP FRIED (2.52)
        val shrimp = r.items.first { it.name.startsWith("SHRVP") }
        assertEquals(252L, shrimp.priceCents)
        assertTrue(!shrimp.needsCheck)
        // prices the phone couldn't read are flagged, never dropped
        assertEquals(listOf("GRT VALUE", "GRT VALUE", "GRT VALUE", "GRI VALUE", "KTX SUP TMP", "BEEF BROCCo", "ORG DANISH"),
            r.items.filter { it.needsCheck }.map { it.name })
        assertEquals(listOf(290L, 290L, 0L, 0L), r.items.filter { it.needsCheck }.take(4).map { it.priceCents })
        // every price that was read is right: confirmed items = subtotal minus the 7 unread ones (21.70)
        assertEquals(10338L - 2170L, r.items.filter { !it.needsCheck }.sumOf { it.priceCents })
    }

    @Test fun singleMissingPriceIsFilledFromSubtotal() {
        val rows = listOf("METRO", "MILK 4L   5.49", "BREAD 0060383000123", "EGGS   4.99", "SUBTOTAL   13.77")
        val r = ReceiptParser.parse(rows, today)
        assertEquals(listOf(549L, 329L, 499L), r.items.map { it.priceCents })
        assertEquals(0, r.itemsToCheck)
    }

    @Test fun ocrNumberMisreadsAreFixed() {
        assertEquals("120.00", ReceiptParser.normalizeOcr("120. o0"))
        assertEquals("SUGAR GRANU 007874237117 E", ReceiptParser.normalizeOcr("SUGAR GRANU o07874237117 E"))
        assertEquals("BEEF BROCCo", ReceiptParser.normalizeOcr("BEEF BROCCo"))
        assertEquals("TAX 1 10,000 %", ReceiptParser.normalizeOcr("TAX 1 10,o00 %"))
    }

    // ---------- product names ----------

    @Test fun expandsAbbreviations() {
        assertEquals("President's Choice Boneless Skinless Chicken Breast", ProductNames.expand("PC BNLS SKNLS CHKN BRST"))
        assertEquals("No Name Homogenized Milk 4L", ProductNames.expand("NN HOMO MLK 4L"))
        assertEquals("Great Value Sparkling Water", ProductNames.expand("GV SPRK WTR"))
        assertTrue(ProductNames.looksAbbreviated("PC BNLS SKNLS CHKN BRST"))
        assertTrue(!ProductNames.looksAbbreviated("BANANAS"))
        assertTrue(!ProductNames.looksAbbreviated("Chocolate Chip Cookies"))
        assertEquals("Bananas", ProductNames.plu("4011"))
        assertEquals("Organic Bananas", ProductNames.plu("94011"))
        assertTrue(ProductNames.isBarcode("062891502344"))
        assertTrue(!ProductNames.isBarcode("4011"))
        // textbook UPC-A example 036000291452: check digit 2
        assertEquals(2, ProductNames.upcCheckDigit("03600029145"))
        assertEquals(listOf("036000291452", "0036000291452"), ProductNames.barcodeCandidates("03600029145"))
    }

    // ---------- categorizer ----------

    @Test fun categorizesItems() {
        assertEquals(id(DefaultCategory.GROCERIES), categorizer.categorize("PC BNLS SKNLS CHKN BRST", "Loblaws"))
        assertEquals(id(DefaultCategory.HOUSEHOLD), categorizer.categorize("TIDE PODS 42CT", "Loblaws"))
        assertEquals(id(DefaultCategory.ELECTRONICS), categorizer.categorize("USB C CABLE", "Walmart"))
        assertEquals(id(DefaultCategory.DINING), categorizer.categorize("BAGEL BELT", "Tim Hortons #2231"))
        assertEquals(id(DefaultCategory.PERSONAL_CARE), categorizer.categorize("Colgate Toothpaste", "Shoppers Drug Mart"))
        assertEquals(id(DefaultCategory.HEALTH), categorizer.categorize("ADVIL LIQUI-GELS 40", "Shoppers Drug Mart"))
        assertEquals(id(DefaultCategory.HEALTH), categorizer.categorize("XYZ 123", "Shoppers Drug Mart"))
        assertEquals(id(DefaultCategory.HOUSEHOLD), categorizer.categorize("Dish Soap Lemon", "Metro"))
        assertEquals(id(DefaultCategory.OTHER), categorizer.categorize("GIFT WRAP", null))
        assertEquals(id(DefaultCategory.GROCERIES), categorizer.categorize("Mystery item", null, hintKey = "groceries"))
    }

    @Test fun learnedRulesWin() {
        val c = Categorizer(ids, mapOf(Categorizer.normalize("GIFT WRAP") to id(DefaultCategory.HOUSEHOLD)), id(DefaultCategory.OTHER))
        assertEquals(id(DefaultCategory.HOUSEHOLD), c.categorize("Gift Wrap", "Dollarama"))
    }

    // ---------- audit ----------

    @Test fun auditFindsProblems() {
        val cats = DefaultCategory.entries.map {
            AuditCategory(ids.getValue(it.key), it.label, it.color, if (it == DefaultCategory.DINING) 1000 else null, it == DefaultCategory.OTHER)
        }
        val g = id(DefaultCategory.GROCERIES)
        val d = id(DefaultCategory.DINING)
        fun item(n: String, c: Long, cat: Long) = AuditItem(n, n, c, cat)
        val nov = listOf(AuditReceipt(1, "Metro", LocalDate.of(2026, 11, 3), 1000, 0, 1000, listOf(item("Milk 4L", 549, g), item("Bread", 451, g))))
        val dec = listOf(
            AuditReceipt(2, "Metro", LocalDate.of(2026, 12, 1), 7000, 0, 7000, listOf(item("Milk 4L", 649, g), item("Steak", 6351, g))),
            AuditReceipt(3, "Metro", LocalDate.of(2026, 12, 1), 7000, 0, 7000, listOf(item("Milk 4L", 649, g), item("Steak", 6351, g))),
            AuditReceipt(4, "Tim Hortons", LocalDate.of(2026, 12, 2), null, 200, 1700, listOf(item("Coffee", 1000, d))),
            AuditReceipt(5, "Pub", LocalDate.of(2026, 12, 2), 1000, 300, 1300, listOf(item("Wings", 1000, d))),
        )
        val r = AuditEngine.build(YearMonth.of(2026, 12), dec, nov, nov, cats, today)
        assertEquals(17000L, r.totalCents)
        assertEquals(4, r.receiptCount)
        val titles = r.findings.map { it.title }
        assertTrue(titles.toString(), titles.any { it.startsWith("Possible duplicate") })
        assertTrue(titles.toString(), titles.any { it.startsWith("Bill doesn't add up: Tim Hortons") })
        assertTrue(titles.toString(), titles.any { it.startsWith("Unusually high tax: Pub") })
        assertTrue(titles.toString(), titles.any { it.startsWith("Dining & Takeout over budget") })
        assertTrue(titles.toString(), titles.any { it.startsWith("Groceries up") })
        assertTrue(titles.toString(), titles.any { it.startsWith("Price went up: Milk 4L") })
        assertEquals(Severity.ALERT, r.findings.first().severity)
        assertNotNull(r.categories.firstOrNull { it.category.id == g })
    }

    @Test fun moneyParsing() {
        assertEquals(1234L, Money.parse("12.34"))
        assertEquals(1234L, Money.parse("$12,34"))
        assertEquals(-100L, Money.parse("1.00-"))
        assertEquals(123456L, Money.parse("1,234.56"))
        assertNull(Money.parse("abc"))
        assertEquals("12.05", Money.plain(1205))
    }
}
