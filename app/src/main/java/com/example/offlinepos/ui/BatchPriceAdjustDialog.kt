package com.example.offlinepos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.offlinepos.ai.AiPosEngine
import com.example.offlinepos.ai.BatchFilterMode
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatchPriceAdjustDialog(
    viewModel: PosViewModel,
    onDismiss: () -> Unit,
) {
    val activeProducts by viewModel.activeProducts.collectAsState()
    val categories by viewModel.categories.collectAsState()

    val skuPrefixes = remember(activeProducts) {
        AiPosEngine.detectSkuPrefixes(activeProducts)
    }

    var filterMode by remember { mutableStateOf(BatchFilterMode.SKU_PREFIX) }
    var targetValue by remember {
        mutableStateOf(skuPrefixes.firstOrNull()?.first.orEmpty())
    }
    var isPercent by remember { mutableStateOf(false) }
    var isIncrease by remember { mutableStateOf(true) }
    var valueText by remember { mutableStateOf("200") }

    val parsedValue = remember(valueText) {
        AiPosEngine.normalizeDigits(valueText)
            .replace(",", "")
            .trim()
            .toDoubleOrNull()
    }

    val matchedProducts = remember(activeProducts, filterMode, targetValue) {
        AiPosEngine.filterProductsForBatch(
            products = activeProducts,
            filterMode = filterMode,
            targetValue = targetValue,
        )
    }

    val previewRows = remember(matchedProducts, isPercent, isIncrease, parsedValue) {
        val v = parsedValue ?: 0.0
        val sign = if (isIncrease) 1 else -1
        matchedProducts.take(8).map { product ->
            val newPrice = if (v <= 0.0) {
                product.sellPriceMinor
            } else if (isPercent) {
                kotlin.math.round(product.sellPriceMinor * (1.0 + (v * sign) / 100.0)).toLong().coerceAtLeast(0L)
            } else {
                (product.sellPriceMinor + v.roundToLong() * sign).coerceAtLeast(0L)
            }
            Triple(product, product.sellPriceMinor, newPrice)
        }
    }

    val canApply = matchedProducts.isNotEmpty() && (parsedValue != null && parsedValue > 0.0)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 16.dp)
                .testTag("batch_price_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "🏷️ အသုတ်လိုက် စျေးနှုန်းပြင်ဆင်ခြင်း",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "SKU ရှေ့စာလုံး (သို့) အမျိုးအစားဖြင့် တစ်ပြိုင်နက် တိုး/လျှော့ပါ",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("close_batch_price_dialog"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                HorizontalDivider()

                Text(
                    text = "၁။ စျေးပြင်မည့် ပစ္စည်းအုပ်စု ရွေးချယ်ရန်",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BatchFilterMode.entries.forEach { mode ->
                        FilterChip(
                            selected = filterMode == mode,
                            onClick = {
                                filterMode = mode
                                if (mode == BatchFilterMode.SKU_PREFIX && targetValue.isBlank()) {
                                    targetValue = skuPrefixes.firstOrNull()?.first.orEmpty()
                                } else if (mode == BatchFilterMode.CATEGORY && targetValue !in categories) {
                                    targetValue = categories.firstOrNull().orEmpty()
                                }
                            },
                            label = { Text(mode.labelMm, fontSize = 12.sp) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("batch_mode_${mode.name.lowercase()}"),
                        )
                    }
                }

                if (filterMode != BatchFilterMode.ALL) {
                    val fieldLabel = when (filterMode) {
                        BatchFilterMode.SKU_PREFIX -> "SKU ရှေ့စာလုံး (ဥပမာ - sup)"
                        BatchFilterMode.CATEGORY -> "ကုန်ပစ္စည်း အမျိုးအစား"
                        BatchFilterMode.KEYWORD -> "ပစ္စည်းအမည် / SKU / အမျိုးအစား စကားလုံး"
                        BatchFilterMode.ALL -> ""
                    }
                    OutlinedTextField(
                        value = targetValue,
                        onValueChange = { targetValue = it },
                        label = { Text(fieldLabel, fontSize = 12.sp) },
                        placeholder = { Text("ဥပမာ- sup", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("batch_target_input"),
                        shape = RoundedCornerShape(12.dp),
                    )

                    if (filterMode == BatchFilterMode.SKU_PREFIX && skuPrefixes.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            skuPrefixes.take(8).forEach { (prefix, count) ->
                                FilterChip(
                                    selected = targetValue.trim().equals(prefix, ignoreCase = true),
                                    onClick = { targetValue = prefix },
                                    label = { Text("$prefix ($count)", fontSize = 12.sp) },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                )
                            }
                        }
                    } else if (filterMode == BatchFilterMode.CATEGORY && categories.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            categories.take(8).forEach { cat ->
                                FilterChip(
                                    selected = targetValue.trim().equals(cat, ignoreCase = true),
                                    onClick = { targetValue = cat },
                                    label = { Text(cat, fontSize = 12.sp) },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    text = "၂။ တိုး/လျှော့ ပမာဏ (သို့) ရာခိုင်နှုန်း သတ်မှတ်ရန်",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !isPercent,
                        onClick = {
                            if (isPercent) {
                                isPercent = false
                                valueText = "200"
                            }
                        },
                        label = { Text("ပမာဏ (Ks ကျပ်)", fontSize = 12.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("batch_unit_amount"),
                    )
                    FilterChip(
                        selected = isPercent,
                        onClick = {
                            if (!isPercent) {
                                isPercent = true
                                valueText = "5"
                            }
                        },
                        label = { Text("ရာခိုင်နှုန်း (%)", fontSize = 12.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("batch_unit_percent"),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = isIncrease,
                        onClick = { isIncrease = true },
                        leadingIcon = {
                            Icon(
                                Icons.Default.TrendingUp,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("စျေးတိုးမည် (+)", fontSize = 12.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("batch_direction_increase"),
                    )
                    FilterChip(
                        selected = !isIncrease,
                        onClick = { isIncrease = false },
                        leadingIcon = {
                            Icon(
                                Icons.Default.TrendingDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("စျေးလျှော့မည် (-)", fontSize = 12.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("batch_direction_decrease"),
                    )
                }

                OutlinedTextField(
                    value = valueText,
                    onValueChange = { valueText = it },
                    label = {
                        Text(
                            if (isPercent) "ရာခိုင်နှုန်း (%)" else "ငွေပမာဏ (Ks ကျပ်)",
                            fontSize = 12.sp,
                        )
                    },
                    suffix = { Text(if (isPercent) "%" else "Ks") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isPercent) KeyboardType.Decimal else KeyboardType.Number
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("batch_value_input"),
                    shape = RoundedCornerShape(12.dp),
                )

                val presets = if (isPercent) listOf("5", "10", "15", "20") else listOf("100", "200", "500", "1000")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    presets.forEach { preset ->
                        FilterChip(
                            selected = AiPosEngine.normalizeDigits(valueText).trim() == preset,
                            onClick = { valueText = preset },
                            label = {
                                Text(
                                    if (isPercent) "$preset%" else "$preset Ks",
                                    fontSize = 12.sp,
                                )
                            },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        )
                    }
                }

                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "ကိုက်ညီသော ကုန်ပစ္စည်း: ${matchedProducts.size} မျိုး",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (matchedProducts.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                        if (matchedProducts.isEmpty()) {
                            Text(
                                text = "ပစ္စည်းမတွေ့ပါ — SKU ရှေ့စာလုံး (သို့) စကားလုံးကို ပြန်လည်စစ်ဆေးပါ။",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 180.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                previewRows.forEach { (product, oldPrice, newPrice) ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "[${product.sku}] ${product.name}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "%,d ➔ %,d Ks".format(oldPrice, newPrice),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isIncrease) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                                if (matchedProducts.size > previewRows.size) {
                                    Text(
                                        text = "... နှင့် အခြား ${matchedProducts.size - previewRows.size} မျိုး",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cancel_batch_price_button"),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("မလုပ်တော့ပါ")
                    }
                    Button(
                        onClick = {
                            val amount = parsedValue ?: return@Button
                            viewModel.applyBatchPriceAdjustment(
                                filterMode = filterMode,
                                targetValue = targetValue,
                                isPercent = isPercent,
                                isIncrease = isIncrease,
                                rawValue = amount,
                            ) { ok, _ ->
                                if (ok) onDismiss()
                            }
                        },
                        enabled = canApply,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isIncrease) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier
                            .weight(1.3f)
                            .height(48.dp)
                            .testTag("confirm_batch_price_button"),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = if (isIncrease) "စျေးတိုး အတည်ပြု (${matchedProducts.size})" else "စျေးလျှော့ အတည်ပြု (${matchedProducts.size})",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
