package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.database.CreditCard
import com.example.database.Expense
import com.example.domain.InstallmentPreviewResult
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.domain.simulateInvoices
import com.example.ui.theme.LocalValuesHidden

@Composable
fun InvoiceSimulationPanel(
    preview: InstallmentPreviewResult.Valid,
    firstMonth: String,
    card: CreditCard?,
    expenses: List<Expense>,
    onCompare: (Int) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var showAll by rememberSaveable(preview.installmentCount) { mutableStateOf(false) }
    val hidden = LocalValuesHidden.current
    OutlinedButton(onClick = { open = !open }, modifier = Modifier.testTag("toggle_invoice_simulator")) {
        Text(if (open) "Fechar simulação" else "Simular faturas")
    }
    if (!open) return
    val invoices = remember(firstMonth, preview.perInstallmentCents, card, expenses) {
        simulateInvoices(firstMonth, preview.perInstallmentCents, card, expenses)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(card?.name ?: "Compras sem cartão vinculado", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(3, 6).forEach { count ->
                FilterChip(
                    selected = preview.installmentCount == count,
                    onClick = { onCompare(count) },
                    label = { Text("Em ${count}×") },
                    modifier = Modifier.testTag("simulate_${count}x")
                )
            }
        }
        invoices.take(if (showAll) invoices.size else 3).forEach { invoice ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(PtBrDateUtils.formatMonthYearLong(invoice.month), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${MoneyFormatter.formatCents(invoice.existingCents, hidden)} + ${MoneyFormatter.formatCents(invoice.addedCents, hidden)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val total = runCatching { invoice.projectedCents }.getOrNull()
                Text(total?.let { MoneyFormatter.formatCents(it, hidden) } ?: "Acima do limite",
                    fontWeight = FontWeight.SemiBold)
            }
        }
        if (invoices.size > 3) {
            TextButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) "Mostrar menos" else "Ver as ${invoices.size} faturas")
            }
        }
    }
}
