package com.example.nubank

import com.example.domain.MoneyFormatter
import java.util.regex.Pattern

object NubankNotificationParser {

    const val NUBANK_PACKAGE_NAME = "com.nu.production"

    // Regex para captura monetária brasileira: R$ 1.234,56 ou R$1234,56 ou 12,50
    private val CURRENCY_REGEX = Pattern.compile("""R\$\s*([\d\.]+(?:,\d{1,2})?)""", Pattern.CASE_INSENSITIVE)

    /**
     * Interpreta uma notificação proveniente do Nubank.
     * Retorna NubankParsedMovement tipado e com nível de confiança claro.
     */
    fun parse(
        title: String?,
        text: String?,
        bigText: String? = null,
        subText: String? = null,
        notificationKey: String = "",
        postTimeMillis: Long = System.currentTimeMillis()
    ): NubankParsedMovement {
        val cleanTitle = title?.trim().orEmpty()
        val combinedText = buildString {
            if (!text.isNullOrBlank()) append(text.trim())
            if (!bigText.isNullOrBlank() && bigText.trim() != text?.trim()) {
                if (isNotEmpty()) append(" ")
                append(bigText.trim())
            }
        }
        val fullContent = "$cleanTitle $combinedText".trim()

        // 1. Extração de valor monetário seguro diretamente em centavos
        val extractedCents = extractCents(fullContent)

        // 2. Classificação de tipo de movimentação
        val missingFields = mutableListOf<String>()
        if (extractedCents == null) {
            missingFields.add("amountCents")
        }

        // Cenário A: Compra recusada ou não autorizada
        if (isDeclined(cleanTitle, combinedText)) {
            val merchant = extractMerchant(cleanTitle, combinedText)
            val desc = merchant ?: "Compra recusada no Nubank"
            return NubankParsedMovement(
                movementType = NubankMovementType.PURCHASE_DECLINED,
                amountCents = extractedCents,
                description = desc,
                invoiceNameSuggested = merchant,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = null,
                notificationOriginId = notificationKey,
                confidenceLevel = if (extractedCents != null) NubankConfidenceLevel.HIGH else NubankConfidenceLevel.MEDIUM,
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário B: Estorno ou devolução
        if (isRefund(cleanTitle, combinedText)) {
            val merchant = extractMerchant(cleanTitle, combinedText)
            val desc = if (merchant != null) "Estorno: $merchant" else "Estorno Nubank"
            return NubankParsedMovement(
                movementType = NubankMovementType.REFUND,
                amountCents = extractedCents,
                description = desc,
                invoiceNameSuggested = merchant,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "credit_card",
                notificationOriginId = notificationKey,
                confidenceLevel = if (extractedCents != null) NubankConfidenceLevel.HIGH else NubankConfidenceLevel.MEDIUM,
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário C: Pix Enviado
        if (isPixSent(cleanTitle, combinedText)) {
            val recipient = extractRecipient(combinedText) ?: "Transferência Pix"
            if (recipient == "Transferência Pix") missingFields.add("recipient")
            return NubankParsedMovement(
                movementType = NubankMovementType.PIX_SENT,
                amountCents = extractedCents,
                description = "Pix para $recipient",
                invoiceNameSuggested = null,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "pix_debit",
                notificationOriginId = notificationKey,
                confidenceLevel = when {
                    extractedCents != null && recipient != "Transferência Pix" -> NubankConfidenceLevel.HIGH
                    extractedCents != null -> NubankConfidenceLevel.MEDIUM
                    else -> NubankConfidenceLevel.LOW
                },
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário D: Pix Recebido
        if (isPixReceived(cleanTitle, combinedText)) {
            val sender = extractSender(combinedText) ?: "Transferência Pix"
            if (sender == "Transferência Pix") missingFields.add("sender")
            return NubankParsedMovement(
                movementType = NubankMovementType.PIX_RECEIVED,
                amountCents = extractedCents,
                description = "Pix de $sender",
                invoiceNameSuggested = null,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "pix_debit",
                notificationOriginId = notificationKey,
                confidenceLevel = when {
                    extractedCents != null && sender != "Transferência Pix" -> NubankConfidenceLevel.HIGH
                    extractedCents != null -> NubankConfidenceLevel.MEDIUM
                    else -> NubankConfidenceLevel.LOW
                },
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário E: Transferência enviada (TED/DOC)
        if (isTransferSent(cleanTitle, combinedText)) {
            val target = extractRecipient(combinedText) ?: "Transferência bancária"
            return NubankParsedMovement(
                movementType = NubankMovementType.TRANSFER_SENT,
                amountCents = extractedCents,
                description = "Transferência para $target",
                invoiceNameSuggested = null,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "pix_debit",
                notificationOriginId = notificationKey,
                confidenceLevel = if (extractedCents != null) NubankConfidenceLevel.MEDIUM else NubankConfidenceLevel.LOW,
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário F: Transferência recebida
        if (isTransferReceived(cleanTitle, combinedText)) {
            val origin = extractSender(combinedText) ?: "Transferência bancária"
            return NubankParsedMovement(
                movementType = NubankMovementType.TRANSFER_RECEIVED,
                amountCents = extractedCents,
                description = "Transferência de $origin",
                invoiceNameSuggested = null,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "pix_debit",
                notificationOriginId = notificationKey,
                confidenceLevel = if (extractedCents != null) NubankConfidenceLevel.MEDIUM else NubankConfidenceLevel.LOW,
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário G: Compra no Cartão de Débito
        if (isDebitPurchase(cleanTitle, combinedText)) {
            val merchant = extractMerchant(cleanTitle, combinedText)
            val desc = merchant ?: "Compra no Débito"
            if (merchant == null) missingFields.add("merchant")
            return NubankParsedMovement(
                movementType = NubankMovementType.DEBIT_PURCHASE,
                amountCents = extractedCents,
                description = desc,
                invoiceNameSuggested = merchant,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "pix_debit",
                notificationOriginId = notificationKey,
                confidenceLevel = when {
                    extractedCents != null && merchant != null -> NubankConfidenceLevel.HIGH
                    extractedCents != null -> NubankConfidenceLevel.MEDIUM
                    else -> NubankConfidenceLevel.LOW
                },
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário H: Compra no Cartão de Crédito
        if (isCreditPurchase(cleanTitle, combinedText)) {
            val merchant = extractMerchant(cleanTitle, combinedText)
            val desc = merchant ?: "Compra no Cartão"
            if (merchant == null) missingFields.add("merchant")
            return NubankParsedMovement(
                movementType = NubankMovementType.CREDIT_PURCHASE,
                amountCents = extractedCents,
                description = desc,
                invoiceNameSuggested = merchant,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = "credit_card",
                notificationOriginId = notificationKey,
                confidenceLevel = when {
                    extractedCents != null && merchant != null -> NubankConfidenceLevel.HIGH
                    extractedCents != null -> NubankConfidenceLevel.MEDIUM
                    else -> NubankConfidenceLevel.LOW
                },
                missingOrAmbiguousFields = missingFields,
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário I: Notificação sem valor monetário (Informativa)
        if (extractedCents == null) {
            return NubankParsedMovement(
                movementType = NubankMovementType.INFORMATIVE_NO_MOVEMENT,
                amountCents = null,
                description = cleanTitle.ifBlank { combinedText.take(40) }.ifBlank { "Aviso Nubank" },
                invoiceNameSuggested = null,
                timestampMillis = postTimeMillis,
                paymentMethodSuggested = null,
                notificationOriginId = notificationKey,
                confidenceLevel = NubankConfidenceLevel.HIGH,
                missingOrAmbiguousFields = listOf("amountCents"),
                rawTitle = cleanTitle.ifBlank { null },
                rawText = combinedText.ifBlank { null }
            )
        }

        // Cenário J: Notificação não reconhecida com valor presente
        // Sem suposições arbitrárias: paymentMethodSuggested nulo para forçar confirmação consciente
        missingFields.add("movementType")
        val merchant = extractMerchant(cleanTitle, combinedText)
        return NubankParsedMovement(
            movementType = NubankMovementType.CREDIT_PURCHASE, // Classificação provisória para triagem
            amountCents = extractedCents,
            description = merchant ?: cleanTitle.ifBlank { "Lançamento Nubank" },
            invoiceNameSuggested = merchant,
            timestampMillis = postTimeMillis,
            paymentMethodSuggested = null,
            notificationOriginId = notificationKey,
            confidenceLevel = NubankConfidenceLevel.UNRECOGNIZED,
            missingOrAmbiguousFields = missingFields,
            rawTitle = cleanTitle.ifBlank { null },
            rawText = combinedText.ifBlank { null }
        )
    }

    private fun extractCents(text: String): Long? {
        val matcher = CURRENCY_REGEX.matcher(text)
        if (matcher.find()) {
            val rawNum = matcher.group(1) ?: return null
            val parsed = MoneyFormatter.parseFlexibleToCents(rawNum)
            if (parsed != null && parsed >= 0L) return parsed
        }
        return null
    }

    private fun isDeclined(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return full.contains("recusada") || full.contains("não autorizada") ||
            full.contains("não aprovada") || full.contains("limite insuficiente")
    }

    private fun isRefund(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return full.contains("estorno") || full.contains("devolução") ||
            full.contains("reembolso") || full.contains("cancelamento") ||
            full.contains("compra cancelada")
    }

    private fun isPixSent(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return (full.contains("pix enviado") || full.contains("você enviou um pix") ||
            (full.contains("pix") && (full.contains("enviado para") || full.contains("transferência realizada"))))
    }

    private fun isPixReceived(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return (full.contains("pix recebido") || full.contains("você recebeu um pix") ||
            full.contains("recebeu uma transferência pix") || full.contains("te enviou um pix"))
    }

    private fun isTransferSent(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return full.contains("transferência enviada") || full.contains("ted enviada")
    }

    private fun isTransferReceived(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return full.contains("transferência recebida") || full.contains("ted recebida")
    }

    private fun isDebitPurchase(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return full.contains("débito") || full.contains("função débito") || full.contains("no débito")
    }

    private fun isCreditPurchase(title: String, text: String): Boolean {
        val full = "$title $text".lowercase()
        return full.contains("compra aprovada") || full.contains("compra de") ||
            full.contains("no cartão") || full.contains("crédito") ||
            full.contains("aprovada no nubank") || full.contains("cartão virtual")
    }

    /**
     * Extrai o nome do estabelecimento comercial de notificações de compras ou transações.
     * Tenta o texto principal e faz fallback para o título quando necessário.
     * Interrompe a captura antes de sufixos financeiros/temporais e rejeita termos genéricos.
     */
    fun extractMerchant(title: String, text: String): String? {
        if (text.isNotBlank()) {
            val fromText = extractMerchantFromSource(text)
            if (fromText != null) return fromText
        }
        if (title.isNotBlank()) {
            val fromTitlePreposition = extractMerchantFromSource(title)
            if (fromTitlePreposition != null) return fromTitlePreposition

            val fromTitleHeader = extractMerchantFromTitleHeader(title)
            if (fromTitleHeader != null) return fromTitleHeader

            val fromStandaloneTitle = extractMerchantFromStandaloneTitle(title)
            if (fromStandaloneTitle != null) return fromStandaloneTitle
        }
        return null
    }

    private fun extractMerchantFromSource(source: String): String? {
        // Aceita letras acentuadas (\p{L}), números e símbolos comuns precedidos por preposição de local/estabelecimento
        val inRegex = Pattern.compile("""\b(?:em|no|na)\s+([\p{L}0-9\s\.\*\-\_/&']{2,70})""", Pattern.CASE_INSENSITIVE)
        val matcher = inRegex.matcher(source)
        var searchStart = 0
        while (searchStart < source.length && matcher.find(searchStart)) {
            val candidate = matcher.group(1)?.trim()
            if (!candidate.isNullOrBlank() && !candidate.startsWith("R$")) {
                val cleaned = cleanMerchantCandidate(candidate)
                if (cleaned != null) {
                    return cleaned
                }
            }
            // Avança apenas para o início do grupo capturado para não engolir outra preposição interna (ex: "no débito na PADARIA")
            val nextStart = matcher.start(1)
            searchStart = if (nextStart > searchStart) nextStart else matcher.end()
        }
        return null
    }

    private fun extractMerchantFromTitleHeader(title: String): String? {
        val headerRegex = Pattern.compile(
            """^(?:compra(?:\s+(?:aprovada|realizada|no\s+cr[eé]dito|no\s+d[eé]bito))?|pagamento(?:\s+(?:aprovado|realizado))?)\s*[:\-]\s*([\p{L}0-9\s\.\*\-\_/&']{2,70})$""",
            Pattern.CASE_INSENSITIVE
        )
        val matcher = headerRegex.matcher(title.trim())
        if (matcher.find()) {
            val candidate = matcher.group(1) ?: return null
            return cleanMerchantCandidate(candidate)
        }
        return null
    }

    private fun extractMerchantFromStandaloneTitle(title: String): String? {
        val trimmed = title.trim()
        val lower = trimmed.lowercase()
        val nonMerchantTitleKeywords = listOf(
            "compra", "pagamento", "pix", "transferência", "transferencia",
            "estorno", "devolução", "devolucao", "reembolso", "cancelamento",
            "fatura", "cartão", "cartao", "nubank", "nuconta",
            "movimentação", "movimentacao", "operação", "operacao",
            "aviso", "alerta", "notificação", "notificacao", "lançamento", "lancamento",
            "recusada", "aprovada", "realizada", "limite", "saldo", "ted", "doc"
        )
        if (nonMerchantTitleKeywords.any { lower.contains(it) }) return null
        if (lower.contains("r$") || trimmed.all { it.isDigit() || it == '.' || it == ',' || it.isWhitespace() }) return null
        return cleanMerchantCandidate(trimmed)
    }

    fun cleanMerchantCandidate(raw: String): String? {
        var result = raw.trim()

        // Corta sufixos financeiros e temporais antes de validar
        val boundaryPatterns = listOf(
            Regex("""\s+(?:no\s+valor\s+de|no\s+valor|valor\s+de|de\s+R\$|por\s+R\$|R\$)\b.*""", RegexOption.IGNORE_CASE),
            Regex("""\s+(?:às|as)\s+\d{1,2}(?:[:h]\d{0,2})?(?:\s*h(?:oras?)?)?\b.*""", RegexOption.IGNORE_CASE),
            Regex("""\s+(?:em|no\s+dia)\s+\d{1,2}/\d{1,2}(?:/\d{2,4})?\b.*""", RegexOption.IGNORE_CASE),
            Regex("""\s+(?:para|pelo|com)\s+(?:(?:o|seu|o\s+seu)\s+)?cart[aã]o\b.*""", RegexOption.IGNORE_CASE),
            Regex("""\s+(?:no|na|em|via|com)\s+(?:cart[aã]o|cr[eé]dito|d[eé]bito|nubank|app|aplicativo)\b.*""", RegexOption.IGNORE_CASE),
            Regex("""\s+(?:aprovad[oa]|realizad[oa]|recusad[oa]|cancelad[oa]|estornad[oa])\b.*""", RegexOption.IGNORE_CASE)
        )
        for (pattern in boundaryPatterns) {
            result = result.replace(pattern, "")
        }

        // Normaliza espaços excedentes e remove pontuação final solta
        result = result.replace(Regex("""\s+"""), " ")
            .replace(Regex("""[\.\,\!\?\:\;\-]+$"""), "")
            .trim()

        if (result.length < 2) return null
        if (result.all { it.isDigit() || it.isWhitespace() }) return null

        val lower = result.lowercase()

        val forbiddenExact = setOf(
            "aplicativo", "app", "internet", "estabelecimento",
            "nubank", "nuconta", "conta",
            "cartão", "cartao", "cartão de crédito", "cartao de credito",
            "cartão de débito", "cartao de debito", "cartão virtual", "cartao virtual",
            "crédito", "credito", "débito", "debito",
            "compra", "compra aprovada", "compra realizada", "compra recusada",
            "pagamento", "pagamento realizado", "pagamento aprovado",
            "pix", "ted", "doc", "sua conta", "seu cartão", "seu cartao",
            "valor", "limite", "fatura", "função débito", "funcao debito",
            "função crédito", "funcao credito"
        )
        if (lower in forbiddenExact) return null

        // Rejeita prefixos de sistema sem bloquear nomes comerciais legítimos com palavras comuns
        val forbiddenPrefixes = listOf(
            "débito", "debito", "crédito", "credito", "cartão", "cartao",
            "nubank", "nuconta", "compra aprovada", "compra realizada",
            "compra recusada", "compra cancelada", "pagamento realizado",
            "pagamento aprovado", "transação", "transacao",
            "pix ", "ted ", "doc ", "valor ", "limite ", "fatura ",
            "sua conta", "seu cartão", "seu cartao",
            "aplicativo", "função ", "funcao "
        )
        if (forbiddenPrefixes.any { lower.startsWith(it) }) return null

        return result.take(50).trim()
    }

    private fun extractRecipient(text: String): String? {
        val regex = Pattern.compile("""(?:para|p/)\s+([\p{L}0-9\s\.\-]{2,40})""", Pattern.CASE_INSENSITIVE)
        val matcher = regex.matcher(text)
        if (matcher.find()) {
            return matcher.group(1)?.trim()?.take(50)
        }
        return null
    }

    private fun extractSender(text: String): String? {
        val regex = Pattern.compile("""(?:de|por)\s+([\p{L}0-9\s\.\-]{2,40})""", Pattern.CASE_INSENSITIVE)
        val matcher = regex.matcher(text)
        if (matcher.find()) {
            val res = matcher.group(1)?.trim()
            if (res != null && !res.startsWith("R$")) return res.take(50)
        }
        return null
    }
}
