package com.example.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.database.CreditCard
import com.example.database.PaymentMethodConfig
import com.example.domain.MoneyFormatter
import com.example.ui.components.CATEGORY_COLOR_OPTIONS
import com.example.ui.components.parseCategoryColor
import java.util.Locale

@Composable
fun CreditCardEditorDialog(
    editingCard: CreditCard? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, color: String, closingDay: Int?, dueDay: Int?, limitCents: Long?) -> Unit
) {
    var name by remember { mutableStateOf(editingCard?.name ?: "") }
    var colorHex by remember { mutableStateOf(editingCard?.color ?: "#7654D6") }
    var closingDayText by remember { mutableStateOf(editingCard?.closingDay?.toString() ?: "") }
    var dueDayText by remember { mutableStateOf(editingCard?.dueDay?.toString() ?: "") }
    var limitText by remember {
        mutableStateOf(
            editingCard?.creditLimitCents?.takeIf { it > 0L }?.let { MoneyFormatter.formatPlainNumberFromCents(it) } ?: ""
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (editingCard == null) "Novo Cartão de Crédito" else "Editar Cartão",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nome do cartão") },
                    placeholder = { Text("Ex: Nubank Ultravioleta, Itaú") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = closingDayText,
                        onValueChange = { closingDayText = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("Dia fechamento") },
                        placeholder = { Text("Ex: 25") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = dueDayText,
                        onValueChange = { dueDayText = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("Dia vencimento") },
                        placeholder = { Text("Ex: 05") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = limitText,
                    onValueChange = { limitText = it },
                    label = { Text("Limite total (opcional, R$)") },
                    placeholder = { Text("Ex: 8.000,00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Cor do cartão",
                    style = MaterialTheme.typography.labelMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CATEGORY_COLOR_OPTIONS.forEach { option ->
                        val selected = colorHex.equals(option, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(parseCategoryColor(option))
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                    shape = CircleShape
                                )
                                .clickable { colorHex = option }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank()) {
                        val closing = closingDayText.toIntOrNull()?.takeIf { it in 1..31 }
                        val due = dueDayText.toIntOrNull()?.takeIf { it in 1..31 }
                        val limitCents = MoneyFormatter.parseFlexibleToCents(limitText)?.takeIf { it > 0L }
                        onSave(name.trim(), colorHex, closing, due, limitCents)
                    }
                }
            ) {
                Text("Salvar Cartão", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}

@Composable
fun PaymentMethodsManagerDialog(
    paymentMethods: List<PaymentMethodConfig>,
    onToggleEnabled: (PaymentMethodConfig) -> Unit,
    onAddCustom: (label: String, icon: String) -> Unit,
    onDeleteCustom: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var newLabel by remember { mutableStateOf("") }
    var newIcon by remember { mutableStateOf("💳") }
    val coreCodes = remember { setOf("pix_debit", "credit_card", "poli", "mainha") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Formas de Pagamento", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                paymentMethods.forEach { pm ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${pm.icon} ${pm.label}",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = pm.isEnabled,
                            onCheckedChange = { onToggleEnabled(pm.copy(isEnabled = it)) }
                        )
                        if (pm.code !in coreCodes) {
                            IconButton(onClick = { onDeleteCustom(pm.id) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Remover")
                            }
                        }
                    }
                }

                HorizontalDivider()

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newIcon,
                        onValueChange = { newIcon = it.take(2) },
                        label = { Text("Ícone") },
                        singleLine = true,
                        modifier = Modifier.width(68.dp)
                    )
                    OutlinedTextField(
                        value = newLabel,
                        onValueChange = { newLabel = it },
                        label = { Text("Novo meio") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalIconButton(
                        onClick = {
                            if (newLabel.isNotBlank()) {
                                onAddCustom(newLabel.trim(), newIcon.ifBlank { "💳" })
                                newLabel = ""
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Adicionar forma de pagamento")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Concluir", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun SecurityPinSetupDialog(
    onDismiss: () -> Unit,
    onSavePin: (String) -> Boolean
) {
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Configurar PIN de Acesso", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Crie um PIN numérico de 4 a 6 dígitos para proteger a abertura do aplicativo:")
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        errorMsg = null
                        pin = it.filter { c -> c.isDigit() }.take(6)
                    },
                    label = { Text("Novo PIN (4 a 6 dígitos)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = {
                        errorMsg = null
                        confirmPin = it.filter { c -> c.isDigit() }.take(6)
                    },
                    label = { Text("Confirmar PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                errorMsg?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        pin.length !in 4..6 -> errorMsg = "O PIN deve ter entre 4 e 6 dígitos."
                        pin != confirmPin -> errorMsg = "Os PINs informados não coincidem."
                        onSavePin(pin) -> onDismiss()
                        else -> errorMsg = "Não foi possível salvar o PIN."
                    }
                }
            ) {
                Text("Ativar PIN", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}

fun buildCustomPaymentCode(label: String): String {
    return "custom_" + label.lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .take(24)
}
