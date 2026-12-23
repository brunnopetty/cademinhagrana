package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.ExpectedRevisionToken
import com.example.database.Expense
import com.example.database.ExpenseSplitParticipant
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.RecurrenceEditScope
import com.example.database.UpdateResult
import com.example.database.canonicalReminderKey
import com.example.database.effectiveCents
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.InstallmentPreviewCalculator
import com.example.domain.InstallmentPreviewResult
import com.example.nubank.NubankConfidenceLevel
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankNotificationListenerService
import com.example.nubank.NubankParsedMovement
import com.example.nubank.NubankPendingQueueStore
import com.example.nubank.PendingBankNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.Calendar

/**
 * LOTE 0.4.9 — Suíte de lógica de parcelamento, edição de gastos, revisão Nubank e regressões.
 * Cobre cálculos em centavos (Long), conversão segura com CAS/transação Room v10,
 * bloqueios de integridade, confirmação Nubank parcelada com categoria, idempotência e regressões.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote049InstallmentsAndNubankLogicTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var inMemoryDb: AppDatabase
    private lateinit var repo: FinanceRepository
    private lateinit var store: NubankPendingQueueStore

    private var catAlimId: Long = 1L
    private var catEletronicosId: Long = 2L
    private var catSaudeId: Long = 3L
    private var cardNubankId: Long = 1L

    @Before
    fun setUp(): Unit = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext

        inMemoryDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinanceRepository(inMemoryDb)
        store = NubankNotificationListenerService.getStore(context)

        clearSingletonAndQueue()

        catAlimId = inMemoryDb.categoryDao().insertCategory(
            Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense")
        )
        catEletronicosId = inMemoryDb.categoryDao().insertCategory(
            Category(name = "Eletrônicos", icon = "📱", color = "#0277BD", type = "expense")
        )
        catSaudeId = inMemoryDb.categoryDao().insertCategory(
            Category(name = "Saúde", icon = "🏥", color = "#2E7D32", type = "expense")
        )
        cardNubankId = inMemoryDb.creditCardDao().insertCreditCard(
            CreditCard(name = "Nubank Ultravioleta", color = "#8A05BE", closingDay = 10, dueDay = 17)
        )
        Unit
    }

    @After
    fun tearDown(): Unit = runBlocking {
        inMemoryDb.close()
        clearSingletonAndQueue()
        Unit
    }

    private suspend fun clearSingletonAndQueue() {
        val singletonDb = AppDatabase.getDatabase(context)
        singletonDb.expenseDao().deleteAllExpenses()
        singletonDb.incomeDao().deleteAllIncomes()
        singletonDb.creditCardDao().deleteAllCreditCards()
        singletonDb.categoryDao().deleteAllCategories()
        singletonDb.reminderDao().deleteAllReminders()
        val existing = store.getPendingList()
        for (item in existing) {
            store.remove(item.id)
        }
        File(context.filesDir, "nubank_pending_queue_v1.enc").delete()
        File(context.filesDir, "nubank_queue.key").delete()
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun dateMillis(year: Int, monthOneBased: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private suspend fun setupSingletonForVm(): Triple<AppDatabase, Long, Long> {
        val db = AppDatabase.getDatabase(context)
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.creditCardDao().deleteAllCreditCards()
        db.categoryDao().deleteAllCategories()
        db.reminderDao().deleteAllReminders()
        val c1 = db.categoryDao().insertCategory(Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense"))
        val c2 = db.categoryDao().insertCategory(Category(name = "Eletrônicos", icon = "📱", color = "#0277BD", type = "expense"))
        db.creditCardDao().insertCreditCard(CreditCard(name = "Nubank Roxo", color = "#8A05BE", closingDay = 10, dueDay = 17))
        return Triple(db, c1, c2)
    }

    private suspend fun confirmAndAwait(
        vm: FinanceViewModel,
        item: PendingBankNotification,
        customCents: Long? = null,
        customDescription: String? = null,
        customInvoiceName: String? = null,
        customPaymentMethod: String? = null,
        categoryId: Long? = null,
        isInstallment: Boolean = false,
        totalInstallments: Int? = null,
        installmentTotalMode: Boolean = false
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        vm.confirmNubankMovement(
            pendingItem = item,
            customCents = customCents,
            customDescription = customDescription,
            customInvoiceName = customInvoiceName,
            customPaymentMethod = customPaymentMethod,
            categoryId = categoryId,
            isInstallment = isInstallment,
            totalInstallments = totalInstallments,
            installmentTotalMode = installmentTotalMode
        ) { success ->
            deferred.complete(success)
        }
        val deadline = System.currentTimeMillis() + 5_000L
        while (!deferred.isCompleted && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            delay(20)
        }
        assertTrue("Timeout aguardando confirmNubankMovement()", deferred.isCompleted)
        return deferred.await()
    }

    private suspend fun enqueueParsed(
        id: String,
        type: NubankMovementType = NubankMovementType.CREDIT_PURCHASE,
        amountCents: Long = 120000L,
        description: String = "AMAZON BR",
        invoiceName: String? = "AMAZON BR",
        paymentMethodSuggested: String? = "credit_card",
        timestampMillis: Long = dateMillis(2026, 3, 5)
    ): PendingBankNotification {
        return store.enqueue(
            NubankParsedMovement(
                movementType = type,
                amountCents = amountCents,
                description = description,
                invoiceNameSuggested = invoiceName,
                timestampMillis = timestampMillis,
                paymentMethodSuggested = paymentMethodSuggested,
                notificationOriginId = "notif_$id",
                confidenceLevel = NubankConfidenceLevel.HIGH,
                rawTitle = "Nubank",
                rawText = description
            )
        )
    }

    // =========================================================================
    // SEÇÃO 1–8: CÁLCULO E PRÉVIA DE PARCELAMENTO (CENTAVOS EXATOS)
    // =========================================================================

    @Test
    fun declinedNoticeCannotCreateAnExpenseEvenWhenConfirmedDirectly() = runBlocking {
        val (db, _, _) = setupSingletonForVm()
        val vm = FinanceViewModel(app)
        val notice = enqueueParsed("declined", NubankMovementType.PURCHASE_DECLINED)
        assertFalse(confirmAndAwait(vm, notice))
        assertNull(db.expenseDao().getExpenseByOriginId("nubank_${notice.id}"))
        assertNull(db.incomeDao().getIncomeByOriginId("nubank_${notice.id}"))
    }

    @Test
    fun t01_installment2x_singleInstallmentMode_calculatesExactTotal() {
        val res = InstallmentPreviewCalculator.calculate(
            inputCents = 25050L,
            installmentCount = 2,
            installmentTotalMode = false
        )
        assertTrue(res is InstallmentPreviewResult.Valid)
        val valid = res as InstallmentPreviewResult.Valid
        assertEquals(2, valid.installmentCount)
        assertEquals(listOf(25050L, 25050L), valid.perInstallmentCents)
        assertEquals(50100L, valid.totalCents)
        assertEquals(0, valid.remainderCount)
    }

    @Test
    fun t02_installment6x_totalMode_dividesTotalEvenly() {
        val res = InstallmentPreviewCalculator.calculate(
            inputCents = 120000L,
            installmentCount = 6,
            installmentTotalMode = true
        )
        assertTrue(res is InstallmentPreviewResult.Valid)
        val valid = res as InstallmentPreviewResult.Valid
        assertEquals(6, valid.installmentCount)
        assertEquals(List(6) { 20000L }, valid.perInstallmentCents)
        assertEquals(120000L, valid.totalCents)
        assertEquals(20000L, valid.regularInstallmentCents)
    }

    @Test
    fun t03_installment48x_boundaryMaxAcceptedInBothModes() {
        val totalMode = InstallmentPreviewCalculator.calculate(480000L, 48, true) as InstallmentPreviewResult.Valid
        assertEquals(48, totalMode.perInstallmentCents.size)
        assertEquals(480000L, totalMode.perInstallmentCents.sum())

        val singleMode = InstallmentPreviewCalculator.calculate(10000L, 48, false) as InstallmentPreviewResult.Valid
        assertEquals(48, singleMode.perInstallmentCents.size)
        assertEquals(480000L, singleMode.totalCents)
    }

    @Test
    fun t04_installmentResidualCents_distributesToEarliestInstallmentsWithoutLoss() {
        val res = InstallmentPreviewCalculator.calculate(
            inputCents = 10000L,
            installmentCount = 3,
            installmentTotalMode = true
        ) as InstallmentPreviewResult.Valid

        assertEquals(listOf(3334L, 3333L, 3333L), res.perInstallmentCents)
        assertEquals(3334L, res.firstInstallmentCents)
        assertEquals(3333L, res.regularInstallmentCents)
        assertEquals(1, res.remainderCount)
        assertEquals(10000L, res.perInstallmentCents.sum())

        val resTwoRem = InstallmentPreviewCalculator.calculate(
            inputCents = 10001L,
            installmentCount = 3,
            installmentTotalMode = true
        ) as InstallmentPreviewResult.Valid
        assertEquals(listOf(3334L, 3334L, 3333L), resTwoRem.perInstallmentCents)
        assertEquals(2, resTwoRem.remainderCount)
        assertEquals(10001L, resTwoRem.perInstallmentCents.sum())
    }

    @Test
    fun t05_invalidInstallmentCount_isBlocked() {
        assertTrue(InstallmentPreviewCalculator.calculate(10000L, 1, false) is InstallmentPreviewResult.Invalid)
        assertTrue(InstallmentPreviewCalculator.calculate(10000L, 0, true) is InstallmentPreviewResult.Invalid)
        assertTrue(InstallmentPreviewCalculator.calculate(10000L, 49, false) is InstallmentPreviewResult.Invalid)
        assertTrue(InstallmentPreviewCalculator.calculate(10000L, null, false) is InstallmentPreviewResult.Invalid)
    }

    @Test
    fun t06_zeroOrNegativeOrNullAmount_isBlocked() {
        assertTrue(InstallmentPreviewCalculator.calculate(0L, 3, false) is InstallmentPreviewResult.Invalid)
        assertTrue(InstallmentPreviewCalculator.calculate(-500L, 3, true) is InstallmentPreviewResult.Invalid)
        assertTrue(InstallmentPreviewCalculator.calculate(null, 3, false) is InstallmentPreviewResult.Invalid)
    }

    @Test
    fun t07_sumOfPersistedInstallmentsMatchesPurchaseTotal_exactCents() = runBlocking {
        val id = repo.insertExpenseDirectCents(
            description = "Monitor 4K",
            invoiceName = "DELL",
            amountCents = 10001L,
            categoryId = catEletronicosId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            creditCardId = cardNubankId,
            creditCardName = "Nubank Ultravioleta",
            installmentTotalMode = true
        )
        val parcels = inMemoryDb.expenseDao().getInstallmentsByMasterId(id)
        assertEquals(3, parcels.size)
        assertEquals(10001L, parcels.sumOf { it.effectiveCents })
        assertEquals(listOf(3334L, 3334L, 3333L), parcels.map { it.effectiveCents })
    }

    @Test
    fun t08_overflowInSingleInstallmentMode_isBlockedSafely() {
        val nearMax = Long.MAX_VALUE / 2L
        val res = InstallmentPreviewCalculator.calculate(
            inputCents = nearMax,
            installmentCount = 3,
            installmentTotalMode = false
        )
        assertTrue("Overflow deve retornar Invalid sem wraparound", res is InstallmentPreviewResult.Invalid)
    }

    // =========================================================================
    // SEÇÃO 9–14: EDIÇÃO E CONVERSÃO DE GASTOS EXISTENTES NO REPOSITÓRIO
    // =========================================================================

    @Test
    fun t09_ordinaryExpenseEditWithoutInstallment_continuesWorkingNormally() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Jantar",
            invoiceName = "BISTRO",
            amountCents = 15000L,
            categoryId = catAlimId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 4),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId,
            creditCardName = "Nubank Ultravioleta"
        )
        val snap = repo.getExpenseVersioned(expId)!!
        val res = repo.updateExpenseUnified(
            id = expId,
            expectedToken = snap.token,
            description = "Jantar Especial",
            categoryId = catAlimId,
            date = snap.data.date,
            notes = "Aniversário",
            invoiceName = "BISTRO SP",
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 18000L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId
        )
        assertTrue(res is UpdateResult.Success)
        val updated = inMemoryDb.expenseDao().getExpenseById(expId)!!
        assertFalse(updated.isInstallment)
        assertEquals(18000L, updated.effectiveCents)
        assertEquals("Jantar Especial", updated.description)
        assertTrue(inMemoryDb.expenseDao().getInstallmentsByMasterId(expId).isEmpty())
    }

    @Test
    fun t10_convertStandaloneCreditExpense_preservesIdSyncUuidOriginIdCompetenceAndCreatesFutureInstallments() = runBlocking {
        // Compra dia 15 com closingDay 10 -> competência 2026-04
        val purchaseDate = dateMillis(2026, 3, 15)
        val expId = repo.insertExpenseDirectCents(
            description = "Geladeira",
            invoiceName = "MAGALU",
            amountCents = 120000L,
            categoryId = catEletronicosId,
            paymentMethod = "credit_card",
            date = purchaseDate,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId,
            creditCardName = "Nubank Ultravioleta",
            originId = "orig_magalu_1"
        )
        val before = repo.getExpenseVersioned(expId)!!
        assertEquals("2026-04", before.data.month)

        val res = repo.convertExpenseToInstallmentsSecure(
            id = expId,
            expectedToken = before.token,
            description = "Geladeira Frost Free",
            categoryId = catEletronicosId,
            date = purchaseDate,
            notes = "Convertido",
            invoiceName = "MAGALU",
            amountCents = 120000L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 4,
            installmentTotalMode = true
        )
        assertTrue("Conversão deveria ter sucesso, mas retornou: $res", res is UpdateResult.Success)

        val all = inMemoryDb.expenseDao().getAllExpenses().first()
        assertEquals(4, all.size)

        val parcels = inMemoryDb.expenseDao().getInstallmentsByMasterId(expId)
        assertEquals(4, parcels.size)

        val p1 = parcels[0]
        assertEquals(expId, p1.id)
        assertEquals(before.data.syncUuid, p1.syncUuid)
        assertEquals("orig_magalu_1", p1.originId)
        assertEquals("2026-04", p1.month)
        assertTrue(p1.isInstallment)
        assertEquals(1, p1.currentInstallment)
        assertEquals(4, p1.totalInstallments)
        assertEquals(expId, p1.masterExpenseId)
        assertEquals(30000L, p1.effectiveCents)

        assertEquals(listOf("2026-04", "2026-05", "2026-06", "2026-07"), parcels.map { it.month })
        assertEquals(listOf(1, 2, 3, 4), parcels.map { it.currentInstallment })
        assertEquals(listOf("orig_magalu_1", "orig_magalu_1/2", "orig_magalu_1/3", "orig_magalu_1/4"), parcels.map { it.originId })
        assertEquals(120000L, parcels.sumOf { it.effectiveCents })
        assertTrue(parcels.all { !it.isRecurring && !it.isFixed && it.creditCardId == cardNubankId })
    }

    @Test
    fun t11_convertWithStaleCasToken_isRejectedWithZeroPartialWrites() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Sofá",
            invoiceName = null,
            amountCents = 200000L,
            categoryId = catAlimId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId
        )
        val staleToken = ExpectedRevisionToken.Exact("stale-token-999")
        val res = repo.convertExpenseToInstallmentsSecure(
            id = expId,
            expectedToken = staleToken,
            description = "Sofá",
            categoryId = catAlimId,
            date = dateMillis(2026, 3, 5),
            notes = null,
            invoiceName = null,
            amountCents = 200000L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 5,
            installmentTotalMode = true
        )
        assertTrue(res is UpdateResult.ConcurrencyConflict)
        val all = inMemoryDb.expenseDao().getAllExpenses().first()
        assertEquals(1, all.size)
        assertFalse(all.first().isInstallment)
        assertEquals(200000L, all.first().effectiveCents)
    }

    @Test
    fun t12_convertAlreadyInstallmentExpense_isBlocked() = runBlocking {
        val masterId = repo.insertExpenseDirectCents(
            description = "Notebook",
            invoiceName = null,
            amountCents = 300000L,
            categoryId = catEletronicosId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            creditCardId = cardNubankId,
            installmentTotalMode = true
        )
        val parcels = inMemoryDb.expenseDao().getInstallmentsByMasterId(masterId)
        val p2 = parcels[1]
        val snapP2 = repo.getExpenseVersioned(p2.id)!!

        val res = repo.convertExpenseToInstallmentsSecure(
            id = p2.id,
            expectedToken = snapP2.token,
            description = p2.description,
            categoryId = p2.categoryId,
            date = p2.date,
            notes = null,
            invoiceName = null,
            amountCents = p2.effectiveCents,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 4,
            installmentTotalMode = true
        )
        assertTrue(res is UpdateResult.ValidationError)
        assertEquals(3, inMemoryDb.expenseDao().getAllExpenses().first().size)
    }

    @Test
    fun t13_convertRecurringMasterOrOccurrence_isBlocked() = runBlocking {
        val recMasterId = repo.insertExpenseDirectCents(
            description = "Streaming",
            invoiceName = null,
            amountCents = 5990L,
            categoryId = catEletronicosId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 2),
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId
        )
        val masterSnap = repo.getExpenseVersioned(recMasterId)!!
        val resMaster = repo.convertExpenseToInstallmentsSecure(
            id = recMasterId,
            expectedToken = masterSnap.token,
            description = "Streaming",
            categoryId = catEletronicosId,
            date = masterSnap.data.date,
            notes = null,
            invoiceName = null,
            amountCents = 5990L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 2,
            installmentTotalMode = false
        )
        assertTrue(resMaster is UpdateResult.ValidationError)

        repo.spawnRecurringsForMonth("2026-04")
        val instances = inMemoryDb.expenseDao().getRecurringInstances(recMasterId)
        assertTrue(instances.isNotEmpty())
        val inst = instances.first()
        val instSnap = repo.getExpenseVersioned(inst.id)!!
        val resInst = repo.convertExpenseToInstallmentsSecure(
            id = inst.id,
            expectedToken = instSnap.token,
            description = inst.description,
            categoryId = inst.categoryId,
            date = inst.date,
            notes = null,
            invoiceName = null,
            amountCents = inst.effectiveCents,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 3,
            installmentTotalMode = false
        )
        assertTrue(resInst is UpdateResult.ValidationError)
        assertEquals(0, inMemoryDb.expenseDao().getInstallmentsByMasterId(inst.id).size)
    }

    @Test
    fun t14_convertWithIncompatibleSplit_isBlocked_andValidSplitReplicatesAcrossInstallments() = runBlocking {
        // Caso A: participante não pagador quitado bloqueia conversão
        val settledSplits = ExpenseSplitCalculator.buildEqualSplit(
            expenseId = 0L,
            totalCents = 10000L,
            participantNames = listOf("Você", "Ana"),
            payerIndex = 0
        ).mapIndexed { i, p -> if (i == 1) p.copy(isSettled = true, settledAtMillis = 12345L) else p }

        val idSettled = repo.insertExpenseDirectCents(
            description = "Viagem",
            invoiceName = null,
            amountCents = 10000L,
            categoryId = catAlimId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId,
            splitParticipants = settledSplits
        )
        val snapSettled = repo.getExpenseVersioned(idSettled)!!
        val resBlocked = repo.convertExpenseToInstallmentsSecure(
            id = idSettled,
            expectedToken = snapSettled.token,
            description = "Viagem",
            categoryId = catAlimId,
            date = snapSettled.data.date,
            notes = null,
            invoiceName = null,
            amountCents = 10000L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 2,
            installmentTotalMode = true
        )
        assertTrue(resBlocked is UpdateResult.ValidationError)
        assertEquals(0, inMemoryDb.expenseDao().getInstallmentsByMasterId(idSettled).size)

        // Caso B: rateio em aberto compatível é replicado nas parcelas 1..N
        val openSplits = ExpenseSplitCalculator.buildEqualSplit(
            expenseId = 0L,
            totalCents = 12000L,
            participantNames = listOf("Você", "Carlos"),
            payerIndex = 0
        )
        val idOpen = repo.insertExpenseDirectCents(
            description = "Passeio",
            invoiceName = null,
            amountCents = 12000L,
            categoryId = catAlimId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId,
            splitParticipants = openSplits
        )
        val snapOpen = repo.getExpenseVersioned(idOpen)!!
        val resAllowed = repo.convertExpenseToInstallmentsSecure(
            id = idOpen,
            expectedToken = snapOpen.token,
            description = "Passeio",
            categoryId = catAlimId,
            date = snapOpen.data.date,
            notes = null,
            invoiceName = null,
            amountCents = 12000L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 3,
            installmentTotalMode = true,
            splitParticipants = openSplits
        )
        assertTrue(resAllowed is UpdateResult.Success)
        val parcels = inMemoryDb.expenseDao().getInstallmentsByMasterId(idOpen)
        assertEquals(3, parcels.size)
        for (p in parcels) {
            val parts = inMemoryDb.expenseSplitDao().getParticipantsForExpenseOnce(p.id)
            assertEquals(2, parts.size)
            assertEquals(p.effectiveCents, parts.sumOf { it.amountCents })
        }
    }

    // =========================================================================
    // SEÇÃO 16–22: REVISÃO NUBANK (CATEGORIA + PARCELAMENTO + IDEMPOTÊNCIA)
    // =========================================================================

    @Test
    fun t16_nubankSinglePurchase_savesWithDefaultOrSelectedCategory() = runBlocking {
        val (db, cat1, _) = setupSingletonForVm()
        val item = enqueueParsed(id = "nb_single_1", amountCents = 8500L, description = "IFOOD RESTAURANTE")

        val vm = FinanceViewModel(app)
        val ok = confirmAndAwait(
            vm = vm,
            item = item,
            categoryId = cat1
        )
        assertTrue(ok)
        val saved = db.expenseDao().getAllExpenses().first()
        assertEquals(1, saved.size)
        assertFalse(saved.first().isInstallment)
        assertEquals(cat1, saved.first().categoryId)
        assertEquals(8500L, saved.first().effectiveCents)
    }

    @Test
    fun t17_t18_t22_nubankInstallment_bothModesAndExplicitCategoryAppliedToAllInstallmentsAndQueueConfirmed() = runBlocking {
        val (db, cat1, cat2) = setupSingletonForVm()

        // Modo 1: Dividir valor total em 4x + categoria explicitamente alterada (cat2 = Eletrônicos)
        val itemTotal = enqueueParsed(
            id = "nb_inst_total",
            amountCents = 100000L,
            description = "KABUM HARDWARE",
            invoiceName = "KABUM",
            timestampMillis = dateMillis(2026, 3, 12) // closingDay 10 -> 2026-04
        )
        val vm = FinanceViewModel(app)
        val seedDeadline = System.currentTimeMillis() + 3_000L
        while (db.categoryDao().getAllCategories().first().size < 4 && System.currentTimeMillis() < seedDeadline) {
            ShadowLooper.idleMainLooper()
            delay(25)
        }
        ShadowLooper.idleMainLooper()
        val catsBeforeConfirm = db.categoryDao().getAllCategories().first()

        val okTotal = confirmAndAwait(
            vm = vm,
            item = itemTotal,
            categoryId = cat2,
            isInstallment = true,
            totalInstallments = 4,
            installmentTotalMode = true
        )
        assertTrue(okTotal)

        val all = db.expenseDao().getAllExpenses().first()
        assertEquals(4, all.size)
        val expectedOriginPrefix = "nubank_${itemTotal.id}"
        val master = db.expenseDao().getExpenseByOriginId(expectedOriginPrefix)!!
        val parcels = db.expenseDao().getInstallmentsByMasterId(master.id)
        assertEquals(4, parcels.size)
        assertTrue(parcels.all { it.categoryId == cat2 })
        assertTrue(parcels.all { it.isInstallment && it.totalInstallments == 4 })
        assertEquals(listOf(25000L, 25000L, 25000L, 25000L), parcels.map { it.effectiveCents })
        assertEquals(listOf("2026-04", "2026-05", "2026-06", "2026-07"), parcels.map { it.month })
        assertEquals(expectedOriginPrefix, parcels[0].originId)
        assertEquals("$expectedOriginPrefix/2", parcels[1].originId)
        assertEquals("$expectedOriginPrefix/4", parcels[3].originId)

        // Modo 2: Valor da parcela (3x de R$ 200,00)
        val itemSingle = enqueueParsed(
            id = "nb_inst_single",
            amountCents = 20000L,
            description = "LOJA TENIS",
            invoiceName = "CENTAURO",
            timestampMillis = dateMillis(2026, 3, 5)
        )
        val okSingle = confirmAndAwait(
            vm = vm,
            item = itemSingle,
            categoryId = cat1,
            isInstallment = true,
            totalInstallments = 3,
            installmentTotalMode = false
        )
        assertTrue(okSingle)
        val mSingle = db.expenseDao().getExpenseByOriginId("nubank_${itemSingle.id}")!!
        val parcelsSingle = db.expenseDao().getInstallmentsByMasterId(mSingle.id)
        assertEquals(3, parcelsSingle.size)
        assertEquals(60000L, parcelsSingle.sumOf { it.effectiveCents })
        assertTrue(parcelsSingle.all { it.categoryId == cat1 })

        // Fila marcada como confirmada sem alterar/duplicar categorias globais
        val queueItem = store.getPendingList().first { it.id == itemTotal.id }
        assertTrue(queueItem.isConfirmed)
        assertEquals(catsBeforeConfirm, db.categoryDao().getAllCategories().first())
    }

    @Test
    fun t19_nubankAutoSuggestionAndSafeFallback_whenCategoryNotExplicitlyProvided() = runBlocking {
        val (db, catAlim, _) = setupSingletonForVm()
        val vm = FinanceViewModel(app)
        val seedDeadline = System.currentTimeMillis() + 3_000L
        while (db.categoryDao().getAllCategories().first().size < 4 && System.currentTimeMillis() < seedDeadline) {
            ShadowLooper.idleMainLooper()
            delay(25)
        }
        val activeCats = db.categoryDao().getAllCategories().first { it.isNotEmpty() }

        // Descrição conhecida ("iFood Restaurante") deve sugerir Alimentação
        val foodItem = enqueueParsed(
            id = "nb_auto_food",
            amountCents = 4500L,
            description = "Ifood Restaurante Central",
            invoiceName = "IFOOD"
        )
        assertTrue(confirmAndAwait(vm, foodItem, categoryId = null))
        val savedFood = db.expenseDao().getExpenseByOriginId("nubank_${foodItem.id}")!!
        assertEquals(catAlim, savedFood.categoryId)

        // Descrição desconhecida faz fallback seguro para uma categoria válida de despesa
        val unknownItem = enqueueParsed(
            id = "nb_auto_fallback",
            amountCents = 9900L,
            description = "XYZ COMERCIO UNICO 999",
            invoiceName = null
        )
        assertTrue(confirmAndAwait(vm, unknownItem, categoryId = null))
        val savedUnknown = db.expenseDao().getExpenseByOriginId("nubank_${unknownItem.id}")!!
        assertTrue(activeCats.any { it.id == savedUnknown.categoryId && it.type == "expense" })
    }

    @Test
    fun t20_nubankViewModel_blocksInstallmentsForNonCreditMovements() = runBlocking {
        val (db, cat1, _) = setupSingletonForVm()
        val vm = FinanceViewModel(app)

        val pixSent = enqueueParsed(
            id = "nb_pix_sent",
            type = NubankMovementType.PIX_SENT,
            amountCents = 30000L,
            description = "Pix Joao",
            invoiceName = null,
            paymentMethodSuggested = "pix_debit"
        )
        val debit = enqueueParsed(
            id = "nb_debit",
            type = NubankMovementType.DEBIT_PURCHASE,
            amountCents = 15000L,
            description = "Padaria Debito",
            invoiceName = null,
            paymentMethodSuggested = "pix_debit"
        )
        val pixRecv = enqueueParsed(
            id = "nb_pix_recv",
            type = NubankMovementType.PIX_RECEIVED,
            amountCents = 50000L,
            description = "Pix Recebido",
            invoiceName = null,
            paymentMethodSuggested = "pix_debit"
        )
        val refund = enqueueParsed(
            id = "nb_refund",
            type = NubankMovementType.REFUND,
            amountCents = 8000L,
            description = "Estorno Loja",
            invoiceName = null,
            paymentMethodSuggested = "credit_card"
        )

        assertTrue(confirmAndAwait(vm, pixSent, categoryId = cat1, isInstallment = true, totalInstallments = 5, installmentTotalMode = true))
        assertTrue(confirmAndAwait(vm, debit, categoryId = cat1, isInstallment = true, totalInstallments = 4, installmentTotalMode = false))
        assertTrue(confirmAndAwait(vm, pixRecv, categoryId = cat1, isInstallment = true, totalInstallments = 3, installmentTotalMode = false))
        assertTrue(confirmAndAwait(vm, refund, categoryId = cat1, isInstallment = true, totalInstallments = 2, installmentTotalMode = false))

        val savedExpenses = db.expenseDao().getAllExpenses().first()
        assertEquals(2, savedExpenses.size)
        assertTrue("PIX enviado e débito nunca podem ser parcelados", savedExpenses.all { !it.isInstallment && it.totalInstallments == null })

        val savedIncomes = db.incomeDao().getAllIncomes().first()
        assertEquals(2, savedIncomes.size)
        assertEquals(50000L, db.incomeDao().getIncomeByOriginId("nubank_${pixRecv.id}")?.effectiveCents)
        assertEquals(8000L, db.incomeDao().getIncomeByOriginId("nubank_${refund.id}")?.effectiveCents)
    }

    @Test
    fun t21_nubankInstallment_repeatedConfirmation_isIdempotentByOriginId() = runBlocking {
        val (db, _, cat2) = setupSingletonForVm()
        val item = enqueueParsed(id = "nb_idem_1", amountCents = 90000L, description = "TV 4K")
        val vm = FinanceViewModel(app)

        assertTrue(confirmAndAwait(vm, item, categoryId = cat2, isInstallment = true, totalInstallments = 3, installmentTotalMode = true))
        assertEquals(3, db.expenseDao().getAllExpenses().first().size)

        // Segunda confirmação mesmo passando item antigo (antes de isConfirmed=true) não duplica
        assertTrue(confirmAndAwait(vm, item, categoryId = cat2, isInstallment = true, totalInstallments = 3, installmentTotalMode = true))
        assertEquals(3, db.expenseDao().getAllExpenses().first().size)
    }

    // =========================================================================
    // SEÇÃO 23–26: REGRESSÕES
    // =========================================================================

    @Test
    fun t23_t24_t25_t26_regressions_manualInstallment_editSingleInstallment_reminderAndSortingFlags() = runBlocking {
        // t23: Cadastro manual continua intacto
        val manualId = repo.insertExpenseDirectCents(
            description = "Fogão Manual",
            invoiceName = null,
            amountCents = 90000L,
            categoryId = catAlimId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            creditCardId = cardNubankId,
            installmentTotalMode = true
        )
        assertEquals(3, inMemoryDb.expenseDao().getInstallmentsByMasterId(manualId).size)

        // t24: Edição pontual de uma parcela já existente preserva o parcelamento
        val p2 = inMemoryDb.expenseDao().getInstallmentsByMasterId(manualId)[1]
        val p2Snap = repo.getExpenseVersioned(p2.id)!!
        val editRes = repo.updateExpenseUnified(
            id = p2.id,
            expectedToken = p2Snap.token,
            description = "Fogão Manual Ajustado",
            categoryId = catEletronicosId,
            date = p2.date,
            notes = "Ajuste",
            invoiceName = "LOJA",
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = p2.effectiveCents,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId
        )
        assertTrue(editRes is UpdateResult.Success)
        val p2After = inMemoryDb.expenseDao().getExpenseById(p2.id)!!
        assertTrue(p2After.isInstallment)
        assertEquals(2, p2After.currentInstallment)
        assertEquals(3, p2After.totalInstallments)
        assertEquals(manualId, p2After.masterExpenseId)

        // t25 & t26: Lembrete e flags isRecurring/isFixed preservados após conversão
        val standaloneId = repo.insertExpenseDirectCents(
            description = "Bicicleta",
            invoiceName = null,
            amountCents = 100000L,
            categoryId = catSaudeId,
            paymentMethod = "credit_card",
            date = dateMillis(2026, 3, 5),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = cardNubankId
        )
        repo.saveReminder(standaloneId, reminderDay = 15, reminderHour = 10, reminderMinute = 30)
        val snapStandalone = repo.getExpenseVersioned(standaloneId)!!
        val convRes = repo.convertExpenseToInstallmentsSecure(
            id = standaloneId,
            expectedToken = snapStandalone.token,
            description = "Bicicleta",
            categoryId = catSaudeId,
            date = snapStandalone.data.date,
            notes = null,
            invoiceName = null,
            amountCents = 100000L,
            paymentMethod = "credit_card",
            creditCardId = cardNubankId,
            totalInstallments = 5,
            installmentTotalMode = true
        )
        assertTrue(convRes is UpdateResult.Success)
        val convertedMaster = (convRes as UpdateResult.Success).data
        assertEquals(standaloneId, convertedMaster.canonicalReminderKey)
        assertNotNull(repo.getReminderForExpenseGroup(convertedMaster))
        assertFalse("Parcelamento nunca deve virar recorrente", convertedMaster.isRecurring)
        assertFalse("Parcelamento nunca deve ficar marcado como despesa fixa", convertedMaster.isFixed)
        val allConv = inMemoryDb.expenseDao().getInstallmentsByMasterId(standaloneId)
        assertEquals(5, allConv.size)
        assertTrue(allConv.all { !it.isRecurring && !it.isFixed })
        assertNull(convertedMaster.originalRecurringExpenseId)
    }
}
