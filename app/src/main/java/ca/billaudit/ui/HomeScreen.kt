package ca.billaudit.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ca.billaudit.core.Money
import ca.billaudit.data.CategoryEntity
import ca.billaudit.data.Repository
import ca.billaudit.ocr.ImageStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

data class BillSummary(val id: Long, val store: String, val date: LocalDate, val totalCents: Long, val itemCount: Int, val colors: List<Long>)
data class CategoryTotal(val category: CategoryEntity, val cents: Long)
data class HomeState(
    val month: YearMonth = YearMonth.now(),
    val totalCents: Long = 0,
    val categoryTotals: List<CategoryTotal> = emptyList(),
    val bills: List<BillSummary> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(private val repo: Repository) : ViewModel() {
    private val month = MutableStateFlow(YearMonth.now())

    val state: StateFlow<HomeState> = month.flatMapLatest { m ->
        combine(repo.receiptsForMonth(m), repo.categories) { bills, cats ->
            val byId = cats.associateBy { it.id }
            val itemsByCat = bills.flatMap { it.items }.groupBy { it.categoryId }
            HomeState(
                month = m,
                totalCents = bills.sumOf { it.receipt.totalCents },
                categoryTotals = cats.map { c -> CategoryTotal(c, itemsByCat[c.id].orEmpty().sumOf { it.priceCents }) }
                    .filter { it.cents != 0L }.sortedByDescending { it.cents },
                bills = bills.map { b ->
                    BillSummary(
                        id = b.receipt.id,
                        store = b.receipt.store,
                        date = LocalDate.ofEpochDay(b.receipt.dateEpochDay),
                        totalCents = b.receipt.totalCents,
                        itemCount = b.items.size,
                        colors = b.items.groupBy { it.categoryId }.entries.sortedByDescending { e -> e.value.sumOf { it.priceCents } }
                            .take(4).mapNotNull { byId[it.key]?.color },
                    )
                },
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeState())

    fun previousMonth() { month.value = month.value.minusMonths(1) }
    fun nextMonth() { if (month.value < YearMonth.now()) month.value = month.value.plusMonths(1) }
    fun deleteBill(id: Long) { viewModelScope.launch { repo.deleteReceipt(id) } }
}

private val dayFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.CANADA)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repo: Repository,
    onOpenBill: (Long) -> Unit,
    onScanned: (String) -> Unit,
    onAddManually: () -> Unit,
    onReport: (String) -> Unit,
    onCategories: () -> Unit,
) {
    val vm: HomeViewModel = viewModel { HomeViewModel(repo) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingPhoto by rememberSaveable { mutableStateOf<String?>(null) }
    var billToDelete by remember { mutableStateOf<BillSummary?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = pendingPhoto
        pendingPhoto = null
        if (saved && path != null) onScanned(path) else path?.let { File(it).delete() }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { ImageStore.importFromUri(context, uri)?.let(onScanned) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Bill Audit") },
                actions = {
                    IconButton(onClick = onCategories) { Icon(Icons.Outlined.Category, "Categories & budgets") }
                    IconButton(onClick = { onReport(state.month.toString()) }) { Icon(Icons.Outlined.Assessment, "Audit report") }
                },
            )
        },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SmallFloatingActionButton(onClick = onAddManually) { Icon(Icons.Outlined.EditNote, "Enter a bill by hand") }
                SmallFloatingActionButton(onClick = {
                    pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Icon(Icons.Outlined.PhotoLibrary, "Pick a bill photo") }
                ExtendedFloatingActionButton(
                    onClick = {
                        val (path, uri) = ImageStore.newPhoto(context)
                        pendingPhoto = path
                        takePicture.launch(uri)
                    },
                    icon = { Icon(Icons.Outlined.PhotoCamera, null) },
                    text = { Text("Scan bill") },
                )
            }
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 200.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { MonthSwitcher(state.month, vm::previousMonth, vm::nextMonth) }
            item { SpendingCard(state, onReport = { onReport(state.month.toString()) }) }
            if (state.bills.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Outlined.ReceiptLong, null, tint = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(8.dp))
                        Text("No bills this month yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Tap Scan bill and photograph a receipt. Lay it flat in good light.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                item { Text("Bills", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(state.bills, key = { it.id }) { bill ->
                    BillRow(bill, onClick = { onOpenBill(bill.id) }, onDelete = { billToDelete = bill })
                }
            }
        }
    }

    billToDelete?.let { bill ->
        AlertDialog(
            onDismissRequest = { billToDelete = null },
            title = { Text("Delete this bill?") },
            text = { Text("${bill.store} · ${bill.date.format(dayFormat)} · ${Money.format(bill.totalCents)}\n\nThe bill, its items and its photo will be removed.") },
            confirmButton = { TextButton(onClick = { vm.deleteBill(bill.id); billToDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { billToDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SpendingCard(state: HomeState, onReport: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Spent this month", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(Money.format(state.totalCents), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
            Text("${state.bills.size} bills", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val max = state.categoryTotals.maxOfOrNull { it.cents }?.coerceAtLeast(1) ?: 1
            state.categoryTotals.forEach { ct ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(ct.category.color)
                        Spacer(Modifier.width(8.dp))
                        Text(ct.category.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(Money.format(ct.cents), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                    ShareBar(ct.cents.toFloat() / max, ct.category.color)
                }
            }
            if (state.bills.isNotEmpty()) {
                Text(
                    "See full audit report →",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clickable(onClick = onReport).padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun BillRow(bill: BillSummary, onClick: () -> Unit, onDelete: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(bill.store, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${bill.date.format(dayFormat)} · ${bill.itemCount} items",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    bill.colors.forEach { ColorDot(it, 8) }
                }
            }
            Text(Money.format(bill.totalCents), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, "Delete bill", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
