package ca.billaudit.core

/** The built-in categories. Users can rename them, add their own, and set budgets; [key] never changes. */
enum class DefaultCategory(val key: String, val label: String, val color: Long) {
    GROCERIES("groceries", "Groceries", 0xFF2E7D32),
    DINING("dining", "Dining & Takeout", 0xFFEF6C00),
    HOUSEHOLD("household", "Household", 0xFF1565C0),
    PERSONAL_CARE("personal_care", "Personal Care", 0xFFAD1457),
    HEALTH("health", "Health & Pharmacy", 0xFF00838F),
    ELECTRONICS("electronics", "Electronics", 0xFF4527A0),
    CLOTHING("clothing", "Clothing", 0xFF6D4C41),
    OTHER("other", "Other", 0xFF757575),
}

/**
 * Picks a category for a bill item. Order of evidence:
 *  1. what the user taught it (they changed this item's category before),
 *  2. restaurant / electronics / clothing stores (everything bought there belongs to that category),
 *  3. hint from the online product database (e.g. Open Food Facts says it's food),
 *  4. keywords in the item name (full name and receipt abbreviation),
 *  5. the kind of store (grocery chain, pharmacy, hardware…),
 *  6. Other.
 */
class Categorizer(
    private val keyToId: Map<String, Long>,
    learnedRules: Map<String, Long>,
    private val fallbackId: Long,
) {
    private val learned = learnedRules.filterKeys { it.isNotBlank() }

    fun categorize(itemName: String, store: String?, receiptText: String? = null, hintKey: String? = null): Long {
        val names = listOfNotNull(itemName, receiptText).map { normalize(it) }.filter { it.isNotBlank() }
        val storeN = normalize(store ?: "")

        for (n in names) learned[n]?.let { return it }
        for (n in names) {
            learned.entries.filter { it.key.length >= 4 && " $n ".contains(" ${it.key} ") }
                .maxByOrNull { it.key.length }?.let { return it.value }
        }

        STRONG_STORES.forEach { (key, stores) -> if (stores.any { storeHas(storeN, it) }) idFor(key)?.let { return it } }

        hintKey?.let { idFor(it) }?.let { return it }

        val text = " " + names.joinToString(" ") + " "
        val scores = KEYWORDS.mapValues { (_, words) ->
            words.sumOf { w -> if (matches(text, w)) w.length + (if (w.contains(' ')) 10 else 0) else 0 }
        }
        val best = scores.maxByOrNull { it.value }
        if (best != null && best.value > 0) idFor(best.key)?.let { return it }

        WEAK_STORES.forEach { (key, stores) -> if (stores.any { storeHas(storeN, it) }) idFor(key)?.let { return it } }

        return fallbackId
    }

    private fun idFor(key: String): Long? = keyToId[key]

    /** Store names match from the start of a word: "MCDONALD" matches "MCDONALDS #123", "IGA" doesn't match "VIGAN". */
    private fun storeHas(store: String, name: String): Boolean =
        Regex("""(^| )${Regex.escape(name)}""").containsMatchIn(store)

    private fun matches(text: String, keyword: String): Boolean {
        if (keyword.contains(' ')) return text.contains(" $keyword ")
        return Regex("""\s$keyword${if (keyword.length >= 4) "\\w*" else ""}\s""").containsMatchIn(text)
    }

    companion object {
        /** "PC Bnls-Chkn Brst 1.2kg" -> "PC BNLS CHKN BRST KG" */
        fun normalize(s: String): String =
            s.uppercase().replace(Regex("""[^A-Z%&' ]"""), " ").replace("'", "").replace(Regex("""\s+"""), " ").trim()

        private val KEYWORDS: Map<String, List<String>> = mapOf(
            "groceries" to listOf(
                "MILK", "MLK", "HOMO", "BREAD", "BRD", "EGG", "EGGS", "BANANA", "BAN", "APPLE", "ORANGE", "LETTUCE", "TOMATO",
                "TOM", "POTATO", "ONION", "CARROT", "CHICKEN", "CHKN", "CKN", "BEEF", "PORK", "BACON", "HAM", "TURKEY",
                "SALMON", "FISH", "SHRIMP", "CHEESE", "CHS", "CHEDDAR", "MOZZ", "YOGURT", "YOG", "YGRT", "BUTTER", "BTR",
                "CEREAL", "RICE", "PASTA", "FLOUR", "SUGAR", "JUICE", "JCE", "SODA", "WATER", "CHIPS", "COOKIE", "CRACKER",
                "SNACK", "FROZEN", "FRZN", "SOUP", "SAUCE", "KETCHUP", "MAYO", "MUSTARD", "OLIVE OIL", "VINEGAR", "SPICE",
                "BERRIES", "STRAWB", "BLUEB", "GRAPE", "AVOCADO", "AVO", "CUCUMBER", "PEPPER", "BROCCOLI", "SPINACH",
                "CELERY", "LEMON", "LIME", "MEAT", "STEAK", "GROUND", "GRND", "SAUSAGE", "DELI", "BAGEL", "MUFFIN",
                "TORTILLA", "BEANS", "TOFU", "NUTS", "ALMOND", "PEANUT", "HONEY", "JAM", "CREAM", "ICE CREAM",
                "CHOCOLATE", "CHOC", "CANDY", "TEA", "COFFEE", "OATS", "GRANOLA", "PRODUCE", "BAKERY", "DAIRY", "BRST",
                "BNLS", "VEG", "VEGETABLE", "FRUIT", "WINGS", "MUSHROOM", "GARLIC", "PIZZA", "FLOUR", "BISCUIT",
                "CROISSANT", "CAKE", "PIE", "SALSA", "HUMMUS", "NOODLE", "RAMEN", "CEREAL", "SYRUP", "MAPLE",
            ),
            "dining" to listOf(
                "COMBO", "MEAL", "BURGER", "FRIES", "LATTE", "CAPPUCCINO", "AMERICANO", "ESPRESSO", "DOUBLE DOUBLE",
                "TIMBITS", "TIP", "GRATUITY", "DINE IN", "TAKEOUT", "TAKE OUT", "APPETIZER", "ENTREE", "POUTINE",
            ),
            "household" to listOf(
                "PAPER TOWEL", "TOWEL", "TWL", "TISSUE", "TSU", "TOILET", "BATH TISSUE", "DETERGENT", "DET", "TIDE",
                "BLEACH", "CLEANER", "CLNR", "LYSOL", "DISH", "DSH", "DISH SOAP", "GARBAGE", "TRASH", "FOIL",
                "PLASTIC WRAP", "ZIPLOC", "SPONGE", "BATTERY", "BATTERIES", "LIGHT BULB", "BULB", "CANDLE", "FILTER",
                "FABRIC SOFTENER", "DRYER SHEET", "AIR FRESH", "KLEENEX", "BOUNTY", "CHARMIN", "CASCADE", "GLAD",
                "LAUNDRY", "LDRY", "PAPER PLATE", "NAPKIN", "STORAGE", "HANGER",
            ),
            "personal_care" to listOf(
                "SHAMPOO", "SHMP", "CONDITIONER", "BODY WASH", "SOAP", "DEODORANT", "DEO", "DEOD", "TOOTHPASTE",
                "TTHPST", "TOOTHBRUSH", "FLOSS", "MOUTHWASH", "RAZOR", "SHAVE", "LOTION", "SUNSCREEN", "COSMETIC",
                "MAKEUP", "LIPSTICK", "MASCARA", "NAIL", "HAIR", "COTTON", "TAMPON", "PADS", "DIAPER", "WIPES",
                "COLGATE", "CREST", "DOVE", "GILLETTE", "NIVEA", "OLAY", "MOISTURIZER", "CLEANSER",
            ),
            "health" to listOf(
                "TYLENOL", "ADVIL", "ASPIRIN", "IBUPROFEN", "ACETAMINOPHEN", "VITAMIN", "VIT", "MULTIVIT", "SUPPLEMENT",
                "PRESCRIPTION", "RX", "PHARMACY", "BANDAGE", "BAND AID", "ALLERGY", "REACTINE", "CLARITIN", "COUGH",
                "ANTACID", "TUMS", "THERMOMETER", "PROBIOTIC", "FIRST AID", "TEST KIT", "MEDICINE", "TABLETS", "CAPSULES",
                "LOZENGE", "NASAL", "EYE DROPS",
            ),
            "electronics" to listOf(
                "USB", "CABLE", "CHARGER", "HDMI", "HEADPHONE", "EARBUDS", "SPEAKER", "MOUSE", "KEYBOARD", "MONITOR",
                "LAPTOP", "TABLET", "PHONE CASE", "IPHONE", "SAMSUNG", "SSD", "MEMORY", "SD CARD", "ADAPTER",
                "POWER BANK", "TV", "ROUTER", "PRINTER", "INK", "TONER", "BLUETOOTH", "WIRELESS", "CONSOLE",
            ),
            "clothing" to listOf(
                "SHIRT", "TSHIRT", "TEE", "PANTS", "JEANS", "SHORTS", "DRESS", "SKIRT", "JACKET", "COAT", "SWEATER",
                "HOODIE", "SOCKS", "UNDERWEAR", "BRA", "SHOES", "BOOTS", "SNEAKER", "HAT", "GLOVES", "MITTENS", "SCARF",
                "BELT", "LEGGINGS", "PAJAMA", "TOQUE", "BLOUSE", "VEST",
            ),
        )

        /** Everything bought at these stores goes to that category. */
        private val STRONG_STORES: Map<String, List<String>> = mapOf(
            "dining" to listOf(
                "TIM HORTONS", "TIMS", "MCDONALD", "STARBUCKS", "SUBWAY", "A&W", "WENDY", "BURGER KING", "KFC",
                "PIZZA PIZZA", "DOMINO", "PIZZA HUT", "HARVEY", "MARY BROWN", "POPEYES", "CHIPOTLE", "TACO BELL",
                "BOSTON PIZZA", "SWISS CHALET", "EAST SIDE MARIO", "KELSEY", "SECOND CUP", "CAFE", "RESTAURANT",
                "BISTRO", "GRILL", "PUB", "SUSHI", "DINER", "TAVERN", "EATERY", "KITCHEN", "SKIP THE DISHES", "UBER EATS",
                "DOORDASH", "MONTANA", "CACTUS CLUB", "EARLS", "THE KEG", "FRESHII", "OSMOW", "BARBURRITO", "DAIRY QUEEN",
            ),
            "electronics" to listOf("BEST BUY", "APPLE STORE", "THE SOURCE", "MEMORY EXPRESS", "CANADA COMPUTERS"),
            "clothing" to listOf(
                "WINNERS", "MARSHALLS", "OLD NAVY", "GAP", "H&M", "UNIQLO", "ZARA", "SPORT CHEK", "SPORTCHEK", "ROOTS",
                "MARKS", "LULULEMON", "AMERICAN EAGLE", "ARITZIA", "SIMONS", "LA VIE EN ROSE", "SPORTING LIFE",
            ),
        )

        /** Used only when the item name gives no clue. */
        private val WEAK_STORES: Map<String, List<String>> = mapOf(
            "health" to listOf("SHOPPERS DRUG", "REXALL", "PHARMA", "LONDON DRUGS", "JEAN COUTU", "PHARMAPRIX", "GUARDIAN", "DRUG MART"),
            "groceries" to listOf(
                "LOBLAWS", "NO FRILLS", "NOFRILLS", "SOBEYS", "METRO", "FOOD BASICS", "FRESHCO", "SAFEWAY", "SAVE ON",
                "SAVE-ON", "SUPERSTORE", "ZEHRS", "FORTINOS", "VALU MART", "MAXI", "PROVIGO", "IGA", "FARM BOY", "LONGO",
                "T&T", "COSTCO", "INDEPENDENT", "FOODLAND", "CO OP", "GROCERY", "MARKET", "SUPERMARKET", "WHOLE FOODS",
                "ADONIS", "FOOD", "WALMART",
            ),
            "household" to listOf("HOME DEPOT", "RONA", "LOWE", "CANADIAN TIRE", "DOLLARAMA", "IKEA", "HOME HARDWARE", "HOMESENSE", "STRUCTUBE"),
        )
    }
}
