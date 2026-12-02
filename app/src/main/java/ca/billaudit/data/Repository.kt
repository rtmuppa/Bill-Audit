package ca.billaudit.data

import androidx.room.withTransaction
import ca.billaudit.core.AuditCategory
import ca.billaudit.core.AuditEngine
import ca.billaudit.core.AuditItem
import ca.billaudit.core.AuditReceipt
import ca.billaudit.core.AuditReport
import ca.billaudit.core.Categorizer
import ca.billaudit.core.DefaultCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.YearMonth

class Repository(private val db: AppDatabase) {
    private val dao = db.dao()
    val lookup = ProductLookup(dao)

    private val seedLock = Mutex()

    val categories: Flow<List<CategoryEntity>> = dao.categories()
    suspend fun categoriesOnce(): List<CategoryEntity> {
        ensureDefaultCategories()
        return dao.categoriesOnce()
    }

    /** Creates the built-in categories on first launch (safe to call from several places at once). */
    suspend fun ensureDefaultCategories() = seedLock.withLock {
        if (dao.categoryCount() > 0) return@withLock
        dao.insertCategories(DefaultCategory.entries.mapIndexed { i, c ->
            CategoryEntity(name = c.label, color = c.color, defaultKey = c.key, sortOrder = i)
        })
    }

    fun receiptsForMonth(month: YearMonth): Flow<List<ReceiptWithItems>> =
        dao.receiptsBetween(month.atDay(1).toEpochDay(), month.atEndOfMonth().toEpochDay())

    suspend fun receipt(id: Long): ReceiptWithItems? = dao.receipt(id)

    suspend fun categorizer(): Categorizer {
        val cats = categoriesOnce()
        val keyToId = cats.mapNotNull { c -> c.defaultKey?.let { it to c.id } }.toMap()
        val other = cats.firstOrNull { it.defaultKey == DefaultCategory.OTHER.key } ?: cats.last()
        return Categorizer(keyToId, dao.rules().associate { it.pattern to it.categoryId }, other.id)
    }

    /** Inserts a new bill or replaces an existing one (id > 0). Returns the bill id. */
    suspend fun saveReceipt(receipt: ReceiptEntity, items: List<ItemEntity>): Long = db.withTransaction {
        val id = if (receipt.id > 0) {
            dao.updateReceipt(receipt); dao.deleteItemsFor(receipt.id); receipt.id
        } else {
            dao.insertReceipt(receipt)
        }
        dao.insertItems(items.map { it.copy(id = 0, receiptId = id) })
        id
    }

    /** Deletes a bill, its items and its photo. */
    suspend fun deleteReceipt(id: Long) {
        val path = dao.receipt(id)?.receipt?.imagePath
        dao.deleteReceipt(id)
        path?.let { runCatching { java.io.File(it).delete() } }
    }

    /** The user moved an item to another category: remember it for next time. */
    suspend fun learnCategory(itemName: String, receiptText: String, categoryId: Long) {
        listOf(itemName, receiptText).map { Categorizer.normalize(it) }.filter { it.isNotBlank() }.distinct()
            .forEach { dao.upsertRule(RuleEntity(it, categoryId)) }
    }

    // ---------- categories ----------

    suspend fun addCategory(name: String, color: Long, budgetCents: Long?) {
        val order = (dao.categoriesOnce().maxOfOrNull { it.sortOrder } ?: 0) + 1
        dao.insertCategory(CategoryEntity(name = name, color = color, defaultKey = null, budgetCents = budgetCents, sortOrder = order))
    }

    suspend fun updateCategory(category: CategoryEntity) = dao.updateCategory(category)

    /** Deletes a category; its items and rules move to "Other". "Other" itself can't be deleted. */
    suspend fun deleteCategory(category: CategoryEntity) = db.withTransaction {
        if (category.defaultKey == DefaultCategory.OTHER.key) return@withTransaction
        val other = dao.categoriesOnce().first { it.defaultKey == DefaultCategory.OTHER.key }
        dao.moveItems(category.id, other.id)
        dao.moveRules(category.id, other.id)
        dao.deleteCategory(category)
    }

    // ---------- audit ----------

    suspend fun buildAudit(month: YearMonth, today: LocalDate = LocalDate.now()): AuditReport {
        fun range(from: YearMonth, to: YearMonth) = from.atDay(1).toEpochDay() to to.atEndOfMonth().toEpochDay()
        val (s, e) = range(month, month)
        val (ps, pe) = range(month.minusMonths(1), month.minusMonths(1))
        val (hs, he) = range(month.minusMonths(6), month)
        val cats = dao.categoriesOnce().map {
            AuditCategory(it.id, it.name, it.color, it.budgetCents, it.defaultKey == DefaultCategory.OTHER.key)
        }
        return AuditEngine.build(
            month = month,
            receipts = dao.receiptsBetweenOnce(s, e).map { it.toAudit() },
            previousMonth = dao.receiptsBetweenOnce(ps, pe).map { it.toAudit() },
            history = dao.receiptsBetweenOnce(hs, he).map { it.toAudit() },
            categories = cats,
            today = today,
        )
    }

    private fun ReceiptWithItems.toAudit() = AuditReceipt(
        id = receipt.id,
        store = receipt.store,
        date = LocalDate.ofEpochDay(receipt.dateEpochDay),
        subtotalCents = receipt.subtotalCents,
        taxCents = receipt.taxCents,
        totalCents = receipt.totalCents,
        items = items.map { AuditItem(it.name, it.receiptText, it.priceCents, it.categoryId) },
    )
}
