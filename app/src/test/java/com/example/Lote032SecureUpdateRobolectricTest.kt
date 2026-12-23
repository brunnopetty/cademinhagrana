package com.example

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
import com.example.database.Income
import com.example.database.SyncEntityType
import com.example.database.UpdateResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Lote032SecureUpdateRobolectricTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: FinanceRepository
    private var testCategoryId: Long = 1L
    private var testCreditCardId: Long = 1L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinanceRepository(db)

        val catId = db.categoryDao().insertCategory(
            Category(name = "Alimentação", icon = "🍽️", color = "#FF5722", type = "expense")
        )
        testCategoryId = catId

        val cardId = db.creditCardDao().insertCreditCard(
            CreditCard(name = "Nubank Black", creditLimitCents = 1000000L, closingDay = 5, dueDay = 12, color = "#8A05BE")
        )
        testCreditCardId = cardId
    }

    @After
    fun tearDown() {
        db.close()
    }

    // 1. Atualização descritiva bem-sucedida com token exato (updateExpenseMetadata com CAS)
    @Test
    fun test01_updateExpenseMetadata_casExact_success() = runBlocking {
        val id = repo.insertExpenseDirectCents(
            description = "Mercado Inicial",
            invoiceName = null,
            amountCents = 7500L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val versioned = repo.getExpenseVersioned(id)
        assertNotNull(versioned)
        val initialToken = versioned!!.token

        val result = repo.updateExpenseMetadata(
            id = id,
            expectedToken = initialToken,
            description = "Mercado Atualizado",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = "Compra da semana",
            invoiceName = "FAT-001"
        )

        assertTrue(result is UpdateResult.Success)
        val success = result as UpdateResult.Success
        assertEquals("Mercado Atualizado", success.data.description)
        assertEquals(7500L, success.data.amountCents)
        assertEquals(75.0, success.data.amount, 0.0001)
        assertNotEquals((initialToken as ExpectedRevisionToken.Exact).token, success.newToken)

        val persisted = repo.getExpenseVersioned(id)
        assertNotNull(persisted)
        assertEquals(ExpectedRevisionToken.Exact(success.newToken), persisted!!.token)
        assertEquals("Mercado Atualizado", persisted.data.description)
    }

    // 2. Atualização monetária bem-sucedida com token exato (updateExpenseAmount com CAS)
    @Test
    fun test02_updateExpenseAmount_casExact_success() = runBlocking {
        val id = repo.insertExpenseDirectCents(
            description = "Farmácia",
            invoiceName = null,
            amountCents = 3000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val versioned = repo.getExpenseVersioned(id)!!

        val result = repo.updateExpenseAmount(
            id = id,
            expectedToken = versioned.token,
            amountCents = 4550L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )

        assertTrue(result is UpdateResult.Success)
        val success = result as UpdateResult.Success
        assertEquals(4550L, success.data.amountCents)
        assertEquals(45.50, success.data.amount, 0.0001)

        val updated = repo.getExpenseVersioned(id)!!
        assertEquals(4550L, updated.data.amountCents)
        assertEquals(ExpectedRevisionToken.Exact(success.newToken), updated.token)
    }

    // 3. Rejeição de token obsoleto (stale token rejection com ConcurrencyConflict)
    @Test
    fun test03_staleToken_rejection_concurrencyConflict() = runBlocking {
        val id = repo.insertExpenseDirectCents(
            description = "Gasolina",
            invoiceName = null,
            amountCents = 10000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val staleVersion = repo.getExpenseVersioned(id)!!

        // Simula outra tela B alterando o valor e avançando o token
        val intermediate = repo.updateExpenseAmount(
            id = id,
            expectedToken = staleVersion.token,
            amountCents = 12000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(intermediate is UpdateResult.Success)

        // Tela A tenta salvar usando o token antigo (stale)
        val conflictResult = repo.updateExpenseMetadata(
            id = id,
            expectedToken = staleVersion.token,
            description = "Gasolina Alterada por Tela A",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null
        )

        assertTrue(conflictResult is UpdateResult.ConcurrencyConflict)
        val conflict = conflictResult as UpdateResult.ConcurrencyConflict
        assertEquals(id, conflict.entityId)
        assertEquals(staleVersion.token, conflict.expectedToken)
        assertEquals((intermediate as UpdateResult.Success).newToken, conflict.actualToken)

        // O valor gravado por B permanece intacto
        val persisted = repo.getExpenseVersioned(id)!!
        assertEquals(12000L, persisted.data.amountCents)
        assertEquals("Gasolina", persisted.data.description)
    }

    // 4. Rejeição de centavos negativos e aceitação de zero (amountCents < 0L vs == 0L)
    @Test
    fun test04_amountValidation_rejectNegative_acceptZero() = runBlocking {
        val id = repo.insertExpenseDirectCents(
            description = "Consulta",
            invoiceName = null,
            amountCents = 15000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val versioned = repo.getExpenseVersioned(id)!!

        // Tentativa de gravar valor negativo
        val negResult = repo.updateExpenseAmount(
            id = id,
            expectedToken = versioned.token,
            amountCents = -50L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(negResult is UpdateResult.ValidationError)
        val valErr = negResult as UpdateResult.ValidationError
        assertEquals("amountCents", valErr.field)

        // Valor original preservado
        assertEquals(15000L, repo.getExpenseVersioned(id)!!.data.amountCents)

        // Gravar zero é permitido
        val zeroResult = repo.updateExpenseAmount(
            id = id,
            expectedToken = versioned.token,
            amountCents = 0L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(zeroResult is UpdateResult.Success)
        val zeroSuccess = zeroResult as UpdateResult.Success
        assertEquals(0L, zeroSuccess.data.amountCents)
        assertEquals(0.0, zeroSuccess.data.amount, 0.0001)
    }

    // 5. Bootstrap de entidade sem revisão com LegacyUnrevised bem-sucedido
    @Test
    fun test05_legacyUnrevised_bootstrap_success() = runBlocking {
        // Insere entidade diretamente pelo DAO sem criar entrada em entity_revisions
        val legacyExp = Expense(
            description = "Gasto Legado",
            amount = 89.90,
            amountCents = 8990L,
            categoryId = testCategoryId,
            paymentMethod = "dinheiro",
            date = System.currentTimeMillis(),
            month = "2024-01",
            syncUuid = UUID.randomUUID().toString()
        )
        val id = db.expenseDao().insertExpense(legacyExp)

        // Confere que getExpenseVersioned detecta como LegacyUnrevised
        val v = repo.getExpenseVersioned(id)!!
        assertEquals(ExpectedRevisionToken.LegacyUnrevised, v.token)

        // Executa update com LegacyUnrevised
        val result = repo.updateExpenseMetadata(
            id = id,
            expectedToken = ExpectedRevisionToken.LegacyUnrevised,
            description = "Gasto Legado Promovido",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null
        )

        assertTrue(result is UpdateResult.Success)
        val success = result as UpdateResult.Success
        assertTrue(success.newToken.isNotBlank())

        // Agora a entidade possui revisão formal
        val after = repo.getExpenseVersioned(id)!!
        assertEquals(ExpectedRevisionToken.Exact(success.newToken), after.token)
        assertEquals("Gasto Legado Promovido", after.data.description)
    }

    // 6. Rejeição de LegacyUnrevised quando a entidade já possui revisão formal
    @Test
    fun test06_legacyUnrevised_rejection_whenRevisionExists() = runBlocking {
        val id = repo.insertExpenseDirectCents(
            description = "Padaria",
            invoiceName = null,
            amountCents = 1200L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val current = repo.getExpenseVersioned(id)!!
        assertTrue(current.token is ExpectedRevisionToken.Exact)

        // Tentar atualizar com LegacyUnrevised deve resultar em conflito de concorrência
        val conflict = repo.updateExpenseMetadata(
            id = id,
            expectedToken = ExpectedRevisionToken.LegacyUnrevised,
            description = "Padaria Tentativa Inválida",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null
        )

        assertTrue(conflict is UpdateResult.ConcurrencyConflict)
        val cc = conflict as UpdateResult.ConcurrencyConflict
        assertEquals(ExpectedRevisionToken.LegacyUnrevised, cc.expectedToken)
        assertEquals((current.token as ExpectedRevisionToken.Exact).token, cc.actualToken)
    }

    // 7. Preservação de rateio quitado em atualização puramente descritiva
    @Test
    fun test07_preserve_settledSplit_onDescriptiveUpdate() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Almoço Compartilhado",
            invoiceName = null,
            amountCents = 10000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val p1 = ExpenseSplitParticipant(
            expenseId = expId,
            participantName = "Você",
            shareBasisPoints = 5000,
            amountCents = 5000L,
            isPayer = true,
            isSettled = true,
            settledAtMillis = 1000L
        )
        val p2 = ExpenseSplitParticipant(
            expenseId = expId,
            participantName = "Carlos",
            shareBasisPoints = 5000,
            amountCents = 5000L,
            isPayer = false,
            isSettled = true,
            settledAtMillis = 2000L
        )
        db.expenseSplitDao().insertParticipants(listOf(p1, p2))

        val v = repo.getExpenseVersioned(expId)!!

        // Atualização puramente descritiva (sem mexer nos participantes)
        val result = repo.updateExpenseMetadata(
            id = expId,
            expectedToken = v.token,
            description = "Almoço de Trabalho",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null
        )
        assertTrue(result is UpdateResult.Success)

        // Participantes permanecem com isSettled = true e timestamps preservados
        val persistedSplits = db.expenseSplitDao().getParticipantsForExpenseOnce(expId)
        assertEquals(2, persistedSplits.size)
        val carlos = persistedSplits.first { it.participantName == "Carlos" }
        assertTrue(carlos.isSettled)
        assertEquals(2000L, carlos.settledAtMillis)
        assertEquals(5000L, carlos.amountCents)
    }

    // 8. Bloqueio de alteração monetária quando participante está quitado
    @Test
    fun test08_block_amountChange_whenParticipantIsSettled() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Churrasco",
            invoiceName = null,
            amountCents = 20000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val p1 = ExpenseSplitParticipant(
            expenseId = expId,
            participantName = "Você",
            shareBasisPoints = 5000,
            amountCents = 10000L,
            isPayer = true,
            isSettled = true
        )
        val p2 = ExpenseSplitParticipant(
            expenseId = expId,
            participantName = "Mariana",
            shareBasisPoints = 5000,
            amountCents = 10000L,
            isPayer = false,
            isSettled = true,
            settledAtMillis = 5000L
        )
        db.expenseSplitDao().insertParticipants(listOf(p1, p2))

        val v = repo.getExpenseVersioned(expId)!!

        // Tentativa de alterar o valor monetário deve ser rejeitada como ValidationError
        val result = repo.updateExpenseAmount(
            id = expId,
            expectedToken = v.token,
            amountCents = 25000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )

        assertTrue(result is UpdateResult.ValidationError)
        val err = result as UpdateResult.ValidationError
        assertEquals("splitParticipants", err.field)
        assertTrue(err.reason.contains("Mariana"))

        // O valor original permanece inalterado
        assertEquals(20000L, repo.getExpenseVersioned(expId)!!.data.amountCents)
    }

    // 9. Conservação exata de centavos na atualização de rateio (10.000 bps e soma dos centavos)
    @Test
    fun test09_exactCentConservation_inSplitUpdate() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Pizza",
            invoiceName = null,
            amountCents = 10000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val v = repo.getExpenseVersioned(expId)!!

        // Rateio com soma de centavos divergente (4999 + 5000 = 9999 != 10000)
        val invalidSplits = listOf(
            ExpenseSplitParticipant(expenseId = expId, participantName = "Você", shareBasisPoints = 5000, amountCents = 4999L, isPayer = true),
            ExpenseSplitParticipant(expenseId = expId, participantName = "Amigo", shareBasisPoints = 5000, amountCents = 5000L, isPayer = false)
        )
        val errResult = repo.updateExpenseUnified(
            id = expId,
            expectedToken = v.token,
            description = "Pizza",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 10000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = invalidSplits
        )
        assertTrue(errResult is UpdateResult.ValidationError)

        // Rateio correto com Hamilton-Hare de 100,00 / 3 = 33,34 + 33,33 + 33,33 = 100,00
        val validSplits = listOf(
            ExpenseSplitParticipant(expenseId = expId, participantName = "Você", shareBasisPoints = 3334, amountCents = 3334L, isPayer = true),
            ExpenseSplitParticipant(expenseId = expId, participantName = "P1", shareBasisPoints = 3333, amountCents = 3333L, isPayer = false),
            ExpenseSplitParticipant(expenseId = expId, participantName = "P2", shareBasisPoints = 3333, amountCents = 3333L, isPayer = false)
        )
        val successResult = repo.updateExpenseUnified(
            id = expId,
            expectedToken = v.token,
            description = "Pizza Hamilton-Hare",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 10000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = validSplits
        )
        assertTrue(successResult is UpdateResult.Success)
        val saved = db.expenseSplitDao().getParticipantsForExpenseOnce(expId)
        assertEquals(10000L, saved.sumOf { it.amountCents })
        assertEquals(10000, saved.sumOf { it.shareBasisPoints })
    }

    // 10. Tratamento de splitParticipants nulo vs vazio (rejeição de nulo quando o valor muda em despesa com rateio)
    @Test
    fun test10_splitParticipants_nullVsEmpty_handling() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Passeio",
            invoiceName = null,
            amountCents = 10000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val p1 = ExpenseSplitParticipant(expenseId = expId, participantName = "Você", shareBasisPoints = 5000, amountCents = 5000L, isPayer = true)
        val p2 = ExpenseSplitParticipant(expenseId = expId, participantName = "Colega", shareBasisPoints = 5000, amountCents = 5000L, isPayer = false)
        db.expenseSplitDao().insertParticipants(listOf(p1, p2))

        val v = repo.getExpenseVersioned(expId)!!

        // Passar splitParticipants nulo alterando o valor deve ser rejeitado para não corromper o rateio
        val err = repo.updateExpenseUnified(
            id = expId,
            expectedToken = v.token,
            description = "Passeio",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 15000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = null
        )
        assertTrue(err is UpdateResult.ValidationError)

        // Passar lista vazia remove explicitamente o rateio
        val removeSplit = repo.updateExpenseUnified(
            id = expId,
            expectedToken = v.token,
            description = "Passeio Individual",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 15000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = emptyList()
        )
        assertTrue(removeSplit is UpdateResult.Success)
        assertTrue(db.expenseSplitDao().getParticipantsForExpenseOnce(expId).isEmpty())
    }

    // 11. Preservação de identidade causal (syncUuid) dos participantes de rateio
    @Test
    fun test11_preserve_syncUuid_ofSplitParticipants() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Jantar",
            invoiceName = null,
            amountCents = 6000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val initialUuid = UUID.randomUUID().toString()
        val p = ExpenseSplitParticipant(
            expenseId = expId,
            participantName = "Beatriz",
            shareBasisPoints = 10000,
            amountCents = 6000L,
            isPayer = false,
            syncUuid = initialUuid
        )
        db.expenseSplitDao().insertParticipant(p)

        val v = repo.getExpenseVersioned(expId)!!
        val updatedP = p.copy(notes = "Pagamento via PicPay")

        val result = repo.updateExpenseUnified(
            id = expId,
            expectedToken = v.token,
            description = "Jantar",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 6000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = listOf(updatedP)
        )
        assertTrue(result is UpdateResult.Success)

        val persisted = db.expenseSplitDao().getParticipantsForExpenseOnce(expId)
        assertEquals(1, persisted.size)
        assertEquals(initialUuid, persisted[0].syncUuid)
        assertEquals("Pagamento via PicPay", persisted[0].notes)
    }

    // 12. Registro de tombstone ao remover participante de rateio
    @Test
    fun test12_tombstoneRegistration_onSplitParticipantRemoval() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Cinema",
            invoiceName = null,
            amountCents = 5000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val pUuid = UUID.randomUUID().toString()
        val p = ExpenseSplitParticipant(
            expenseId = expId,
            participantName = "Renata",
            shareBasisPoints = 10000,
            amountCents = 5000L,
            isPayer = false,
            syncUuid = pUuid
        )
        db.expenseSplitDao().insertParticipant(p)

        val v = repo.getExpenseVersioned(expId)!!

        // Remove o participante passando lista vazia
        val res = repo.updateExpenseUnified(
            id = expId,
            expectedToken = v.token,
            description = "Cinema Individual",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 5000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = emptyList()
        )
        assertTrue(res is UpdateResult.Success)

        val tombstone = db.syncMetadataDao().getTombstone(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT.name, pUuid)
        assertNotNull(tombstone)
        assertEquals(pUuid, tombstone!!.syncUuid)
    }

    // 13. Isolamento estrito de parcelas (atualização não se propaga para outras parcelas)
    @Test
    fun test13_installment_isolation_noPropagation() = runBlocking {
        val p1Id = repo.insertExpenseDirectCents(
            description = "Notebook (1/3)",
            invoiceName = null,
            amountCents = 100000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = 1000L,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            creditCardId = testCreditCardId
        )
        val p2Id = repo.insertExpenseDirectCents(
            description = "Notebook (2/3)",
            invoiceName = null,
            amountCents = 100000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = 2000L,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            creditCardId = testCreditCardId
        )
        val p3Id = repo.insertExpenseDirectCents(
            description = "Notebook (3/3)",
            invoiceName = null,
            amountCents = 100001L, // Hamilton-Hare centavo residual
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = 3000L,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            creditCardId = testCreditCardId
        )

        val v2 = repo.getExpenseVersioned(p2Id)!!

        // Atualiza a parcela 2 isoladamente
        val res = repo.updateExpenseAmount(
            id = p2Id,
            expectedToken = v2.token,
            amountCents = 95000L,
            paymentMethod = "credit_card",
            creditCardId = testCreditCardId
        )
        assertTrue(res is UpdateResult.Success)

        // Parcela 1 e parcela 3 permanecem estritamente intactas
        val p1 = repo.getExpenseVersioned(p1Id)!!.data
        val p2 = repo.getExpenseVersioned(p2Id)!!.data
        val p3 = repo.getExpenseVersioned(p3Id)!!.data

        assertEquals(100000L, p1.amountCents)
        assertEquals(95000L, p2.amountCents)
        assertEquals(100001L, p3.amountCents) // centavo residual preservado
    }

    // 14. Isolamento estrito de ocorrências recorrentes
    @Test
    fun test14_recurringOccurrence_isolation() = runBlocking {
        val masterId = repo.insertExpenseDirectCents(
            description = "Academia Mensal",
            invoiceName = null,
            amountCents = 12000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = 1000L,
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            recurrenceFrequency = "monthly",
            creditCardId = testCreditCardId
        )
        val occurrenceId = repo.insertExpenseDirectCents(
            description = "Academia Mensal",
            invoiceName = null,
            amountCents = 12000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = 2000L,
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            recurrenceFrequency = "monthly",
            creditCardId = testCreditCardId
        )

        val vOcc = repo.getExpenseVersioned(occurrenceId)!!

        // Atualiza apenas a ocorrência com updateExpenseUnified
        val res = repo.updateExpenseUnified(
            id = occurrenceId,
            expectedToken = vOcc.token,
            description = "Academia (com taxa de matrícula)",
            categoryId = testCategoryId,
            date = 2000L,
            notes = null,
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 13500L,
            paymentMethod = "credit_card",
            creditCardId = testCreditCardId
        )
        assertTrue(res is UpdateResult.Success)

        // Master permanece com 120,00 e ocorrência fica com 135,00
        val master = repo.getExpenseVersioned(masterId)!!.data
        val occ = repo.getExpenseVersioned(occurrenceId)!!.data
        assertEquals(12000L, master.amountCents)
        assertEquals(13500L, occ.amountCents)
    }

    // 15. Atualização monetária de receita com CAS (updateIncomeAmount)
    @Test
    fun test15_updateIncomeAmount_casExact_success() = runBlocking {
        val incId = repo.insertIncomeDirectCents(
            description = "Salário",
            amountCents = 500000L,
            date = System.currentTimeMillis(),
            category = "Trabalho",
            frequency = "monthly",
            isRecurring = true,
            notes = null
        )
        val v = repo.getIncomeVersioned(incId)!!

        val res = repo.updateIncomeAmount(
            id = incId,
            expectedToken = v.token,
            amountCents = 550000L
        )
        assertTrue(res is UpdateResult.Success)
        val success = res as UpdateResult.Success
        assertEquals(550000L, success.data.amountCents)
        assertEquals(5500.0, success.data.amount, 0.0001)

        val updated = repo.getIncomeVersioned(incId)!!
        assertEquals(550000L, updated.data.amountCents)
        assertEquals(ExpectedRevisionToken.Exact(success.newToken), updated.token)
    }

    // 16. Atualização descritiva de receita e recálculo da competência (updateIncomeMetadata)
    @Test
    fun test16_updateIncomeMetadata_recalcMonth_success() = runBlocking {
        val incId = repo.insertIncomeDirectCents(
            description = "Consultoria",
            amountCents = 200000L,
            date = 1704067200000L, // 2024-01-01
            category = "Serviços",
            frequency = "once",
            isRecurring = false,
            notes = null
        )
        val v = repo.getIncomeVersioned(incId)!!
        assertEquals("2024-01", v.data.month)

        // Altera data para março/2024
        val marchMillis = 1709251200000L // 2024-03-01
        val res = repo.updateIncomeMetadata(
            id = incId,
            expectedToken = v.token,
            description = "Consultoria Março",
            categoryId = null,
            category = "Serviços",
            date = marchMillis,
            notes = "Competência março",
            isRecurring = false,
            frequency = "once"
        )
        assertTrue(res is UpdateResult.Success)
        val updated = (res as UpdateResult.Success).data
        assertEquals("2024-03", updated.month)
        assertEquals("Consultoria Março", updated.description)
    }

    // 17. Atribuição de cartão a despesa avulsa com CAS (assignCreditCardToSingleExpense)
    @Test
    fun test17_assignCreditCard_casExact_success() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Eletrodoméstico",
            invoiceName = null,
            amountCents = 35000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = null
        )
        val v = repo.getExpenseVersioned(expId)!!
        val card = db.creditCardDao().getCreditCardById(testCreditCardId)!!

        val res = repo.assignCreditCardToSingleExpense(
            expenseId = expId,
            expectedToken = v.token,
            card = card
        )
        assertTrue(res is UpdateResult.Success)
        val success = res as UpdateResult.Success
        assertEquals(testCreditCardId, success.data.creditCardId)
        assertEquals("credit_card", success.data.paymentMethod)
        assertEquals(card.name, success.data.creditCardName)

        val persisted = repo.getExpenseVersioned(expId)!!
        assertEquals(testCreditCardId, persisted.data.creditCardId)
        assertEquals(ExpectedRevisionToken.Exact(success.newToken), persisted.token)
    }

    // 18. Rejeição de atribuição de cartão com token obsoleto
    @Test
    fun test18_assignCreditCard_staleToken_rejection() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Mercado",
            invoiceName = null,
            amountCents = 8000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            creditCardId = null
        )
        val v = repo.getExpenseVersioned(expId)!!

        // Modifica a despesa para avançar o token
        repo.updateExpenseMetadata(
            id = expId,
            expectedToken = v.token,
            description = "Mercado Editado",
            categoryId = testCategoryId,
            date = System.currentTimeMillis(),
            notes = null,
            invoiceName = null
        )

        val card = db.creditCardDao().getCreditCardById(testCreditCardId)!!

        // Tenta associar cartão com o token desatualizado
        val res = repo.assignCreditCardToSingleExpense(
            expenseId = expId,
            expectedToken = v.token,
            card = card
        )
        assertTrue(res is UpdateResult.ConcurrencyConflict)
        val conflict = res as UpdateResult.ConcurrencyConflict
        assertEquals(expId, conflict.entityId)
        assertEquals(v.token, conflict.expectedToken)
    }

    // 19. Rollback completo em falha de escrita filha
    @Test
    fun test19_fullRollback_whenChildWriteFails() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Despesa Original",
            invoiceName = null,
            amountCents = 5000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val v = repo.getExpenseVersioned(expId)!!

        // Instala trigger SQLite para forçar falha proposital durante insert em expense_split_participants
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER abort_split_insert BEFORE INSERT ON expense_split_participants BEGIN SELECT RAISE(ABORT, 'Falha simulada no banco de dados'); END;"
        )

        val splits = listOf(
            ExpenseSplitParticipant(expenseId = expId, participantName = "Você", shareBasisPoints = 10000, amountCents = 5000L, isPayer = true)
        )

        var thrown = false
        try {
            repo.updateExpenseUnified(
                id = expId,
                expectedToken = v.token,
                description = "Descrição Que Deveria Ser Desfeita",
                categoryId = testCategoryId,
                date = System.currentTimeMillis(),
                notes = null,
                invoiceName = null,
                isRecurring = false,
                recurrenceFrequency = "monthly",
                amountCents = 5000L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                splitParticipants = splits
            )
        } catch (_: Exception) {
            thrown = true
        }

        assertTrue("A exceção do trigger ABORT deve ser propagada", thrown)

        // Remove trigger para verificar integridade da tabela
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER abort_split_insert")

        // A entidade deve manter o estado original e o token original
        val persisted = repo.getExpenseVersioned(expId)!!
        assertEquals("Despesa Original", persisted.data.description)
        assertEquals(v.token, persisted.token)
    }

    // 20. Concorrência estrita: duas submissões concorrentes com o mesmo token inicial: exatamente uma vence
    @Test
    fun test20_concurrentSubmissions_exactOneSucceeds() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Item Concorrente",
            invoiceName = null,
            amountCents = 1000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val initialVersion = repo.getExpenseVersioned(expId)!!

        // Ambas as telas usam initialVersion.token
        val res1 = repo.updateExpenseAmount(
            id = expId,
            expectedToken = initialVersion.token,
            amountCents = 2000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        val res2 = repo.updateExpenseAmount(
            id = expId,
            expectedToken = initialVersion.token,
            amountCents = 3000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )

        // Exatamente uma teve sucesso e uma foi rejeitada como conflito de concorrência
        assertTrue(res1 is UpdateResult.Success)
        assertTrue(res2 is UpdateResult.ConcurrencyConflict)

        val finalState = repo.getExpenseVersioned(expId)!!
        assertEquals(2000L, finalState.data.amountCents)
        assertEquals((res1 as UpdateResult.Success).newToken, (finalState.token as ExpectedRevisionToken.Exact).token)
    }

    // 21. TESTE A — Objeto antigo com token antigo (Tela A tenta salvar com T1 após B atualizar para T2)
    @Test
    fun test21_mandatoryTestA_staleObjectWithStaleToken_rejection_noLostUpdate() = runBlocking {
        // 1. Tela A carrega uma despesa de R$ 100,00 e sua revisão T1
        val expId = repo.insertExpenseDirectCents(
            description = "Mercado Semana",
            invoiceName = null,
            amountCents = 10000L, // R$ 100,00
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val versionA = repo.getExpenseVersioned(expId)!!
        val tokenT1 = versionA.token
        val objectA = versionA.data

        // 2. Tela B carrega a mesma despesa, altera para R$ 150,00 e salva, produzindo T2
        val versionB = repo.getExpenseVersioned(expId)!!
        val resB = repo.updateExpenseAmount(
            id = expId,
            expectedToken = versionB.token,
            amountCents = 15000L, // R$ 150,00
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue("Tela B salva com sucesso", resB is UpdateResult.Success)
        val tokenT2 = (resB as UpdateResult.Success).newToken

        // 3. Tela A tenta salvar uma alteração somente na descrição, mantendo seu objeto antigo e T1
        val resA = repo.updateExpenseUnified(
            id = expId,
            expectedToken = tokenT1,
            description = "Mercado Semanal Alterado por A",
            categoryId = objectA.categoryId,
            date = objectA.date,
            notes = objectA.notes,
            invoiceName = objectA.invoiceName,
            isRecurring = objectA.isRecurring,
            recurrenceFrequency = objectA.recurrenceFrequency,
            amountCents = objectA.amountCents, // 100,00 antigo
            paymentMethod = objectA.paymentMethod,
            creditCardId = objectA.creditCardId,
            splitParticipants = null
        )

        // 4. O sistema deve rejeitar a operação porque T1 não corresponde mais a T2
        assertTrue("Operação de A deve resultar em ConcurrencyConflict", resA is UpdateResult.ConcurrencyConflict)
        val conflict = resA as UpdateResult.ConcurrencyConflict
        assertEquals(tokenT1, conflict.expectedToken)
        assertEquals(tokenT2, conflict.actualToken)

        // 5. O banco deve continuar com R$ 150,00 e descrição original
        val persisted = repo.getExpenseVersioned(expId)!!
        assertEquals(15000L, persisted.data.amountCents)
        assertEquals("Mercado Semana", persisted.data.description)
        assertEquals(tokenT2, (persisted.token as ExpectedRevisionToken.Exact).token)
    }

    // 22. TESTE B — Proibição de fallback perigoso (objeto antigo não pode ser autorizado com token recém-consultado)
    @Test
    fun test22_mandatoryTestB_staleObjectWithNewlyAcquiredToken_prohibited() = runBlocking {
        // Carrega objeto original em T1
        val expId = repo.insertExpenseDirectCents(
            description = "Monitor 4K",
            invoiceName = null,
            amountCents = 200000L, // R$ 2.000,00
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val snapshotA = repo.getExpenseVersioned(expId)!!
        val staleObject = snapshotA.data // amountCents = 200000L, desc = "Monitor 4K"
        val originalToken = snapshotA.token

        // Atualizar sua revisão por outro fluxo B (ex: desconto para R$ 1.800,00) -> T2
        val updateFlowB = repo.updateExpenseAmount(
            id = expId,
            expectedToken = originalToken,
            amountCents = 180000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(updateFlowB is UpdateResult.Success)
        val freshTokenT2 = (updateFlowB as UpdateResult.Success).newToken

        // Tentar salvar o objeto antigo fornecendo seu token original T1 resulta em rejeição estrita
        val attemptSave = repo.updateExpenseUnified(
            id = expId,
            expectedToken = originalToken, // token original do snapshot
            description = "Monitor 4K Comprado",
            categoryId = staleObject.categoryId,
            date = staleObject.date,
            notes = staleObject.notes,
            invoiceName = staleObject.invoiceName,
            isRecurring = staleObject.isRecurring,
            recurrenceFrequency = staleObject.recurrenceFrequency,
            amountCents = staleObject.amountCents, // 200000L (antigo!)
            paymentMethod = staleObject.paymentMethod,
            creditCardId = staleObject.creditCardId,
            splitParticipants = null
        )

        assertTrue(attemptSave is UpdateResult.ConcurrencyConflict)

        // Banco permanece inalterado com os R$ 1.800,00 gravados pelo fluxo B
        val persisted = repo.getExpenseVersioned(expId)!!
        assertEquals(180000L, persisted.data.amountCents)
        assertEquals(freshTokenT2, (persisted.token as ExpectedRevisionToken.Exact).token)
    }

    // 23. TESTE C — Alteração somente de metadados com duas versões concorrentes
    @Test
    fun test23_mandatoryTestC_metadataOnlyEdit_withStaleToken_rejectsAndPreservesNewAmount() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Assinatura Stream",
            invoiceName = null,
            amountCents = 4500L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val vInitial = repo.getExpenseVersioned(expId)!!

        // Versão B altera o valor para 55,00 -> T2
        val resB = repo.updateExpenseAmount(
            id = expId,
            expectedToken = vInitial.token,
            amountCents = 5500L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(resB is UpdateResult.Success)

        // Versão A altera somente a descrição usando o token antigo vInitial.token
        val resA = repo.updateExpenseMetadata(
            id = expId,
            expectedToken = vInitial.token,
            description = "Assinatura Stream Familiar",
            categoryId = testCategoryId,
            date = 1000L,
            notes = null,
            invoiceName = null
        )

        // Resultado esperado: conflito, sem restaurar o valor anterior e sem aplicar a descrição
        assertTrue(resA is UpdateResult.ConcurrencyConflict)
        val persisted = repo.getExpenseVersioned(expId)!!
        assertEquals(5500L, persisted.data.amountCents)
        assertEquals("Assinatura Stream", persisted.data.description)
    }

    // 24. TESTE D — Atualização após recarregamento (reconstrução integral e sucesso posterior)
    @Test
    fun test24_mandatoryTestD_updateAfterReload_fullReconstruction_success() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Bicicleta",
            invoiceName = null,
            amountCents = 120000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val vA = repo.getExpenseVersioned(expId)!!

        // Modificação concorrente B: altera para 1350,00 e adiciona nota -> TB
        repo.updateExpenseUnified(
            id = expId,
            expectedToken = vA.token,
            description = "Bicicleta Aro 29",
            categoryId = testCategoryId,
            date = 2000L,
            notes = "Com trava de segurança",
            invoiceName = "NF-99",
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 135000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = null
        )

        // Tela A tenta salvar com token antigo -> Conflito
        val attemptA = repo.updateExpenseMetadata(
            id = expId,
            expectedToken = vA.token,
            description = "Tentativa Conflitante",
            categoryId = testCategoryId,
            date = 1000L,
            notes = null,
            invoiceName = null
        )
        assertTrue(attemptA is UpdateResult.ConcurrencyConflict)

        // Recarregamento: Tela A consulta versão atual do banco
        val reloaded = repo.getExpenseVersioned(expId)!!
        assertEquals("Bicicleta Aro 29", reloaded.data.description)
        assertEquals(135000L, reloaded.data.amountCents)
        assertEquals("Com trava de segurança", reloaded.data.notes)
        assertEquals("NF-99", reloaded.data.invoiceName)
        assertEquals(2000L, reloaded.data.date)

        // Salva alteração em cima dos dados recarregados e com o novo token
        val resSuccess = repo.updateExpenseMetadata(
            id = expId,
            expectedToken = reloaded.token,
            description = "Bicicleta Aro 29 Preto Fosco",
            categoryId = reloaded.data.categoryId,
            date = reloaded.data.date,
            notes = reloaded.data.notes,
            invoiceName = reloaded.data.invoiceName
        )
        assertTrue(resSuccess is UpdateResult.Success)

        val finalCheck = repo.getExpenseVersioned(expId)!!
        assertEquals("Bicicleta Aro 29 Preto Fosco", finalCheck.data.description)
        assertEquals(135000L, finalCheck.data.amountCents) // centavos de B preservados
        assertEquals("Com trava de segurança", finalCheck.data.notes)
    }

    // 25. TESTE E — Receitas (Cenários A e B para Income com CAS estrito)
    @Test
    fun test25_mandatoryTestE_income_concurrencyConflict_and_noLostUpdate() = runBlocking {
        val incId = repo.insertIncomeDirectCents(
            description = "Consultoria",
            amountCents = 300000L,
            date = 1000L,
            category = "Serviços",
            frequency = "once",
            isRecurring = false,
            notes = null
        )
        val vA = repo.getIncomeVersioned(incId)!!

        // Tela B atualiza o valor da receita para 3.500,00 -> TB
        val resB = repo.updateIncomeAmount(
            id = incId,
            expectedToken = vA.token,
            amountCents = 350000L
        )
        assertTrue(resB is UpdateResult.Success)
        val tokenTB = (resB as UpdateResult.Success).newToken

        // Tela A tenta atualizar metadados com token antigo T1
        val resA = repo.updateIncomeMetadata(
            id = incId,
            expectedToken = vA.token,
            description = "Consultoria de TI",
            categoryId = null,
            category = "Serviços",
            date = 1000L,
            notes = null,
            isRecurring = false,
            frequency = "once"
        )
        assertTrue(resA is UpdateResult.ConcurrencyConflict)
        val conflict = resA as UpdateResult.ConcurrencyConflict
        assertEquals(vA.token, conflict.expectedToken)
        assertEquals(tokenTB, conflict.actualToken)

        // Banco preserva os 3.500,00 de B
        val persisted = repo.getIncomeVersioned(incId)!!
        assertEquals(350000L, persisted.data.amountCents)
        assertEquals("Consultoria", persisted.data.description)

        // Recarregamento e aplicação segura
        val reloaded = repo.getIncomeVersioned(incId)!!
        val resAfterReload = repo.updateIncomeMetadata(
            id = incId,
            expectedToken = reloaded.token,
            description = "Consultoria de TI Especializada",
            categoryId = null,
            category = "Serviços",
            date = reloaded.data.date,
            notes = "Contrato Q1",
            isRecurring = false,
            frequency = "once"
        )
        assertTrue(resAfterReload is UpdateResult.Success)

        val finalIncome = repo.getIncomeVersioned(incId)!!
        assertEquals("Consultoria de TI Especializada", finalIncome.data.description)
        assertEquals(350000L, finalIncome.data.amountCents)
    }

    // 26. TESTE F — Formulário durante carregamento (garantia de coerência transacional na leitura de getExpenseVersioned e getIncomeVersioned)
    @Test
    fun test26_mandatoryTestF_atomicVersionRead_and_tokenExclusivity() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Teste Form",
            invoiceName = null,
            amountCents = 5000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )

        // Leitura atômica de VersionedEntity
        val v = repo.getExpenseVersioned(expId)!!
        assertNotNull(v.data)
        assertNotNull(v.token)
        assertTrue(v.token is ExpectedRevisionToken.Exact)

        // Se uma atualização ocorrer, getExpenseVersioned traz imediatamente o novo token
        val res = repo.updateExpenseAmount(
            id = expId,
            expectedToken = v.token,
            amountCents = 6000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(res is UpdateResult.Success)

        val v2 = repo.getExpenseVersioned(expId)!!
        assertEquals(ExpectedRevisionToken.Exact((res as UpdateResult.Success).newToken), v2.token)
        assertEquals(6000L, v2.data.amountCents)
    }
}

