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
