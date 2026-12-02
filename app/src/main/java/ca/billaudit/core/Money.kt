package ca.billaudit.core

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** All amounts are stored as whole cents (Long) to avoid floating-point rounding errors. */
object Money {
    private val cad: NumberFormat
        get() = NumberFormat.getCurrencyInstance(Locale.CANADA)

    /** 123456 -> "$1,234.56" (Canadian dollars). */
    fun format(cents: Long): String = cad.format(cents / 100.0)

    /** Formats a number for an editable text field: 123456 -> "1234.56". */
    fun plain(cents: Long): String {
        val sign = if (cents < 0) "-" else ""
        val a = abs(cents)
        return "$sign${a / 100}.${(a % 100).toString().padStart(2, '0')}"
    }

    /** Parses user/OCR input such as "12.34", "$12,34", "-1.00", "1,234.56". Returns null if not a number. */
    fun parse(input: String?): Long? {
        if (input == null) return null
        var s = input.trim().replace("$", "").replace(" ", "")
        if (s.isEmpty()) return null
        var negative = false
        if (s.startsWith("-")) { negative = true; s = s.substring(1) }
        if (s.endsWith("-")) { negative = true; s = s.dropLast(1) }
        // "1,234.56" -> thousands separator; "12,34" -> decimal comma
        s = if (Regex("""^\d{1,3}(,\d{3})+(\.\d{1,2})?$""").matches(s)) s.replace(",", "") else s.replace(',', '.')
        val value = s.toDoubleOrNull() ?: return null
        val cents = (value * 100).roundToLong()
        return if (negative) -cents else cents
    }

    fun percent(part: Long, whole: Long): Double = if (whole == 0L) 0.0 else part * 100.0 / whole
}
