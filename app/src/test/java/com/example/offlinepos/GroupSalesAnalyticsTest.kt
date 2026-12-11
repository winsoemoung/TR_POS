package com.example.offlinepos

import com.example.offlinepos.ai.GroupSalesAnalytics
import com.example.offlinepos.ai.PosDatabaseContext
import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.SaleEntity
import com.example.offlinepos.data.local.SaleItemEntity
import com.example.offlinepos.data.local.SaleStatus
import com.example.offlinepos.ui.StoreProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupSalesAnalyticsTest {

    private val products = listOf(
        ProductEntity(
            productId = 1L,
            name = "Crown Cement 50kg",
            sku = "CEM-001",
            barcode = null,
            costPriceMinor = 11000L,
            sellPriceMinor = 13500L,
            stockQuantity = 100L,
            category = "cement group",
            isRoofingSheet = false,
            isActive = true,
            updatedAtEpochMs = 1000L,
            unitName = "အိတ်",
        ),
        ProductEntity(
            productId = 2L,
            name = "ဘိလပ်မြေ ဆင်တံဆိပ်",
            sku = "CEM-002",
            barcode = null,
            costPriceMinor = 12000L,
            sellPriceMinor = 14500L,
            stockQuantity = 50L,
            category = "ဘိလပ်မြေ",
            isRoofingSheet = false,
            isActive = false, // archived historical item
            updatedAtEpochMs = 1000L,
            unitName = "အိတ်",
        ),
        ProductEntity(
            productId = 3L,
            name = "သွပ်ပြား ၆ ပေ",
            sku = "sup-6",
            barcode = null,
            costPriceMinor = 2000L,
            sellPriceMinor = 2500L,
            stockQuantity = 80L,
            category = "သွပ်ပြား",
            isRoofingSheet = true,
            isActive = true,
            updatedAtEpochMs = 1000L,
            unitName = "ချပ်",
        ),
        ProductEntity(
            productId = 4L,
            name = "Nail 2 inch",
            sku = "NL-002",
            barcode = null,
            costPriceMinor = 3000L,
            sellPriceMinor = 4000L,
            stockQuantity = 40L,
            category = "nail group",
            isRoofingSheet = false,
            isActive = true,
            updatedAtEpochMs = 1000L,
            unitName = "ပိဿာ",
        ),
    )

    private val sales = listOf(
        // 2026-10 completed cement + nail
        SaleEntity(
            saleId = "S1",
            businessDate = "2026-10-12",
            subtotalMinor = 175000L,
            discountMinor = 0L,
            taxMinor = 0L,
            totalMinor = 175000L,
            status = SaleStatus.COMPLETED,
            cashierId = "Admin",
            deviceId = "DEV1",
            createdAtEpochMs = 1791763200000L,
        ),
        // 2026-11 completed cement (archived item) + roofing sheet
        SaleEntity(
            saleId = "S2",
            businessDate = "2026-11-20",
            subtotalMinor = 195000L,
            discountMinor = 0L,
            taxMinor = 0L,
            totalMinor = 195000L,
            status = SaleStatus.COMPLETED,
            cashierId = "Admin",
            deviceId = "DEV1",
            createdAtEpochMs = 1795132800000L,
        ),
        // 2026-12 partially refunded roofing sheet (2 returned out of 10)
        SaleEntity(
            saleId = "S3",
            businessDate = "2026-12-05",
            subtotalMinor = 25000L,
            discountMinor = 0L,
            taxMinor = 0L,
            totalMinor = 20000L,
            status = SaleStatus.PARTIALLY_REFUNDED,
            cashierId = "Admin",
            deviceId = "DEV1",
            createdAtEpochMs = 1796428800000L,
        ),
        // Voided cement sale that MUST be excluded
        SaleEntity(
            saleId = "S4",
            businessDate = "2026-12-06",
            subtotalMinor = 135000L,
            discountMinor = 0L,
            taxMinor = 0L,
            totalMinor = 135000L,
            status = SaleStatus.VOIDED,
            cashierId = "Admin",
            deviceId = "DEV1",
            createdAtEpochMs = 1796515200000L,
        ),
    )

    private val saleItems = listOf(
        SaleItemEntity(
            lineId = 1L,
            saleId = "S1",
            productId = 1L,
            productNameSnapshot = "Crown Cement 50kg",
            unitPriceMinor = 13500L,
            quantity = 10L,
            lineDiscountMinor = 0L,
            lineTaxMinor = 0L,
            lineTotalMinor = 135000L,
            unitName = "အိတ်",
        ),
        SaleItemEntity(
            lineId = 2L,
            saleId = "S1",
            productId = 4L,
            productNameSnapshot = "Nail 2 inch",
            unitPriceMinor = 4000L,
            quantity = 10L,
            lineDiscountMinor = 0L,
            lineTaxMinor = 0L,
            lineTotalMinor = 40000L,
            unitName = "ပိဿာ",
        ),
        SaleItemEntity(
            lineId = 3L,
            saleId = "S2",
            productId = 2L,
            productNameSnapshot = "ဘိလပ်မြေ ဆင်တံဆိပ်",
            unitPriceMinor = 14500L,
            quantity = 10L,
            lineDiscountMinor = 0L,
            lineTaxMinor = 0L,
            lineTotalMinor = 145000L,
            unitName = "အိတ်",
        ),
        SaleItemEntity(
            lineId = 4L,
            saleId = "S2",
            productId = 3L,
            productNameSnapshot = "သွပ်ပြား ၆ ပေ",
            unitPriceMinor = 2500L,
            quantity = 20L,
            lineDiscountMinor = 0L,
            lineTaxMinor = 0L,
            lineTotalMinor = 50000L,
            unitName = "ချပ်",
        ),
        SaleItemEntity(
            lineId = 5L,
            saleId = "S3",
            productId = 3L,
            productNameSnapshot = "သွပ်ပြား ၆ ပေ",
            unitPriceMinor = 2500L,
            quantity = 10L,
            lineDiscountMinor = 0L,
            lineTaxMinor = 0L,
            lineTotalMinor = 25000L,
            unitName = "ချပ်",
            returnedQuantity = 2L,
        ),
        SaleItemEntity(
            lineId = 6L,
            saleId = "S4",
            productId = 1L,
            productNameSnapshot = "Crown Cement 50kg",
            unitPriceMinor = 13500L,
            quantity = 10L,
            lineDiscountMinor = 0L,
            lineTaxMinor = 0L,
            lineTotalMinor = 135000L,
            unitName = "အိတ်",
        ),
    )

    private val dbContext = PosDatabaseContext(
        products = products.filter { it.isActive },
        sales = sales,
        categories = listOf("cement group", "သွပ်ပြား", "nail group"),
        storeProfile = StoreProfile(
            storeName = "Test Hardware Store",
            address = "Yangon",
            phone = "0912345678",
            headerNote = "",
            footerMessage = "Thank you",
            autoBackupSchedule = "Daily",
        ),
        saleItems = saleItems,
        allProductsForAnalytics = products,
    )

    @Test
    fun recognizesMonthlyCementGroupSalesQueryAndComputesAccurateMonthlyTotals() {
        val query = "လစဉ် cement group အရောင်း စာရင်းပြပါ"
        assertTrue(GroupSalesAnalytics.isGroupOrMonthlySalesQuery(query, dbContext))

        val report = GroupSalesAnalytics.buildOfflineReport(query, dbContext)
        assertNotNull(report)
        // Total cement net revenue = 135,000 (Oct) + 145,000 (Nov) = 280,000 Ks (voided S4 excluded)
        assertTrue(report!!.contains("280,000 Ks"))
        assertTrue(report.contains("2026-10"))
        assertTrue(report.contains("135,000 Ks"))
        assertTrue(report.contains("2026-11"))
        assertTrue(report.contains("145,000 Ks"))
        // Should NOT mix nail or roofing revenue into cement report
        assertFalse(report.contains("Nail 2 inch"))
    }

    @Test
    fun recognizesRoofingSheetQueryAndDeductsPartialReturns() {
        val query = "သွပ် အရောင်း စာရင်း ပြပါ"
        assertTrue(GroupSalesAnalytics.isGroupOrMonthlySalesQuery(query, dbContext))

        val report = GroupSalesAnalytics.buildOfflineReport(query, dbContext)
        assertNotNull(report)
        // Nov: 20 sheets = 50,000 Ks; Dec: 10 - 2 returned = 8 sheets = 20,000 Ks; Total = 28 sheets, 70,000 Ks
        assertTrue(report!!.contains("70,000 Ks"))
        assertTrue(report.contains("28 ချပ်"))
        assertTrue(report.contains("2026-12"))
        assertTrue(report.contains("20,000 Ks"))
    }

    @Test
    fun supportsNailGroupAndAllGroupsMonthlyOverview() {
        val nailQuery = "nail group အရောင်း စာရင်း"
        assertTrue(GroupSalesAnalytics.isGroupOrMonthlySalesQuery(nailQuery, dbContext))
        val nailReport = GroupSalesAnalytics.buildOfflineReport(nailQuery, dbContext)
        assertNotNull(nailReport)
        assertTrue(nailReport!!.contains("40,000 Ks"))
        assertTrue(nailReport.contains("Nail 2 inch"))

        val allGroupsQuery = "Group အလိုက် လစဉ် အရောင်း စာရင်းပြပါ"
        assertTrue(GroupSalesAnalytics.isGroupOrMonthlySalesQuery(allGroupsQuery, dbContext))
        val allReport = GroupSalesAnalytics.buildOfflineReport(allGroupsQuery, dbContext)
        assertNotNull(allReport)
        assertTrue(allReport!!.contains("390,000 Ks"))
    }

    @Test
    fun doesNotHijackGenericTotalSalesOrPriceUpdateQueries() {
        assertFalse(GroupSalesAnalytics.isGroupOrMonthlySalesQuery("စုစုပေါင်း အရောင်းရငွေ ဘယ်လောက်လဲ", dbContext))
        assertFalse(GroupSalesAnalytics.isGroupOrMonthlySalesQuery("sup ၂၀၀ စျေးတက်ပါ", dbContext))
        assertFalse(GroupSalesAnalytics.isGroupOrMonthlySalesQuery("cement 5% စျေးတက်ပါ", dbContext))
    }

    @Test
    fun buildsPromptMonthlyGroupSummaryForGeminiCloud() {
        val summary = GroupSalesAnalytics.buildPromptMonthlyGroupSummary(dbContext)
        assertTrue(summary.contains("2026-10"))
        assertTrue(summary.contains("2026-11"))
        assertTrue(summary.contains("cement group"))
        assertTrue(summary.contains("သွပ်ပြား"))
    }
}
