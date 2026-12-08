package com.example.offlinepos.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.offlinepos.data.local.CustomerEntity
import com.example.offlinepos.domain.CartItem
import com.example.offlinepos.domain.CartTotals
import com.example.offlinepos.domain.Money
import com.example.offlinepos.hardware.QrCodeHelper

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckoutDialog(
    totals: CartTotals,
    items: List<CartItem> = emptyList(),
    storeName: String = "ဆန်းသစ်",
    customLogoPath: String? = null,
    customers: List<CustomerEntity> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (
        method: String,
        tendered: Long,
        customer: CustomerEntity?,
        splitCash: Long,
        splitDigital: Long,
        deliveryFeeMinor: Long,
        pickupStatus: String,
        expectedPickupDate: String?,
        pickupNote: String?,
        customCustomerName: String?,
    ) -> Unit,
) {
    var selectedMethod by remember { mutableStateOf("CASH") } // CASH, KPAY, WAVEPAY, CREDIT, SPLIT
    var tenderedText by remember { mutableStateOf(totals.totalMinor.toString()) }
    var selectedCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var customCustomerNameText by remember { mutableStateOf("") }
    var customerDropdownOpen by remember { mutableStateOf(false) }
    var includeDeliveryFee by remember { mutableStateOf(false) }
    var deliveryFeeText by remember { mutableStateOf("") }

    // Pending pickup states
    var isPendingPickup by remember { mutableStateOf(false) }
    var pickupDateMode by remember { mutableStateOf("UNSPECIFIED") } // UNSPECIFIED, SPECIFIC
    var specificPickupDateText by remember { mutableStateOf("") }
    var pickupNoteText by remember { mutableStateOf("") }
    val deliveryFeeMinor = if (includeDeliveryFee) deliveryFeeText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L else 0L
    val payableTotals = totals.copy(
        deliveryFeeMinor = deliveryFeeMinor,
        totalMinor = try { Math.addExact(totals.totalMinor, deliveryFeeMinor) } catch (_: ArithmeticException) { Long.MAX_VALUE }
    )

    // Split payment states
    var splitCashText by remember { mutableStateOf((payableTotals.totalMinor / 2).toString()) }
    val splitCash = splitCashText.toLongOrNull() ?: 0L
    val splitDigital = (payableTotals.totalMinor - splitCash).coerceAtLeast(0L)

    val tenderedAmount = tenderedText.toLongOrNull() ?: 0L
    val changeAmount = (tenderedAmount - payableTotals.totalMinor).coerceAtLeast(0L)
    val isTenderedSufficient = when (selectedMethod) {
        "CASH" -> tenderedAmount >= payableTotals.totalMinor
        "CREDIT" -> selectedCustomer != null
        "SPLIT" -> splitCash + splitDigital >= payableTotals.totalMinor
        else -> true // KPAY, WAVEPAY assume exact transaction
    }

    // Dynamic QR Bitmap for KPay / WavePay
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(selectedMethod, payableTotals.totalMinor) {
        if (selectedMethod == "KPAY") {
            qrBitmap = QrCodeHelper.generateQrBitmap("00020101021229370016A0000007270399990113KPAY_MERCHANT540${payableTotals.totalMinor}5802MM5303104", 320)
        } else if (selectedMethod == "WAVEPAY") {
            qrBitmap = QrCodeHelper.generateQrBitmap("WAVEPAY:MERCHANT:787POS:AMOUNT=${payableTotals.totalMinor}KS", 320)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .testTag("checkout_dialog"),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                // Title & Close
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StoreLogoAvatar(
                            customLogoPath = customLogoPath,
                            contentDescription = "Cashier",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "ငွေရှင်းရန် (Checkout)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "787 Smart Payment",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_checkout_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Payable Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "ကျသင့်ငွေ စုစုပေါင်း (TOTAL PAYABLE)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = "%,d Ks".format(payableTotals.totalMinor),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (totals.discountMinor > 0) {
                            Text(
                                text = "စုစုပေါင်း လျှော့ငွေ: %,d Ks".format(totals.discountMinor),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF047857),
                            )
                        }
                    }
                }

                // Pre-Print Purchased Items & Receipt Preview Section
                if (items.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    var showPrePrintPreview by remember { mutableStateOf(false) }
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("checkout_items_summary_card"),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBEB)),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFDE68A)),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "🧾 ဝယ်ယူသည့် ပစ္စည်းစာရင်း (${items.size} မျိုး)",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF0F172A),
                                )
                                Text(
                                    text = if (showPrePrintPreview) "ပြေစာနမူနာ ပိတ်ရန် ▲" else "Print မထုတ်ခင် ဘေလ်ကြည့်ရန် ▼",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFB45309),
                                    modifier = Modifier
                                        .clickable { showPrePrintPreview = !showPrePrintPreview }
                                        .testTag("toggle_preprint_preview_button"),
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            HorizontalDivider(color = Color(0xFFFDE68A))
                            Spacer(modifier = Modifier.height(6.dp))

                            if (showPrePrintPreview) {
                                Text(
                                    text = storeName.ifBlank { "ဆန်းသစ်" },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF0F172A),
                                )
                                Text(
                                    text = "ဈေးဝယ်သူ: ${selectedCustomer?.name ?: customCustomerNameText.trim().ifBlank { "Walking Customer" }} • $selectedMethod",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF334155),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                HorizontalDivider(color = Color(0xFFCBD5E1))
                                Spacer(modifier = Modifier.height(4.dp))
                            }

                            items.forEach { item ->
                                val lineTotal = item.grossAmountMinor - item.lineDiscountMinor + item.lineTaxMinor
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF0F172A),
                                        )
                                        Text(
                                            text = "${Money.formatQty(item.effectiveQuantity)} ${item.unitName} × %,d Ks".format(item.unitPriceMinor),
                                            fontSize = 10.5.sp,
                                            color = Color(0xFF475569),
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "%,d Ks".format(lineTotal),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0F172A),
                                    )
                                }
                            }

                            if (showPrePrintPreview) {
                                Spacer(modifier = Modifier.height(6.dp))
                                HorizontalDivider(color = Color(0xFFCBD5E1))
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("စုစုပေါင်း ကျသင့်ငွေ:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F172A))
                                    Text("%,d Ks".format(payableTotals.totalMinor), fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF0F172A))
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(
                        checked = includeDeliveryFee,
                        onCheckedChange = {
                            includeDeliveryFee = it
                            if (it) {
                                val fee = deliveryFeeText.toLongOrNull() ?: 0L
                                tenderedText = try { Math.addExact(totals.totalMinor, fee).toString() } catch (_: ArithmeticException) { "0" }
                            } else {
                                tenderedText = totals.totalMinor.toString()
                            }
                        },
                        modifier = Modifier.testTag("delivery_fee_checkbox"),
                    )
                    Text("သယ်ယူ ပို့ဆောင်ခ ပါဝင်မည်", fontWeight = FontWeight.SemiBold)
                }
                if (includeDeliveryFee) {
                    OutlinedTextField(
                        value = deliveryFeeText,
                        onValueChange = {
                            deliveryFeeText = it.filter(Char::isDigit)
                            if (selectedMethod == "CASH") {
                                val fee = deliveryFeeText.toLongOrNull() ?: 0L
                                tenderedText = try { Math.addExact(totals.totalMinor, fee).toString() } catch (_: ArithmeticException) { "0" }
                            }
                        },
                        label = { Text("သယ်ယူ ပို့ဆောင်ခ (Ks)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("delivery_fee_input"),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Customer Selection Bar (for All or Credit)
                Text(
                    text = "ဝယ်သူ ရွေးချယ်ရန် (Optional / Required for Credit):",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(4.dp))

                Box {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { customerDropdownOpen = true },
                        colors = CardDefaults.cardColors(
                            containerColor = if (selectedCustomer != null) Color(0xFFEFF6FF) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Person,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (selectedCustomer != null) Color(0xFF1D4ED8) else Color.Gray
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = selectedCustomer?.name ?: "သာမန်ဝယ်သူ (Walking Customer)",
                                    fontSize = 13.sp,
                                    fontWeight = if (selectedCustomer != null) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selectedCustomer != null) Color(0xFF1D4ED8) else Color.DarkGray
                                )
                            }
                            if (selectedCustomer != null) {
                                Text(
                                    text = "အကြွေးကျန်: %,d Ks".format(selectedCustomer!!.currentDebtMinor),
                                    fontSize = 11.sp,
                                    color = Color(0xFFDC2626),
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Text("ပြောင်းမည် ▼", fontSize = 11.sp, color = Color.Gray)
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = customerDropdownOpen,
                        onDismissRequest = { customerDropdownOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("သာမန်ဝယ်သူ (Walking Customer - အကြွေးမမှတ်ပါ)") },
                            onClick = {
                                selectedCustomer = null
                                customerDropdownOpen = false
                            }
                        )
                        customers.forEach { c ->
                            DropdownMenuItem(
                                text = { Text("${c.name} (${c.phone}) - အကြွေးကျန်: ${"%,d".format(c.currentDebtMinor)} Ks") },
                                onClick = {
                                    selectedCustomer = c
                                    customerDropdownOpen = false
                                }
                            )
                        }
                    }
                }

                if (selectedCustomer == null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customCustomerNameText,
                        onValueChange = { customCustomerNameText = it },
                        label = { Text("စျေးဝယ်သူ အမည် (Receipt တွင်ပေါ်ရန် - Optional)", fontSize = 12.sp) },
                        placeholder = { Text("မထည့်ပါက Walking Customer ဟုပေါ်ပါမည်", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_customer_name_input"),
                        shape = RoundedCornerShape(10.dp),
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Payment Method Selector Chips
                Text(
                    text = "ငွေပေးချေမှု ပုံစံ ရွေးပါ:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "CASH" to "💵 ငွေသား",
                        "KPAY" to "📱 KPay (QR)",
                        "WAVEPAY" to "🟡 WavePay (QR)",
                        "CREDIT" to "📝 အကြွေး",
                        "SPLIT" to "⚡ Split ခွဲယူ",
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = selectedMethod == id,
                            onClick = {
                                selectedMethod = id
                                if (id == "KPAY" || id == "WAVEPAY") {
                                    tenderedText = payableTotals.totalMinor.toString()
                                }
                            },
                            label = { Text(label, fontSize = 12.sp) },
                            modifier = Modifier.testTag("payment_chip_$id"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Method Specific UI:
                when (selectedMethod) {
                    "CASH" -> {
                        Text(
                            text = "အမြန်ငွေစက္ကူများ (Quick Cash Bills):",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        val quickAmounts = listOf(
                            payableTotals.totalMinor,
                            roundUpTo(payableTotals.totalMinor, 5000),
                            roundUpTo(payableTotals.totalMinor, 10000),
                            20000L,
                            50000L,
                            100000L,
                        ).distinct().filter { it >= payableTotals.totalMinor }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            quickAmounts.forEach { amount ->
                                OutlinedButton(
                                    onClick = { tenderedText = amount.toString() },
                                    modifier = Modifier.testTag("quick_cash_$amount"),
                                ) {
                                    Text(
                                        text = if (amount == payableTotals.totalMinor) "ကွက်တိ (%,d)".format(amount) else "%,d Ks".format(amount),
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        OutlinedTextField(
                            value = tenderedText,
                            onValueChange = { input -> tenderedText = input.filter { it.isDigit() } },
                            label = { Text("လက်ခံရရှိငွေ (Cash Received Ks)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth().testTag("tendered_input"),
                            singleLine = true,
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        // Change Due
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isTenderedSufficient) Color(0xFFF0FDF4) else Color(0xFFFEF2F2),
                            ),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (isTenderedSufficient) "ပြန်အမ်းငွေ (Change Due):" else "ပေးငွေ မလုံလောက်ပါ (Short):",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = if (isTenderedSufficient) Color(0xFF166534) else Color(0xFF991B1B),
                                )
                                Text(
                                    text = if (isTenderedSufficient) "%,d Ks".format(changeAmount) else "-%,d Ks".format(payableTotals.totalMinor - tenderedAmount),
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 16.sp,
                                    color = if (isTenderedSufficient) Color(0xFF166534) else Color(0xFF991B1B),
                                )
                            }
                        }
                    }

                    "KPAY", "WAVEPAY" -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (selectedMethod == "KPAY") Color(0xFFEFF6FF) else Color(0xFFFEF9C3)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = if (selectedMethod == "KPAY") "ကမ္ဘောဇ KPay Dynamic QR" else "WavePay Dynamic QR",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "ဝယ်သူအား အောက်ပါ QR Code Scan ဖတ်ခိုင်းပါ (ပမာဏ: %,d Ks)".format(payableTotals.totalMinor),
                                    fontSize = 11.sp,
                                    color = Color.DarkGray
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                qrBitmap?.let { bmp ->
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Dynamic Payment QR",
                                        modifier = Modifier
                                            .size(170.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(1.dp, Color.LightGray, RoundedCornerShape(8.dp))
                                    )
                                }
                            }
                        }
                    }

                    "CREDIT" -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (selectedCustomer != null) Color(0xFFFEF2F2) else Color(0xFFFFFBEB)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                                Text(
                                    text = "အကြွေးအရောင်း မှတ်တမ်းတင်ခြင်း (Credit Sale)",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = Color(0xFFB91C1C)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                if (selectedCustomer == null) {
                                    Text(
                                        text = "⚠️ ကျေးဇူးပြု၍ အထက်တွင် ဝယ်သူကို အရင်ရွေးချယ်ပေးပါ",
                                        fontSize = 12.sp,
                                        color = Color(0xFFB45309),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                } else {
                                    Text(
                                        text = "ဝယ်သူ: ${selectedCustomer!!.name} (လက်ရှိကျန်ငွေ: ${"%,d".format(selectedCustomer!!.currentDebtMinor)} Ks)",
                                        fontSize = 12.sp,
                                        color = Color.DarkGray
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val newTotalDebt = selectedCustomer!!.currentDebtMinor + payableTotals.totalMinor
                                    Text(
                                        text = "အရောင်းအပြီး စုစုပေါင်း အကြွေးဖြစ်လာမည့်ငွေ: %,d Ks".format(newTotalDebt),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFDC2626)
                                    )
                                }
                            }
                        }
                    }

                    "SPLIT" -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                                Text("Split Payment (ငွေသား + KPay/Wave)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Spacer(modifier = Modifier.height(8.dp))

                                OutlinedTextField(
                                    value = splitCashText,
                                    onValueChange = { splitCashText = it.filter { c -> c.isDigit() } },
                                    label = { Text("ငွေသားဖြင့် ပေးမည့်ပမာဏ (Cash Ks)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFEFF6FF)),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("KPay/WavePay ပေးရန်ကျန်ငွေ:", fontSize = 12.sp)
                                        Text("%,d Ks".format(splitDigital), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF1D4ED8))
                                    }
                                }
                            }
                        }
                    }
                }

                // Auto Print Receipt Option
                val dialogContext = androidx.compose.ui.platform.LocalContext.current
                var autoPrintReceipt by remember {
                    mutableStateOf(com.example.offlinepos.hardware.ThermalPrinterManager.isAutoPrintEnabled(dialogContext))
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val newVal = !autoPrintReceipt
                            autoPrintReceipt = newVal
                            com.example.offlinepos.hardware.ThermalPrinterManager.setAutoPrintEnabled(dialogContext, newVal)
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = autoPrintReceipt,
                        onCheckedChange = {
                            autoPrintReceipt = it
                            com.example.offlinepos.hardware.ThermalPrinterManager.setAutoPrintEnabled(dialogContext, it)
                        },
                        modifier = Modifier.testTag("checkout_auto_print_checkbox")
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "🖨️ အရောင်းပြီးပါက ဘေလ်တိုက်ရိုက်ပရင့်ထုတ်မည် (Auto Print)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                // Pending Pickup Option
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isPendingPickup) Color(0xFFEFF6FF) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isPendingPickup = !isPendingPickup }
                        ) {
                            Checkbox(
                                checked = isPendingPickup,
                                onCheckedChange = { isPendingPickup = it },
                                modifier = Modifier.testTag("pending_pickup_checkbox")
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "📦 ပစ္စည်း မယူသေးပါ (Paid & Pending Pickup)",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = if (isPendingPickup) Color(0xFF1D4ED8) else MaterialTheme.colorScheme.onSurface
                            )
                        }

                        if (isPendingPickup) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "ပစ္စည်း လာရောက်ထုတ်ယူမည့် ရက်စွဲ:",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.DarkGray
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(vertical = 4.dp)
                            ) {
                                FilterChip(
                                    selected = pickupDateMode == "UNSPECIFIED",
                                    onClick = { pickupDateMode = "UNSPECIFIED" },
                                    label = { Text("ရက်စွဲ မသိသေးပါ", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("pickup_date_unspecified_chip")
                                )
                                FilterChip(
                                    selected = pickupDateMode == "SPECIFIC",
                                    onClick = { pickupDateMode = "SPECIFIC" },
                                    label = { Text("ရက်စွဲ သတ်မှတ်မည်", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("pickup_date_specific_chip")
                                )
                            }

                            if (pickupDateMode == "SPECIFIC") {
                                OutlinedTextField(
                                    value = specificPickupDateText,
                                    onValueChange = { specificPickupDateText = it },
                                    label = { Text("ထုတ်ယူမည့် ရက်စွဲ (ဥပမာ - 05/11/2026)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("specific_pickup_date_input")
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                            }

                            OutlinedTextField(
                                value = pickupNoteText,
                                onValueChange = { pickupNoteText = it },
                                label = { Text("မှတ်ချက် (ဥပမာ - ဘောင်ချာပြ၍ လာယူမည်)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("pickup_note_input")
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Confirm Button
                Button(
                    onClick = {
                        val tenderedToPass = when (selectedMethod) {
                            "CASH" -> tenderedAmount
                            "CREDIT" -> 0L
                            "SPLIT" -> payableTotals.totalMinor
                            else -> payableTotals.totalMinor
                        }
                        val status = if (isPendingPickup) "PENDING_PICKUP" else "PICKED_UP"
                        val date = if (isPendingPickup && pickupDateMode == "SPECIFIC") specificPickupDateText.ifBlank { null } else null
                        val note = if (isPendingPickup) pickupNoteText.ifBlank { null } else null
                        val customName = if (selectedCustomer == null) customCustomerNameText.trim().ifBlank { null } else null
                        onConfirm(selectedMethod, tenderedToPass, selectedCustomer, splitCash, splitDigital, deliveryFeeMinor, status, date, note, customName)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("confirm_checkout_button"),
                    enabled = isTenderedSufficient,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = when {
                            isPendingPickup && selectedMethod == "CREDIT" -> "အကြွေး + ပစ္စည်းကျန် အတည်ပြုမည်"
                            isPendingPickup -> "ငွေရှင်း + ပစ္စည်းကျန် အတည်ပြုမည်"
                            selectedMethod == "CREDIT" -> "အကြွေးအရောင်း အတည်ပြုမည် (Confirm Credit)"
                            selectedMethod == "SPLIT" -> "Split စနစ်ဖြင့် ရှင်းမည် (%,d Ks)".format(payableTotals.totalMinor)
                            else -> "အတည်ပြု ငွေရှင်းမည် (Confirm %,d Ks)".format(payableTotals.totalMinor)
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

private fun roundUpTo(value: Long, multiple: Long): Long {
    if (multiple <= 0) return value
    val remainder = value % multiple
    return if (remainder == 0L) value else value + (multiple - remainder)
}
