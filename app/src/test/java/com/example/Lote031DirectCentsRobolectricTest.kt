package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.CsvImportAnalyzer
import com.example.database.ExpenseSplitParticipant
import com.example.database.FinanceRepository
import com.example.database.SyncEntityType
import com.example.domain.MoneyFormatter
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
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Lote031DirectCentsRobolectricTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: FinanceRepository
    private var testCategoryId: Long = 1L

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
    }

    @After
    fun tearDown() {
        db.close()
    }

    // 1. Inserção de despesa de R$ 50,00 resulta em amountCents = 5000
    @Test
    fun test01_insertExpenseDirectCents_exactCentsPreserved() = runBlocking {
        val newId = repo.insertExpenseDirectCents(
            description = "Mercado Central",
            invoiceName = null,
            amountCents = 5000L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )

        val inserted = db.expenseDao().getExpenseById(newId)
        assertNotNull(inserted)
        assertEquals(5000L, inserted!!.amountCents)
        assertEquals(50.0, inserted.amount, 0.0001)
    }

    // 2. Inserção de receita de R$ 120,35 resulta em amountCents = 12035
    @Test
    fun test02_insertIncomeDirectCents_exactCentsPreserved() = runBlocking {
        val newId = repo.insertIncomeDirectCents(
            description = "Consultoria Freelance",
            amountCents = 12035L,
            date = System.currentTimeMillis(),
            category = "salary",
            frequency = "once",
            isRecurring = false,
            notes = "Trabalho pontual"
        )

        val inserted = db.incomeDao().getIncomeById(newId)
        assertNotNull(inserted)
        assertEquals(12035L, inserted!!.amountCents)
        assertEquals(120.35, inserted.amount, 0.0001)
    }

    // 3. O campo amount corresponde à representação derivada dos centavos
    @Test
    fun test03_derivedAmountMatchesExactCents() = runBlocking {
        val idExp = repo.insertExpenseDirectCents(
            description = "Lanche R$ 15,99",
            invoiceName = null,
            amountCents = 1599L,
            categoryId = testCategoryId,
            paymentMethod = "cash",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val exp = db.expenseDao().getExpenseById(idExp)!!
        assertEquals(1599L, exp.amountCents)
        assertEquals(MoneyFormatter.centsToDouble(1599L), exp.amount, 0.00001)
        assertEquals(15.99, exp.amount, 0.00001)

        val idInc = repo.insertIncomeDirectCents(
            description = "Rendimento R$ 0,07",
            amountCents = 7L,
            date = System.currentTimeMillis(),
            category = "investments",
            frequency = "monthly",
            isRecurring = true,
            notes = null
        )
        val inc = db.incomeDao().getIncomeById(idInc)!!
        assertEquals(7L, inc.amountCents)
        assertEquals(0.07, inc.amount, 0.00001)
    }

    // 4. Valores com três ou mais casas decimais são rejeitados sem arredondamento silencioso
    @Test
    fun test04_threeOrMoreDecimalPlacesRejectedWithoutSilentRounding() {
        val result3DecimalsComma = MoneyFormatter.parseFlexibleToCents("10,555")
        assertNull("Valores com 3 casas decimais devem ser rejeitados", result3DecimalsComma)

        val result3DecimalsDot = MoneyFormatter.parseFlexibleToCents("10.555")
        assertNull("Valores com 3 casas decimais com ponto devem ser rejeitados", result3DecimalsDot)

        val result4Decimals = MoneyFormatter.parseFlexibleToCents("10,5555")
        assertNull("Valores com 4 casas decimais devem ser rejeitados", result4Decimals)

        val resultTrailingZero = MoneyFormatter.parseFlexibleToCents("10,500")
        assertEquals(1050L, resultTrailingZero)

        val resultValid2Decimals = MoneyFormatter.parseFlexibleToCents("10,55")
        assertEquals(1055L, resultValid2Decimals)
    }

    // 5. Valores inválidos são rejeitados
    @Test
    fun test05_invalidFormatsRejected() {
        assertNull(MoneyFormatter.parseFlexibleToCents(""))
        assertNull(MoneyFormatter.parseFlexibleToCents("   "))
        assertNull(MoneyFormatter.parseFlexibleToCents("abc"))
        assertNull(MoneyFormatter.parseFlexibleToCents("R$ --,--"))
        assertNull(MoneyFormatter.parseFlexibleToCents("R$ .."))
    }

    // 6. Valores zero e negativos seguem regras de domínio
    @Test
    fun test06_zeroAndNegativeRules() {
        assertEquals(0L, MoneyFormatter.parseFlexibleToCents("0"))
        assertEquals(0L, MoneyFormatter.parseFlexibleToCents("0,00"))

        assertNull(MoneyFormatter.parseFlexibleToCents("-50,00"))
        assertNull(MoneyFormatter.parseFlexibleToCents("-1"))
    }

    // 7. Cada inserção gera exatamente uma revisão causal inicial
    @Test
    fun test07_insertionGeneratesExactlyOneCausalRevision() = runBlocking {
        val newId = repo.insertExpenseDirectCents(
            description = "Farmácia",
            invoiceName = null,
            amountCents = 4320L,
            categoryId = testCategoryId,
            paymentMethod = "pix_debit",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )

        val exp = db.expenseDao().getExpenseById(newId)!!
        val rev = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)
        assertNotNull("Revisão causal inicial deve ser gerada", rev)
        assertEquals(1L, rev!!.rev)
        assertTrue(rev.currentToken.isNotBlank())
        assertEquals("[]", rev.ancestorTokensJson)

        val tombstone = db.syncMetadataDao().getTombstone(SyncEntityType.EXPENSE.name, exp.syncUuid)
        assertNull("Lápide não deve existir após inserção", tombstone)
    }

    // 8. A inserção e o registro causal permanecem atômicos
    @Test
    fun test08_insertionAndRevisionAtomicity() = runBlocking {
        val initialExpensesCount = db.expenseDao().getAllExpenses().first().size
        val initialRevisionsCount = db.syncMetadataDao().getAllRevisions().size

        val id = repo.insertExpenseDirectCents(
            description = "Cinema",
            invoiceName = null,
            amountCents = 3500L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )

        val finalExpenses = db.expenseDao().getAllExpenses().first()
        val finalRevisions = db.syncMetadataDao().getAllRevisions()

        assertEquals(initialExpensesCount + 1, finalExpenses.size)
        assertEquals(initialRevisionsCount + 1, finalRevisions.size)

        val created = finalExpenses.first { it.id == id }
        val createdRev = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, created.syncUuid)
        assertNotNull(createdRev)
        assertEquals(created.syncUuid, createdRev!!.syncUuid)
    }

    // 9. CSV preserva o valor exato em centavos sem passagem intermediária por Double
    @Test
    fun test09_csvImportPreservesExactCents() = runBlocking {
        val csvContent = """
            TIPO,DESCRICAO,FATURA,VALOR_DOUBLE,VALOR_CENTAVOS,ID_CATEGORIA,CATEGORIA,METODO,CARTAO,DATA_FORMATADA,DATA_TIMESTAMP,MES,PARCELA_ATUAL,PARCELAS_TOTAL,RECORRENTE,RATEIO_PESSOA,NOTAS,ORIGIN_ID
            DESPESA,Almoço Executivo,,35.50,3550,${testCategoryId},Alimentação,pix_debit,,06/11/2026,1762419600000,2026-11,,,,CSV_EXP_01
            RECEITA,Reembolso Viagem,,120.35,12035,1,salary,receita,,06/11/2026,1762419600000,2026-11,,,,CSV_INC_01
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(csvContent.toByteArray()))

        assertEquals(2, analysis.allRecords.size)
        assertEquals(2, analysis.uniqueRecords.size)

        val result = analyzer.commit(analysis)
        assertEquals(2, result.importedCount)

        val expenses = db.expenseDao().getAllExpenses().first()
        val importedExp = expenses.first { it.description == "Almoço Executivo" }
        assertEquals(3550L, importedExp.amountCents)
        assertEquals(35.50, importedExp.amount, 0.0001)

        val incomes = db.incomeDao().getAllIncomes().first()
        val importedInc = incomes.first { it.description == "Reembolso Viagem" }
        assertEquals(12035L, importedInc.amountCents)
        assertEquals(120.35, importedInc.amount, 0.0001)
    }

    // 10. Compatibilidade dos métodos legados: insertExpense e insertIncome delegam corretamente
    @Test
    fun test10_legacyInsertMethodsDelegateDirectlyToCents() = runBlocking {
        val legacyExpId = repo.insertExpense(
            description = "Gasolina Posto Shell",
            invoiceName = null,
            amount = 150.75,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val savedExp = db.expenseDao().getExpenseById(legacyExpId)!!
        assertEquals(15075L, savedExp.amountCents)
        assertEquals(150.75, savedExp.amount, 0.0001)

        val legacyIncId = repo.insertIncome(
            description = "Pró-labore",
            amount = 3500.50,
            date = System.currentTimeMillis(),
            category = "salary",
            frequency = "monthly",
            isRecurring = true,
            notes = "Mensal"
        )
        val savedInc = db.incomeDao().getIncomeById(legacyIncId)!!
        assertEquals(350050L, savedInc.amountCents)
        assertEquals(3500.50, savedInc.amount, 0.0001)
    }

    // 11. Rejeição no CSV v1 sem fallback por Double (frações de centavo rejeitadas)
    @Test
    fun test11_csvV1RejectsFractionalCentsWithoutDoubleFallback() = runBlocking {
        val csvV1Content = """
            TIPO,DESCRICAO,FATURA,VALOR,ID_CATEGORIA,METODO,DATA,MES,PARCELADO,RECORRENTE
            DESPESA,Almoço Fracionado,,35.505,1,pix_debit,1762419600000,2026-11,false,false
            DESPESA,Almoço Válido,,40.00,1,pix_debit,1762419600000,2026-11,false,false
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(csvV1Content.toByteArray()))

        assertEquals(1, analysis.allRecords.size)
        assertEquals(1, analysis.uniqueRecords.size)
        assertEquals("Almoço Válido", analysis.uniqueRecords.first().description)

        assertTrue("Linha com fração de centavos deve estar em invalidRows", analysis.hasInvalidRows)
        assertEquals(1, analysis.invalidRows.size)
        val invalid = analysis.invalidRows.first()
        assertEquals(2, invalid.rowNumber)
        assertTrue(invalid.errorMessage.contains("Valor monetário inválido"))
    }

    // 12. Rejeição no CSV v2 com valor inválido sem passar por conversão Double
    @Test
    fun test12_csvV2RejectsFractionalCentsWhenCentsEmpty() = runBlocking {
        val csvV2Content = """
            TIPO,DESCRICAO,FATURA,VALOR_DOUBLE,VALOR_CENTAVOS,ID_CATEGORIA,CATEGORIA,METODO,CARTAO,DATA_FORMATADA,DATA_TIMESTAMP,MES,PARCELA_ATUAL,PARCELAS_TOTAL,RECORRENTE,RATEIO_PESSOA,NOTAS,ORIGIN_ID
            RECEITA,Reembolso Inválido,,120.355,,1,salary,receita,,06/11/2026,1762419600000,2026-11,,,,CSV_INC_INVALID
            RECEITA,Reembolso Válido,,120.35,12035,1,salary,receita,,06/11/2026,1762419600000,2026-11,,,,CSV_INC_VALID
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(csvV2Content.toByteArray()))

        assertEquals(1, analysis.allRecords.size)
        assertEquals(1, analysis.uniqueRecords.size)
        assertEquals("Reembolso Válido", analysis.uniqueRecords.first().description)

        assertTrue(analysis.hasInvalidRows)
        assertEquals(1, analysis.invalidRows.size)
        val invalid = analysis.invalidRows.first()
        assertEquals(2, invalid.rowNumber)
        assertTrue(invalid.errorMessage.contains("Valor monetário inválido"))
    }

    // 13. Tentativa de inserção de despesa negativa em centavos lança IllegalArgumentException
    @Test
    fun test13_insertExpenseNegativeAmountThrows() = runBlocking {
        try {
            repo.insertExpenseDirectCents(
                description = "Despesa Negativa",
                invoiceName = null,
                amountCents = -100L,
                categoryId = testCategoryId,
                paymentMethod = "pix_debit",
                date = System.currentTimeMillis(),
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            org.junit.Assert.fail("Deveria lançar IllegalArgumentException para centavos negativos")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("não pode ser negativo") == true)
        }
    }

    // 14. Tentativa de inserção de receita negativa em centavos lança IllegalArgumentException
    @Test
    fun test14_insertIncomeNegativeAmountThrows() = runBlocking {
        try {
            repo.insertIncomeDirectCents(
                description = "Receita Negativa",
                amountCents = -50L,
                date = System.currentTimeMillis(),
                category = "salary",
                frequency = "monthly",
                isRecurring = false,
                notes = null
            )
            org.junit.Assert.fail("Deveria lançar IllegalArgumentException para centavos negativos")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("não pode ser negativo") == true)
        }
    }

    // 15. Aceitação de valor zero em centavos (ajuste/placeholder)
    @Test
    fun test15_insertDirectZeroAmountAccepted() = runBlocking {
        val expId = repo.insertExpenseDirectCents(
            description = "Ajuste Zero",
            invoiceName = null,
            amountCents = 0L,
            categoryId = testCategoryId,
            paymentMethod = "dinheiro",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val saved = db.expenseDao().getExpenseById(expId)!!
        assertEquals(0L, saved.amountCents)
        assertEquals(0.0, saved.amount, 0.0001)

        val incId = repo.insertIncomeDirectCents(
            description = "Receita Zero",
            amountCents = 0L,
            date = System.currentTimeMillis(),
            category = "other",
            frequency = "once",
            isRecurring = false,
            notes = null
        )
        val savedInc = db.incomeDao().getIncomeById(incId)!!
        assertEquals(0L, savedInc.amountCents)
        assertEquals(0.0, savedInc.amount, 0.0001)
    }

    // 16. Conservação exata de centavos em parcelamento não divisível (10.001 centavos em 3 parcelas)
    @Test
    fun test16_installmentNonDivisibleConservesTotal() = runBlocking {
        val totalCents = 10001L // R$ 100,01
        val installments = 3

        val masterId = repo.insertExpenseDirectCents(
            description = "Notebook Parcelado",
            invoiceName = null,
            amountCents = totalCents,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = true,
            totalInstallments = installments,
            installmentTotalMode = true,
            originId = "COMPRA_PARC_01"
        )

        val all = db.expenseDao().getAllExpenses().first()
        val installmentGroup = all.filter { it.id == masterId || it.masterExpenseId == masterId }
            .sortedBy { it.currentInstallment }

        assertEquals(3, installmentGroup.size)
        // Distribuição Hamilton-Hare: 10001 / 3 = 3333 resto 2 -> parcelas 1 e 2 recebem 3334, parcela 3 recebe 3333
        assertEquals(3334L, installmentGroup[0].amountCents)
        assertEquals(3334L, installmentGroup[1].amountCents)
        assertEquals(3333L, installmentGroup[2].amountCents)

        val sumCents = installmentGroup.sumOf { it.amountCents }
        assertEquals(totalCents, sumCents)

        // Verificação dos originIds derivados sem colisão
        assertEquals("COMPRA_PARC_01", installmentGroup[0].originId)
        assertEquals("COMPRA_PARC_01/2", installmentGroup[1].originId)
        assertEquals("COMPRA_PARC_01/3", installmentGroup[2].originId)

        // Verificação explícita de identidade das parcelas: cada parcela deve possuir um syncUuid distinto
        val syncUuids = installmentGroup.map { it.syncUuid }
        assertEquals("Três parcelas devem possuir exatamente três identificadores syncUuid distintos", 3, syncUuids.distinct().size)
        syncUuids.forEach { uuid ->
            assertTrue("syncUuid não pode ser vazio", uuid.isNotBlank())
        }
    }

    // 17. Revisão causal inicial de todas as parcelas
    @Test
    fun test17_installmentCausalRevisionsForAllParts() = runBlocking {
        val masterId = repo.insertExpenseDirectCents(
            description = "Smart TV",
            invoiceName = null,
            amountCents = 9000L,
            categoryId = testCategoryId,
            paymentMethod = "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3,
            installmentTotalMode = true
        )

        val all = db.expenseDao().getAllExpenses().first()
        val parts = all.filter { it.id == masterId || it.masterExpenseId == masterId }
        assertEquals(3, parts.size)

        for (part in parts) {
            val rev = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, part.syncUuid)
            assertNotNull("Cada parcela deve possuir sua própria revisão causal", rev)
            assertEquals(1L, rev!!.rev)
            assertTrue("Token de revisão não deve ser vazio", rev.currentToken.isNotBlank())
            assertEquals("[]", rev.ancestorTokensJson)
        }

        val childParts = parts.filter { it.id != masterId }
        assertEquals(2, childParts.size)
        childParts.forEach { child ->
            assertEquals(masterId, child.masterExpenseId)
        }
    }

    // 18. Atomicidade real no parcelamento: falha durante a execução após inserção inicial (rollback completo)
    @Test
    fun test18_installmentAtomicityOnFailure() = runBlocking {
        val initialExpenses = db.expenseDao().getAllExpenses().first()
        val initialRevisions = db.syncMetadataDao().getAllRevisions()
        val initialParticipants = db.expenseSplitDao().getAllSplitParticipants().first()

        // Configuração de falha controlada via Trigger SQLite exclusivamente no ambiente de teste.
        // O trigger aborta o SQLite após a inserção da primeira parcela (currentInstallment = 1),
        // de sua revisão causal e dos seus participantes de rateio, mas imediatamente no início
        // da inserção da segunda parcela (currentInstallment = 2).
        val triggerSql = """
            CREATE TRIGGER trigger_fail_installment_2
            BEFORE INSERT ON expenses
            WHEN NEW.currentInstallment = 2
            BEGIN
                SELECT RAISE(ABORT, 'Simulated failure during second installment');
            END;
        """.trimIndent()

        db.openHelper.writableDatabase.execSQL(triggerSql)

        val splitParticipants = listOf(
            ExpenseSplitParticipant(
                expenseId = 0L,
                participantName = "Carlos Rateio",
                amountCents = 3000L,
                isPayer = false
            ),
            ExpenseSplitParticipant(
                expenseId = 0L,
                participantName = "Eu",
                amountCents = 6000L,
                isPayer = true
            )
        )

        var exceptionThrown = false
        try {
            repo.insertExpenseDirectCents(
                description = "Notebook Parcelado com Falha",
                invoiceName = null,
                amountCents = 9000L,
                categoryId = testCategoryId,
                paymentMethod = "credit_card",
                date = System.currentTimeMillis(),
                isRecurring = false,
                isInstallment = true,
                totalInstallments = 3,
                installmentTotalMode = true,
                originId = "FALHA_PARC_01",
                splitParticipants = splitParticipants
            )
        } catch (e: Exception) {
            exceptionThrown = true
            assertTrue(
                "Exceção deve originar do abort do SQLite",
                e.message?.contains("Simulated failure") == true || e.cause?.message?.contains("Simulated failure") == true
            )
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS trigger_fail_installment_2")
        }

        assertTrue("A inserção deveria ter falhado durante a transação", exceptionThrown)

        // Verificações após o rollback:
        // 1. Nenhuma despesa do grupo permaneceu
        val finalExpenses = db.expenseDao().getAllExpenses().first()
        assertEquals("Nenhuma despesa deve restar após rollback", initialExpenses.size, finalExpenses.size)
        assertTrue(
            "Nenhuma despesa com o originId ou descrição deve existir",
            finalExpenses.none { it.originId == "FALHA_PARC_01" || it.description == "Notebook Parcelado com Falha" }
        )

        // 2. Nenhuma revisão causal do grupo permaneceu
        val finalRevisions = db.syncMetadataDao().getAllRevisions()
        assertEquals("Nenhuma revisão causal deve restar após rollback", initialRevisions.size, finalRevisions.size)

        // 3. Nenhum participante de rateio criado durante a operação permaneceu
        val finalParticipants = db.expenseSplitDao().getAllSplitParticipants().first()
        assertEquals("Nenhum participante de rateio deve restar após rollback", initialParticipants.size, finalParticipants.size)
        assertTrue("Participante Carlos Rateio não deve existir", finalParticipants.none { it.participantName == "Carlos Rateio" })
    }

    // 19. CSV v2 com linha contendo 8 colunas: rejeição estrita sem fallback para o parser v1
    @Test
    fun test19_csvV2With8ColumnsRejectedWithoutV1Fallback() = runBlocking {
        val csvV2With8Cols = """
            TIPO,DESCRICAO,FATURA,VALOR_DOUBLE,VALOR_CENTAVOS,ID_CATEGORIA,CATEGORIA,METODO,CARTAO,DATA_FORMATADA,DATA_TIMESTAMP,MES,PARCELA_ATUAL,PARCELAS_TOTAL,RECORRENTE,RATEIO_PESSOA,NOTAS,ORIGIN_ID
            DESPESA,Almoço Incompleto 8 cols,,35.50,1,pix_debit,1762419600000,2026-11
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(csvV2With8Cols.toByteArray()))

        assertEquals("Nenhum registro v2 com colunas insuficientes deve ser aceito", 0, analysis.allRecords.size)
        assertEquals(0, analysis.uniqueRecords.size)
        assertTrue(analysis.hasInvalidRows)
        assertEquals(1, analysis.invalidRows.size)

        val invalid = analysis.invalidRows.first()
        assertEquals(2, invalid.rowNumber)
        assertTrue(invalid.errorMessage.contains("Linha CSV v2 com número insuficiente de colunas (8 de no mínimo 15)"))
    }

    // 20. CSV v2 com linha contendo 14 colunas: rejeição estrita sem fallback para o parser v1
    @Test
    fun test20_csvV2With14ColumnsRejectedWithoutV1Fallback() = runBlocking {
        val csvV2With14Cols = """
            TIPO,DESCRICAO,FATURA,VALOR_DOUBLE,VALOR_CENTAVOS,ID_CATEGORIA,CATEGORIA,METODO,CARTAO,DATA_FORMATADA,DATA_TIMESTAMP,MES,PARCELA_ATUAL,PARCELAS_TOTAL,RECORRENTE,RATEIO_PESSOA,NOTAS,ORIGIN_ID
            DESPESA,Almoço Incompleto 14 cols,,50.00,5000,1,Alimentação,pix_debit,,07/11/2026,1762419600000,2026-11,1,2
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(csvV2With14Cols.toByteArray()))

        assertEquals("Nenhum registro v2 com 14 colunas deve ser aceito", 0, analysis.allRecords.size)
        assertEquals(0, analysis.uniqueRecords.size)
        assertTrue(analysis.hasInvalidRows)
        assertEquals(1, analysis.invalidRows.size)

        val invalid = analysis.invalidRows.first()
        assertEquals(2, invalid.rowNumber)
        assertTrue(invalid.errorMessage.contains("Linha CSV v2 com número insuficiente de colunas (14 de no mínimo 15)"))
    }

    // 21. CSV v2 válido: aceitação e importação corretas
    @Test
    fun test21_csvV2ValidAccepted() = runBlocking {
        val validV2 = """
            TIPO,DESCRICAO,FATURA,VALOR_DOUBLE,VALOR_CENTAVOS,ID_CATEGORIA,CATEGORIA,METODO,CARTAO,DATA_FORMATADA,DATA_TIMESTAMP,MES,PARCELA_ATUAL,PARCELAS_TOTAL,RECORRENTE,RATEIO_PESSOA,NOTAS,ORIGIN_ID
            DESPESA,Supermercado V2,,150.00,15000,1,Alimentação,pix_debit,,07/11/2026,1762419600000,2026-11,,,,CSV_V2_VALID_01
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(validV2.toByteArray()))

        assertEquals(1, analysis.allRecords.size)
        assertEquals(1, analysis.uniqueRecords.size)
        assertEquals("Supermercado V2", analysis.uniqueRecords.first().description)
        assertEquals(15000L, analysis.uniqueRecords.first().amountCents)
        assertEquals(0, analysis.invalidRows.size)
    }

    // 22. CSV v1 válido: aceitação e importação corretas
    @Test
    fun test22_csvV1ValidAccepted() = runBlocking {
        val validV1 = """
            TIPO,DESCRICAO,FATURA,VALOR,ID_CATEGORIA,METODO,DATA,MES,PARCELADO,RECORRENTE
            DESPESA,Padaria V1,,25.50,1,pix_debit,1762419600000,2026-11,false,false
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(validV1.toByteArray()))

        assertEquals(1, analysis.allRecords.size)
        assertEquals(1, analysis.uniqueRecords.size)
        assertEquals("Padaria V1", analysis.uniqueRecords.first().description)
        assertEquals(2550L, analysis.uniqueRecords.first().amountCents)
        assertEquals(0, analysis.invalidRows.size)
    }

    // 23. CSV v1 malformado: rejeição com registro em invalidRows
    @Test
    fun test23_csvV1MalformedRejected() = runBlocking {
        val malformedV1 = """
            TIPO,DESCRICAO,FATURA,VALOR,ID_CATEGORIA,METODO,DATA,MES,PARCELADO,RECORRENTE
            DESPESA,Incompleta V1,,10.00,1
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(malformedV1.toByteArray()))

        assertEquals(0, analysis.allRecords.size)
        assertEquals(0, analysis.uniqueRecords.size)
        assertTrue(analysis.hasInvalidRows)
        assertEquals(1, analysis.invalidRows.size)

        val invalid = analysis.invalidRows.first()
        assertEquals(2, invalid.rowNumber)
        assertTrue(invalid.errorMessage.contains("Linha CSV v1 com número insuficiente de colunas (5 de no mínimo 8)"))
    }

    // 24. CSV v2 — fronteira mínima: cabeçalho v2 e linha com exatamente 15 colunas aceita com sucesso
    @Test
    fun test24_csvV2MinimumBoundaryExact15ColumnsAccepted() = runBlocking {
        // Cabeçalho v2 (identificado por VALOR_CENTAVOS) e linha com exatamente 15 colunas (14 vírgulas)
        val csvV2Exact15Cols = """
            TIPO,DESCRICAO,FATURA,VALOR_DOUBLE,VALOR_CENTAVOS,ID_CATEGORIA,CATEGORIA,METODO,CARTAO,DATA_FORMATADA,DATA_TIMESTAMP,MES,PARCELA_ATUAL,PARCELAS_TOTAL,RECORRENTE
            DESPESA,Café Expresso,,7.50,750,1,Alimentação,pix_debit,,07/11/2026,1762419600000,2026-11,,,false
        """.trimIndent()

        val analyzer = CsvImportAnalyzer(db)
        val analysis = analyzer.analyze(ByteArrayInputStream(csvV2Exact15Cols.toByteArray()))

        assertEquals("Registro com exatamente 15 colunas deve ser aceito", 1, analysis.allRecords.size)
        assertEquals(1, analysis.uniqueRecords.size)
        assertEquals("Café Expresso", analysis.uniqueRecords.first().description)
        assertEquals(750L, analysis.uniqueRecords.first().amountCents)
        assertEquals(0, analysis.invalidRows.size)
        assertFalse("Não deve haver linhas inválidas", analysis.hasInvalidRows)
    }
}
