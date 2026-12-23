package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.database.Category
import com.example.domain.InstallmentPreviewCalculator
import com.example.domain.InstallmentPreviewResult
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.nubank.NubankConfidenceLevel
import com.example.nubank.canCreateTransaction
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankPendingQueueStore
import com.example.nubank.PendingBankNotification
import com.example.ui.designsystem.CategoryBadge
import com.example.ui.designsystem.DisclosureChevron
import com.example.ui.designsystem.DividedRows
import com.example.ui.designsystem.GroupCornerRadius
import com.example.ui.designsystem.InsetDivider
import com.example.ui.forms.FormPill
import com.example.ui.forms.FormSectionCard
import com.example.ui.forms.FormSegmented
import com.example.ui.settings.SheetCloseButton
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.transactions.DestructiveButton

data class NubankReviewConfirmOptions(
    val customCents: Long? = null,
    val customDescription: String? = null,
    val customInvoiceName: String? = null,
    val customPaymentMethod: String? = null,
    val categoryId: Long? = null,
    val isInstallment: Boolean = false,
    val totalInstallments: Int? = null,
    val installmentTotalMode: Boolean = false
)

private data class NotificationReviewDraft(
    val desc: String,
    val descEdited: Boolean,
    val invoiceName: String,
    val invoiceNameEdited: Boolean,
    val amount: String,
    val amountEdited: Boolean,
    val paymentMethod: String,
    val paymentMethodEdited: Boolean,
    val selectedCategoryId: Long?,
    val categoryEdited: Boolean,
    val isInstallment: Boolean,
    val installmentsCountText: String,
    val installmentTotalMode: Boolean
) {
    companion object {
        fun from(item: PendingBankNotification): NotificationReviewDraft {
            val p = item.parsedMovement
            return NotificationReviewDraft(
                desc = p.description ?: "",
                descEdited = false,
                invoiceName = p.invoiceNameSuggested ?: "",
                invoiceNameEdited = false,
                amount = p.amountCents?.let { MoneyFormatter.formatPlainNumberFromCents(it) } ?: "",
                amountEdited = false,
                paymentMethod = p.paymentMethodSuggested ?: "credit_card",
                paymentMethodEdited = false,
                selectedCategoryId = null,
                categoryEdited = false,
                isInstallment = false,
                installmentsCountText = "2",
                installmentTotalMode = true
            )
        }
    }
}

private val NotificationDraftsMapSaver = listSaver<SnapshotStateMap<String, NotificationReviewDraft>, Any>(
    save = { map ->
        val encoded = ArrayList<Any>(map.size * 14)
        for ((key, value) in map) {
            encoded.add(key)
            encoded.add(value.desc)
            encoded.add(value.descEdited)
            encoded.add(value.invoiceName)
            encoded.add(value.invoiceNameEdited)
            encoded.add(value.amount)
            encoded.add(value.amountEdited)
            encoded.add(value.paymentMethod)
            encoded.add(value.paymentMethodEdited)
            encoded.add(value.selectedCategoryId ?: -1L)
            encoded.add(value.categoryEdited)
            encoded.add(value.isInstallment)
            encoded.add(value.installmentsCountText)
            encoded.add(value.installmentTotalMode)
        }
        encoded
    },
    restore = { list ->
        val map = mutableStateMapOf<String, NotificationReviewDraft>()
        var idx = 0
        while (idx + 13 < list.size) {
            val key = list[idx] as String
            val rawCategoryId = (list[idx + 9] as? Long) ?: -1L
            val draft = NotificationReviewDraft(
                desc = list[idx + 1] as String,
                descEdited = list[idx + 2] as Boolean,
                invoiceName = list[idx + 3] as String,
                invoiceNameEdited = list[idx + 4] as Boolean,
                amount = list[idx + 5] as String,
                amountEdited = list[idx + 6] as Boolean,
                paymentMethod = list[idx + 7] as String,
                paymentMethodEdited = list[idx + 8] as Boolean,
                selectedCategoryId = rawCategoryId.takeIf { it > 0L },
                categoryEdited = list[idx + 10] as Boolean,
                isInstallment = list[idx + 11] as Boolean,
                installmentsCountText = list[idx + 12] as String,
                installmentTotalMode = list[idx + 13] as Boolean
            )
            map[key] = draft
            idx += 14
        }
        map
    }
)

private fun isIncomeMovementType(type: NubankMovementType): Boolean {
    return type == NubankMovementType.PIX_RECEIVED ||
        type == NubankMovementType.TRANSFER_RECEIVED ||
        type == NubankMovementType.REFUND
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NubankPendingReviewDialog(
    pendingList: List<PendingBankNotification>,
    onConfirm: (PendingBankNotification, customCents: Long?, customDesc: String?, customInvoiceName: String?, customPaymentMethod: String?) -> Unit = { _, _, _, _, _ -> },
    onDiscard: (PendingBankNotification) -> Unit,
    onDismiss: () -> Unit,
    focusedItemId: String? = null,
    integrityState: NubankPendingQueueStore.QueueIntegrityState = NubankPendingQueueStore.QueueIntegrityState.HealthyEmpty,
    onRetryRecovery: (() -> Unit)? = null,
    expenseCategories: List<Category> = emptyList(),
    suggestCategoryForDescription: (String) -> Category? = { null },
    onConfirmWithOptions: ((PendingBankNotification, NubankReviewConfirmOptions) -> Unit)? = null
) {
    val financeColors = LocalFinanceColors.current
    val drafts = rememberSaveable(saver = NotificationDraftsMapSaver) {
        mutableStateMapOf()
    }
    var categoryDropdownItemId by remember { mutableStateOf<String?>(null) }

    fun resolveEffectiveCategory(item: PendingBankNotification, draft: NotificationReviewDraft): Category? {
        if (isIncomeMovementType(item.parsedMovement.movementType) || expenseCategories.isEmpty()) return null
        if (draft.categoryEdited && draft.selectedCategoryId != null) {
            expenseCategories.firstOrNull { it.id == draft.selectedCategoryId }?.let { return it }
        }
        val queryDesc = draft.desc.ifBlank { item.parsedMovement.description ?: "" }
        val suggested = suggestCategoryForDescription(queryDesc)
            ?.takeIf { s -> expenseCategories.any { it.id == s.id } }
        return suggested ?: expenseCategories.firstOrNull()
    }

    fun dispatchConfirm(item: PendingBankNotification, draft: NotificationReviewDraft) {
        val p = item.parsedMovement
        if (!p.movementType.canCreateTransaction) return
        val isIncome = isIncomeMovementType(p.movementType)
        val effectiveMethod = if (draft.paymentMethodEdited) {
            draft.paymentMethod
        } else {
            p.paymentMethodSuggested ?: "credit_card"
        }
        val isCreditEligible = !isIncome &&
            p.movementType == NubankMovementType.CREDIT_PURCHASE &&
            effectiveMethod == "credit_card"

        val customCents = if (draft.amountEdited) {
            MoneyFormatter.parseFlexibleToCents(draft.amount)
        } else null
        val customDesc = if (draft.descEdited) {
            draft.desc.trim().ifBlank { null }
        } else null
        val customInvoice = if (draft.invoiceNameEdited) {
            draft.invoiceName.trim()
        } else null
        val customMethod = if (draft.paymentMethodEdited) {
            draft.paymentMethod
        } else null
        val resolvedCategoryId = if (!isIncome) {
            resolveEffectiveCategory(item, draft)?.id
        } else null

        val effectiveCents = customCents ?: p.amountCents
        val parsedCount = draft.installmentsCountText.toIntOrNull()
        val applyInstallments = isCreditEligible && draft.isInstallment
        val installmentTotal = if (applyInstallments) {
            val check = InstallmentPreviewCalculator.calculate(
                inputCents = effectiveCents,
                installmentCount = parsedCount,
                installmentTotalMode = draft.installmentTotalMode
            )
            if (check !is InstallmentPreviewResult.Valid) return
            check.installmentCount
        } else null

        val options = NubankReviewConfirmOptions(
            customCents = customCents,
            customDescription = customDesc,
            customInvoiceName = customInvoice,
            customPaymentMethod = customMethod,
            categoryId = resolvedCategoryId,
            isInstallment = applyInstallments,
            totalInstallments = installmentTotal,
            installmentTotalMode = if (applyInstallments) draft.installmentTotalMode else false
        )

        if (onConfirmWithOptions != null) {
            onConfirmWithOptions(item, options)
        } else {
            onConfirm(item, customCents, customDesc, customInvoice, customMethod)
        }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val lastConfirm = remember { mutableStateOf<Pair<String?, Long>>(null to 0L) }
    var discardTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable(focusedItemId) { mutableStateOf(focusedItemId) }
    val activeList = remember(pendingList) { pendingList.filter { !it.isDiscarded && !it.isConfirmed } }
    val currentItem = activeList.firstOrNull { it.id == selectedId } ?: activeList.firstOrNull()
    // Fixa a compra aberta: a chegada de outro aviso não troca o que está sendo editado.
    LaunchedEffect(currentItem?.id) { currentItem?.let { selectedId = it.id } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.statusBarsPadding().padding(top = 6.dp).testTag("nubank_pending_review_dialog")
    ) {
        // "Voltar" recolhe o teclado primeiro; só depois fecha a revisão.
        val keyboardOpen = WindowInsets.isImeVisible
        BackHandler { if (keyboardOpen) keyboard?.hide() else onDismiss() }

        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when (currentItem?.parsedMovement?.movementType) {
                        NubankMovementType.PIX_RECEIVED, NubankMovementType.TRANSFER_RECEIVED,
                        NubankMovementType.REFUND -> "Revisar entrada"
                        NubankMovementType.PIX_SENT, NubankMovementType.TRANSFER_SENT -> "Revisar gasto"
                        else -> "Revisar compra"
                    },
                    style = MaterialTheme.typography.headlineSmall
                )
                Box(Modifier.testTag("close_nubank_review_btn")) { SheetCloseButton("Fechar revisão", onDismiss) }
            }

            when {
                currentItem != null -> {
                    val item = currentItem
                    val draft = drafts[item.id] ?: NotificationReviewDraft.from(item)
                    val p = item.parsedMovement
                    val canCreate = p.movementType.canCreateTransaction
                    val isIncome = isIncomeMovementType(p.movementType)
                    val method = if (draft.paymentMethodEdited) draft.paymentMethod
                        else p.paymentMethodSuggested ?: "credit_card"
                    val creditEligible = !isIncome &&
                        p.movementType == NubankMovementType.CREDIT_PURCHASE && method == "credit_card"
                    val cents = if (draft.amountEdited) MoneyFormatter.parseFlexibleToCents(draft.amount) else p.amountCents
                    val preview = if (creditEligible && draft.isInstallment) {
                        InstallmentPreviewCalculator.calculate(
                            inputCents = cents,
                            installmentCount = draft.installmentsCountText.toIntOrNull(),
                            installmentTotalMode = draft.installmentTotalMode
                        )
                    } else null
                    fun edit(change: NotificationReviewDraft.() -> NotificationReviewDraft) {
                        drafts[item.id] = (drafts[item.id] ?: NotificationReviewDraft.from(item)).change()
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(key(item.id) { rememberScrollState() })
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 16.dp)
                            .testTag("nubank_card_${item.id}"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Valor, descrição e nome na fatura
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(GroupCornerRadius))
                                .background(MaterialTheme.colorScheme.surface)
                        ) {
                            Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 12.dp)) {
                                val whenText = p.timestampMillis?.let { " · " + PtBrDateUtils.formatFriendlyDay(it) }.orEmpty()
                                Text(
                                    movementLabel(p.movementType, p.confidenceLevel) + whenText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                AmountField(
                                    value = draft.amount,
                                    enabled = canCreate,
                                    onValueChange = { edit { copy(amount = it, amountEdited = true) } },
                                    tag = "nubank_modal_amount_input_${item.id}"
                                )
                            }
                            InsetDivider(startIndent = 18.dp)
                            LabeledField(
                                label = "Descrição",
                                value = draft.desc,
                                placeholder = "O que foi?",
                                enabled = canCreate,
                                onValueChange = { edit { copy(desc = it, descEdited = true) } },
                                tag = "nubank_desc_input_${item.id}"
                            )
                            if (canCreate) {
                                InsetDivider(startIndent = 18.dp)
                                LabeledField(
                                    label = "Na fatura",
                                    value = draft.invoiceName,
                                    placeholder = "Opcional",
                                    enabled = true,
                                    onValueChange = { edit { copy(invoiceName = it, invoiceNameEdited = true) } },
                                    tag = "nubank_invoice_input_${item.id}"
                                )
                            }
                        }

                        if (item.isPossibleDuplicate) {
                            ReviewNotice("Parece repetida. Confira se ela já não está no extrato.", financeColors.warning)
                        } else if (!canCreate) {
                            ReviewNotice("Nada foi cobrado. Este aviso não vira lançamento.", MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (p.confidenceLevel == NubankConfidenceLevel.LOW || p.confidenceLevel == NubankConfidenceLevel.UNRECOGNIZED) {
                            ReviewNotice("Não reconheci todos os dados. Confira antes de confirmar.", financeColors.warning)
                        }

                        if (canCreate) {
                            val category = resolveEffectiveCategory(item, draft)
                            val isCardPurchase = p.movementType == NubankMovementType.CREDIT_PURCHASE ||
                                p.movementType == NubankMovementType.DEBIT_PURCHASE
                            if (category != null) {
                                CategoryRow(
                                    item = item,
                                    category = category,
                                    suggested = !draft.categoryEdited,
                                    categories = expenseCategories,
                                    expanded = categoryDropdownItemId == item.id,
                                    onExpandedChange = { categoryDropdownItemId = if (it) item.id else null },
                                    onSelect = { cat ->
                                        edit { copy(selectedCategoryId = cat.id, categoryEdited = true) }
                                        categoryDropdownItemId = null
                                    }
                                )
                            }
                            if (isCardPurchase) {
                                FormSectionCard(title = "Forma de pagamento") {
                                    FormSegmented(
                                        options = listOf("Crédito", "Pix ou débito"),
                                        tags = listOf("nubank_method_credit_${item.id}", "nubank_method_debit_${item.id}"),
                                        selectedIndex = if (method == "credit_card") 0 else 1,
                                        onSelect = {
                                            edit {
                                                copy(
                                                    paymentMethod = if (it == 0) "credit_card" else "pix_debit",
                                                    paymentMethodEdited = true
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                            if (creditEligible) {
                                FormSectionCard(
                                    title = "Compra parcelada",
                                    trailing = {
                                        Switch(
                                            checked = draft.isInstallment,
                                            onCheckedChange = { edit { copy(isInstallment = it) } },
                                            modifier = Modifier.testTag("nubank_installment_switch_${item.id}")
                                        )
                                    }
                                ) {
                                    if (draft.isInstallment) {
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            listOf(2, 3, 4, 6, 10, 12).forEach { count ->
                                                FormPill(
                                                    text = "${count}x",
                                                    selected = draft.installmentsCountText == count.toString(),
                                                    onClick = { edit { copy(installmentsCountText = count.toString()) } }
                                                )
                                            }
                                        }
                                        OutlinedTextField(
                                            value = draft.installmentsCountText,
                                            onValueChange = { text ->
                                                edit { copy(installmentsCountText = text.filter(Char::isDigit).take(2)) }
                                            },
                                            label = { Text("Parcelas (2 a 48)") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            singleLine = true,
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier.fillMaxWidth().testTag("nubank_installment_count_${item.id}")
                                        )
                                        FormSegmented(
                                            options = listOf("É o valor total", "É cada parcela"),
                                            tags = listOf(
                                                "nubank_installment_mode_total_${item.id}",
                                                "nubank_installment_mode_single_${item.id}"
                                            ),
                                            selectedIndex = if (draft.installmentTotalMode) 0 else 1,
                                            onSelect = { edit { copy(installmentTotalMode = it == 0) } }
                                        )
                                        preview?.let {
                                            InstallmentPreviewBanner(it, testTagPrefix = "nubank_installment_preview_${item.id}")
                                        }
                                    }
                                }
                            }
                        }

                        val original = listOfNotNull(p.rawTitle, p.rawText).filter { it.isNotBlank() }.joinToString("\n")
                        if (original.isNotBlank()) {
                            FormSectionCard(title = "Aviso do Nubank") {
                                Text(
                                    original,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        val others = activeList.filter { it.id != item.id }
                        if (others.isNotEmpty()) {
                            FormSectionCard(title = if (others.size == 1) "Mais 1 para revisar" else "Mais ${others.size} para revisar") {
                                DividedRows(others, startIndent = 0.dp) { other ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 52.dp)
                                            .clickable(role = Role.Button) { keyboard?.hide(); selectedId = other.id }
                                            .testTag("nubank_other_${other.id}"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Text(
                                            drafts[other.id]?.desc?.ifBlank { null } ?: other.parsedMovement.description ?: "Sem descrição",
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            other.parsedMovement.amountCents?.let(MoneyFormatter::formatCents) ?: "Sem valor",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        DisclosureChevron()
                                    }
                                }
                            }
                        }
                    }

                    // Ações sempre à mão.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (canCreate) {
                            TextButton(
                                onClick = { discardTargetId = item.id },
                                modifier = Modifier.height(54.dp).testTag("discard_nubank_${item.id}")
                            ) {
                                Text("Descartar", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                            }
                            Button(
                                onClick = {
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    val repeated = lastConfirm.value.let { it.first == item.id && now - it.second < 1500L }
                                    if (!repeated) {
                                        lastConfirm.value = item.id to now
                                        keyboard?.hide()
                                        dispatchConfirm(item, drafts[item.id] ?: NotificationReviewDraft.from(item))
                                    }
                                },
                                enabled = cents != null && cents > 0L && (preview == null || preview is InstallmentPreviewResult.Valid),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).height(54.dp).testTag("confirm_nubank_${item.id}")
                            ) {
                                Text(
                                    "Confirmar" + (cents?.takeIf { it > 0L }?.let { " · " + MoneyFormatter.formatCents(it) } ?: ""),
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Button(
                                onClick = { onDiscard(item) },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).height(54.dp).testTag("archive_nubank_${item.id}")
                            ) { Text("Arquivar aviso", style = MaterialTheme.typography.titleSmall) }
                        }
                    }
                }

                integrityState is NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired -> {
                    ReviewMessage(
                        icon = Icons.Filled.Warning,
                        tint = MaterialTheme.colorScheme.error,
                        title = "Não consegui abrir a fila de compras",
                        text = "Nada foi apagado: o arquivo original está guardado. (${integrityState.reason.name})",
                        modifier = Modifier.testTag("nubank_dialog_recovery_required")
                    ) {
                        if (onRetryRecovery != null) {
                            Button(
                                onClick = onRetryRecovery,
                                shape = CircleShape,
                                modifier = Modifier.testTag("nubank_dialog_retry_recovery_btn")
                            ) { Text("Tentar de novo") }
                        }
                    }
                }

                else -> ReviewMessage(
                    icon = Icons.Filled.CheckCircle,
                    tint = financeColors.income,
                    title = "Tudo revisado",
                    text = "As próximas compras do Nubank aparecem aqui."
                )
            }
        }
    }

    activeList.firstOrNull { it.id == discardTargetId }?.let { target ->
        AlertDialog(
            onDismissRequest = { discardTargetId = null },
            title = { Text("Descartar aviso?") },
            text = { Text("“${target.parsedMovement.description ?: "Este aviso"}” sai da revisão e não entra no extrato.") },
            confirmButton = {
                DestructiveButton("Descartar") {
                    discardTargetId = null
                    drafts.remove(target.id)
                    onDiscard(target)
                }
            },
            dismissButton = { TextButton(onClick = { discardTargetId = null }) { Text("Cancelar") } }
        )
    }
}

private fun movementLabel(type: NubankMovementType, confidence: NubankConfidenceLevel): String = when {
    confidence == NubankConfidenceLevel.UNRECOGNIZED -> "Aviso não reconhecido"
    else -> when (type) {
        NubankMovementType.CREDIT_PURCHASE -> "Compra no crédito"
        NubankMovementType.DEBIT_PURCHASE -> "Compra no débito"
        NubankMovementType.PIX_SENT -> "Pix enviado"
        NubankMovementType.PIX_RECEIVED -> "Pix recebido"
        NubankMovementType.TRANSFER_SENT -> "Transferência enviada"
        NubankMovementType.TRANSFER_RECEIVED -> "Transferência recebida"
        NubankMovementType.REFUND -> "Estorno"
        NubankMovementType.PURCHASE_REVERSED -> "Compra cancelada"
        NubankMovementType.PURCHASE_DECLINED -> "Compra recusada"
        NubankMovementType.INFORMATIVE_NO_MOVEMENT -> "Aviso"
    }
}

@Composable
private fun AmountField(value: String, enabled: Boolean, onValueChange: (String) -> Unit, tag: String) {
    val scheme = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.displayMedium.copy(color = scheme.onSurface)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        textStyle = style,
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        decorationBox = { field ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("R$ ", style = MaterialTheme.typography.headlineSmall, color = scheme.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text("0,00", style = style, color = scheme.outline)
                    field()
                }
            }
        }
    )
}

@Composable
private fun LabeledField(
    label: String,
    value: String,
    placeholder: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    tag: String
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        interactionSource = interaction,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        decorationBox = { field ->
            Row(
                Modifier.heightIn(min = 52.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.width(84.dp)
                )
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = scheme.outline)
                    field()
                }
                // Como no iPhone: o X aparece enquanto se edita e apaga tudo de uma vez.
                androidx.compose.animation.AnimatedVisibility(
                    visible = enabled && focused && value.isNotEmpty(),
                    enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.6f),
                    exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.6f)
                ) {
                    Box(
                        Modifier
                            .padding(start = 6.dp)
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClickLabel = "Apagar") { onValueChange("") }
                            .testTag("${tag}_clear"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Cancel,
                            contentDescription = "Apagar $label",
                            tint = scheme.outline,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun CategoryRow(
    item: PendingBankNotification,
    category: Category,
    suggested: Boolean,
    categories: List<Category>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (Category) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(GroupCornerRadius))
                .background(scheme.surface)
                .clickable(onClickLabel = "Trocar categoria", role = Role.DropdownList) { onExpandedChange(true) }
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("nubank_category_selector_${item.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CategoryBadge(emoji = resolveCategoryEmoji(category), color = parseCategoryColor(category.color))
            Column(Modifier.weight(1f)) {
                Text(
                    category.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("nubank_category_selected_label_${item.id}")
                )
                Text(
                    if (suggested) "Categoria sugerida" else "Categoria",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
            Icon(Icons.Filled.UnfoldMore, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            modifier = Modifier.testTag("nubank_category_menu_${item.id}")
        ) {
            categories.forEach { cat ->
                DropdownMenuItem(
                    text = { Text("${resolveCategoryEmoji(cat)}  ${cat.name}", style = MaterialTheme.typography.bodyLarge) },
                    trailingIcon = if (cat.id == category.id) {
                        { Icon(Icons.Filled.Check, contentDescription = "Escolhida", tint = scheme.primary, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = { onSelect(cat) },
                    modifier = Modifier.testTag("nubank_category_option_${item.id}_${cat.id}")
                )
            }
        }
    }
}

@Composable
private fun ReviewNotice(text: String, color: Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Filled.Info, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun ReviewMessage(
    icon: ImageVector,
    tint: Color,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {}
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(48.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        action()
    }
}
