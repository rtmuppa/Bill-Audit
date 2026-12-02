package ca.billaudit.core

/**
 * Offline help for the short, abbreviated names printed on till receipts.
 *  - [expand] turns "PC BNLS SKNLS CHKN BRST" into "President's Choice Boneless Skinless Chicken Breast"
 *  - [plu] knows common produce PLU codes (4011 -> Bananas; a leading 9 means organic)
 *  - [looksAbbreviated] decides whether it is worth searching online for a better name
 * Online lookups (by barcode or by expanded name) live in ca.billaudit.data.ProductLookup.
 */
object ProductNames {

    private val ABBREVIATIONS: Map<String, String> = mapOf(
        // store brands (Canada)
        "PC" to "President's Choice", "NN" to "No Name", "KS" to "Kirkland Signature", "GV" to "Great Value",
        "CMPL" to "Compliments", "SEL" to "Selection", "LIF" to "Life Brand", "EQ" to "Equate",
        // meat & fish
        "BNLS" to "Boneless", "SKNLS" to "Skinless", "SKLS" to "Skinless", "CHKN" to "Chicken", "CKN" to "Chicken",
        "CHK" to "Chicken", "BRST" to "Breast", "BRS" to "Breast", "THGH" to "Thigh", "THGHS" to "Thighs",
        "DRMSTK" to "Drumsticks", "GRND" to "Ground", "GRD" to "Ground", "BF" to "Beef", "XLEAN" to "Extra Lean",
        "LN" to "Lean", "MED" to "Medium", "PRK" to "Pork", "TNDRLN" to "Tenderloin", "STK" to "Steak",
        "SAUS" to "Sausage", "BCN" to "Bacon", "TRKY" to "Turkey", "SLMN" to "Salmon", "FLT" to "Fillet",
        "SHRMP" to "Shrimp", "ATL" to "Atlantic",
        // dairy & eggs
        "MLK" to "Milk", "HOMO" to "Homogenized", "SKM" to "Skim", "CHS" to "Cheese", "CHED" to "Cheddar",
        "MOZZ" to "Mozzarella", "PARM" to "Parmesan", "SHRD" to "Shredded", "YOG" to "Yogurt", "YGRT" to "Yogurt",
        "YOGRT" to "Yogurt", "GRK" to "Greek", "BTR" to "Butter", "SLTD" to "Salted", "UNSLTD" to "Unsalted",
        "CRM" to "Cream", "SR" to "Sour", "WHPG" to "Whipping", "LG" to "Large", "XL" to "Extra Large",
        "DZ" to "Dozen", "EGGS" to "Eggs",
        // produce
        "ORG" to "Organic", "BAN" to "Banana", "BANS" to "Bananas", "APPL" to "Apple", "APPLS" to "Apples",
        "ORNG" to "Orange", "STRWB" to "Strawberries", "STRAWB" to "Strawberries", "BLUEB" to "Blueberries",
        "BLBRY" to "Blueberries", "RSPB" to "Raspberries", "GRP" to "Grapes", "GRPS" to "Grapes", "AVO" to "Avocado",
        "AVOC" to "Avocado", "TOM" to "Tomato", "TOMS" to "Tomatoes", "POT" to "Potato", "POTS" to "Potatoes",
        "ONI" to "Onion", "ONIONS" to "Onions", "CUC" to "Cucumber", "CUKE" to "Cucumber", "BROC" to "Broccoli",
        "LETT" to "Lettuce", "ROM" to "Romaine", "SPIN" to "Spinach", "CRTS" to "Carrots", "CARR" to "Carrots",
        "MUSH" to "Mushrooms", "PEPP" to "Peppers", "GRN" to "Green", "RD" to "Red", "YLW" to "Yellow",
        "VEG" to "Vegetables", "VEGS" to "Vegetables", "FRT" to "Fruit", "FRSH" to "Fresh",
        // pantry & bakery
        "BRD" to "Bread", "WHT" to "White", "WW" to "Whole Wheat", "WHL" to "Whole", "WHT BRD" to "White Bread",
        "MLTGRN" to "Multigrain", "BGL" to "Bagel", "BGLS" to "Bagels", "TORT" to "Tortillas", "CER" to "Cereal",
        "PNT" to "Peanut", "PB" to "Peanut Butter", "CHOC" to "Chocolate", "CKY" to "Cookies", "CKIES" to "Cookies",
        "CRKR" to "Crackers", "CRKRS" to "Crackers", "CHP" to "Chips", "CHPS" to "Chips", "PSTA" to "Pasta",
        "SPAG" to "Spaghetti", "SCE" to "Sauce", "SSE" to "Sauce", "FLR" to "Flour", "SGR" to "Sugar",
        "OLV" to "Olive", "VEG OIL" to "Vegetable Oil", "FRZ" to "Frozen", "FRZN" to "Frozen", "ASST" to "Assorted",
        "ASSTD" to "Assorted", "SLCD" to "Sliced", "ORIG" to "Original", "RDC" to "Reduced", "SOD" to "Sodium",
        "LS" to "Low Sodium", "GF" to "Gluten Free", "UNSWT" to "Unsweetened", "SWT" to "Sweet",
        // drinks
        "JCE" to "Juice", "JC" to "Juice", "OJ" to "Orange Juice", "SPRK" to "Sparkling", "WTR" to "Water",
        "BTL" to "Bottle", "BTLS" to "Bottles", "CN" to "Can", "CNS" to "Cans", "COF" to "Coffee", "GRND COF" to "Ground Coffee",
        "DECAF" to "Decaf", "BEV" to "Beverage",
        // household & personal care
        "BTH" to "Bath", "TSU" to "Tissue", "TISS" to "Tissue", "TP" to "Toilet Paper", "PPR" to "Paper",
        "TWL" to "Towel", "TWLS" to "Towels", "DET" to "Detergent", "LDRY" to "Laundry", "DSH" to "Dish",
        "DISHWSH" to "Dishwasher", "CLNR" to "Cleaner", "GRBG" to "Garbage", "BGS" to "Bags", "FOIL" to "Foil",
        "SHMP" to "Shampoo", "COND" to "Conditioner", "TTHPST" to "Toothpaste", "TPASTE" to "Toothpaste",
        "TBRSH" to "Toothbrush", "DEO" to "Deodorant", "DEOD" to "Deodorant", "BDY" to "Body", "WSH" to "Wash",
        "LTN" to "Lotion", "VIT" to "Vitamin", "VITS" to "Vitamins", "MULTIVIT" to "Multivitamin", "TAB" to "Tablets",
        "TABS" to "Tablets", "CAPS" to "Capsules",
        // sizes & packs
        "PK" to "Pack", "PKG" to "Package", "CT" to "Count", "EA" to "Each", "SM" to "Small", "REG" to "Regular",
        "FAM" to "Family", "VAL" to "Value",
    )

    /** Common produce PLU codes (IFPS). A 5-digit code starting with 9 is the organic version. */
    private val PLU: Map<String, String> = mapOf(
        "4011" to "Bananas", "4046" to "Hass Avocado (small)", "4225" to "Hass Avocado (large)",
        "4062" to "Cucumber", "4065" to "Green Bell Pepper", "4088" to "Red Bell Pepper",
        "4072" to "Russet Potatoes", "4087" to "Roma Tomatoes", "4664" to "Tomatoes on the Vine",
        "4131" to "Fuji Apple", "4017" to "Granny Smith Apple", "4016" to "Red Delicious Apple",
        "3283" to "Honeycrisp Apple", "4012" to "Navel Orange", "4048" to "Limes", "4053" to "Lemons",
        "4060" to "Broccoli", "4562" to "Carrots",
    )

    fun plu(code: String?): String? {
        if (code == null) return null
        if (code.length == 5 && code.startsWith("9")) return PLU[code.substring(1)]?.let { "Organic $it" }
        return PLU[code]
    }

    /** True for codes that public product databases can resolve: UPC-A/E, EAN-8/13, GTIN-14, or 11-digit UPC without check digit. */
    fun isBarcode(code: String?): Boolean = barcodeCandidates(code).isNotEmpty()

    /**
     * Barcode spellings to try online. Loblaws-family receipts print the UPC without its check digit
     * (11 digits), so the check digit is added back: 06038318640 -> 060383186402.
     */
    fun barcodeCandidates(code: String?): List<String> {
        if (code == null || code.any { !it.isDigit() }) return emptyList()
        return when (code.length) {
            8, 13, 14 -> listOf(code)
            12 -> listOf(code, "0$code")
            11 -> { val upc = code + upcCheckDigit(code); listOf(upc, "0$upc") }
            else -> emptyList()
        }
    }

    fun upcCheckDigit(first11: String): Int {
        val d = first11.map { it - '0' }
        val odd = d.filterIndexed { i, _ -> i % 2 == 0 }.sum()
        val even = d.filterIndexed { i, _ -> i % 2 == 1 }.sum()
        return (10 - (odd * 3 + even) % 10) % 10
    }

    /** Expands known receipt abbreviations word by word. Unknown words are kept as printed. */
    fun expand(receiptText: String): String {
        val words = receiptText.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            val two = if (i + 1 < words.size) "${words[i]} ${words[i + 1]}".uppercase() else null
            val twoHit = two?.let { ABBREVIATIONS[it] }
            if (twoHit != null) { out += twoHit; i += 2; continue }
            val w = words[i]
            val key = w.uppercase().trim('.', ',', '*')
            out += ABBREVIATIONS[key] ?: titleCase(w)
            i++
        }
        return out.joinToString(" ")
    }

    /**
     * Receipt text worth looking up: mostly short, vowel-less or known-abbreviated tokens, e.g. "BNLS CHKN BRST",
     * "GV SPRK WTR". Plain names like "BANANAS" or "Milk 2% 4L" return false.
     */
    fun looksAbbreviated(text: String): Boolean {
        val words = text.uppercase().split(Regex("""[\s/]+""")).map { it.trim('.', ',', '*') }
            .filter { w -> w.any { it.isLetter() } && w.none { it.isDigit() } }
        if (words.isEmpty()) return false
        val shortOrCoded = words.count { w ->
            w in ABBREVIATIONS || (w.length <= 5 && w.none { it in "AEIOU" }) || w.length <= 2
        }
        return shortOrCoded * 2 >= words.size
    }

    /** Share of words in [a] that also appear in [b] — used to sanity-check online search results. */
    fun overlap(a: String, b: String): Double {
        fun words(s: String) = s.lowercase().split(Regex("""[^a-z0-9]+""")).filter { it.length >= 3 }.toSet()
        val wa = words(a)
        if (wa.isEmpty()) return 0.0
        val wb = words(b)
        return wa.count { w -> wb.any { it.startsWith(w) || w.startsWith(it) } }.toDouble() / wa.size
    }

    private fun titleCase(w: String): String =
        if (w.any { it.isDigit() } || w.length <= 1) w
        else w.lowercase().replaceFirstChar { it.uppercase() }
}
