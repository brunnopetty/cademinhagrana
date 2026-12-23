package com.example.database

import android.content.Context
import android.util.Log
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.InstallmentPreviewCalculator
import com.example.domain.InstallmentPreviewResult
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.UUID

// --- EDIT SCOPE FOR RECURRING ITEMS ---

enum class RecurrenceEditScope {
    ONLY_THIS,
    THIS_AND_FUTURE
}

// --- ENTITIES (SCHEMA VERSION 8) ---

@Entity(
    tableName = "credit_cards",
    indices = [Index(value = ["syncUuid"])]
)
data class CreditCard(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: String = "#7654D6",
    val closingDay: Int? = null,
    val dueDay: Int? = null,
    val creditLimitCents: Long? = null,
    val syncUuid: String = UUID.randomUUID().toString()
)

@Entity(
    tableName = "categories",
    indices = [
        Index(value = ["type"]),
        Index(value = ["parentId"]),
        Index(value = ["syncUuid"])
    ]
)
data class Category(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val icon: String,
    val color: String,
    val type: String, // "expense" | "income"
    val parentId: Long? = null,
    val syncUuid: String = UUID.randomUUID().toString()
)

@Entity(
    tableName = "expenses",
    indices = [
        Index(value = ["month"]),
        Index(value = ["date"]),
        Index(value = ["categoryId"]),
        Index(value = ["creditCardId"]),
        Index(value = ["masterExpenseId"]),
        Index(value = ["originalRecurringExpenseId"]),
        Index(value = ["syncUuid"]),
        Index(value = ["importContentHash"]),
        Index(value = ["originId"])
    ]
)
data class Expense(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val description: String,
    val invoiceName: String? = null,
    val amount: Double,
    val categoryId: Long,
    val paymentMethod: String, // "credit_card", "pix_debit", "cash", "boleto", plus legacy "poli", "mainha"
    val date: Long,
    val month: String, // "YYYY-MM" allocated competence month
    val isInstallment: Boolean = false,
    val isRecurring: Boolean = false,
    val currentInstallment: Int? = null,
    val totalInstallments: Int? = null,
    val masterExpenseId: Long? = null,
    val originalRecurringExpenseId: Long? = null,
    val creditCardId: Long? = null,
    val creditCardName: String? = null,
    val amountCents: Long = MoneyFormatter.doubleToCents(amount),
    val notes: String? = null,
    val isFixed: Boolean = isRecurring,
    val recurrenceFrequency: String = "monthly", // "weekly", "biweekly", "monthly", "yearly"
    val splitWithPerson: String? = null,
    val splitSharePercent: Int? = null,
    val syncUuid: String = UUID.randomUUID().toString(),
    val paidByName: String? = null,
    val originId: String? = null,
    val importContentHash: String? = null
)

val Expense.effectiveCents: Long
    get() = if (amountCents != 0L || amount == 0.0) amountCents else MoneyFormatter.doubleToCents(amount)

val Expense.originalDate: Long
    get() {
        if (isInstallment && currentInstallment != null && currentInstallment > 1) {
            val cal = Calendar.getInstance()
            cal.timeInMillis = date
            cal.add(Calendar.MONTH, -(currentInstallment - 1))
            return cal.timeInMillis
        }
        return date
    }

@Entity(
    tableName = "incomes",
    indices = [
        Index(value = ["month"]),
        Index(value = ["date"]),
        Index(value = ["categoryId"]),
        Index(value = ["originalRecurringIncomeId"]),
        Index(value = ["syncUuid"]),
        Index(value = ["importContentHash"]),
        Index(value = ["originId"])
    ]
)
data class Income(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val description: String,
    val amount: Double,
    val date: Long,
    val month: String, // "YYYY-MM"
    val category: String,
    val frequency: String, // "once", "monthly", "weekly", "biweekly", "yearly"
    val isRecurring: Boolean = false,
    val originalRecurringIncomeId: Long? = null,
    val notes: String? = null,
    val amountCents: Long = MoneyFormatter.doubleToCents(amount),
    val categoryId: Long? = null,
    val syncUuid: String = UUID.randomUUID().toString(),
    val originId: String? = null,
    val importContentHash: String? = null
)

val Income.effectiveCents: Long
    get() = if (amountCents != 0L || amount == 0.0) amountCents else MoneyFormatter.doubleToCents(amount)

val Expense.canonicalReminderKey: Long
    get() = when {
        isInstallment && masterExpenseId != null -> masterExpenseId
        isRecurring && originalRecurringExpenseId != null -> originalRecurringExpenseId
        else -> id
    }

/**
 * Regra centralizada de seção fixa/recorrente (Parte A — Lote 0.4.8):
 * Despesas marcadas como fixas (`isFixed`) OU recorrentes não parceladas (`isRecurring && !isInstallment`)
 * pertencem à seção final de despesas fixas e recorrentes, preservando os valores armazenados no banco.
 */
val Expense.isFixedOrRecurringCommitment: Boolean
    get() = isFixed || (isRecurring && !isInstallment)

@Entity(tableName = "expense_reminders")
data class ExpenseReminder(
    @PrimaryKey val expenseId: Long,
    val reminderDay: Int,
    val reminderHour: Int,
    val reminderMinute: Int,
    val isEnabled: Boolean = true
)

@Entity(
    tableName = "budgets",
    indices = [
        Index(value = ["yearMonth"]),
        Index(value = ["categoryId"]),
        Index(value = ["syncUuid"])
    ]
)
data class Budget(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val yearMonth: String = "ALL", // "ALL" for recurring monthly ceiling or "YYYY-MM" for specific month
    val categoryId: Long? = null, // null = global monthly budget; non-null = per-category budget
    val limitCents: Long,
    val alertThresholdPercent: Int = 80,
    val syncUuid: String = UUID.randomUUID().toString()
)

@Entity(
    tableName = "financial_goals",
    indices = [Index(value = ["syncUuid"])]
)
data class FinancialGoal(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val targetCents: Long,
    val savedCents: Long = 0L,
    val deadlineDate: Long? = null,
    val icon: String = "🎯",
    val color: String = "#7654D6",
    val notes: String? = null,
    val isCompleted: Boolean = false,
    val syncUuid: String = UUID.randomUUID().toString(),
    val initialSavedCents: Long = 0L
)

@Entity(
    tableName = "goal_contributions",
    foreignKeys = [
        ForeignKey(
            entity = FinancialGoal::class,
            parentColumns = ["id"],
            childColumns = ["goalId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["goalId"]),
        Index(value = ["syncUuid"])
    ]
)
data class GoalContribution(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goalId: Long,
    val amountCents: Long,
    val timestampMillis: Long = System.currentTimeMillis(),
    val notes: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val syncUuid: String = UUID.randomUUID().toString()
)

@Entity(
    tableName = "expense_split_participants",
    foreignKeys = [
        ForeignKey(
            entity = Expense::class,
            parentColumns = ["id"],
            childColumns = ["expenseId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["expenseId"]),
        Index(value = ["syncUuid"])
    ]
)
data class ExpenseSplitParticipant(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val expenseId: Long,
    val participantName: String,
    val isPayer: Boolean = false,
    val shareBasisPoints: Int = 5000,
    val amountCents: Long,
    val isSettled: Boolean = false,
    val settledAtMillis: Long? = null,
    val notes: String? = null,
    val syncUuid: String = UUID.randomUUID().toString()
)

@Entity(
    tableName = "payment_methods",
    indices = [
        Index(value = ["code"]),
        Index(value = ["syncUuid"])
    ]
)
data class PaymentMethodConfig(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val code: String,
    val label: String,
    val icon: String,
    val isCardBased: Boolean = false,
    val isSplitPartner: Boolean = false,
    val isEnabled: Boolean = true,
    val syncUuid: String = UUID.randomUUID().toString()
)

sealed class ReminderTarget {
    abstract val reminderKey: Long

    data class InstallmentGroup(
        override val reminderKey: Long,
        val installments: List<Expense>
    ) : ReminderTarget()

    data class Recurring(
        override val reminderKey: Long,
        val masterExpense: Expense,
        val instancesByMonth: Map<String, Expense>
    ) : ReminderTarget()

    data class OneOff(
        override val reminderKey: Long,
        val expense: Expense
    ) : ReminderTarget()
}

data class DeleteExpenseOutcome(
    val deletedExpenseIds: List<Long>,
    val cancelledReminderKeys: List<Long>,
    val rescheduledReminderKey: Long? = null
)

// --- DAOS ---

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories")
    fun getAllCategories(): Flow<List<Category>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategory(category: Category): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategories(categories: List<Category>)

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun getCategoryCount(): Int

    @Query("SELECT * FROM categories WHERE name = :name LIMIT 1")
    suspend fun getCategoryByName(name: String): Category?

    @Query("SELECT * FROM categories WHERE name = :name AND type = :type LIMIT 1")
    suspend fun getCategoryByNameAndType(name: String, type: String): Category?

    @Query("SELECT * FROM categories WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getCategoryBySyncUuid(syncUuid: String): Category?

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getCategoryById(id: Long): Category?

    @Update
    suspend fun updateCategory(category: Category)

    @Delete
    suspend fun deleteCategory(category: Category)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteCategoryById(id: Long)

    @Query("DELETE FROM categories")
    suspend fun deleteAllCategories()
}

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expenses ORDER BY date DESC")
    fun getAllExpenses(): Flow<List<Expense>>

    @Query("SELECT * FROM expenses WHERE month = :month ORDER BY date DESC")
    fun getExpensesByMonth(month: String): Flow<List<Expense>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpense(expense: Expense): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpenses(expenses: List<Expense>)

    @Update
    suspend fun updateExpense(expense: Expense)

    @Delete
    suspend fun deleteExpense(expense: Expense)

    @Query("DELETE FROM expenses WHERE id = :id")
    suspend fun deleteExpenseById(id: Long)

    @Query("SELECT * FROM expenses WHERE id = :id")
    suspend fun getExpenseById(id: Long): Expense?

    @Query("SELECT * FROM expenses WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getExpenseBySyncUuid(syncUuid: String): Expense?

    @Query("SELECT * FROM expenses WHERE masterExpenseId = :masterId ORDER BY currentInstallment ASC")
    suspend fun getInstallmentsByMasterId(masterId: Long): List<Expense>

    @Query("DELETE FROM expenses WHERE masterExpenseId = :masterId")
    suspend fun deleteInstallmentsByMasterId(masterId: Long)

    @Query("SELECT * FROM expenses WHERE isRecurring = 1 AND originalRecurringExpenseId IS NULL")
    suspend fun getAllRecurringMasterExpenses(): List<Expense>

    @Query("SELECT * FROM expenses WHERE originalRecurringExpenseId = :originalId")
    suspend fun getRecurringInstances(originalId: Long): List<Expense>

    @Query("SELECT * FROM expenses WHERE originalRecurringExpenseId = :originalId AND month = :month")
    suspend fun getRecurringInstancesInMonth(originalId: Long, month: String): List<Expense>

    @Query("SELECT * FROM expenses WHERE originalRecurringExpenseId = :originalId AND month = :month LIMIT 1")
    suspend fun getRecurringInstanceInMonth(originalId: Long, month: String): Expense?

    @Query("DELETE FROM expenses WHERE originalRecurringExpenseId = :originalId")
    suspend fun deleteRecurringInstances(originalId: Long)

    @Query("DELETE FROM expenses WHERE month = :month")
    suspend fun deleteExpensesInMonth(month: String)

    @Query("DELETE FROM expenses")
    suspend fun deleteAllExpenses()

    @Query("SELECT * FROM expenses WHERE importContentHash = :hash LIMIT 1")
    suspend fun getExpenseByImportHash(hash: String): Expense?

    @Query("SELECT * FROM expenses WHERE originId = :originId LIMIT 1")
    suspend fun getExpenseByOriginId(originId: String): Expense?

    @Query("SELECT COUNT(*) FROM expenses WHERE categoryId = :categoryId")
    suspend fun countExpensesByCategory(categoryId: Long): Int

    @Query("UPDATE expenses SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignExpensesCategory(oldCategoryId: Long, newCategoryId: Long): Int
}

@Dao
interface IncomeDao {
    @Query("SELECT * FROM incomes ORDER BY date DESC")
    fun getAllIncomes(): Flow<List<Income>>

    @Query("SELECT * FROM incomes WHERE month = :month ORDER BY date DESC")
    fun getIncomesByMonth(month: String): Flow<List<Income>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIncome(income: Income): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIncomes(incomes: List<Income>)

    @Update
    suspend fun updateIncome(income: Income)

    @Delete
    suspend fun deleteIncome(income: Income)

    @Query("DELETE FROM incomes WHERE id = :id")
    suspend fun deleteIncomeById(id: Long)

    @Query("SELECT * FROM incomes WHERE id = :id")
    suspend fun getIncomeById(id: Long): Income?

    @Query("SELECT * FROM incomes WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getIncomeBySyncUuid(syncUuid: String): Income?

    @Query("SELECT * FROM incomes WHERE isRecurring = 1 AND originalRecurringIncomeId IS NULL")
    suspend fun getAllRecurringMasterIncomes(): List<Income>

    @Query("SELECT * FROM incomes WHERE originalRecurringIncomeId = :originalId")
    suspend fun getRecurringInstances(originalId: Long): List<Income>

    @Query("SELECT * FROM incomes WHERE originalRecurringIncomeId = :originalId AND month = :month")
    suspend fun getRecurringInstancesInMonth(originalId: Long, month: String): List<Income>

    @Query("SELECT * FROM incomes WHERE originalRecurringIncomeId = :originalId AND month = :month LIMIT 1")
    suspend fun getRecurringInstanceInMonth(originalId: Long, month: String): Income?

    @Query("DELETE FROM incomes WHERE originalRecurringIncomeId = :originalId")
    suspend fun deleteRecurringInstances(originalId: Long)

    @Query("DELETE FROM incomes WHERE month = :month")
    suspend fun deleteIncomesInMonth(month: String)

    @Query("DELETE FROM incomes")
    suspend fun deleteAllIncomes()

    @Query("SELECT COUNT(*) FROM incomes WHERE LOWER(category) = LOWER(:categoryKey) OR LOWER(category) = LOWER(:categoryName)")
    suspend fun countIncomesByCategory(categoryKey: String, categoryName: String): Int

    @Query("UPDATE incomes SET category = :newCategory WHERE LOWER(category) = LOWER(:oldKey) OR LOWER(category) = LOWER(:oldName)")
    suspend fun reassignIncomesCategory(oldKey: String, oldName: String, newCategory: String): Int

    @Query("SELECT * FROM incomes WHERE importContentHash = :hash LIMIT 1")
    suspend fun getIncomeByImportHash(hash: String): Income?

    @Query("SELECT * FROM incomes WHERE originId = :originId LIMIT 1")
    suspend fun getIncomeByOriginId(originId: String): Income?
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM expense_reminders")
    fun getAllReminders(): Flow<List<ExpenseReminder>>

    @Query("SELECT * FROM expense_reminders WHERE expenseId = :expenseId LIMIT 1")
    suspend fun getReminderForExpense(expenseId: Long): ExpenseReminder?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReminder(reminder: ExpenseReminder)

    @Query("DELETE FROM expense_reminders WHERE expenseId = :expenseId")
    suspend fun deleteReminderForExpense(expenseId: Long)

    @Query("DELETE FROM expense_reminders")
    suspend fun deleteAllReminders()
}

@Dao
interface CreditCardDao {
    @Query("SELECT * FROM credit_cards ORDER BY name ASC")
    fun getAllCreditCards(): Flow<List<CreditCard>>

    @Query("SELECT * FROM credit_cards WHERE id = :id LIMIT 1")
    suspend fun getCreditCardById(id: Long): CreditCard?

    @Query("SELECT * FROM credit_cards WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getCreditCardByName(name: String): CreditCard?

    @Query("SELECT * FROM credit_cards WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getCreditCardBySyncUuid(syncUuid: String): CreditCard?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCreditCard(card: CreditCard): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCreditCards(cards: List<CreditCard>)

    @Update
    suspend fun updateCreditCard(card: CreditCard)

    @Delete
    suspend fun deleteCreditCard(card: CreditCard)

    @Query("DELETE FROM credit_cards WHERE id = :id")
    suspend fun deleteCreditCardById(id: Long)

    @Query("DELETE FROM credit_cards")
    suspend fun deleteAllCreditCards()
}

@Dao
interface BudgetDao {
    @Query("SELECT * FROM budgets")
    fun getAllBudgets(): Flow<List<Budget>>

    @Query("SELECT * FROM budgets WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getBudgetBySyncUuid(syncUuid: String): Budget?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudget(budget: Budget): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudgets(budgets: List<Budget>)

    @Update
    suspend fun updateBudget(budget: Budget)

    @Query("DELETE FROM budgets WHERE id = :id")
    suspend fun deleteBudgetById(id: Long)

    @Query("DELETE FROM budgets")
    suspend fun deleteAllBudgets()
}

@Dao
interface FinancialGoalDao {
    @Query("SELECT * FROM financial_goals ORDER BY isCompleted ASC, deadlineDate ASC, id DESC")
    fun getAllGoals(): Flow<List<FinancialGoal>>

    @Query("SELECT * FROM financial_goals WHERE id = :id LIMIT 1")
    suspend fun getGoalById(id: Long): FinancialGoal?

    @Query("SELECT * FROM financial_goals WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getGoalBySyncUuid(syncUuid: String): FinancialGoal?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGoal(goal: FinancialGoal): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGoals(goals: List<FinancialGoal>)

    @Update
    suspend fun updateGoal(goal: FinancialGoal)

    @Query("DELETE FROM financial_goals WHERE id = :id")
    suspend fun deleteGoalById(id: Long)

    @Query("DELETE FROM financial_goals")
    suspend fun deleteAllGoals()
}

@Dao
interface PaymentMethodDao {
    @Query("SELECT * FROM payment_methods ORDER BY id ASC")
    fun getAllPaymentMethods(): Flow<List<PaymentMethodConfig>>

    @Query("SELECT COUNT(*) FROM payment_methods")
    suspend fun countPaymentMethods(): Int

    @Query("SELECT * FROM payment_methods WHERE code = :code LIMIT 1")
    suspend fun getByCode(code: String): PaymentMethodConfig?

    @Query("SELECT * FROM payment_methods WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getBySyncUuid(syncUuid: String): PaymentMethodConfig?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPaymentMethod(config: PaymentMethodConfig): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPaymentMethods(configs: List<PaymentMethodConfig>)

    @Update
    suspend fun updatePaymentMethod(config: PaymentMethodConfig)

    @Query("DELETE FROM payment_methods WHERE id = :id")
    suspend fun deletePaymentMethodById(id: Long)

    @Query("DELETE FROM payment_methods")
    suspend fun deleteAllPaymentMethods()
}

@Dao
interface GoalContributionDao {
    @Query("SELECT * FROM goal_contributions ORDER BY timestampMillis DESC, id DESC")
    fun getAllContributions(): Flow<List<GoalContribution>>

    @Query("SELECT * FROM goal_contributions WHERE goalId = :goalId ORDER BY timestampMillis DESC, id DESC")
    fun getContributionsForGoal(goalId: Long): Flow<List<GoalContribution>>

    @Query("SELECT * FROM goal_contributions WHERE goalId = :goalId ORDER BY timestampMillis DESC, id DESC")
    suspend fun getContributionsForGoalOnce(goalId: Long): List<GoalContribution>

    @Query("SELECT * FROM goal_contributions WHERE id = :id LIMIT 1")
    suspend fun getContributionById(id: Long): GoalContribution?

    @Query("SELECT * FROM goal_contributions WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getContributionBySyncUuid(syncUuid: String): GoalContribution?

    @Query("SELECT COALESCE(SUM(amountCents), 0) FROM goal_contributions WHERE goalId = :goalId")
    suspend fun sumContributionsForGoal(goalId: Long): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContribution(contribution: GoalContribution): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContributions(contributions: List<GoalContribution>)

    @Update
    suspend fun updateContribution(contribution: GoalContribution)

    @Query("DELETE FROM goal_contributions WHERE id = :id")
    suspend fun deleteContributionById(id: Long)

    @Query("DELETE FROM goal_contributions WHERE goalId = :goalId")
    suspend fun deleteContributionsForGoal(goalId: Long)

    @Query("DELETE FROM goal_contributions")
    suspend fun deleteAllContributions()
}

@Dao
interface ExpenseSplitDao {
    @Query("SELECT * FROM expense_split_participants ORDER BY id ASC")
    fun getAllSplitParticipants(): Flow<List<ExpenseSplitParticipant>>

    @Query("SELECT * FROM expense_split_participants WHERE expenseId = :expenseId ORDER BY id ASC")
    fun getParticipantsForExpense(expenseId: Long): Flow<List<ExpenseSplitParticipant>>

    @Query("SELECT * FROM expense_split_participants WHERE expenseId = :expenseId ORDER BY id ASC")
    suspend fun getParticipantsForExpenseOnce(expenseId: Long): List<ExpenseSplitParticipant>

    @Query("SELECT * FROM expense_split_participants WHERE id = :id LIMIT 1")
    suspend fun getParticipantById(id: Long): ExpenseSplitParticipant?

    @Query("SELECT * FROM expense_split_participants WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getParticipantBySyncUuid(syncUuid: String): ExpenseSplitParticipant?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertParticipant(participant: ExpenseSplitParticipant): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertParticipants(participants: List<ExpenseSplitParticipant>)

    @Update
    suspend fun updateParticipant(participant: ExpenseSplitParticipant)

    @Query("DELETE FROM expense_split_participants WHERE id = :id")
    suspend fun deleteParticipantById(id: Long)

    @Query("DELETE FROM expense_split_participants WHERE expenseId = :expenseId")
    suspend fun deleteParticipantsForExpense(expenseId: Long)

    @Query("DELETE FROM expense_split_participants")
    suspend fun deleteAllSplitParticipants()
}

// --- DATABASE (SCHEMA VERSION 10, ZERO DESTRUCTIVE FALLBACK) ---

@Database(
    entities = [
        Category::class,
        Expense::class,
        Income::class,
        ExpenseReminder::class,
        CreditCard::class,
        Budget::class,
        FinancialGoal::class,
        PaymentMethodConfig::class,
        GoalContribution::class,
        ExpenseSplitParticipant::class,
        SyncMetadataEntity::class,
        EntityRevisionEntity::class,
        SyncTombstoneEntity::class
    ],
    version = 10,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun incomeDao(): IncomeDao
    abstract fun reminderDao(): ReminderDao
    abstract fun creditCardDao(): CreditCardDao
    abstract fun budgetDao(): BudgetDao
    abstract fun financialGoalDao(): FinancialGoalDao
    abstract fun paymentMethodDao(): PaymentMethodDao
    abstract fun goalContributionDao(): GoalContributionDao
    abstract fun expenseSplitDao(): ExpenseSplitDao
    abstract fun syncMetadataDao(): SyncMetadataDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE expenses ADD COLUMN creditCardId INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE expenses ADD COLUMN creditCardName TEXT DEFAULT NULL")
                db.execSQL("CREATE TABLE IF NOT EXISTS credit_cards (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, color TEXT NOT NULL)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Evolve credit_cards
                db.execSQL("ALTER TABLE `credit_cards` ADD COLUMN `closingDay` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `credit_cards` ADD COLUMN `dueDay` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `credit_cards` ADD COLUMN `creditLimitCents` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `credit_cards` ADD COLUMN `syncUuid` TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE `credit_cards` SET `syncUuid` = 'card-v6-' || `id` WHERE `syncUuid` = ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_credit_cards_syncUuid` ON `credit_cards` (`syncUuid`)")

                // 2. Evolve categories
                db.execSQL("ALTER TABLE `categories` ADD COLUMN `syncUuid` TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE `categories` SET `syncUuid` = 'cat-v6-' || `id` WHERE `syncUuid` = ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_categories_type` ON `categories` (`type`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_categories_parentId` ON `categories` (`parentId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_categories_syncUuid` ON `categories` (`syncUuid`)")

                // 3. Evolve expenses with exact cents, notes, frequency, split & UUIDs
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `amountCents` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `notes` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `isFixed` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `recurrenceFrequency` TEXT NOT NULL DEFAULT 'monthly'")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `splitWithPerson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `splitSharePercent` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `syncUuid` TEXT NOT NULL DEFAULT ''")

                db.execSQL("UPDATE `expenses` SET `amountCents` = CAST(ROUND(`amount` * 100.0) AS INTEGER)")
                db.execSQL("UPDATE `expenses` SET `isFixed` = `isRecurring`")
                db.execSQL("UPDATE `expenses` SET `splitWithPerson` = 'Poli', `splitSharePercent` = 100, `creditCardId` = NULL, `creditCardName` = NULL WHERE `paymentMethod` = 'poli'")
                db.execSQL("UPDATE `expenses` SET `splitWithPerson` = 'Mainha', `splitSharePercent` = 100, `creditCardId` = NULL, `creditCardName` = NULL WHERE `paymentMethod` = 'mainha'")
                db.execSQL("UPDATE `expenses` SET `syncUuid` = 'exp-v6-' || `id` WHERE `syncUuid` = ''")

                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_month` ON `expenses` (`month`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_date` ON `expenses` (`date`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_categoryId` ON `expenses` (`categoryId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_creditCardId` ON `expenses` (`creditCardId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_masterExpenseId` ON `expenses` (`masterExpenseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_originalRecurringExpenseId` ON `expenses` (`originalRecurringExpenseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_syncUuid` ON `expenses` (`syncUuid`)")

                // 4. Evolve incomes with exact cents, categoryId & UUIDs
                db.execSQL("ALTER TABLE `incomes` ADD COLUMN `amountCents` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `incomes` ADD COLUMN `categoryId` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `incomes` ADD COLUMN `syncUuid` TEXT NOT NULL DEFAULT ''")

                db.execSQL("UPDATE `incomes` SET `amountCents` = CAST(ROUND(`amount` * 100.0) AS INTEGER)")
                db.execSQL("UPDATE `incomes` SET `syncUuid` = 'inc-v6-' || `id` WHERE `syncUuid` = ''")

                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_month` ON `incomes` (`month`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_date` ON `incomes` (`date`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_categoryId` ON `incomes` (`categoryId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_originalRecurringIncomeId` ON `incomes` (`originalRecurringIncomeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_syncUuid` ON `incomes` (`syncUuid`)")

                // 5. Create budgets table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `budgets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `yearMonth` TEXT NOT NULL,
                        `categoryId` INTEGER,
                        `limitCents` INTEGER NOT NULL,
                        `alertThresholdPercent` INTEGER NOT NULL,
                        `syncUuid` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_budgets_yearMonth` ON `budgets` (`yearMonth`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_budgets_categoryId` ON `budgets` (`categoryId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_budgets_syncUuid` ON `budgets` (`syncUuid`)")

                // 6. Create financial_goals table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `financial_goals` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `targetCents` INTEGER NOT NULL,
                        `savedCents` INTEGER NOT NULL,
                        `deadlineDate` INTEGER,
                        `icon` TEXT NOT NULL,
                        `color` TEXT NOT NULL,
                        `notes` TEXT,
                        `isCompleted` INTEGER NOT NULL,
                        `syncUuid` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_goals_syncUuid` ON `financial_goals` (`syncUuid`)")

                // 7. Create payment_methods table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `payment_methods` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `code` TEXT NOT NULL,
                        `label` TEXT NOT NULL,
                        `icon` TEXT NOT NULL,
                        `isCardBased` INTEGER NOT NULL,
                        `isSplitPartner` INTEGER NOT NULL,
                        `isEnabled` INTEGER NOT NULL,
                        `syncUuid` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_methods_code` ON `payment_methods` (`code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_methods_syncUuid` ON `payment_methods` (`syncUuid`)")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Evolve expenses with payer name and import deduplication metadata
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `paidByName` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `originId` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `importContentHash` TEXT DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_importContentHash` ON `expenses` (`importContentHash`)")

                // 2. Evolve incomes with import deduplication metadata
                db.execSQL("ALTER TABLE `incomes` ADD COLUMN `originId` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `incomes` ADD COLUMN `importContentHash` TEXT DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_importContentHash` ON `incomes` (`importContentHash`)")

                // 3. Preserve legacy savedCents on financial_goals without inventing fake contributions
                db.execSQL("ALTER TABLE `financial_goals` ADD COLUMN `initialSavedCents` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `financial_goals` SET `initialSavedCents` = `savedCents`")

                // 4. Create individual goal contributions history table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `goal_contributions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `goalId` INTEGER NOT NULL,
                        `amountCents` INTEGER NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        `notes` TEXT,
                        `createdAtMillis` INTEGER NOT NULL,
                        `syncUuid` TEXT NOT NULL,
                        FOREIGN KEY(`goalId`) REFERENCES `financial_goals`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_goal_contributions_goalId` ON `goal_contributions` (`goalId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_goal_contributions_syncUuid` ON `goal_contributions` (`syncUuid`)")

                // 5. Create multi-participant expense splits table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `expense_split_participants` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `expenseId` INTEGER NOT NULL,
                        `participantName` TEXT NOT NULL,
                        `isPayer` INTEGER NOT NULL,
                        `shareBasisPoints` INTEGER NOT NULL,
                        `amountCents` INTEGER NOT NULL,
                        `isSettled` INTEGER NOT NULL,
                        `settledAtMillis` INTEGER,
                        `notes` TEXT,
                        `syncUuid` TEXT NOT NULL,
                        FOREIGN KEY(`expenseId`) REFERENCES `expenses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_split_participants_expenseId` ON `expense_split_participants` (`expenseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_split_participants_syncUuid` ON `expense_split_participants` (`syncUuid`)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_originId` ON `expenses` (`originId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_originId` ON `incomes` (`originId`)")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_metadata` (
                        `id` INTEGER NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `localOpSeq` INTEGER NOT NULL,
                        `legacyPrefsMigrated` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `sync_metadata` (`id`, `deviceId`, `localOpSeq`, `legacyPrefsMigrated`) VALUES (1, '${UUID.randomUUID()}', 0, 0)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `entity_revisions` (
                        `entityType` TEXT NOT NULL,
                        `syncUuid` TEXT NOT NULL,
                        `rev` INTEGER NOT NULL,
                        `writerDeviceId` TEXT NOT NULL,
                        `writerOpSeq` INTEGER NOT NULL,
                        `currentToken` TEXT NOT NULL,
                        `ancestorTokensJson` TEXT NOT NULL,
                        `historyTruncated` INTEGER NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        `localModOpSeq` INTEGER NOT NULL,
                        `originSourceId` TEXT,
                        `linkedAliasesJson` TEXT NOT NULL,
                        PRIMARY KEY(`entityType`, `syncUuid`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_entity_revisions_syncUuid` ON `entity_revisions` (`syncUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_entity_revisions_originSourceId` ON `entity_revisions` (`originSourceId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_tombstones` (
                        `entityType` TEXT NOT NULL,
                        `syncUuid` TEXT NOT NULL,
                        `naturalSignatureHash` TEXT,
                        `deletedRev` INTEGER NOT NULL,
                        `deletedByDeviceId` TEXT NOT NULL,
                        `deletedWriterOpSeq` INTEGER NOT NULL,
                        `deleteToken` TEXT NOT NULL,
                        `ancestorTokensJson` TEXT NOT NULL,
                        `historyTruncated` INTEGER NOT NULL,
                        `originSourceId` TEXT,
                        `linkedAliasesJson` TEXT NOT NULL,
                        `dismissedCandidateKeysJson` TEXT NOT NULL,
                        `deletedAtMillis` INTEGER NOT NULL,
                        `deleteOpSeq` INTEGER NOT NULL,
                        PRIMARY KEY(`entityType`, `syncUuid`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_tombstones_syncUuid` ON `sync_tombstones` (`syncUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_tombstones_originSourceId` ON `sync_tombstones` (`originSourceId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_tombstones_naturalSignatureHash` ON `sync_tombstones` (`naturalSignatureHash`)")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "expense_manager_db"
                )
                    .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
                    .addCallback(object : Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            db.execSQL(
                                "INSERT OR IGNORE INTO `sync_metadata` (`id`, `deviceId`, `localOpSeq`, `legacyPrefsMigrated`) VALUES (1, '${UUID.randomUUID()}', 0, 0)"
                            )
                        }
                    })
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

// --- REPOSITORY ---

class FinanceRepository(private val db: AppDatabase) {
    private val categoryDao = db.categoryDao()
    private val expenseDao = db.expenseDao()
    private val incomeDao = db.incomeDao()
    private val reminderDao = db.reminderDao()
    private val creditCardDao = db.creditCardDao()
    private val budgetDao = db.budgetDao()
    private val financialGoalDao = db.financialGoalDao()
    private val paymentMethodDao = db.paymentMethodDao()
    private val goalContributionDao = db.goalContributionDao()
    private val expenseSplitDao = db.expenseSplitDao()
    private val syncDao = db.syncMetadataDao()
    private val syncTracker = SyncRevisionTracker(db)
    private val spawnMutex = Mutex()

    val allCreditCards: Flow<List<CreditCard>> = creditCardDao.getAllCreditCards()
    val allCategories: Flow<List<Category>> = categoryDao.getAllCategories()
    val allExpenses: Flow<List<Expense>> = expenseDao.getAllExpenses()
    val allIncomes: Flow<List<Income>> = incomeDao.getAllIncomes()
    val allReminders: Flow<List<ExpenseReminder>> = reminderDao.getAllReminders()
    val allBudgets: Flow<List<Budget>> = budgetDao.getAllBudgets()
    val allFinancialGoals: Flow<List<FinancialGoal>> = financialGoalDao.getAllGoals()
    val allPaymentMethods: Flow<List<PaymentMethodConfig>> = paymentMethodDao.getAllPaymentMethods()
    val allGoalContributions: Flow<List<GoalContribution>> = goalContributionDao.getAllContributions()
    val allSplitParticipants: Flow<List<ExpenseSplitParticipant>> = expenseSplitDao.getAllSplitParticipants()

    suspend fun getExpenseByOriginId(originId: String): Expense? = expenseDao.getExpenseByOriginId(originId)
    suspend fun getIncomeByOriginId(originId: String): Income? = incomeDao.getIncomeByOriginId(originId)

    suspend fun prepopulateCategories(context: Context? = null) {
        if (context != null) {
            LegacySyncPrefsMigrator.migrateIfNeeded(context, db)
        }
        prepopulateCreditCards()
        prepopulatePaymentMethods(context)
        val prefs = context?.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
        val alreadyHealed = prefs?.getBoolean("legacy_category_heal_done_v2", false) ?: true

        if (categoryDao.getCategoryCount() == 0) {
            insertDefaultCategoriesInternal()
            prefs?.edit()?.putBoolean("legacy_category_heal_done_v2", true)?.apply()
            return
        }

        if (alreadyHealed) return

        try {
            db.withTransaction {
                var casaCategory = categoryDao.getCategoryByNameAndType("Casa", "expense")
                if (casaCategory == null) {
                    val seedUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Casa")
                    val created = Category(
                        name = "Casa",
                        icon = "🏠",
                        color = "#FF00796B",
                        type = "expense",
                        syncUuid = seedUuid
                    )
                    val newId = categoryDao.insertCategory(created)
                    casaCategory = created.copy(id = newId)
                    syncTracker.recordCreationInTransaction(
                        entityType = SyncEntityType.CATEGORY,
                        syncUuid = casaCategory.syncUuid,
                        contentHash = computeCategoryHashInTx(casaCategory),
                        fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                    )
                }
                val casaId = casaCategory.id

                if (categoryDao.getCategoryByNameAndType("Pet", "expense") == null) {
                    val petCat = Category(
                        name = "Pet",
                        icon = "🐶",
                        color = "#FFEF6C00",
                        type = "expense",
                        syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Pet")
                    )
                    val petId = categoryDao.insertCategory(petCat)
                    syncTracker.recordCreationInTransaction(
                        entityType = SyncEntityType.CATEGORY,
                        syncUuid = petCat.syncUuid,
                        contentHash = computeCategoryHashInTx(petCat.copy(id = petId)),
                        fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                    )
                }

                val allCats = categoryDao.getAllCategories().first()
                val bonusCategoryIds = mutableSetOf<Long>()
                for (cat in allCats) {
                    val isBonusName = cat.name.equals("Bônus", ignoreCase = true) || cat.name.equals("Bonus", ignoreCase = true)
                    if (isBonusName && cat.type == "expense") {
                        bonusCategoryIds.add(cat.id)
                        val healedCat = cat.copy(name = "Casa", icon = "🏠", color = "#FF00796B")
                        categoryDao.insertCategory(healedCat)
                        syncTracker.recordUpdateInTransaction(
                            SyncEntityType.CATEGORY,
                            healedCat.syncUuid,
                            computeCategoryHashInTx(healedCat)
                        )
                    }
                }

                if (bonusCategoryIds.isNotEmpty()) {
                    val allExpensesList = expenseDao.getAllExpenses().first()
                    val expensesToHeal = allExpensesList.filter { bonusCategoryIds.contains(it.categoryId) }
                        .map { it.copy(categoryId = casaId) }
                    if (expensesToHeal.isNotEmpty()) {
                        expenseDao.insertExpenses(expensesToHeal)
                        for (healedExp in expensesToHeal) {
                            syncTracker.recordUpdateInTransaction(
                                SyncEntityType.EXPENSE,
                                healedExp.syncUuid,
                                computeExpenseHashInTx(healedExp)
                            )
                        }
                    }
                }
            }
            prefs?.edit()?.putBoolean("legacy_category_heal_done_v2", true)?.apply()
        } catch (e: Exception) {
            Log.e("FinanceRepository", "Error running one-time category heal", e)
        }
    }

    suspend fun prepopulatePaymentMethods(context: Context? = null) {
        try {
            val prefs = context?.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
            if (paymentMethodDao.countPaymentMethods() == 0) {
                db.withTransaction {
                    if (paymentMethodDao.countPaymentMethods() == 0) {
                        val defaults = listOf(
                            PaymentMethodConfig(code = "pix_debit", label = "PIX / Débito", icon = "⚡", isCardBased = false, isSplitPartner = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:pix_debit")),
                            PaymentMethodConfig(code = "credit_card", label = "Crédito", icon = "💳", isCardBased = true, isSplitPartner = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:credit_card")),
                            PaymentMethodConfig(code = "poli", label = "Poli", icon = "🤝", isCardBased = false, isSplitPartner = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:poli")),
                            PaymentMethodConfig(code = "mainha", label = "Mainha", icon = "🤝", isCardBased = false, isSplitPartner = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:mainha"))
                        )
                        paymentMethodDao.insertPaymentMethods(defaults)
                        for (pm in defaults) {
                            syncTracker.recordCreationInTransaction(
                                entityType = SyncEntityType.PAYMENT_METHOD,
                                syncUuid = pm.syncUuid,
                                contentHash = CanonicalEntityHasher.hashPaymentMethod(pm),
                                fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                            )
                        }
                    }
                }
                prefs?.edit()?.putBoolean("pm_poli_mainha_v1_done", true)?.apply()
                return
            }

            val alreadyMigrated = prefs?.getBoolean("pm_poli_mainha_v1_done", false) ?: false
            if (alreadyMigrated) return

            db.withTransaction {
                for (obsoleteCode in listOf("boleto", "cash")) {
                    val obsolete = paymentMethodDao.getByCode(obsoleteCode)
                    if (obsolete != null) {
                        syncTracker.recordDeletionInTransaction(
                            entityType = SyncEntityType.PAYMENT_METHOD,
                            syncUuid = obsolete.syncUuid,
                            naturalSignatureHash = CanonicalEntityHasher.naturalSignaturePaymentMethod(obsolete)
                        )
                        paymentMethodDao.deletePaymentMethodById(obsolete.id)
                    }
                }

                val desiredPartners = listOf(
                    "poli" to "Poli",
                    "mainha" to "Mainha"
                )
                for ((code, label) in desiredPartners) {
                    val existing = paymentMethodDao.getByCode(code)
                    if (existing == null) {
                        val created = PaymentMethodConfig(
                            code = code,
                            label = label,
                            icon = "🤝",
                            isCardBased = false,
                            isSplitPartner = false,
                            isEnabled = true,
                            syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:$code")
                        )
                        val newId = paymentMethodDao.insertPaymentMethod(created)
                        syncTracker.recordCreationInTransaction(
                            entityType = SyncEntityType.PAYMENT_METHOD,
                            syncUuid = created.syncUuid,
                            contentHash = CanonicalEntityHasher.hashPaymentMethod(created.copy(id = newId)),
                            fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                        )
                    } else if (existing.isSplitPartner || !existing.isEnabled) {
                        val updated = existing.copy(isSplitPartner = false, isEnabled = true)
                        paymentMethodDao.updatePaymentMethod(updated)
                        syncTracker.recordUpdateInTransaction(
                            entityType = SyncEntityType.PAYMENT_METHOD,
                            syncUuid = updated.syncUuid,
                            newContentHash = CanonicalEntityHasher.hashPaymentMethod(updated)
                        )
                    }
                }
            }
            prefs?.edit()?.putBoolean("pm_poli_mainha_v1_done", true)?.apply()
        } catch (e: Exception) {
            Log.e("FinanceRepository", "Error prepopulating payment methods", e)
        }
    }

    private suspend fun insertDefaultCategoriesInternal() = db.withTransaction {
        val defaultExpenses = listOf(
            Category(name = "Alimentação", icon = "🍔", color = "#FFE65100", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Alimentação")),
            Category(name = "Transporte", icon = "🚗", color = "#FF0277BD", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Transporte")),
            Category(name = "Compras", icon = "🛍️", color = "#FFD81B60", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Compras")),
            Category(name = "Lazer", icon = "🎮", color = "#FF00838F", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Lazer")),
            Category(name = "Contas", icon = "📄", color = "#FF7654D6", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Contas")),
            Category(name = "Saúde", icon = "🏥", color = "#FFC62828", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Saúde")),
            Category(name = "Casa", icon = "🏠", color = "#FF00796B", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Casa")),
            Category(name = "Educação", icon = "📚", color = "#FF3949AB", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Educação")),
            Category(name = "Pet", icon = "🐶", color = "#FFEF6C00", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Pet")),
            Category(name = "Outros", icon = "🪙", color = "#FF546E7A", type = "expense", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Outros"))
        )
        val defaultIncomes = listOf(
            Category(name = "Salário", icon = "💼", color = "#FF118D57", type = "income", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:income:Salário")),
            Category(name = "Freelance", icon = "💻", color = "#FF0277BD", type = "income", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:income:Freelance")),
            Category(name = "Investimento", icon = "📈", color = "#FF00695C", type = "income", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:income:Investimento")),
            Category(name = "Aluguel", icon = "🏠", color = "#FFD97724", type = "income", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:income:Aluguel")),
            Category(name = "Bônus", icon = "🎁", color = "#FF7654D6", type = "income", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:income:Bônus")),
            Category(name = "Outros", icon = "🪙", color = "#FF546E7A", type = "income", syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:income:Outros"))
        )
        (defaultExpenses + defaultIncomes).forEach { defaultCat ->
            val existing = categoryDao.getCategoryByNameAndType(defaultCat.name, defaultCat.type)
            if (existing == null) {
                val id = categoryDao.insertCategory(defaultCat)
                syncTracker.recordCreationInTransaction(
                    entityType = SyncEntityType.CATEGORY,
                    syncUuid = defaultCat.syncUuid,
                    contentHash = computeCategoryHashInTx(defaultCat.copy(id = id)),
                    fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                )
            }
        }
    }

    suspend fun restoreDefaultCategories() {
        insertDefaultCategoriesInternal()
    }

    suspend fun insertCategory(name: String, icon: String, color: String, type: String, parentId: Long? = null): Long = db.withTransaction {
        val cleanName = name.trim()
        val created = Category(
            name = cleanName,
            icon = icon.ifBlank { "💰" },
            color = color.ifBlank { "#FF7654D6" },
            type = type,
            parentId = parentId
        )
        val id = categoryDao.insertCategory(created)
        syncTracker.recordCreationInTransaction(
            entityType = SyncEntityType.CATEGORY,
            syncUuid = created.syncUuid,
            contentHash = computeCategoryHashInTx(created.copy(id = id))
        )
        id
    }

    suspend fun updateCategory(category: Category, previousName: String? = null) = db.withTransaction {
        categoryDao.updateCategory(category)
        syncTracker.recordUpdateInTransaction(
            entityType = SyncEntityType.CATEGORY,
            syncUuid = category.syncUuid,
            newContentHash = computeCategoryHashInTx(category)
        )
        if (category.type == "income" && !previousName.isNullOrBlank() && !previousName.equals(category.name, ignoreCase = true)) {
            val legacyKey = mapIncomeNameToLegacyKey(previousName)
            val affectedIds = incomeDao.getAllIncomes().first()
                .filter {
                    it.category.equals(legacyKey, ignoreCase = true) ||
                        it.category.equals(previousName, ignoreCase = true)
                }
                .map { it.id }
                .toSet()
            incomeDao.reassignIncomesCategory(legacyKey, previousName, category.name)
            if (affectedIds.isNotEmpty()) {
                val updatedIncomes = incomeDao.getAllIncomes().first().filter { affectedIds.contains(it.id) }
                for (inc in updatedIncomes) {
                    syncTracker.recordUpdateInTransaction(
                        entityType = SyncEntityType.INCOME,
                        syncUuid = inc.syncUuid,
                        newContentHash = computeIncomeHashInTx(inc)
                    )
                }
            }
        }
    }

    suspend fun countTransactionsForCategory(category: Category): Int {
        return if (category.type == "expense") {
            expenseDao.countExpensesByCategory(category.id)
        } else {
            val legacyKey = mapIncomeNameToLegacyKey(category.name)
            incomeDao.countIncomesByCategory(legacyKey, category.name)
        }
    }

    suspend fun deleteCategorySafely(category: Category): Int = db.withTransaction {
        val existingCat = categoryDao.getCategoryById(category.id) ?: category
        if (existingCat.type == "expense") {
            val linkedExpenses = expenseDao.getAllExpenses().first().filter { it.categoryId == existingCat.id }
            val linkedCount = linkedExpenses.size
            if (linkedCount > 0) {
                val allExpenseCats = categoryDao.getAllCategories().first()
                    .filter { it.type == "expense" && it.id != existingCat.id }
                val fallbackCat = allExpenseCats.find {
                    it.name.equals("Outros", ignoreCase = true) || it.name.equals("Outro", ignoreCase = true)
                } ?: allExpenseCats.firstOrNull() ?: run {
                    val createdFallback = Category(name = "Outros", icon = "🪙", color = "#FF546E7A", type = "expense")
                    val fallbackId = categoryDao.insertCategory(createdFallback)
                    val storedFallback = createdFallback.copy(id = fallbackId)
                    syncTracker.recordCreationInTransaction(
                        entityType = SyncEntityType.CATEGORY,
                        syncUuid = storedFallback.syncUuid,
                        contentHash = computeCategoryHashInTx(storedFallback)
                    )
                    storedFallback
                }
                expenseDao.reassignExpensesCategory(existingCat.id, fallbackCat.id)
                for (exp in linkedExpenses) {
                    val reassigned = exp.copy(categoryId = fallbackCat.id)
                    syncTracker.recordUpdateInTransaction(
                        entityType = SyncEntityType.EXPENSE,
                        syncUuid = reassigned.syncUuid,
                        newContentHash = computeExpenseHashInTx(reassigned)
                    )
                }
            }
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.CATEGORY,
                syncUuid = existingCat.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureCategory(existingCat)
            )
            categoryDao.deleteCategoryById(existingCat.id)
            linkedCount
        } else {
            val legacyKey = mapIncomeNameToLegacyKey(existingCat.name)
            val linkedIncomes = incomeDao.getAllIncomes().first().filter {
                it.category.equals(legacyKey, ignoreCase = true) ||
                    it.category.equals(existingCat.name, ignoreCase = true)
            }
            val linkedCount = linkedIncomes.size
            if (linkedCount > 0) {
                incomeDao.reassignIncomesCategory(legacyKey, existingCat.name, "other")
                for (inc in linkedIncomes) {
                    val reassigned = inc.copy(category = "other")
                    syncTracker.recordUpdateInTransaction(
                        entityType = SyncEntityType.INCOME,
                        syncUuid = reassigned.syncUuid,
                        newContentHash = computeIncomeHashInTx(reassigned)
                    )
                }
            }
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.CATEGORY,
                syncUuid = existingCat.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureCategory(existingCat)
            )
            categoryDao.deleteCategoryById(existingCat.id)
            linkedCount
        }
    }

    private fun mapIncomeNameToLegacyKey(name: String): String {
        return when (name.trim().lowercase()) {
            "salário", "salario" -> "salary"
            "freelance" -> "freelance"
            "investimento", "investimentos" -> "investment"
            "aluguel" -> "rental"
            "bônus", "bonus" -> "bonus"
            "outro", "outros" -> "other"
            else -> name.trim()
        }
    }

    /**
     * Competence month allocation:
     * - PIX / Débito / Boleto / Dinheiro -> purchase date's YYYY-MM.
     * - Credit Card:
     *   - If card has a configured [closingDay] (1..31): purchases BEFORE [closingDay] stay in the
     *     purchase month's open invoice; purchases ON or AFTER [closingDay] go to +1 month.
     *   - If [closingDay] is null (classic default): shifts +1 month, preserving 100% compatibility.
     * - Legacy "poli" / "mainha": preserves classic +1 month competence behavior unless overridden.
     */
    fun getAllocatedMonth(
        timestamp: Long,
        paymentMethod: String,
        closingDay: Int? = null
    ): String = PtBrDateUtils.allocatedMonth(timestamp, paymentMethod, closingDay)

    private suspend fun resolveCardClosingDay(creditCardId: Long?): Int? {
        if (creditCardId == null) return null
        return creditCardDao.getCreditCardById(creditCardId)?.closingDay
    }

    /**
     * Regra única e determinística de competência (`month`) ao editar despesas:
     *
     * 1. Contexto de criação (`insertExpenseDirectCents`):
     *    - PIX / Débito / Boleto / Dinheiro -> mês calendário da data da compra (`YYYY-MM`).
     *    - Cartão de Crédito com `closingDay` configurado -> antes do `closingDay` entra na fatura
     *      do mês da compra; no `closingDay` ou após entra na fatura `+1 mês`.
     *    - Cartão de Crédito sem `closingDay` e legados (`poli`/`mainha`) -> `+1 mês`.
     *    - O mês de exibição da fatura na tela corresponde diretamente a `expense.month`.
     *
     * 2. Ocorrências recorrentes materializadas (`spawnRecurringsForMonth`):
     *    - São geradas diretamente no mês de competência solicitado (`month = targetMonth`) com
     *      `date` dentro do próprio mês de competência (`originalRecurringExpenseId != null`).
     *
     * 3. Edição (`updateExpenseUnified`, `updateExpenseMetadata`, `updateExpenseAmount`):
     *    - Se o dia (`date`) e o contexto de cobrança (`paymentMethod`, `creditCardId`, `closingDay`)
     *      não mudarem -> `existing.month` é SEMPRE preservado.
     *    - Se for ocorrência filha de recorrência (`originalRecurringExpenseId != null`) -> mantém
     *      `existing.month` se o mês calendário da data não mudou; caso o usuário mova explicitamente
     *      a data para outro mês calendário, desloca `existing.month` pelo mesmo delta de meses.
     *    - Se for lançamento avulso ou mestre cujo `month` seguia `getAllocatedMonth` -> recalcula via
     *      `getAllocatedMonth(newDate, newPaymentMethod, newClosingDay)`, refletindo corretamente
     *      cruzamento de `closingDay` ou troca de método/cartão.
     */
    private suspend fun resolveUpdatedExpenseMonth(
        existing: Expense,
        newDate: Long,
        newPaymentMethod: String,
        newCreditCardId: Long?
    ): String {
        val finalNewCardId = if (newPaymentMethod == "credit_card") newCreditCardId else null
        val existingClosingDay = resolveCardClosingDay(existing.creditCardId)
        val newClosingDay = resolveCardClosingDay(finalNewCardId)

        val sameDay = PtBrDateUtils.startOfDayMillis(newDate) == PtBrDateUtils.startOfDayMillis(existing.date)
        val sameBillingContext = newPaymentMethod == existing.paymentMethod &&
            finalNewCardId == existing.creditCardId &&
            newClosingDay == existingClosingDay

        if (sameDay && sameBillingContext) {
            return existing.month
        }

        val oldCalYm = PtBrDateUtils.yearMonthFromMillis(existing.date)
        val newCalYm = PtBrDateUtils.yearMonthFromMillis(newDate)

        if (existing.originalRecurringExpenseId != null) {
            return if (newCalYm == oldCalYm) {
                existing.month
            } else {
                val delta = PtBrDateUtils.diffMonths(oldCalYm, newCalYm)
                PtBrDateUtils.shiftYearMonth(existing.month, delta)
            }
        }

        val wasAllocatedByFormula = existing.month == getAllocatedMonth(
            existing.date,
            existing.paymentMethod,
            existingClosingDay
        )
        return if (wasAllocatedByFormula) {
            getAllocatedMonth(newDate, newPaymentMethod, newClosingDay)
        } else {
            if (newCalYm == oldCalYm) {
                existing.month
            } else {
                val delta = PtBrDateUtils.diffMonths(oldCalYm, newCalYm)
                PtBrDateUtils.shiftYearMonth(existing.month, delta)
            }
        }
    }

    private fun resolveUpdatedIncomeMonth(existing: Income, newDate: Long): String {
        val sameDay = PtBrDateUtils.startOfDayMillis(newDate) == PtBrDateUtils.startOfDayMillis(existing.date)
        if (sameDay) return existing.month
        val oldCalYm = PtBrDateUtils.yearMonthFromMillis(existing.date)
        val newCalYm = PtBrDateUtils.yearMonthFromMillis(newDate)
        return if (newCalYm == oldCalYm) {
            existing.month
        } else {
            val delta = PtBrDateUtils.diffMonths(oldCalYm, newCalYm)
            PtBrDateUtils.shiftYearMonth(existing.month, delta)
        }
    }

    fun getExpensesForMonth(month: String): Flow<List<Expense>> = expenseDao.getExpensesByMonth(month)
    fun getIncomesForMonth(month: String): Flow<List<Income>> = incomeDao.getIncomesByMonth(month)

    /**
     * Materializes recurring expenses and incomes ONLY for months strictly AFTER master.month,
     * respecting weekly, biweekly, monthly, and yearly frequencies without mutating past history.
     * Serialized via [spawnMutex] and atomic SQLite transaction to prevent concurrent duplication.
     */
    suspend fun spawnRecurringsForMonth(month: String) {
        if (!YEAR_MONTH_REGEX.matches(month)) return
        spawnMutex.withLock {
            prepopulateCategories()

            db.withTransaction {
                // 1. Recurring Expenses
                val masterExpenses = expenseDao.getAllRecurringMasterExpenses()
                val expenseRevs = if (masterExpenses.isNotEmpty()) {
                    syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name)
                } else {
                    emptyList()
                }
                val expensePayloadByUuid = HashMap<String, LinkedAliasesPayload>(expenseRevs.size)
                val overrideExpenseUuids = HashSet<String>()
                for (r in expenseRevs) {
                    val payload = LinkedAliasesPayload.fromJsonString(r.linkedAliasesJson)
                    expensePayloadByUuid[r.syncUuid] = payload
                    if (payload.onlyThisRecurrenceOverride) {
                        overrideExpenseUuids.add(r.syncUuid)
                    }
                }
                for (master in masterExpenses) {
                    if (month <= master.month) continue
                    val masterPayload = expensePayloadByUuid[master.syncUuid]
                    if ((masterPayload?.effectiveRecurrenceRuleState ?: RecurrenceRuleStatus.ACTIVE) != RecurrenceRuleStatus.ACTIVE) {
                        continue
                    }
                    val resumeMinDateMillis = masterPayload?.recurrenceResumeMinDateMillis
                    val existingInMonth = expenseDao.getRecurringInstancesInMonth(master.id, month)
                    if (existingInMonth.isNotEmpty()) continue

                    val eligibleBefore = expenseDao.getRecurringInstances(master.id)
                        .filter { it.month < month && it.isRecurring }
                    val template = eligibleBefore
                        .filter { it.syncUuid !in overrideExpenseUuids }
                        .sortedWith(compareBy<Expense> { it.month }.thenBy { it.date }.thenBy { it.id })
                        .lastOrNull() ?: master

                    val datesInMonth = computeRecurringDatesForMonth(
                        masterDateMillis = template.date,
                        masterMonth = template.month,
                        targetMonth = month,
                        frequency = template.recurrenceFrequency
                    )
                    datesInMonth.forEachIndexed { occIdx, occurrenceMillis ->
                        if (resumeMinDateMillis != null &&
                            PtBrDateUtils.startOfDayMillis(occurrenceMillis) < resumeMinDateMillis
                        ) {
                            return@forEachIndexed
                        }
                        val detUuid = CanonicalEntityHasher.spawnRecurringSyncUuid("exp", master.syncUuid, month, occIdx)
                        val alreadyTombstoned = db.syncMetadataDao().getTombstone(SyncEntityType.EXPENSE.name, detUuid) != null
                        if (!alreadyTombstoned && expenseDao.getExpenseBySyncUuid(detUuid) == null) {
                            val spawned = Expense(
                                description = template.description,
                                invoiceName = template.invoiceName,
                                amount = template.amount,
                                amountCents = template.effectiveCents,
                                categoryId = template.categoryId,
                                paymentMethod = template.paymentMethod,
                                date = occurrenceMillis,
                                month = month,
                                isRecurring = true,
                                isFixed = template.isFixed,
                                recurrenceFrequency = template.recurrenceFrequency,
                                originalRecurringExpenseId = master.id,
                                creditCardId = template.creditCardId,
                                creditCardName = template.creditCardName,
                                notes = template.notes,
                                splitWithPerson = template.splitWithPerson,
                                splitSharePercent = template.splitSharePercent,
                                paidByName = template.paidByName,
                                syncUuid = detUuid
                            )
                            val newId = expenseDao.insertExpense(spawned)
                            val writerKey = "spawn:${master.syncUuid.take(12)}"
                            syncTracker.recordCreationInTransaction(
                                entityType = SyncEntityType.EXPENSE,
                                syncUuid = detUuid,
                                contentHash = computeExpenseHashInTx(spawned.copy(id = newId)),
                                fixedInitialWriterAndToken = writerKey to (0L to "1:$writerKey:0")
                            )
                        }
                    }
                }

                // 2. Recurring Incomes
                val masterIncomes = incomeDao.getAllRecurringMasterIncomes()
                val incomeRevs = if (masterIncomes.isNotEmpty()) {
                    syncDao.getRevisionsByType(SyncEntityType.INCOME.name)
                } else {
                    emptyList()
                }
                val incomePayloadByUuid = HashMap<String, LinkedAliasesPayload>(incomeRevs.size)
                val overrideIncomeUuids = HashSet<String>()
                for (r in incomeRevs) {
                    val payload = LinkedAliasesPayload.fromJsonString(r.linkedAliasesJson)
                    incomePayloadByUuid[r.syncUuid] = payload
                    if (payload.onlyThisRecurrenceOverride) {
                        overrideIncomeUuids.add(r.syncUuid)
                    }
                }
                for (master in masterIncomes) {
                    if (month <= master.month) continue
                    val masterPayload = incomePayloadByUuid[master.syncUuid]
                    if ((masterPayload?.effectiveRecurrenceRuleState ?: RecurrenceRuleStatus.ACTIVE) != RecurrenceRuleStatus.ACTIVE) {
                        continue
                    }
                    val resumeMinDateMillis = masterPayload?.recurrenceResumeMinDateMillis
                    val existingInMonth = incomeDao.getRecurringInstancesInMonth(master.id, month)
                    if (existingInMonth.isNotEmpty()) continue

                    val eligibleBefore = incomeDao.getRecurringInstances(master.id)
                        .filter { it.month < month && it.isRecurring }
                    val template = eligibleBefore
                        .filter { it.syncUuid !in overrideIncomeUuids }
                        .sortedWith(compareBy<Income> { it.month }.thenBy { it.date }.thenBy { it.id })
                        .lastOrNull() ?: master

                    val datesInMonth = computeRecurringDatesForMonth(
                        masterDateMillis = template.date,
                        masterMonth = template.month,
                        targetMonth = month,
                        frequency = template.frequency
                    )
                    datesInMonth.forEachIndexed { occIdx, occurrenceMillis ->
                        if (resumeMinDateMillis != null &&
                            PtBrDateUtils.startOfDayMillis(occurrenceMillis) < resumeMinDateMillis
                        ) {
                            return@forEachIndexed
                        }
                        val detUuid = CanonicalEntityHasher.spawnRecurringSyncUuid("inc", master.syncUuid, month, occIdx)
                        val alreadyTombstoned = db.syncMetadataDao().getTombstone(SyncEntityType.INCOME.name, detUuid) != null
                        if (!alreadyTombstoned && incomeDao.getIncomeBySyncUuid(detUuid) == null) {
                            val spawned = Income(
                                description = template.description,
                                amount = template.amount,
                                amountCents = template.effectiveCents,
                                date = occurrenceMillis,
                                month = month,
                                category = template.category,
                                categoryId = template.categoryId,
                                frequency = template.frequency,
                                isRecurring = true,
                                originalRecurringIncomeId = master.id,
                                notes = template.notes,
                                syncUuid = detUuid
                            )
                            val newId = incomeDao.insertIncome(spawned)
                            val writerKey = "spawn:${master.syncUuid.take(12)}"
                            syncTracker.recordCreationInTransaction(
                                entityType = SyncEntityType.INCOME,
                                syncUuid = detUuid,
                                contentHash = computeIncomeHashInTx(spawned.copy(id = newId)),
                                fixedInitialWriterAndToken = writerKey to (0L to "1:$writerKey:0")
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val YEAR_MONTH_REGEX = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
    }

    internal fun computeRecurringDatesForMonth(
        masterDateMillis: Long,
        masterMonth: String,
        targetMonth: String,
        frequency: String
    ): List<Long> = RecurrenceScheduleCalculator.computeRecurringDatesForMonth(
        masterDateMillis = masterDateMillis,
        masterMonth = masterMonth,
        targetMonth = targetMonth,
        frequency = frequency
    )

    private fun buildSafeDateInMonth(year: Int, monthZeroBased: Int, desiredDay: Int): Long =
        RecurrenceScheduleCalculator.buildSafeDateInMonth(year, monthZeroBased, desiredDay)

    suspend fun insertExpenseDirectCents(
        description: String,
        invoiceName: String?,
        amountCents: Long,
        categoryId: Long,
        paymentMethod: String,
        date: Long,
        isRecurring: Boolean,
        isInstallment: Boolean,
        totalInstallments: Int?,
        creditCardId: Long? = null,
        creditCardName: String? = null,
        notes: String? = null,
        isFixed: Boolean = isRecurring,
        recurrenceFrequency: String = "monthly",
        splitWithPerson: String? = null,
        splitSharePercent: Int? = null,
        installmentTotalMode: Boolean = false,
        paidByName: String? = null,
        splitParticipants: List<ExpenseSplitParticipant> = emptyList(),
        originId: String? = null
    ): Long = db.withTransaction {
        if (originId != null) {
            val existing = expenseDao.getExpenseByOriginId(originId)
            if (existing != null) {
                return@withTransaction existing.id
            }
        }
        require(amountCents >= 0L) { "O valor da despesa não pode ser negativo ($amountCents centavos)." }
        require(description.isNotBlank()) { "A descrição da despesa não pode ser vazia." }
        if (isInstallment && totalInstallments != null && totalInstallments > 1) {
            require(totalInstallments in 2..48) { "O número de parcelas deve estar entre 2 e 48." }
        }

        val closingDay = resolveCardClosingDay(creditCardId)
        val allocatedMonth = getAllocatedMonth(date, paymentMethod, closingDay)
        val resolvedPayer = paidByName?.trim()?.ifBlank { null }
            ?: splitParticipants.firstOrNull { it.isPayer }?.participantName

        if (isInstallment && totalInstallments != null && totalInstallments > 1) {
            val perInstallmentCentsList = if (installmentTotalMode) {
                MoneyFormatter.splitTotalAcrossInstallments(amountCents, totalInstallments)
            } else {
                List(totalInstallments) { amountCents }
            }

            val firstCents = perInstallmentCentsList.first()
            val firstExpense = Expense(
                description = description,
                invoiceName = invoiceName,
                amount = MoneyFormatter.centsToDouble(firstCents),
                amountCents = firstCents,
                categoryId = categoryId,
                paymentMethod = paymentMethod,
                date = date,
                month = allocatedMonth,
                isInstallment = true,
                currentInstallment = 1,
                totalInstallments = totalInstallments,
                creditCardId = creditCardId,
                creditCardName = creditCardName,
                notes = notes,
                isFixed = false,
                splitWithPerson = splitWithPerson,
                splitSharePercent = splitSharePercent,
                paidByName = resolvedPayer,
                originId = originId
            )
            val masterId = expenseDao.insertExpense(firstExpense)
            val savedMaster = firstExpense.copy(id = masterId, masterExpenseId = masterId)
            expenseDao.updateExpense(savedMaster)
            syncTracker.recordCreationInTransaction(
                entityType = SyncEntityType.EXPENSE,
                syncUuid = savedMaster.syncUuid,
                contentHash = computeExpenseHashInTx(savedMaster)
            )
            if (splitParticipants.isNotEmpty()) {
                persistSplitParticipantsForExpense(masterId, firstCents, splitParticipants)
            }

            for (i in 2..totalInstallments) {
                val cal = Calendar.getInstance()
                cal.timeInMillis = date
                cal.add(Calendar.MONTH, i - 1)
                val stageDate = cal.timeInMillis
                val stageAllocatedMonth = PtBrDateUtils.shiftYearMonth(allocatedMonth, i - 1)
                val stageCents = perInstallmentCentsList[i - 1]

                val installmentExpense = Expense(
                    description = description,
                    invoiceName = invoiceName,
                    amount = MoneyFormatter.centsToDouble(stageCents),
                    amountCents = stageCents,
                    categoryId = categoryId,
                    paymentMethod = paymentMethod,
                    date = stageDate,
                    month = stageAllocatedMonth,
                    isInstallment = true,
                    currentInstallment = i,
                    totalInstallments = totalInstallments,
                    masterExpenseId = masterId,
                    creditCardId = creditCardId,
                    creditCardName = creditCardName,
                    notes = notes,
                    isFixed = false,
                    splitWithPerson = splitWithPerson,
                    splitSharePercent = splitSharePercent,
                    paidByName = resolvedPayer,
                    originId = if (originId != null) "$originId/$i" else null
                )
                val instId = expenseDao.insertExpense(installmentExpense)
                val savedInst = installmentExpense.copy(id = instId)
                syncTracker.recordCreationInTransaction(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = savedInst.syncUuid,
                    contentHash = computeExpenseHashInTx(savedInst)
                )
                if (splitParticipants.isNotEmpty()) {
                    persistSplitParticipantsForExpense(instId, stageCents, splitParticipants)
                }
            }
            masterId
        } else {
            val expense = Expense(
                description = description,
                invoiceName = invoiceName,
                amount = MoneyFormatter.centsToDouble(amountCents),
                amountCents = amountCents,
                categoryId = categoryId,
                paymentMethod = paymentMethod,
                date = date,
                month = allocatedMonth,
                isRecurring = isRecurring,
                isFixed = isFixed,
                recurrenceFrequency = recurrenceFrequency,
                creditCardId = creditCardId,
                creditCardName = creditCardName,
                notes = notes,
                splitWithPerson = splitWithPerson,
                splitSharePercent = splitSharePercent,
                paidByName = resolvedPayer,
                originId = originId
            )
            val newId = expenseDao.insertExpense(expense)
            val savedExp = expense.copy(id = newId)
            syncTracker.recordCreationInTransaction(
                entityType = SyncEntityType.EXPENSE,
                syncUuid = savedExp.syncUuid,
                contentHash = computeExpenseHashInTx(savedExp)
            )
            if (splitParticipants.isNotEmpty()) {
                persistSplitParticipantsForExpense(newId, amountCents, splitParticipants)
            }
            newId
        }
    }

    suspend fun insertExpense(
        description: String,
        invoiceName: String?,
        amount: Double,
        categoryId: Long,
        paymentMethod: String,
        date: Long,
        isRecurring: Boolean,
        isInstallment: Boolean,
        totalInstallments: Int?,
        creditCardId: Long? = null,
        creditCardName: String? = null,
        notes: String? = null,
        isFixed: Boolean = isRecurring,
        recurrenceFrequency: String = "monthly",
        splitWithPerson: String? = null,
        splitSharePercent: Int? = null,
        installmentTotalMode: Boolean = false,
        paidByName: String? = null,
        splitParticipants: List<ExpenseSplitParticipant> = emptyList()
    ): Long {
        val exactCents = MoneyFormatter.doubleToCents(amount)
        return insertExpenseDirectCents(
            description = description,
            invoiceName = invoiceName,
            amountCents = exactCents,
            categoryId = categoryId,
            paymentMethod = paymentMethod,
            date = date,
            isRecurring = isRecurring,
            isInstallment = isInstallment,
            totalInstallments = totalInstallments,
            creditCardId = creditCardId,
            creditCardName = creditCardName,
            notes = notes,
            isFixed = isFixed,
            recurrenceFrequency = recurrenceFrequency,
            splitWithPerson = splitWithPerson,
            splitSharePercent = splitSharePercent,
            installmentTotalMode = installmentTotalMode,
            paidByName = paidByName,
            splitParticipants = splitParticipants
        )
    }

    private suspend fun persistSplitParticipantsForExpense(
        expenseId: Long,
        targetTotalCents: Long,
        template: List<ExpenseSplitParticipant>
    ) {
        val parentExpense = expenseDao.getExpenseById(expenseId) ?: return
        val existingList = expenseSplitDao.getParticipantsForExpenseOnce(expenseId)

        if (template.isEmpty()) {
            for (removed in existingList) {
                syncTracker.recordDeletionInTransaction(
                    entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                    syncUuid = removed.syncUuid,
                    naturalSignatureHash = CanonicalEntityHasher.naturalSignatureSplitParticipant(removed, parentExpense.syncUuid)
                )
                expenseSplitDao.deleteParticipantById(removed.id)
            }
            return
        }

        val scaledShares = if (template.sumOf { it.amountCents } == targetTotalCents) {
            template
        } else {
            ExpenseSplitCalculator.rescaleParticipantsToTotal(template, expenseId, targetTotalCents)
        }

        val unmatchedExisting = existingList.toMutableList()
        for (idx in scaledShares.indices) {
            val scaled = scaledShares[idx]
            val sourceDraft = template.getOrNull(idx)
            val matchedExisting = unmatchedExisting.firstOrNull { ex ->
                sourceDraft != null && sourceDraft.expenseId == expenseId && ex.syncUuid == sourceDraft.syncUuid
            } ?: unmatchedExisting.firstOrNull { ex ->
                ex.participantName.trim().equals(scaled.participantName.trim(), ignoreCase = true)
            }

            if (matchedExisting != null) {
                unmatchedExisting.remove(matchedExisting)
                val preservedSettled = if (matchedExisting.isPayer) true else (scaled.isSettled || matchedExisting.isSettled)
                val preservedSettledAt = if (matchedExisting.isPayer) null else (if (preservedSettled) (scaled.settledAtMillis ?: matchedExisting.settledAtMillis ?: System.currentTimeMillis()) else null)
                val updatedRow = scaled.copy(
                    id = matchedExisting.id,
                    expenseId = expenseId,
                    syncUuid = matchedExisting.syncUuid,
                    isSettled = preservedSettled,
                    settledAtMillis = preservedSettledAt
                )
                expenseSplitDao.updateParticipant(updatedRow)
                syncTracker.recordUpdateInTransaction(
                    entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                    syncUuid = updatedRow.syncUuid,
                    newContentHash = CanonicalEntityHasher.hashSplitParticipant(updatedRow, parentExpense.syncUuid)
                )
            } else {
                val freshRow = scaled.copy(
                    id = 0L,
                    expenseId = expenseId,
                    syncUuid = if (scaled.syncUuid.isNotBlank() && scaled.id == 0L) scaled.syncUuid else UUID.randomUUID().toString()
                )
                val newId = expenseSplitDao.insertParticipant(freshRow)
                val savedRow = freshRow.copy(id = newId)
                syncTracker.recordCreationInTransaction(
                    entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                    syncUuid = savedRow.syncUuid,
                    contentHash = CanonicalEntityHasher.hashSplitParticipant(savedRow, parentExpense.syncUuid)
                )
            }
        }

        for (removed in unmatchedExisting) {
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                syncUuid = removed.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureSplitParticipant(removed, parentExpense.syncUuid)
            )
            expenseSplitDao.deleteParticipantById(removed.id)
        }
    }

    suspend fun getExpenseVersioned(id: Long): VersionedEntity<Expense>? = db.withTransaction {
        val exp = expenseDao.getExpenseById(id) ?: return@withTransaction null
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)
        val token = if (rev != null && rev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(rev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }
        VersionedEntity(exp, token)
    }

    suspend fun getIncomeVersioned(id: Long): VersionedEntity<Income>? = db.withTransaction {
        val inc = incomeDao.getIncomeById(id) ?: return@withTransaction null
        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, inc.syncUuid)
        val token = if (rev != null && rev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(rev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }
        VersionedEntity(inc, token)
    }

    private suspend fun loadExpenseFutureSiblingTokensInTx(existing: Expense): Map<Long, ExpectedRevisionToken> {
        if (!existing.isRecurring || existing.isInstallment) return emptyMap()
        val masterId = existing.originalRecurringExpenseId ?: existing.id
        val master = expenseDao.getExpenseById(masterId)
        val instances = expenseDao.getRecurringInstances(masterId)
        val candidates = buildList {
            if (master != null && master.id != existing.id && master.month >= existing.month) {
                add(master)
            }
            instances.forEach { inst ->
                if (inst.id != existing.id && inst.month >= existing.month) {
                    add(inst)
                }
            }
        }.distinctBy { it.id }
        val tokenMap = LinkedHashMap<Long, ExpectedRevisionToken>(candidates.size)
        for (sib in candidates) {
            val sibRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, sib.syncUuid)
            tokenMap[sib.id] = if (sibRev != null && sibRev.currentToken.isNotBlank()) {
                ExpectedRevisionToken.Exact(sibRev.currentToken)
            } else {
                ExpectedRevisionToken.LegacyUnrevised
            }
        }
        return tokenMap
    }

    private suspend fun loadIncomeFutureSiblingTokensInTx(existing: Income): Map<Long, ExpectedRevisionToken> {
        if (!existing.isRecurring) return emptyMap()
        val masterId = existing.originalRecurringIncomeId ?: existing.id
        val master = incomeDao.getIncomeById(masterId)
        val instances = incomeDao.getRecurringInstances(masterId)
        val candidates = buildList {
            if (master != null && master.id != existing.id && master.month >= existing.month) {
                add(master)
            }
            instances.forEach { inst ->
                if (inst.id != existing.id && inst.month >= existing.month) {
                    add(inst)
                }
            }
        }.distinctBy { it.id }
        val tokenMap = LinkedHashMap<Long, ExpectedRevisionToken>(candidates.size)
        for (sib in candidates) {
            val sibRev = syncDao.getRevision(SyncEntityType.INCOME.name, sib.syncUuid)
            tokenMap[sib.id] = if (sibRev != null && sibRev.currentToken.isNotBlank()) {
                ExpectedRevisionToken.Exact(sibRev.currentToken)
            } else {
                ExpectedRevisionToken.LegacyUnrevised
            }
        }
        return tokenMap
    }

    suspend fun getExpenseFutureSiblingTokens(expenseId: Long): Map<Long, ExpectedRevisionToken> = db.withTransaction {
        val existing = expenseDao.getExpenseById(expenseId) ?: return@withTransaction emptyMap()
        loadExpenseFutureSiblingTokensInTx(existing)
    }

    suspend fun getIncomeFutureSiblingTokens(incomeId: Long): Map<Long, ExpectedRevisionToken> = db.withTransaction {
        val existing = incomeDao.getIncomeById(incomeId) ?: return@withTransaction emptyMap()
        loadIncomeFutureSiblingTokensInTx(existing)
    }

    suspend fun getExpenseEditSnapshot(
        expenseId: Long
    ): Pair<VersionedEntity<Expense>, Map<Long, ExpectedRevisionToken>>? = db.withTransaction {
        val exp = expenseDao.getExpenseById(expenseId) ?: return@withTransaction null
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)
        val token = if (rev != null && rev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(rev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }
        VersionedEntity(exp, token) to loadExpenseFutureSiblingTokensInTx(exp)
    }

    suspend fun getIncomeEditSnapshot(
        incomeId: Long
    ): Pair<VersionedEntity<Income>, Map<Long, ExpectedRevisionToken>>? = db.withTransaction {
        val inc = incomeDao.getIncomeById(incomeId) ?: return@withTransaction null
        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, inc.syncUuid)
        val token = if (rev != null && rev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(rev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }
        VersionedEntity(inc, token) to loadIncomeFutureSiblingTokensInTx(inc)
    }

    private suspend fun setOnlyThisRecurrenceOverrideInTx(
        entityType: SyncEntityType,
        syncUuid: String,
        isOnlyThisOverride: Boolean
    ) {
        val rev = syncDao.getRevision(entityType.name, syncUuid) ?: return
        val currentPayload = LinkedAliasesPayload.fromJsonString(rev.linkedAliasesJson)
        if (currentPayload.onlyThisRecurrenceOverride == isOnlyThisOverride) return
        val updatedPayload = currentPayload.copy(onlyThisRecurrenceOverride = isOnlyThisOverride)
        syncDao.upsertRevision(
            rev.copy(linkedAliasesJson = updatedPayload.toJsonString())
        )
    }

    private suspend fun verifySiblingRevisionInTx(
        entityType: SyncEntityType,
        sibId: Long,
        sibSyncUuid: String,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>?,
        sibRev: EntityRevisionEntity?
    ): UpdateResult.ConcurrencyConflict? {
        if (expectedSiblingTokens != null) {
            val expectedSibToken = expectedSiblingTokens[sibId] ?: ExpectedRevisionToken.LegacyUnrevised
            return verifyEntityRevisionToken(entityType, sibId, sibSyncUuid, expectedSibToken, sibRev)
        }
        if (sibRev != null && sibRev.currentToken.isBlank()) {
            return UpdateResult.ConcurrencyConflict(
                entityId = sibId,
                syncUuid = sibSyncUuid,
                expectedToken = ExpectedRevisionToken.LegacyUnrevised,
                actualToken = sibRev.currentToken
            )
        }
        val inTxToken = if (sibRev != null) {
            ExpectedRevisionToken.Exact(sibRev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }
        return verifyEntityRevisionToken(entityType, sibId, sibSyncUuid, inTxToken, sibRev)
    }

    suspend fun updateExpenseMetadata(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        description: String,
        categoryId: Long,
        date: Long,
        notes: String?,
        invoiceName: String? = null,
        isRecurring: Boolean = false,
        recurrenceFrequency: String = "monthly"
    ): UpdateResult<Expense> = db.withTransaction {
        if (description.isBlank()) {
            return@withTransaction UpdateResult.ValidationError("description", "A descrição não pode ser vazia.")
        }
        val existing = expenseDao.getExpenseById(id)
            ?: return@withTransaction UpdateResult.EntityNotFound(id)

        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, existing.syncUuid)
        when (expectedToken) {
            is ExpectedRevisionToken.LegacyUnrevised -> {
                if (rev != null) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = id,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                }
            }
            is ExpectedRevisionToken.Exact -> {
                if (rev == null) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = id,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = null
                    )
                }
                if (rev.currentToken != expectedToken.token) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = id,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                }
            }
        }

        val newMonth = resolveUpdatedExpenseMonth(
            existing = existing,
            newDate = date,
            newPaymentMethod = existing.paymentMethod,
            newCreditCardId = existing.creditCardId
        )
        val updated = existing.copy(
            description = description.trim(),
            categoryId = categoryId,
            date = date,
            month = newMonth,
            notes = notes?.trim()?.ifBlank { null },
            invoiceName = invoiceName?.trim()?.ifBlank { null },
            isRecurring = isRecurring,
            isFixed = isRecurring,
            recurrenceFrequency = recurrenceFrequency
        )
        expenseDao.updateExpense(updated)
        val newHash = computeExpenseHashInTx(updated)
        if (rev == null) {
            syncTracker.recordCreationInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash)
        } else {
            syncTracker.recordUpdateInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash, forceEvenIfSameHash = true)
        }
        val updatedRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, updated.syncUuid)
        UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
    }

    suspend fun updateExpenseAmount(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        amountCents: Long,
        paymentMethod: String,
        creditCardId: Long?,
        splitParticipants: List<ExpenseSplitParticipant>? = null
    ): UpdateResult<Expense> = db.withTransaction {
        if (amountCents < 0L) {
            return@withTransaction UpdateResult.ValidationError("amountCents", "O valor não pode ser negativo ($amountCents centavos).")
        }
        if (paymentMethod == "credit_card" && creditCardId == null) {
            return@withTransaction UpdateResult.ValidationError("creditCardId", "Selecione um cartão de crédito válido.")
        }
        val existing = expenseDao.getExpenseById(id)
            ?: return@withTransaction UpdateResult.EntityNotFound(id)

        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, existing.syncUuid)
        when (expectedToken) {
            is ExpectedRevisionToken.LegacyUnrevised -> {
                if (rev != null) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = id,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                }
            }
            is ExpectedRevisionToken.Exact -> {
                if (rev == null) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = id,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = null
                    )
                }
                if (rev.currentToken != expectedToken.token) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = id,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                }
            }
        }

        val existingParticipants = expenseSplitDao.getParticipantsForExpenseOnce(id)
        val settledNonPayers = existingParticipants.filter { it.isSettled && !it.isPayer }
        if (settledNonPayers.isNotEmpty()) {
            if (amountCents != existing.amountCents) {
                val names = settledNonPayers.joinToString(", ") { it.participantName }
                return@withTransaction UpdateResult.ValidationError(
                    "splitParticipants",
                    "Não é permitido alterar o valor de despesa com participante(s) já quitado(s) ($names)."
                )
            }
            if (splitParticipants != null) {
                for (settled in settledNonPayers) {
                    val draft = splitParticipants.firstOrNull {
                        (it.syncUuid.isNotBlank() && it.syncUuid == settled.syncUuid) ||
                            it.participantName.trim().equals(settled.participantName.trim(), ignoreCase = true)
                    }
                    if (draft == null || draft.amountCents != settled.amountCents || !draft.isSettled) {
                        return@withTransaction UpdateResult.ValidationError(
                            "splitParticipants",
                            "Não é permitido alterar ou remover participante já quitado (${settled.participantName})."
                        )
                    }
                }
            }
        }

        if (existingParticipants.isNotEmpty() && amountCents != existing.amountCents && splitParticipants == null) {
            return@withTransaction UpdateResult.ValidationError(
                "splitParticipants",
                "A despesa possui rateio e o valor foi alterado. Forneça a nova distribuição explícita dos participantes."
            )
        }

        if (splitParticipants != null && splitParticipants.isNotEmpty()) {
            val sumShares = splitParticipants.sumOf { it.amountCents }
            if (sumShares != amountCents) {
                return@withTransaction UpdateResult.ValidationError(
                    "splitParticipants",
                    "A soma das cotas ($sumShares centavos) diverge do total da despesa ($amountCents centavos)."
                )
            }
        }

        val finalCardId = if (paymentMethod == "credit_card") creditCardId else null
        val finalCardName = if (finalCardId != null) creditCardDao.getCreditCardById(finalCardId)?.name else null
        val newMonth = resolveUpdatedExpenseMonth(
            existing = existing,
            newDate = existing.date,
            newPaymentMethod = paymentMethod,
            newCreditCardId = finalCardId
        )
        val resolvedPayer = if (splitParticipants != null) {
            splitParticipants.firstOrNull { it.isPayer }?.participantName
        } else existing.paidByName

        val updated = existing.copy(
            amountCents = amountCents,
            amount = MoneyFormatter.centsToDouble(amountCents),
            paymentMethod = paymentMethod,
            creditCardId = finalCardId,
            creditCardName = finalCardName,
            month = newMonth,
            paidByName = resolvedPayer
        )
        expenseDao.updateExpense(updated)
        if (splitParticipants != null) {
            persistSplitParticipantsForExpense(id, amountCents, splitParticipants)
        }

        val newHash = computeExpenseHashInTx(updated)
        if (rev == null) {
            syncTracker.recordCreationInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash)
        } else {
            syncTracker.recordUpdateInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash, forceEvenIfSameHash = true)
        }
        val updatedRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, updated.syncUuid)
        UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
    }

    private suspend fun verifyEntityRevisionToken(
        entityType: SyncEntityType,
        entityId: Long,
        syncUuid: String,
        expectedToken: ExpectedRevisionToken,
        rev: EntityRevisionEntity?
    ): UpdateResult.ConcurrencyConflict? {
        return when (expectedToken) {
            is ExpectedRevisionToken.LegacyUnrevised -> {
                if (rev != null) {
                    UpdateResult.ConcurrencyConflict(
                        entityId = entityId,
                        syncUuid = syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                } else null
            }
            is ExpectedRevisionToken.Exact -> {
                if (rev == null || rev.currentToken != expectedToken.token) {
                    UpdateResult.ConcurrencyConflict(
                        entityId = entityId,
                        syncUuid = syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev?.currentToken
                    )
                } else null
            }
        }
    }

    private fun shiftDayIntoMonthIfValid(targetMonth: String, desiredDay: Int, fallbackDateMillis: Long): Long {
        if (!YEAR_MONTH_REGEX.matches(targetMonth)) return fallbackDateMillis
        val year = targetMonth.substring(0, 4).toIntOrNull() ?: return fallbackDateMillis
        val monthZeroBased = (targetMonth.substring(5, 7).toIntOrNull() ?: return fallbackDateMillis) - 1
        return buildSafeDateInMonth(year, monthZeroBased, desiredDay)
    }

    suspend fun updateExpenseUnified(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        description: String,
        categoryId: Long,
        date: Long,
        notes: String?,
        invoiceName: String?,
        isRecurring: Boolean,
        recurrenceFrequency: String,
        amountCents: Long,
        paymentMethod: String,
        creditCardId: Long?,
        splitParticipants: List<ExpenseSplitParticipant>? = null,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.ONLY_THIS,
        isFixed: Boolean? = null,
        splitWithPerson: String? = null,
        splitSharePercent: Int? = null,
        updateSimpleSplit: Boolean = false,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null
    ): UpdateResult<Expense> {
        val result = db.withTransaction {
            if (description.isBlank()) {
                return@withTransaction UpdateResult.ValidationError("description", "A descrição não pode ser vazia.")
            }
            if (amountCents < 0L) {
                return@withTransaction UpdateResult.ValidationError("amountCents", "O valor não pode ser negativo ($amountCents centavos).")
            }
            if (paymentMethod == "credit_card" && creditCardId == null) {
                return@withTransaction UpdateResult.ValidationError("creditCardId", "Selecione um cartão de crédito válido.")
            }
            val existing = expenseDao.getExpenseById(id)
                ?: return@withTransaction UpdateResult.EntityNotFound(id)

            val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, existing.syncUuid)
            verifyEntityRevisionToken(SyncEntityType.EXPENSE, id, existing.syncUuid, expectedToken, rev)?.let { conflict ->
                return@withTransaction conflict
            }

            val existingParticipants = expenseSplitDao.getParticipantsForExpenseOnce(id)
            val settledNonPayers = existingParticipants.filter { it.isSettled && !it.isPayer }
            if (settledNonPayers.isNotEmpty()) {
                if (amountCents != existing.amountCents) {
                    val names = settledNonPayers.joinToString(", ") { it.participantName }
                    return@withTransaction UpdateResult.ValidationError(
                        "splitParticipants",
                        "Não é permitido alterar o valor de despesa com participante(s) já quitado(s) ($names)."
                    )
                }
                if (splitParticipants != null) {
                    for (settled in settledNonPayers) {
                        val draft = splitParticipants.firstOrNull {
                            (it.syncUuid.isNotBlank() && it.syncUuid == settled.syncUuid) ||
                                it.participantName.trim().equals(settled.participantName.trim(), ignoreCase = true)
                        }
                        if (draft == null || draft.amountCents != settled.amountCents || !draft.isSettled) {
                            return@withTransaction UpdateResult.ValidationError(
                                "splitParticipants",
                                "Não é permitido alterar ou remover participante já quitado (${settled.participantName})."
                            )
                        }
                    }
                }
            }

            if (existingParticipants.isNotEmpty() && amountCents != existing.amountCents && splitParticipants == null) {
                return@withTransaction UpdateResult.ValidationError(
                    "splitParticipants",
                    "A despesa possui rateio e o valor foi alterado. Forneça a nova distribuição explícita dos participantes."
                )
            }

            if (splitParticipants != null && splitParticipants.isNotEmpty()) {
                val sumShares = splitParticipants.sumOf { it.amountCents }
                if (sumShares != amountCents) {
                    return@withTransaction UpdateResult.ValidationError(
                        "splitParticipants",
                        "A soma das cotas ($sumShares centavos) diverge do total da despesa ($amountCents centavos)."
                    )
                }
            }

            val finalCardId = if (paymentMethod == "credit_card") creditCardId else null
            val finalCardName = if (finalCardId != null) creditCardDao.getCreditCardById(finalCardId)?.name else null
            val newMonth = resolveUpdatedExpenseMonth(
                existing = existing,
                newDate = date,
                newPaymentMethod = paymentMethod,
                newCreditCardId = finalCardId
            )
            val resolvedPayer = if (splitParticipants != null) {
                splitParticipants.firstOrNull { it.isPayer }?.participantName
            } else if (updateSimpleSplit && splitWithPerson.isNullOrBlank()) {
                null
            } else {
                existing.paidByName
            }
            val resolvedIsFixed = isFixed ?: isRecurring
            val resolvedSplitWithPerson = if (updateSimpleSplit) splitWithPerson?.trim()?.ifBlank { null } else existing.splitWithPerson
            val resolvedSplitSharePercent = if (updateSimpleSplit) splitSharePercent else existing.splitSharePercent

            // Identify future siblings when editing a recurring series with THIS_AND_FUTURE
            val siblingsToUpdate: List<Expense> = if (isRecurring && !existing.isInstallment && recurrenceScope == RecurrenceEditScope.THIS_AND_FUTURE) {
                val masterId = existing.originalRecurringExpenseId ?: existing.id
                val masterExpense = expenseDao.getExpenseById(masterId)
                val instances = expenseDao.getRecurringInstances(masterId)
                buildList {
                    if (masterExpense != null && masterExpense.id != existing.id &&
                        (masterExpense.month > newMonth || (masterExpense.month == newMonth && masterExpense.date >= date))
                    ) {
                        add(masterExpense)
                    }
                    instances.forEach { inst ->
                        if (inst.id != existing.id &&
                            (inst.month > newMonth || (inst.month == newMonth && inst.date >= date))
                        ) {
                            add(inst)
                        }
                    }
                }
                    .distinctBy { it.id }
                    .sortedWith(compareBy<Expense> { it.month }.thenBy { it.date }.thenBy { it.id })
            } else {
                emptyList()
            }

            // Pre-validate ALL future siblings BEFORE writing anything so failures/conflicts roll back cleanly
            val validatedSiblingRevs = LinkedHashMap<Long, EntityRevisionEntity?>(siblingsToUpdate.size)
            for (sib in siblingsToUpdate) {
                val sibRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, sib.syncUuid)
                verifySiblingRevisionInTx(
                    entityType = SyncEntityType.EXPENSE,
                    sibId = sib.id,
                    sibSyncUuid = sib.syncUuid,
                    expectedSiblingTokens = expectedSiblingTokens,
                    sibRev = sibRev
                )?.let { conflict ->
                    return@withTransaction conflict
                }
                validatedSiblingRevs[sib.id] = sibRev

                val sibParticipants = expenseSplitDao.getParticipantsForExpenseOnce(sib.id)
                val sibSettledNonPayers = sibParticipants.filter { it.isSettled && !it.isPayer }
                if (sibSettledNonPayers.isNotEmpty()) {
                    if (amountCents != sib.amountCents) {
                        val names = sibSettledNonPayers.joinToString(", ") { it.participantName }
                        return@withTransaction UpdateResult.ValidationError(
                            "splitParticipants",
                            "Não é permitido alterar o valor da ocorrência futura (${PtBrDateUtils.formatMonthYearShort(sib.month)}): participante(s) já quitado(s) ($names)."
                        )
                    }
                    if (splitParticipants != null) {
                        for (settled in sibSettledNonPayers) {
                            val draft = splitParticipants.firstOrNull {
                                it.participantName.trim().equals(settled.participantName.trim(), ignoreCase = true)
                            }
                            if (draft == null || draft.amountCents != settled.amountCents) {
                                return@withTransaction UpdateResult.ValidationError(
                                    "splitParticipants",
                                    "Não é permitido alterar ou remover participante já quitado (${settled.participantName}) em ${PtBrDateUtils.formatMonthYearShort(sib.month)}."
                                )
                            }
                        }
                    }
                }
                if (sibParticipants.isNotEmpty() && amountCents != sib.amountCents && splitParticipants == null) {
                    return@withTransaction UpdateResult.ValidationError(
                        "splitParticipants",
                        "A ocorrência futura (${PtBrDateUtils.formatMonthYearShort(sib.month)}) possui rateio e o valor foi alterado. Forneça a nova distribuição."
                    )
                }
            }

            // Commit primary entity
            val updated = existing.copy(
                description = description.trim(),
                invoiceName = invoiceName?.trim()?.ifBlank { null },
                amount = MoneyFormatter.centsToDouble(amountCents),
                amountCents = amountCents,
                categoryId = categoryId,
                paymentMethod = paymentMethod,
                creditCardId = finalCardId,
                creditCardName = finalCardName,
                date = date,
                month = newMonth,
                notes = notes?.trim()?.ifBlank { null },
                isRecurring = isRecurring,
                isFixed = resolvedIsFixed,
                recurrenceFrequency = recurrenceFrequency,
                splitWithPerson = resolvedSplitWithPerson,
                splitSharePercent = resolvedSplitSharePercent,
                paidByName = resolvedPayer
            )
            expenseDao.updateExpense(updated)
            if (splitParticipants != null) {
                persistSplitParticipantsForExpense(id, amountCents, splitParticipants)
            }

            val newHash = computeExpenseHashInTx(updated)
            if (rev == null) {
                syncTracker.recordCreationInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash)
            } else {
                syncTracker.recordUpdateInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash, forceEvenIfSameHash = true)
            }
            if (updated.originalRecurringExpenseId != null) {
                setOnlyThisRecurrenceOverrideInTx(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = updated.syncUuid,
                    isOnlyThisOverride = (recurrenceScope == RecurrenceEditScope.ONLY_THIS)
                )
            }

            // Commit all validated future siblings atomically inside the same transaction
            val oldDay = Calendar.getInstance().apply { timeInMillis = existing.date }.get(Calendar.DAY_OF_MONTH)
            val newDay = Calendar.getInstance().apply { timeInMillis = date }.get(Calendar.DAY_OF_MONTH)
            val isMonthlyOrYearly = recurrenceFrequency.lowercase() in setOf("monthly", "mensal", "yearly", "anual")
            val shouldAdjustSiblingDay = isMonthlyOrYearly && newDay != oldDay

            for (sib in siblingsToUpdate) {
                val sibDate = if (shouldAdjustSiblingDay && sib.month > newMonth) {
                    shiftDayIntoMonthIfValid(sib.month, newDay, sib.date)
                } else {
                    sib.date
                }
                val updatedSib = sib.copy(
                    description = description.trim(),
                    invoiceName = invoiceName?.trim()?.ifBlank { null },
                    amount = MoneyFormatter.centsToDouble(amountCents),
                    amountCents = amountCents,
                    categoryId = categoryId,
                    paymentMethod = paymentMethod,
                    creditCardId = finalCardId,
                    creditCardName = finalCardName,
                    date = sibDate,
                    notes = notes?.trim()?.ifBlank { null },
                    isRecurring = isRecurring,
                    isFixed = resolvedIsFixed,
                    recurrenceFrequency = recurrenceFrequency,
                    splitWithPerson = resolvedSplitWithPerson,
                    splitSharePercent = resolvedSplitSharePercent,
                    paidByName = resolvedPayer
                )
                expenseDao.updateExpense(updatedSib)
                if (splitParticipants != null) {
                    val sanitizedForSibling = splitParticipants.map { draft ->
                        draft.copy(
                            id = 0L,
                            expenseId = sib.id,
                            syncUuid = "",
                            isSettled = if (draft.isPayer) true else false,
                            settledAtMillis = null
                        )
                    }
                    persistSplitParticipantsForExpense(sib.id, amountCents, sanitizedForSibling)
                }
                val sibRev = validatedSiblingRevs[sib.id]
                val sibHash = computeExpenseHashInTx(updatedSib)
                if (sibRev == null) {
                    syncTracker.recordCreationInTransaction(SyncEntityType.EXPENSE, updatedSib.syncUuid, sibHash)
                } else {
                    syncTracker.recordUpdateInTransaction(SyncEntityType.EXPENSE, updatedSib.syncUuid, sibHash, forceEvenIfSameHash = true)
                }
                setOnlyThisRecurrenceOverrideInTx(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = updatedSib.syncUuid,
                    isOnlyThisOverride = false
                )
            }

            val updatedRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, updated.syncUuid)
            UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
        }
        return result
    }

    suspend fun convertExpenseToInstallmentsSecure(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        description: String,
        categoryId: Long,
        date: Long,
        notes: String?,
        invoiceName: String?,
        amountCents: Long,
        paymentMethod: String,
        creditCardId: Long?,
        totalInstallments: Int,
        installmentTotalMode: Boolean,
        splitParticipants: List<ExpenseSplitParticipant>? = null,
        splitWithPerson: String? = null,
        splitSharePercent: Int? = null,
        updateSimpleSplit: Boolean = false
    ): UpdateResult<Expense> {
        val result = db.withTransaction {
            val cleanDesc = description.trim()
            if (cleanDesc.isBlank()) {
                return@withTransaction UpdateResult.ValidationError("description", "A descrição não pode ser vazia.")
            }
            if (paymentMethod != "credit_card") {
                return@withTransaction UpdateResult.ValidationError(
                    "paymentMethod",
                    "Somente compras no cartão de crédito podem ser parceladas."
                )
            }
            if (totalInstallments !in InstallmentPreviewCalculator.MIN_INSTALLMENTS..InstallmentPreviewCalculator.MAX_INSTALLMENTS) {
                return@withTransaction UpdateResult.ValidationError(
                    "totalInstallments",
                    "O número de parcelas deve estar entre ${InstallmentPreviewCalculator.MIN_INSTALLMENTS} e ${InstallmentPreviewCalculator.MAX_INSTALLMENTS}."
                )
            }
            val preview = InstallmentPreviewCalculator.calculate(
                inputCents = amountCents,
                installmentCount = totalInstallments,
                installmentTotalMode = installmentTotalMode
            )
            if (preview !is InstallmentPreviewResult.Valid) {
                val msg = (preview as InstallmentPreviewResult.Invalid).reason
                return@withTransaction UpdateResult.ValidationError("amountCents", msg)
            }

            val existing = expenseDao.getExpenseById(id)
                ?: return@withTransaction UpdateResult.EntityNotFound(id)

            val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, existing.syncUuid)
            verifyEntityRevisionToken(SyncEntityType.EXPENSE, id, existing.syncUuid, expectedToken, rev)?.let { conflict ->
                return@withTransaction conflict
            }

            if (existing.isInstallment ||
                existing.masterExpenseId != null ||
                existing.currentInstallment != null ||
                existing.totalInstallments != null ||
                expenseDao.getInstallmentsByMasterId(id).isNotEmpty()
            ) {
                return@withTransaction UpdateResult.ValidationError(
                    "isInstallment",
                    "Este lançamento já faz parte de um parcelamento e não pode ser reparcelado."
                )
            }

            if (existing.isRecurring ||
                existing.originalRecurringExpenseId != null ||
                expenseDao.getRecurringInstances(id).isNotEmpty()
            ) {
                return@withTransaction UpdateResult.ValidationError(
                    "isRecurring",
                    "Despesas recorrentes não podem ser convertidas em compra parcelada."
                )
            }

            val resolvedCardName: String? = if (creditCardId != null) {
                val card = creditCardDao.getCreditCardById(creditCardId)
                    ?: return@withTransaction UpdateResult.ValidationError(
                        "creditCardId",
                        "Cartão de crédito selecionado não foi encontrado."
                    )
                card.name
            } else {
                null
            }

            val firstCents = preview.perInstallmentCents.first()
            val existingParticipants = expenseSplitDao.getParticipantsForExpenseOnce(id)
            val settledNonPayers = existingParticipants.filter { it.isSettled && !it.isPayer }
            if (settledNonPayers.isNotEmpty()) {
                val names = settledNonPayers.joinToString(", ") { it.participantName }
                return@withTransaction UpdateResult.ValidationError(
                    "splitParticipants",
                    "Não é permitido parcelar despesa com participante(s) já quitado(s) ($names)."
                )
            }

            if (splitParticipants != null) {
                val incomingSettled = splitParticipants.filter { it.isSettled && !it.isPayer }
                if (incomingSettled.isNotEmpty()) {
                    val names = incomingSettled.joinToString(", ") { it.participantName }
                    return@withTransaction UpdateResult.ValidationError(
                        "splitParticipants",
                        "Não é permitido converter em parcelamento com participante(s) já quitado(s) ($names)."
                    )
                }
                if (splitParticipants.isNotEmpty()) {
                    val sumShares = splitParticipants.sumOf { it.amountCents }
                    val matchesFirst = sumShares == firstCents
                    val matchesTotalInput = installmentTotalMode && sumShares == amountCents
                    if (!matchesFirst && !matchesTotalInput) {
                        return@withTransaction UpdateResult.ValidationError(
                            "splitParticipants",
                            "A soma das cotas ($sumShares centavos) diverge do valor configurado para o parcelamento."
                        )
                    }
                }
            } else if (existingParticipants.isNotEmpty() && firstCents != existing.amountCents) {
                return@withTransaction UpdateResult.ValidationError(
                    "splitParticipants",
                    "A despesa possui rateio e o valor da parcela divergiu do original. Forneça a nova distribuição dos participantes."
                )
            }

            val firstMonth = resolveUpdatedExpenseMonth(
                existing = existing,
                newDate = date,
                newPaymentMethod = paymentMethod,
                newCreditCardId = creditCardId
            )

            val resolvedSplitWithPerson = if (updateSimpleSplit) {
                splitWithPerson?.trim()?.ifBlank { null }
            } else {
                existing.splitWithPerson
            }
            val resolvedSplitSharePercent = if (updateSimpleSplit) {
                splitSharePercent
            } else {
                existing.splitSharePercent
            }
            val resolvedPayer = if (splitParticipants != null) {
                splitParticipants.firstOrNull { it.isPayer }?.participantName
            } else if (updateSimpleSplit && splitWithPerson.isNullOrBlank()) {
                null
            } else {
                existing.paidByName
            }

            val cleanInvoice = invoiceName?.trim()?.ifBlank { null }
            val cleanNotes = notes?.trim()?.ifBlank { null }

            val updatedMaster = existing.copy(
                description = cleanDesc,
                invoiceName = cleanInvoice,
                amount = MoneyFormatter.centsToDouble(firstCents),
                amountCents = firstCents,
                categoryId = categoryId,
                paymentMethod = paymentMethod,
                date = date,
                month = firstMonth,
                isInstallment = true,
                currentInstallment = 1,
                totalInstallments = totalInstallments,
                masterExpenseId = existing.id,
                isRecurring = false,
                isFixed = false,
                originalRecurringExpenseId = null,
                creditCardId = creditCardId,
                creditCardName = resolvedCardName,
                notes = cleanNotes,
                splitWithPerson = resolvedSplitWithPerson,
                splitSharePercent = resolvedSplitSharePercent,
                paidByName = resolvedPayer
            )
            expenseDao.updateExpense(updatedMaster)

            if (splitParticipants != null) {
                val firstTemplate = if (splitParticipants.isNotEmpty() && splitParticipants.sumOf { it.amountCents } != firstCents) {
                    ExpenseSplitCalculator.rescaleParticipantsToTotal(splitParticipants, existing.id, firstCents)
                } else {
                    splitParticipants
                }
                persistSplitParticipantsForExpense(existing.id, firstCents, firstTemplate)
            }

            val masterHash = computeExpenseHashInTx(updatedMaster)
            if (rev == null) {
                syncTracker.recordCreationInTransaction(SyncEntityType.EXPENSE, updatedMaster.syncUuid, masterHash)
            } else {
                syncTracker.recordUpdateInTransaction(SyncEntityType.EXPENSE, updatedMaster.syncUuid, masterHash, forceEvenIfSameHash = true)
            }

            val effectiveSplitTemplate: List<ExpenseSplitParticipant> = splitParticipants ?: existingParticipants
            for (i in 2..totalInstallments) {
                val cal = Calendar.getInstance()
                cal.timeInMillis = date
                cal.add(Calendar.MONTH, i - 1)
                val stageDate = cal.timeInMillis
                val stageMonth = PtBrDateUtils.shiftYearMonth(firstMonth, i - 1)
                val stageCents = preview.perInstallmentCents[i - 1]
                val stageOriginId = existing.originId?.let { "$it/$i" }

                val installmentExpense = Expense(
                    description = cleanDesc,
                    invoiceName = cleanInvoice,
                    amount = MoneyFormatter.centsToDouble(stageCents),
                    amountCents = stageCents,
                    categoryId = categoryId,
                    paymentMethod = paymentMethod,
                    date = stageDate,
                    month = stageMonth,
                    isInstallment = true,
                    currentInstallment = i,
                    totalInstallments = totalInstallments,
                    masterExpenseId = existing.id,
                    isRecurring = false,
                    isFixed = false,
                    creditCardId = creditCardId,
                    creditCardName = resolvedCardName,
                    notes = cleanNotes,
                    splitWithPerson = resolvedSplitWithPerson,
                    splitSharePercent = resolvedSplitSharePercent,
                    paidByName = resolvedPayer,
                    originId = stageOriginId
                )
                val instId = expenseDao.insertExpense(installmentExpense)
                val savedInst = installmentExpense.copy(id = instId)
                syncTracker.recordCreationInTransaction(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = savedInst.syncUuid,
                    contentHash = computeExpenseHashInTx(savedInst)
                )
                if (effectiveSplitTemplate.isNotEmpty()) {
                    val templateForInst = effectiveSplitTemplate.map { p ->
                        p.copy(
                            id = 0L,
                            expenseId = instId,
                            syncUuid = "",
                            isSettled = p.isPayer,
                            settledAtMillis = null
                        )
                    }
                    persistSplitParticipantsForExpense(instId, stageCents, templateForInst)
                }
            }

            val updatedRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, updatedMaster.syncUuid)
            UpdateResult.Success(updatedMaster, updatedRev?.currentToken ?: "")
        }
        return result
    }

    suspend fun updateIncomeMetadata(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        description: String,
        categoryId: Long?,
        category: String,
        date: Long,
        notes: String?,
        isRecurring: Boolean = false,
        frequency: String = "once"
    ): UpdateResult<Income> = db.withTransaction {
        if (description.isBlank()) {
            return@withTransaction UpdateResult.ValidationError("description", "A descrição não pode ser vazia.")
        }
        val existing = incomeDao.getIncomeById(id)
            ?: return@withTransaction UpdateResult.EntityNotFound(id)

        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, existing.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.INCOME, id, existing.syncUuid, expectedToken, rev)?.let { conflict ->
            return@withTransaction conflict
        }

        val newMonth = resolveUpdatedIncomeMonth(existing, date)
        val updated = existing.copy(
            description = description.trim(),
            categoryId = categoryId,
            category = category,
            date = date,
            month = newMonth,
            notes = notes?.trim()?.ifBlank { null },
            isRecurring = isRecurring,
            frequency = frequency
        )
        incomeDao.updateIncome(updated)
        val newHash = computeIncomeHashInTx(updated)
        if (rev == null) {
            syncTracker.recordCreationInTransaction(SyncEntityType.INCOME, updated.syncUuid, newHash)
        } else {
            syncTracker.recordUpdateInTransaction(SyncEntityType.INCOME, updated.syncUuid, newHash, forceEvenIfSameHash = true)
        }
        val updatedRev = syncDao.getRevision(SyncEntityType.INCOME.name, updated.syncUuid)
        UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
    }

    suspend fun updateIncomeAmount(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        amountCents: Long
    ): UpdateResult<Income> = db.withTransaction {
        if (amountCents < 0L) {
            return@withTransaction UpdateResult.ValidationError("amountCents", "O valor não pode ser negativo ($amountCents centavos).")
        }
        val existing = incomeDao.getIncomeById(id)
            ?: return@withTransaction UpdateResult.EntityNotFound(id)

        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, existing.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.INCOME, id, existing.syncUuid, expectedToken, rev)?.let { conflict ->
            return@withTransaction conflict
        }

        val updated = existing.copy(
            amountCents = amountCents,
            amount = MoneyFormatter.centsToDouble(amountCents)
        )
        incomeDao.updateIncome(updated)
        val newHash = computeIncomeHashInTx(updated)
        if (rev == null) {
            syncTracker.recordCreationInTransaction(SyncEntityType.INCOME, updated.syncUuid, newHash)
        } else {
            syncTracker.recordUpdateInTransaction(SyncEntityType.INCOME, updated.syncUuid, newHash, forceEvenIfSameHash = true)
        }
        val updatedRev = syncDao.getRevision(SyncEntityType.INCOME.name, updated.syncUuid)
        UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
    }

    suspend fun updateIncomeUnified(
        id: Long,
        expectedToken: ExpectedRevisionToken,
        description: String,
        categoryId: Long?,
        category: String,
        date: Long,
        notes: String?,
        isRecurring: Boolean,
        frequency: String,
        amountCents: Long,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.ONLY_THIS,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null
    ): UpdateResult<Income> {
        val result = db.withTransaction {
            if (description.isBlank()) {
                return@withTransaction UpdateResult.ValidationError("description", "A descrição não pode ser vazia.")
            }
            if (amountCents < 0L) {
                return@withTransaction UpdateResult.ValidationError("amountCents", "O valor não pode ser negativo ($amountCents centavos).")
            }
            val existing = incomeDao.getIncomeById(id)
                ?: return@withTransaction UpdateResult.EntityNotFound(id)

            val rev = syncDao.getRevision(SyncEntityType.INCOME.name, existing.syncUuid)
            verifyEntityRevisionToken(SyncEntityType.INCOME, id, existing.syncUuid, expectedToken, rev)?.let { conflict ->
                return@withTransaction conflict
            }

            val newMonth = resolveUpdatedIncomeMonth(existing, date)

            val siblingsToUpdate: List<Income> = if (isRecurring && recurrenceScope == RecurrenceEditScope.THIS_AND_FUTURE) {
                val masterId = existing.originalRecurringIncomeId ?: existing.id
                val masterIncome = incomeDao.getIncomeById(masterId)
                val instances = incomeDao.getRecurringInstances(masterId)
                buildList {
                    if (masterIncome != null && masterIncome.id != existing.id &&
                        (masterIncome.month > newMonth || (masterIncome.month == newMonth && masterIncome.date >= date))
                    ) {
                        add(masterIncome)
                    }
                    instances.forEach { inst ->
                        if (inst.id != existing.id &&
                            (inst.month > newMonth || (inst.month == newMonth && inst.date >= date))
                        ) {
                            add(inst)
                        }
                    }
                }
                    .distinctBy { it.id }
                    .sortedWith(compareBy<Income> { it.month }.thenBy { it.date }.thenBy { it.id })
            } else {
                emptyList()
            }

            val validatedSiblingRevs = LinkedHashMap<Long, EntityRevisionEntity?>(siblingsToUpdate.size)
            for (sib in siblingsToUpdate) {
                val sibRev = syncDao.getRevision(SyncEntityType.INCOME.name, sib.syncUuid)
                verifySiblingRevisionInTx(
                    entityType = SyncEntityType.INCOME,
                    sibId = sib.id,
                    sibSyncUuid = sib.syncUuid,
                    expectedSiblingTokens = expectedSiblingTokens,
                    sibRev = sibRev
                )?.let { conflict ->
                    return@withTransaction conflict
                }
                validatedSiblingRevs[sib.id] = sibRev
            }

            val updated = existing.copy(
                description = description.trim(),
                amount = MoneyFormatter.centsToDouble(amountCents),
                amountCents = amountCents,
                categoryId = categoryId,
                category = category,
                date = date,
                month = newMonth,
                notes = notes?.trim()?.ifBlank { null },
                isRecurring = isRecurring,
                frequency = frequency
            )
            incomeDao.updateIncome(updated)
            val newHash = computeIncomeHashInTx(updated)
            if (rev == null) {
                syncTracker.recordCreationInTransaction(SyncEntityType.INCOME, updated.syncUuid, newHash)
            } else {
                syncTracker.recordUpdateInTransaction(SyncEntityType.INCOME, updated.syncUuid, newHash, forceEvenIfSameHash = true)
            }
            if (updated.originalRecurringIncomeId != null) {
                setOnlyThisRecurrenceOverrideInTx(
                    entityType = SyncEntityType.INCOME,
                    syncUuid = updated.syncUuid,
                    isOnlyThisOverride = (recurrenceScope == RecurrenceEditScope.ONLY_THIS)
                )
            }

            val oldDay = Calendar.getInstance().apply { timeInMillis = existing.date }.get(Calendar.DAY_OF_MONTH)
            val newDay = Calendar.getInstance().apply { timeInMillis = date }.get(Calendar.DAY_OF_MONTH)
            val isMonthlyOrYearly = frequency.lowercase() in setOf("monthly", "mensal", "yearly", "anual")
            val shouldAdjustSiblingDay = isMonthlyOrYearly && newDay != oldDay

            for (sib in siblingsToUpdate) {
                val sibDate = if (shouldAdjustSiblingDay && sib.month > newMonth) {
                    shiftDayIntoMonthIfValid(sib.month, newDay, sib.date)
                } else {
                    sib.date
                }
                val updatedSib = sib.copy(
                    description = description.trim(),
                    amount = MoneyFormatter.centsToDouble(amountCents),
                    amountCents = amountCents,
                    categoryId = categoryId,
                    category = category,
                    date = sibDate,
                    notes = notes?.trim()?.ifBlank { null },
                    isRecurring = isRecurring,
                    frequency = frequency
                )
                incomeDao.updateIncome(updatedSib)
                val sibRev = validatedSiblingRevs[sib.id]
                val sibHash = computeIncomeHashInTx(updatedSib)
                if (sibRev == null) {
                    syncTracker.recordCreationInTransaction(SyncEntityType.INCOME, updatedSib.syncUuid, sibHash)
                } else {
                    syncTracker.recordUpdateInTransaction(SyncEntityType.INCOME, updatedSib.syncUuid, sibHash, forceEvenIfSameHash = true)
                }
                setOnlyThisRecurrenceOverrideInTx(
                    entityType = SyncEntityType.INCOME,
                    syncUuid = updatedSib.syncUuid,
                    isOnlyThisOverride = false
                )
            }

            val updatedRev = syncDao.getRevision(SyncEntityType.INCOME.name, updated.syncUuid)
            UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
        }
        return result
    }

    @Deprecated("Utilizar updateExpenseMetadata, updateExpenseAmount ou updateExpenseUnified com ExpectedRevisionToken")
    suspend fun updateExpenseFull(
        updated: Expense,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE,
        splitParticipants: List<ExpenseSplitParticipant>? = null
    ) = db.withTransaction {
        val closingDay = resolveCardClosingDay(updated.creditCardId)
        val recalculatedMonth = getAllocatedMonth(updated.date, updated.paymentMethod, closingDay)
        val syncedCents = MoneyFormatter.doubleToCents(updated.amount)
        val resolvedPayer = if (splitParticipants != null) {
            if (splitParticipants.isEmpty()) null else splitParticipants.firstOrNull { it.isPayer }?.participantName
        } else {
            updated.paidByName
        }
        val finalUpdated = updated.copy(
            month = recalculatedMonth,
            amountCents = syncedCents,
            amount = MoneyFormatter.centsToDouble(syncedCents),
            paidByName = resolvedPayer
        )

        expenseDao.updateExpense(finalUpdated)
        syncTracker.recordUpdateInTransaction(
            entityType = SyncEntityType.EXPENSE,
            syncUuid = finalUpdated.syncUuid,
            newContentHash = computeExpenseHashInTx(finalUpdated)
        )
        if (splitParticipants != null) {
            persistSplitParticipantsForExpense(finalUpdated.id, syncedCents, splitParticipants)
        } else {
            val existingSplits = expenseSplitDao.getParticipantsForExpenseOnce(finalUpdated.id)
            if (existingSplits.isNotEmpty() && existingSplits.sumOf { it.amountCents } != syncedCents) {
                persistSplitParticipantsForExpense(finalUpdated.id, syncedCents, existingSplits)
            }
        }

        if (finalUpdated.isRecurring && recurrenceScope == RecurrenceEditScope.THIS_AND_FUTURE) {
            val masterId = finalUpdated.originalRecurringExpenseId ?: finalUpdated.id
            val masterExpense = expenseDao.getExpenseById(masterId)
            if (masterExpense != null && masterExpense.id != finalUpdated.id && masterExpense.month >= finalUpdated.month) {
                val updatedMaster = masterExpense.copy(
                    description = finalUpdated.description,
                    invoiceName = finalUpdated.invoiceName,
                    amount = finalUpdated.amount,
                    amountCents = finalUpdated.amountCents,
                    categoryId = finalUpdated.categoryId,
                    paymentMethod = finalUpdated.paymentMethod,
                    creditCardId = finalUpdated.creditCardId,
                    creditCardName = finalUpdated.creditCardName,
                    notes = finalUpdated.notes,
                    isFixed = finalUpdated.isFixed,
                    recurrenceFrequency = finalUpdated.recurrenceFrequency,
                    splitWithPerson = finalUpdated.splitWithPerson,
                    splitSharePercent = finalUpdated.splitSharePercent,
                    paidByName = finalUpdated.paidByName
                )
                expenseDao.updateExpense(updatedMaster)
                syncTracker.recordUpdateInTransaction(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = updatedMaster.syncUuid,
                    newContentHash = computeExpenseHashInTx(updatedMaster)
                )
            }
            val instances = expenseDao.getRecurringInstances(masterId)
            for (inst in instances) {
                if (inst.id != finalUpdated.id && inst.month >= finalUpdated.month) {
                    val updatedInst = inst.copy(
                        description = finalUpdated.description,
                        invoiceName = finalUpdated.invoiceName,
                        amount = finalUpdated.amount,
                        amountCents = finalUpdated.amountCents,
                        categoryId = finalUpdated.categoryId,
                        paymentMethod = finalUpdated.paymentMethod,
                        creditCardId = finalUpdated.creditCardId,
                        creditCardName = finalUpdated.creditCardName,
                        notes = finalUpdated.notes,
                        isFixed = finalUpdated.isFixed,
                        recurrenceFrequency = finalUpdated.recurrenceFrequency,
                        splitWithPerson = finalUpdated.splitWithPerson,
                        splitSharePercent = finalUpdated.splitSharePercent,
                        paidByName = finalUpdated.paidByName
                    )
                    expenseDao.updateExpense(updatedInst)
                    syncTracker.recordUpdateInTransaction(
                        entityType = SyncEntityType.EXPENSE,
                        syncUuid = updatedInst.syncUuid,
                        newContentHash = computeExpenseHashInTx(updatedInst)
                    )
                }
            }
        }

        if (finalUpdated.isInstallment && finalUpdated.masterExpenseId != null && finalUpdated.currentInstallment != null) {
            val futureInstallments = expenseDao.getInstallmentsByMasterId(finalUpdated.masterExpenseId)
                .filter {
                    it.currentInstallment != null &&
                        it.currentInstallment > finalUpdated.currentInstallment &&
                        it.id != finalUpdated.id
                }

            for (future in futureInstallments) {
                val diffMonths = future.currentInstallment!! - finalUpdated.currentInstallment
                val cal = Calendar.getInstance()
                cal.timeInMillis = finalUpdated.date
                cal.add(Calendar.MONTH, diffMonths)
                val stageDate = cal.timeInMillis
                val stageAllocatedMonth = PtBrDateUtils.shiftYearMonth(finalUpdated.month, diffMonths)

                val updatedFuture = future.copy(
                    description = finalUpdated.description,
                    invoiceName = finalUpdated.invoiceName,
                    amount = finalUpdated.amount,
                    amountCents = finalUpdated.amountCents,
                    categoryId = finalUpdated.categoryId,
                    paymentMethod = finalUpdated.paymentMethod,
                    date = stageDate,
                    month = stageAllocatedMonth,
                    creditCardId = finalUpdated.creditCardId,
                    creditCardName = finalUpdated.creditCardName,
                    notes = finalUpdated.notes,
                    splitWithPerson = finalUpdated.splitWithPerson,
                    splitSharePercent = finalUpdated.splitSharePercent,
                    paidByName = finalUpdated.paidByName
                )
                expenseDao.updateExpense(updatedFuture)
                syncTracker.recordUpdateInTransaction(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = updatedFuture.syncUuid,
                    newContentHash = computeExpenseHashInTx(updatedFuture)
                )
                if (splitParticipants != null) {
                    persistSplitParticipantsForExpense(future.id, finalUpdated.amountCents, splitParticipants)
                }
            }
        }
    }

    suspend fun setSplitParticipantSettled(
        participantId: Long,
        settled: Boolean,
        settledAtMillis: Long? = if (settled) System.currentTimeMillis() else null
    ) = db.withTransaction {
        val current = expenseSplitDao.getParticipantById(participantId) ?: return@withTransaction
        val parentExp = expenseDao.getExpenseById(current.expenseId)
        val effectiveSettled = if (current.isPayer) true else settled
        val effectiveTime = if (current.isPayer || !effectiveSettled) null else (settledAtMillis ?: System.currentTimeMillis())
        val updated = current.copy(
            isSettled = effectiveSettled,
            settledAtMillis = effectiveTime
        )
        expenseSplitDao.updateParticipant(updated)
        if (parentExp != null) {
            syncTracker.recordUpdateInTransaction(
                entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                syncUuid = updated.syncUuid,
                newContentHash = CanonicalEntityHasher.hashSplitParticipant(updated, parentExp.syncUuid)
            )
        }
    }

    suspend fun getSplitParticipantsForExpenseOnce(expenseId: Long): List<ExpenseSplitParticipant> {
        return expenseSplitDao.getParticipantsForExpenseOnce(expenseId)
    }

    // Credit Card operations (NO silent historical reassignment!)
    suspend fun prepopulateCreditCards() {
        try {
            val existing = creditCardDao.getAllCreditCards().first()
            if (existing.isEmpty()) {
                db.withTransaction {
                    if (creditCardDao.getAllCreditCards().first().isEmpty()) {
                        val seeds = listOf(
                            CreditCard(name = "Nubank", color = "#8A05BE", syncUuid = CanonicalEntityHasher.seedSyncUuid("card:Nubank")),
                            CreditCard(name = "Inter", color = "#FF7A00", syncUuid = CanonicalEntityHasher.seedSyncUuid("card:Inter")),
                            CreditCard(name = "Santander", color = "#EC0000", syncUuid = CanonicalEntityHasher.seedSyncUuid("card:Santander"))
                        )
                        for (card in seeds) {
                            creditCardDao.insertCreditCard(card)
                            syncTracker.recordCreationInTransaction(
                                entityType = SyncEntityType.CREDIT_CARD,
                                syncUuid = card.syncUuid,
                                contentHash = CanonicalEntityHasher.hashCreditCard(card),
                                fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("FinanceRepository", "Error prepopulating credit cards", e)
        }
    }

    suspend fun insertCreditCard(
        name: String,
        color: String = "#7654D6",
        closingDay: Int? = null,
        dueDay: Int? = null,
        creditLimitCents: Long? = null
    ): Long = db.withTransaction {
        val card = CreditCard(
            name = name.trim(),
            color = color,
            closingDay = closingDay?.takeIf { it in 1..31 },
            dueDay = dueDay?.takeIf { it in 1..31 },
            creditLimitCents = creditLimitCents?.takeIf { it > 0L }
        )
        val id = creditCardDao.insertCreditCard(card)
        syncTracker.recordCreationInTransaction(
            entityType = SyncEntityType.CREDIT_CARD,
            syncUuid = card.syncUuid,
            contentHash = CanonicalEntityHasher.hashCreditCard(card.copy(id = id))
        )
        id
    }

    suspend fun updateCreditCard(card: CreditCard) = db.withTransaction {
        creditCardDao.updateCreditCard(card)
        syncTracker.recordUpdateInTransaction(
            entityType = SyncEntityType.CREDIT_CARD,
            syncUuid = card.syncUuid,
            newContentHash = CanonicalEntityHasher.hashCreditCard(card)
        )
    }

    suspend fun deleteCreditCard(id: Long) = db.withTransaction {
        val existing = creditCardDao.getCreditCardById(id)
        if (existing != null) {
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.CREDIT_CARD,
                syncUuid = existing.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureCreditCard(existing)
            )
        }
        creditCardDao.deleteCreditCardById(id)
    }

    suspend fun getCreditCardByName(name: String): CreditCard? {
        return creditCardDao.getCreditCardByName(name)
    }

    /**
     * Safe, user-reviewed single-expense card assignment with strict CAS validation.
     */
    suspend fun assignCreditCardToSingleExpense(
        expenseId: Long,
        expectedToken: ExpectedRevisionToken,
        card: CreditCard?
    ): UpdateResult<Expense> = db.withTransaction {
        val existing = expenseDao.getExpenseById(expenseId)
            ?: return@withTransaction UpdateResult.EntityNotFound(expenseId)
        if (existing.paymentMethod != "credit_card") {
            return@withTransaction UpdateResult.ValidationError("paymentMethod", "A despesa não possui forma de pagamento cartão de crédito.")
        }
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, existing.syncUuid)
        when (expectedToken) {
            is ExpectedRevisionToken.LegacyUnrevised -> {
                if (rev != null) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = expenseId,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                }
            }
            is ExpectedRevisionToken.Exact -> {
                if (rev == null) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = expenseId,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = null
                    )
                }
                if (rev.currentToken != expectedToken.token) {
                    return@withTransaction UpdateResult.ConcurrencyConflict(
                        entityId = expenseId,
                        syncUuid = existing.syncUuid,
                        expectedToken = expectedToken,
                        actualToken = rev.currentToken
                    )
                }
            }
        }
        val updated = existing.copy(
            creditCardId = card?.id,
            creditCardName = card?.name
        )
        expenseDao.updateExpense(updated)
        val newHash = computeExpenseHashInTx(updated)
        if (rev == null) {
            syncTracker.recordCreationInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash)
        } else {
            syncTracker.recordUpdateInTransaction(SyncEntityType.EXPENSE, updated.syncUuid, newHash, forceEvenIfSameHash = true)
        }
        val updatedRev = syncDao.getRevision(SyncEntityType.EXPENSE.name, updated.syncUuid)
        UpdateResult.Success(updated, updatedRev?.currentToken ?: "")
    }

    @Deprecated("Utilizar assignCreditCardToSingleExpense com ExpectedRevisionToken")
    suspend fun assignCreditCardToSingleExpense(expenseId: Long, card: CreditCard?) = db.withTransaction {
        val existing = expenseDao.getExpenseById(expenseId) ?: return@withTransaction
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, existing.syncUuid)
        val token = if (rev != null && rev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(rev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }
        assignCreditCardToSingleExpense(expenseId, token, card)
        Unit
    }

    // Budgets & Financial Goals operations (with atomic GoalContribution ledger)
    suspend fun saveBudget(
        yearMonth: String,
        categoryId: Long?,
        limitCents: Long,
        alertThresholdPercent: Int = 80
    ): Long = db.withTransaction {
        val existing = budgetDao.getAllBudgets().first().find {
            it.yearMonth == yearMonth && it.categoryId == categoryId
        }
        if (existing != null) {
            val updated = existing.copy(
                limitCents = limitCents,
                alertThresholdPercent = alertThresholdPercent.coerceIn(50, 100)
            )
            budgetDao.updateBudget(updated)
            syncTracker.recordUpdateInTransaction(
                entityType = SyncEntityType.BUDGET,
                syncUuid = updated.syncUuid,
                newContentHash = computeBudgetHashInTx(updated)
            )
            existing.id
        } else {
            val created = Budget(
                yearMonth = yearMonth,
                categoryId = categoryId,
                limitCents = limitCents,
                alertThresholdPercent = alertThresholdPercent.coerceIn(50, 100)
            )
            val id = budgetDao.insertBudget(created)
            val saved = created.copy(id = id)
            syncTracker.recordCreationInTransaction(
                entityType = SyncEntityType.BUDGET,
                syncUuid = saved.syncUuid,
                contentHash = computeBudgetHashInTx(saved)
            )
            id
        }
    }

    suspend fun deleteBudget(id: Long) = db.withTransaction {
        val existing = budgetDao.getAllBudgets().first().find { it.id == id }
        if (existing != null) {
            val catRef = existing.categoryId?.let { categoryDao.getCategoryById(it)?.syncUuid }
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.BUDGET,
                syncUuid = existing.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureBudget(existing, catRef)
            )
        }
        budgetDao.deleteBudgetById(id)
    }

    suspend fun saveFinancialGoal(goal: FinancialGoal): Long = db.withTransaction {
        if (goal.id == 0L) {
            val initialBase = if (goal.initialSavedCents > 0L) goal.initialSavedCents else goal.savedCents.coerceAtLeast(0L)
            val totalSaved = initialBase.coerceAtLeast(0L)
            val completed = totalSaved >= goal.targetCents && goal.targetCents > 0L
            val toSave = goal.copy(
                savedCents = totalSaved,
                initialSavedCents = initialBase,
                isCompleted = completed
            )
            val id = financialGoalDao.insertGoal(toSave)
            syncTracker.recordCreationInTransaction(
                entityType = SyncEntityType.FINANCIAL_GOAL,
                syncUuid = toSave.syncUuid,
                contentHash = CanonicalEntityHasher.hashFinancialGoal(toSave.copy(id = id))
            )
            id
        } else {
            val existing = financialGoalDao.getGoalById(goal.id)
            val preservedInitial = existing?.initialSavedCents ?: goal.initialSavedCents
            val preservedUuid = existing?.syncUuid ?: goal.syncUuid
            val sumContribs = goalContributionDao.sumContributionsForGoal(goal.id)
            val recalculatedSaved = (preservedInitial + sumContribs).coerceAtLeast(0L)
            val completed = recalculatedSaved >= goal.targetCents && goal.targetCents > 0L
            val toSave = goal.copy(
                syncUuid = preservedUuid,
                initialSavedCents = preservedInitial,
                savedCents = recalculatedSaved,
                isCompleted = completed
            )
            financialGoalDao.updateGoal(toSave)
            syncTracker.recordUpdateInTransaction(
                entityType = SyncEntityType.FINANCIAL_GOAL,
                syncUuid = toSave.syncUuid,
                newContentHash = CanonicalEntityHasher.hashFinancialGoal(toSave)
            )
            goal.id
        }
    }

    suspend fun addGoalContribution(
        goalId: Long,
        amountCents: Long,
        timestampMillis: Long = System.currentTimeMillis(),
        notes: String? = null
    ): Long = db.withTransaction {
        if (amountCents <= 0L) return@withTransaction 0L
        val goal = financialGoalDao.getGoalById(goalId) ?: return@withTransaction 0L
        val now = System.currentTimeMillis()
        val created = GoalContribution(
            goalId = goal.id,
            amountCents = amountCents,
            timestampMillis = timestampMillis,
            notes = notes?.trim()?.ifBlank { null },
            createdAtMillis = now
        )
        val newId = goalContributionDao.insertContribution(created)
        syncTracker.recordCreationInTransaction(
            entityType = SyncEntityType.GOAL_CONTRIBUTION,
            syncUuid = created.syncUuid,
            contentHash = CanonicalEntityHasher.hashGoalContribution(created.copy(id = newId), goal.syncUuid)
        )
        recalculateGoalBalanceInTransaction(goal.id)
        newId
    }

    suspend fun updateGoalContribution(updated: GoalContribution) = db.withTransaction {
        if (updated.amountCents <= 0L) return@withTransaction
        val existing = goalContributionDao.getContributionById(updated.id) ?: return@withTransaction
        val goal = financialGoalDao.getGoalById(existing.goalId) ?: return@withTransaction
        val normalized = updated.copy(
            goalId = existing.goalId,
            notes = updated.notes?.trim()?.ifBlank { null },
            createdAtMillis = existing.createdAtMillis,
            syncUuid = existing.syncUuid
        )
        goalContributionDao.updateContribution(normalized)
        syncTracker.recordUpdateInTransaction(
            entityType = SyncEntityType.GOAL_CONTRIBUTION,
            syncUuid = normalized.syncUuid,
            newContentHash = CanonicalEntityHasher.hashGoalContribution(normalized, goal.syncUuid)
        )
        recalculateGoalBalanceInTransaction(existing.goalId)
    }

    suspend fun deleteGoalContribution(contributionId: Long) = db.withTransaction {
        val existing = goalContributionDao.getContributionById(contributionId) ?: return@withTransaction
        val goal = financialGoalDao.getGoalById(existing.goalId)
        syncTracker.recordDeletionInTransaction(
            entityType = SyncEntityType.GOAL_CONTRIBUTION,
            syncUuid = existing.syncUuid,
            naturalSignatureHash = goal?.let {
                CanonicalEntityHasher.naturalSignatureGoalContribution(existing, it.syncUuid)
            }
        )
        goalContributionDao.deleteContributionById(contributionId)
        recalculateGoalBalanceInTransaction(existing.goalId)
    }

    private suspend fun recalculateGoalBalanceInTransaction(goalId: Long) {
        val goal = financialGoalDao.getGoalById(goalId) ?: return
        val sumContribs = goalContributionDao.sumContributionsForGoal(goalId)
        val totalSaved = (goal.initialSavedCents + sumContribs).coerceAtLeast(0L)
        financialGoalDao.updateGoal(
            goal.copy(
                savedCents = totalSaved,
                isCompleted = totalSaved >= goal.targetCents && goal.targetCents > 0L
            )
        )
    }

    suspend fun addContributionToGoal(goalId: Long, deltaCents: Long) {
        if (deltaCents > 0L) {
            addGoalContribution(goalId = goalId, amountCents = deltaCents)
        }
    }

    suspend fun deleteFinancialGoal(goalId: Long) = db.withTransaction {
        val goal = financialGoalDao.getGoalById(goalId)
        if (goal != null) {
            val childContribs = goalContributionDao.getContributionsForGoalOnce(goalId)
            for (child in childContribs) {
                syncTracker.recordDeletionInTransaction(
                    entityType = SyncEntityType.GOAL_CONTRIBUTION,
                    syncUuid = child.syncUuid,
                    naturalSignatureHash = CanonicalEntityHasher.naturalSignatureGoalContribution(child, goal.syncUuid)
                )
            }
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.FINANCIAL_GOAL,
                syncUuid = goal.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureFinancialGoal(goal)
            )
        }
        financialGoalDao.deleteGoalById(goalId)
    }

    suspend fun savePaymentMethodConfig(config: PaymentMethodConfig): Long = db.withTransaction {
        if (config.id == 0L) {
            val id = paymentMethodDao.insertPaymentMethod(config)
            syncTracker.recordCreationInTransaction(
                entityType = SyncEntityType.PAYMENT_METHOD,
                syncUuid = config.syncUuid,
                contentHash = CanonicalEntityHasher.hashPaymentMethod(config.copy(id = id))
            )
            id
        } else {
            val existing = paymentMethodDao.getAllPaymentMethods().first().find { it.id == config.id }
            val toSave = if (existing != null) config.copy(syncUuid = existing.syncUuid) else config
            paymentMethodDao.updatePaymentMethod(toSave)
            syncTracker.recordUpdateInTransaction(
                entityType = SyncEntityType.PAYMENT_METHOD,
                syncUuid = toSave.syncUuid,
                newContentHash = CanonicalEntityHasher.hashPaymentMethod(toSave)
            )
            toSave.id
        }
    }

    suspend fun deletePaymentMethodConfig(id: Long) = db.withTransaction {
        val existing = paymentMethodDao.getAllPaymentMethods().first().find { it.id == id }
        if (existing != null) {
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.PAYMENT_METHOD,
                syncUuid = existing.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignaturePaymentMethod(existing)
            )
        }
        paymentMethodDao.deletePaymentMethodById(id)
    }

    private suspend fun recordExpenseCascadeDeletionsInTx(
        expensesToDelete: List<Expense>,
        explicitReminderExpenseIds: Set<Long> = emptySet()
    ) {
        for (exp in expensesToDelete) {
            val childSplits = expenseSplitDao.getParticipantsForExpenseOnce(exp.id)
            for (sp in childSplits) {
                syncTracker.recordDeletionInTransaction(
                    entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                    syncUuid = sp.syncUuid,
                    naturalSignatureHash = CanonicalEntityHasher.naturalSignatureSplitParticipant(sp, exp.syncUuid)
                )
            }
            if (explicitReminderExpenseIds.contains(exp.id) || reminderDao.getReminderForExpense(exp.id) != null) {
                syncTracker.recordDeletionInTransaction(
                    entityType = SyncEntityType.EXPENSE_REMINDER,
                    syncUuid = exp.syncUuid,
                    naturalSignatureHash = CanonicalEntityHasher.naturalSignatureReminder(exp.syncUuid)
                )
            }
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.EXPENSE,
                syncUuid = exp.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureExpense(exp)
            )
        }
    }

    suspend fun deleteExpenseWithReminderCleanup(id: Long): DeleteExpenseOutcome = db.withTransaction {
        val expense = expenseDao.getExpenseById(id)
            ?: return@withTransaction DeleteExpenseOutcome(emptyList(), emptyList(), null)

        val deletedIds = mutableListOf<Long>()
        val cancelledKeys = mutableSetOf<Long>()
        var rescheduledKey: Long? = null

        if (expense.isRecurring) {
            val parentId = expense.originalRecurringExpenseId ?: expense.id
            val parentExp = expenseDao.getExpenseById(parentId)
            val instances = expenseDao.getRecurringInstances(parentId)
            val allTargetExpenses = buildList {
                if (parentExp != null) add(parentExp)
                addAll(instances)
            }.distinctBy { it.id }

            deletedIds.add(parentId)
            deletedIds.addAll(instances.map { it.id })
            cancelledKeys.add(parentId)
            instances.forEach { cancelledKeys.add(it.id) }

            recordExpenseCascadeDeletionsInTx(allTargetExpenses, cancelledKeys)

            expenseDao.deleteExpenseById(parentId)
            expenseDao.deleteRecurringInstances(parentId)

            reminderDao.deleteReminderForExpense(parentId)
            for (inst in instances) {
                reminderDao.deleteReminderForExpense(inst.id)
            }
        } else if (expense.isInstallment) {
            val groupKey = expense.masterExpenseId ?: expense.id
            deletedIds.add(expense.id)

            val remainingBefore = resolveInstallmentGroupList(groupKey).filter { it.id != expense.id }
            if (expense.id != groupKey) {
                cancelledKeys.add(expense.id)
            }
            if (remainingBefore.isEmpty()) {
                cancelledKeys.add(groupKey)
                if (groupKey != expense.id) {
                    expenseDao.getExpenseById(groupKey)?.let { grpExp ->
                        if (reminderDao.getReminderForExpense(groupKey) != null) {
                            syncTracker.recordDeletionInTransaction(
                                entityType = SyncEntityType.EXPENSE_REMINDER,
                                syncUuid = grpExp.syncUuid,
                                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureReminder(grpExp.syncUuid)
                            )
                        }
                    }
                }
            } else {
                rescheduledKey = groupKey
            }

            recordExpenseCascadeDeletionsInTx(listOf(expense), cancelledKeys)
            expenseDao.deleteExpense(expense)
            for (remKey in cancelledKeys) {
                reminderDao.deleteReminderForExpense(remKey)
            }
        } else {
            deletedIds.add(expense.id)
            cancelledKeys.add(expense.id)
            recordExpenseCascadeDeletionsInTx(listOf(expense), cancelledKeys)
            expenseDao.deleteExpense(expense)
            reminderDao.deleteReminderForExpense(expense.id)
        }

        DeleteExpenseOutcome(
            deletedExpenseIds = deletedIds.distinct(),
            cancelledReminderKeys = cancelledKeys.toList(),
            rescheduledReminderKey = rescheduledKey
        )
    }

    suspend fun deleteExpenseFull(id: Long): List<Long> {
        return deleteExpenseWithReminderCleanup(id).deletedExpenseIds
    }

    suspend fun deleteFullInstallments(masterId: Long): List<Long> = db.withTransaction {
        val installments = resolveInstallmentGroupList(masterId)
        val masterExp = expenseDao.getExpenseById(masterId)
        val allTargets = buildList {
            if (masterExp != null) add(masterExp)
            addAll(installments)
        }.distinctBy { it.id }
        val deletedIds = (listOf(masterId) + installments.map { it.id }).distinct()

        recordExpenseCascadeDeletionsInTx(allTargets, deletedIds.toSet())

        for (expId in deletedIds) {
            reminderDao.deleteReminderForExpense(expId)
        }
        expenseDao.deleteExpenseById(masterId)
        expenseDao.deleteInstallmentsByMasterId(masterId)
        deletedIds
    }

    private suspend fun resolveInstallmentGroupList(groupKey: Long): List<Expense> {
        val byMaster = expenseDao.getInstallmentsByMasterId(groupKey)
        val direct = expenseDao.getExpenseById(groupKey)
        return buildList {
            addAll(byMaster)
            if (direct != null && direct.isInstallment && (direct.masterExpenseId == groupKey || direct.masterExpenseId == null)) {
                add(direct)
            }
        }
            .distinctBy { it.id }
            .sortedWith(compareBy<Expense> { it.month }.thenBy { it.currentInstallment ?: Int.MAX_VALUE })
    }

    suspend fun resolveReminderTarget(reminderKey: Long): ReminderTarget? {
        val installments = resolveInstallmentGroupList(reminderKey)
        if (installments.isNotEmpty()) {
            return ReminderTarget.InstallmentGroup(
                reminderKey = reminderKey,
                installments = installments
            )
        }

        val direct = expenseDao.getExpenseById(reminderKey)
        if (direct != null && direct.isRecurring) {
            val masterId = direct.originalRecurringExpenseId ?: direct.id
            val master = if (masterId == direct.id) direct else (expenseDao.getExpenseById(masterId) ?: direct)
            val instances = expenseDao.getRecurringInstances(masterId)
            val byMonth = (listOf(master) + instances).associateBy { it.month }
            return ReminderTarget.Recurring(
                reminderKey = reminderKey,
                masterExpense = master,
                instancesByMonth = byMonth
            )
        }

        if (direct == null) {
            val orphanRecurring = expenseDao.getRecurringInstances(reminderKey)
            if (orphanRecurring.isNotEmpty()) {
                val earliest = orphanRecurring.minBy { it.month }
                return ReminderTarget.Recurring(
                    reminderKey = reminderKey,
                    masterExpense = earliest,
                    instancesByMonth = orphanRecurring.associateBy { it.month }
                )
            }
            return null
        }

        return ReminderTarget.OneOff(
            reminderKey = reminderKey,
            expense = direct
        )
    }

    suspend fun getReminderForExpense(expenseId: Long): ExpenseReminder? {
        return reminderDao.getReminderForExpense(expenseId)
    }

    suspend fun getReminderForExpenseGroup(expense: Expense): ExpenseReminder? {
        val key = expense.canonicalReminderKey
        return reminderDao.getReminderForExpense(key)
            ?: if (key != expense.id) reminderDao.getReminderForExpense(expense.id) else null
    }

    suspend fun saveReminder(expenseId: Long, reminderDay: Int, reminderHour: Int, reminderMinute: Int) = db.withTransaction {
        val existingRem = reminderDao.getReminderForExpense(expenseId)
        val rem = ExpenseReminder(
            expenseId = expenseId,
            reminderDay = reminderDay,
            reminderHour = reminderHour,
            reminderMinute = reminderMinute,
            isEnabled = true
        )
        reminderDao.insertReminder(rem)
        val exp = expenseDao.getExpenseById(expenseId)
        if (exp != null) {
            val hash = CanonicalEntityHasher.hashReminder(rem, exp.syncUuid)
            if (existingRem == null && db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE_REMINDER.name, exp.syncUuid) == null) {
                syncTracker.recordCreationInTransaction(
                    entityType = SyncEntityType.EXPENSE_REMINDER,
                    syncUuid = exp.syncUuid,
                    contentHash = hash
                )
            } else {
                syncTracker.recordUpdateInTransaction(
                    entityType = SyncEntityType.EXPENSE_REMINDER,
                    syncUuid = exp.syncUuid,
                    newContentHash = hash
                )
            }
        }
    }

    suspend fun deleteReminderForExpense(expenseId: Long) = db.withTransaction {
        val existingRem = reminderDao.getReminderForExpense(expenseId)
        if (existingRem != null) {
            val exp = expenseDao.getExpenseById(expenseId)
            if (exp != null) {
                syncTracker.recordDeletionInTransaction(
                    entityType = SyncEntityType.EXPENSE_REMINDER,
                    syncUuid = exp.syncUuid,
                    naturalSignatureHash = CanonicalEntityHasher.naturalSignatureReminder(exp.syncUuid)
                )
            }
        }
        reminderDao.deleteReminderForExpense(expenseId)
    }

    suspend fun clearExpensesInMonth(month: String) = db.withTransaction {
        val targets = expenseDao.getExpensesByMonth(month).first()
        recordExpenseCascadeDeletionsInTx(targets)
        for (exp in targets) {
            reminderDao.deleteReminderForExpense(exp.id)
        }
        expenseDao.deleteExpensesInMonth(month)
    }

    suspend fun deleteAllExpenses() = db.withTransaction {
        val targets = expenseDao.getAllExpenses().first()
        recordExpenseCascadeDeletionsInTx(targets)
        reminderDao.deleteAllReminders()
        expenseDao.deleteAllExpenses()
    }

    // --- INCOMES HANDLERS ---

    suspend fun insertIncomeDirectCents(
        description: String,
        amountCents: Long,
        date: Long,
        category: String,
        frequency: String,
        isRecurring: Boolean,
        notes: String?,
        categoryId: Long? = null,
        originId: String? = null
    ): Long = db.withTransaction {
        if (originId != null) {
            val existing = incomeDao.getIncomeByOriginId(originId)
            if (existing != null) {
                return@withTransaction existing.id
            }
        }
        require(amountCents >= 0L) { "O valor da receita não pode ser negativo ($amountCents centavos)." }
        require(description.isNotBlank()) { "A descrição da receita não pode ser vazia." }

        val cal = Calendar.getInstance()
        cal.timeInMillis = date
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val allocatedMonth = String.format(Locale.US, "%04d-%02d", year, month)

        val income = Income(
            description = description,
            amount = MoneyFormatter.centsToDouble(amountCents),
            amountCents = amountCents,
            date = date,
            month = allocatedMonth,
            category = category,
            categoryId = categoryId,
            frequency = frequency,
            isRecurring = isRecurring,
            notes = notes,
            originId = originId
        )
        val id = incomeDao.insertIncome(income)
        val saved = income.copy(id = id)
        syncTracker.recordCreationInTransaction(
            entityType = SyncEntityType.INCOME,
            syncUuid = saved.syncUuid,
            contentHash = computeIncomeHashInTx(saved)
        )
        id
    }

    suspend fun insertIncome(
        description: String,
        amount: Double,
        date: Long,
        category: String,
        frequency: String,
        isRecurring: Boolean,
        notes: String?,
        categoryId: Long? = null
    ): Long {
        val exactCents = MoneyFormatter.doubleToCents(amount)
        return insertIncomeDirectCents(
            description = description,
            amountCents = exactCents,
            date = date,
            category = category,
            frequency = frequency,
            isRecurring = isRecurring,
            notes = notes,
            categoryId = categoryId
        )
    }

    @Deprecated("Utilizar updateIncomeMetadata, updateIncomeAmount ou updateIncomeUnified com ExpectedRevisionToken")
    suspend fun updateIncomeFull(
        updated: Income,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE
    ) = db.withTransaction {
        val cal = Calendar.getInstance().apply { timeInMillis = updated.date }
        val allocatedMonth = String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
        val exactCents = MoneyFormatter.doubleToCents(updated.amount)
        val normalized = updated.copy(
            month = allocatedMonth,
            amountCents = exactCents,
            amount = MoneyFormatter.centsToDouble(exactCents)
        )
        incomeDao.updateIncome(normalized)
        syncTracker.recordUpdateInTransaction(
            entityType = SyncEntityType.INCOME,
            syncUuid = normalized.syncUuid,
            newContentHash = computeIncomeHashInTx(normalized)
        )

        if (normalized.isRecurring && recurrenceScope == RecurrenceEditScope.THIS_AND_FUTURE) {
            val masterId = normalized.originalRecurringIncomeId ?: normalized.id
            val masterIncome = incomeDao.getIncomeById(masterId)
            if (masterIncome != null && masterIncome.id != normalized.id && masterIncome.month >= normalized.month) {
                val updatedMaster = masterIncome.copy(
                    description = normalized.description,
                    amount = normalized.amount,
                    amountCents = normalized.amountCents,
                    category = normalized.category,
                    categoryId = normalized.categoryId,
                    frequency = normalized.frequency,
                    notes = normalized.notes
                )
                incomeDao.updateIncome(updatedMaster)
                syncTracker.recordUpdateInTransaction(
                    entityType = SyncEntityType.INCOME,
                    syncUuid = updatedMaster.syncUuid,
                    newContentHash = computeIncomeHashInTx(updatedMaster)
                )
            }
            val instances = incomeDao.getRecurringInstances(masterId)
            for (inst in instances) {
                if (inst.id != normalized.id && inst.month >= normalized.month) {
                    val updatedInst = inst.copy(
                        description = normalized.description,
                        amount = normalized.amount,
                        amountCents = normalized.amountCents,
                        category = normalized.category,
                        categoryId = normalized.categoryId,
                        frequency = normalized.frequency,
                        notes = normalized.notes
                    )
                    incomeDao.updateIncome(updatedInst)
                    syncTracker.recordUpdateInTransaction(
                        entityType = SyncEntityType.INCOME,
                        syncUuid = updatedInst.syncUuid,
                        newContentHash = computeIncomeHashInTx(updatedInst)
                    )
                }
            }
        }
    }

    suspend fun deleteIncomeFull(id: Long): List<Long> = db.withTransaction {
        val income = incomeDao.getIncomeById(id) ?: return@withTransaction emptyList()
        val deletedIds = mutableListOf<Long>()
        if (income.isRecurring) {
            val parentId = income.originalRecurringIncomeId ?: income.id
            val parentIncome = incomeDao.getIncomeById(parentId)
            val instances = incomeDao.getRecurringInstances(parentId)
            val allTargets = buildList {
                if (parentIncome != null) add(parentIncome)
                addAll(instances)
            }.distinctBy { it.id }
            deletedIds.add(parentId)
            deletedIds.addAll(instances.map { it.id })

            for (target in allTargets) {
                syncTracker.recordDeletionInTransaction(
                    entityType = SyncEntityType.INCOME,
                    syncUuid = target.syncUuid,
                    naturalSignatureHash = CanonicalEntityHasher.naturalSignatureIncome(target)
                )
            }
            incomeDao.deleteIncomeById(parentId)
            incomeDao.deleteRecurringInstances(parentId)
        } else {
            deletedIds.add(income.id)
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.INCOME,
                syncUuid = income.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureIncome(income)
            )
            incomeDao.deleteIncome(income)
        }
        deletedIds.distinct()
    }

    suspend fun clearIncomesInMonth(month: String) = db.withTransaction {
        val targets = incomeDao.getIncomesByMonth(month).first()
        for (inc in targets) {
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.INCOME,
                syncUuid = inc.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureIncome(inc)
            )
        }
        incomeDao.deleteIncomesInMonth(month)
    }

    suspend fun deleteAllIncomes() = db.withTransaction {
        val targets = incomeDao.getAllIncomes().first()
        for (inc in targets) {
            syncTracker.recordDeletionInTransaction(
                entityType = SyncEntityType.INCOME,
                syncUuid = inc.syncUuid,
                naturalSignatureHash = CanonicalEntityHasher.naturalSignatureIncome(inc)
            )
        }
        incomeDao.deleteAllIncomes()
    }

    suspend fun getAllMasterRecurringExpenses(): List<Expense> = db.withTransaction {
        val masters = expenseDao.getAllRecurringMasterExpenses()
        if (masters.isEmpty()) return@withTransaction emptyList()
        val revs = syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name)
            .associateBy { it.syncUuid }
        masters.filter { master ->
            val state = revs[master.syncUuid]?.let {
                LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson).effectiveRecurrenceRuleState
            } ?: RecurrenceRuleStatus.ACTIVE
            state != RecurrenceRuleStatus.DELETED
        }
    }

    suspend fun getAllMasterRecurringIncomes(): List<Income> = db.withTransaction {
        val masters = incomeDao.getAllRecurringMasterIncomes()
        if (masters.isEmpty()) return@withTransaction emptyList()
        val revs = syncDao.getRevisionsByType(SyncEntityType.INCOME.name)
            .associateBy { it.syncUuid }
        masters.filter { master ->
            val state = revs[master.syncUuid]?.let {
                LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson).effectiveRecurrenceRuleState
            } ?: RecurrenceRuleStatus.ACTIVE
            state != RecurrenceRuleStatus.DELETED
        }
    }

    suspend fun getInactiveRecurringMasterUuids(): Pair<Set<String>, Set<String>> = db.withTransaction {
        val expInactive = syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name)
            .asSequence()
            .filter {
                val st = LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson).effectiveRecurrenceRuleState
                st == RecurrenceRuleStatus.PAUSED || st == RecurrenceRuleStatus.DELETED
            }
            .map { it.syncUuid }
            .toSet()
        val incInactive = syncDao.getRevisionsByType(SyncEntityType.INCOME.name)
            .asSequence()
            .filter {
                val st = LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson).effectiveRecurrenceRuleState
                st == RecurrenceRuleStatus.PAUSED || st == RecurrenceRuleStatus.DELETED
            }
            .map { it.syncUuid }
            .toSet()
        expInactive to incInactive
    }

    suspend fun getAllRecurringExpenseRules(
        referenceNowMillis: Long = System.currentTimeMillis()
    ): List<RecurringRuleOverview> = db.withTransaction {
        val masters = expenseDao.getAllRecurringMasterExpenses()
        if (masters.isEmpty()) return@withTransaction emptyList()
        val revByUuid = syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name)
            .associateBy { it.syncUuid }
        masters.mapNotNull { master ->
            buildExpenseRuleOverviewInTx(master, revByUuid, referenceNowMillis)
                ?.takeIf { it.status != RecurrenceRuleStatus.DELETED }
        }.sortedWith(compareBy<RecurringRuleOverview> { it.status != RecurrenceRuleStatus.ACTIVE }.thenBy { it.description.lowercase(Locale.ROOT) })
    }

    suspend fun getAllRecurringIncomeRules(
        referenceNowMillis: Long = System.currentTimeMillis()
    ): List<RecurringRuleOverview> = db.withTransaction {
        val masters = incomeDao.getAllRecurringMasterIncomes()
        if (masters.isEmpty()) return@withTransaction emptyList()
        val revByUuid = syncDao.getRevisionsByType(SyncEntityType.INCOME.name)
            .associateBy { it.syncUuid }
        masters.mapNotNull { master ->
            buildIncomeRuleOverviewInTx(master, revByUuid, referenceNowMillis)
                ?.takeIf { it.status != RecurrenceRuleStatus.DELETED }
        }.sortedWith(compareBy<RecurringRuleOverview> { it.status != RecurrenceRuleStatus.ACTIVE }.thenBy { it.description.lowercase(Locale.ROOT) })
    }

    private suspend fun buildExpenseRuleOverviewInTx(
        master: Expense,
        revByUuid: Map<String, EntityRevisionEntity>,
        referenceNowMillis: Long
    ): RecurringRuleOverview? {
        if (!master.isRecurring || master.originalRecurringExpenseId != null) return null
        val masterRev = revByUuid[master.syncUuid]
        val masterPayload = masterRev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
        val status = masterPayload?.effectiveRecurrenceRuleState ?: RecurrenceRuleStatus.ACTIVE
        val resumeMinDate = masterPayload?.recurrenceResumeMinDateMillis
        val expectedToken = if (masterRev != null && masterRev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(masterRev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }

        val instances = expenseDao.getRecurringInstances(master.id)
        val allSeries = (listOf(master) + instances).distinctBy { it.id }
        val nonOverrideSeries = allSeries.filter { item ->
            if (item.id == master.id) true
            else {
                val itemRev = revByUuid[item.syncUuid]
                val itemPayload = itemRev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
                !(itemPayload?.onlyThisRecurrenceOverride ?: false) && item.isRecurring
            }
        }
        val template = nonOverrideSeries
            .sortedWith(compareBy<Expense> { it.month }.thenBy { it.date }.thenBy { it.id })
            .lastOrNull() ?: master

        val materializedMonths = allSeries.map { it.month }.toSet()
        val nextPair = if (status == RecurrenceRuleStatus.ACTIVE) {
            RecurrenceScheduleCalculator.computeNextRecurringOccurrence(
                masterMonth = master.month,
                templateDateMillis = template.date,
                templateMonth = template.month,
                frequency = template.recurrenceFrequency,
                materializedMonths = materializedMonths,
                resumeMinDateMillis = resumeMinDate,
                referenceNowMillis = referenceNowMillis
            )
        } else null

        val history = allSeries
            .sortedWith(compareByDescending<Expense> { it.month }.thenByDescending { it.date }.thenByDescending { it.id })
            .map { exp ->
                val isOverride = revByUuid[exp.syncUuid]
                    ?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson).onlyThisRecurrenceOverride }
                    ?: false
                RecurringOccurrenceHistoryItem(
                    entityId = exp.id,
                    syncUuid = exp.syncUuid,
                    description = exp.description,
                    amountCents = exp.effectiveCents,
                    dateMillis = exp.date,
                    month = exp.month,
                    isMaster = exp.id == master.id,
                    isOnlyThisOverride = isOverride
                )
            }

        return RecurringRuleOverview(
            masterId = master.id,
            masterSyncUuid = master.syncUuid,
            kind = RecurringRuleKind.EXPENSE,
            status = status,
            description = template.description,
            amountCents = template.effectiveCents,
            frequency = template.recurrenceFrequency,
            startDateMillis = master.date,
            startMonth = master.month,
            nextExpectedDateMillis = nextPair?.first,
            nextExpectedMonth = nextPair?.second,
            categoryId = template.categoryId,
            paymentMethod = template.paymentMethod,
            creditCardName = template.creditCardName,
            resumeMinDateMillis = resumeMinDate,
            expectedMasterToken = expectedToken,
            templateExpense = template,
            masterExpense = master,
            occurrences = history
        )
    }

    private suspend fun buildIncomeRuleOverviewInTx(
        master: Income,
        revByUuid: Map<String, EntityRevisionEntity>,
        referenceNowMillis: Long
    ): RecurringRuleOverview? {
        if (!master.isRecurring || master.originalRecurringIncomeId != null) return null
        val masterRev = revByUuid[master.syncUuid]
        val masterPayload = masterRev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
        val status = masterPayload?.effectiveRecurrenceRuleState ?: RecurrenceRuleStatus.ACTIVE
        val resumeMinDate = masterPayload?.recurrenceResumeMinDateMillis
        val expectedToken = if (masterRev != null && masterRev.currentToken.isNotBlank()) {
            ExpectedRevisionToken.Exact(masterRev.currentToken)
        } else {
            ExpectedRevisionToken.LegacyUnrevised
        }

        val instances = incomeDao.getRecurringInstances(master.id)
        val allSeries = (listOf(master) + instances).distinctBy { it.id }
        val nonOverrideSeries = allSeries.filter { item ->
            if (item.id == master.id) true
            else {
                val itemRev = revByUuid[item.syncUuid]
                val itemPayload = itemRev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
                !(itemPayload?.onlyThisRecurrenceOverride ?: false) && item.isRecurring
            }
        }
        val template = nonOverrideSeries
            .sortedWith(compareBy<Income> { it.month }.thenBy { it.date }.thenBy { it.id })
            .lastOrNull() ?: master

        val materializedMonths = allSeries.map { it.month }.toSet()
        val nextPair = if (status == RecurrenceRuleStatus.ACTIVE) {
            RecurrenceScheduleCalculator.computeNextRecurringOccurrence(
                masterMonth = master.month,
                templateDateMillis = template.date,
                templateMonth = template.month,
                frequency = template.frequency,
                materializedMonths = materializedMonths,
                resumeMinDateMillis = resumeMinDate,
                referenceNowMillis = referenceNowMillis
            )
        } else null

        val history = allSeries
            .sortedWith(compareByDescending<Income> { it.month }.thenByDescending { it.date }.thenByDescending { it.id })
            .map { inc ->
                val isOverride = revByUuid[inc.syncUuid]
                    ?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson).onlyThisRecurrenceOverride }
                    ?: false
                RecurringOccurrenceHistoryItem(
                    entityId = inc.id,
                    syncUuid = inc.syncUuid,
                    description = inc.description,
                    amountCents = inc.effectiveCents,
                    dateMillis = inc.date,
                    month = inc.month,
                    isMaster = inc.id == master.id,
                    isOnlyThisOverride = isOverride
                )
            }

        return RecurringRuleOverview(
            masterId = master.id,
            masterSyncUuid = master.syncUuid,
            kind = RecurringRuleKind.INCOME,
            status = status,
            description = template.description,
            amountCents = template.effectiveCents,
            frequency = template.frequency,
            startDateMillis = master.date,
            startMonth = master.month,
            nextExpectedDateMillis = nextPair?.first,
            nextExpectedMonth = nextPair?.second,
            categoryId = template.categoryId,
            paymentMethod = null,
            creditCardName = null,
            resumeMinDateMillis = resumeMinDate,
            expectedMasterToken = expectedToken,
            templateIncome = template,
            masterIncome = master,
            occurrences = history
        )
    }

    private suspend fun updateRecurringRuleLifecycleInTx(
        entityType: SyncEntityType,
        syncUuid: String,
        contentHash: String,
        existingRev: EntityRevisionEntity?,
        newStatus: RecurrenceRuleStatus,
        resumeMinDateMillis: Long?
    ): String {
        if (existingRev == null) {
            syncTracker.recordCreationInTransaction(entityType, syncUuid, contentHash)
        }
        syncTracker.recordUpdateInTransaction(entityType, syncUuid, contentHash, forceEvenIfSameHash = true)
        val advancedRev = syncDao.getRevision(entityType.name, syncUuid)
            ?: throw IllegalStateException("Revisão ausente após atualização de regra recorrente ($syncUuid).")
        val currentPayload = LinkedAliasesPayload.fromJsonString(advancedRev.linkedAliasesJson)
        val updatedPayload = currentPayload.copy(
            recurrenceRuleState = if (newStatus == RecurrenceRuleStatus.ACTIVE) null else newStatus.name,
            recurrenceResumeMinDateMillis = if (newStatus == RecurrenceRuleStatus.ACTIVE) resumeMinDateMillis else null
        )
        syncDao.upsertRevision(
            advancedRev.copy(linkedAliasesJson = updatedPayload.toJsonString())
        )
        return advancedRev.currentToken
    }

    suspend fun pauseRecurringExpenseRule(
        masterId: Long,
        expectedToken: ExpectedRevisionToken,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> = db.withTransaction {
        val master = expenseDao.getExpenseById(masterId)
            ?: return@withTransaction UpdateResult.EntityNotFound(masterId)
        if (!master.isRecurring || master.originalRecurringExpenseId != null) {
            return@withTransaction UpdateResult.ValidationError("masterId", "O registro informado não é uma regra recorrente principal.")
        }
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, master.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.EXPENSE, masterId, master.syncUuid, expectedToken, rev)?.let {
            return@withTransaction it
        }
        val currentPayload = rev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
        if (currentPayload?.effectiveRecurrenceRuleState == RecurrenceRuleStatus.DELETED) {
            return@withTransaction UpdateResult.ValidationError("status", "Esta regra recorrente já foi excluída.")
        }
        val newToken = updateRecurringRuleLifecycleInTx(
            entityType = SyncEntityType.EXPENSE,
            syncUuid = master.syncUuid,
            contentHash = computeExpenseHashInTx(master),
            existingRev = rev,
            newStatus = RecurrenceRuleStatus.PAUSED,
            resumeMinDateMillis = null
        )
        val revMap = syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name).associateBy { it.syncUuid }
        val overview = buildExpenseRuleOverviewInTx(master, revMap, referenceNowMillis)!!
        UpdateResult.Success(overview, newToken)
    }

    suspend fun resumeRecurringExpenseRule(
        masterId: Long,
        expectedToken: ExpectedRevisionToken,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> = db.withTransaction {
        val master = expenseDao.getExpenseById(masterId)
            ?: return@withTransaction UpdateResult.EntityNotFound(masterId)
        if (!master.isRecurring || master.originalRecurringExpenseId != null) {
            return@withTransaction UpdateResult.ValidationError("masterId", "O registro informado não é uma regra recorrente principal.")
        }
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, master.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.EXPENSE, masterId, master.syncUuid, expectedToken, rev)?.let {
            return@withTransaction it
        }
        val currentPayload = rev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
        if (currentPayload?.effectiveRecurrenceRuleState == RecurrenceRuleStatus.DELETED) {
            return@withTransaction UpdateResult.ValidationError("status", "Não é possível reativar uma regra recorrente excluída.")
        }
        val resumeFloor = PtBrDateUtils.startOfDayMillis(referenceNowMillis)
        val newToken = updateRecurringRuleLifecycleInTx(
            entityType = SyncEntityType.EXPENSE,
            syncUuid = master.syncUuid,
            contentHash = computeExpenseHashInTx(master),
            existingRev = rev,
            newStatus = RecurrenceRuleStatus.ACTIVE,
            resumeMinDateMillis = resumeFloor
        )
        val revMap = syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name).associateBy { it.syncUuid }
        val overview = buildExpenseRuleOverviewInTx(master, revMap, referenceNowMillis)!!
        UpdateResult.Success(overview, newToken)
    }

    /**
     * Desativa logicamente a regra de recorrência da despesa, impedindo novas gerações futuras
     * SEM apagar (nunca em cascata) qualquer lançamento histórico já materializado.
     */
    suspend fun deleteRecurringExpenseRule(
        masterId: Long,
        expectedToken: ExpectedRevisionToken,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> = db.withTransaction {
        val master = expenseDao.getExpenseById(masterId)
            ?: return@withTransaction UpdateResult.EntityNotFound(masterId)
        if (!master.isRecurring || master.originalRecurringExpenseId != null) {
            return@withTransaction UpdateResult.ValidationError("masterId", "O registro informado não é uma regra recorrente principal.")
        }
        val rev = syncDao.getRevision(SyncEntityType.EXPENSE.name, master.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.EXPENSE, masterId, master.syncUuid, expectedToken, rev)?.let {
            return@withTransaction it
        }
        val newToken = updateRecurringRuleLifecycleInTx(
            entityType = SyncEntityType.EXPENSE,
            syncUuid = master.syncUuid,
            contentHash = computeExpenseHashInTx(master),
            existingRev = rev,
            newStatus = RecurrenceRuleStatus.DELETED,
            resumeMinDateMillis = null
        )
        val revMap = syncDao.getRevisionsByType(SyncEntityType.EXPENSE.name).associateBy { it.syncUuid }
        val overview = buildExpenseRuleOverviewInTx(master, revMap, referenceNowMillis)!!
        UpdateResult.Success(overview, newToken)
    }

    suspend fun pauseRecurringIncomeRule(
        masterId: Long,
        expectedToken: ExpectedRevisionToken,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> = db.withTransaction {
        val master = incomeDao.getIncomeById(masterId)
            ?: return@withTransaction UpdateResult.EntityNotFound(masterId)
        if (!master.isRecurring || master.originalRecurringIncomeId != null) {
            return@withTransaction UpdateResult.ValidationError("masterId", "O registro informado não é uma regra recorrente principal.")
        }
        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, master.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.INCOME, masterId, master.syncUuid, expectedToken, rev)?.let {
            return@withTransaction it
        }
        val currentPayload = rev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
        if (currentPayload?.effectiveRecurrenceRuleState == RecurrenceRuleStatus.DELETED) {
            return@withTransaction UpdateResult.ValidationError("status", "Esta regra recorrente já foi excluída.")
        }
        val newToken = updateRecurringRuleLifecycleInTx(
            entityType = SyncEntityType.INCOME,
            syncUuid = master.syncUuid,
            contentHash = computeIncomeHashInTx(master),
            existingRev = rev,
            newStatus = RecurrenceRuleStatus.PAUSED,
            resumeMinDateMillis = null
        )
        val revMap = syncDao.getRevisionsByType(SyncEntityType.INCOME.name).associateBy { it.syncUuid }
        val overview = buildIncomeRuleOverviewInTx(master, revMap, referenceNowMillis)!!
        UpdateResult.Success(overview, newToken)
    }

    suspend fun resumeRecurringIncomeRule(
        masterId: Long,
        expectedToken: ExpectedRevisionToken,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> = db.withTransaction {
        val master = incomeDao.getIncomeById(masterId)
            ?: return@withTransaction UpdateResult.EntityNotFound(masterId)
        if (!master.isRecurring || master.originalRecurringIncomeId != null) {
            return@withTransaction UpdateResult.ValidationError("masterId", "O registro informado não é uma regra recorrente principal.")
        }
        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, master.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.INCOME, masterId, master.syncUuid, expectedToken, rev)?.let {
            return@withTransaction it
        }
        val currentPayload = rev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
        if (currentPayload?.effectiveRecurrenceRuleState == RecurrenceRuleStatus.DELETED) {
            return@withTransaction UpdateResult.ValidationError("status", "Não é possível reativar uma regra recorrente excluída.")
        }
        val resumeFloor = PtBrDateUtils.startOfDayMillis(referenceNowMillis)
        val newToken = updateRecurringRuleLifecycleInTx(
            entityType = SyncEntityType.INCOME,
            syncUuid = master.syncUuid,
            contentHash = computeIncomeHashInTx(master),
            existingRev = rev,
            newStatus = RecurrenceRuleStatus.ACTIVE,
            resumeMinDateMillis = resumeFloor
        )
        val revMap = syncDao.getRevisionsByType(SyncEntityType.INCOME.name).associateBy { it.syncUuid }
        val overview = buildIncomeRuleOverviewInTx(master, revMap, referenceNowMillis)!!
        UpdateResult.Success(overview, newToken)
    }

    /**
     * Desativa logicamente a regra de recorrência da receita, impedindo novas gerações futuras
     * SEM apagar (nunca em cascata) qualquer lançamento histórico já materializado.
     */
    suspend fun deleteRecurringIncomeRule(
        masterId: Long,
        expectedToken: ExpectedRevisionToken,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> = db.withTransaction {
        val master = incomeDao.getIncomeById(masterId)
            ?: return@withTransaction UpdateResult.EntityNotFound(masterId)
        if (!master.isRecurring || master.originalRecurringIncomeId != null) {
            return@withTransaction UpdateResult.ValidationError("masterId", "O registro informado não é uma regra recorrente principal.")
        }
        val rev = syncDao.getRevision(SyncEntityType.INCOME.name, master.syncUuid)
        verifyEntityRevisionToken(SyncEntityType.INCOME, masterId, master.syncUuid, expectedToken, rev)?.let {
            return@withTransaction it
        }
        val newToken = updateRecurringRuleLifecycleInTx(
            entityType = SyncEntityType.INCOME,
            syncUuid = master.syncUuid,
            contentHash = computeIncomeHashInTx(master),
            existingRev = rev,
            newStatus = RecurrenceRuleStatus.DELETED,
            resumeMinDateMillis = null
        )
        val revMap = syncDao.getRevisionsByType(SyncEntityType.INCOME.name).associateBy { it.syncUuid }
        val overview = buildIncomeRuleOverviewInTx(master, revMap, referenceNowMillis)!!
        UpdateResult.Success(overview, newToken)
    }

    suspend fun getGroupedInstallments(): List<Pair<Expense, List<Expense>>> {
        val allInstallments = expenseDao.getAllExpenses().first().filter { it.isInstallment }
        if (allInstallments.isEmpty()) return emptyList()

        val grouped = allInstallments.groupBy { it.masterExpenseId ?: it.id }
        val result = mutableListOf<Pair<Expense, List<Expense>>>()
        for ((_, list) in grouped) {
            val sortedList = list.sortedWith(
                compareBy<Expense> { it.currentInstallment ?: Int.MAX_VALUE }.thenBy { it.month }
            )
            val representative = sortedList.firstOrNull() ?: continue
            result.add(Pair(representative, sortedList))
        }
        return result.sortedByDescending { it.first.originalDate }
    }

    private suspend fun computeCategoryHashInTx(cat: Category): String {
        val parentUuid = cat.parentId?.let { categoryDao.getCategoryById(it)?.syncUuid }
        return CanonicalEntityHasher.hashCategory(cat, parentUuid)
    }

    private suspend fun computeExpenseHashInTx(exp: Expense): String {
        val catRef = categoryDao.getCategoryById(exp.categoryId)?.let { c ->
            if (CanonicalEntityHasher.isAuthoritativeSyncUuid(c.syncUuid)) c.syncUuid
            else "cat:${c.type.lowercase(Locale.ROOT)}:${c.name.lowercase(Locale.ROOT)}"
        }
        val cardRef = exp.creditCardId?.let { cid ->
            creditCardDao.getCreditCardById(cid)?.let { k ->
                if (CanonicalEntityHasher.isAuthoritativeSyncUuid(k.syncUuid)) k.syncUuid
                else k.name.lowercase(Locale.ROOT)
            }
        } ?: exp.creditCardName?.lowercase(Locale.ROOT)
        val masterRef = exp.masterExpenseId?.takeIf { it != exp.id }?.let { expenseDao.getExpenseById(it)?.syncUuid }
        val origRecRef = exp.originalRecurringExpenseId?.takeIf { it != exp.id }?.let { expenseDao.getExpenseById(it)?.syncUuid }
        return CanonicalEntityHasher.hashExpense(exp, catRef, cardRef, masterRef, origRecRef)
    }

    private suspend fun computeIncomeHashInTx(inc: Income): String {
        val catRef = inc.categoryId?.let { categoryDao.getCategoryById(it)?.syncUuid }
        val origRecRef = inc.originalRecurringIncomeId?.takeIf { it != inc.id }?.let { incomeDao.getIncomeById(it)?.syncUuid }
        return CanonicalEntityHasher.hashIncome(inc, catRef, origRecRef)
    }

    private suspend fun computeBudgetHashInTx(budget: Budget): String {
        val catRef = budget.categoryId?.let { categoryDao.getCategoryById(it)?.syncUuid }
        return CanonicalEntityHasher.hashBudget(budget, catRef)
    }
}
