package ca.billaudit.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: Long,
    /** Built-in category key (see DefaultCategory); null for categories the user created. */
    val defaultKey: String?,
    val budgetCents: Long? = null,
    val sortOrder: Int = 0,
)

@Entity(tableName = "receipts")
data class ReceiptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val store: String,
    val dateEpochDay: Long,
    val subtotalCents: Long?,
    val taxCents: Long?,
    val totalCents: Long,
    val imagePath: String?,
    val rawText: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "items",
    foreignKeys = [ForeignKey(entity = ReceiptEntity::class, parentColumns = ["id"], childColumns = ["receiptId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("receiptId"), Index("categoryId")],
)
data class ItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val receiptId: Long,
    /** Full product name (looked up online, expanded, or typed by the user). */
    val name: String,
    /** The text exactly as printed on the bill, e.g. "PC BNLS SKNLS CHKN BRST". */
    val receiptText: String,
    /** Barcode / PLU / item number printed on the bill, if any. */
    val code: String?,
    /** Where [name] came from, e.g. "Open Food Facts", "UPCitemdb", "Expanded abbreviation", "You". */
    val nameSource: String?,
    val priceCents: Long,
    val quantity: Double?,
    val categoryId: Long,
)

/** Category corrections the user made: normalized item name -> category. */
@Entity(tableName = "rules")
data class RuleEntity(@PrimaryKey val pattern: String, val categoryId: Long)

/** Cache of product names already resolved, so each code / abbreviation is only searched online once. */
@Entity(tableName = "product_names")
data class ProductNameEntity(
    /** "code:<digits>" or "text:<NORMALIZED RECEIPT TEXT>" */
    @PrimaryKey val key: String,
    val fullName: String,
    val source: String,
    val categoryKey: String?,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class ReceiptWithItems(
    @Embedded val receipt: ReceiptEntity,
    @Relation(parentColumn = "id", entityColumn = "receiptId") val items: List<ItemEntity>,
)

@Dao
interface BillDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder, id") fun categories(): Flow<List<CategoryEntity>>
    @Query("SELECT * FROM categories ORDER BY sortOrder, id") suspend fun categoriesOnce(): List<CategoryEntity>
    @Query("SELECT COUNT(*) FROM categories") suspend fun categoryCount(): Int
    @Insert suspend fun insertCategories(categories: List<CategoryEntity>)
    @Insert suspend fun insertCategory(category: CategoryEntity): Long
    @Update suspend fun updateCategory(category: CategoryEntity)
    @Delete suspend fun deleteCategory(category: CategoryEntity)
    @Query("UPDATE items SET categoryId = :to WHERE categoryId = :from") suspend fun moveItems(from: Long, to: Long)
    @Query("UPDATE rules SET categoryId = :to WHERE categoryId = :from") suspend fun moveRules(from: Long, to: Long)

    @Transaction
    @Query("SELECT * FROM receipts WHERE dateEpochDay BETWEEN :from AND :to ORDER BY dateEpochDay DESC, id DESC")
    fun receiptsBetween(from: Long, to: Long): Flow<List<ReceiptWithItems>>

    @Transaction
    @Query("SELECT * FROM receipts WHERE dateEpochDay BETWEEN :from AND :to ORDER BY dateEpochDay DESC, id DESC")
    suspend fun receiptsBetweenOnce(from: Long, to: Long): List<ReceiptWithItems>

    @Transaction @Query("SELECT * FROM receipts WHERE id = :id") suspend fun receipt(id: Long): ReceiptWithItems?
    @Insert suspend fun insertReceipt(receipt: ReceiptEntity): Long
    @Update suspend fun updateReceipt(receipt: ReceiptEntity)
    @Query("DELETE FROM receipts WHERE id = :id") suspend fun deleteReceipt(id: Long)
    @Insert suspend fun insertItems(items: List<ItemEntity>)
    @Query("DELETE FROM items WHERE receiptId = :receiptId") suspend fun deleteItemsFor(receiptId: Long)

    @Query("SELECT * FROM rules") suspend fun rules(): List<RuleEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertRule(rule: RuleEntity)

    @Query("SELECT * FROM product_names WHERE `key` = :key") suspend fun productName(key: String): ProductNameEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertProductName(entity: ProductNameEntity)
}

@Database(
    entities = [CategoryEntity::class, ReceiptEntity::class, ItemEntity::class, RuleEntity::class, ProductNameEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): BillDao

    companion object {
        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "bill_audit.db")
                .build().also { instance = it }
        }
    }
}
