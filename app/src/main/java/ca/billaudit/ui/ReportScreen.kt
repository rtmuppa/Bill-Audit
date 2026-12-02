package ca.billaudit.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ca.billaudit.core.AuditReport
import ca.billaudit.core.CategoryLine
import ca.billaudit.core.Finding
import ca.billaudit.core.Money
import ca.billaudit.core.Severity
import ca.billaudit.data.Repository
import ca.billaudit.pdf.ReportPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class ReportViewModel(private val repo: Repository, initialMonth: YearMonth) : ViewModel() {
    val month = MutableStateFlow(initialMonth)

    /** Rebuilt whenever the month changes or a bill/category is edited. */
    val report: StateFlow<AuditReport?> = month.flatMapLatest { m ->
        combine(repo.receiptsForMonth(m), repo.categories) { _, _ -> m }.mapLatest { repo.buildAudit(it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun previousMonth() { month.value = month.value.minusMonths(1) }
    fun nextMonth() { if (month.value < YearMonth.now()) month.value = month.value.plusMonths(1) }
}

private val shortDay = DateTimeFormatter.ofPattern("MMM d", Locale.CANADA)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen(repo: Repository, initialMonth: YearMonth, onBack: () -> Unit) {
    val vm: ReportViewModel = viewModel { ReportViewModel(repo, initialMonth) }
    val month by vm.month.collectAsStateWithLifecycle()
    val report by vm.report.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val r = report
        if (uri != null && r != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val file = ReportPdf.write(context, r)
                    context.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
                }.isSuccess
            }
            snackbar.showSnackbar(if (ok) "PDF saved" else "Couldn't save the PDF")
        }
    }

    fun sharePdf(r: AuditReport) = scope.launch {
        val file = withContext(Dispatchers.IO) { ReportPdf.write(context, r) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Bill audit – ${r.month.format(monthTitle)}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share audit report"))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audit report") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    val r = report
                    if (r != null && r.receiptCount > 0) {
                        IconButton(onClick = { saveLauncher.launch("Bill-Audit-${r.month}.pdf") }) { Icon(Icons.Outlined.Download, "Save PDF") }
                        IconButton(onClick = { sharePdf(r) }) { Icon(Icons.Outlined.Share, "Share PDF") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { MonthSwitcher(month, vm::previousMonth, vm::nextMonth) }
            val r = report
            when {
                r == null || r.month != month -> item {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                r.receiptCount == 0 -> item {
                    Text(
                        "No bills recorded for ${month.format(monthTitle)}.",
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    item { Overview(r) }
                    item { SectionTitle("Spending by category") }
                    item { CategoryTable(r.categories) }
                    item { SectionTitle("Findings") }
                    if (r.findings.isEmpty()) {
                        item { Text("No issues found. Every bill adds up and nothing looks unusual.") }
                    } else {
                        items(r.findings) { FindingCard(it) }
                    }
                    if (r.topItems.isNotEmpty()) {
                        item { SectionTitle("Largest items") }
                        item {
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    r.topItems.forEach { i ->
                                        Row {
                                            Column(Modifier.weight(1f)) {
                                                Text(i.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${i.store} · ${i.date.format(shortDay)} · ${i.categoryName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text(Money.format(i.priceCents), fontWeight = FontWeight.Medium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { SectionTitle("Stores") }
                    item {
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                r.stores.forEach { s ->
                                    Row {
                                        Text(s.store, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${s.visits}× ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(Money.format(s.totalCents), fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Overview(r: AuditReport) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Total spent", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(Money.format(r.totalCents), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
            r.changePct?.let { pct ->
                val up = pct >= 0
                Text(
                    "${if (up) "▲" else "▼"} ${"%.0f".format(kotlin.math.abs(pct))}% vs last month (${Money.format(r.previousTotalCents)})",
                    color = if (up) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Stat("Bills", r.receiptCount.toString(), Modifier.weight(1f))
                Stat("Items", r.itemCount.toString(), Modifier.weight(1f))
                Stat("Tax paid", Money.format(r.taxCents), Modifier.weight(1f))
                Stat("Per day", Money.format(r.dailyAverageCents), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun CategoryTable(lines: List<CategoryLine>) {
    val max = lines.maxOfOrNull { it.amountCents }?.coerceAtLeast(1) ?: 1
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            lines.forEachIndexed { index, line ->
                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ColorDot(line.category.color)
                    Spacer(Modifier.width(8.dp))
                    Text(line.category.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Text(Money.format(line.amountCents), fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.size(6.dp))
                ShareBar(line.amountCents.toFloat() / max, line.category.color)
                Spacer(Modifier.size(4.dp))
                val parts = buildList {
                    add("${"%.0f".format(line.sharePct)}% of items")
                    add("${line.itemCount} items")
                    line.changePct?.let { add("${if (it >= 0) "+" else ""}${"%.0f".format(it)}% vs last month") }
                    line.category.budgetCents?.let { b ->
                        add(line.overBudgetCents?.let { "${Money.format(it)} over budget" } ?: "${Money.format(b - line.amountCents)} of budget left")
                    }
                }
                Text(
                    parts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (line.overBudgetCents != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FindingCard(f: Finding) {
    val (icon, color) = when (f.severity) {
        Severity.ALERT -> Icons.Outlined.ErrorOutline to MaterialTheme.colorScheme.error
        Severity.WARNING -> Icons.Outlined.WarningAmber to Color(0xFFEF6C00)
        Severity.INFO -> Icons.Outlined.Info to MaterialTheme.colorScheme.primary
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp)) {
            Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(f.title, fontWeight = FontWeight.SemiBold)
                Text(f.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
