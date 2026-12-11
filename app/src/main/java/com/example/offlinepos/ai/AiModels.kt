package com.example.offlinepos.ai

import com.example.offlinepos.data.local.CustomerEntity
import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.PurchaseEntity
import com.example.offlinepos.data.local.ReturnTransactionEntity
import com.example.offlinepos.data.local.SaleEntity
import com.example.offlinepos.data.local.SaleItemEntity
import com.example.offlinepos.data.local.SupplierEntity
import com.example.offlinepos.ui.StoreProfile

enum class MessageSender {
    USER, AI
}

sealed class AiActionType {
    data class AddProduct(
        val name: String,
        val sku: String,
        val category: String,
        val sellPriceMinor: Long,
        val costPriceMinor: Long,
        val stockQuantity: Long,
        val barcode: String? = null,
    ) : AiActionType()

    data class UpdatePrice(
        val productId: Long,
        val productName: String,
        val newSellPriceMinor: Long,
    ) : AiActionType()

    data class UpdateSku(
        val productId: Long,
        val productName: String,
        val oldSku: String,
        val newSku: String,
    ) : AiActionType()

    data class UpdateBarcode(
        val productId: Long,
        val productName: String,
        val oldBarcode: String?,
        val newBarcode: String,
    ) : AiActionType()

    data class ReplaceProductCode(
        val productId: Long,
        val productName: String,
        val oldCode: String,
        val newCode: String,
        val isBarcode: Boolean = false,
    ) : AiActionType()

    data class BatchReplaceCodePrefix(
        val oldPrefix: String,
        val newPrefix: String,
    ) : AiActionType()

    data class AdjustStock(
        val productId: Long,
        val productName: String,
        val adjustment: Long,
    ) : AiActionType()

    data class SetTaxRate(
        val newTaxPercent: Double,
    ) : AiActionType()

    data class UpdateStoreProfile(
        val storeName: String? = null,
        val address: String? = null,
        val phone: String? = null,
    ) : AiActionType()

    data class BatchReplaceCategory(
        val oldCategory: String,
        val newCategory: String,
    ) : AiActionType()

    data class AddPromoCode(
        val code: String,
        val discountPercent: Double = 0.0,
        val discountFlatMinor: Long = 0L,
        val description: String = "",
    ) : AiActionType()

    data class ReplacePromoCode(
        val oldCode: String,
        val newCode: String,
        val discountPercent: Double = 0.0,
        val description: String = "",
    ) : AiActionType()

    data class ExecuteDynamicCode(
        val codeLanguage: String, // "SQL" or "SCRIPT"
        val codeScript: String,
        val explanation: String,
    ) : AiActionType()

    data class ApplyCartDiscountByCode(
        val promoCode: String,
        val discountPercent: Double,
    ) : AiActionType()

    data class BatchAdjustPriceByPercent(
        val targetKeywordOrCategory: String,
        val percentIncrease: Double,
        val matchedProductCount: Int,
        val affectedProductIds: List<Long> = emptyList(),
        val sampleAdjustments: List<String> = emptyList(),
        val filterMode: String = "KEYWORD",
    ) : AiActionType()

    data class BatchAdjustPriceByAmount(
        val targetFilterValue: String,
        val filterMode: String = "SKU_PREFIX",
        val amountDeltaMinor: Long,
        val matchedProductCount: Int,
        val affectedProductIds: List<Long> = emptyList(),
        val sampleAdjustments: List<String> = emptyList(),
    ) : AiActionType()
}

enum class BatchFilterMode(val labelMm: String) {
    SKU_PREFIX("SKU ရှေ့စာလုံး"),
    CATEGORY("အမျိုးအစား"),
    KEYWORD("အမည်/စကားလုံး"),
    ALL("ပစ္စည်းအားလုံး"),
}

data class AiAction(
    val id: String,
    val summary: String,
    val type: AiActionType,
    var isExecuted: Boolean = false,
    val privilegeLevel: String = "AI_SUPERUSER",
)

data class AiChatMessage(
    val id: String,
    val sender: MessageSender,
    val text: String,
    val timestampMs: Long,
    val action: AiAction? = null,
)

data class PosDatabaseContext(
    val products: List<ProductEntity>,
    val sales: List<SaleEntity>,
    val customers: List<CustomerEntity> = emptyList(),
    val categories: List<String> = emptyList(),
    val storeProfile: StoreProfile,
    val totalRevenue: Long = 0L,
    val todayRevenue: Long = 0L,
    val todaySalesCount: Int = 0,
    val lowStockCount: Int = 0,
    val lowStockProducts: List<ProductEntity> = emptyList(),
    val debtors: List<CustomerEntity> = emptyList(),
    val totalDebtAmount: Long = 0L,
    val purchases: List<PurchaseEntity> = emptyList(),
    val returnTransactions: List<ReturnTransactionEntity> = emptyList(),
    val saleItems: List<SaleItemEntity> = emptyList(),
    val suppliers: List<SupplierEntity> = emptyList(),
    val biMonthlyReport: BusinessIntelligenceEngine.BiMonthlyReport? = null,
    val seasonalPredictions: List<BusinessIntelligenceEngine.MonthlySeasonalInsight>? = null,
    val allProductsForAnalytics: List<ProductEntity> = products,
)
