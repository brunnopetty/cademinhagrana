/*
 * =========================================================================
 *  PROJETO: CADÊ MINHA GRANA? 2.0
 *  DONO & DESENVOLVEDOR PRINCIPAL: Brunno Petty
 *  Todos os direitos reservados.
 * =========================================================================
 */
package com.example.database

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.nubank.canCreateTransaction
import com.example.domain.RecurrenceForecastRules
import com.example.domain.CategoryBreakdownItem
import com.example.domain.CategorySuggester
import com.example.domain.CreditCardUsageItem
import com.example.domain.FinancialAnalyticsEngine
import com.example.domain.FinancialInsight
import com.example.domain.FutureMonthProjection
import com.example.domain.MoneyFormatter
import com.example.domain.MonthExecutiveSummary
import com.example.domain.MonthlyTrendPoint
import com.example.domain.PaymentMethodMatcher
import com.example.domain.PtBrDateUtils
import com.example.domain.UpcomingCommitmentItem
import com.example.security.AppSecurityManager
import com.example.ui.components.resolveCategoryEmoji
import com.example.utils.CrashDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class TransactionTypeFilter {
    ALL,
    EXPENSES,
    INCOMES
}

enum class FixedClassificationFilter {
    ALL,
    ONLY_NON_FIXED,
    ONLY_FIXED
}

enum class PeriodPreset {
    THIS_MONTH,
    TODAY,
    LAST_7_DAYS,
    LAST_30_DAYS,
    PREVIOUS_MONTH,
    ALL_HISTORY,
    CUSTOM
}

sealed interface UnifiedTransactionItem {
    val stableKey: String
    val timestampMillis: Long
    val acquisitionDateMillis: Long
    val month: String
    val description: String
    val amountCents: Long
    val isExpense: Boolean

    data class ExpenseEntry(val expense: Expense) : UnifiedTransactionItem {
        override val stableKey: String = "exp_${expense.id}"
        override val timestampMillis: Long = expense.date
        override val acquisitionDateMillis: Long = expense.originalDate
        override val month: String = expense.month
        override val description: String = expense.description
        override val amountCents: Long = expense.effectiveCents
        override val isExpense: Boolean = true
    }

    data class IncomeEntry(val income: Income) : UnifiedTransactionItem {
        override val stableKey: String = "inc_${income.id}"
        override val timestampMillis: Long = income.date
        override val acquisitionDateMillis: Long = income.date
        override val month: String = income.month
        override val description: String = income.description
        override val amountCents: Long = income.effectiveCents
        override val isExpense: Boolean = false
    }
}

class FinanceViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    private val prefs = context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
    private val database = AppDatabase.getDatabase(context)
    private val repository = FinanceRepository(database)

    private val backupManager = DatabaseBackupManager(context, database)
    private val driveBackupManager = GoogleDriveBackupManager(context, database)
    private val reportExporter = ReportExporter(context, database)

    // --- NUBANK NOTIFICATION INTEGRATION (LOTE 0.4.0 / 0.4.5) ---
    private val nubankQueueStore = com.example.nubank.NubankNotificationListenerService.getStore(context)
    val nubankPendingList = nubankQueueStore.pendingList
    val nubankQueueIntegrityState = nubankQueueStore.integrityState
    val nubankQueueWriteFailure = nubankQueueStore.lastWriteFailure

    // --- LOCAL DATABASE BACKUP & SYNC LOADING STATE ---
    private val _isBackupBusy = MutableStateFlow(false)
    val isBackupBusy: StateFlow<Boolean> = _isBackupBusy.asStateFlow()

    private val _isCsvBusy = MutableStateFlow(false)

    private val _lastBackupSummary = MutableStateFlow(prefs.getString("last_local_backup_info", null))
    val lastBackupSummary: StateFlow<String?> = _lastBackupSummary.asStateFlow()

    private val _pendingBackupMergePlan = MutableStateFlow<BackupMergePlan?>(null)
    val pendingBackupMergePlan: StateFlow<BackupMergePlan?> = _pendingBackupMergePlan.asStateFlow()
    private var pendingMergeFromDrive: Boolean = false

    // --- AUTOMATED GOOGLE DRIVE BACKUP STATE (.JSON) ---
    val isDriveConnected: StateFlow<Boolean> = GoogleDriveBackupState.isConnected
    val driveConnectedEmail: StateFlow<String?> = GoogleDriveBackupState.connectedEmail
    val isDriveAutoBackupEnabled: StateFlow<Boolean> = GoogleDriveBackupState.isAutoBackupEnabled
    val isDriveBackupOnChangeEnabled: StateFlow<Boolean> = GoogleDriveBackupState.isOnChangeEnabled
    val driveBackupFrequency: StateFlow<String> = GoogleDriveBackupState.backupFrequency
    val isDriveSyncing: StateFlow<Boolean> = GoogleDriveBackupState.isSyncing
    val lastDriveBackupInfo: StateFlow<String?> = GoogleDriveBackupState.lastBackupInfo
    val driveStatusError: StateFlow<String?> = GoogleDriveBackupState.statusError

    val isDataSyncBusy: StateFlow<Boolean> = combine(
        _isBackupBusy,
        _isCsvBusy,
        isDriveSyncing
    ) { backupBusy, csvBusy, driveBusy ->
        backupBusy || csvBusy || driveBusy
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private fun notifyLocalDataChanged() {
        DriveBackupScheduler.onLocalDataChanged(context)
    }

    // --- THEME, PRIVACY & SECURITY STATE ---
    private val _themeMode = MutableStateFlow(
        prefs.getString("theme_mode_v2", null) ?: if (prefs.getBoolean("dark_theme", false)) "DARK" else "SYSTEM"
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _isDarkMode = MutableStateFlow(prefs.getBoolean("dark_theme", false))
    val isDarkMode: StateFlow<Boolean> = _isDarkMode.asStateFlow()

    private val _valuesHidden = MutableStateFlow(prefs.getBoolean("privacy_values_hidden", false))
    val valuesHidden: StateFlow<Boolean> = _valuesHidden.asStateFlow()

    private val _appLockEnabled = MutableStateFlow(AppSecurityManager.isAppLockEnabled(context))
    val appLockEnabled: StateFlow<Boolean> = _appLockEnabled.asStateFlow()

    private val _hideInRecentsEnabled = MutableStateFlow(AppSecurityManager.isHideInRecentsEnabled(context))
    val hideInRecentsEnabled: StateFlow<Boolean> = _hideInRecentsEnabled.asStateFlow()

    private val _hasCustomPin = MutableStateFlow(AppSecurityManager.hasCustomPin(context))
    val hasCustomPin: StateFlow<Boolean> = _hasCustomPin.asStateFlow()

    fun setThemeMode(mode: String) {
        val normalized = when (mode.uppercase()) {
            "LIGHT" -> "LIGHT"
            "DARK" -> "DARK"
            else -> "SYSTEM"
        }
        _themeMode.value = normalized
        val darkFlag = normalized == "DARK"
        _isDarkMode.value = darkFlag
        prefs.edit()
            .putString("theme_mode_v2", normalized)
            .putBoolean("dark_theme", darkFlag)
            .apply()
    }

    fun toggleDarkMode() {
        val nextMode = if (_themeMode.value == "DARK") "LIGHT" else "DARK"
        setThemeMode(nextMode)
    }

    fun toggleValuesHidden() {
        val next = !_valuesHidden.value
        _valuesHidden.value = next
        prefs.edit().putBoolean("privacy_values_hidden", next).apply()
    }

    fun setAppLockEnabled(enabled: Boolean) {
        AppSecurityManager.setAppLockEnabled(context, enabled)
        _appLockEnabled.value = enabled
    }

    fun setHideInRecents(activity: Activity?, enabled: Boolean) {
        AppSecurityManager.setHideInRecentsEnabled(context, activity, enabled)
        _hideInRecentsEnabled.value = enabled
    }

    fun saveCustomSecurityPin(pin: String): Boolean {
        return try {
            AppSecurityManager.saveCustomPin(context, pin)
            _hasCustomPin.value = true
            AppSecurityManager.setAppLockEnabled(context, true)
            _appLockEnabled.value = true
            true
        } catch (e: Exception) {
            Log.e("FinanceViewModel", "Invalid PIN", e)
            false
        }
    }

    fun clearCustomSecurityPin() {
        AppSecurityManager.clearCustomPin(context)
        _hasCustomPin.value = false
        if (!AppSecurityManager.isDeviceCredentialAvailable(context)) {
            setAppLockEnabled(false)
        }
    }

    // --- GOOGLE DRIVE OAUTH & BACKUP ---
    fun connectGoogleDrive(
        onNeedsResolution: (PendingIntent) -> Unit,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                when (val auth = driveBackupManager.requestDriveAuthorization()) {
                    is DriveAuthOutcome.Authorized -> completeDriveConnectionAndBackup(auth.accessToken, onResult)
                    is DriveAuthOutcome.NeedsResolution -> onNeedsResolution(auth.pendingIntent)
                    is DriveAuthOutcome.Error -> {
                        if (!auth.isCancelled) {
                            GoogleDriveBackupState.recordError(context, auth.message)
                        }
                        onResult(false, auth.message)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error connecting Google Drive", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.connectGoogleDrive", t)
                val msg = "Falha ao conectar ao Google Drive: ${t.localizedMessage ?: "erro inesperado"}"
                GoogleDriveBackupState.recordError(context, msg)
                onResult(false, msg)
            }
        }
    }

    fun handleGoogleDriveAuthIntentResult(
        data: Intent?,
        onAuthorized: (String) -> Unit,
        onError: (String, Boolean) -> Unit
    ) {
        try {
            when (val outcome = driveBackupManager.extractAuthorizationFromIntent(data)) {
                is DriveAuthOutcome.Authorized -> onAuthorized(outcome.accessToken)
                is DriveAuthOutcome.NeedsResolution -> onError("Autorização adicional necessária.", false)
                is DriveAuthOutcome.Error -> {
                    if (!outcome.isCancelled) {
                        GoogleDriveBackupState.recordError(context, outcome.message)
                    }
                    onError(outcome.message, outcome.isCancelled)
                }
            }
        } catch (t: Throwable) {
            Log.e("FinanceViewModel", "Error extracting Drive auth result", t)
            CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.handleGoogleDriveAuthIntentResult", t)
            onError("Falha ao processar resposta do Google Drive.", false)
        }
    }

    fun completeDriveConnectionAndBackup(
        accessToken: String,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val email = driveBackupManager.fetchConnectedUserEmail(accessToken)
                GoogleDriveBackupState.markConnected(context, email, enableAutoByDefault = true)
                DriveBackupScheduler.syncPeriodicSchedule(context)
                val uploadRes = driveBackupManager.uploadJsonBackup(accessToken, isAutomatic = false)
                val msg = if (uploadRes.success) {
                    "Google Drive conectado! ${uploadRes.message}"
                } else {
                    "Conta conectada, mas houve um aviso no envio inicial: ${uploadRes.message}"
                }
                onResult(uploadRes.success, msg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error completing Drive connection", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.completeDriveConnectionAndBackup", t)
                onResult(false, "Erro ao concluir backup inicial no Google Drive: ${t.localizedMessage ?: "erro inesperado"}")
            }
        }
    }

    fun disconnectGoogleDrive() {
        GoogleDriveBackupState.disconnect(context)
        DriveBackupScheduler.cancelAllBackupWork(context)
    }

    fun setDriveAutoBackupEnabled(enabled: Boolean) {
        GoogleDriveBackupState.setAutoBackupEnabled(context, enabled)
        DriveBackupScheduler.syncPeriodicSchedule(context)
        if (enabled) DriveBackupScheduler.onLocalDataChanged(context)
    }

    fun setDriveBackupOnChangeEnabled(enabled: Boolean) {
        GoogleDriveBackupState.setOnChangeEnabled(context, enabled)
    }

    fun setDriveBackupFrequency(frequency: String) {
        GoogleDriveBackupState.setBackupFrequency(context, frequency)
        DriveBackupScheduler.syncPeriodicSchedule(context)
    }

    fun backupNowToGoogleDrive(
        onNeedsResolution: (PendingIntent) -> Unit,
        onResult: (BackupOperationResult) -> Unit
    ) {
        viewModelScope.launch {
            try {
                when (val auth = driveBackupManager.requestDriveAuthorization()) {
                    is DriveAuthOutcome.Authorized -> {
                        val res = driveBackupManager.uploadJsonBackup(auth.accessToken, isAutomatic = false)
                        onResult(res)
                    }
                    is DriveAuthOutcome.NeedsResolution -> onNeedsResolution(auth.pendingIntent)
                    is DriveAuthOutcome.Error -> onResult(BackupOperationResult(false, auth.message))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error in backupNowToGoogleDrive", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.backupNowToGoogleDrive", t)
                onResult(BackupOperationResult(false, "Falha ao enviar backup ao Drive: ${t.localizedMessage ?: "erro inesperado"}"))
            }
        }
    }

    fun restoreFromGoogleDrive(
        replaceExisting: Boolean,
        onNeedsResolution: (PendingIntent) -> Unit,
        onResult: (BackupOperationResult) -> Unit
    ) {
        viewModelScope.launch {
            try {
                when (val auth = driveBackupManager.requestDriveAuthorization()) {
                    is DriveAuthOutcome.Authorized -> restoreFromGoogleDriveWithToken(auth.accessToken, replaceExisting, onResult)
                    is DriveAuthOutcome.NeedsResolution -> onNeedsResolution(auth.pendingIntent)
                    is DriveAuthOutcome.Error -> onResult(BackupOperationResult(false, auth.message))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error in restoreFromGoogleDrive", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.restoreFromGoogleDrive", t)
                onResult(BackupOperationResult(false, "Falha ao restaurar do Drive: ${t.localizedMessage ?: "erro inesperado"}"))
            }
        }
    }

    fun restoreFromGoogleDriveWithToken(
        accessToken: String,
        replaceExisting: Boolean,
        onResult: (BackupOperationResult) -> Unit
    ) {
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val email = driveBackupManager.fetchConnectedUserEmail(accessToken)
                if (!GoogleDriveBackupState.isConnected.value) {
                    GoogleDriveBackupState.markConnected(context, email, enableAutoByDefault = true)
                    DriveBackupScheduler.syncPeriodicSchedule(context)
                }
                val prevReminderKeys = if (replaceExisting) {
                    database.reminderDao().getAllReminders().first().map { it.expenseId }
                } else {
                    emptyList()
                }
                val res = driveBackupManager.restoreLatestJsonFromDrive(accessToken, replaceExisting)
                if (res.requiresConflictResolution && res.pendingMergePlan != null) {
                    pendingMergeFromDrive = true
                    _pendingBackupMergePlan.value = res.pendingMergePlan
                } else if (res.success) {
                    prevReminderKeys.forEach { com.example.cancelAlarm(context, it) }
                    repository.prepopulateCategories(context)
                    com.example.syncAllStoredReminders(context)
                    loadMonthData(_currentMonth.value)
                    loadConfigurationPanels()
                }
                onResult(res)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error in restoreFromGoogleDriveWithToken", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.restoreFromGoogleDriveWithToken", t)
                onResult(BackupOperationResult(false, "Falha ao concluir restauração do Drive: ${t.localizedMessage ?: "erro inesperado"}"))
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    // --- MONTH & FILTER STATES ---
    private val _currentMonth = MutableStateFlow("")
    val currentMonth: StateFlow<String> = _currentMonth.asStateFlow()

    private val _transactionTypeFilter = MutableStateFlow(TransactionTypeFilter.ALL)
    val transactionTypeFilter: StateFlow<TransactionTypeFilter> = _transactionTypeFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchQueryIncomes = MutableStateFlow("")
    val searchQueryIncomes: StateFlow<String> = _searchQueryIncomes.asStateFlow()

    private val _sortOption = MutableStateFlow("DATE_DESC")
    val sortOption: StateFlow<String> = _sortOption.asStateFlow()

    private val _selectedPaymentMethods = MutableStateFlow<Set<String>>(emptySet())
    val selectedPaymentMethods: StateFlow<Set<String>> = _selectedPaymentMethods.asStateFlow()

    private val _selectedCategories = MutableStateFlow<Set<Long>>(emptySet())
    val selectedCategories: StateFlow<Set<Long>> = _selectedCategories.asStateFlow()

    private val _minAmount = MutableStateFlow<Double?>(null)
    val minAmount: StateFlow<Double?> = _minAmount.asStateFlow()

    private val _maxAmount = MutableStateFlow<Double?>(null)
    val maxAmount: StateFlow<Double?> = _maxAmount.asStateFlow()

    private val _selectedCreditCardId = MutableStateFlow<Long?>(null)
    val selectedCreditCardId: StateFlow<Long?> = _selectedCreditCardId.asStateFlow()

    private val _periodStartMillis = MutableStateFlow<Long?>(null)
    val periodStartMillis: StateFlow<Long?> = _periodStartMillis.asStateFlow()

    private val _periodEndMillis = MutableStateFlow<Long?>(null)
    val periodEndMillis: StateFlow<Long?> = _periodEndMillis.asStateFlow()

    private val _onlyInstallments = MutableStateFlow(false)
    val onlyInstallments: StateFlow<Boolean> = _onlyInstallments.asStateFlow()

    private val _onlyRecurring = MutableStateFlow(false)
    val onlyRecurring: StateFlow<Boolean> = _onlyRecurring.asStateFlow()

    private val _onlySplit = MutableStateFlow(false)
    val onlySplit: StateFlow<Boolean> = _onlySplit.asStateFlow()

    private val _allHistoryMode = MutableStateFlow(false)
    val allHistoryMode: StateFlow<Boolean> = _allHistoryMode.asStateFlow()

    private val _fixedClassificationFilter = MutableStateFlow(FixedClassificationFilter.ALL)
    val fixedClassificationFilter: StateFlow<FixedClassificationFilter> = _fixedClassificationFilter.asStateFlow()

    private val _selectedPeriodPreset = MutableStateFlow(PeriodPreset.THIS_MONTH)
    val selectedPeriodPreset: StateFlow<PeriodPreset> = _selectedPeriodPreset.asStateFlow()

    // --- CORE ROOM FLOWS ---
    val creditCards: StateFlow<List<CreditCard>> = repository.allCreditCards
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<Category>> = repository.allCategories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allExpenses: StateFlow<List<Expense>> = repository.allExpenses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allIncomes: StateFlow<List<Income>> = repository.allIncomes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val budgets: StateFlow<List<Budget>> = repository.allBudgets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val financialGoals: StateFlow<List<FinancialGoal>> = repository.allFinancialGoals
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val goalContributionsByGoalId: StateFlow<Map<Long, List<GoalContribution>>> = repository.allGoalContributions
        .map { list -> list.groupBy { it.goalId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val splitParticipantsByExpenseId: StateFlow<Map<Long, List<ExpenseSplitParticipant>>> = repository.allSplitParticipants
        .map { list -> list.groupBy { it.expenseId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val unassignedCreditExpenses: StateFlow<List<Expense>> = allExpenses
        .map { list -> list.filter { it.paymentMethod == "credit_card" && it.creditCardId == null } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val paymentMethods: StateFlow<List<PaymentMethodConfig>> = repository.allPaymentMethods
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allExpensesCount: StateFlow<Int> = allExpenses
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val allIncomesCount: StateFlow<Int> = allIncomes
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val allReminders: StateFlow<List<ExpenseReminder>> = repository.allReminders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeRemindersByKey: StateFlow<Map<Long, ExpenseReminder>> = repository.allReminders
        .map { list -> list.filter { it.isEnabled }.associateBy { it.expenseId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // --- RECURRING RULES MANAGEMENT FLOWS (LOTE 0.4.8) ---
    private val _recurringExpenseRules = MutableStateFlow<List<RecurringRuleOverview>>(emptyList())
    private val _recurringIncomeRules = MutableStateFlow<List<RecurringRuleOverview>>(emptyList())
    private val forecastRules = MutableStateFlow(RecurrenceForecastRules())

    val recurringRules: StateFlow<List<RecurringRuleOverview>> = combine(
        _recurringExpenseRules,
        _recurringIncomeRules
    ) { expRules, incRules ->
        (expRules + incRules).sortedWith(
            compareBy<RecurringRuleOverview> { it.status != RecurrenceRuleStatus.ACTIVE }
                .thenBy { it.kind }
                .thenBy { it.description.lowercase(Locale.ROOT) }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeRecurringRules: StateFlow<List<RecurringRuleOverview>> = recurringRules
        .map { list -> list.filter { it.status == RecurrenceRuleStatus.ACTIVE } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pausedRecurringRules: StateFlow<List<RecurringRuleOverview>> = recurringRules
        .map { list -> list.filter { it.status == RecurrenceRuleStatus.PAUSED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _defaultCreditCardId = MutableStateFlow<Long?>(
        if (prefs.contains("default_credit_card_id")) prefs.getLong("default_credit_card_id", -1L).takeIf { it != -1L }
        else null
    )
    val defaultCreditCardId: StateFlow<Long?> = _defaultCreditCardId.asStateFlow()

    fun setDefaultCreditCard(cardId: Long?) {
        _defaultCreditCardId.value = cardId
        val editor = prefs.edit().putBoolean("default_card_user_configured", true)
        if (cardId != null) {
            editor.putLong("default_credit_card_id", cardId)
        } else {
            editor.remove("default_credit_card_id")
        }
        editor.apply()
    }

    suspend fun getExpenseVersioned(expenseId: Long): VersionedEntity<Expense>? =
        withContext(Dispatchers.IO) { repository.getExpenseVersioned(expenseId) }

    suspend fun getIncomeVersioned(incomeId: Long): VersionedEntity<Income>? =
        withContext(Dispatchers.IO) { repository.getIncomeVersioned(incomeId) }

    suspend fun getExpenseFutureSiblingTokens(expenseId: Long): Map<Long, ExpectedRevisionToken> =
        withContext(Dispatchers.IO) { repository.getExpenseFutureSiblingTokens(expenseId) }

    suspend fun getIncomeFutureSiblingTokens(incomeId: Long): Map<Long, ExpectedRevisionToken> =
        withContext(Dispatchers.IO) { repository.getIncomeFutureSiblingTokens(incomeId) }

    suspend fun getExpenseEditSnapshot(
        expenseId: Long
    ): Pair<VersionedEntity<Expense>, Map<Long, ExpectedRevisionToken>>? =
        withContext(Dispatchers.IO) { repository.getExpenseEditSnapshot(expenseId) }

    suspend fun getIncomeEditSnapshot(
        incomeId: Long
    ): Pair<VersionedEntity<Income>, Map<Long, ExpectedRevisionToken>>? =
        withContext(Dispatchers.IO) { repository.getIncomeEditSnapshot(incomeId) }

    suspend fun assignCardToSingleExpenseWithCAS(
        expenseId: Long,
        expectedToken: ExpectedRevisionToken,
        card: CreditCard?
    ): UpdateResult<Expense> {
        val res = repository.assignCreditCardToSingleExpense(expenseId, expectedToken, card)
        if (res is UpdateResult.Success) {
            notifyLocalDataChanged()
        }
        return res
    }

    fun assignCardToSingleExpense(expenseId: Long, card: CreditCard?) {
        viewModelScope.launch {
            try {
                val versioned = repository.getExpenseVersioned(expenseId)
                val token = versioned?.token ?: ExpectedRevisionToken.LegacyUnrevised
                val res = repository.assignCreditCardToSingleExpense(expenseId, token, card)
                if (res is UpdateResult.Success) {
                    notifyLocalDataChanged()
                } else if (res is UpdateResult.ConcurrencyConflict) {
                    Log.w("FinanceViewModel", "Concurrency conflict assigning card to expense $expenseId")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Error assigning card to single expense", e)
            }
        }
    }


    fun addCreditCard(
        name: String,
        color: String = "#7654D6",
        closingDay: Int? = null,
        dueDay: Int? = null,
        creditLimitCents: Long? = null
    ) {
        viewModelScope.launch {
            try {
                repository.insertCreditCard(name, color, closingDay, dueDay, creditLimitCents)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error adding credit card", e)
            }
        }
    }

    fun updateCreditCard(card: CreditCard) {
        viewModelScope.launch {
            try {
                repository.updateCreditCard(card)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error updating credit card", e)
            }
        }
    }

    fun deleteCreditCard(id: Long) {
        viewModelScope.launch {
            try {
                repository.deleteCreditCard(id)
                if (_selectedCreditCardId.value == id) _selectedCreditCardId.value = null
                if (_defaultCreditCardId.value == id) setDefaultCreditCard(null)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting credit card", e)
            }
        }
    }

    // --- CATEGORIES CRUD ---
    fun addCategory(
        name: String,
        icon: String,
        color: String,
        type: String,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                repository.insertCategory(name = name, icon = icon, color = color, type = type)
                onResult?.invoke(true)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error adding category", e)
                onResult?.invoke(false)
            }
        }
    }

    fun updateCategory(
        category: Category,
        previousName: String? = null,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                repository.updateCategory(category, previousName)
                onResult?.invoke(true)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error updating category", e)
                onResult?.invoke(false)
            }
        }
    }

    suspend fun countCategoryTransactions(category: Category): Int {
        return try {
            repository.countTransactionsForCategory(category)
        } catch (e: Exception) {
            Log.e("FinanceViewModel", "Error counting category transactions", e)
            0
        }
    }

    fun deleteCategory(
        category: Category,
        onResult: ((Int) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val reassignedCount = repository.deleteCategorySafely(category)
                if (_selectedCategories.value.contains(category.id)) {
                    _selectedCategories.value = _selectedCategories.value - category.id
                }
                loadMonthData(_currentMonth.value)
                loadConfigurationPanels()
                onResult?.invoke(reassignedCount)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting category", e)
                onResult?.invoke(0)
            }
        }
    }

    fun restoreDefaultCategories(onResult: (() -> Unit)? = null) {
        viewModelScope.launch {
            try {
                repository.restoreDefaultCategories()
                onResult?.invoke()
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error restoring default categories", e)
            }
        }
    }

    /**
     * Suggests an expense category deterministically using the user's own historical transactions first,
     * falling back to common PT-BR merchant/expense keywords.
     */
    fun suggestCategoryForDescription(description: String): Category? {
        return CategorySuggester.suggestExpenseCategory(
            description = description,
            categories = categories.value,
            historicalExpenses = allExpenses.value
        )
    }

    suspend fun getReminderForExpense(expenseId: Long): ExpenseReminder? = repository.getReminderForExpense(expenseId)
    suspend fun getReminderForExpense(expense: Expense): ExpenseReminder? = repository.getReminderForExpenseGroup(expense)

    // --- MONTH-SCOPED RAW FLOWS ---
    @OptIn(ExperimentalCoroutinesApi::class)
    private val _rawExpenses: StateFlow<List<Expense>> = _currentMonth
        .flatMapLatest { month -> repository.getExpensesForMonth(month) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val _rawIncomes: StateFlow<List<Income>> = _currentMonth
        .flatMapLatest { month -> repository.getIncomesForMonth(month) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // --- ABA 1 & ABA 3 INTELLIGENCE FLOWS (UNFILTERED COMPETENCE DATA) ---
    val executiveSummary: StateFlow<MonthExecutiveSummary> = combine(
        _currentMonth,
        allExpenses,
        allIncomes,
        budgets,
        forecastRules
    ) { month, exps, incs, bdgs, rules ->
        FinancialAnalyticsEngine.buildExecutiveSummary(
            selectedMonth = month,
            allExpenses = exps,
            allIncomes = incs,
            budgets = bdgs,
            rules = rules
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            MonthExecutiveSummary("", 0L, 0L, 0L, 0L, 0L, 0L, null, 80, 0L, 0L, 0L)
        )

    /**
     * Suspende até o resumo do mês refletir o que está no banco. A tela de abertura usa isto
     * para só sair quando há números reais, sem piscar "R$ 0,00".
     */
    suspend fun awaitInitialData() {
        val exps = repository.allExpenses.first()
        val incs = repository.allIncomes.first()
        executiveSummary.first { current ->
            val month = _currentMonth.value
            if (current.yearMonth != month) return@first false
            val expected = withContext(Dispatchers.Default) {
                FinancialAnalyticsEngine.buildExecutiveSummary(month, exps, incs, emptyList(), forecastRules.value)
            }
            current.incomeCents == expected.incomeCents && current.expenseCents == expected.expenseCents
        }
    }

    val categoryBreakdown: StateFlow<List<CategoryBreakdownItem>> = combine(
        _currentMonth,
        allExpenses,
        categories,
        budgets
    ) { month, exps, cats, bdgs ->
        FinancialAnalyticsEngine.buildCategoryBreakdown(
            selectedMonth = month,
            allExpenses = exps,
            categories = cats,
            budgets = bdgs,
            resolveEmoji = { resolveCategoryEmoji(it) }
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val monthlyEvolution6m: StateFlow<List<MonthlyTrendPoint>> = combine(
        _currentMonth,
        allExpenses,
        allIncomes
    ) { month, exps, incs ->
        if (month.isBlank()) emptyList()
        else FinancialAnalyticsEngine.buildMonthlyEvolution(month, 6, exps, incs)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val monthlyEvolution12m: StateFlow<List<MonthlyTrendPoint>> = combine(
        _currentMonth,
        allExpenses,
        allIncomes
    ) { month, exps, incs ->
        if (month.isBlank()) emptyList()
        else FinancialAnalyticsEngine.buildMonthlyEvolution(month, 12, exps, incs)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val futureProjections6m: StateFlow<List<FutureMonthProjection>> = combine(
        _currentMonth,
        allExpenses,
        allIncomes,
        forecastRules
    ) { month, exps, incs, rules ->
        if (month.isBlank()) emptyList()
        else FinancialAnalyticsEngine.buildFutureProjections(
            fromMonth = month,
            horizonMonths = 6,
            allExpenses = exps,
            allIncomes = incs,
            rules = rules
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val futureProjections12m: StateFlow<List<FutureMonthProjection>> = combine(
        _currentMonth,
        allExpenses,
        allIncomes,
        forecastRules
    ) { month, exps, incs, rules ->
        if (month.isBlank()) emptyList()
        else FinancialAnalyticsEngine.buildFutureProjections(
            fromMonth = month,
            horizonMonths = 12,
            allExpenses = exps,
            allIncomes = incs,
            rules = rules
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val upcomingCommitments: StateFlow<List<UpcomingCommitmentItem>> = combine(
        _currentMonth,
        allExpenses,
        creditCards,
        activeRemindersByKey
    ) { month, exps, cards, rems ->
        if (month.isBlank()) emptyList()
        else FinancialAnalyticsEngine.buildUpcomingCommitments(month, exps, cards, rems)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val creditCardUsageOverview: StateFlow<List<CreditCardUsageItem>> = combine(
        _currentMonth,
        creditCards,
        allExpenses
    ) { month, cards, exps ->
        FinancialAnalyticsEngine.buildCreditCardUsageOverview(month, cards, exps)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val automaticInsights: StateFlow<List<FinancialInsight>> = combine(
        combine(executiveSummary, categoryBreakdown, creditCardUsageOverview) { s, b, cards -> Triple(s, b, cards) },
        allExpenses,
        _currentMonth,
        _valuesHidden
    ) { core, exps, month, hidden ->
        FinancialAnalyticsEngine.generateRuleBasedInsights(
            summary = core.first,
            breakdown = core.second,
            allExpenses = exps,
            selectedMonth = month,
            valuesHidden = hidden,
            creditCardUsage = core.third
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val latestMonthTransactions: StateFlow<List<UnifiedTransactionItem>> = combine(
        _rawExpenses,
        _rawIncomes
    ) { exps, incs ->
        (exps.map { UnifiedTransactionItem.ExpenseEntry(it) } +
            incs.map { UnifiedTransactionItem.IncomeEntry(it) })
            .sortedByDescending { it.timestampMillis }
            .take(6)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // --- FILTERED FLOWS (ABA 2 — MOVIMENTAÇÕES) ---
    data class ExpenseFilterState(
        val typeFilter: TransactionTypeFilter,
        val search: String,
        val sort: String,
        val methods: Set<String>,
        val cats: Set<Long>,
        val min: Double?,
        val max: Double?,
        val creditCardId: Long?,
        val startMillis: Long?,
        val endMillis: Long?,
        val onlyInstallments: Boolean,
        val onlyRecurring: Boolean,
        val onlySplit: Boolean,
        val allHistory: Boolean,
        val classification: FixedClassificationFilter = FixedClassificationFilter.ALL
    )

    private val filtersFlow: Flow<ExpenseFilterState> = combine(
        combine(_transactionTypeFilter, _searchQuery, _sortOption) { t, s, sort -> Triple(t, s, sort) },
        combine(_selectedPaymentMethods, _selectedCategories, _selectedCreditCardId) { m, c, card -> Triple(m, c, card) },
        combine(_minAmount, _maxAmount) { min, max -> min to max },
        combine(_periodStartMillis, _periodEndMillis) { start, end -> start to end },
        combine(_onlyInstallments, _onlyRecurring, _onlySplit, _allHistoryMode, _fixedClassificationFilter) { inst, rec, split, hist, classif ->
            listOf(inst, rec, split, hist, classif)
        }
    ) { p1, p2, p3, p4, flags ->
        ExpenseFilterState(
            typeFilter = p1.first,
            search = p1.second,
            sort = p1.third,
            methods = p2.first,
            cats = p2.second,
            creditCardId = p2.third,
            min = p3.first,
            max = p3.second,
            startMillis = p4.first,
            endMillis = p4.second,
            onlyInstallments = flags[0] as Boolean,
            onlyRecurring = flags[1] as Boolean,
            onlySplit = flags[2] as Boolean,
            allHistory = flags[3] as Boolean,
            classification = flags[4] as FixedClassificationFilter
        )
    }

    val filteredExpenses: StateFlow<List<Expense>> = combine(
        allExpenses,
        _currentMonth,
        filtersFlow,
        splitParticipantsByExpenseId
    ) { allExps, selectedMonth, filters, splitMap ->
        val hasCustomRange = filters.startMillis != null || filters.endMillis != null
        var result = if (filters.allHistory || hasCustomRange) {
            allExps
        } else {
            allExps.filter { it.month == selectedMonth }
        }

        if (filters.startMillis != null) {
            val start = PtBrDateUtils.startOfDayMillis(filters.startMillis)
            result = result.filter { it.date >= start }
        }
        if (filters.endMillis != null) {
            val end = PtBrDateUtils.endOfDayMillis(filters.endMillis)
            result = result.filter { it.date <= end }
        }
        if (filters.search.isNotBlank()) {
            result = result.filter { exp ->
                exp.description.contains(filters.search, ignoreCase = true) ||
                    (exp.invoiceName?.contains(filters.search, ignoreCase = true) == true) ||
                    (exp.notes?.contains(filters.search, ignoreCase = true) == true) ||
                    (exp.splitWithPerson?.contains(filters.search, ignoreCase = true) == true) ||
                    (exp.paidByName?.contains(filters.search, ignoreCase = true) == true) ||
                    (splitMap[exp.id]?.any { p -> p.participantName.contains(filters.search, ignoreCase = true) } == true)
            }
        }
        if (filters.methods.isNotEmpty()) {
            result = result.filter { exp ->
                filters.methods.any { filterCode ->
                    PaymentMethodMatcher.matches(exp.paymentMethod, filterCode)
                }
            }
        }
        if (filters.cats.isNotEmpty()) {
            result = result.filter { filters.cats.contains(it.categoryId) }
        }
        if (filters.min != null) {
            result = result.filter { it.amount >= filters.min }
        }
        if (filters.max != null) {
            result = result.filter { it.amount <= filters.max }
        }
        if (filters.creditCardId != null) {
            result = result.filter { it.creditCardId == filters.creditCardId }
        }
        if (filters.onlyInstallments) {
            result = result.filter { it.isInstallment }
        }
        if (filters.onlyRecurring) {
            result = result.filter { it.isRecurring }
        }
        if (filters.onlySplit) {
            result = result.filter { exp ->
                !exp.splitWithPerson.isNullOrBlank() ||
                    exp.paymentMethod == "poli" ||
                    exp.paymentMethod == "mainha" ||
                    !splitMap[exp.id].isNullOrEmpty()
            }
        }

        when (filters.classification) {
            FixedClassificationFilter.ONLY_NON_FIXED -> result = result.filter { !it.isFixedOrRecurringCommitment }
            FixedClassificationFilter.ONLY_FIXED -> result = result.filter { it.isFixedOrRecurringCommitment }
            FixedClassificationFilter.ALL -> { /* Sem restrição */ }
        }

        when (filters.sort) {
            "DATE_ASC" -> result.sortedWith(compareBy<Expense> { it.originalDate }.thenBy { it.id })
            "AZ" -> result.sortedWith(compareBy<Expense> { it.description.lowercase() }.thenByDescending { it.originalDate })
            "ZA" -> result.sortedWith(compareByDescending<Expense> { it.description.lowercase() }.thenByDescending { it.originalDate })
            "AMOUNT_DESC" -> result.sortedByDescending { it.effectiveCents }
            else -> result.sortedWith(compareByDescending<Expense> { it.originalDate }.thenByDescending { it.id })
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredIncomes: StateFlow<List<Income>> = combine(
        allIncomes,
        _currentMonth,
        filtersFlow,
        _searchQueryIncomes
    ) { allIncs, selectedMonth, filters, legacyIncomeSearch ->
        if (filters.classification == FixedClassificationFilter.ONLY_FIXED) {
            return@combine emptyList()
        }

        val hasCustomRange = filters.startMillis != null || filters.endMillis != null
        var result = if (filters.allHistory || hasCustomRange) {
            allIncs
        } else {
            allIncs.filter { it.month == selectedMonth }
        }

        if (filters.startMillis != null) {
            val start = PtBrDateUtils.startOfDayMillis(filters.startMillis)
            result = result.filter { it.date >= start }
        }
        if (filters.endMillis != null) {
            val end = PtBrDateUtils.endOfDayMillis(filters.endMillis)
            result = result.filter { it.date <= end }
        }
        val activeSearch = filters.search.ifBlank { legacyIncomeSearch }
        if (activeSearch.isNotBlank()) {
            result = result.filter {
                it.description.contains(activeSearch, ignoreCase = true) ||
                    (it.notes?.contains(activeSearch, ignoreCase = true) == true)
            }
        }
        if (filters.onlyRecurring) {
            result = result.filter { it.isRecurring }
        }
        if (filters.onlyInstallments || filters.onlySplit || filters.methods.isNotEmpty() || filters.creditCardId != null) {
            if (filters.typeFilter == TransactionTypeFilter.ALL) {
                result = emptyList()
            }
        }
        if (filters.cats.isNotEmpty()) {
            result = result.filter { inc -> inc.categoryId != null && filters.cats.contains(inc.categoryId) }
        }
        if (filters.min != null) result = result.filter { it.amount >= filters.min }
        if (filters.max != null) result = result.filter { it.amount <= filters.max }

        result.sortedWith(compareByDescending<Income> { it.date }.thenByDescending { it.id })
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val unifiedTransactions: StateFlow<List<UnifiedTransactionItem>> = combine(
        filteredExpenses,
        filteredIncomes,
        filtersFlow
    ) { exps, incs, filters ->
        val combined = when (filters.typeFilter) {
            TransactionTypeFilter.EXPENSES -> exps.map { UnifiedTransactionItem.ExpenseEntry(it) }
            TransactionTypeFilter.INCOMES -> incs.map { UnifiedTransactionItem.IncomeEntry(it) }
            TransactionTypeFilter.ALL -> {
                exps.map { UnifiedTransactionItem.ExpenseEntry(it) } +
                    incs.map { UnifiedTransactionItem.IncomeEntry(it) }
            }
        }
        when (filters.sort) {
            "DATE_ASC" -> combined.sortedWith(compareBy<UnifiedTransactionItem> { it.acquisitionDateMillis }.thenBy { it.stableKey })
            "AZ" -> combined.sortedBy { it.description.lowercase() }
            "ZA" -> combined.sortedByDescending { it.description.lowercase() }
            "AMOUNT_DESC" -> combined.sortedByDescending { it.amountCents }
            else -> combined.sortedWith(compareByDescending<UnifiedTransactionItem> { it.acquisitionDateMillis }.thenByDescending { it.stableKey })
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Configuration panels flows
    private val _masterRecurringExpenses = MutableStateFlow<List<Expense>>(emptyList())
    val masterRecurringExpenses: StateFlow<List<Expense>> = _masterRecurringExpenses.asStateFlow()

    private val _masterRecurringIncomes = MutableStateFlow<List<Income>>(emptyList())
    val masterRecurringIncomes: StateFlow<List<Income>> = _masterRecurringIncomes.asStateFlow()

    private val _groupedInstallments = MutableStateFlow<List<Pair<Expense, List<Expense>>>>(emptyList())
    val groupedInstallments: StateFlow<List<Pair<Expense, List<Expense>>>> = _groupedInstallments.asStateFlow()

    init {
        prefs.edit()
            .remove("supabase_sync_enabled")
            .remove("custom_supabase_url")
            .remove("custom_supabase_anon_key")
            .remove("supabase_user_email")
            .remove("supabase_access_token")
            .apply()

        GoogleDriveBackupState.syncFromPrefs(context)
        DriveBackupScheduler.syncPeriodicSchedule(context)

        val today = Calendar.getInstance()
        val defaultMonth = String.format(Locale.US, "%04d-%02d", today.get(Calendar.YEAR), today.get(Calendar.MONTH) + 1)
        val loadedMonth = prefs.getString("current_month", defaultMonth) ?: defaultMonth
        _currentMonth.value = loadedMonth

        viewModelScope.launch {
            try {
                launch(Dispatchers.IO) {
                    ReportExporter.cleanupStaleExportCache(context)
                }

                launch(Dispatchers.IO) {
                    reconcileNubankQueueWithRoom()
                }

                withContext(Dispatchers.IO) {
                    LegacySyncPrefsMigrator.migrateIfNeeded(context, database)
                }

                apiCallWithRetry {
                    repository.prepopulateCategories(context)
                }

                try {
                    val userConfiguredDefaultCard = prefs.getBoolean("default_card_user_configured", false)
                    if (!userConfiguredDefaultCard && _defaultCreditCardId.value == null) {
                        val initialCard = repository.allCreditCards.first().firstOrNull()
                        if (initialCard != null) {
                            _defaultCreditCardId.value = initialCard.id
                            prefs.edit()
                                .putLong("default_credit_card_id", initialCard.id)
                                .putBoolean("default_card_user_configured", true)
                                .apply()
                        }
                    }
                } catch (e: Exception) {
                    Log.e("FinanceViewModel", "Error initializing default credit card", e)
                }

                loadMonthData(loadedMonth)
                loadConfigurationPanels()
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error initializing ViewModel data flows", t)
            }
        }
    }

    private suspend fun <T> apiCallWithRetry(
        maxAttempts: Int = 3,
        initialDelayMs: Long = 1000L,
        factor: Double = 2.0,
        block: suspend () -> T
    ): T {
        var currentDelay = initialDelayMs
        var lastException: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                return block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastException = e
                if (attempt < maxAttempts) {
                    delay(currentDelay)
                    currentDelay = (currentDelay * factor).toLong()
                }
            }
        }
        throw lastException ?: RuntimeException("Operation failed after $maxAttempts attempts")
    }

    private fun loadMonthData(month: String) {
        viewModelScope.launch {
            try {
                apiCallWithRetry {
                    repository.spawnRecurringsForMonth(month)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Failed to spawn recurring expenses/incomes for $month", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.loadMonthData", t)
            }
        }
    }

    private suspend fun refreshConfigurationPanelsNow() {
        val (inactiveExp, inactiveInc) = repository.getInactiveRecurringMasterUuids()
        _masterRecurringExpenses.value = repository.getAllMasterRecurringExpenses()
        _masterRecurringIncomes.value = repository.getAllMasterRecurringIncomes()
        _recurringExpenseRules.value = repository.getAllRecurringExpenseRules()
        _recurringIncomeRules.value = repository.getAllRecurringIncomeRules()
        forecastRules.value = RecurrenceForecastRules(
            inactiveExp, inactiveInc, _recurringExpenseRules.value + _recurringIncomeRules.value
        )
        _groupedInstallments.value = repository.getGroupedInstallments()
    }

    fun loadConfigurationPanels() {
        viewModelScope.launch {
            try {
                refreshConfigurationPanelsNow()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Failed loading configuration panels", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.loadConfigurationPanels", t)
            }
        }
    }

    fun changeMonth(increment: Int) {
        val next = PtBrDateUtils.shiftYearMonth(_currentMonth.value, increment)
        setMonth(next)
    }

    fun setMonth(month: String) {
        _currentMonth.value = month
        prefs.edit().putString("current_month", month).apply()
        loadMonthData(month)
    }

    fun jumpToCurrentMonth() {
        setMonth(PtBrDateUtils.currentYearMonth())
    }

    // --- FILTER ACTIONS ---
    fun setTransactionTypeFilter(filter: TransactionTypeFilter) {
        _transactionTypeFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSearchQueryIncomes(query: String) {
        _searchQueryIncomes.value = query
    }

    fun setSortOption(option: String) {
        _sortOption.value = option
    }

    fun togglePaymentMethodFilter(method: String) {
        val currentSet = _selectedPaymentMethods.value.toMutableSet()
        if (!currentSet.remove(method)) currentSet.add(method)
        _selectedPaymentMethods.value = currentSet
    }

    fun clearPaymentMethodFilter() {
        _selectedPaymentMethods.value = emptySet()
    }

    fun toggleCategoryFilter(catId: Long) {
        val currentSet = _selectedCategories.value.toMutableSet()
        if (!currentSet.remove(catId)) currentSet.add(catId)
        _selectedCategories.value = currentSet
    }

    fun toggleCreditCardFilter(cardId: Long) {
        _selectedCreditCardId.value = if (_selectedCreditCardId.value == cardId) null else cardId
    }

    fun openCategoryTransactions(categoryId: Long) {
        resetFilters()
        _transactionTypeFilter.value = TransactionTypeFilter.EXPENSES
        _selectedCategories.value = setOf(categoryId)
    }

    fun openCardTransactions(cardId: Long) {
        resetFilters()
        _transactionTypeFilter.value = TransactionTypeFilter.EXPENSES
        _selectedPaymentMethods.value = setOf("credit_card")
        _selectedCreditCardId.value = cardId
    }

    fun setAmountRange(min: Double?, max: Double?) {
        _minAmount.value = min
        _maxAmount.value = max
    }

    fun setPeriodRange(startMillis: Long?, endMillis: Long?) {
        _periodStartMillis.value = startMillis
        _periodEndMillis.value = endMillis
    }

    fun toggleOnlyInstallments() {
        _onlyInstallments.value = !_onlyInstallments.value
    }

    fun toggleOnlyRecurring() {
        _onlyRecurring.value = !_onlyRecurring.value
    }

    fun toggleOnlySplit() {
        _onlySplit.value = !_onlySplit.value
    }

    fun setAllHistoryMode(enabled: Boolean) {
        _allHistoryMode.value = enabled
        if (enabled) {
            _selectedPeriodPreset.value = PeriodPreset.ALL_HISTORY
            _periodStartMillis.value = null
            _periodEndMillis.value = null
        } else {
            _selectedPeriodPreset.value = PeriodPreset.THIS_MONTH
        }
    }

    fun setFixedClassificationFilter(filter: FixedClassificationFilter) {
        _fixedClassificationFilter.value = filter
    }

    fun setPeriodPreset(preset: PeriodPreset) {
        _selectedPeriodPreset.value = preset
        when (preset) {
            PeriodPreset.THIS_MONTH -> {
                _allHistoryMode.value = false
                _periodStartMillis.value = null
                _periodEndMillis.value = null
            }
            PeriodPreset.TODAY -> {
                _allHistoryMode.value = false
                val now = System.currentTimeMillis()
                _periodStartMillis.value = PtBrDateUtils.startOfDayMillis(now)
                _periodEndMillis.value = PtBrDateUtils.endOfDayMillis(now)
            }
            PeriodPreset.LAST_7_DAYS -> {
                _allHistoryMode.value = false
                val now = System.currentTimeMillis()
                val cal = Calendar.getInstance().apply {
                    timeInMillis = now
                    add(Calendar.DAY_OF_YEAR, -6)
                }
                _periodStartMillis.value = PtBrDateUtils.startOfDayMillis(cal.timeInMillis)
                _periodEndMillis.value = PtBrDateUtils.endOfDayMillis(now)
            }
            PeriodPreset.LAST_30_DAYS -> {
                _allHistoryMode.value = false
                val now = System.currentTimeMillis()
                val cal = Calendar.getInstance().apply {
                    timeInMillis = now
                    add(Calendar.DAY_OF_YEAR, -29)
                }
                _periodStartMillis.value = PtBrDateUtils.startOfDayMillis(cal.timeInMillis)
                _periodEndMillis.value = PtBrDateUtils.endOfDayMillis(now)
            }
            PeriodPreset.PREVIOUS_MONTH -> {
                _allHistoryMode.value = false
                val cal = Calendar.getInstance().apply {
                    add(Calendar.MONTH, -1)
                    set(Calendar.DAY_OF_MONTH, 1)
                }
                val start = PtBrDateUtils.startOfDayMillis(cal.timeInMillis)
                cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
                val end = PtBrDateUtils.endOfDayMillis(cal.timeInMillis)
                _periodStartMillis.value = start
                _periodEndMillis.value = end
            }
            PeriodPreset.ALL_HISTORY -> {
                _allHistoryMode.value = true
                _periodStartMillis.value = null
                _periodEndMillis.value = null
            }
            PeriodPreset.CUSTOM -> {
                _allHistoryMode.value = false
            }
        }
    }

    fun resetFilters() {
        _selectedPaymentMethods.value = emptySet()
        _selectedCategories.value = emptySet()
        _minAmount.value = null
        _maxAmount.value = null
        _searchQuery.value = ""
        _searchQueryIncomes.value = ""
        _selectedCreditCardId.value = null
        _periodStartMillis.value = null
        _periodEndMillis.value = null
        _onlyInstallments.value = false
        _onlyRecurring.value = false
        _onlySplit.value = false
        _allHistoryMode.value = false
        _fixedClassificationFilter.value = FixedClassificationFilter.ALL
        _selectedPeriodPreset.value = PeriodPreset.THIS_MONTH
        _transactionTypeFilter.value = TransactionTypeFilter.ALL
    }

    suspend fun addExpenseCentsSecure(
        description: String,
        invoiceName: String?,
        amountCents: Long,
        categoryId: Long,
        paymentMethod: String,
        date: Long,
        isRecurring: Boolean,
        isInstallment: Boolean,
        totalInstallments: Int?,
        hasReminder: Boolean = false,
        reminderDay: Int = 1,
        reminderHour: Int = 9,
        reminderMinute: Int = 0,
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
    ): Result<Long> {
        return try {
            val newId = repository.insertExpenseDirectCents(
                description = description,
                invoiceName = invoiceName,
                amountCents = amountCents,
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
                splitParticipants = splitParticipants,
                originId = originId
            )
            if (hasReminder) {
                repository.saveReminder(newId, reminderDay, reminderHour, reminderMinute)
                com.example.syncReminderScheduleForKey(context, newId, showToast = true)
            }
            val activeMonth = _currentMonth.value
            if (activeMonth.isNotBlank()) {
                repository.spawnRecurringsForMonth(activeMonth)
            }
            loadConfigurationPanels()
            notifyLocalDataChanged()
            Result.success(newId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e("FinanceViewModel", "Error adding expense in cents", e)
            Result.failure(e)
        }
    }

    // --- TRANSACTIONS WRITE OPERATIONS ---
    fun addExpenseCents(
        description: String,
        invoiceName: String?,
        amountCents: Long,
        categoryId: Long,
        paymentMethod: String,
        date: Long,
        isRecurring: Boolean,
        isInstallment: Boolean,
        totalInstallments: Int?,
        hasReminder: Boolean = false,
        reminderDay: Int = 1,
        reminderHour: Int = 9,
        reminderMinute: Int = 0,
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
    ) {
        viewModelScope.launch {
            addExpenseCentsSecure(
                description = description,
                invoiceName = invoiceName,
                amountCents = amountCents,
                categoryId = categoryId,
                paymentMethod = paymentMethod,
                date = date,
                isRecurring = isRecurring,
                isInstallment = isInstallment,
                totalInstallments = totalInstallments,
                hasReminder = hasReminder,
                reminderDay = reminderDay,
                reminderHour = reminderHour,
                reminderMinute = reminderMinute,
                creditCardId = creditCardId,
                creditCardName = creditCardName,
                notes = notes,
                isFixed = isFixed,
                recurrenceFrequency = recurrenceFrequency,
                splitWithPerson = splitWithPerson,
                splitSharePercent = splitSharePercent,
                installmentTotalMode = installmentTotalMode,
                paidByName = paidByName,
                splitParticipants = splitParticipants,
                originId = originId
            )
        }
    }

    fun addExpense(
        description: String,
        invoiceName: String?,
        amount: Double,
        categoryId: Long,
        paymentMethod: String,
        date: Long,
        isRecurring: Boolean,
        isInstallment: Boolean,
        totalInstallments: Int?,
        hasReminder: Boolean = false,
        reminderDay: Int = 1,
        reminderHour: Int = 9,
        reminderMinute: Int = 0,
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
    ) {
        val exactCents = MoneyFormatter.doubleToCents(amount)
        addExpenseCents(
            description = description,
            invoiceName = invoiceName,
            amountCents = exactCents,
            categoryId = categoryId,
            paymentMethod = paymentMethod,
            date = date,
            isRecurring = isRecurring,
            isInstallment = isInstallment,
            totalInstallments = totalInstallments,
            hasReminder = hasReminder,
            reminderDay = reminderDay,
            reminderHour = reminderHour,
            reminderMinute = reminderMinute,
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

    suspend fun updateExpenseSecure(
        expense: Expense,
        expectedToken: ExpectedRevisionToken,
        hasReminder: Boolean,
        reminderDay: Int = 1,
        reminderHour: Int = 9,
        reminderMinute: Int = 0,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE,
        splitParticipants: List<ExpenseSplitParticipant>? = null,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null
    ): UpdateResult<Expense> {
        val res = repository.updateExpenseUnified(
            id = expense.id,
            expectedToken = expectedToken,
            description = expense.description,
            categoryId = expense.categoryId,
            date = expense.date,
            notes = expense.notes,
            invoiceName = expense.invoiceName,
            isRecurring = expense.isRecurring,
            recurrenceFrequency = expense.recurrenceFrequency,
            amountCents = expense.effectiveCents,
            paymentMethod = expense.paymentMethod,
            creditCardId = expense.creditCardId,
            splitParticipants = splitParticipants,
            recurrenceScope = recurrenceScope,
            isFixed = expense.isFixed,
            splitWithPerson = expense.splitWithPerson,
            splitSharePercent = expense.splitSharePercent,
            updateSimpleSplit = true,
            expectedSiblingTokens = expectedSiblingTokens
        )
        if (res is UpdateResult.Success) {
            val canonicalKey = expense.canonicalReminderKey
            if (canonicalKey != expense.id) {
                repository.deleteReminderForExpense(expense.id)
                com.example.cancelAlarm(context, expense.id)
            }
            if (hasReminder) {
                repository.saveReminder(canonicalKey, reminderDay, reminderHour, reminderMinute)
                com.example.syncReminderScheduleForKey(context, canonicalKey, showToast = true)
            } else {
                repository.deleteReminderForExpense(canonicalKey)
                com.example.cancelAlarm(context, canonicalKey)
            }
            val activeMonth = _currentMonth.value
            if (activeMonth.isNotBlank()) {
                repository.spawnRecurringsForMonth(activeMonth)
            }
            loadConfigurationPanels()
            notifyLocalDataChanged()
        }
        return res
    }

    suspend fun convertExpenseToInstallmentsSecure(
        expense: Expense,
        expectedToken: ExpectedRevisionToken,
        totalInstallments: Int,
        installmentTotalMode: Boolean,
        hasReminder: Boolean,
        reminderDay: Int = 1,
        reminderHour: Int = 9,
        reminderMinute: Int = 0,
        splitParticipants: List<ExpenseSplitParticipant>? = null
    ): UpdateResult<Expense> {
        val res = repository.convertExpenseToInstallmentsSecure(
            id = expense.id,
            expectedToken = expectedToken,
            description = expense.description,
            categoryId = expense.categoryId,
            date = expense.date,
            notes = expense.notes,
            invoiceName = expense.invoiceName,
            amountCents = expense.effectiveCents,
            paymentMethod = expense.paymentMethod,
            creditCardId = expense.creditCardId,
            totalInstallments = totalInstallments,
            installmentTotalMode = installmentTotalMode,
            splitParticipants = splitParticipants,
            splitWithPerson = expense.splitWithPerson,
            splitSharePercent = expense.splitSharePercent,
            updateSimpleSplit = true
        )
        if (res is UpdateResult.Success) {
            val canonicalKey = res.data.canonicalReminderKey
            if (hasReminder) {
                repository.saveReminder(canonicalKey, reminderDay, reminderHour, reminderMinute)
                com.example.syncReminderScheduleForKey(context, canonicalKey, showToast = true)
            } else {
                repository.deleteReminderForExpense(canonicalKey)
                com.example.cancelAlarm(context, canonicalKey)
            }
            val activeMonth = _currentMonth.value
            if (activeMonth.isNotBlank()) {
                repository.spawnRecurringsForMonth(activeMonth)
            }
            loadConfigurationPanels()
            notifyLocalDataChanged()
        }
        return res
    }

    fun updateExpense(
        expense: Expense,
        expectedToken: ExpectedRevisionToken,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE,
        splitParticipants: List<ExpenseSplitParticipant>? = null,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null,
        onResult: ((UpdateResult<Expense>) -> Unit)? = null
    ) {
        updateExpenseWithReminder(
            expense = expense,
            expectedToken = expectedToken,
            hasReminder = false,
            recurrenceScope = recurrenceScope,
            splitParticipants = splitParticipants,
            expectedSiblingTokens = expectedSiblingTokens,
            onResult = onResult
        )
    }

    fun updateExpenseWithReminder(
        expense: Expense,
        expectedToken: ExpectedRevisionToken,
        hasReminder: Boolean,
        reminderDay: Int = 1,
        reminderHour: Int = 9,
        reminderMinute: Int = 0,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE,
        splitParticipants: List<ExpenseSplitParticipant>? = null,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null,
        onResult: ((UpdateResult<Expense>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val res = updateExpenseSecure(
                    expense = expense,
                    expectedToken = expectedToken,
                    hasReminder = hasReminder,
                    reminderDay = reminderDay,
                    reminderHour = reminderHour,
                    reminderMinute = reminderMinute,
                    recurrenceScope = recurrenceScope,
                    splitParticipants = splitParticipants,
                    expectedSiblingTokens = expectedSiblingTokens
                )
                onResult?.invoke(res)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Error updating expense with reminder", e)
            }
        }
    }

    suspend fun getSplitParticipantsForExpense(expenseId: Long): List<ExpenseSplitParticipant> {
        return repository.getSplitParticipantsForExpenseOnce(expenseId)
    }

    fun setSplitParticipantSettled(participantId: Long, settled: Boolean) {
        viewModelScope.launch {
            try {
                repository.setSplitParticipantSettled(participantId, settled)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error updating split participant settlement", e)
            }
        }
    }

    fun deleteExpense(id: Long) {
        viewModelScope.launch {
            try {
                val outcome = repository.deleteExpenseWithReminderCleanup(id)
                outcome.cancelledReminderKeys.forEach { key ->
                    com.example.cancelAlarm(context, key)
                }
                if (outcome.rescheduledReminderKey != null) {
                    com.example.syncReminderScheduleForKey(
                        context = context,
                        reminderKey = outcome.rescheduledReminderKey,
                        showToast = false
                    )
                }
                loadMonthData(_currentMonth.value)
                loadConfigurationPanels()
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting expense", e)
            }
        }
    }

    fun deleteFullInstallmentPlan(masterId: Long) {
        viewModelScope.launch {
            try {
                val deletedIds = repository.deleteFullInstallments(masterId)
                (deletedIds + masterId).distinct().forEach { expId ->
                    com.example.cancelAlarm(context, expId)
                }
                loadMonthData(_currentMonth.value)
                loadConfigurationPanels()
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting installment plan", e)
            }
        }
    }

    suspend fun addIncomeCentsSecure(
        description: String,
        amountCents: Long,
        date: Long,
        category: String,
        frequency: String,
        isRecurring: Boolean,
        notes: String?,
        categoryId: Long? = null,
        originId: String? = null
    ): Result<Long> {
        return try {
            val newId = repository.insertIncomeDirectCents(
                description = description,
                amountCents = amountCents,
                date = date,
                category = category,
                frequency = frequency,
                isRecurring = isRecurring,
                notes = notes,
                categoryId = categoryId,
                originId = originId
            )
            val activeMonth = _currentMonth.value
            if (activeMonth.isNotBlank()) {
                repository.spawnRecurringsForMonth(activeMonth)
            }
            loadConfigurationPanels()
            notifyLocalDataChanged()
            Result.success(newId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e("FinanceViewModel", "Error adding income in cents", e)
            Result.failure(e)
        }
    }

    // --- INCOMES WRITE OPERATIONS ---
    fun addIncomeCents(
        description: String,
        amountCents: Long,
        date: Long,
        category: String,
        frequency: String,
        isRecurring: Boolean,
        notes: String?,
        categoryId: Long? = null,
        originId: String? = null
    ) {
        viewModelScope.launch {
            addIncomeCentsSecure(
                description = description,
                amountCents = amountCents,
                date = date,
                category = category,
                frequency = frequency,
                isRecurring = isRecurring,
                notes = notes,
                categoryId = categoryId,
                originId = originId
            )
        }
    }

    fun addIncome(
        description: String,
        amount: Double,
        date: Long,
        category: String,
        frequency: String,
        isRecurring: Boolean,
        notes: String?,
        categoryId: Long? = null
    ) {
        val exactCents = MoneyFormatter.doubleToCents(amount)
        addIncomeCents(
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

    suspend fun updateIncomeSecure(
        income: Income,
        expectedToken: ExpectedRevisionToken,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null
    ): UpdateResult<Income> {
        val res = repository.updateIncomeUnified(
            id = income.id,
            expectedToken = expectedToken,
            description = income.description,
            categoryId = income.categoryId,
            category = income.category,
            date = income.date,
            notes = income.notes,
            isRecurring = income.isRecurring,
            frequency = income.frequency,
            amountCents = income.effectiveCents,
            recurrenceScope = recurrenceScope,
            expectedSiblingTokens = expectedSiblingTokens
        )
        if (res is UpdateResult.Success) {
            val activeMonth = _currentMonth.value
            if (activeMonth.isNotBlank()) {
                repository.spawnRecurringsForMonth(activeMonth)
            }
            loadConfigurationPanels()
            notifyLocalDataChanged()
        }
        return res
    }

    fun updateIncome(
        income: Income,
        expectedToken: ExpectedRevisionToken,
        recurrenceScope: RecurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE,
        expectedSiblingTokens: Map<Long, ExpectedRevisionToken>? = null,
        onResult: ((UpdateResult<Income>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val res = updateIncomeSecure(
                    income = income,
                    expectedToken = expectedToken,
                    recurrenceScope = recurrenceScope,
                    expectedSiblingTokens = expectedSiblingTokens
                )
                onResult?.invoke(res)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Error updating income", e)
            }
        }
    }

    fun deleteIncome(id: Long) {
        viewModelScope.launch {
            try {
                repository.deleteIncomeFull(id)
                loadMonthData(_currentMonth.value)
                loadConfigurationPanels()
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting income", e)
            }
        }
    }

    // --- GESTÃO DE REGRAS RECORRENTES (LOTE 0.4.8) ---

    suspend fun pauseRecurringRuleSecure(
        rule: RecurringRuleOverview,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> {
        val res = when (rule.kind) {
            RecurringRuleKind.EXPENSE -> repository.pauseRecurringExpenseRule(
                masterId = rule.masterId,
                expectedToken = rule.expectedMasterToken,
                referenceNowMillis = referenceNowMillis
            )
            RecurringRuleKind.INCOME -> repository.pauseRecurringIncomeRule(
                masterId = rule.masterId,
                expectedToken = rule.expectedMasterToken,
                referenceNowMillis = referenceNowMillis
            )
        }
        refreshConfigurationPanelsNow()
        if (res is UpdateResult.Success) {
            notifyLocalDataChanged()
        }
        return res
    }

    suspend fun resumeRecurringRuleSecure(
        rule: RecurringRuleOverview,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> {
        val res = when (rule.kind) {
            RecurringRuleKind.EXPENSE -> repository.resumeRecurringExpenseRule(
                masterId = rule.masterId,
                expectedToken = rule.expectedMasterToken,
                referenceNowMillis = referenceNowMillis
            )
            RecurringRuleKind.INCOME -> repository.resumeRecurringIncomeRule(
                masterId = rule.masterId,
                expectedToken = rule.expectedMasterToken,
                referenceNowMillis = referenceNowMillis
            )
        }
        if (res is UpdateResult.Success) {
            val activeMonth = _currentMonth.value
            if (activeMonth.isNotBlank()) {
                repository.spawnRecurringsForMonth(activeMonth)
            }
            refreshConfigurationPanelsNow()
            notifyLocalDataChanged()
        } else {
            refreshConfigurationPanelsNow()
        }
        return res
    }

    suspend fun deleteRecurringRuleSecure(
        rule: RecurringRuleOverview,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): UpdateResult<RecurringRuleOverview> {
        val res = when (rule.kind) {
            RecurringRuleKind.EXPENSE -> repository.deleteRecurringExpenseRule(
                masterId = rule.masterId,
                expectedToken = rule.expectedMasterToken,
                referenceNowMillis = referenceNowMillis
            )
            RecurringRuleKind.INCOME -> repository.deleteRecurringIncomeRule(
                masterId = rule.masterId,
                expectedToken = rule.expectedMasterToken,
                referenceNowMillis = referenceNowMillis
            )
        }
        refreshConfigurationPanelsNow()
        if (res is UpdateResult.Success) {
            notifyLocalDataChanged()
        }
        return res
    }

    fun pauseRecurringRule(
        rule: RecurringRuleOverview,
        onResult: ((UpdateResult<RecurringRuleOverview>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val res = pauseRecurringRuleSecure(rule)
                onResult?.invoke(res)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Error pausing recurring rule", e)
            }
        }
    }

    fun resumeRecurringRule(
        rule: RecurringRuleOverview,
        onResult: ((UpdateResult<RecurringRuleOverview>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val res = resumeRecurringRuleSecure(rule)
                onResult?.invoke(res)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Error resuming recurring rule", e)
            }
        }
    }

    fun deleteRecurringRule(
        rule: RecurringRuleOverview,
        onResult: ((UpdateResult<RecurringRuleOverview>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                val res = deleteRecurringRuleSecure(rule)
                onResult?.invoke(res)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Error deleting recurring rule", e)
            }
        }
    }

    // --- BUDGETS, GOALS & PAYMENT METHODS ---
    fun saveBudget(yearMonth: String, categoryId: Long?, limitCents: Long, alertThresholdPercent: Int = 80) {
        viewModelScope.launch {
            try {
                repository.saveBudget(yearMonth, categoryId, limitCents, alertThresholdPercent)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error saving budget", e)
            }
        }
    }

    fun deleteBudget(id: Long) {
        viewModelScope.launch {
            try {
                repository.deleteBudget(id)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting budget", e)
            }
        }
    }

    fun saveFinancialGoal(goal: FinancialGoal) {
        viewModelScope.launch {
            try {
                repository.saveFinancialGoal(goal)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error saving goal", e)
            }
        }
    }

    fun contributeToGoal(
        goalId: Long,
        deltaCents: Long,
        notes: String? = null
    ) {
        addGoalContribution(
            goalId = goalId,
            amountCents = deltaCents,
            timestampMillis = System.currentTimeMillis(),
            notes = notes
        )
    }

    fun addGoalContribution(
        goalId: Long,
        amountCents: Long,
        timestampMillis: Long = System.currentTimeMillis(),
        notes: String? = null
    ) {
        viewModelScope.launch {
            try {
                repository.addGoalContribution(
                    goalId = goalId,
                    amountCents = amountCents,
                    timestampMillis = timestampMillis,
                    notes = notes
                )
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error adding goal contribution", e)
            }
        }
    }

    fun updateGoalContribution(contribution: GoalContribution) {
        viewModelScope.launch {
            try {
                repository.updateGoalContribution(contribution)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error updating goal contribution", e)
            }
        }
    }

    fun deleteGoalContribution(contributionId: Long) {
        viewModelScope.launch {
            try {
                repository.deleteGoalContribution(contributionId)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting goal contribution", e)
            }
        }
    }

    fun deleteFinancialGoal(goalId: Long) {
        viewModelScope.launch {
            try {
                repository.deleteFinancialGoal(goalId)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting goal", e)
            }
        }
    }

    fun savePaymentMethodConfig(config: PaymentMethodConfig) {
        viewModelScope.launch {
            try {
                repository.savePaymentMethodConfig(config)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error saving payment method", e)
            }
        }
    }

    fun deletePaymentMethodConfig(id: Long) {
        viewModelScope.launch {
            try {
                repository.deletePaymentMethodConfig(id)
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error deleting payment method", e)
            }
        }
    }

    // --- MAINTENANCE ---
    fun clearMonthSpecificData(month: String) {
        viewModelScope.launch {
            try {
                repository.clearExpensesInMonth(month)
                repository.clearIncomesInMonth(month)
                com.example.syncAllStoredReminders(context)
                loadMonthData(_currentMonth.value)
                loadConfigurationPanels()
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error clearing month specific data", e)
            }
        }
    }

    fun clearAllExpensesAndIncomes() {
        viewModelScope.launch {
            try {
                val existingReminderKeys = database.reminderDao().getAllReminders().first().map { it.expenseId }
                repository.deleteAllExpenses()
                repository.deleteAllIncomes()
                existingReminderKeys.forEach { key -> com.example.cancelAlarm(context, key) }
                loadMonthData(_currentMonth.value)
                loadConfigurationPanels()
                notifyLocalDataChanged()
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error clearing all data", e)
            }
        }
    }

    // --- LOCAL ROOM DATABASE EXPORT / IMPORT (.JSON & .DB + OPTIONAL AES-256 PASSWORD) ---
    fun suggestedBackupFileName(format: BackupFormat, encrypted: Boolean = false): String {
        return backupManager.suggestedFileName(format, encrypted)
    }

    fun exportDatabaseBackup(
        uri: Uri,
        format: BackupFormat,
        password: String? = null,
        onResult: (BackupOperationResult) -> Unit
    ) {
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val res = backupManager.exportToUri(uri, format, password)
                if (res.success) {
                    val stamp = SimpleDateFormat("dd-MM-yyyy 'às' HH:mm", Locale("pt", "BR")).format(Date())
                    val info = "Último backup (${format.extension.uppercase()}): $stamp"
                    prefs.edit().putString("last_local_backup_info", info).apply()
                    _lastBackupSummary.value = info
                }
                onResult(res)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error exporting local backup", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.exportDatabaseBackup", t)
                onResult(BackupOperationResult(false, "Erro ao salvar backup: ${t.localizedMessage ?: "erro inesperado"}"))
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    fun prepareShareableBackup(
        format: BackupFormat,
        password: String? = null,
        onResult: (Uri?, BackupOperationResult) -> Unit
    ) {
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val (shareUri, res) = backupManager.createShareableBackupUri(format, password)
                if (res.success && shareUri != null) {
                    val stamp = SimpleDateFormat("dd-MM-yyyy 'às' HH:mm", Locale("pt", "BR")).format(Date())
                    val info = "Último envio (${format.extension.uppercase()}): $stamp"
                    prefs.edit().putString("last_local_backup_info", info).apply()
                    _lastBackupSummary.value = info
                }
                onResult(shareUri, res)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error preparing shareable backup", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.prepareShareableBackup", t)
                onResult(null, BackupOperationResult(false, "Erro ao preparar envio: ${t.localizedMessage ?: "erro inesperado"}"))
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    fun importDatabaseBackup(
        uri: Uri,
        replaceExisting: Boolean,
        password: String? = null,
        onResult: (BackupOperationResult) -> Unit
    ) {
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val prevReminderKeys = if (replaceExisting) {
                    database.reminderDao().getAllReminders().first().map { it.expenseId }
                } else {
                    emptyList()
                }
                val res = backupManager.importFromUri(uri, replaceExisting, password)
                if (res.requiresConflictResolution && res.pendingMergePlan != null) {
                    pendingMergeFromDrive = false
                    _pendingBackupMergePlan.value = res.pendingMergePlan
                } else if (res.success) {
                    prevReminderKeys.forEach { com.example.cancelAlarm(context, it) }
                    repository.prepopulateCategories(context)
                    com.example.syncAllStoredReminders(context)
                    loadMonthData(_currentMonth.value)
                    loadConfigurationPanels()
                    val stamp = SimpleDateFormat("dd-MM-yyyy 'às' HH:mm", Locale("pt", "BR")).format(Date())
                    val info = "Última restauração: $stamp"
                    prefs.edit().putString("last_local_backup_info", info).apply()
                    _lastBackupSummary.value = info
                    notifyLocalDataChanged()
                }
                onResult(res)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error importing database backup", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.importDatabaseBackup", t)
                onResult(BackupOperationResult(false, "Erro ao importar backup: ${t.localizedMessage ?: "erro inesperado"}"))
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    fun cancelPendingBackupMerge() {
        _pendingBackupMergePlan.value = null
        pendingMergeFromDrive = false
    }

    fun confirmPendingBackupMerge(
        resolutions: Map<String, ConflictResolutionChoice>,
        onResult: (BackupOperationResult) -> Unit
    ) {
        val plan = _pendingBackupMergePlan.value ?: run {
            onResult(BackupOperationResult(false, "Nenhuma mesclagem pendente encontrada."))
            return
        }
        val wasDrive = pendingMergeFromDrive
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val res = backupManager.executeMergePlan(plan, resolutions)
                if (res.success || res.concurrencyConflict) {
                    _pendingBackupMergePlan.value = null
                    pendingMergeFromDrive = false
                }
                if (res.success) {
                    repository.prepopulateCategories(context)
                    com.example.syncAllStoredReminders(context)
                    loadMonthData(_currentMonth.value)
                    loadConfigurationPanels()
                    val stamp = SimpleDateFormat("dd-MM-yyyy 'às' HH:mm", Locale("pt", "BR")).format(Date())
                    if (wasDrive) {
                        GoogleDriveBackupState.recordBackupSuccess(context, "Mesclado do Drive em $stamp")
                    } else {
                        val info = "Última mesclagem: $stamp"
                        prefs.edit().putString("last_local_backup_info", info).apply()
                        _lastBackupSummary.value = info
                        notifyLocalDataChanged()
                    }
                }
                onResult(res)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("FinanceViewModel", "Error confirming pending backup merge", t)
                CrashDiagnostics.recordNonFatal(context, "FinanceViewModel.confirmPendingBackupMerge", t)
                onResult(BackupOperationResult(false, "Erro ao confirmar mesclagem: ${t.localizedMessage ?: "erro inesperado"}"))
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    // --- CSV & PDF REPORTS (MULTI-MONTH + MONTHLY/ANNUAL PDF) ---
    fun exportCsvToUri(
        uri: Uri,
        onlyCurrentMonth: Boolean = false,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val stream = context.contentResolver.openOutputStream(uri, "wt")
                    ?: context.contentResolver.openOutputStream(uri)
                if (stream == null) {
                    onResult(false, "Não foi possível gravar o arquivo CSV.")
                    return@launch
                }
                val ok = reportExporter.exportCsv(
                    outputStream = stream,
                    onlyMonth = if (onlyCurrentMonth) _currentMonth.value else null
                )
                onResult(
                    ok,
                    if (ok) "Planilha CSV exportada com sucesso!" else "Falha ao exportar CSV."
                )
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error exporting CSV to Uri", e)
                onResult(false, "Erro ao exportar CSV: ${e.localizedMessage}")
            }
        }
    }

    fun analyzeCsvFromUri(
        uri: Uri,
        onResult: (CsvImportAnalysis?, String?) -> Unit
    ) {
        viewModelScope.launch {
            _isCsvBusy.value = true
            try {
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    onResult(null, "Não foi possível abrir o arquivo CSV.")
                    return@launch
                }
                val analysis = reportExporter.analyzeCsv(stream)
                if (analysis.totalParsedCount == 0) {
                    onResult(null, "Nenhum registro válido encontrado no CSV.")
                } else {
                    onResult(analysis, null)
                }
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error analyzing CSV from Uri", e)
                onResult(null, "Erro ao analisar CSV: ${e.localizedMessage}")
            } finally {
                _isCsvBusy.value = false
            }
        }
    }

    fun commitCsvAnalysis(
        analysis: CsvImportAnalysis,
        importDuplicates: Boolean,
        selectedDuplicateRowNumbers: Set<Int> = emptySet(),
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            _isCsvBusy.value = true
            try {
                val res = reportExporter.commitAnalyzedCsv(
                    analysis = analysis,
                    importDuplicates = importDuplicates,
                    selectedDuplicateRowNumbers = selectedDuplicateRowNumbers
                )
                if (res.importedCount > 0) {
                    loadMonthData(_currentMonth.value)
                    loadConfigurationPanels()
                    notifyLocalDataChanged()
                }
                val msg = when {
                    res.importedCount > 0 && res.skippedDuplicatesCount > 0 ->
                        "${res.importedCount} registro(s) importado(s) • ${res.skippedDuplicatesCount} duplicado(s) ignorado(s)."
                    res.importedCount > 0 ->
                        "${res.importedCount} registro(s) importado(s) do CSV!"
                    res.skippedDuplicatesCount > 0 ->
                        "Nenhum novo registro importado (${res.skippedDuplicatesCount} duplicado(s) ignorado(s))."
                    else ->
                        "Nenhum registro válido encontrado no CSV."
                }
                onResult(res.importedCount > 0, msg)
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error committing analyzed CSV", e)
                onResult(false, "Erro ao importar CSV: ${e.localizedMessage}")
            } finally {
                _isCsvBusy.value = false
            }
        }
    }

    fun importCsvFromUri(
        uri: Uri,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            _isCsvBusy.value = true
            try {
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    onResult(false, "Não foi possível abrir o arquivo CSV.")
                    return@launch
                }
                val analysis = reportExporter.analyzeCsv(stream)
                val res = reportExporter.commitAnalyzedCsv(analysis, importDuplicates = false)
                if (res.importedCount > 0) {
                    loadMonthData(_currentMonth.value)
                    loadConfigurationPanels()
                    notifyLocalDataChanged()
                }
                val msg = when {
                    res.importedCount > 0 && res.skippedDuplicatesCount > 0 ->
                        "${res.importedCount} registros importados (${res.skippedDuplicatesCount} duplicados ignorados)."
                    res.importedCount > 0 ->
                        "${res.importedCount} registros importados do CSV!"
                    res.skippedDuplicatesCount > 0 ->
                        "Todos os ${res.skippedDuplicatesCount} registros do CSV já existiam no histórico."
                    else ->
                        "Nenhum registro válido encontrado no CSV."
                }
                onResult(res.importedCount > 0, msg)
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error importing CSV from Uri", e)
                onResult(false, "Erro ao importar CSV: ${e.localizedMessage}")
            } finally {
                _isCsvBusy.value = false
            }
        }
    }

    fun preparePdfFinancialReport(
        annual: Boolean,
        onResult: (Uri?, String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val month = _currentMonth.value
                val periodFilter = if (annual && month.length >= 4) month.substring(0, 4) else month
                val title = if (annual && month.length >= 4) {
                    "Relatório Anual ${month.substring(0, 4)}"
                } else {
                    "Relatório Mensal ${formatMonthPtBr(month)}"
                }
                val uri = reportExporter.createPdfFinancialReportUri(periodFilter, title)
                if (uri != null) {
                    onResult(uri, title)
                } else {
                    onResult(null, "Não foi possível gerar o PDF.")
                }
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error preparing PDF report", e)
                onResult(null, "Erro ao gerar relatório PDF: ${e.localizedMessage}")
            }
        }
    }

    fun preparePngFinancialReport(
        annual: Boolean,
        onResult: (Uri?, String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val month = _currentMonth.value
                val periodFilter = if (annual && month.length >= 4) month.substring(0, 4) else month
                val title = if (annual && month.length >= 4) {
                    "Relatório Anual ${month.substring(0, 4)}"
                } else {
                    "Relatório Mensal ${formatMonthPtBr(month)}"
                }
                val uri = reportExporter.createPngFinancialReportUri(periodFilter, title)
                if (uri != null) {
                    onResult(uri, title)
                } else {
                    onResult(null, "Não foi possível gerar a imagem PNG do relatório.")
                }
            } catch (e: Exception) {
                Log.e("FinanceViewModel", "Error preparing PNG report", e)
                onResult(null, "Erro ao gerar relatório PNG: ${e.localizedMessage}")
            }
        }
    }

    // Legacy stream wrappers kept for full compatibility
    fun exportToCSV(outputStream: OutputStream): Boolean {
        return try {
            kotlinx.coroutines.runBlocking {
                reportExporter.exportCsv(outputStream, onlyMonth = null)
            }
        } catch (e: Exception) {
            Log.e("FinanceViewModel", "Error exporting CSV", e)
            false
        }
    }

    fun importFromCSV(inputStream: InputStream): Boolean {
        return try {
            val count = kotlinx.coroutines.runBlocking {
                reportExporter.importCsv(inputStream)
            }
            loadMonthData(_currentMonth.value)
            loadConfigurationPanels()
            count > 0
        } catch (e: Exception) {
            Log.e("FinanceViewModel", "Error importing CSV", e)
            false
        }
    }

    // --- NUBANK NOTIFICATION INTEGRATION CONTROLS (LOTE 0.4.0 / 0.4.4) ---

    fun isNubankIntegrationEnabled(): Boolean {
        return com.example.nubank.NubankNotificationListenerService.isIntegrationEnabled(context)
    }

    fun setNubankIntegrationEnabled(enabled: Boolean) {
        com.example.nubank.NubankNotificationListenerService.setIntegrationEnabled(context, enabled)
    }

    fun isNotificationAccessGranted(): Boolean {
        return com.example.nubank.NubankNotificationListenerService.isNotificationServiceEnabled(context)
    }

    fun getNubankSettingsIntent(): Intent {
        return com.example.nubank.NubankNotificationListenerService.getSettingsIntent()
    }

    fun isNubankOwnAlertsEnabled(): Boolean {
        return com.example.nubank.PendingPurchaseNotifier.isOwnAlertsEnabled(context)
    }

    fun setNubankOwnAlertsEnabled(enabled: Boolean) {
        com.example.nubank.PendingPurchaseNotifier.setOwnAlertsEnabled(context, enabled)
    }

    fun hasPostNotificationsPermission(): Boolean {
        return com.example.nubank.PendingPurchaseNotifier.hasPostNotificationsPermission(context)
    }

    fun hasAskedPostNotificationsPermission(): Boolean {
        return com.example.nubank.PendingPurchaseNotifier.hasAskedPostNotificationsPermission(context)
    }

    fun markPostNotificationsPermissionAsked() {
        com.example.nubank.PendingPurchaseNotifier.markPostNotificationsPermissionAsked(context)
    }

    fun getAppNotificationSettingsIntent(): Intent {
        return com.example.nubank.PendingPurchaseNotifier.getAppNotificationSettingsIntent(context)
    }

    fun retryNubankQueueRecovery(onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = nubankQueueStore.retryLoadFromDisk()
            if (state !is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
                reconcileNubankQueueWithRoom()
                withContext(Dispatchers.Main) { onResult?.invoke(true) }
            } else {
                withContext(Dispatchers.Main) { onResult?.invoke(false) }
            }
        }
    }

    fun confirmNubankMovement(
        pendingItem: com.example.nubank.PendingBankNotification,
        customCents: Long? = null,
        customDescription: String? = null,
        customInvoiceName: String? = null,
        customPaymentMethod: String? = null,
        categoryId: Long? = null,
        isInstallment: Boolean = false,
        totalInstallments: Int? = null,
        installmentTotalMode: Boolean = false,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            try {
                if (nubankQueueStore.integrityState.value is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
                    onComplete?.invoke(false)
                    return@launch
                }

                if (!pendingItem.parsedMovement.movementType.canCreateTransaction) {
                    onComplete?.invoke(false)
                    return@launch
                }

                // Idempotência: se já confirmada, não recria
                if (pendingItem.isConfirmed) {
                    onComplete?.invoke(true)
                    return@launch
                }

                // Idempotência estrita cruzada (Room originId): se já inserido no Room anteriormente
                val originKey = "nubank_${pendingItem.id}"
                val existingExp = repository.getExpenseByOriginId(originKey)
                val existingInc = repository.getIncomeByOriginId(originKey)
                if (existingExp != null || existingInc != null) {
                    when (val res = nubankQueueStore.markConfirmed(pendingItem.id, existingExp?.id, existingInc?.id)) {
                        is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Persisted -> {
                            com.example.nubank.PendingPurchaseNotifier.cancelForItem(
                                context,
                                pendingItem.id,
                                res.remainingActiveCount
                            )
                            onComplete?.invoke(true)
                        }
                        is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.ItemNotFound,
                        is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Failed -> {
                            // Registro no Room permanece preservado; notificação NÃO é cancelada enquanto fila não persistir
                            onComplete?.invoke(false)
                        }
                    }
                    return@launch
                }

                val p = pendingItem.parsedMovement
                val finalCents = customCents ?: p.amountCents ?: 0L
                val finalDesc = customDescription?.trim()?.ifBlank { null }
                    ?: p.description?.trim()?.ifBlank { null }
                    ?: "Movimentação Nubank"
                val finalInvoiceName = if (customInvoiceName != null) {
                    customInvoiceName.trim().ifBlank { null }
                } else {
                    p.invoiceNameSuggested?.trim()?.ifBlank { null }
                }
                val finalDate = p.timestampMillis ?: System.currentTimeMillis()

                var createdExpenseId: Long? = null
                var createdIncomeId: Long? = null

                when (p.movementType) {
                    com.example.nubank.NubankMovementType.PIX_RECEIVED,
                    com.example.nubank.NubankMovementType.TRANSFER_RECEIVED,
                    com.example.nubank.NubankMovementType.REFUND -> {
                        // Receita (nunca parcelável)
                        val storageCat = "Nubank"
                        createdIncomeId = repository.insertIncomeDirectCents(
                            description = finalDesc,
                            amountCents = finalCents,
                            date = finalDate,
                            category = storageCat,
                            frequency = "once",
                            isRecurring = false,
                            notes = "Confirmado a partir de notificação Nubank",
                            categoryId = categoryId,
                            originId = originKey
                        )
                        loadMonthData(_currentMonth.value)
                        loadConfigurationPanels()
                        notifyLocalDataChanged()
                    }
                    else -> {
                        // Despesa (Crédito, Débito, Pix Enviado, etc)
                        val allCats = categories.value.ifEmpty { repository.allCategories.first() }
                        val expenseCats = allCats.filter { it.type == "expense" }
                        val resolvedCatId = if (categoryId != null && (expenseCats.isEmpty() || expenseCats.any { it.id == categoryId })) {
                            categoryId
                        } else {
                            val historicalExpenses = allExpenses.value.ifEmpty { repository.allExpenses.first() }
                            CategorySuggester.suggestExpenseCategory(
                                description = finalDesc,
                                categories = allCats,
                                historicalExpenses = historicalExpenses
                            )?.id ?: expenseCats.firstOrNull()?.id ?: 1L
                        }
                        val paymentMethod = customPaymentMethod
                            ?: p.paymentMethodSuggested
                            ?: "credit_card"

                        // Regra dura: somente compra de crédito no cartão aceita parcelamento
                        val isCreditEligible = p.movementType == com.example.nubank.NubankMovementType.CREDIT_PURCHASE &&
                            paymentMethod == "credit_card"
                        val requestedInstallment = isCreditEligible && isInstallment
                        if (requestedInstallment) {
                            val preview = com.example.domain.InstallmentPreviewCalculator.calculate(
                                inputCents = finalCents,
                                installmentCount = totalInstallments,
                                installmentTotalMode = installmentTotalMode
                            )
                            if (preview !is com.example.domain.InstallmentPreviewResult.Valid) {
                                onComplete?.invoke(false)
                                return@launch
                            }
                        }

                        val availableCards = creditCards.value.ifEmpty { repository.allCreditCards.first() }
                        val nubankCard = availableCards.firstOrNull {
                            it.name.contains("Nubank", ignoreCase = true)
                        } ?: availableCards.firstOrNull()

                        createdExpenseId = repository.insertExpenseDirectCents(
                            description = finalDesc,
                            invoiceName = finalInvoiceName,
                            amountCents = finalCents,
                            categoryId = resolvedCatId,
                            paymentMethod = paymentMethod,
                            date = finalDate,
                            isRecurring = false,
                            isInstallment = requestedInstallment,
                            totalInstallments = if (requestedInstallment) totalInstallments else null,
                            creditCardId = if (paymentMethod == "credit_card") nubankCard?.id else null,
                            creditCardName = if (paymentMethod == "credit_card") nubankCard?.name else null,
                            notes = "Confirmado a partir de notificação Nubank",
                            installmentTotalMode = if (requestedInstallment) installmentTotalMode else false,
                            originId = originKey
                        )
                        loadMonthData(_currentMonth.value)
                        loadConfigurationPanels()
                        notifyLocalDataChanged()
                    }
                }

                // Marca como confirmada na fila encriptada e remove o aviso próprio SOMENTE após persistência confirmada
                when (val res = nubankQueueStore.markConfirmed(pendingItem.id, createdExpenseId, createdIncomeId)) {
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Persisted -> {
                        com.example.nubank.PendingPurchaseNotifier.cancelForItem(
                            context,
                            pendingItem.id,
                            res.remainingActiveCount
                        )
                        onComplete?.invoke(true)
                    }
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.ItemNotFound,
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Failed -> {
                        // O registro salvo no Room permanece intacto com originId = "nubank_${pendingItem.id}"
                        // para que uma futura reconciliação finalize a fila sem duplicar movimentações.
                        onComplete?.invoke(false)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Erro ao confirmar movimentação Nubank", e)
                onComplete?.invoke(false)
            }
        }
    }

    fun discardNubankMovement(pendingItem: com.example.nubank.PendingBankNotification) {
        viewModelScope.launch {
            try {
                when (val res = nubankQueueStore.discard(pendingItem.id)) {
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Persisted -> {
                        com.example.nubank.PendingPurchaseNotifier.cancelForItem(
                            context,
                            pendingItem.id,
                            res.remainingActiveCount
                        )
                    }
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.ItemNotFound,
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Failed -> {
                        // Não cancela notificação própria se a persistência do descarte falhar
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Erro ao descartar notificação Nubank", e)
            }
        }
    }

    fun deleteNubankNotificationItem(id: String) {
        viewModelScope.launch {
            try {
                when (val res = nubankQueueStore.remove(id)) {
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Persisted -> {
                        com.example.nubank.PendingPurchaseNotifier.cancelForItem(
                            context,
                            id,
                            res.remainingActiveCount
                        )
                    }
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.ItemNotFound,
                    is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Failed -> Unit
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Erro ao remover item Nubank da fila", e)
            }
        }
    }

    suspend fun reconcileNubankQueueWithRoom() {
        withContext(Dispatchers.IO) {
            try {
                if (nubankQueueStore.integrityState.value is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
                    val reloaded = nubankQueueStore.retryLoadFromDisk()
                    if (reloaded is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
                        return@withContext
                    }
                }
                val pending = nubankQueueStore.getPendingList()
                for (item in pending) {
                    if (item.isConfirmed || item.isDiscarded) continue
                    val originKey = "nubank_${item.id}"
                    val exp = repository.getExpenseByOriginId(originKey)
                    val inc = repository.getIncomeByOriginId(originKey)
                    if (exp != null || inc != null) {
                        when (val res = nubankQueueStore.markConfirmed(item.id, exp?.id, inc?.id)) {
                            is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Persisted -> {
                                com.example.nubank.PendingPurchaseNotifier.cancelForItem(
                                    context,
                                    item.id,
                                    res.remainingActiveCount
                                )
                            }
                            is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.ItemNotFound,
                            is com.example.nubank.NubankPendingQueueStore.QueueMutationResult.Failed -> {
                                // Mantém notificação ativa e estado pendente para nova tentativa segura
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("FinanceViewModel", "Erro na reconciliação Nubank x Room", e)
            }
        }
    }

    fun formatMonthPtBr(monthStr: String): String {
        if (monthStr.length != 7) return monthStr
        val parts = monthStr.split("-")
        if (parts.size != 2) return monthStr
        return "${PtBrDateUtils.monthFullName(parts[1])} de ${parts[0]}"
    }
}

