package com.example.ui.transactions

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import com.example.database.Expense
import com.example.database.Income

/** Confirmação única de exclusão de despesa, usada no Extrato e na edição. */
@Composable
fun DeleteExpenseDialog(
    expense: Expense,
    onDeleteOne: () -> Unit,
    onDeletePlan: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val planId = expense.masterExpenseId.takeIf { expense.isInstallment }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Excluir despesa?") },
        text = {
            Text(
                when {
                    planId != null -> "“${expense.description}” é parcelada. Exclua só esta parcela ou o parcelamento inteiro."
                    expense.isRecurring -> "“${expense.description}” é recorrente. Excluir também encerra a recorrência."
                    else -> "“${expense.description}” será removida do extrato."
                }
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                DestructiveButton(if (expense.isInstallment) "Excluir esta parcela" else "Excluir", onDeleteOne)
                if (planId != null) {
                    DestructiveButton("Excluir todo o parcelamento") { onDeletePlan(planId) }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

@Composable
fun DeleteIncomeDialog(income: Income, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Excluir receita?") },
        text = { Text("“${income.description}” será removida do extrato.") },
        confirmButton = { DestructiveButton("Excluir", onDelete) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

/** Botão de texto em vermelho para ações que apagam dados. */
@Composable
fun DestructiveButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    ) { Text(label, fontWeight = FontWeight.SemiBold) }
}
