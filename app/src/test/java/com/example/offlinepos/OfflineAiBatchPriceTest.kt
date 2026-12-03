package com.example.offlinepos

import com.example.offlinepos.ai.AiActionType
import com.example.offlinepos.ai.AiPosEngine
import com.example.offlinepos.ai.BatchFilterMode
import com.example.offlinepos.data.local.ProductEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAiBatchPriceTest {

    private val sampleProducts = listOf(
        ProductEntity(
            productId = 1L,
            name = "သွပ်ပြား ၆ ပေ (Super)",
            sku = "sup-6",
            barcode = null,
            costPriceMinor = 2000L,
            sellPriceMinor = 2400L,
            stockQuantity = 100L,
            category = "သွပ်ပြား",
            isRoofingSheet = true,
            isActive = true,
            updatedAtEpochMs = 1000L,
        ),
        ProductEntity(
            productId = 2L,
            name = "သွပ်ပြား ၇ ပေ (Super)",
            sku = "sup-7",
            barcode = null,
            costPriceMinor = 2100L,
            sellPriceMinor = 2500L,
            stockQuantity = 80L,
            category = "သွပ်ပြား",
            isRoofingSheet = true,
            isActive = true,
            updatedAtEpochMs = 1000L,
        ),
        ProductEntity(
            productId = 3L,
            name = "PVC ပိုက် 4 လက်မ",
            sku = "PVC-004",
            barcode = null,
            costPriceMinor = 8000L,
            sellPriceMinor = 10000L,
            stockQuantity = 50L,
            category = "ပိုက်နှင့်ဆက်စပ်",
            isRoofingSheet = false,
            isActive = true,
            updatedAtEpochMs = 1000L,
        ),
    )

    @Test
    fun normalizeMyanmarDigitsConvertsAllDigits() {
        assertEquals("sup 200 စျေးတက်ပါ", AiPosEngine.normalizeDigits("sup ၂၀၀ စျေးတက်ပါ"))
        assertEquals("0123456789", AiPosEngine.normalizeDigits("၀၁၂၃၄၅၆၇၈၉"))
    }

    @Test
    fun offlineAiParsesSupPrefixMyanmarDigitAmountIncrease() {
        val result = AiPosEngine.tryParseBatchPriceCommand(
            prompt = "sup ၂၀၀ စျေးတက်ပါ",
            products = sampleProducts,
            categories = listOf("သွပ်ပြား", "ပိုက်နှင့်ဆက်စပ်"),
        )
        assertNotNull(result)
        val actionType = result!!.second!!.type as AiActionType.BatchAdjustPriceByAmount
        assertEquals("sup", actionType.targetFilterValue)
        assertEquals(BatchFilterMode.SKU_PREFIX.name, actionType.filterMode)
        assertEquals(200L, actionType.amountDeltaMinor)
        assertEquals(2, actionType.matchedProductCount)
        assertEquals(listOf(1L, 2L), actionType.affectedProductIds)
    }

    @Test
    fun offlineAiParsesFullSentenceSkuRoofingPriceIncrease() {
        val result = AiPosEngine.tryParseBatchPriceCommand(
            prompt = "Sku နံပါတ် sup ဖြင့် စသည့် သွပ်များ ကို တစ်ပေ ၂၀၀ စျေးတက်ပေးပါ",
            products = sampleProducts,
            categories = listOf("သွပ်ပြား", "ပိုက်နှင့်ဆက်စပ်"),
        )
        assertNotNull(result)
        val actionType = result!!.second!!.type as AiActionType.BatchAdjustPriceByAmount
        assertEquals("sup", actionType.targetFilterValue)
        assertEquals(BatchFilterMode.SKU_PREFIX.name, actionType.filterMode)
        assertEquals(200L, actionType.amountDeltaMinor)
        assertEquals(2, actionType.matchedProductCount)
        assertTrue(actionType.sampleAdjustments.any { it.contains("2,600 Ks") })
    }

    @Test
    fun offlineAiParsesSkuAmountDecrease() {
        val result = AiPosEngine.tryParseBatchPriceCommand(
            prompt = "sup ၅၀၀ စျေးလျှော့ပါ",
            products = sampleProducts,
        )
        assertNotNull(result)
        val actionType = result!!.second!!.type as AiActionType.BatchAdjustPriceByAmount
        assertEquals("sup", actionType.targetFilterValue)
        assertEquals(-500L, actionType.amountDeltaMinor)
        assertEquals(2, actionType.matchedProductCount)
        assertTrue(actionType.sampleAdjustments.any { it.contains("1,900 Ks") })
    }

    @Test
    fun offlineAiParsesSkuPercentIncreaseAndDecrease() {
        val incResult = AiPosEngine.tryParseBatchPriceCommand(
            prompt = "sup 10% စျေးတက်ပါ",
            products = sampleProducts,
        )
        assertNotNull(incResult)
        val incType = incResult!!.second!!.type as AiActionType.BatchAdjustPriceByPercent
        assertEquals("sup", incType.targetKeywordOrCategory)
        assertEquals(BatchFilterMode.SKU_PREFIX.name, incType.filterMode)
        assertEquals(10.0, incType.percentIncrease, 0.001)
        assertEquals(2, incType.matchedProductCount)

        val decResult = AiPosEngine.tryParseBatchPriceCommand(
            prompt = "sup 5% စျေးလျှော့ပါ",
            products = sampleProducts,
        )
        assertNotNull(decResult)
        val decType = decResult!!.second!!.type as AiActionType.BatchAdjustPriceByPercent
        assertEquals(-5.0, decType.percentIncrease, 0.001)
        assertEquals(2, decType.matchedProductCount)
    }

    @Test
    fun detectSkuPrefixesGroupsCaseInsensitively() {
        val prefixes = AiPosEngine.detectSkuPrefixes(sampleProducts)
        assertTrue(prefixes.isNotEmpty())
        assertEquals("sup", prefixes.first().first)
        assertEquals(2, prefixes.first().second)
    }
}
