package com.example.offlinepos.ai

import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.SaleEntity
import com.example.offlinepos.data.local.SaleItemEntity
import com.example.offlinepos.data.local.SaleStatus
import com.example.offlinepos.data.local.effectiveQuantity
import com.example.offlinepos.data.local.effectiveReturnedQuantity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Pure Kotlin analytics engine for product-group and monthly sales reporting.
 * Used by both Offline NLP (direct instant Burmese reports) and Cloud Gemini AI
 * (enriched database snapshot inside system prompt).
 */
object GroupSalesAnalytics {

    data class GroupSynonymCluster(
        val canonicalLabel: String,
        val aliases: List<String>,
        val matchRoofingFlag: Boolean = false,
    )

    private val SYNONYM_CLUSTERS = listOf(
        GroupSynonymCluster(
            canonicalLabel = "ဘိလပ်မြေ (Cement)",
            aliases = listOf("cement", "ဘိလပ်မြေ", "ဘိလပ်", "cem", "စိန်", "ဆင်", "ကြံ့"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "သွပ်ပြား (Roofing Sheet)",
            aliases = listOf("သွပ်ပြား", "သွပ်", "roofing", "roof", "sup", "sheet"),
            matchRoofingFlag = true,
        ),
        GroupSynonymCluster(
            canonicalLabel = "သံမှို (Nail)",
            aliases = listOf("nail", "nails", "သံမှို", "မှို", "ကွန်ကရစ်မှို"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "သံချောင်း (Steel / Rebar)",
            aliases = listOf("steel", "rebar", "iron", "သံချောင်း", "သံမဏိ"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "ပိုက်နှင့်ဆက်စပ် (Pipe / PVC)",
            aliases = listOf("pvc", "pipe", "pipes", "ပိုက်", "ရေပိုက်", "ပိုက်နှင့်ဆက်စပ်", "ပိုက်နှင့်ဆက်စပ်"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "ဆေးသုတ် (Paint)",
            aliases = listOf("paint", "paints", "ဆေးသုတ်", "သုတ်ဆေး", "အိမ်သုတ်ဆေး"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "ဝါယာ / လျှပ်စစ် (Wire / Electrical)",
            aliases = listOf("wire", "cable", "electric", "electrical", "ဝါယာ", "လျှပ်စစ်", "မီးကြိုး"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "ကြွေပြား (Tile)",
            aliases = listOf("tile", "tiles", "ကြွေပြား"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "အုတ် / သဲ / ကျောက် (Masonry)",
            aliases = listOf("brick", "sand", "gravel", "အုတ်", "သဲ", "ကျောက်"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "သစ် / အထပ်သား (Timber / Plywood)",
            aliases = listOf("wood", "timber", "plywood", "သစ်", "အထပ်သား"),
        ),
        GroupSynonymCluster(
            canonicalLabel = "မိုးကာ (Tarpaulin)",
            aliases = listOf("tarpaulin", "tarp", "မိုးကာ", "မိုးကာစ"),
        ),
    )

    private val NOISE_WORDS = setOf(
        "group", "groups", "category", "categories", "monthly", "month", "sales", "sale",
        "report", "reports", "list", "summary", "total", "show", "give", "me", "the", "for",
        "of", "by", "all", "this", "last", "current", "previous", "pos", "ai", "in", "on",
        "and", "or", "with", "compare", "breakdown", "data",
        "အုပ်စု", "အမျိုးအစား", "လစဉ်", "လအလိုက်", "အရောင်း", "အရောင်းရငွေ", "စာရင်း",
        "စာရင်းပြပါ", "ပြပါ", "ပြပေးပါ", "ပြောပြပါ", "ပြောပါ", "ထုတ်ပေးပါ", "ထုတ်ပြပါ",
        "တွက်ချက်ပြပါ", "သုံးသပ်ပြပါ", "အစီရင်ခံစာ", "အားလုံး", "ဒီလ", "ယခုလ",
        "ပြီးခဲ့တဲ့လ", "အရင်လ", "လပိုင်း", "ဘယ်လောက်", "ဘယ်လောက်လဲ", "ဘယ်လောက်ရှိလဲ",
        "ရှိလဲ", "ရောင်းရ", "ရောင်းအား", "ဝင်ငွေ", "စုစုပေါင်း", "ပေးပါ",
        "ပါ", "ကို", "၏", "မှ", "ထဲ", "များ", "တွေ", "တစ်ခုလုံး", "အကြောင်း",
    )

    private val MONTH_NAME_MAP = mapOf(
        "january" to 1, "jan" to 1,
        "february" to 2, "feb" to 2,
        "march" to 3, "mar" to 3,
        "april" to 4, "apr" to 4,
        "may" to 5,
        "june" to 6, "jun" to 6,
        "july" to 7, "jul" to 7,
        "august" to 8, "aug" to 8,
        "september" to 9, "sep" to 9, "sept" to 9,
        "october" to 10, "oct" to 10,
        "november" to 11, "nov" to 11,
        "december" to 12, "dec" to 12,
    )

    data class SoldLineRecord(
        val sale: SaleEntity,
        val item: SaleItemEntity,
        val product: ProductEntity?,
        val yearMonth: String,
        val netQty: Double,
        val netRevenueMinor: Long,
        val estimatedCostMinor: Long,
        val categoryLabel: String,
        val sku: String,
        val productName: String,
        val unitName: String,
    )

    data class MonthlyGroupBucket(
        val yearMonth: String,
        val orderCount: Int,
        val totalQty: Double,
        val primaryUnit: String,
        val totalRevenueMinor: Long,
        val totalCostMinor: Long,
    ) {
        val estimatedProfitMinor: Long get() = totalRevenueMinor - totalCostMinor
    }

    data class ProductSalesRollup(
        val productKey: String,
        val productName: String,
        val sku: String,
        val category: String,
        val totalQty: Double,
        val unitName: String,
        val totalRevenueMinor: Long,
    )

    data class GroupMatchResolution(
        val displayTitle: String,
        val isAllGroupsOverview: Boolean,
        val matcher: (SoldLineRecord) -> Boolean,
    )

    sealed class MonthFilter {
        data object AllMonths : MonthFilter()
        data class ExactYearMonth(val yearMonth: String) : MonthFilter()
        data class MonthNumberOnly(val month1To12: Int) : MonthFilter()
    }

    /**
     * Collects distinct group / category labels and SKU prefixes available in the catalog
     * for UI quick-pickers.
     */
    fun discoverAvailableGroups(
        products: List<ProductEntity>,
        categories: List<String> = emptyList(),
    ): List<String> {
        val ordered = linkedSetOf<String>()
        categories.map { it.trim() }.filter { it.isNotBlank() }.forEach { ordered.add(it) }
        products.map { it.category.trim() }.filter { it.isNotBlank() }.forEach { ordered.add(it) }
        return ordered.toList()
    }

    /**
     * Checks whether a user query is asking for a group / category / monthly sales report.
     * Should be evaluated AFTER action commands (e.g., batch price adjustments, add product,
     * stock adjustments, promo codes, BI 1st/15th reports, 12-month forecast).
     */
    fun isGroupOrMonthlySalesQuery(
        prompt: String,
        dbContext: PosDatabaseContext,
    ): Boolean {
        val normalized = AiPosEngine.normalizeDigits(prompt).trim()
        val lower = normalized.lowercase().replace("စျ", "ဈ")

        // Skip action / price-edit / tax / stock / debt commands
        if (lower.contains("ဈေးတက်") || lower.contains("ဈေးတိုး") || lower.contains("ဈေးလျှော့") ||
            lower.contains("ဈေးချ") || lower.contains("ဈေးပြင်") || lower.contains("လက်ကျန်") ||
            lower.contains("အကြွေး") || lower.contains("debt") || lower.contains("promo") ||
            lower.contains("ကူပွန်") || lower.contains("အခွန်") || lower.contains("tax") ||
            lower.contains("dead stock") || lower.contains("အရောင်းထိုင်း") ||
            lower.contains("reorder") || lower.contains("မှာယူရန်") ||
            lower.contains("ပျက်စီး") || lower.contains("ပြန်သွင်း")
        ) {
            return false
        }

        val hasSalesIntent = lower.contains("အရောင်း") ||
            lower.contains("ရောင်း") ||
            lower.contains("sales") ||
            lower.contains("sale") ||
            lower.contains("report") ||
            lower.contains("စာရင်း") ||
            lower.contains("အစီရင်ခံစာ") ||
            lower.contains("revenue") ||
            lower.contains("ဝင်ငွေ")

        val hasMonthlyIntent = lower.contains("လစဉ်") ||
            lower.contains("လအလိုက်") ||
            lower.contains("monthly") ||
            lower.contains("ဒီလ") ||
            lower.contains("ယခုလ") ||
            lower.contains("ပြီးခဲ့တဲ့လ") ||
            lower.contains("အရင်လ") ||
            lower.contains("this month") ||
            lower.contains("last month") ||
            Regex("\\b20[0-9]{2}-[01][0-9]\\b").containsMatchIn(lower) ||
            Regex("(?:^|\\s)(1[0-2]|[1-9])\\s*လပိုင်း").containsMatchIn(lower) ||
            MONTH_NAME_MAP.keys.any { Regex("\\b$it\\b").containsMatchIn(lower) }

        val hasGroupCue = lower.contains("group") ||
            lower.contains("အုပ်စု") ||
            lower.contains("အမျိုးအစား") ||
            lower.contains("category")

        if (hasMonthlyIntent && (hasSalesIntent || hasGroupCue)) return true
        if (hasSalesIntent && hasGroupCue) return true

        // Also trigger if the query combines sales intent with a known group/category/synonym/SKU prefix
        if (hasSalesIntent && !lower.contains("ဒီနေ့") && !lower.contains("ယနေ့") && !lower.contains("today")) {
            val analyticsProducts = dbContext.allProductsForAnalytics.ifEmpty { dbContext.products }
            val resolution = resolveGroupMatch(
                prompt = prompt,
                products = analyticsProducts,
                categories = dbContext.categories,
                soldRecords = emptyList(),
                allowArbitraryKeyword = false,
            )
            if (resolution != null && !resolution.isAllGroupsOverview) {
                return true
            }
        }

        return false
    }

    /**
     * Generates a Burmese Markdown group & monthly sales report for the user query.
     * Returns null only if the query cannot be interpreted as a group/monthly sales report.
     */
    fun buildOfflineReport(
        prompt: String,
        dbContext: PosDatabaseContext,
        nowMillis: Long = System.currentTimeMillis(),
    ): String? {
        val analyticsProducts = dbContext.allProductsForAnalytics.ifEmpty { dbContext.products }
        val records = buildSoldRecords(
            sales = dbContext.sales,
            saleItems = dbContext.saleItems,
            products = analyticsProducts,
        )
        val monthFilter = parseMonthFilter(prompt, nowMillis)
        val resolution = resolveGroupMatch(
            prompt = prompt,
            products = analyticsProducts,
            categories = dbContext.categories,
            soldRecords = records,
        ) ?: GroupMatchResolution(
            displayTitle = "Group အားလုံး (All Groups)",
            isAllGroupsOverview = true,
            matcher = { true },
        )

        val validSales = dbContext.sales.filter {
            it.status != SaleStatus.VOIDED && it.status != SaleStatus.REFUNDED
        }

        // Edge case: store has sales headers, but no itemized saleItems snapshot passed
        if (records.isEmpty()) {
            return formatFallbackSalesOnlyReport(
                validSales = validSales,
                resolution = resolution,
                monthFilter = monthFilter,
                storeName = dbContext.storeProfile.storeName,
            )
        }

        val groupRecords = records.filter(resolution.matcher)
        val filteredRecords = applyMonthFilter(groupRecords, monthFilter)

        if (resolution.isAllGroupsOverview) {
            return formatAllGroupsMonthlyReport(
                records = filteredRecords,
                monthFilter = monthFilter,
                storeName = dbContext.storeProfile.storeName,
            )
        }

        val periodLabel = formatMonthFilterLabel(monthFilter)
        if (filteredRecords.isEmpty()) {
            val availableGroups = discoverAvailableGroups(analyticsProducts, dbContext.categories)
                .take(8)
                .joinToString(", ")
                .ifBlank { "မရှိသေးပါ" }
            return buildString {
                appendLine("📊 **${resolution.displayTitle} — $periodLabel အရောင်းစာရင်း**")
                appendLine()
                if (groupRecords.isEmpty()) {
                    appendLine("• '${resolution.displayTitle}' အတွက် အရောင်းမှတ်တမ်း မရှိသေးပါ (သို့မဟုတ် ပစ္စည်း Group/Category အမည်နှင့် ကိုက်ညီသော အရောင်းမရှိသေးပါ)။")
                } else {
                    appendLine("• $periodLabel အတွင်း '${resolution.displayTitle}' အရောင်းမှတ်တမ်း မရှိပါ။")
                    val latestMonth = groupRecords.maxOfOrNull { it.yearMonth }
                    if (latestMonth != null) {
                        appendLine("• နောက်ဆုံး အရောင်းရှိခဲ့သော လ: **$latestMonth**")
                    }
                }
                appendLine()
                appendLine("💡 **စနစ်ထဲရှိ Category / Group များ:** $availableGroups")
            }.trim()
        }

        val monthlyBuckets = filteredRecords
            .groupBy { it.yearMonth }
            .entries
            .sortedByDescending { it.key }
            .map { (ym, list) ->
                val units = list.map { it.unitName }.distinct()
                MonthlyGroupBucket(
                    yearMonth = ym,
                    orderCount = list.map { it.sale.saleId }.distinct().size,
                    totalQty = list.sumOf { it.netQty },
                    primaryUnit = if (units.size == 1) units.first() else "ခု",
                    totalRevenueMinor = list.sumOf { it.netRevenueMinor },
                    totalCostMinor = list.sumOf { it.estimatedCostMinor },
                )
            }

        val totalOrders = filteredRecords.map { it.sale.saleId }.distinct().size
        val totalQty = filteredRecords.sumOf { it.netQty }
        val distinctUnits = filteredRecords.map { it.unitName }.distinct()
        val unitSuffix = if (distinctUnits.size == 1) distinctUnits.first() else "ခု"
        val totalRevenue = filteredRecords.sumOf { it.netRevenueMinor }
        val totalCost = filteredRecords.sumOf { it.estimatedCostMinor }
        val totalProfit = totalRevenue - totalCost

        val topProducts = filteredRecords
            .groupBy { it.product?.productId ?: it.item.productId }
            .values
            .map { list ->
                val sample = list.first()
                ProductSalesRollup(
                    productKey = sample.sku.ifBlank { sample.productName },
                    productName = sample.productName,
                    sku = sample.sku,
                    category = sample.categoryLabel,
                    totalQty = list.sumOf { it.netQty },
                    unitName = sample.unitName,
                    totalRevenueMinor = list.sumOf { it.netRevenueMinor },
                )
            }
            .sortedByDescending { it.totalRevenueMinor }

        return buildString {
            appendLine("📊 **${dbContext.storeProfile.storeName} • ${resolution.displayTitle} အရောင်းစာရင်း ($periodLabel)**")
            appendLine()
            appendLine("🧾 **စုစုပေါင်း အကျဉ်းချုပ်:**")
            appendLine("• အော်ဒါအရေအတွက်: **$totalOrders ခု**")
            appendLine("• ရောင်းချပြီး အရေအတွက်: **${formatQty(totalQty)} $unitSuffix**")
            appendLine("• စုစုပေါင်း အရောင်းရငွေ: **${"%,d".format(totalRevenue)} Ks**")
            if (totalCost > 0L) {
                appendLine("• ခန့်မှန်း အသားတင်အမြတ်: **${"%,d".format(totalProfit)} Ks**")
            }
            appendLine()
            appendLine("📅 **လစဉ် အရောင်းခွဲခြမ်းစိတ်ဖြာမှု (Monthly Breakdown):**")
            monthlyBuckets.take(12).forEach { bucket ->
                val profitPart = if (bucket.totalCostMinor > 0L) {
                    " | အမြတ် ~${"%,d".format(bucket.estimatedProfitMinor)} Ks"
                } else ""
                appendLine(
                    "• **${formatYearMonthBurmese(bucket.yearMonth)}** (${bucket.yearMonth}): " +
                        "${bucket.orderCount} ခု | ${formatQty(bucket.totalQty)} ${bucket.primaryUnit} | " +
                        "**${"%,d".format(bucket.totalRevenueMinor)} Ks**$profitPart"
                )
            }
            if (monthlyBuckets.size > 12) {
                appendLine("• နှင့် အစောပိုင်း ${monthlyBuckets.size - 12} လ...")
            }
            appendLine()
            appendLine("🏷️ **${resolution.displayTitle} ထဲမှ ရောင်းအားအကောင်းဆုံး ပစ္စည်းများ:**")
            topProducts.take(8).forEachIndexed { idx, p ->
                val skuText = if (p.sku.isNotBlank()) " [${p.sku}]" else ""
                appendLine("${idx + 1}။ ${p.productName}$skuText — ${formatQty(p.totalQty)} ${p.unitName} (**${"%,d".format(p.totalRevenueMinor)} Ks**)")
            }
            if (topProducts.size > 8) {
                appendLine("• နှင့် အခြားပစ္စည်း ${topProducts.size - 8} မျိုး...")
            }
        }.trim()
    }

    /**
     * Compact monthly & group summary injected into Gemini Cloud system prompt
     * so online Gemini AI answers monthly / group sales queries accurately.
     */
    fun buildPromptMonthlyGroupSummary(dbContext: PosDatabaseContext): String {
        val analyticsProducts = dbContext.allProductsForAnalytics.ifEmpty { dbContext.products }
        val records = buildSoldRecords(
            sales = dbContext.sales,
            saleItems = dbContext.saleItems,
            products = analyticsProducts,
        )
        if (records.isEmpty()) {
            val validSales = dbContext.sales.filter {
                it.status != SaleStatus.VOIDED && it.status != SaleStatus.REFUNDED
            }
            if (validSales.isEmpty()) return "No completed sales recorded yet."
            val byMonth = validSales.groupBy { extractYearMonth(it) }
                .entries.sortedByDescending { it.key }.take(6)
            return byMonth.joinToString("\n") { (ym, list) ->
                "- $ym: ${list.size} orders, ${"%,d".format(list.sumOf { it.totalMinor })} Ks"
            }
        }

        val monthlyStoreLines = records
            .groupBy { it.yearMonth }
            .entries
            .sortedByDescending { it.key }
            .take(6)
            .joinToString("\n") { (ym, monthList) ->
                val monthRev = monthList.sumOf { it.netRevenueMinor }
                val monthOrders = monthList.map { it.sale.saleId }.distinct().size
                val catBreakdown = monthList
                    .groupBy { it.categoryLabel }
                    .entries
                    .sortedByDescending { it.value.sumOf { r -> r.netRevenueMinor } }
                    .take(6)
                    .joinToString("; ") { (cat, catList) ->
                        val qty = formatQty(catList.sumOf { it.netQty })
                        val rev = "%,d".format(catList.sumOf { it.netRevenueMinor })
                        "$cat: $qty qty ($rev Ks)"
                    }
                "- $ym: $monthOrders orders, ${"%,d".format(monthRev)} Ks [$catBreakdown]"
            }

        val categoryLifetimeLines = records
            .groupBy { it.categoryLabel }
            .entries
            .sortedByDescending { it.value.sumOf { r -> r.netRevenueMinor } }
            .take(12)
            .joinToString("\n") { (cat, list) ->
                val orders = list.map { it.sale.saleId }.distinct().size
                val qty = formatQty(list.sumOf { it.netQty })
                val rev = "%,d".format(list.sumOf { it.netRevenueMinor })
                "- $cat: $orders orders, $qty qty, $rev Ks"
            }

        return """
            Monthly Sales by Group/Category (Last 6 Months):
            $monthlyStoreLines

            Group/Category Lifetime Sales Totals:
            $categoryLifetimeLines
        """.trimIndent()
    }

    internal fun resolveGroupMatch(
        prompt: String,
        products: List<ProductEntity>,
        categories: List<String>,
        soldRecords: List<SoldLineRecord>,
        allowArbitraryKeyword: Boolean = true,
    ): GroupMatchResolution? {
        val normalized = AiPosEngine.normalizeDigits(prompt).trim()
        val lower = normalized.lowercase().replace("စျ", "ဈ")

        if (lower.contains("group အားလုံး") || lower.contains("all groups") ||
            lower.contains("group အလိုက်") || lower.contains("category အလိုက်")
        ) {
            return GroupMatchResolution(
                displayTitle = "Group အားလုံး (All Groups)",
                isAllGroupsOverview = true,
                matcher = { true },
            )
        }

        // 1. Direct match against existing ProductEntity categories (longest match first)
        val allCats = (categories + products.map { it.category } + soldRecords.map { it.categoryLabel })
            .map { it.trim() }
            .filter { it.isNotBlank() && it != "အထွေထွေ" }
            .distinctBy { it.lowercase() }
            .sortedByDescending { it.length }

        val matchedCategory = allCats.firstOrNull { cat ->
            val catLower = cat.lowercase()
            lower.contains(catLower) ||
                (catLower.removeSuffix("group").trim().length >= 3 &&
                    lower.contains(catLower.removeSuffix("group").trim()))
        }

        // Also check matching synonym cluster for bilingual coverage (e.g. "cement" + "ဘိလပ်မြေ")
        val matchedCluster = findMatchingSynonymCluster(lower)

        if (matchedCategory != null || matchedCluster != null) {
            val displayTitle = matchedCategory ?: matchedCluster!!.canonicalLabel
            val catLower = matchedCategory?.lowercase()
            val catRoot = catLower?.removeSuffix("group")?.trim()
            val clusterAliases = matchedCluster?.aliases.orEmpty()
            val matchRoofing = matchedCluster?.matchRoofingFlag == true

            return GroupMatchResolution(
                displayTitle = displayTitle,
                isAllGroupsOverview = false,
                matcher = { rec ->
                    val recCatLower = rec.categoryLabel.lowercase()
                    val recNameLower = rec.productName.lowercase()
                    val recSkuLower = rec.sku.lowercase()

                    val byCategory = catLower != null && (
                        recCatLower == catLower ||
                            recCatLower.contains(catLower) ||
                            (catRoot != null && catRoot.length >= 2 && (
                                recCatLower.contains(catRoot) ||
                                    recNameLower.contains(catRoot) ||
                                    recSkuLower.startsWith(catRoot)
                                ))
                        )
                    val byRoofingFlag = matchRoofing && rec.product?.isRoofingSheet == true
                    val bySynonym = clusterAliases.any { alias ->
                        recCatLower.contains(alias) ||
                            recNameLower.contains(alias) ||
                            recSkuLower.startsWith(alias) ||
                            (alias.length >= 3 && recSkuLower.contains(alias))
                    }
                    byCategory || byRoofingFlag || bySynonym
                },
            )
        }

        // 2. Match by SKU Prefix present in products (e.g., "sup", "cem", "nl")
        val skuPrefixes = AiPosEngine.detectSkuPrefixes(products)
            .sortedByDescending { it.first.length }
        val matchedPrefix = skuPrefixes.firstOrNull { (prefix, _) ->
            val pLower = prefix.lowercase()
            Regex("\\b${Regex.escape(pLower)}\\b").containsMatchIn(lower)
        }?.first
        if (matchedPrefix != null) {
            return GroupMatchResolution(
                displayTitle = "SKU '$matchedPrefix*' Group",
                isAllGroupsOverview = false,
                matcher = { rec ->
                    rec.sku.startsWith(matchedPrefix, ignoreCase = true) ||
                        rec.categoryLabel.contains(matchedPrefix, ignoreCase = true) ||
                        rec.productName.contains(matchedPrefix, ignoreCase = true)
                },
            )
        }

        // 3. Extract custom group/keyword token after stripping noise tokens
        val extractedKeyword = extractCustomGroupKeyword(normalized)
        if (extractedKeyword != null) {
            val matchesCatalogOrSales = products.any { p ->
                p.category.contains(extractedKeyword, ignoreCase = true) ||
                    p.name.contains(extractedKeyword, ignoreCase = true) ||
                    p.sku.contains(extractedKeyword, ignoreCase = true)
            } || soldRecords.any { rec ->
                rec.categoryLabel.contains(extractedKeyword, ignoreCase = true) ||
                    rec.productName.contains(extractedKeyword, ignoreCase = true) ||
                    rec.sku.contains(extractedKeyword, ignoreCase = true)
            }
            if (allowArbitraryKeyword || matchesCatalogOrSales) {
                return GroupMatchResolution(
                    displayTitle = "$extractedKeyword Group",
                    isAllGroupsOverview = false,
                    matcher = { rec ->
                        rec.categoryLabel.contains(extractedKeyword, ignoreCase = true) ||
                            rec.productName.contains(extractedKeyword, ignoreCase = true) ||
                            rec.sku.startsWith(extractedKeyword, ignoreCase = true) ||
                            rec.sku.contains(extractedKeyword, ignoreCase = true)
                    },
                )
            }
        }

        // 4. Generic monthly sales without specific group -> show all-groups monthly summary
        val isExplicitAllSales = lower.contains("လစဉ်") || lower.contains("monthly") ||
            lower.contains("ဒီလ") || lower.contains("ပြီးခဲ့တဲ့လ") ||
            lower.contains("this month") || lower.contains("last month")
        return if (isExplicitAllSales) {
            GroupMatchResolution(
                displayTitle = "Group အားလုံး (All Groups)",
                isAllGroupsOverview = true,
                matcher = { true },
            )
        } else {
            null
        }
    }

    private fun findMatchingSynonymCluster(lowerPrompt: String): GroupSynonymCluster? {
        for (cluster in SYNONYM_CLUSTERS) {
            for (alias in cluster.aliases) {
                val matched = if (alias.all { it.isLetterOrDigit() && it.code < 128 }) {
                    Regex("\\b${Regex.escape(alias)}\\b").containsMatchIn(lowerPrompt)
                } else {
                    lowerPrompt.contains(alias)
                }
                if (matched) return cluster
            }
        }
        return null
    }

    private fun extractCustomGroupKeyword(normalizedPrompt: String): String? {
        val cleaned = normalizedPrompt
            .lowercase()
            .replace("စျ", "ဈ")
            .replace(Regex("[?,!.:;()\\[\\]{}\"']"), " ")
        val tokens = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        val meaningful = tokens.filter { token ->
            token !in NOISE_WORDS &&
                token.length >= 2 &&
                !token.all { it.isDigit() || it == '-' } &&
                token !in MONTH_NAME_MAP
        }
        if (meaningful.isEmpty()) return null
        return meaningful.firstOrNull { it.any { ch -> ch.isLetter() } }
    }

    internal fun buildSoldRecords(
        sales: List<SaleEntity>,
        saleItems: List<SaleItemEntity>,
        products: List<ProductEntity>,
    ): List<SoldLineRecord> {
        if (sales.isEmpty() || saleItems.isEmpty()) return emptyList()
        val saleById = sales.associateBy { it.saleId }
        val productById = products.associateBy { it.productId }

        val result = ArrayList<SoldLineRecord>(saleItems.size)
        for (item in saleItems) {
            val sale = saleById[item.saleId] ?: continue
            if (sale.status == SaleStatus.VOIDED || sale.status == SaleStatus.REFUNDED) continue

            val grossQty = item.effectiveQuantity()
            val returnedQty = item.effectiveReturnedQuantity()
            val netQty = (grossQty - returnedQty).coerceAtLeast(0.0)
            if (netQty <= 0.0) continue

            val netRevenueMinor = if (returnedQty <= 0.0 || grossQty <= 0.0) {
                item.lineTotalMinor
            } else {
                (item.lineTotalMinor * (netQty / grossQty)).roundToLong().coerceAtLeast(0L)
            }

            val product = productById[item.productId]
            val estimatedCost = ((product?.costPriceMinor ?: 0L) * netQty).roundToLong()
            val yearMonth = extractYearMonth(sale)
            val categoryLabel = product?.category?.trim()?.ifBlank { "အထွေထွေ" } ?: "အထွေထွေ"
            val sku = product?.sku?.trim().orEmpty()
            val productName = item.productNameSnapshot.ifBlank { product?.name ?: "Product #${item.productId}" }
            val unitName = item.unitName.ifBlank { product?.unitName ?: "ခု" }

            result.add(
                SoldLineRecord(
                    sale = sale,
                    item = item,
                    product = product,
                    yearMonth = yearMonth,
                    netQty = netQty,
                    netRevenueMinor = netRevenueMinor,
                    estimatedCostMinor = estimatedCost,
                    categoryLabel = categoryLabel,
                    sku = sku,
                    productName = productName,
                    unitName = unitName,
                )
            )
        }
        return result
    }

    internal fun parseMonthFilter(prompt: String, nowMillis: Long): MonthFilter {
        val lower = AiPosEngine.normalizeDigits(prompt).lowercase()
        val exactYm = Regex("\\b(20[0-9]{2})-([01][0-9])\\b").find(lower)
        if (exactYm != null) {
            val month = exactYm.groupValues[2].toIntOrNull()
            if (month != null && month in 1..12) {
                return MonthFilter.ExactYearMonth(exactYm.value)
            }
        }

        if (lower.contains("ဒီလ") || lower.contains("ယခုလ") || lower.contains("this month") || lower.contains("current month")) {
            val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            return MonthFilter.ExactYearMonth(
                "%04d-%02d".format(Locale.US, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
            )
        }

        if (lower.contains("ပြီးခဲ့တဲ့လ") || lower.contains("အရင်လ") || lower.contains("last month") || lower.contains("previous month")) {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                add(Calendar.MONTH, -1)
            }
            return MonthFilter.ExactYearMonth(
                "%04d-%02d".format(Locale.US, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
            )
        }

        val mmMonth = Regex("(?:^|\\s)(1[0-2]|[1-9])\\s*လပိုင်း").find(lower)
        if (mmMonth != null) {
            val m = mmMonth.groupValues[1].toIntOrNull()
            if (m != null && m in 1..12) {
                return MonthFilter.MonthNumberOnly(m)
            }
        }

        for ((name, m) in MONTH_NAME_MAP) {
            if (Regex("\\b$name\\b").containsMatchIn(lower)) {
                return MonthFilter.MonthNumberOnly(m)
            }
        }

        return MonthFilter.AllMonths
    }

    private fun applyMonthFilter(
        records: List<SoldLineRecord>,
        filter: MonthFilter,
    ): List<SoldLineRecord> {
        return when (filter) {
            MonthFilter.AllMonths -> records
            is MonthFilter.ExactYearMonth -> records.filter { it.yearMonth == filter.yearMonth }
            is MonthFilter.MonthNumberOnly -> {
                val suffix = "-%02d".format(Locale.US, filter.month1To12)
                val matched = records.filter { it.yearMonth.endsWith(suffix) }
                val latestYearPrefix = matched.maxOfOrNull { it.yearMonth.take(4) }
                if (latestYearPrefix != null) {
                    matched.filter { it.yearMonth.startsWith(latestYearPrefix) }
                } else {
                    matched
                }
            }
        }
    }

    private fun formatAllGroupsMonthlyReport(
        records: List<SoldLineRecord>,
        monthFilter: MonthFilter,
        storeName: String,
    ): String {
        val periodLabel = formatMonthFilterLabel(monthFilter)
        if (records.isEmpty()) {
            return "📊 **$storeName — Group အလိုက် အရောင်းစာရင်း ($periodLabel):**\n• မှတ်တမ်းတင်ထားသော အရောင်းစာရင်း မရှိသေးပါ။"
        }

        val totalRevenue = records.sumOf { it.netRevenueMinor }
        val totalOrders = records.map { it.sale.saleId }.distinct().size
        val byGroup = records.groupBy { it.categoryLabel }
            .entries
            .sortedByDescending { it.value.sumOf { r -> r.netRevenueMinor } }

        val byMonth = records.groupBy { it.yearMonth }
            .entries
            .sortedByDescending { it.key }
            .take(6)

        return buildString {
            appendLine("📊 **$storeName • Group အလိုက် လစဉ်အရောင်းစာရင်း ($periodLabel)**")
            appendLine("• စုစုပေါင်း အော်ဒါ: **$totalOrders ခု** | စုစုပေါင်း ရောင်းရငွေ: **${"%,d".format(totalRevenue)} Ks**")
            appendLine()
            appendLine("🏷️ **Group / Category အလိုက် အရောင်းစုစုပေါင်း:**")
            byGroup.forEachIndexed { idx, (groupName, list) ->
                val rev = list.sumOf { it.netRevenueMinor }
                val qty = formatQty(list.sumOf { it.netQty })
                val units = list.map { it.unitName }.distinct()
                val unit = if (units.size == 1) units.first() else "ခု"
                appendLine("${idx + 1}။ **$groupName** — $qty $unit | **${"%,d".format(rev)} Ks**")
            }
            appendLine()
            appendLine("📅 **လစဉ် Group ခွဲခြမ်းစိတ်ဖြာမှု:**")
            byMonth.forEach { (ym, monthList) ->
                val monthRev = monthList.sumOf { it.netRevenueMinor }
                appendLine("• **${formatYearMonthBurmese(ym)} ($ym)** — စုစုပေါင်း **${"%,d".format(monthRev)} Ks**")
                monthList.groupBy { it.categoryLabel }
                    .entries
                    .sortedByDescending { it.value.sumOf { r -> r.netRevenueMinor } }
                    .take(5)
                    .forEach { (cat, catList) ->
                        val catRev = catList.sumOf { it.netRevenueMinor }
                        val catQty = formatQty(catList.sumOf { it.netQty })
                        appendLine("   - $cat: $catQty ခု (${"%,d".format(catRev)} Ks)")
                    }
            }
        }.trim()
    }

    private fun formatFallbackSalesOnlyReport(
        validSales: List<SaleEntity>,
        resolution: GroupMatchResolution,
        monthFilter: MonthFilter,
        storeName: String,
    ): String {
        if (validSales.isEmpty()) {
            return "📊 **$storeName — ${resolution.displayTitle} အရောင်းစာရင်း:**\n• ပြီးစီးထားသော အရောင်းမှတ်တမ်း မရှိသေးပါ။"
        }
        val filteredSales = when (monthFilter) {
            MonthFilter.AllMonths -> validSales
            is MonthFilter.ExactYearMonth -> validSales.filter { extractYearMonth(it) == monthFilter.yearMonth }
            is MonthFilter.MonthNumberOnly -> {
                val suffix = "-%02d".format(Locale.US, monthFilter.month1To12)
                validSales.filter { extractYearMonth(it).endsWith(suffix) }
            }
        }
        val monthlyLines = filteredSales
            .groupBy { extractYearMonth(it) }
            .entries
            .sortedByDescending { it.key }
            .take(12)
            .joinToString("\n") { (ym, list) ->
                "• **${formatYearMonthBurmese(ym)} ($ym)**: ${list.size} ခု — **${"%,d".format(list.sumOf { it.totalMinor })} Ks**"
            }
        return buildString {
            appendLine("📊 **$storeName • လစဉ် အရောင်းစာရင်း (${formatMonthFilterLabel(monthFilter)})**")
            appendLine()
            if (!resolution.isAllGroupsOverview) {
                appendLine("ℹ️ '${resolution.displayTitle}' အတွက် ပစ္စည်းတစ်ခုချင်းစီ (Sale Items) မှတ်တမ်း မတွေ့ရှိသေးပါသဖြင့် ဆိုင်တစ်ခုလုံး၏ လစဉ်အရောင်းကို ဖော်ပြပေးထားပါသည်-")
                appendLine()
            }
            appendLine(monthlyLines.ifBlank { "• ကိုက်ညီသော လစဉ်အရောင်း မရှိပါ။" })
        }.trim()
    }

    private fun extractYearMonth(sale: SaleEntity): String {
        val bd = sale.businessDate.trim()
        if (bd.length >= 7 && bd[4] == '-') {
            return bd.take(7)
        }
        return SimpleDateFormat("yyyy-MM", Locale.US).format(Date(sale.createdAtEpochMs))
    }

    private fun formatMonthFilterLabel(filter: MonthFilter): String = when (filter) {
        MonthFilter.AllMonths -> "လစဉ်စာရင်း"
        is MonthFilter.ExactYearMonth -> formatYearMonthBurmese(filter.yearMonth)
        is MonthFilter.MonthNumberOnly -> "${filter.month1To12} လပိုင်း"
    }

    private fun formatYearMonthBurmese(ym: String): String {
        val parts = ym.split("-")
        if (parts.size != 2) return ym
        val year = parts[0]
        val monthNum = parts[1].toIntOrNull() ?: return ym
        return "$year ခုနှစ် ${monthNum} လပိုင်း"
    }

    private fun formatQty(qty: Double): String {
        val roundedLong = qty.toLong()
        return if (kotlin.math.abs(qty - roundedLong.toDouble()) < 0.001) {
            "%,d".format(roundedLong)
        } else {
            String.format(Locale.US, "%.2f", qty).trimEnd('0').trimEnd('.')
        }
    }
}
