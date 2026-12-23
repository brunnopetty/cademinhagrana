package com.example.ui.forms

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import com.example.ui.theme.FinanceMotion
import com.example.ui.theme.pressScale
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import com.example.ui.designsystem.GroupCornerRadius
import com.example.ui.designsystem.InsetDivider
import com.example.ui.transactions.DeleteExpenseDialog
import com.example.ui.transactions.DeleteIncomeDialog
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import com.example.R
import com.example.database.Expense
import com.example.database.ExpenseSplitParticipant
import com.example.database.ExpectedRevisionToken
import com.example.database.FinanceViewModel
import com.example.database.Income
import com.example.database.RecurrenceEditScope
import com.example.database.UpdateResult
import com.example.database.effectiveCents
import kotlinx.coroutines.launch
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.InstallmentPreviewCalculator
import com.example.domain.InstallmentPreviewResult
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.domain.SplitParticipantDraft
import com.example.ui.components.InvoiceSimulationPanel
import com.example.ui.components.InstallmentPreviewBanner
import com.example.ui.components.mapCategoryToIncomeStorageKey
import com.example.ui.components.parseCategoryColor
import com.example.ui.components.resolveCategoryEmoji
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalIsDarkTheme
import com.example.utils.capitalizeEachWord
import java.util.Calendar
import java.util.UUID

private data class SplitRowUiState(
    val name: String,
    val percentText: String = "50",
    val isSettled: Boolean = false,
    val settledAtMillis: Long? = null,
    val notes: String? = null
)

enum class FormEntryMode {
    EXPENSE,
    INCOME
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionFormSheet(
    viewModel: FinanceViewModel,
    initialMode: FormEntryMode = FormEntryMode.EXPENSE,
    editingExpense: Expense? = null,
    editingIncome: Income? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current
    val coroutineScope = rememberCoroutineScope()

    var expectedTokenState by remember { mutableStateOf<ExpectedRevisionToken?>(null) }
    var expectedSiblingTokensState by remember { mutableStateOf<Map<Long, ExpectedRevisionToken>?>(null) }
    var conflictErrorMessage by remember { mutableStateOf<String?>(null) }
    var showConflictDialog by remember { mutableStateOf(false) }
    var isConcurrencyConflict by remember { mutableStateOf(false) }
    var isSaving by remember(editingExpense?.id, editingIncome?.id) { mutableStateOf(false) }
    val creationSessionOriginId = remember(editingExpense?.id, editingIncome?.id) {
        if (editingExpense == null && editingIncome == null) "form_${UUID.randomUUID()}" else null
    }

    val categories by viewModel.categories.collectAsState()
    val creditCards by viewModel.creditCards.collectAsState()
    val defaultCardId by viewModel.defaultCreditCardId.collectAsState()
    val paymentMethods by viewModel.paymentMethods.collectAsState()

    val isEditMode = editingExpense != null || editingIncome != null
    var mode by remember {
        mutableStateOf(
            when {
                editingIncome != null -> FormEntryMode.INCOME
                editingExpense != null -> FormEntryMode.EXPENSE
                else -> initialMode
            }
        )
    }

    val expenseCategories = remember(categories) { categories.filter { it.type == "expense" } }
    val incomeCategories = remember(categories) { categories.filter { it.type == "income" } }

    // Shared core states
    var amountText by remember {
        val initialCents = editingExpense?.effectiveCents ?: editingIncome?.effectiveCents
        mutableStateOf(
            if (initialCents != null && initialCents > 0L) MoneyFormatter.formatPlainNumberFromCents(initialCents) else ""
        )
    }
    var description by remember {
        mutableStateOf(editingExpense?.description ?: editingIncome?.description ?: "")
    }
    var selectedDateMillis by remember {
        mutableLongStateOf(editingExpense?.date ?: editingIncome?.date ?: System.currentTimeMillis())
    }
    var showDatePicker by remember { mutableStateOf(false) }

    // Expense states
    var selectedExpenseCatId by remember(expenseCategories) {
        mutableLongStateOf(
            editingExpense?.categoryId
                ?: expenseCategories.firstOrNull()?.id
                ?: 1L
        )
    }
    var userManuallyPickedCat by remember { mutableStateOf(editingExpense != null) }

    var selectedPaymentMethod by remember {
        mutableStateOf(editingExpense?.paymentMethod ?: com.example.PaymentMethodPreferences.defaultMethod(context))
    }
    var selectedCardId by remember(editingExpense?.id, defaultCardId) {
        mutableStateOf(
            if (editingExpense != null) editingExpense.creditCardId else defaultCardId
        )
    }
    var isInstallment by remember { mutableStateOf(editingExpense?.isInstallment ?: false) }
    var installmentsCountText by remember {
        mutableStateOf((editingExpense?.totalInstallments ?: 2).toString())
    }
    var installmentTotalMode by remember { mutableStateOf(true) }

    // Progressive disclosure optional sections
    var showInvoiceName by remember { mutableStateOf(!editingExpense?.invoiceName.isNullOrBlank()) }
    var invoiceName by remember { mutableStateOf(editingExpense?.invoiceName ?: "") }

    var isRecurring by remember {
        mutableStateOf(editingExpense?.isRecurring ?: editingIncome?.isRecurring ?: false)
    }
    var isFixed by remember { mutableStateOf(editingExpense?.isFixed ?: false) }
    var recurrenceFrequency by remember {
        mutableStateOf(
            editingExpense?.recurrenceFrequency
                ?: editingIncome?.frequency?.takeIf { it != "once" }
                ?: "monthly"
        )
    }
    var recurrenceEditScope by remember(editingExpense?.id, editingIncome?.id) {
        mutableStateOf(RecurrenceEditScope.THIS_AND_FUTURE)
    }

    var showSplitSection by remember { mutableStateOf(!editingExpense?.splitWithPerson.isNullOrBlank()) }
    var splitPerson by remember { mutableStateOf(editingExpense?.splitWithPerson ?: "") }
    var splitPercentText by remember { mutableStateOf(editingExpense?.splitSharePercent?.toString() ?: "50") }
    var useMultiParticipantSplit by remember { mutableStateOf(false) }
    var splitModeEqual by remember { mutableStateOf(true) }
    var payerIndex by remember { mutableIntStateOf(0) }
    var hadLoadedMultiSplit by remember { mutableStateOf(false) }
    var multiSplitRows by remember {
        mutableStateOf(
            listOf(
                SplitRowUiState(name = "Você", percentText = "50"),
                SplitRowUiState(name = "", percentText = "50")
            )
        )
    }

    var hasReminder by remember { mutableStateOf(false) }
    var reminderDayText by remember {
        val cal = Calendar.getInstance().apply { timeInMillis = selectedDateMillis }
        mutableStateOf(cal.get(Calendar.DAY_OF_MONTH).toString())
    }
    var reminderHourText by remember { mutableStateOf("09") }
    var reminderMinuteText by remember { mutableStateOf("00") }
    var showTimePickerDialog by remember { mutableStateOf(false) }

    var showNotesSection by remember {
        mutableStateOf(!editingExpense?.notes.isNullOrBlank() || !editingIncome?.notes.isNullOrBlank())
    }
    var notes by remember { mutableStateOf(editingExpense?.notes ?: editingIncome?.notes ?: "") }

    // Income category state
    var selectedIncomeCatId by remember(incomeCategories) {
        val matched = editingIncome?.let { inc ->
            incomeCategories.find {
                it.id == inc.categoryId || mapCategoryToIncomeStorageKey(it).equals(inc.category, ignoreCase = true) ||
                    it.name.equals(inc.category, ignoreCase = true)
            }
        }
        mutableStateOf(matched?.id ?: incomeCategories.firstOrNull()?.id)
    }

    // Load existing versioned entity, reminder and multi-participant splits atomically
    LaunchedEffect(editingExpense?.id) {
        if (editingExpense != null) {
            val snapshot = viewModel.getExpenseEditSnapshot(editingExpense.id)
            val existingRem = viewModel.getReminderForExpense(editingExpense)
            val existingSplits = viewModel.getSplitParticipantsForExpense(editingExpense.id)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (snapshot != null) {
                    val (versioned, siblingTokens) = snapshot
                    expectedTokenState = versioned.token
                    expectedSiblingTokensState = siblingTokens
                    val exp = versioned.data
                    description = exp.description
                    amountText = MoneyFormatter.formatPlainNumberFromCents(exp.effectiveCents)
                    selectedDateMillis = exp.date
                    selectedExpenseCatId = exp.categoryId
                    userManuallyPickedCat = true
                    selectedPaymentMethod = exp.paymentMethod
                    selectedCardId = exp.creditCardId
                    isInstallment = exp.isInstallment
                    installmentsCountText = (exp.totalInstallments ?: 2).toString()
                    showInvoiceName = !exp.invoiceName.isNullOrBlank()
                    invoiceName = exp.invoiceName ?: ""
                    isRecurring = exp.isRecurring
                    isFixed = exp.isFixed
                    recurrenceFrequency = exp.recurrenceFrequency
                    showNotesSection = !exp.notes.isNullOrBlank()
                    notes = exp.notes ?: ""
                    showSplitSection = !exp.splitWithPerson.isNullOrBlank()
                    splitPerson = exp.splitWithPerson ?: ""
                    splitPercentText = exp.splitSharePercent?.toString() ?: "50"
                } else {
                    expectedTokenState = null
                    expectedSiblingTokensState = null
                }

                if (existingRem != null && existingRem.isEnabled) {
                    hasReminder = true
                    reminderDayText = existingRem.reminderDay.toString()
                    reminderHourText = existingRem.reminderHour.toString().padStart(2, '0')
                    reminderMinuteText = existingRem.reminderMinute.toString().padStart(2, '0')
                }
                if (existingSplits.isNotEmpty()) {
                    hadLoadedMultiSplit = true
                    showSplitSection = true
                    useMultiParticipantSplit = true
                    val pIdx = existingSplits.indexOfFirst { it.isPayer }.coerceAtLeast(0)
                    payerIndex = pIdx
                    val expectedEqual = ExpenseSplitCalculator.buildEqualSplit(
                        expenseId = editingExpense.id,
                        totalCents = editingExpense.effectiveCents,
                        participantNames = existingSplits.map { it.participantName },
                        payerIndex = pIdx
                    )
                    splitModeEqual = existingSplits.map { it.amountCents } == expectedEqual.map { it.amountCents }
                    multiSplitRows = existingSplits.map { p ->
                        SplitRowUiState(
                            name = p.participantName,
                            percentText = (p.shareBasisPoints / 100).toString(),
                            isSettled = p.isSettled,
                            settledAtMillis = p.settledAtMillis,
                            notes = p.notes
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(editingIncome?.id) {
        if (editingIncome != null) {
            val snapshot = viewModel.getIncomeEditSnapshot(editingIncome.id)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (snapshot != null) {
                    val (versioned, siblingTokens) = snapshot
                    expectedTokenState = versioned.token
                    expectedSiblingTokensState = siblingTokens
                    val inc = versioned.data
                    description = inc.description
                    amountText = MoneyFormatter.formatPlainNumberFromCents(inc.effectiveCents)
                    selectedDateMillis = inc.date
                    selectedIncomeCatId = inc.categoryId ?: incomeCategories.find {
                        it.name.equals(inc.category, ignoreCase = true) || mapCategoryToIncomeStorageKey(it).equals(inc.category, ignoreCase = true)
                    }?.id ?: incomeCategories.firstOrNull()?.id
                    isRecurring = inc.isRecurring
                    recurrenceFrequency = if (inc.frequency != "once") inc.frequency else "monthly"
                    showNotesSection = !inc.notes.isNullOrBlank()
                    notes = inc.notes ?: ""
                } else {
                    expectedTokenState = null
                    expectedSiblingTokensState = null
                }
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                context,
                "Permissão de notificação negada. Ative nas configurações do Android para receber alertas.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val isExpenseMode = mode == FormEntryMode.EXPENSE
    val amountFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // Novo lançamento começa pelo valor, com o teclado já aberto.
        if (!isEditMode) {
            kotlinx.coroutines.delay(280)
            runCatching { amountFocus.requestFocus() }
        }
    }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showAllCategories by remember { mutableStateOf(false) }
    var showCustomInstallments by remember {
        mutableStateOf(editingExpense?.totalInstallments?.let { it !in QUICK_INSTALLMENTS } ?: false)
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isSaving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.statusBarsPadding().padding(top = 6.dp).testTag("transaction_form_sheet")
    ) {
      // "Voltar" recolhe o teclado primeiro; só depois fecha o formulário.
      val keyboardOpen = WindowInsets.isImeVisible
      val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
      androidx.activity.compose.BackHandler {
          when {
              keyboardOpen -> keyboard?.hide()
              !isSaving -> onDismiss()
          }
      }
      Column(modifier = Modifier.fillMaxWidth()) {
        // Cabeçalho fixo: o que está sendo lançado e como sair.
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isEditMode) {
                FormTypeToggle(
                    isExpense = isExpenseMode,
                    onSelect = { expense -> mode = if (expense) FormEntryMode.EXPENSE else FormEntryMode.INCOME }
                )
            } else {
                Text(
                    text = if (editingExpense != null) "Editar despesa" else "Editar receita",
                    style = MaterialTheme.typography.headlineSmall
                )
            }
            IconButton(onClick = { if (!isSaving) onDismiss() }, enabled = !isSaving) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(financeColors.divider),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Fechar formulário",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Valor primeiro, descrição logo abaixo.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GroupCornerRadius))
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 12.dp)) {
                    Text(
                        text = when {
                            isExpenseMode && selectedPaymentMethod == "credit_card" && isInstallment && !isEditMode ->
                                if (installmentTotalMode) "Valor total da compra" else "Valor de cada parcela"
                            isExpenseMode -> "Quanto você gastou?"
                            else -> "Quanto você recebeu?"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val amountStyle = MaterialTheme.typography.displayMedium.copy(color = MaterialTheme.colorScheme.onSurface)
                    BasicTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        textStyle = amountStyle,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(amountFocus)
                            .testTag("form_amount_input"),
                        decorationBox = { field ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "R$ ",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Box(Modifier.weight(1f)) {
                                    if (amountText.isEmpty()) {
                                        Text("0,00", style = amountStyle, color = MaterialTheme.colorScheme.outline)
                                    }
                                    field()
                                }
                            }
                        }
                    )
                }
                InsetDivider(startIndent = 18.dp)
                BasicTextField(
                    value = description,
                    onValueChange = { raw ->
                        val formatted = capitalizeEachWord(raw)
                        description = formatted
                        if (mode == FormEntryMode.EXPENSE && !userManuallyPickedCat) {
                            viewModel.suggestCategoryForDescription(formatted)?.let { suggested ->
                                selectedExpenseCatId = suggested.id
                            }
                        }
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("form_description_input"),
                    decorationBox = { field ->
                        Box(
                            Modifier.heightIn(min = 54.dp).padding(horizontal = 18.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (description.isEmpty()) {
                                Text(
                                    if (isExpenseMode) "Descrição, como Supermercado" else "Descrição, como Salário",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                            field()
                        }
                    }
                )
            }

            // 3. CATEGORIA — grade com ícones
            val activeCats = if (isExpenseMode) expenseCategories else incomeCategories
            val selectedCatId = if (isExpenseMode) selectedExpenseCatId else selectedIncomeCatId
            FormSectionCard(
                title = "Categoria",
                trailing = if (activeCats.size > 8) {
                    {
                        Text(
                            text = if (showAllCategories) "Mostrar menos" else "Ver todas",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showAllCategories = !showAllCategories }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                } else null
            ) {
                val visibleCats = remember(activeCats, showAllCategories, selectedCatId) {
                    if (showAllCategories || activeCats.size <= 8) activeCats
                    else {
                        val firstEight = activeCats.take(8)
                        val selected = activeCats.firstOrNull { it.id == selectedCatId }
                        if (selected != null && selected !in firstEight) listOf(selected) + firstEight.take(7) else firstEight
                    }
                }
                visibleCats.chunked(4).forEach { rowCats ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowCats.forEach { cat ->
                            CategoryTile(
                                emoji = resolveCategoryEmoji(cat),
                                name = cat.name,
                                color = parseCategoryColor(cat.color, MaterialTheme.colorScheme.primary),
                                selected = cat.id == selectedCatId,
                                onClick = {
                                    if (isExpenseMode) {
                                        selectedExpenseCatId = cat.id
                                        userManuallyPickedCat = true
                                    } else {
                                        selectedIncomeCatId = cat.id
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(4 - rowCats.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                AnimatedVisibility(visible = isExpenseMode && !userManuallyPickedCat && description.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                        Text(
                            "Categoria sugerida pela descrição",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (mode == FormEntryMode.EXPENSE) {
                // 4. FORMA DE PAGAMENTO — blocos com ícone
                FormSectionCard(title = "Forma de pagamento") {
                    val enabledMethods = remember(paymentMethods) {
                        val list = paymentMethods.filter { it.isEnabled }
                        list.ifEmpty {
                            listOf(
                                com.example.database.PaymentMethodConfig(code = "pix_debit", label = "PIX / Débito", icon = "⚡"),
                                com.example.database.PaymentMethodConfig(code = "credit_card", label = "Crédito", icon = "💳", isCardBased = true),
                                com.example.database.PaymentMethodConfig(code = "poli", label = "Poli", icon = "🤝"),
                                com.example.database.PaymentMethodConfig(code = "mainha", label = "Mainha", icon = "🤝")
                            )
                        }
                    }
                    enabledMethods.chunked(3).forEach { rowMethods ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowMethods.forEach { pm ->
                                SelectableTile(
                                    emoji = pm.icon,
                                    label = pm.label,
                                    selected = selectedPaymentMethod == pm.code,
                                    onClick = {
                                        selectedPaymentMethod = pm.code
                                        if (!pm.isCardBased && pm.code != "credit_card") {
                                            isInstallment = false
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("form_payment_method_chip_${pm.code}")
                                )
                            }
                            repeat(3 - rowMethods.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }

                // CONTEXTUAL REVEAL: CRÉDITO -> Cartão + Parcelamento
                AnimatedVisibility(
                    visible = selectedPaymentMethod == "credit_card",
                    enter = expandVertically(FinanceMotion.snappy()) + fadeIn(FinanceMotion.fadeIn()),
                    exit = shrinkVertically(FinanceMotion.snappy()) + fadeOut(FinanceMotion.fadeOut())
                ) {
                    FormSectionCard(title = "Cartão e parcelas") {
                        if (creditCards.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                MiniCreditCard(
                                    name = "Sem cartão",
                                    subtitle = "não vincular",
                                    color = null,
                                    selected = selectedCardId == null,
                                    onClick = { selectedCardId = null },
                                    modifier = Modifier.testTag("form_card_none_chip")
                                )
                                creditCards.forEach { card ->
                                    MiniCreditCard(
                                        name = card.name,
                                        subtitle = card.closingDay?.let { "fecha dia ${it.toString().padStart(2, '0')}" } ?: "cartão",
                                        color = parseCategoryColor(card.color, MaterialTheme.colorScheme.primary),
                                        selected = selectedCardId == card.id,
                                        onClick = { selectedCardId = card.id }
                                    )
                                }
                            }
                        }

                        val canConfigureInstallments = editingExpense == null || (
                            !editingExpense.isInstallment &&
                                editingExpense.masterExpenseId == null &&
                                !editingExpense.isRecurring &&
                                editingExpense.originalRecurringExpenseId == null
                            )

                        if (canConfigureInstallments) {
                            val parsedCountNow = installmentsCountText.toIntOrNull()
                            val customVisible = isInstallment &&
                                (showCustomInstallments || parsedCountNow == null || parsedCountNow !in QUICK_INSTALLMENTS)
                            Text(
                                "Parcelas",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FormPill(
                                    text = "À vista",
                                    selected = !isInstallment,
                                    onClick = {
                                        isInstallment = false
                                        showCustomInstallments = false
                                    }
                                )
                                QUICK_INSTALLMENTS.forEach { n ->
                                    FormPill(
                                        text = "${n}x",
                                        selected = isInstallment && !customVisible && parsedCountNow == n,
                                        onClick = {
                                            isInstallment = true
                                            isRecurring = false
                                            isFixed = false
                                            showCustomInstallments = false
                                            installmentsCountText = n.toString()
                                        }
                                    )
                                }
                                FormPill(
                                    text = "Outro",
                                    icon = Icons.Filled.Edit,
                                    selected = customVisible,
                                    onClick = {
                                        isInstallment = true
                                        isRecurring = false
                                        isFixed = false
                                        showCustomInstallments = true
                                    },
                                    modifier = Modifier.testTag("form_installment_switch")
                                )
                            }

                            AnimatedVisibility(
                                visible = customVisible,
                                enter = expandVertically(FinanceMotion.snappy()) + fadeIn(FinanceMotion.fadeIn()),
                                exit = shrinkVertically(FinanceMotion.snappy()) + fadeOut(FinanceMotion.fadeOut())
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedTextField(
                                        value = installmentsCountText,
                                        onValueChange = { installmentsCountText = it.filter { ch -> ch.isDigit() }.take(2) },
                                        label = { Text("Parcelas") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        shape = RoundedCornerShape(14.dp),
                                        textStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        modifier = Modifier
                                            .width(120.dp)
                                            .testTag("form_installment_count_input")
                                    )
                                    Text(
                                        "Digite de 2 a 48 parcelas",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = isInstallment,
                                enter = expandVertically(FinanceMotion.snappy()) + fadeIn(FinanceMotion.fadeIn()),
                                exit = shrinkVertically(FinanceMotion.snappy()) + fadeOut(FinanceMotion.fadeOut())
                            ) {
                                val currentAmountCents = MoneyFormatter.parseFlexibleToCents(amountText)
                                val parsedCount = installmentsCountText.toIntOrNull()
                                val preview = InstallmentPreviewCalculator.calculate(
                                    inputCents = currentAmountCents,
                                    installmentCount = parsedCount,
                                    installmentTotalMode = installmentTotalMode
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    FormSegmented(
                                        options = listOf("Valor da parcela", "Dividir valor total"),
                                        tags = listOf("form_installment_mode_single", "form_installment_mode_total"),
                                        selectedIndex = if (installmentTotalMode) 1 else 0,
                                        onSelect = { installmentTotalMode = it == 1 }
                                    )

                                    InstallmentPreviewBanner(
                                        preview = preview,
                                        testTagPrefix = "form_installment_preview"
                                    )
                                    if (!isEditMode && preview is InstallmentPreviewResult.Valid) {
                                        val expenses by viewModel.allExpenses.collectAsState()
                                        val card = creditCards.firstOrNull { it.id == selectedCardId }
                                        InvoiceSimulationPanel(
                                            preview = preview,
                                            firstMonth = PtBrDateUtils.allocatedMonth(selectedDateMillis, "credit_card", card?.closingDay),
                                            card = card,
                                            expenses = expenses,
                                            onCompare = { count ->
                                                amountText = MoneyFormatter.formatPlainNumberFromCents(preview.totalCents)
                                                installmentTotalMode = true
                                                installmentsCountText = count.toString()
                                                showCustomInstallments = count !in QUICK_INSTALLMENTS
                                            }
                                        )
                                    }
                                }
                            }
                        } else if (editingExpense?.isInstallment == true || editingExpense?.masterExpenseId != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("form_installment_locked_info")
                            ) {
                                Text(
                                    text = "Parcela ${editingExpense.currentInstallment ?: 1}/${editingExpense.totalInstallments ?: 1} • Edição pontual preserva o parcelamento existente.",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        } else if (editingExpense?.isRecurring == true || editingExpense?.originalRecurringExpenseId != null) {
                            Text(
                                text = "Despesas recorrentes não podem ser convertidas em compra parcelada.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("form_recurring_installment_blocked_info")
                            )
                        }
                    }
                }
            }

            // DATA — atalhos rápidos
            FormSectionCard(title = "Data") {
                val todayCal = remember { Calendar.getInstance() }
                fun sameDay(a: Long, b: Calendar): Boolean {
                    val ca = Calendar.getInstance().apply { timeInMillis = a }
                    return ca.get(Calendar.YEAR) == b.get(Calendar.YEAR) && ca.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
                }
                val yesterdayCal = remember { Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) } }
                val isToday = sameDay(selectedDateMillis, todayCal)
                val isYesterday = sameDay(selectedDateMillis, yesterdayCal)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FormPill(text = "Hoje", selected = isToday, onClick = {
                        selectedDateMillis = System.currentTimeMillis()
                    })
                    FormPill(text = "Ontem", selected = isYesterday, onClick = {
                        selectedDateMillis = Calendar.getInstance().apply {
                            add(Calendar.DAY_OF_YEAR, -1)
                            set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                    })
                    FormPill(
                        text = if (!isToday && !isYesterday) PtBrDateUtils.formatDdMmYyyy(selectedDateMillis) else "Outra data",
                        icon = Icons.Filled.CalendarMonth,
                        selected = !isToday && !isYesterday,
                        onClick = { showDatePicker = true },
                        modifier = Modifier.testTag("form_date_chip")
                    )
                }
            }

            // MAIS OPÇÕES — blocos que abrem cada seção com animação
            FormSectionCard(title = "Mais opções") {
                val options = buildList {
                    if (!isInstallment) add(
                        FormOptionSpec("Recorrente", Icons.Filled.Repeat, isRecurring, "form_recurring_chip") { isRecurring = !isRecurring }
                    )
                    if (mode == FormEntryMode.EXPENSE && !isInstallment) add(
                        FormOptionSpec("Fixa", Icons.Filled.PushPin, isFixed, "form_fixed_chip") { isFixed = !isFixed }
                    )
                    if (mode == FormEntryMode.EXPENSE) {
                        add(FormOptionSpec("Lembrete", Icons.Filled.NotificationsActive, hasReminder, "form_reminder_chip") {
                            val next = !hasReminder
                            hasReminder = next
                            if (next && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!granted) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                        })
                        add(FormOptionSpec("Dividir", Icons.Filled.Group, showSplitSection, "form_split_chip") { showSplitSection = !showSplitSection })
                        add(FormOptionSpec("Na fatura", Icons.Filled.Receipt, showInvoiceName, "form_invoice_chip") { showInvoiceName = !showInvoiceName })
                    }
                    add(FormOptionSpec("Notas", Icons.Filled.Notes, showNotesSection, "form_notes_chip") { showNotesSection = !showNotesSection })
                }
                options.chunked(3).forEach { rowOptions ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowOptions.forEach { spec ->
                            OptionTile(spec = spec, modifier = Modifier.weight(1f))
                        }
                        repeat(3 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            // EXPANDED OPTIONAL FIELD: NOME NA FATURA (preserved!)
            if (mode == FormEntryMode.EXPENSE) {
                AnimatedVisibility(visible = showInvoiceName) {
                    OutlinedTextField(
                        value = invoiceName,
                        onValueChange = { invoiceName = it },
                        label = { Text("Nome na fatura (opcional)") },
                        placeholder = { Text("Ex: PG *LOJA XYZ, MP *MERCADO") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("form_invoice_name_input")
                    )
                }
            }

            // EXPANDED OPTIONAL FIELD: RECORRÊNCIA
            AnimatedVisibility(visible = isRecurring) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(financeColors.subtleSurface)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Periodicidade da Recorrência",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val freqs = listOf(
                            "monthly" to "Mensal",
                            "biweekly" to "Quinzenal",
                            "weekly" to "Semanal",
                            "yearly" to "Anual"
                        )
                        freqs.forEach { (code, label) ->
                            FilterChip(
                                selected = recurrenceFrequency == code,
                                onClick = { recurrenceFrequency = code },
                                label = { Text(label) }
                            )
                        }
                    }

                    if (isEditMode) {
                        Text(
                            text = "Aplicar edição em:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = recurrenceEditScope == RecurrenceEditScope.THIS_AND_FUTURE,
                                onClick = { recurrenceEditScope = RecurrenceEditScope.THIS_AND_FUTURE },
                                label = { Text("Este e próximos meses", fontSize = 12.sp) },
                                modifier = Modifier.testTag("form_recurrence_scope_this_and_future")
                            )
                            FilterChip(
                                selected = recurrenceEditScope == RecurrenceEditScope.ONLY_THIS,
                                onClick = { recurrenceEditScope = RecurrenceEditScope.ONLY_THIS },
                                label = { Text("Só este mês", fontSize = 12.sp) },
                                modifier = Modifier.testTag("form_recurrence_scope_only_this")
                            )
                        }
                    }
                }
            }

            // EXPANDED OPTIONAL FIELD: LEMBRETE (Legenda dinâmica + Seletor de horário M3)
            if (mode == FormEntryMode.EXPENSE) {
                val reminderSubtitleRes = when {
                    (editingExpense?.isInstallment == true) || (selectedPaymentMethod == "credit_card" && isInstallment) ->
                        R.string.reminder_subtitle_installment
                    isRecurring ->
                        R.string.reminder_subtitle_recurring
                    else ->
                        R.string.reminder_subtitle_one_off
                }
                val formattedHour = (reminderHourText.toIntOrNull() ?: 9).coerceIn(0, 23).toString().padStart(2, '0')
                val formattedMin = (reminderMinuteText.toIntOrNull() ?: 0).coerceIn(0, 59).toString().padStart(2, '0')

                AnimatedVisibility(visible = hasReminder) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(financeColors.warningContainer.copy(alpha = 0.55f))
                            .border(1.dp, financeColors.warning.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.NotificationsActive,
                                    contentDescription = null,
                                    tint = financeColors.warning,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.reminder_section_title),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = financeColors.onWarningContainer
                                )
                            }
                            Text(
                                text = stringResource(reminderSubtitleRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = financeColors.onWarningContainer.copy(alpha = 0.86f),
                                modifier = Modifier.testTag("form_reminder_subtitle")
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = reminderDayText,
                                onValueChange = { reminderDayText = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("Dia (1-31)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("form_reminder_day_input")
                            )
                            Surface(
                                onClick = { showTimePickerDialog = true },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .weight(1.25f)
                                    .height(56.dp)
                                    .testTag("form_reminder_time_btn")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(
                                            text = "Horário",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "$formattedHour:$formattedMin",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Filled.AccessTime,
                                        contentDescription = "Selecionar horário do lembrete",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // EXPANDED OPTIONAL FIELD: DIVISÃO DE DESPESAS (Rápida 2 pessoas OU Completa 2+ participantes)
                AnimatedVisibility(visible = showSplitSection) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(financeColors.subtleSurface)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Divisão de Despesa",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !useMultiParticipantSplit,
                                onClick = { useMultiParticipantSplit = false },
                                label = { Text("Rápida", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = useMultiParticipantSplit,
                                onClick = { useMultiParticipantSplit = true },
                                label = { Text("Completa (2+ pessoas)", fontSize = 12.sp) },
                                modifier = Modifier.testTag("form_multi_split_chip")
                            )
                        }

                        if (!useMultiParticipantSplit) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("Poli", "Mainha").forEach { partner ->
                                    FilterChip(
                                        selected = splitPerson.equals(partner, ignoreCase = true),
                                        onClick = { splitPerson = partner },
                                        label = { Text("🤝 $partner") }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = splitPerson,
                                    onValueChange = { splitPerson = it },
                                    label = { Text("Dividir com") },
                                    singleLine = true,
                                    modifier = Modifier.weight(2f)
                                )
                                OutlinedTextField(
                                    value = splitPercentText,
                                    onValueChange = { splitPercentText = it.filter { c -> c.isDigit() }.take(3) },
                                    label = { Text("%") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = splitModeEqual,
                                    onClick = { splitModeEqual = true },
                                    label = { Text("Divisão igual", fontSize = 12.sp) }
                                )
                                FilterChip(
                                    selected = !splitModeEqual,
                                    onClick = { splitModeEqual = false },
                                    label = { Text("Por percentual (%)", fontSize = 12.sp) }
                                )
                            }

                            Text(
                                text = "Marque quem pagou e informe os participantes:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            multiSplitRows.forEachIndexed { idx, row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilterChip(
                                        selected = payerIndex == idx,
                                        onClick = { payerIndex = idx },
                                        label = { Text("Pagou", fontSize = 11.sp) }
                                    )
                                    OutlinedTextField(
                                        value = row.name,
                                        onValueChange = { updatedName ->
                                            multiSplitRows = multiSplitRows.toMutableList().also {
                                                it[idx] = row.copy(name = updatedName)
                                            }
                                        },
                                        label = { Text("Participante ${idx + 1}") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1.6f)
                                    )
                                    if (!splitModeEqual) {
                                        OutlinedTextField(
                                            value = row.percentText,
                                            onValueChange = { pctRaw ->
                                                val digits = pctRaw.filter { it.isDigit() }.take(3)
                                                multiSplitRows = multiSplitRows.toMutableList().also {
                                                    it[idx] = row.copy(percentText = digits)
                                                }
                                            },
                                            label = { Text("%") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            singleLine = true,
                                            modifier = Modifier.weight(0.8f)
                                        )
                                    }
                                    if (multiSplitRows.size > 2) {
                                        IconButton(
                                            onClick = {
                                                val nextList = multiSplitRows.toMutableList().also { it.removeAt(idx) }
                                                multiSplitRows = nextList
                                                if (payerIndex >= nextList.size) {
                                                    payerIndex = 0
                                                }
                                            },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Remover participante",
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            TextButton(
                                onClick = {
                                    multiSplitRows = multiSplitRows + SplitRowUiState(name = "", percentText = "0")
                                }
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Adicionar participante")
                            }

                            val previewCents = MoneyFormatter.parseFlexibleToCents(amountText) ?: 0L
                            val validRows = multiSplitRows.filter { it.name.trim().isNotEmpty() }
                            if (previewCents > 0L && validRows.size >= 2) {
                                val previewList = runCatching {
                                    val resolvedPayerIdx = multiSplitRows
                                        .getOrNull(payerIndex)
                                        ?.name
                                        ?.trim()
                                        ?.let { payerName -> validRows.indexOfFirst { it.name.trim() == payerName } }
                                        ?.takeIf { it >= 0 }
                                        ?: 0

                                    if (splitModeEqual) {
                                        ExpenseSplitCalculator.buildEqualSplit(
                                            totalCents = previewCents,
                                            participantNames = validRows.map { it.name.trim() },
                                            payerIndex = resolvedPayerIdx
                                        )
                                    } else {
                                        ExpenseSplitCalculator.buildPercentageSplit(
                                            totalCents = previewCents,
                                            drafts = validRows.mapIndexed { i, r ->
                                                SplitParticipantDraft(
                                                    name = r.name.trim(),
                                                    isPayer = i == resolvedPayerIdx,
                                                    shareBasisPoints = (r.percentText.toIntOrNull() ?: 0) * 100
                                                )
                                            }
                                        )
                                    }
                                }.getOrNull()

                                if (previewList != null) {
                                    val summary = ExpenseSplitCalculator.summarize(previewCents, previewList)
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            previewList.forEach { p ->
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = if (p.isPayer) "${p.participantName} (Pagou)" else p.participantName,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                                    )
                                                    Text(
                                                        text = MoneyFormatter.formatCents(p.amountCents),
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                                    )
                                                }
                                            }
                                            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                                            Text(
                                                text = "Pendente de acerto para ${summary.payerName}: ${MoneyFormatter.formatCents(summary.pendingReimbursementCents)}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // EXPANDED OPTIONAL FIELD: OBSERVAÇÕES
            AnimatedVisibility(visible = showNotesSection) {
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Observações") },
                    placeholder = { Text("Detalhes adicionais, comprovante ou contexto") },
                    maxLines = 3,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (isEditMode) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(GroupCornerRadius))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable(enabled = !isSaving, role = Role.Button) { showDeleteDialog = true }
                        .testTag("form_delete_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (editingExpense != null) "Excluir despesa" else "Excluir receita",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Salvar sempre à mão, com o resumo do lançamento.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // PRIMARY SAVE CTA
            Button(
                onClick = {
                    if (isSaving) return@Button

                    val cents = MoneyFormatter.parseFlexibleToCents(amountText)
                    if (cents == null || cents <= 0L) {
                        Toast.makeText(context, "Informe um valor válido maior que zero.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (description.isBlank()) {
                        Toast.makeText(context, "Informe uma descrição.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }

                    val amountDouble = MoneyFormatter.centsToDouble(cents)
                    val cleanDesc = description.trim()
                    val cleanNotes = notes.trim().ifBlank { null }

                    if (mode == FormEntryMode.EXPENSE) {
                        val cardObj = if (selectedPaymentMethod == "credit_card" && selectedCardId != null) {
                            creditCards.find { it.id == selectedCardId }
                        } else null
                        val cleanInvoice = if (showInvoiceName) invoiceName.trim().ifBlank { null } else null

                        var builtSplitParticipants: List<ExpenseSplitParticipant>? = null
                        var resolvedPaidByName: String? = null
                        var cleanSplit: String? = null
                        var cleanSplitPct: Int? = null

                        if (showSplitSection && useMultiParticipantSplit) {
                            val validRows = multiSplitRows.filter { it.name.trim().isNotEmpty() }
                            if (validRows.size < 2) {
                                Toast.makeText(context, "Informe ao menos 2 participantes para dividir a despesa.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val resolvedPayerIdx = multiSplitRows
                                .getOrNull(payerIndex)
                                ?.name
                                ?.trim()
                                ?.let { payerName -> validRows.indexOfFirst { it.name.trim() == payerName } }
                                ?.takeIf { it >= 0 }
                                ?: 0

                            val splitResult = runCatching {
                                if (splitModeEqual) {
                                    ExpenseSplitCalculator.buildEqualSplit(
                                        expenseId = editingExpense?.id ?: 0L,
                                        totalCents = cents,
                                        participantNames = validRows.map { it.name.trim() },
                                        payerIndex = resolvedPayerIdx,
                                        existingSettlementByName = validRows.associate {
                                            it.name.trim().lowercase() to (it.isSettled to it.settledAtMillis)
                                        },
                                        notesByName = validRows.associate {
                                            it.name.trim().lowercase() to it.notes
                                        }
                                    )
                                } else {
                                    ExpenseSplitCalculator.buildPercentageSplit(
                                        expenseId = editingExpense?.id ?: 0L,
                                        totalCents = cents,
                                        drafts = validRows.mapIndexed { i, r ->
                                            SplitParticipantDraft(
                                                name = r.name.trim(),
                                                isPayer = i == resolvedPayerIdx,
                                                shareBasisPoints = (r.percentText.toIntOrNull() ?: 0) * 100,
                                                isSettled = r.isSettled,
                                                settledAtMillis = r.settledAtMillis,
                                                notes = r.notes
                                            )
                                        }
                                    )
                                }
                            }
                            if (splitResult.isFailure) {
                                Toast.makeText(
                                    context,
                                    splitResult.exceptionOrNull()?.message ?: "Verifique os percentuais da divisão (soma deve ser 100%).",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@Button
                            }
                            builtSplitParticipants = splitResult.getOrThrow()
                            resolvedPaidByName = builtSplitParticipants.firstOrNull { it.isPayer }?.participantName
                        } else if (showSplitSection) {
                            cleanSplit = splitPerson.trim().ifBlank { null }
                            cleanSplitPct = if (cleanSplit != null) {
                                splitPercentText.toIntOrNull()?.coerceIn(1, 100)
                            } else null
                            if (hadLoadedMultiSplit) {
                                builtSplitParticipants = emptyList()
                            }
                        } else if (hadLoadedMultiSplit) {
                            builtSplitParticipants = emptyList()
                        }

                        val remDay = (reminderDayText.toIntOrNull() ?: 1).coerceIn(1, 31)
                        val remHour = (reminderHourText.toIntOrNull() ?: 9).coerceIn(0, 23)
                        val remMin = (reminderMinuteText.toIntOrNull() ?: 0).coerceIn(0, 59)

                        val canConfigureInstallmentsOnSave = selectedPaymentMethod == "credit_card" && (
                            editingExpense == null || (
                                !editingExpense.isInstallment &&
                                    editingExpense.masterExpenseId == null &&
                                    !editingExpense.isRecurring &&
                                    editingExpense.originalRecurringExpenseId == null
                                )
                            )
                        val shouldInstallmentOnSave = canConfigureInstallmentsOnSave && isInstallment
                        val validatedInstallmentPreview: InstallmentPreviewResult.Valid? = if (shouldInstallmentOnSave) {
                            when (val preview = InstallmentPreviewCalculator.calculate(
                                inputCents = cents,
                                installmentCount = installmentsCountText.toIntOrNull(),
                                installmentTotalMode = installmentTotalMode
                            )) {
                                is InstallmentPreviewResult.Valid -> preview
                                is InstallmentPreviewResult.Invalid -> {
                                    Toast.makeText(context, preview.reason, Toast.LENGTH_LONG).show()
                                    return@Button
                                }
                            }
                        } else null

                        if (editingExpense != null) {
                            val tokenToSend = expectedTokenState ?: run {
                                Toast.makeText(context, "Carregando dados da transação. Tente novamente.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val targetExpense = editingExpense.copy(
                                description = cleanDesc,
                                invoiceName = cleanInvoice,
                                amount = amountDouble,
                                amountCents = cents,
                                categoryId = selectedExpenseCatId,
                                paymentMethod = selectedPaymentMethod,
                                date = selectedDateMillis,
                                isRecurring = isRecurring && !editingExpense.isInstallment && validatedInstallmentPreview == null,
                                isFixed = isFixed && !editingExpense.isInstallment && validatedInstallmentPreview == null,
                                recurrenceFrequency = recurrenceFrequency,
                                creditCardId = cardObj?.id,
                                creditCardName = cardObj?.name,
                                notes = cleanNotes,
                                splitWithPerson = cleanSplit,
                                splitSharePercent = cleanSplitPct,
                                paidByName = resolvedPaidByName ?: if (!showSplitSection) null else editingExpense.paidByName
                            )
                            isSaving = true
                            coroutineScope.launch {
                                try {
                                    val res = if (validatedInstallmentPreview != null) {
                                        viewModel.convertExpenseToInstallmentsSecure(
                                            expense = targetExpense,
                                            expectedToken = tokenToSend,
                                            totalInstallments = validatedInstallmentPreview.installmentCount,
                                            installmentTotalMode = validatedInstallmentPreview.installmentTotalMode,
                                            hasReminder = hasReminder,
                                            reminderDay = remDay,
                                            reminderHour = remHour,
                                            reminderMinute = remMin,
                                            splitParticipants = builtSplitParticipants
                                        )
                                    } else {
                                        viewModel.updateExpenseSecure(
                                            expense = targetExpense,
                                            expectedToken = tokenToSend,
                                            hasReminder = hasReminder,
                                            reminderDay = remDay,
                                            reminderHour = remHour,
                                            reminderMinute = remMin,
                                            recurrenceScope = recurrenceEditScope,
                                            splitParticipants = builtSplitParticipants,
                                            expectedSiblingTokens = expectedSiblingTokensState
                                        )
                                    }
                                    when (res) {
                                        is UpdateResult.Success -> onDismiss()
                                        is UpdateResult.ConcurrencyConflict -> {
                                            isSaving = false
                                            conflictErrorMessage = "Conflito de Concorrência: este lançamento foi modificado em outra tela ou sincronização. Deseja recarregar os dados mais recentes?"
                                            isConcurrencyConflict = true
                                            showConflictDialog = true
                                        }
                                        is UpdateResult.ValidationError -> {
                                            isSaving = false
                                            conflictErrorMessage = res.reason
                                            isConcurrencyConflict = false
                                            showConflictDialog = true
                                        }
                                        is UpdateResult.EntityNotFound -> {
                                            isSaving = false
                                            conflictErrorMessage = "Registro não encontrado no banco de dados."
                                            isConcurrencyConflict = false
                                            showConflictDialog = true
                                        }
                                    }
                                } catch (ce: kotlinx.coroutines.CancellationException) {
                                    throw ce
                                } catch (e: Exception) {
                                    isSaving = false
                                    Toast.makeText(
                                        context,
                                        e.localizedMessage ?: "Falha ao salvar alterações.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } else {
                            val totalInst = validatedInstallmentPreview?.installmentCount

                            isSaving = true
                            coroutineScope.launch {
                                val res = viewModel.addExpenseCentsSecure(
                                    description = cleanDesc,
                                    invoiceName = cleanInvoice,
                                    amountCents = cents,
                                    categoryId = selectedExpenseCatId,
                                    paymentMethod = selectedPaymentMethod,
                                    date = selectedDateMillis,
                                    isRecurring = isRecurring && totalInst == null,
                                    isInstallment = totalInst != null,
                                    totalInstallments = totalInst,
                                    hasReminder = hasReminder,
                                    reminderDay = remDay,
                                    reminderHour = remHour,
                                    reminderMinute = remMin,
                                    creditCardId = cardObj?.id,
                                    creditCardName = cardObj?.name,
                                    notes = cleanNotes,
                                    isFixed = isFixed && totalInst == null,
                                    recurrenceFrequency = recurrenceFrequency,
                                    splitWithPerson = cleanSplit,
                                    splitSharePercent = cleanSplitPct,
                                    installmentTotalMode = installmentTotalMode,
                                    paidByName = resolvedPaidByName,
                                    splitParticipants = builtSplitParticipants.orEmpty(),
                                    originId = creationSessionOriginId
                                )
                                if (res.isSuccess) {
                                    onDismiss()
                                } else {
                                    isSaving = false
                                    Toast.makeText(
                                        context,
                                        res.exceptionOrNull()?.localizedMessage ?: "Falha ao salvar lançamento.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    } else {
                        val incomeCatObj = incomeCategories.find { it.id == selectedIncomeCatId }
                        val storageCatKey = incomeCatObj?.let { mapCategoryToIncomeStorageKey(it) } ?: "other"
                        val freq = if (isRecurring) recurrenceFrequency else "once"

                        if (editingIncome != null) {
                            val tokenToSend = expectedTokenState ?: run {
                                Toast.makeText(context, "Carregando dados da transação. Tente novamente.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val targetIncome = editingIncome.copy(
                                description = cleanDesc,
                                amount = amountDouble,
                                amountCents = cents,
                                date = selectedDateMillis,
                                category = storageCatKey,
                                categoryId = incomeCatObj?.id,
                                frequency = freq,
                                isRecurring = isRecurring,
                                notes = cleanNotes
                            )
                            isSaving = true
                            coroutineScope.launch {
                                try {
                                    val res = viewModel.updateIncomeSecure(
                                        income = targetIncome,
                                        expectedToken = tokenToSend,
                                        recurrenceScope = recurrenceEditScope,
                                        expectedSiblingTokens = expectedSiblingTokensState
                                    )
                                    when (res) {
                                        is UpdateResult.Success -> onDismiss()
                                        is UpdateResult.ConcurrencyConflict -> {
                                            isSaving = false
                                            conflictErrorMessage = "Conflito de Concorrência: esta receita foi modificada em outra tela ou sincronização. Deseja recarregar os dados mais recentes?"
                                            isConcurrencyConflict = true
                                            showConflictDialog = true
                                        }
                                        is UpdateResult.ValidationError -> {
                                            isSaving = false
                                            conflictErrorMessage = res.reason
                                            isConcurrencyConflict = false
                                            showConflictDialog = true
                                        }
                                        is UpdateResult.EntityNotFound -> {
                                            isSaving = false
                                            conflictErrorMessage = "Registro não encontrado no banco de dados."
                                            isConcurrencyConflict = false
                                            showConflictDialog = true
                                        }
                                    }
                                } catch (ce: kotlinx.coroutines.CancellationException) {
                                    throw ce
                                } catch (e: Exception) {
                                    isSaving = false
                                    Toast.makeText(
                                        context,
                                        e.localizedMessage ?: "Falha ao salvar alterações da receita.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } else {
                            isSaving = true
                            coroutineScope.launch {
                                val res = viewModel.addIncomeCentsSecure(
                                    description = cleanDesc,
                                    amountCents = cents,
                                    date = selectedDateMillis,
                                    category = storageCatKey,
                                    frequency = freq,
                                    isRecurring = isRecurring,
                                    notes = cleanNotes,
                                    categoryId = incomeCatObj?.id,
                                    originId = creationSessionOriginId
                                )
                                if (res.isSuccess) {
                                    onDismiss()
                                } else {
                                    isSaving = false
                                    Toast.makeText(
                                        context,
                                        res.exceptionOrNull()?.localizedMessage ?: "Falha ao salvar receita.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                },
                enabled = !isSaving && (!isEditMode || (expectedTokenState != null && expectedSiblingTokensState != null)),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("form_submit_button")
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Salvando...",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                } else {
                    Text(
                        text = saveButtonLabel(
                            isEditMode = isEditMode,
                            isExpense = mode == FormEntryMode.EXPENSE,
                            amountText = amountText,
                            cardName = if (mode == FormEntryMode.EXPENSE && selectedPaymentMethod == "credit_card") creditCards.firstOrNull { it.id == selectedCardId }?.name else null,
                            installments = if (mode == FormEntryMode.EXPENSE && selectedPaymentMethod == "credit_card" && isInstallment) installmentsCountText.toIntOrNull() else null
                        ),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
      }
    }

    if (showDeleteDialog) {
        editingExpense?.let { exp ->
            DeleteExpenseDialog(
                expense = exp,
                onDeleteOne = { viewModel.deleteExpense(exp.id); showDeleteDialog = false; onDismiss() },
                onDeletePlan = { planId -> viewModel.deleteFullInstallmentPlan(planId); showDeleteDialog = false; onDismiss() },
                onDismiss = { showDeleteDialog = false }
            )
        }
        editingIncome?.let { inc ->
            DeleteIncomeDialog(
                income = inc,
                onDelete = { viewModel.deleteIncome(inc.id); showDeleteDialog = false; onDismiss() },
                onDismiss = { showDeleteDialog = false }
            )
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = selectedDateMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { utcMillis ->
                            val utcCal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                                timeInMillis = utcMillis
                            }
                            val localCal = Calendar.getInstance().apply {
                                set(
                                    utcCal.get(Calendar.YEAR),
                                    utcCal.get(Calendar.MONTH),
                                    utcCal.get(Calendar.DAY_OF_MONTH),
                                    12,
                                    0,
                                    0
                                )
                                set(Calendar.MILLISECOND, 0)
                            }
                            selectedDateMillis = localCal.timeInMillis
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("Confirmar", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancelar")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePickerDialog) {
        val initHour = (reminderHourText.toIntOrNull() ?: 9).coerceIn(0, 23)
        val initMin = (reminderMinuteText.toIntOrNull() ?: 0).coerceIn(0, 59)
        val timePickerState = rememberTimePickerState(
            initialHour = initHour,
            initialMinute = initMin,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { showTimePickerDialog = false },
            title = {
                Text(
                    text = "Horário do Lembrete",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    TimePicker(state = timePickerState)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        reminderHourText = timePickerState.hour.toString().padStart(2, '0')
                        reminderMinuteText = timePickerState.minute.toString().padStart(2, '0')
                        showTimePickerDialog = false
                    },
                    modifier = Modifier.testTag("form_time_picker_confirm")
                ) {
                    Text("Confirmar", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePickerDialog = false }) {
                    Text("Cancelar")
                }
            },
            modifier = Modifier.testTag("form_time_picker_dialog")
        )
    }

    if (showConflictDialog) {
        AlertDialog(
            onDismissRequest = { showConflictDialog = false },
            title = {
                Text(
                    text = if (isConcurrencyConflict) "Conflito de Concorrência" else "Erro de Validação",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = conflictErrorMessage ?: "Ocorreu um erro ao salvar as alterações."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConflictDialog = false
                        // Recarrega o estado atualizado da entidade se for conflito de concorrência
                        if (isConcurrencyConflict) {
                            coroutineScope.launch {
                                if (editingExpense != null) {
                                    val snapshot = viewModel.getExpenseEditSnapshot(editingExpense.id)
                                    if (snapshot != null) {
                                        val (current, siblingTokens) = snapshot
                                        expectedTokenState = current.token
                                        expectedSiblingTokensState = siblingTokens
                                        val exp = current.data
                                        description = exp.description
                                        amountText = MoneyFormatter.formatPlainNumberFromCents(exp.effectiveCents)
                                        selectedDateMillis = exp.date
                                        selectedExpenseCatId = exp.categoryId
                                        userManuallyPickedCat = true
                                        selectedPaymentMethod = exp.paymentMethod
                                        selectedCardId = exp.creditCardId
                                        isInstallment = exp.isInstallment
                                        installmentsCountText = (exp.totalInstallments ?: 2).toString()
                                        showInvoiceName = !exp.invoiceName.isNullOrBlank()
                                        invoiceName = exp.invoiceName ?: ""
                                        isRecurring = exp.isRecurring
                                        isFixed = exp.isFixed
                                        recurrenceFrequency = exp.recurrenceFrequency
                                        showNotesSection = !exp.notes.isNullOrBlank()
                                        notes = exp.notes ?: ""
                                        showSplitSection = !exp.splitWithPerson.isNullOrBlank()
                                        splitPerson = exp.splitWithPerson ?: ""
                                        splitPercentText = exp.splitSharePercent?.toString() ?: "50"

                                        val currentSplits = viewModel.getSplitParticipantsForExpense(exp.id)
                                        if (currentSplits.isNotEmpty()) {
                                            hadLoadedMultiSplit = true
                                            showSplitSection = true
                                            useMultiParticipantSplit = true
                                            val pIdx = currentSplits.indexOfFirst { it.isPayer }.coerceAtLeast(0)
                                            payerIndex = pIdx
                                            val expectedEqual = ExpenseSplitCalculator.buildEqualSplit(
                                                expenseId = exp.id,
                                                totalCents = exp.effectiveCents,
                                                participantNames = currentSplits.map { it.participantName },
                                                payerIndex = pIdx
                                            )
                                            splitModeEqual = currentSplits.map { it.amountCents } == expectedEqual.map { it.amountCents }
                                            multiSplitRows = currentSplits.map { p ->
                                                SplitRowUiState(
                                                    name = p.participantName,
                                                    percentText = (p.shareBasisPoints / 100).toString(),
                                                    isSettled = p.isSettled,
                                                    settledAtMillis = p.settledAtMillis,
                                                    notes = p.notes
                                                )
                                            }
                                        } else {
                                            hadLoadedMultiSplit = false
                                            useMultiParticipantSplit = false
                                            multiSplitRows = listOf(
                                                SplitRowUiState(name = "Você", percentText = "50"),
                                                SplitRowUiState(name = "", percentText = "50")
                                            )
                                        }
                                    }
                                } else if (editingIncome != null) {
                                    val snapshot = viewModel.getIncomeEditSnapshot(editingIncome.id)
                                    if (snapshot != null) {
                                        val (current, siblingTokens) = snapshot
                                        expectedTokenState = current.token
                                        expectedSiblingTokensState = siblingTokens
                                        val inc = current.data
                                        description = inc.description
                                        amountText = MoneyFormatter.formatPlainNumberFromCents(inc.effectiveCents)
                                        selectedDateMillis = inc.date
                                        selectedIncomeCatId = inc.categoryId ?: incomeCategories.find {
                                            it.name.equals(inc.category, ignoreCase = true) || mapCategoryToIncomeStorageKey(it).equals(inc.category, ignoreCase = true)
                                        }?.id ?: incomeCategories.firstOrNull()?.id
                                        isRecurring = inc.isRecurring
                                        recurrenceFrequency = if (inc.frequency != "once") inc.frequency else "monthly"
                                        showNotesSection = !inc.notes.isNullOrBlank()
                                        notes = inc.notes ?: ""
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("form_conflict_confirm_button")
                ) {
                    Text(if (isConcurrencyConflict) "Recarregar Dados" else "Entendido")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showConflictDialog = false },
                    modifier = Modifier.testTag("form_conflict_dismiss_button")
                ) {
                    Text("Fechar")
                }
            },
            modifier = Modifier.testTag("form_conflict_dialog")
        )
    }
}


// ─────────────────────────────────────────────────────────────────────────────
//  Componentes visuais do formulário de lançamento (redesign 2.2)
// ─────────────────────────────────────────────────────────────────────────────

private val QUICK_INSTALLMENTS = listOf(2, 3, 6, 10, 12)

private data class FormOptionSpec(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val selected: Boolean,
    val tag: String,
    val onClick: () -> Unit
)

@Composable
internal fun FormSectionCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val financeColors = LocalFinanceColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surface)
            .animateContentSize(FinanceMotion.snappy())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
            trailing?.invoke()
        }
        content()
    }
}

/** Alternador Despesa/Receita com pílula deslizante colorida. */
@Composable
private fun FormTypeToggle(isExpense: Boolean, onSelect: (Boolean) -> Unit) {
    val financeColors = LocalFinanceColors.current
    val position by animateFloatAsState(if (isExpense) 0f else 1f, FinanceMotion.bouncy(), label = "type_toggle")
    val pillColor = if (LocalIsDarkTheme.current) financeColors.elevatedSurface else MaterialTheme.colorScheme.surface
    val segment = 96.dp
    Box(
        modifier = Modifier
            .width(segment * 2 + 6.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (LocalIsDarkTheme.current) MaterialTheme.colorScheme.surface else financeColors.divider)
            .padding(3.dp)
    ) {
        Box(
            Modifier
                .width(segment)
                .fillMaxHeight()
                .graphicsLayer { translationX = segment.toPx() * position }
                .clip(RoundedCornerShape(999.dp))
                .background(pillColor)
        )
        Row(Modifier.fillMaxSize()) {
            listOf(true to "Despesa", false to "Receita").forEach { (expense, label) ->
                val selected = expense == isExpense
                val fg by animateColorAsState(
                    if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    tween(220), label = "type_fg_$label"
                )
                Box(
                    modifier = Modifier
                        .width(segment)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(expense) }),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = fg, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun CategoryTile(
    emoji: String,
    name: String,
    color: androidx.compose.ui.graphics.Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) color else color.copy(alpha = 0.13f), tween(220), label = "cat_bg")
    val scale by animateFloatAsState(if (selected) 1.06f else 1f, FinanceMotion.bouncy(), label = "cat_scale")
    Column(
        modifier = modifier
            .pressScale(interaction, 0.92f)
            .clip(RoundedCornerShape(14.dp))
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(RoundedCornerShape(15.dp))
                .background(bg),
            contentAlignment = Alignment.Center
        ) {
            Text(emoji, fontSize = 21.sp)
        }
        Text(
            text = name,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SelectableTile(
    emoji: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) scheme.primaryContainer else financeColors.subtleSurface, tween(220), label = "tile_bg")
    val border by animateColorAsState(if (selected) scheme.primary else financeColors.cardBorder, tween(220), label = "tile_border")
    Column(
        modifier = modifier
            .pressScale(interaction, 0.94f)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, border, RoundedCornerShape(16.dp))
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(emoji, fontSize = 20.sp)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MiniCreditCard(
    name: String,
    subtitle: String,
    color: androidx.compose.ui.graphics.Color?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val base = color ?: financeColors.subtleSurface
    val ink = if (color == null) scheme.onSurface else androidx.compose.ui.graphics.Color.White
    val ringColor by animateColorAsState(if (selected) scheme.primary else androidx.compose.ui.graphics.Color.Transparent, tween(200), label = "card_ring")
    Box(
        modifier = modifier
            .pressScale(interaction, 0.94f)
            .border(2.dp, ringColor, RoundedCornerShape(16.dp))
            .padding(3.dp)
            .width(118.dp)
            .height(70.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(
                base
            )
            .then(if (color == null) Modifier.border(1.dp, financeColors.cardBorder, RoundedCornerShape(13.dp)) else Modifier)
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(10.dp)
    ) {
        Icon(
            if (color == null) Icons.Filled.Close else Icons.Filled.CreditCard,
            contentDescription = null,
            tint = ink.copy(alpha = 0.85f),
            modifier = Modifier.size(16.dp).align(Alignment.TopStart)
        )
        if (selected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(16.dp).align(Alignment.TopEnd)
            )
        }
        Column(Modifier.align(Alignment.BottomStart)) {
            Text(name, color = ink, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(subtitle, color = ink.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}

@Composable
internal fun FormPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    val financeColors = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) scheme.primary else financeColors.subtleSurface, tween(200), label = "pill_bg")
    val fg by animateColorAsState(if (selected) scheme.onPrimary else scheme.onSurface, tween(200), label = "pill_fg")
    val border by animateColorAsState(if (selected) scheme.primary else financeColors.cardBorder, tween(200), label = "pill_border")
    Row(
        modifier = modifier
            .pressScale(interaction, 0.92f)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Text(text, color = fg, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
    }
}

/** Alternador de 2+ opções com pílula deslizante (mantém as testTags originais). */
@Composable
internal fun FormSegmented(
    options: List<String>,
    tags: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val position by animateFloatAsState(selectedIndex.toFloat(), FinanceMotion.bouncy(), label = "seg_pos")
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(financeColors.subtleSurface)
            .border(1.dp, financeColors.cardBorder, RoundedCornerShape(14.dp))
            .padding(3.dp)
    ) {
        val segment = maxWidth / options.size
        Box(
            Modifier
                .width(segment)
                .fillMaxHeight()
                .graphicsLayer { translationX = segment.toPx() * position }
                .clip(RoundedCornerShape(11.dp))
                .background(if (LocalIsDarkTheme.current) androidx.compose.ui.graphics.Color(0xFF545458) else scheme.surface)
                .border(1.dp, financeColors.cardBorder, RoundedCornerShape(11.dp))
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                val selected = i == selectedIndex
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(11.dp))
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(i) })
                        .testTag(tags.getOrElse(i) { "form_segment_$i" }),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                        color = if (selected) scheme.onSurface else scheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun OptionTile(spec: FormOptionSpec, modifier: Modifier = Modifier) {
    val financeColors = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (spec.selected) scheme.primaryContainer else financeColors.subtleSurface, tween(220), label = "opt_bg")
    val fg by animateColorAsState(if (spec.selected) scheme.onPrimaryContainer else scheme.onSurface, tween(220), label = "opt_fg")
    Column(
        modifier = modifier
            .pressScale(interaction, 0.93f)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .then(if (spec.selected) Modifier.border(1.5.dp, scheme.primary, RoundedCornerShape(16.dp)) else Modifier)
            .toggleable(value = spec.selected, interactionSource = interaction, indication = ripple(), role = Role.Checkbox, onValueChange = { spec.onClick() })
            .padding(vertical = 10.dp)
            .testTag(spec.tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(spec.icon, contentDescription = null, tint = if (spec.selected) scheme.primary else fg, modifier = Modifier.size(20.dp))
        Text(spec.label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = fg, maxLines = 1)
    }
}

private fun saveButtonLabel(
    isEditMode: Boolean,
    isExpense: Boolean,
    amountText: String,
    cardName: String?,
    installments: Int?
): String {
    if (isEditMode) return "Salvar alterações"
    val cents = MoneyFormatter.parseFlexibleToCents(amountText)
    val base = if (isExpense) "Salvar despesa" else "Salvar receita"
    val parts = mutableListOf<String>()
    if (cardName != null && installments != null && installments >= 2) parts += "$cardName ${installments}x"
    else if (cents != null && cents > 0L) parts += MoneyFormatter.formatCents(cents)
    return if (parts.isEmpty()) base else base + " · " + parts.joinToString(" · ")
}
