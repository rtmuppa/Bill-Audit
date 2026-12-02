package ca.billaudit.data

import ca.billaudit.core.Categorizer
import ca.billaudit.core.ProductNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LookupResult(val name: String, val source: String, val categoryKey: String?)

/**
 * Finds the full product name for a short receipt line.
 *
 * Order:
 *  1. names already found (or corrected by the user) — stored on the phone, no network needed,
 *  2. produce PLU codes (4011 -> Bananas),
 *  3. barcode lookup in the free Open Food Facts / Open Beauty Facts / Open Products Facts databases,
 *     then UPCitemdb,
 *  4. for abbreviated text without a usable code: expand the abbreviations ("BNLS CHKN BRST" ->
 *     "Boneless Chicken Breast") and search Open Food Facts by name; a search hit is only accepted
 *     when it clearly matches the expanded words, otherwise the expanded name is used.
 *
 * Online hits are cached in the product_names table so each product is only searched once.
 */
class ProductLookup(private val dao: BillDao) {

    suspend fun resolve(receiptText: String, code: String?): LookupResult? = withContext(Dispatchers.IO) {
        for (key in cacheKeys(receiptText, code)) {
            dao.productName(key)?.let { return@withContext LookupResult(it.fullName, it.source, it.categoryKey) }
        }

        ProductNames.plu(code)?.let { name ->
            return@withContext LookupResult(name, "Produce code $code", "groceries").also { cache(receiptText, code, it) }
        }

        for (barcode in ProductNames.barcodeCandidates(code)) {
            val hit = openFacts("world.openfoodfacts.org", barcode, "groceries")
                ?: openFacts("world.openbeautyfacts.org", barcode, "personal_care")
                ?: openFacts("world.openproductsfacts.org", barcode, null)
            if (hit != null) return@withContext hit.also { cache(receiptText, code, it) }
        }
        ProductNames.barcodeCandidates(code).firstOrNull()?.let { barcode ->
            upcItemDb(barcode)?.let { return@withContext it.also { r -> cache(receiptText, code, r) } }
        }

        if (ProductNames.looksAbbreviated(receiptText)) {
            val expanded = ProductNames.expand(receiptText)
            searchByName(expanded)?.let { return@withContext it.also { r -> cache(receiptText, null, r) } }
            if (!expanded.equals(receiptText, ignoreCase = true)) {
                return@withContext LookupResult(expanded, "Expanded abbreviation", null) // not cached: retried online next time
            }
        }
        null
    }

    /** Remember a name the user typed so the same bill line gets it automatically next time. */
    suspend fun rememberUserName(receiptText: String, code: String?, fullName: String) = withContext(Dispatchers.IO) {
        cache(receiptText, code, LookupResult(fullName, "You", null))
    }

    private fun cacheKeys(text: String, code: String?): List<String> = listOfNotNull(
        code?.let { "code:$it" },
        Categorizer.normalize(text).takeIf { it.isNotBlank() }?.let { "text:$it" },
    )

    private suspend fun cache(text: String, code: String?, r: LookupResult) {
        cacheKeys(text, code).forEach { key -> dao.upsertProductName(ProductNameEntity(key, r.name, r.source, r.categoryKey)) }
    }

    // ---------------- online sources ----------------

    private fun openFacts(host: String, barcode: String, defaultCategory: String?): LookupResult? {
        val json = getJson("https://$host/api/v2/product/$barcode.json?fields=product_name,product_name_en,product_name_fr,brands,quantity,categories_tags")
            ?: return null
        if (json.optInt("status") != 1) return null
        val p = json.optJSONObject("product") ?: return null
        val name = listOf("product_name_en", "product_name", "product_name_fr").map { p.optString(it) }.firstOrNull { it.isNotBlank() }
            ?: return null
        val brand = p.optString("brands").split(',').firstOrNull()?.trim().orEmpty()
        val quantity = p.optString("quantity").trim()
        val tags = p.optJSONArray("categories_tags")?.let { a -> (0 until a.length()).joinToString(" ") { a.optString(it) } }.orEmpty()
        val sourceName = when (host) {
            "world.openfoodfacts.org" -> "Open Food Facts"
            "world.openbeautyfacts.org" -> "Open Beauty Facts"
            else -> "Open Products Facts"
        }
        return LookupResult(compose(brand, name, quantity), sourceName, categoryFromText(tags) ?: defaultCategory)
    }

    private fun upcItemDb(barcode: String): LookupResult? {
        val json = getJson("https://api.upcitemdb.com/prod/trial/lookup?upc=$barcode") ?: return null
        val item = json.optJSONArray("items")?.optJSONObject(0) ?: return null
        val title = item.optString("title").takeIf { it.isNotBlank() } ?: return null
        val brand = item.optString("brand")
        return LookupResult(compose(brand, title, ""), "UPCitemdb", categoryFromText(item.optString("category")))
    }

    private fun searchByName(expanded: String): LookupResult? {
        val q = URLEncoder.encode(expanded, "UTF-8")
        val json = getJson(
            "https://world.openfoodfacts.org/cgi/search.pl?search_terms=$q&search_simple=1&action=process&json=1" +
                "&page_size=5&countries_tags_en=canada&fields=product_name,brands,quantity,categories_tags",
        ) ?: return null
        val products = json.optJSONArray("products") ?: return null
        var best: Pair<Double, JSONObject>? = null
        for (i in 0 until products.length()) {
            val p = products.optJSONObject(i) ?: continue
            val name = p.optString("product_name")
            if (name.isBlank()) continue
            val score = ProductNames.overlap(expanded, name + " " + p.optString("brands"))
            if (best == null || score > best.first) best = score to p
        }
        val (score, p) = best ?: return null
        if (score < 0.75) return null
        val brand = p.optString("brands").split(',').firstOrNull()?.trim().orEmpty()
        return LookupResult(compose(brand, p.optString("product_name"), p.optString("quantity")), "Open Food Facts (name search)", "groceries")
    }

    private fun compose(brand: String, name: String, quantity: String): String {
        val b = brand.trim()
        val n = name.trim()
        val withBrand = if (b.isNotEmpty() && !n.contains(b, ignoreCase = true)) "$b $n" else n
        return if (quantity.isNotBlank() && !withBrand.contains(quantity, ignoreCase = true)) "$withBrand, $quantity" else withBrand
    }

    private fun categoryFromText(text: String): String? {
        val t = text.lowercase()
        return when {
            t.isBlank() -> null
            listOf("supplement", "vitamin", "medicine", "pharma", "health").any { it in t } -> "health"
            listOf("cleaning", "household", "laundry", "detergent", "paper-towel", "kitchen-paper").any { it in t } -> "household"
            listOf("cosmetic", "beauty", "hygiene", "shampoo", "toothpaste", "deodorant", "personal care").any { it in t } -> "personal_care"
            listOf("electronic", "computer", "cable", "phone", "audio").any { it in t } -> "electronics"
            listOf("apparel", "clothing", "shoes", "footwear").any { it in t } -> "clothing"
            listOf("food", "beverage", "drink", "snack", "dairies", "meat", "fruit", "vegetable", "grocery").any { it in t } -> "groceries"
            else -> null
        }
    }

    private fun getJson(url: String): JSONObject? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7000
            readTimeout = 8000
            setRequestProperty("User-Agent", "BillAudit-Android/1.0 (personal receipt tracker)")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode == 200) JSONObject(conn.inputStream.bufferedReader().use { it.readText() }) else null
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        null // offline or service unavailable: fall back to the receipt text
    }
}
