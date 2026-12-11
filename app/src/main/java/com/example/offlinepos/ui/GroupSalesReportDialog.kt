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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.offlinepos.ai.AiPosEngine
import com.example.offlinepos.ai.GroupSalesAnalytics
import com.example.offlinepos.ai.PosDatabaseContext

private enum class GroupReportPeriod(val labelMm: String, val promptPrefixMm: String) {
    MONTHLY_ALL("လစဉ်အားလုံး", "လစဉ်"),
    THIS_MONTH("ဒီလ", "ဒီလ"),
    LAST_MONTH("ပြီးခဲ့တဲ့လ", "ပြီးခဲ့တဲ့လ"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupSalesReportDialog(
    viewModel: PosViewModel,
    onDismiss: () -> Unit,
) {
    val allProducts by viewModel.allProducts.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val sales by viewModel.salesHistory.collectAsState()
    val saleItems by viewModel.allSaleItems.collectAsState()
    val storeProfile by viewModel.storeProfile.collectAsState()

    val availableGroups = remember(allProducts, categories) {
        GroupSalesAnalytics.discoverAvailableGroups(allProducts, categories)
    }
    val skuPrefixes = remember(allProducts) {
        AiPosEngine.detectSkuPrefixes(allProducts).take(8).map { it.first }
    }

    var selectedGroupQuery by remember { mutableStateOf("") } // empty = all groups
    var selectedPeriod by remember { mutableStateOf(GroupReportPeriod.MONTHLY_ALL) }

    val builtPrompt = remember(selectedGroupQuery, selectedPeriod) {
        val groupPart = if (selectedGroupQuery.isBlank()) {
            "Group အလိုက်"
        } else {
            "${selectedGroupQuery.trim()} group"
        }
        "${selectedPeriod.promptPrefixMm} $groupPart အရောင်း စာရင်းပြပါ"
    }

    val livePreview = remember(allProducts, categories, sales, saleItems, storeProfile, builtPrompt) {
        val ctx = PosDatabaseContext(
            products = allProducts.filter { it.isActive },
            sales = sales,
            categories = categories,
            storeProfile = storeProfile,
            saleItems = saleItems,
            allProductsForAnalytics = allProducts,
        )
        GroupSalesAnalytics.buildOfflineReport(prompt = builtPrompt, dbContext = ctx)
            .orEmpty()
    }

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
                .testTag("group_sales_report_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.BarChart,
                            contentDescription = "Group Sales Report",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Group အလိုက် လစဉ်အရောင်းစာရင်း",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("close_group_sales_dialog"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Text(
                    text = "cement, သွပ်ပြား, nail စသည့် Group အလိုက် လစဉ်အရောင်းနှင့် အမြတ်ကို တစ်ချက်တည်း ကြည့်ရှုနိုင်ပါသည်",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.5.sp,
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "၁။ ကုန်ပစ္စည်း Group / Category ရွေးပါ",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = selectedGroupQuery.isBlank(),
                        onClick = { selectedGroupQuery = "" },
                        label = { Text("Group အားလုံး", fontSize = 12.sp) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("group_chip_all"),
                    )
                    availableGroups.forEach { groupName ->
                        FilterChip(
                            selected = selectedGroupQuery.equals(groupName, ignoreCase = true),
                            onClick = { selectedGroupQuery = groupName },
                            label = { Text(groupName, fontSize = 12.sp) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("group_chip_$groupName"),
                        )
                    }
                    skuPrefixes.forEach { prefix ->
                        FilterChip(
                            selected = selectedGroupQuery.equals(prefix, ignoreCase = true),
                            onClick = { selectedGroupQuery = prefix },
                            label = { Text("SKU: $prefix*", fontSize = 12.sp) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("group_chip_sku_$prefix"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = selectedGroupQuery,
                    onValueChange = { selectedGroupQuery = it },
                    label = { Text("သို့မဟုတ် Group / SKU / အမည် ရိုက်ထည့်ပါ") },
                    placeholder = { Text("ဥပမာ - cement, သွပ်, nail, sup") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("group_sales_keyword_input"),
                    shape = RoundedCornerShape(12.dp),
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "၂။ ကာလအပိုင်းအခြား ရွေးပါ",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    GroupReportPeriod.entries.forEach { period ->
                        FilterChip(
                            selected = selectedPeriod == period,
                            onClick = { selectedPeriod = period },
                            label = {
                                Text(
                                    text = period.labelMm,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("period_chip_${period.name}"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "📊 တိုက်ရိုက် အရောင်းစာရင်း (Live POS Summary):",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.height(6.dp))

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp, max = 260.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        Text(
                            text = livePreview.ifBlank { "အရောင်းမှတ်တမ်း မရှိသေးပါ။" },
                            style = MaterialTheme.typography.bodySmall,
                            lineHeight = 19.sp,
                            modifier = Modifier.testTag("group_sales_preview_text"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(0.36f)
                            .height(48.dp)
                            .testTag("group_sales_close_button"),
                    ) {
                        Text("ပိတ်မည်", fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            viewModel.sendAiCommand(builtPrompt)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(0.64f)
                            .height(48.dp)
                            .testTag("group_sales_send_to_ai_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Ask AI",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "AI Chat ထဲ ထည့်မည်",
                            fontSize = 13.sp,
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
