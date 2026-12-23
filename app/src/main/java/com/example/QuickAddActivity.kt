/*
 * =========================================================================
 *  PROJETO: CADÊ MINHA GRANA? 2.0
 *  DONO & DESENVOLVEDOR PRINCIPAL: Brunno Petty
 *  Todos os direitos reservados.
 * =========================================================================
 */
package com.example

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.DriveBackupScheduler
import com.example.database.Expense
import com.example.database.FinanceRepository
import com.example.domain.CategorySuggester
import com.example.domain.MoneyFormatter
import com.example.security.AppSecurityManager
import com.example.ui.components.resolveCategoryEmoji
import com.example.ui.theme.FinanceAppTheme
import com.example.ui.theme.LocalFinanceColors
import com.example.utils.CrashDiagnostics
import com.example.utils.capitalizeEachWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Translucent floating overlay launched from the Android Home Screen Widget
 * for instant PIX / Débito expense logging directly into Room v8.
 */
class QuickAddActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CrashDiagnostics.installGlobalHandler(applicationContext)
        AppSecurityManager.applyWindowPrivacyFlag(this, AppSecurityManager.isHideInRecentsEnabled(this))

        val prefs = getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
        val savedThemeMode = prefs.getString("theme_mode_v2", null)

        setContent {
            val sysDark = isSystemInDarkTheme()
            val effectiveDark = when (savedThemeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> sysDark
            }

            FinanceAppTheme(darkTheme = effectiveDark) {
                QuickAddScreen(
                    initialFavoriteId = intent.getStringExtra(QuickAddFavorites.EXTRA_ID),
                    onDismiss = {
                        if (!isFinishing && !isDestroyed) {
                            finish()
                        }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppSecurityManager.applyWindowPrivacyFlag(this, AppSecurityManager.isHideInRecentsEnabled(this))
    }
}

@Composable
fun QuickAddScreen(onDismiss: () -> Unit) = QuickAddScreen(null, onDismiss)

@Composable
fun QuickAddScreen(initialFavoriteId: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val financeColors = LocalFinanceColors.current

    val database = remember { AppDatabase.getDatabase(context) }
    val repository = remember { FinanceRepository(database) }

    var name by rememberSaveable { mutableStateOf("") }
    var amountText by rememberSaveable { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<Category?>(null) }
    var userManuallyPickedCat by remember { mutableStateOf(false) }

    val categoriesState = remember { mutableStateOf<List<Category>>(emptyList()) }
    val historicalExpensesState = remember { mutableStateOf<List<Expense>>(emptyList()) }
    var favorites by remember { mutableStateOf(QuickAddFavorites.list(context)) }
    var loadedInitial by rememberSaveable { mutableStateOf(false) }
    var categoryUuid by rememberSaveable { mutableStateOf<String?>(null) }
    var needsCategory by rememberSaveable { mutableStateOf(false) }
    var selectedFavoriteId by rememberSaveable { mutableStateOf<String?>(null) }
    fun useFavorite(item: QuickAddFavorite, categories: List<Category>) {
        name = item.name
        selectedFavoriteId = item.id
        val category = categories.firstOrNull { it.syncUuid == item.categoryUuid }
        selectedCategory = category
        categoryUuid = category?.syncUuid
        needsCategory = category == null
        userManuallyPickedCat = true
    }
    val submitLock = remember { AtomicBoolean(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showSuccess by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                repository.prepopulateCategories(context)
                val list = database.categoryDao().getAllCategories().first()
                    .filter { it.type == "expense" }
                val history = database.expenseDao().getAllExpenses().first()
                withContext(Dispatchers.Main) {
                    categoriesState.value = list
                    historicalExpensesState.value = history
                    val favorite = favorites.firstOrNull { it.id == initialFavoriteId }
                    if (!loadedInitial && favorite != null) {
                        useFavorite(favorite, list)
                    } else {
                        selectedCategory = list.firstOrNull { it.syncUuid == categoryUuid }
                            ?: list.firstOrNull().takeUnless { needsCategory }
                        userManuallyPickedCat = categoryUuid != null
                    }
                    loadedInitial = true
                }
            } catch (_: Exception) {
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (!isSaving) onDismiss() }
            )
            .testTag("quick_add_overlay_root"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 440.dp)
                .padding(16.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { /* consume inside taps */ }
                )
                .shadow(20.dp, shape = RoundedCornerShape(26.dp))
                .testTag("quick_add_dialog_card"),
            shape = RoundedCornerShape(26.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Box(modifier = Modifier.padding(20.dp)) {
                IconButton(
                    onClick = { if (!isSaving) onDismiss() },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(40.dp)
                        .background(financeColors.subtleSurface, CircleShape)
                        .testTag("quick_add_close_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Fechar lançamento rápido",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(11.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ElectricBolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Column {
                            Text(
                                text = "Novo gasto",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Pix ou débito",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    AnimatedContent(
                        targetState = showSuccess,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "quick_add_feedback"
                    ) { success ->
                        if (success) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "Gasto registrado",
                                    tint = financeColors.income,
                                    modifier = Modifier.size(64.dp)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "Gasto registrado!",
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Já está no extrato e no saldo do mês.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (favorites.isNotEmpty()) {
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        favorites.forEach { item ->
                                            FilterChip(
                                                selected = selectedFavoriteId == item.id,
                                                onClick = { useFavorite(item, categoriesState.value) },
                                                label = { Text(item.name) },
                                                modifier = Modifier.testTag("quick_favorite_${item.id}")
                                            )
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = amountText,
                                    onValueChange = { amountText = it },
                                    label = { Text("Valor (R$)") },
                                    placeholder = { Text("0,00") },
                                    prefix = {
                                        Text(
                                            text = "R$ ",
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    textStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Decimal,
                                        imeAction = ImeAction.Next
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("quick_add_amount_input")
                                )

                                OutlinedTextField(
                                    value = name,
                                    onValueChange = { raw ->
                                        val formatted = capitalizeEachWord(raw)
                                        name = formatted
                                        selectedFavoriteId = null
                                        if (!userManuallyPickedCat && formatted.length >= 3) {
                                            val autoMatch = CategorySuggester.suggestExpenseCategory(
                                                description = formatted,
                                                categories = categoriesState.value,
                                                historicalExpenses = historicalExpensesState.value
                                            )
                                            if (autoMatch != null) {
                                                selectedCategory = autoMatch
                                                categoryUuid = autoMatch.syncUuid
                                            }
                                        }
                                    },
                                    label = { Text("Descrição") },
                                    placeholder = { Text("Ex: Padaria, Combustível, Mercado") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("quick_add_description_input")
                                )

                                Text(
                                    text = "Categoria",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )

                                val categories = categoriesState.value
                                if (categories.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(72.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(financeColors.subtleSurface),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Carregando categorias...",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                } else {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(3),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(116.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        items(categories, key = { "quick_cat_${it.id}" }) { cat ->
                                            val isSelected = selectedCategory?.id == cat.id
                                            val emoji = resolveCategoryEmoji(cat)

                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(
                                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                                        else financeColors.subtleSurface
                                                    )
                                                    .border(
                                                        width = if (isSelected) 1.5.dp else 1.dp,
                                                        color = if (isSelected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                    .clickable {
                                                        selectedCategory = cat
                                                        categoryUuid = cat.syncUuid
                                                        needsCategory = false
                                                        userManuallyPickedCat = true
                                                        focusManager.clearFocus()
                                                    }
                                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(text = emoji, fontSize = 16.sp)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(
                                                        text = cat.name,
                                                        fontSize = 11.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                val pinned = favorites.firstOrNull {
                                    it.name.equals(name.trim(), true) && it.categoryUuid == selectedCategory?.syncUuid
                                } ?: favorites.firstOrNull { needsCategory && it.id == selectedFavoriteId }
                                if (needsCategory) {
                                    Text("Escolha uma categoria para este favorito.", color = MaterialTheme.colorScheme.error)
                                }
                                if (name.isNotBlank() && (selectedCategory != null || pinned != null)) {
                                    TextButton(onClick = {
                                        if (pinned != null) QuickAddFavorites.remove(context, pinned.id)
                                        else selectedCategory?.let { QuickAddFavorites.pin(context, name, it) }
                                        favorites = QuickAddFavorites.list(context)
                                        selectedFavoriteId = favorites.firstOrNull {
                                            it.name.equals(name.trim(), true) && it.categoryUuid == selectedCategory?.syncUuid
                                        }?.id
                                    }, modifier = Modifier.testTag("quick_favorite_toggle")) {
                                        Text(if (pinned != null) "Remover dos favoritos" else "Fixar nos favoritos")
                                    }
                                }
                                Button(
                                    onClick = {
                                        if (isSaving || needsCategory) return@Button
                                        val cents = MoneyFormatter.parseFlexibleToCents(amountText)
                                        if (cents == null || cents <= 0L) {
                                            Toast.makeText(context, "Informe um valor válido em R$.", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        if (name.isBlank()) {
                                            Toast.makeText(context, "Digite a descrição do gasto.", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        if (!submitLock.compareAndSet(false, true)) return@Button
                                        val initialCat = selectedCategory ?: categoriesState.value.firstOrNull()

                                        isSaving = true
                                        coroutineScope.launch(Dispatchers.IO) {
                                            try {
                                                withContext(NonCancellable) {
                                                    val chosenCat = initialCat ?: run {
                                                        repository.prepopulateCategories(context)
                                                        database.categoryDao().getAllCategories().first()
                                                            .firstOrNull { it.type == "expense" }
                                                    } ?: throw IllegalStateException("Nenhuma categoria disponível.")

                                                    repository.insertExpenseDirectCents(
                                                        description = name.trim(),
                                                        invoiceName = null,
                                                        amountCents = cents,
                                                        categoryId = chosenCat.id,
                                                        paymentMethod = "pix_debit",
                                                        date = System.currentTimeMillis(),
                                                        isRecurring = false,
                                                        isInstallment = false,
                                                        totalInstallments = null
                                                    )
                                                    DriveBackupScheduler.onLocalDataChanged(context)
                                                }

                                                withContext(Dispatchers.Main) {
                                                    showSuccess = true
                                                    delay(950)
                                                    onDismiss()
                                                }
                                            } catch (e: Exception) {
                                                submitLock.set(false)
                                                withContext(Dispatchers.Main) {
                                                    isSaving = false
                                                    Toast.makeText(context, "Erro ao salvar: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    },
                                    enabled = !isSaving && !needsCategory,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("quick_add_submit_btn")
                                ) {
                                    if (isSaving) {
                                        CircularProgressIndicator(
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(22.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Text(
                                            text = "Salvar gasto",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
