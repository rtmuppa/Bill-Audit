package ca.billaudit.ui

import android.app.Application
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ca.billaudit.core.Categorizer
import ca.billaudit.core.Money
import ca.billaudit.core.ReceiptParser
import ca.billaudit.data.CategoryEntity
import ca.billaudit.data.ItemEntity
import ca.billaudit.data.ReceiptEntity
import ca.billaudit.data.Repository
import ca.billaudit.ocr.ReceiptOcr
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

data class DraftItem(
    val key: Long,
    val name: String,
    /** Text as printed on the bill. */
    val receiptText: String,
    val code: String?,
    val nameSource: String?,
    val price: String,
    val quantity: Double?,
    val categoryId: Long,
    /** What the app proposed; if the user changes name/category we learn from it. */
    val suggestedName: String,
    val suggestedCategoryId: Long,
    val lookingUp: Boolean = false,
    /** The price couldn't be read clearly from the photo; the user should compare it with the bill. */
    val needsCheck: Boolean = false,
)

data class ReviewState(
    val loading: Boolean = true,
    val isNew: Boolean = true,
    val store: String = "",
    val date: LocalDate = LocalDate.now(),
    val subtotal: String = "",
    val tax: String = "",
    val total: String = "",
    val items: List<DraftItem> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val imagePath: String? = null,
    val rawText: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val message: String? = null,
    val lookupsPending: Int = 0,
    val saving: Boolean = false,
) {
    val itemsSumCents: Long get() = items.sumOf { Money.parse(it.price) ?: 0L }
    val toCheck: List<DraftItem> get() = items.filter { it.needsCheck }
    val expectedItemsCents: Long?
        get() = Money.parse(subtotal) ?: Money.parse(total)?.let { it - (Money.parse(tax) ?: 0L) }
}

class ReviewViewModel(
    private val repo: Repository,
    private val app: Application,
    private val imagePath: String?,
    private val billId: Long,
) : ViewModel() {
    private val _state = MutableStateFlow(ReviewState(imagePath = imagePath, isNew = billId <= 0))
    val state: StateFlow<ReviewState> = _state.asStateFlow()
    private var nextKey = 1L
    private lateinit var categorizer: Categorizer

    init { viewModelScope.launch { load() } }

    private suspend fun load() {
        val cats = repo.categoriesOnce()
        categorizer = repo.categorizer()
        val other = cats.firstOrNull { it.defaultKey == "other" }?.id ?: cats.firstOrNull()?.id ?: 0L
        _state.update { it.copy(categories = cats) }

        when {
            billId > 0 -> {
                val bill = repo.receipt(billId)
                if (bill == null) { _state.update { it.copy(loading = false, message = "This bill no longer exists.") }; return }
                val r = bill.receipt
                _state.update {
                    it.copy(
                        loading = false,
                        store = r.store,
                        date = LocalDate.ofEpochDay(r.dateEpochDay),
                        subtotal = r.subtotalCents?.let(Money::plain).orEmpty(),
                        tax = r.taxCents?.let(Money::plain).orEmpty(),
                        total = Money.plain(r.totalCents),
                        imagePath = r.imagePath,
                        rawText = r.rawText,
                        createdAt = r.createdAt,
                        items = bill.items.map { i ->
                            DraftItem(
                                key = nextKey++, name = i.name, receiptText = i.receiptText, code = i.code, nameSource = i.nameSource,
                                price = Money.plain(i.priceCents), quantity = i.quantity, categoryId = i.categoryId,
                                suggestedName = i.name, suggestedCategoryId = i.categoryId,
                            )
                        },
                    )
                }
            }
            imagePath != null -> {
                val reading = runCatching { ReceiptOcr.read(app, File(imagePath)) }.getOrNull()
                if (reading == null) {
                    _state.update { it.copy(loading = false, items = listOf(blankItem(other)), message = "Couldn't read this photo. You can type the items in below, or retake the photo flat and in good light.") }
                    return
                }
                val rows = reading.rows
                val parsed = reading.parsed
                val items = parsed.items.map { p ->
                    val cat = categorizer.categorize(p.name, parsed.store)
                    DraftItem(
                        key = nextKey++, name = p.name, receiptText = p.name, code = p.code, nameSource = null,
                        price = if (p.needsCheck && p.priceCents == 0L) "" else Money.plain(p.priceCents),
                        quantity = p.quantity, categoryId = cat,
                        suggestedName = p.name, suggestedCategoryId = cat, lookingUp = true, needsCheck = p.needsCheck,
                    )
                }
                _state.update {
                    it.copy(
                        loading = false,
                        store = parsed.store.orEmpty(),
                        date = parsed.date ?: LocalDate.now(),
                        subtotal = parsed.subtotalCents?.let(Money::plain).orEmpty(),
                        tax = parsed.taxCents?.let(Money::plain).orEmpty(),
                        total = parsed.totalCents?.let(Money::plain).orEmpty(),
                        items = items.ifEmpty { listOf(blankItem(other)) },
                        rawText = rows.joinToString("\n"),
                        lookupsPending = items.size,
                        message = when {
                            items.isEmpty() -> "No items were recognised on this bill. Check the photo, or type the items in."
                            parsed.date != null && parsed.date.isBefore(LocalDate.now().minusMonths(2)) ->
                                "This bill is dated ${parsed.date.format(dateFormat)}, so it will be filed under that month. Change the date below if that's wrong."
                            else -> null
                        },
                    )
                }
                lookUpFullNames(items, parsed.store)
            }
            else -> _state.update { it.copy(loading = false, items = listOf(blankItem(other))) }
        }
    }

    /** Replaces short receipt names with full product names, one item at a time, as results arrive. */
    private suspend fun lookUpFullNames(items: List<DraftItem>, parsedStore: String?) {
        for (item in items) {
            val result = runCatching { repo.lookup.resolve(item.receiptText, item.code) }.getOrNull()
            _state.update { s ->
                s.copy(
                    lookupsPending = (s.lookupsPending - 1).coerceAtLeast(0),
                    items = s.items.map { d ->
                        if (d.key != item.key) return@map d
                        var u = d.copy(lookingUp = false)
                        if (result != null && d.name == d.suggestedName) {
                            u = u.copy(name = result.name, suggestedName = result.name, nameSource = result.source)
                        }
                        if (result != null && d.categoryId == d.suggestedCategoryId) {
                            val cat = categorizer.categorize(u.name, s.store.ifBlank { parsedStore.orEmpty() }, d.receiptText, result.categoryKey)
                            u = u.copy(categoryId = cat, suggestedCategoryId = cat)
                        }
                        u
                    },
                )
            }
        }
    }

    private fun blankItem(categoryId: Long) = DraftItem(
        key = nextKey++, name = "", receiptText = "", code = null, nameSource = null, price = "", quantity = null,
        categoryId = categoryId, suggestedName = "", suggestedCategoryId = categoryId,
    )

    fun setStore(v: String) = _state.update { it.copy(store = v) }
    fun setDate(v: LocalDate) = _state.update { it.copy(date = v) }
    fun setSubtotal(v: String) = _state.update { it.copy(subtotal = v) }
    fun setTax(v: String) = _state.update { it.copy(tax = v) }
    fun setTotal(v: String) = _state.update { it.copy(total = v) }
    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun updateItem(key: Long, change: (DraftItem) -> DraftItem) =
        _state.update { s -> s.copy(items = s.items.map { if (it.key == key) change(it) else it }) }

    fun removeItem(key: Long) = _state.update { s -> s.copy(items = s.items.filterNot { it.key == key }) }

    fun addItem() = _state.update { s ->
        val other = s.categories.firstOrNull { it.defaultKey == "other" }?.id ?: s.categories.firstOrNull()?.id ?: 0L
        s.copy(items = s.items + blankItem(other))
    }

    fun save(onDone: () -> Unit) {
        val s = _state.value
        if (s.saving) return
        val blank = s.items.filter { it.price.isBlank() && (it.name.isNotBlank() || it.receiptText.isNotBlank()) }
        if (blank.isNotEmpty()) {
            _state.update {
                it.copy(message = "${blank.size} item${if (blank.size == 1) " has" else "s have"} no price yet " +
                    "(highlighted in red). Enter the price from the photo, or remove the item.")
            }
            return
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            val items = s.items.mapNotNull { d ->
                val cents = Money.parse(d.price) ?: return@mapNotNull null
                val name = d.name.trim().ifBlank { d.receiptText.trim() }.ifBlank { "Item" }
                ItemEntity(
                    receiptId = 0,
                    name = name,
                    receiptText = d.receiptText.trim().ifBlank { name },
                    code = d.code,
                    nameSource = if (d.name != d.suggestedName) "You" else d.nameSource,
                    priceCents = cents,
                    quantity = d.quantity,
                    categoryId = d.categoryId,
                )
            }
            val tax = Money.parse(s.tax)
            val total = Money.parse(s.total) ?: (items.sumOf { it.priceCents } + (tax ?: 0L))
            repo.saveReceipt(
                ReceiptEntity(
                    id = if (billId > 0) billId else 0,
                    store = s.store.trim().ifBlank { "Unknown store" },
                    dateEpochDay = s.date.toEpochDay(),
                    subtotalCents = Money.parse(s.subtotal),
                    taxCents = tax,
                    totalCents = total,
                    imagePath = s.imagePath,
                    rawText = s.rawText,
                    createdAt = s.createdAt,
                ),
                items,
            )
            // Learn from corrections so the next bill needs fewer of them.
            s.items.forEach { d ->
                val receiptText = d.receiptText.trim()
                if (d.categoryId != d.suggestedCategoryId) repo.learnCategory(d.name, receiptText, d.categoryId)
                if (d.name.isNotBlank() && d.name != d.suggestedName && receiptText.isNotBlank() && !receiptText.equals(d.name.trim(), true)) {
                    repo.lookup.rememberUserName(receiptText, d.code, d.name.trim())
                }
            }
            onDone()
        }
    }

    /** Deletes a saved bill, or throws away a scan that hasn't been saved yet. */
    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            if (billId > 0) repo.deleteReceipt(billId)
            else _state.value.imagePath?.let { runCatching { File(it).delete() } }
            onDone()
        }
    }
}

private val dateFormat = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.CANADA)
private const val DAY_MS = 86_400_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(repo: Repository, imagePath: String?, billId: Long, onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: ReviewViewModel = viewModel { ReviewViewModel(repo, app, imagePath, billId) }
    val state by vm.state.collectAsStateWithLifecycle()
    var showDatePicker by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var photoExpanded by remember { mutableStateOf(false) }
    var showRaw by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state.isNew) "Review bill" else "Edit bill") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Outlined.Delete, if (state.isNew) "Discard this scan" else "Delete bill")
                    }
                },
            )
        },
        bottomBar = {
            if (!state.loading) {
                Surface(tonalElevation = 3.dp) {
                    Button(
                        onClick = { vm.save(onDone) },
                        enabled = !state.saving,
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    ) { Text(if (state.saving) "Saving…" else "Save bill") }
                }
            }
        },
    ) { padding ->
        if (state.loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Reading your bill…")
                    Text(
                        "Long bills are read in sections for accuracy. This can take 10–20 seconds.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            return@Scaffold
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.message?.let { msg ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(msg, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
                            IconButton(onClick = vm::dismissMessage) { Icon(Icons.Outlined.Close, "Dismiss") }
                        }
                    }
                }
            }

            state.imagePath?.let { path ->
                item {
                    AsyncImage(
                        model = File(path),
                        contentDescription = "Bill photo",
                        contentScale = if (photoExpanded) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(if (photoExpanded) 520.dp else 160.dp)
                            .clip(RoundedCornerShape(12.dp)).clickable { photoExpanded = !photoExpanded }.animateContentSize(),
                    )
                }
            }

            item {
                OutlinedTextField(state.store, vm::setStore, label = { Text("Store") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            item {
                OutlinedTextField(
                    value = state.date.format(dateFormat), onValueChange = {}, readOnly = true, label = { Text("Date") },
                    trailingIcon = { IconButton(onClick = { showDatePicker = true }) { Icon(Icons.Outlined.CalendarMonth, "Pick date") } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MoneyField("Subtotal", state.subtotal, vm::setSubtotal, Modifier.weight(1f))
                    MoneyField("Tax", state.tax, vm::setTax, Modifier.weight(1f))
                    MoneyField("Total", state.total, vm::setTotal, Modifier.weight(1f))
                }
            }
            item { TotalsCheck(state) }
            if (state.toCheck.isNotEmpty()) item { CheckBanner(state) }

            if (state.lookupsPending > 0) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Looking up full product names online… ${state.lookupsPending} left",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Items (${state.items.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::addItem) {
                        Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("Add item")
                    }
                }
            }
            items(state.items, key = { it.key }) { item ->
                ItemCard(
                    item = item,
                    store = state.store,
                    categories = state.categories,
                    onChange = { change -> vm.updateItem(item.key, change) },
                    onRemove = { vm.removeItem(item.key) },
                )
            }

            if (state.rawText.isNotBlank()) {
                item {
                    Column {
                        TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Hide scanned text" else "Show scanned text") }
                        if (showRaw) {
                            Text(state.rawText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = state.date.toEpochDay() * DAY_MS)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { vm.setDate(LocalDate.ofEpochDay(it / DAY_MS)) }
                    showDatePicker = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancel") } },
        ) { DatePicker(state = pickerState) }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (state.isNew) "Discard this scan?" else "Delete this bill?") },
            text = { Text(if (state.isNew) "Nothing will be saved." else "The bill, its items and its photo will be removed.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.delete(onDone) }) { Text(if (state.isNew) "Discard" else "Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun MoneyField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        prefix = { Text("$") },
        isError = isError,
        supportingText = supporting?.let { t -> { Text(t) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

/** Explains the highlighted prices and how much they should add up to. */
@Composable
private fun CheckBanner(state: ReviewState) {
    val n = state.toCheck.size
    val expected = state.expectedItemsCents
    val confirmed = state.items.filter { !it.needsCheck }.sumOf { Money.parse(it.price) ?: 0L }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "$n price${if (n == 1) "" else "s"} couldn't be read clearly",
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Text(
                "They're highlighted in red below. Compare them with the photo (tap it to enlarge) and type the right amount." +
                    (expected?.let { e ->
                        val left = e - confirmed
                        if (left > 0) " Together they should come to ${Money.format(left)}." else ""
                    } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun TotalsCheck(state: ReviewState) {
    val expected = state.expectedItemsCents ?: return
    val diff = expected - state.itemsSumCents
    val ok = abs(diff) <= 5
    val color = if (ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber, null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            if (ok) "Items add up to the bill (${Money.format(state.itemsSumCents)})"
            else "Items add up to ${Money.format(state.itemsSumCents)} but the bill says ${Money.format(expected)} before tax. " +
                if (diff > 0) "An item may be missing (${Money.format(diff)})." else "Check for a misread price (${Money.format(-diff)} too much).",
            color = color,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ItemCard(
    item: DraftItem,
    store: String,
    categories: List<CategoryEntity>,
    onChange: ((DraftItem) -> DraftItem) -> Unit,
    onRemove: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    OutlinedCard(
        Modifier.fillMaxWidth(),
        border = if (item.needsCheck) BorderStroke(2.dp, MaterialTheme.colorScheme.error) else CardDefaults.outlinedCardBorder(),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = item.name,
                    onValueChange = { v -> onChange { it.copy(name = v) } },
                    label = { Text("Item") },
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRemove) { Icon(Icons.Outlined.Delete, "Remove item") }
            }

            if (item.receiptText.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val origin = buildString {
                        append("On bill: ").append(item.receiptText)
                        item.code?.let { append(" · #").append(it) }
                        item.nameSource?.let { append(" · name from ").append(it) }
                    }
                    Text(
                        origin,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (item.lookingUp) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    IconButton(onClick = {
                        val q = listOf(store, item.receiptText, item.code.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
                        uriHandler.openUri("https://www.google.com/search?q=" + Uri.encode(q))
                    }) { Icon(Icons.Outlined.TravelExplore, "Search the web for this item") }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                MoneyField(
                    "Price", item.price, { v -> onChange { it.copy(price = v, needsCheck = false) } }, Modifier.width(130.dp),
                    isError = item.needsCheck,
                    supporting = if (item.needsCheck) (if (item.price.isBlank()) "Not readable" else "Check this") else null,
                )
                Spacer(Modifier.width(10.dp))
                CategoryPicker(categories, item.categoryId) { id -> onChange { it.copy(categoryId = id) } }
            }
            item.quantity?.let { q ->
                Text(
                    "Quantity: ${if (q % 1.0 == 0.0) q.toInt().toString() else "%.3f".format(q)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun CategoryPicker(categories: List<CategoryEntity>, selectedId: Long, onSelect: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val selected = categories.firstOrNull { it.id == selectedId }
    Box {
        AssistChip(
            onClick = { open = true },
            label = { Text(selected?.name ?: "Category", maxLines = 1, fontWeight = FontWeight.Medium) },
            leadingIcon = { selected?.let { ColorDot(it.color) } },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            categories.forEach { c ->
                DropdownMenuItem(
                    text = { Text(c.name) },
                    leadingIcon = { ColorDot(c.color) },
                    onClick = { onSelect(c.id); open = false },
                )
            }
        }
    }
}
