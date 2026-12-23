package com.example.nubank

enum class NubankMovementType {
    CREDIT_PURCHASE,        // Compra no crédito
    DEBIT_PURCHASE,         // Compra no débito
    PIX_SENT,               // Pix enviado
    PIX_RECEIVED,           // Pix recebido
    TRANSFER_SENT,          // Transferência enviada (TED/DOC/Outras)
    TRANSFER_RECEIVED,      // Transferência recebida
    REFUND,                 // Estorno ou devolução recebida
    PURCHASE_REVERSED,      // Compra cancelada/estornada
    PURCHASE_DECLINED,      // Compra recusada
    INFORMATIVE_NO_MOVEMENT // Notificação informativa sem valor monetário
}

val NubankMovementType.canCreateTransaction: Boolean
    get() = when (this) {
        NubankMovementType.PURCHASE_DECLINED,
        NubankMovementType.PURCHASE_REVERSED,
        NubankMovementType.INFORMATIVE_NO_MOVEMENT -> false
        else -> true
    }

enum class NubankConfidenceLevel {
    HIGH,       // Todos os campos primários (tipo, valor e descrição) extraídos com clareza
    MEDIUM,     // Tipo e valor extraídos, mas descrição genérica ou campos secundários ambíguos
    LOW,        // Padrão parcialmente reconhecido ou campos ausentes
    UNRECOGNIZED// Não foi possível classificar a movimentação
}

data class NubankParsedMovement(
    val movementType: NubankMovementType,
    val amountCents: Long?,
    val description: String?,
    val invoiceNameSuggested: String? = null,
    val timestampMillis: Long?,
    val paymentMethodSuggested: String?, // "credit_card", "pix_debit", etc.
    val notificationOriginId: String,
    val confidenceLevel: NubankConfidenceLevel,
    val missingOrAmbiguousFields: List<String> = emptyList(),
    val rawTitle: String?,
    val rawText: String?
)

data class PendingBankNotification(
    val id: String, // UUID
    val parsedMovement: NubankParsedMovement,
    val capturedAtMillis: Long,
    val isConfirmed: Boolean = false,
    val confirmedExpenseId: Long? = null,
    val confirmedIncomeId: Long? = null,
    val isDiscarded: Boolean = false,
    val isPossibleDuplicate: Boolean = false,
    val duplicateOfId: String? = null
)
