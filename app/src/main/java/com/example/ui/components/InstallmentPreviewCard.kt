package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.InstallmentPreviewResult
import com.example.domain.MoneyFormatter

@Composable
fun InstallmentPreviewBanner(
    preview: InstallmentPreviewResult,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "installment_preview"
) {
    when (preview) {
        is InstallmentPreviewResult.Valid -> {
            val modeLabel = if (preview.installmentTotalMode) {
                "Valor informado = total da compra (dividido nas parcelas)"
            } else {
                "Valor informado = valor de cada parcela"
            }
            val summaryText = if (preview.remainderCount == 0) {
                "${preview.installmentCount}x de ${MoneyFormatter.formatCents(preview.regularInstallmentCents)} • Total: ${MoneyFormatter.formatCents(preview.totalCents)}"
            } else {
                val remaining = preview.installmentCount - preview.remainderCount
                "${preview.remainderCount}x de ${MoneyFormatter.formatCents(preview.firstInstallmentCents)} + ${remaining}x de ${MoneyFormatter.formatCents(preview.regularInstallmentCents)} • Total: ${MoneyFormatter.formatCents(preview.totalCents)}"
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("${testTagPrefix}_valid")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = modeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("${testTagPrefix}_mode_label")
                    )
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("${testTagPrefix}_summary")
                    )
                }
            }
        }
        is InstallmentPreviewResult.Invalid -> {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("${testTagPrefix}_invalid")
            ) {
                Text(
                    text = preview.reason,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("${testTagPrefix}_error")
                )
            }
        }
    }
}
