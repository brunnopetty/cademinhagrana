package com.example.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nubank.NubankKeywordFilter
import com.example.nubank.NubankKeywordRules
import com.example.ui.forms.FormSectionCard
import com.example.ui.theme.LocalFinanceColors

/** Escolha das palavras que fazem um aviso do Nubank virar (ou não) uma compra para revisar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NubankFilterSheet(
    rules: NubankKeywordRules,
    onChange: (NubankKeywordRules) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val financeColors = LocalFinanceColors.current
    var sample by rememberSaveable { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
        containerColor = scheme.background,
        modifier = Modifier.statusBarsPadding().padding(top = 6.dp).testTag("nubank_filter_sheet")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Filtro de avisos", style = MaterialTheme.typography.headlineSmall)
            SheetCloseButton("Fechar filtro", onDismiss)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FormSectionCard(
                title = "Filtrar por palavras",
                trailing = {
                    Switch(
                        checked = rules.enabled,
                        onCheckedChange = { onChange(rules.copy(enabled = it)) },
                        modifier = Modifier.testTag("nubank_filter_switch")
                    )
                }
            ) {
                Text(
                    if (rules.enabled) "Só os avisos que passam nestas regras vão para revisão."
                    else "Desligado: todo aviso do Nubank com valor em R$ vai para revisão.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = rules.enabled) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    WordListCard(
                        title = "Capturar quando tiver",
                        hint = if (rules.captureWords.isEmpty())
                            "Sem palavras aqui, qualquer aviso com valor é capturado."
                        else "Basta uma destas palavras.",
                        words = rules.captureWords,
                        suggestions = listOf("compra", "pix enviado", "transferência enviada", "pix recebido", "estorno"),
                        tag = "nubank_capture",
                        onWordsChange = { onChange(rules.copy(captureWords = it)) }
                    )
                    WordListCard(
                        title = "Ignorar quando tiver",
                        hint = "Vale mais que a lista de cima. Útil contra propaganda.",
                        words = rules.ignoreWords,
                        suggestions = listOf("oferta", "desconto", "empréstimo", "recusada"),
                        tag = "nubank_ignore",
                        onWordsChange = { onChange(rules.copy(ignoreWords = it)) }
                    )
                    FormSectionCard(title = "Testar") {
                        WordField(
                            value = sample,
                            onValueChange = { sample = it },
                            placeholder = "Cole o texto de um aviso",
                            singleLine = false,
                            modifier = Modifier.testTag("nubank_filter_test_input")
                        )
                        if (sample.isNotBlank()) {
                            val decision = NubankKeywordFilter.decide(rules, sample)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    if (decision.captures) Icons.Filled.CheckCircle else Icons.Filled.Block,
                                    contentDescription = null,
                                    tint = if (decision.captures) financeColors.income else scheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    when (decision) {
                                        is NubankKeywordFilter.Decision.Captured ->
                                            decision.word?.let { "Passa no filtro por “$it”" } ?: "Passa no filtro"
                                        is NubankKeywordFilter.Decision.Ignored -> "Seria ignorado por “${decision.word}”"
                                        NubankKeywordFilter.Decision.NoMatch -> "Seria ignorado: nenhuma palavra encontrada"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.testTag("nubank_filter_test_result")
                                )
                            }
                        }
                    }
                }
            }
            Text(
                "Maiúsculas e acentos não fazem diferença. As mudanças valem para os próximos avisos.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }
    }
}

@Composable
internal fun SheetCloseButton(description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(LocalFinanceColors.current.divider),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = description,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordListCard(
    title: String,
    hint: String,
    words: List<String>,
    suggestions: List<String>,
    tag: String,
    onWordsChange: (List<String>) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    var typed by rememberSaveable { mutableStateOf("") }
    fun add(word: String) = onWordsChange(NubankKeywordFilter.addWord(words, word))

    FormSectionCard(title = title) {
        Text(hint, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        if (words.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                words.forEach { word ->
                    WordChip(
                        word, scheme.primaryContainer, scheme.onPrimaryContainer, Icons.Filled.Close,
                        "Remover $word", Modifier.testTag("${tag}_word_$word")
                    ) { onWordsChange(words - word) }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val submit = { add(typed); typed = "" }
            WordField(
                value = typed,
                onValueChange = { typed = it.take(NubankKeywordFilter.MAX_WORD_LENGTH) },
                placeholder = "Nova palavra ou frase",
                onDone = submit,
                modifier = Modifier.weight(1f).testTag("${tag}_input")
            )
            FilledIconButton(
                onClick = submit,
                enabled = typed.trim().length >= 2,
                modifier = Modifier.size(48.dp).testTag("${tag}_add_btn")
            ) { Icon(Icons.Filled.Add, contentDescription = "Adicionar palavra") }
        }
        val pending = suggestions.filter { NubankKeywordFilter.addWord(words, it) != words }
        if (pending.isNotEmpty()) {
            Text("Sugestões", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pending.forEach { word ->
                    WordChip(
                        word, LocalFinanceColors.current.subtleSurface, scheme.onSurface, Icons.Filled.Add,
                        "Adicionar $word", Modifier.testTag("${tag}_suggestion_$word")
                    ) { add(word) }
                }
            }
        }
    }
}

@Composable
private fun WordChip(
    word: String,
    container: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    actionLabel: String,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(container)
            .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            word, style = MaterialTheme.typography.labelLarge, color = content,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
        )
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun WordField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    onDone: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        singleLine = singleLine,
        keyboardOptions = KeyboardOptions(imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { field ->
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(LocalFinanceColors.current.subtleSurface)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1)
                }
                field()
            }
        }
    )
}
