package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import com.example.ui.designsystem.InsetDivider
import com.example.ui.designsystem.groupedShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.database.Category
import com.example.database.FinanceViewModel
import com.example.ui.theme.LocalFinanceColors
import com.example.utils.capitalizeEachWord

@Composable
fun CategoryManagementScreen(
    viewModel: FinanceViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current
    val categories by viewModel.categories.collectAsState()

    var selectedType by remember { mutableStateOf("expense") } // "expense" | "income"
    var showFormDialog by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<Category?>(null) }
    var deletingCategory by remember { mutableStateOf<Category?>(null) }
    var deletingLinkedCount by remember { mutableIntStateOf(0) }

    val filteredCategories = remember(categories, selectedType) {
        categories.filter { it.type == selectedType }.sortedBy { it.name.lowercase() }
    }
    val expenseCount = remember(categories) { categories.count { it.type == "expense" } }
    val incomeCount = remember(categories) { categories.count { it.type == "income" } }

    // Load linked transaction counts per category asynchronously
    val usageCounts = remember { mutableStateMapOf<Long, Int>() }
    LaunchedEffect(categories) {
        categories.forEach { cat ->
            usageCounts[cat.id] = viewModel.countCategoryTransactions(cat)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
            .testTag("category_management_screen")
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .border(1.dp, financeColors.cardBorder, CircleShape)
                        .testTag("category_manager_back_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Voltar para Ajustes",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Categorias",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }

            IconButton(
                onClick = {
                    viewModel.restoreDefaultCategories {
                        Toast.makeText(context, "Categorias padrão verificadas e restauradas!", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .border(1.dp, financeColors.cardBorder, CircleShape)
                    .testTag("restore_default_categories_btn")
            ) {
                Icon(
                    imageVector = Icons.Filled.Restore,
                    contentDescription = "Restaurar categorias padrão",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Segmented Filter (Despesas / Receitas) + Add Button
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, financeColors.cardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val isExp = selectedType == "expense"
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isExp) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { selectedType = "expense" }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("category_tab_expense"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Despesas ($expenseCount)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (isExp) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val isInc = selectedType == "income"
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isInc) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { selectedType = "income" }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("category_tab_income"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Receitas ($incomeCount)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (isInc) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = {
                        editingCategory = null
                        showFormDialog = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("add_category_btn"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (selectedType == "expense") "Nova categoria de despesa" else "Nova categoria de receita",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Category List
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (filteredCategories.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, financeColors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("🗂️", fontSize = 32.sp)
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Nenhuma categoria cadastrada nesta aba.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(filteredCategories, key = { _, it -> it.id }) { index, cat ->
                    val catColor = remember(cat.color) { parseCategoryColor(cat.color) }
                    val catEmoji = remember(cat.icon, cat.name) { resolveCategoryEmoji(cat) }
                    val count = usageCounts[cat.id] ?: 0

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem()
                            .testTag("category_card_${cat.id}"),
                        shape = groupedShape(index, filteredCategories.size),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        if (index > 0) InsetDivider(startIndent = 68.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(catColor.copy(alpha = 0.14f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(text = catEmoji, fontSize = 20.sp)
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cat.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                val usageLabel = when (count) {
                                    0 -> "Sem lançamentos"
                                    1 -> "1 lançamento"
                                    else -> "$count lançamentos"
                                }
                                Text(
                                    text = usageLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            IconButton(
                                onClick = {
                                    editingCategory = cat
                                    showFormDialog = true
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("edit_category_btn_${cat.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = "Editar categoria ${cat.name}",
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            IconButton(
                                onClick = {
                                    deletingLinkedCount = usageCounts[cat.id] ?: 0
                                    deletingCategory = cat
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("delete_category_btn_${cat.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Excluir categoria ${cat.name}",
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFormDialog) {
        CategoryFormDialog(
            initialCategory = editingCategory,
            defaultType = selectedType,
            existingCategories = categories,
            onDismiss = {
                showFormDialog = false
                editingCategory = null
            },
            onConfirm = { name, emoji, colorHex, type ->
                val targetEdit = editingCategory
                if (targetEdit == null) {
                    viewModel.addCategory(name = name, icon = emoji, color = colorHex, type = type) { ok ->
                        if (ok) {
                            selectedType = type
                            Toast.makeText(context, "Categoria \"$name\" criada!", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    viewModel.updateCategory(
                        category = targetEdit.copy(name = name, icon = emoji, color = colorHex, type = type),
                        previousName = targetEdit.name
                    ) { ok ->
                        if (ok) {
                            Toast.makeText(context, "Categoria \"$name\" atualizada!", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                showFormDialog = false
                editingCategory = null
            }
        )
    }

    deletingCategory?.let { catToDelete ->
        AlertDialog(
            onDismissRequest = { deletingCategory = null },
            title = {
                Text("Excluir Categoria", fontWeight = FontWeight.Bold)
            },
            text = {
                val warningText = if (deletingLinkedCount > 0) {
                    "Deseja excluir a categoria \"${catToDelete.name}\"?\n\n" +
                        "Existem $deletingLinkedCount lançamento(s) vinculados a ela. Eles NÃO serão apagados e serão movidos automaticamente para \"Outros\"."
                } else {
                    "Deseja realmente excluir a categoria \"${catToDelete.name}\"?"
                }
                Text(warningText, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteCategory(catToDelete) { moved ->
                            val msg = if (moved > 0) {
                                "Categoria excluída! $moved lançamento(s) movido(s) para Outros."
                            } else {
                                "Categoria \"${catToDelete.name}\" excluída!"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                        deletingCategory = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_category_btn")
                ) {
                    Text("Excluir", color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingCategory = null }) {
                    Text("Cancelar")
                }
            }
        )
    }
}

@Composable
private fun CategoryFormDialog(
    initialCategory: Category?,
    defaultType: String,
    existingCategories: List<Category>,
    onDismiss: () -> Unit,
    onConfirm: (name: String, emoji: String, colorHex: String, type: String) -> Unit
) {
    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current

    var nameInput by remember { mutableStateOf(initialCategory?.name ?: "") }
    var emojiInput by remember {
        mutableStateOf(
            if (initialCategory != null) resolveCategoryEmoji(initialCategory) else "🍔"
        )
    }
    var colorHex by remember {
        mutableStateOf(initialCategory?.color ?: CATEGORY_COLOR_OPTIONS.first())
    }
    var categoryType by remember {
        mutableStateOf(initialCategory?.type ?: defaultType)
    }

    val previewColor = remember(colorHex) { parseCategoryColor(colorHex) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("category_form_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, financeColors.cardBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = if (initialCategory == null) "Nova Categoria" else "Editar Categoria",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                // Live Preview Badge
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(financeColors.subtleSurface)
                        .border(1.dp, financeColors.cardBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .background(previewColor.copy(alpha = 0.18f), CircleShape)
                            .border(1.5.dp, previewColor, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = emojiInput.ifBlank { "💰" }, fontSize = 20.sp)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = nameInput.ifBlank { "Nome da Categoria" },
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (categoryType == "expense") "Tipo: Despesa" else "Tipo: Receita",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Type selector when creating new category
                if (initialCategory == null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = categoryType == "expense",
                            onClick = { categoryType = "expense" },
                            label = { Text("Despesa", fontWeight = FontWeight.SemiBold) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = categoryType == "income",
                            onClick = { categoryType = "income" },
                            label = { Text("Receita", fontWeight = FontWeight.SemiBold) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Name + Custom Emoji Input
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = emojiInput,
                        onValueChange = { input ->
                            if (input.length <= 4) emojiInput = input.trim()
                        },
                        label = { Text("Ícone") },
                        singleLine = true,
                        modifier = Modifier.width(78.dp),
                        shape = RoundedCornerShape(12.dp)
                    )
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = capitalizeEachWord(it) },
                        label = { Text("Nome da categoria*") },
                        placeholder = { Text("Ex: Academia") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("category_name_input"),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                // Quick Emoji Picker Row
                Column {
                    Text(
                        text = "Escolher Ícone Rápido",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(CATEGORY_EMOJI_OPTIONS) { emoji ->
                            val selected = emojiInput == emoji
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                    )
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else financeColors.cardBorder,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { emojiInput = emoji },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(text = emoji, fontSize = 20.sp)
                            }
                        }
                    }
                }

                // Color Picker Row
                Column {
                    Text(
                        text = "Cor de Identificação",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(CATEGORY_COLOR_OPTIONS) { hex ->
                            val swatchColor = parseCategoryColor(hex)
                            val selected = colorHex.equals(hex, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(
                                        width = if (selected) 3.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Black.copy(alpha = 0.15f),
                                        shape = CircleShape
                                    )
                                    .clickable { colorHex = hex },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Cor selecionada",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Cancelar")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val cleanName = nameInput.trim()
                            if (cleanName.isBlank()) {
                                Toast.makeText(context, "Digite um nome para a categoria.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val duplicate = existingCategories.any {
                                it.type == categoryType &&
                                    it.name.equals(cleanName, ignoreCase = true) &&
                                    it.id != (initialCategory?.id ?: -1L)
                            }
                            if (duplicate) {
                                Toast.makeText(context, "Já existe uma categoria com esse nome!", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            onConfirm(
                                cleanName,
                                emojiInput.ifBlank { "💰" },
                                colorHex,
                                categoryType
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_category_btn")
                    ) {
                        Text("Salvar", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
