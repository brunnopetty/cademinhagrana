package com.example.nubank

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Armazenamento local seguro, atômico e privado para a fila de notificações pendentes do Nubank.
 * Proteção de dados em repouso via AES-256-GCM.
 * Mantém Room v10 100% inalterado.
 */
class NubankPendingQueueStore(private val context: Context) {

    enum class QueueFailureReason {
        QUEUE_FILE_CORRUPTED,
        QUEUE_FILE_UNREADABLE,
        KEY_MISSING,
        KEY_CORRUPTED,
        KEY_UNREADABLE,
        DECRYPTION_FAILED,
        WRITE_FAILED
    }

    sealed interface QueueIntegrityState {
        data object HealthyEmpty : QueueIntegrityState
        data class HealthyLoaded(val itemCount: Int) : QueueIntegrityState
        data class RecoveryRequired(
            val reason: QueueFailureReason,
            val originalFilePreserved: Boolean,
            val keyFilePresent: Boolean
        ) : QueueIntegrityState
    }

    sealed interface QueueMutationResult {
        data class Persisted(val remainingActiveCount: Int) : QueueMutationResult
        data object ItemNotFound : QueueMutationResult
        data class Failed(val reason: QueueFailureReason) : QueueMutationResult
    }

    private sealed interface QueueReadResult {
        data class Empty(val fromMissingFile: Boolean) : QueueReadResult
        data class Loaded(val items: List<PendingBankNotification>) : QueueReadResult
        data class Failed(val reason: QueueFailureReason) : QueueReadResult
    }

    private sealed interface KeyReadResult {
        data class Valid(val key: SecretKeySpec) : KeyReadResult
        data class Invalid(val reason: QueueFailureReason) : KeyReadResult
    }

    private val mutex = Mutex()
    private val queueFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
    private val keyFile = File(context.filesDir, "nubank_queue.key")

    private val _pendingList = MutableStateFlow<List<PendingBankNotification>>(emptyList())
    val pendingList: StateFlow<List<PendingBankNotification>> = _pendingList.asStateFlow()

    private val _integrityState = MutableStateFlow<QueueIntegrityState>(QueueIntegrityState.HealthyEmpty)
    val integrityState: StateFlow<QueueIntegrityState> = _integrityState.asStateFlow()

    private val _lastWriteFailure = MutableStateFlow<QueueFailureReason?>(null)
    val lastWriteFailure: StateFlow<QueueFailureReason?> = _lastWriteFailure.asStateFlow()

    @Volatile
    private var isRecoveryLocked: Boolean = false

    @Volatile
    private var currentFailureReason: QueueFailureReason? = null

    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var forceWriteFailureForTests: Boolean = false

    init {
        // Leitura inicial em background seguro, preservando arquivo original em caso de falha
        loadSynchronous()
    }

    private fun loadSynchronous() {
        applyReadResult(readQueueWithState())
    }

    private fun applyReadResult(readResult: QueueReadResult): QueueIntegrityState {
        return when (readResult) {
            is QueueReadResult.Empty -> {
                isRecoveryLocked = false
                currentFailureReason = null
                _pendingList.value = emptyList()
                QueueIntegrityState.HealthyEmpty.also { _integrityState.value = it }
            }
            is QueueReadResult.Loaded -> {
                isRecoveryLocked = false
                currentFailureReason = null
                _pendingList.value = readResult.items
                val state = if (readResult.items.isEmpty()) {
                    QueueIntegrityState.HealthyEmpty
                } else {
                    QueueIntegrityState.HealthyLoaded(readResult.items.size)
                }
                state.also { _integrityState.value = it }
            }
            is QueueReadResult.Failed -> {
                isRecoveryLocked = true
                currentFailureReason = readResult.reason
                _pendingList.value = emptyList()
                val state = QueueIntegrityState.RecoveryRequired(
                    reason = readResult.reason,
                    originalFilePreserved = queueFile.exists(),
                    keyFilePresent = keyFile.exists()
                )
                Log.e("NubankPendingQueueStore", "Falha ao ler fila criptografada: ${readResult.reason.name}")
                state.also { _integrityState.value = it }
            }
        }
    }

    /**
     * Tenta recarregar a fila criptografada do disco sem sobrescrever nem descartar o arquivo original.
     */
    suspend fun retryLoadFromDisk(): QueueIntegrityState = mutex.withLock {
        applyReadResult(readQueueWithState())
    }

    suspend fun getPendingList(): List<PendingBankNotification> = mutex.withLock {
        _pendingList.value
    }

    sealed interface EnqueueOutcome {
        data class Added(val item: PendingBankNotification) : EnqueueOutcome
        data class Updated(val item: PendingBankNotification) : EnqueueOutcome
        data class DuplicateIgnored(val existingItem: PendingBankNotification) : EnqueueOutcome
        data class PersistenceFailed(val reason: String) : EnqueueOutcome
    }

    /**
     * Adiciona ou atualiza uma notificação pendente com checagem de deduplicação determinística.
     * Retorna a notificação salva (marcada como possível duplicata se aplicável).
     */
    suspend fun enqueue(parsed: NubankParsedMovement): PendingBankNotification {
        return when (val outcome = enqueueWithOutcome(parsed)) {
            is EnqueueOutcome.Added -> outcome.item
            is EnqueueOutcome.Updated -> outcome.item
            is EnqueueOutcome.DuplicateIgnored -> outcome.existingItem
            is EnqueueOutcome.PersistenceFailed -> PendingBankNotification(
                id = java.util.UUID.randomUUID().toString(),
                parsedMovement = parsed,
                capturedAtMillis = System.currentTimeMillis()
            )
        }
    }

    /**
     * Versão com resultado explícito para garantir que notificações próprias só sejam publicadas
     * após persistência bem-sucedida na fila criptografada e sem duplicar alertas repetidos.
     * Nunca sobrescreve arquivo corrompido enquanto a fila exigir recuperação.
     */
    suspend fun enqueueWithOutcome(parsed: NubankParsedMovement): EnqueueOutcome = mutex.withLock {
        if (isRecoveryLocked) {
            Log.w("NubankPendingQueueStore", "Gravação bloqueada: fila criptografada aguarda recuperação")
            return@withLock EnqueueOutcome.PersistenceFailed("queue_recovery_required")
        }

        val current = _pendingList.value.toMutableList()
        val nowMillis = System.currentTimeMillis()

        // 1. Deduplicação / atualização por identificador de origem estável da notificação do sistema
        if (parsed.notificationOriginId.isNotBlank()) {
            val existingByOriginIdx = current.indexOfFirst {
                it.parsedMovement.notificationOriginId == parsed.notificationOriginId
            }
            if (existingByOriginIdx >= 0) {
                val existing = current[existingByOriginIdx]
                if (existing.isConfirmed || existing.isDiscarded) {
                    return@withLock EnqueueOutcome.DuplicateIgnored(existing)
                }
                val merged = mergeMovementFields(existing.parsedMovement, parsed)
                if (!hasMaterialMovementDiff(existing.parsedMovement, merged)) {
                    return@withLock EnqueueOutcome.DuplicateIgnored(existing)
                }
                val updated = existing.copy(parsedMovement = merged)
                current[existingByOriginIdx] = updated
                if (!saveQueueToFile(current)) {
                    _lastWriteFailure.value = QueueFailureReason.WRITE_FAILED
                    return@withLock EnqueueOutcome.PersistenceFailed("encrypted_queue_write_failed")
                }
                _lastWriteFailure.value = null
                _pendingList.value = current
                _integrityState.value = QueueIntegrityState.HealthyLoaded(current.size)
                return@withLock EnqueueOutcome.Updated(updated)
            }
        }

        // Chave de deduplicação baseada em conteúdo normalizado (tipo, valor, descrição)
        val deduplicationKey = computeDeduplicationKey(parsed)

        // Verifica se já existe um item semelhante em aberto ou confirmado (para sinalizar possível duplicidade)
        val existingMatch = current.firstOrNull { item ->
            computeDeduplicationKey(item.parsedMovement) == deduplicationKey
        }

        val isPossibleDup = existingMatch != null
        val newItem = PendingBankNotification(
            id = java.util.UUID.randomUUID().toString(),
            parsedMovement = parsed,
            capturedAtMillis = nowMillis,
            isConfirmed = false,
            isDiscarded = false,
            isPossibleDuplicate = isPossibleDup,
            duplicateOfId = existingMatch?.id
        )

        current.add(0, newItem)
        if (!saveQueueToFile(current)) {
            _lastWriteFailure.value = QueueFailureReason.WRITE_FAILED
            return@withLock EnqueueOutcome.PersistenceFailed("encrypted_queue_write_failed")
        }
        _lastWriteFailure.value = null
        _pendingList.value = current
        _integrityState.value = QueueIntegrityState.HealthyLoaded(current.size)
        return@withLock EnqueueOutcome.Added(newItem)
    }

    private fun mergeMovementFields(
        existing: NubankParsedMovement,
        incoming: NubankParsedMovement
    ): NubankParsedMovement {
        return existing.copy(
            amountCents = incoming.amountCents ?: existing.amountCents,
            description = incoming.description?.takeIf { it.isNotBlank() } ?: existing.description,
            invoiceNameSuggested = incoming.invoiceNameSuggested?.takeIf { it.isNotBlank() }
                ?: existing.invoiceNameSuggested,
            paymentMethodSuggested = incoming.paymentMethodSuggested ?: existing.paymentMethodSuggested,
            confidenceLevel = incoming.confidenceLevel,
            missingOrAmbiguousFields = incoming.missingOrAmbiguousFields,
            rawTitle = incoming.rawTitle ?: existing.rawTitle,
            rawText = incoming.rawText ?: existing.rawText
        )
    }

    private fun hasMaterialMovementDiff(
        old: NubankParsedMovement,
        merged: NubankParsedMovement
    ): Boolean {
        return old.movementType != merged.movementType ||
            old.amountCents != merged.amountCents ||
            old.description != merged.description ||
            old.invoiceNameSuggested != merged.invoiceNameSuggested ||
            old.paymentMethodSuggested != merged.paymentMethodSuggested
    }

    suspend fun markConfirmed(
        notificationId: String,
        expenseId: Long?,
        incomeId: Long?
    ): QueueMutationResult = mutex.withLock {
        if (isRecoveryLocked) {
            return@withLock QueueMutationResult.Failed(
                currentFailureReason ?: QueueFailureReason.QUEUE_FILE_CORRUPTED
            )
        }
        val current = _pendingList.value.toMutableList()
        val index = current.indexOfFirst { it.id == notificationId }
        if (index < 0) {
            return@withLock QueueMutationResult.ItemNotFound
        }
        val item = current[index]
        current[index] = item.copy(
            isConfirmed = true,
            confirmedExpenseId = expenseId,
            confirmedIncomeId = incomeId
        )
        if (!saveQueueToFile(current)) {
            _lastWriteFailure.value = QueueFailureReason.WRITE_FAILED
            return@withLock QueueMutationResult.Failed(QueueFailureReason.WRITE_FAILED)
        }
        _lastWriteFailure.value = null
        _pendingList.value = current
        _integrityState.value = if (current.isEmpty()) {
            QueueIntegrityState.HealthyEmpty
        } else {
            QueueIntegrityState.HealthyLoaded(current.size)
        }
        val remainingActive = current.count { !it.isConfirmed && !it.isDiscarded }
        QueueMutationResult.Persisted(remainingActive)
    }

    suspend fun discard(notificationId: String): QueueMutationResult = mutex.withLock {
        if (isRecoveryLocked) {
            return@withLock QueueMutationResult.Failed(
                currentFailureReason ?: QueueFailureReason.QUEUE_FILE_CORRUPTED
            )
        }
        val current = _pendingList.value.toMutableList()
        val index = current.indexOfFirst { it.id == notificationId }
        if (index < 0) {
            return@withLock QueueMutationResult.ItemNotFound
        }
        val item = current[index]
        current[index] = item.copy(isDiscarded = true)
        if (!saveQueueToFile(current)) {
            _lastWriteFailure.value = QueueFailureReason.WRITE_FAILED
            return@withLock QueueMutationResult.Failed(QueueFailureReason.WRITE_FAILED)
        }
        _lastWriteFailure.value = null
        _pendingList.value = current
        _integrityState.value = if (current.isEmpty()) {
            QueueIntegrityState.HealthyEmpty
        } else {
            QueueIntegrityState.HealthyLoaded(current.size)
        }
        val remainingActive = current.count { !it.isConfirmed && !it.isDiscarded }
        QueueMutationResult.Persisted(remainingActive)
    }

    suspend fun remove(notificationId: String): QueueMutationResult = mutex.withLock {
        if (isRecoveryLocked) {
            return@withLock QueueMutationResult.Failed(
                currentFailureReason ?: QueueFailureReason.QUEUE_FILE_CORRUPTED
            )
        }
        val current = _pendingList.value.toMutableList()
        val removed = current.removeAll { it.id == notificationId }
        if (!removed) {
            return@withLock QueueMutationResult.ItemNotFound
        }
        if (!saveQueueToFile(current)) {
            _lastWriteFailure.value = QueueFailureReason.WRITE_FAILED
            return@withLock QueueMutationResult.Failed(QueueFailureReason.WRITE_FAILED)
        }
        _lastWriteFailure.value = null
        _pendingList.value = current
        _integrityState.value = if (current.isEmpty()) {
            QueueIntegrityState.HealthyEmpty
        } else {
            QueueIntegrityState.HealthyLoaded(current.size)
        }
        val remainingActive = current.count { !it.isConfirmed && !it.isDiscarded }
        QueueMutationResult.Persisted(remainingActive)
    }

    suspend fun clearDiscardedAndConfirmed(): QueueMutationResult = mutex.withLock {
        if (isRecoveryLocked) {
            return@withLock QueueMutationResult.Failed(
                currentFailureReason ?: QueueFailureReason.QUEUE_FILE_CORRUPTED
            )
        }
        val current = _pendingList.value
        val active = current.filter { !it.isConfirmed && !it.isDiscarded }
        if (active.size == current.size) {
            return@withLock QueueMutationResult.Persisted(active.size)
        }
        if (!saveQueueToFile(active)) {
            _lastWriteFailure.value = QueueFailureReason.WRITE_FAILED
            return@withLock QueueMutationResult.Failed(QueueFailureReason.WRITE_FAILED)
        }
        _lastWriteFailure.value = null
        _pendingList.value = active
        _integrityState.value = if (active.isEmpty()) {
            QueueIntegrityState.HealthyEmpty
        } else {
            QueueIntegrityState.HealthyLoaded(active.size)
        }
        QueueMutationResult.Persisted(active.size)
    }

    private fun computeDeduplicationKey(parsed: NubankParsedMovement): String {
        val raw = "${parsed.movementType.name}|${parsed.amountCents ?: 0L}|${parsed.description?.trim()?.lowercase() ?: ""}"
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(raw.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(hash, Base64.NO_WRAP)
    }

    // --- Criptografia em Repouso AES-256-GCM com Chave Privada do App ---

    private fun readExistingSecretKey(): KeyReadResult {
        if (!keyFile.exists()) {
            return KeyReadResult.Invalid(QueueFailureReason.KEY_MISSING)
        }
        if (keyFile.isDirectory || !keyFile.canRead()) {
            return KeyReadResult.Invalid(QueueFailureReason.KEY_UNREADABLE)
        }
        return try {
            val keyBytes = keyFile.readBytes()
            if (keyBytes.size != 32) {
                KeyReadResult.Invalid(QueueFailureReason.KEY_CORRUPTED)
            } else {
                KeyReadResult.Valid(SecretKeySpec(keyBytes, "AES"))
            }
        } catch (_: Exception) {
            KeyReadResult.Invalid(QueueFailureReason.KEY_UNREADABLE)
        }
    }

    private fun getOrCreateSecretKeyForWrite(): KeyReadResult {
        if (keyFile.exists()) {
            return readExistingSecretKey()
        }
        // Nunca cria chave nova se o arquivo de fila criptografada já existe
        if (queueFile.exists()) {
            return KeyReadResult.Invalid(QueueFailureReason.KEY_MISSING)
        }
        return try {
            val randomBytes = ByteArray(32) // 256 bits
            SecureRandom().nextBytes(randomBytes)
            keyFile.writeBytes(randomBytes)
            KeyReadResult.Valid(SecretKeySpec(randomBytes, "AES"))
        } catch (_: Exception) {
            KeyReadResult.Invalid(QueueFailureReason.KEY_UNREADABLE)
        }
    }

    private fun saveQueueToFile(list: List<PendingBankNotification>): Boolean {
        if (isRecoveryLocked) {
            return false
        }
        if (forceWriteFailureForTests || queueFile.isDirectory || (queueFile.exists() && !queueFile.canWrite())) {
            Log.e("NubankPendingQueueStore", "Falha ao persistir fila criptografada de pendências")
            return false
        }
        return try {
            val rootArray = JSONArray()
            for (item in list) {
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("capturedAtMillis", item.capturedAtMillis)
                    put("isConfirmed", item.isConfirmed)
                    put("confirmedExpenseId", item.confirmedExpenseId ?: JSONObject.NULL)
                    put("confirmedIncomeId", item.confirmedIncomeId ?: JSONObject.NULL)
                    put("isDiscarded", item.isDiscarded)
                    put("isPossibleDuplicate", item.isPossibleDuplicate)
                    put("duplicateOfId", item.duplicateOfId ?: JSONObject.NULL)

                    val p = item.parsedMovement
                    val pObj = JSONObject().apply {
                        put("movementType", p.movementType.name)
                        put("amountCents", p.amountCents ?: JSONObject.NULL)
                        put("description", p.description ?: JSONObject.NULL)
                        put("invoiceNameSuggested", p.invoiceNameSuggested ?: JSONObject.NULL)
                        put("timestampMillis", p.timestampMillis ?: JSONObject.NULL)
                        put("paymentMethodSuggested", p.paymentMethodSuggested ?: JSONObject.NULL)
                        put("notificationOriginId", p.notificationOriginId)
                        put("confidenceLevel", p.confidenceLevel.name)
                        put("missingFields", JSONArray(p.missingOrAmbiguousFields))
                        put("rawTitle", p.rawTitle ?: JSONObject.NULL)
                        put("rawText", p.rawText ?: JSONObject.NULL)
                    }
                    put("parsedMovement", pObj)
                }
                rootArray.put(obj)
            }

            val plaintext = rootArray.toString().toByteArray(StandardCharsets.UTF_8)
            val keyResult = getOrCreateSecretKeyForWrite()
            val key = when (keyResult) {
                is KeyReadResult.Valid -> keyResult.key
                is KeyReadResult.Invalid -> {
                    Log.e("NubankPendingQueueStore", "Chave AES indisponível ao persistir fila: ${keyResult.reason.name}")
                    return false
                }
            }

            val iv = ByteArray(12) // 96 bits standard GCM IV
            SecureRandom().nextBytes(iv)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plaintext)

            // Gravação atômica via arquivo temporário
            val tempFile = File(context.filesDir, "nubank_pending_queue_v1.tmp")
            FileOutputStream(tempFile).use { fos ->
                fos.write(iv)
                fos.write(ciphertext)
                fos.flush()
            }
            if (queueFile.isDirectory || (queueFile.exists() && !queueFile.canWrite())) {
                tempFile.delete()
                return false
            }
            val moved = tempFile.exists() && tempFile.renameTo(queueFile)
            if (!moved) {
                tempFile.delete()
            }
            moved
        } catch (_: Exception) {
            // Não expõe dados financeiros em logs; registra apenas evento estrutural
            Log.e("NubankPendingQueueStore", "Falha ao persistir fila criptografada de pendências")
            false
        }
    }

    private fun readQueueWithState(): QueueReadResult {
        if (!queueFile.exists()) {
            return QueueReadResult.Empty(fromMissingFile = true)
        }
        if (queueFile.isDirectory || !queueFile.canRead()) {
            return QueueReadResult.Failed(QueueFailureReason.QUEUE_FILE_UNREADABLE)
        }
        return try {
            val fileBytes = queueFile.readBytes()
            if (fileBytes.size < 12 + 16) {
                return QueueReadResult.Failed(QueueFailureReason.QUEUE_FILE_CORRUPTED)
            }

            val iv = fileBytes.copyOfRange(0, 12)
            val ciphertext = fileBytes.copyOfRange(12, fileBytes.size)

            val key = when (val keyRes = readExistingSecretKey()) {
                is KeyReadResult.Valid -> keyRes.key
                is KeyReadResult.Invalid -> return QueueReadResult.Failed(keyRes.reason)
            }

            val decryptedBytes = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.doFinal(ciphertext)
            } catch (_: Exception) {
                return QueueReadResult.Failed(QueueFailureReason.DECRYPTION_FAILED)
            }

            val jsonString = String(decryptedBytes, StandardCharsets.UTF_8)
            val rootArray = JSONArray(jsonString)
            val result = mutableListOf<PendingBankNotification>()

            for (i in 0 until rootArray.length()) {
                val obj = rootArray.getJSONObject(i)
                val pObj = obj.getJSONObject("parsedMovement")

                val missingList = mutableListOf<String>()
                val missArr = pObj.optJSONArray("missingFields")
                if (missArr != null) {
                    for (m in 0 until missArr.length()) {
                        missingList.add(missArr.getString(m))
                    }
                }

                val parsed = NubankParsedMovement(
                    movementType = try {
                        NubankMovementType.valueOf(pObj.getString("movementType"))
                    } catch (_: Exception) { NubankMovementType.CREDIT_PURCHASE },
                    amountCents = if (pObj.isNull("amountCents")) null else pObj.getLong("amountCents"),
                    description = if (pObj.isNull("description")) null else pObj.getString("description"),
                    invoiceNameSuggested = if (pObj.isNull("invoiceNameSuggested")) null else pObj.getString("invoiceNameSuggested"),
                    timestampMillis = if (pObj.isNull("timestampMillis")) null else pObj.getLong("timestampMillis"),
                    paymentMethodSuggested = if (pObj.isNull("paymentMethodSuggested")) null else pObj.getString("paymentMethodSuggested"),
                    notificationOriginId = pObj.optString("notificationOriginId", ""),
                    confidenceLevel = try {
                        NubankConfidenceLevel.valueOf(pObj.getString("confidenceLevel"))
                    } catch (_: Exception) { NubankConfidenceLevel.UNRECOGNIZED },
                    missingOrAmbiguousFields = missingList,
                    rawTitle = if (pObj.isNull("rawTitle")) null else pObj.getString("rawTitle"),
                    rawText = if (pObj.isNull("rawText")) null else pObj.getString("rawText")
                )

                val item = PendingBankNotification(
                    id = obj.getString("id"),
                    parsedMovement = parsed,
                    capturedAtMillis = obj.getLong("capturedAtMillis"),
                    isConfirmed = obj.optBoolean("isConfirmed", false),
                    confirmedExpenseId = if (obj.isNull("confirmedExpenseId")) null else obj.getLong("confirmedExpenseId"),
                    confirmedIncomeId = if (obj.isNull("confirmedIncomeId")) null else obj.getLong("confirmedIncomeId"),
                    isDiscarded = obj.optBoolean("isDiscarded", false),
                    isPossibleDuplicate = obj.optBoolean("isPossibleDuplicate", false),
                    duplicateOfId = if (obj.isNull("duplicateOfId")) null else obj.getString("duplicateOfId")
                )
                result.add(item)
            }
            if (result.isEmpty()) {
                QueueReadResult.Empty(fromMissingFile = false)
            } else {
                QueueReadResult.Loaded(result)
            }
        } catch (_: Exception) {
            QueueReadResult.Failed(QueueFailureReason.QUEUE_FILE_CORRUPTED)
        }
    }
}
