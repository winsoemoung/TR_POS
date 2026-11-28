package com.example.offlinepos.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.effectiveStock
import com.example.offlinepos.domain.Money
import kotlin.math.floor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoofingCalculatorDialog(
    product: ProductEntity,
    alreadyInCartQty: Double = 0.0,
    onDismiss: () -> Unit,
    onConfirm: (lengthFeet: Long, sheetQty: Long, calculatedTotal: Long) -> String?,
) {
    val availableStock = product.effectiveStock()
    val remainingStock = (availableStock - alreadyInCartQty).coerceAtLeast(0.0)
    val remainingWholeSheets = floor(remainingStock + 1e-6).toLong().coerceAtLeast(0L)

    var lengthFeetText by remember(product.productId) { mutableStateOf("9") }
    var sheetQtyText by remember(product.productId) {
        val initialQty = when {
            remainingWholeSheets >= 10L -> "10"
            remainingWholeSheets >= 1L -> remainingWholeSheets.toString()
            else -> "1"
        }
        mutableStateOf(initialQty)
    }
    var submitError by remember(product.productId) { mutableStateOf<String?>(null) }

    val lengthFeet = lengthFeetText.toLongOrNull() ?: 0L
    val sheetQty = sheetQtyText.toLongOrNull() ?: 0L
    val pricePerFoot = product.sellPriceMinor

    val calculationResult = remember(lengthFeet, sheetQty, pricePerFoot) {
        if (lengthFeet <= 0L || sheetQty <= 0L) {
            0L to false
        } else {
            try {
                val perSheet = Math.multiplyExact(pricePerFoot, lengthFeet)
                val total = Math.multiplyExact(perSheet, sheetQty)
                total to false
            } catch (_: ArithmeticException) {
                0L to true
            }
        }
    }
    val totalAmount = calculationResult.first
    val isOverflow = calculationResult.second

    val liveValidationError: String? = when {
        availableStock <= 0.0 -> "လက်ကျန် ကုန်နေပါသည် (0 ချပ်) — ပစ္စည်းစာရင်းတွင် Stock-In ထည့်ပြီးမှ ရောင်းချနိုင်ပါသည်"
        remainingStock < 1.0 -> "အော်ဒါထဲတွင် ${Money.formatQty(alreadyInCartQty)} ချပ် ထည့်ထားပြီးဖြစ်၍ ထပ်မံထည့်ရန် လက်ကျန်မကျန်တော့ပါ"
        isOverflow -> "တွက်ချက်မှု ပမာဏ ကြီးလွန်းနေပါသည်"
        lengthFeet <= 0L -> "ပေအရှည်ကို ၁ ပေနှင့်အထက် ရွေးချယ် သို့မဟုတ် ရိုက်ထည့်ပါ"
        sheetQty <= 0L -> "ချပ်ရေကို ၁ ချပ်နှင့်အထက် ရိုက်ထည့်ပါ"
        sheetQty.toDouble() > remainingStock + 1e-6 -> if (alreadyInCartQty > 0.0) {
            "လက်ကျန်မလုံလောက်ပါ: အော်ဒါထဲတွင် ${Money.formatQty(alreadyInCartQty)} ချပ်ရှိပြီးဖြစ်၍ ${Money.formatQty(remainingStock)} ချပ်သာ ထပ်ထည့်နိုင်ပါသည်"
        } else {
            "လက်ကျန်မလုံလောက်ပါ: စုစုပေါင်း ${Money.formatQty(availableStock)} ချပ်သာ ကျန်ရှိပါသည်"
        }
        else -> null
    }
    val activeError = submitError ?: liveValidationError

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
                .testTag("roofing_calculator_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "သွပ်ပြား အလျားတွက်ချက်ခြင်း",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = product.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("close_roofing_calculator_button"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Rate & Stock banner
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("တစ်ပေ စျေးနှုန်း (Rate / ft):", style = MaterialTheme.typography.bodySmall)
                            Text("%,d Ks / ပေ".format(pricePerFoot), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.12f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("လက်ကျန် စတော့ (Stock):", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = if (alreadyInCartQty > 0.0) {
                                    "${Money.formatQty(availableStock)} ချပ် (ထပ်ထည့်နိုင်: ${Money.formatQty(remainingStock)} ချပ်)"
                                } else {
                                    "${Money.formatQty(availableStock)} ချပ်"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = if (remainingWholeSheets <= 0L) MaterialTheme.colorScheme.error else Color(0xFF15803D),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Standard Length Quick Chips
                Text("ပေအရှည် ရွေးချယ်ရန် (Length in Feet):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                val standardLengths = listOf(6L, 7L, 8L, 9L, 10L, 12L, 14L)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    standardLengths.forEach { feet ->
                        FilterChip(
                            selected = lengthFeet == feet,
                            onClick = {
                                lengthFeetText = feet.toString()
                                submitError = null
                            },
                            label = { Text("$feet ပေ", fontSize = 12.sp) },
                            modifier = Modifier.testTag("roof_length_$feet"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = lengthFeetText,
                        onValueChange = {
                            lengthFeetText = normalizeWholeDigits(it)
                            submitError = null
                        },
                        label = { Text("ပေအရှည် (Feet)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("roofing_feet_input"),
                    )
                    OutlinedTextField(
                        value = sheetQtyText,
                        onValueChange = {
                            sheetQtyText = normalizeWholeDigits(it)
                            submitError = null
                        },
                        label = { Text("ချပ်ရေ (Sheets)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("roofing_qty_input"),
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Quick sheet quantity chips
                val quickQtys = listOf(1L, 5L, 10L, 20L, 50L)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    quickQtys.forEach { qty ->
                        FilterChip(
                            selected = sheetQty == qty,
                            onClick = {
                                sheetQtyText = qty.toString()
                                submitError = null
                            },
                            label = { Text("$qty ချပ်", fontSize = 11.sp) },
                            modifier = Modifier.testTag("roof_qty_$qty"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Live Formula Breakdown
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "[ $lengthFeet ပေ × $sheetQty ချပ် × %,d Ks ]".format(pricePerFoot),
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (isOverflow) "ပမာဏ ကြီးလွန်းနေပါသည်" else "ကျသင့်ငွေ: %,d Ks".format(totalAmount),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }

                if (activeError != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFFEF2F2),
                        border = BorderStroke(1.dp, Color(0xFFFCA5A5)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("roofing_error_banner"),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = "Warning",
                                    tint = Color(0xFFDC2626),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = activeError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFB91C1C),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            if (remainingWholeSheets >= 1L && sheetQty > remainingWholeSheets) {
                                Spacer(modifier = Modifier.height(6.dp))
                                OutlinedButton(
                                    onClick = {
                                        sheetQtyText = remainingWholeSheets.toString()
                                        submitError = null
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .height(36.dp)
                                        .testTag("use_max_roofing_stock_button"),
                                ) {
                                    Text(
                                        text = "လက်ကျန်အများဆုံး (${remainingWholeSheets} ချပ်) ပြောင်းထည့်မည်",
                                        fontSize = 11.5.sp,
                                        color = Color(0xFFB91C1C),
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = {
                        if (liveValidationError != null) {
                            submitError = liveValidationError
                            return@Button
                        }
                        val err = onConfirm(lengthFeet, sheetQty, totalAmount)
                        if (err != null) {
                            submitError = err
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (activeError == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("confirm_roofing_order_button"),
                ) {
                    Text(
                        text = if (isOverflow) {
                            "အော်ဒါထဲသို့ ထည့်မည်"
                        } else {
                            "အော်ဒါထဲသို့ ထည့်မည် (%,d Ks)".format(totalAmount)
                        },
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

private fun normalizeWholeDigits(raw: String): String {
    val sb = StringBuilder()
    for (ch in raw) {
        val normalized = when (ch) {
            in '၀'..'၉' -> ('0'.code + (ch.code - '၀'.code)).toChar()
            else -> ch
        }
        if (normalized in '0'..'9') {
            sb.append(normalized)
        }
    }
    return sb.toString()
}
