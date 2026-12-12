package com.example.offlinepos

import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.ui.ProductVisualHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HardwareThumbnailMappingTest {

    private fun testProduct(
        id: Long,
        sku: String,
        name: String,
        category: String,
        isRoofingSheet: Boolean = false,
    ) = ProductEntity(
        productId = id,
        sku = sku,
        barcode = null,
        name = name,
        category = category,
        costPriceMinor = 10000L,
        sellPriceMinor = 12000L,
        stockQuantity = 50L,
        updatedAtEpochMs = 1700000000000L,
        isRoofingSheet = isRoofingSheet,
    )

    @Test
    fun categoryThumbnailsMapToSavedHardwareDrawables() {
        assertEquals(R.drawable.img_hw_hero_photo, ProductVisualHelper.getCategoryThumbnailRes("အားလုံး"))
        assertEquals(R.drawable.img_hw_cat_cement, ProductVisualHelper.getCategoryThumbnailRes("ဘိလပ်မြေ"))
        assertEquals(R.drawable.img_hw_cat_steel, ProductVisualHelper.getCategoryThumbnailRes("သံချောင်း"))
        assertEquals(R.drawable.img_hw_cat_brick, ProductVisualHelper.getCategoryThumbnailRes("အုတ်နှင့်ဘလောက်"))
        assertEquals(R.drawable.img_hw_cat_paint, ProductVisualHelper.getCategoryThumbnailRes("ဆေးသုတ်"))
        assertEquals(R.drawable.img_hw_cat_electric, ProductVisualHelper.getCategoryThumbnailRes("လျှပ်စစ်"))
        assertEquals(R.drawable.img_hw_cat_pipe, ProductVisualHelper.getCategoryThumbnailRes("ပိုက်နှင့်ဆက်စပ်"))
        assertEquals(R.drawable.img_hw_logo_mark, ProductVisualHelper.getCategoryThumbnailRes("သံမှို / ကိရိယာ"))
        assertNull(ProductVisualHelper.getCategoryThumbnailRes("သွပ်ပြား"))
    }

    @Test
    fun productThumbnailsMatchProductNameSkuAndCategory() {
        val cement = testProduct(1, "CEM-01", "ဘိလပ်မြေ 50 ကီလိုဂရမ်", "ဘိလပ်မြေ")
        val steel = testProduct(2, "STL-12", "သံချောင်း 12 မီလီမီတာ", "သံချောင်း")
        val paint = testProduct(3, "PNT-04", "ဆေးသုတ် 4 လီတာ", "ဆေးသုတ်")
        val pipe = testProduct(4, "PVC-01", "PVC ရေပိုက်", "ပိုက်နှင့်ဆက်စပ်")
        val roofing = testProduct(5, "sup-6", "သွပ်ပြား ၆ ပေ", "သွပ်ပြား", isRoofingSheet = true)

        assertEquals(R.drawable.img_hw_prod_cement, ProductVisualHelper.getProductThumbnailRes(cement))
        assertEquals(R.drawable.img_hw_prod_steel, ProductVisualHelper.getProductThumbnailRes(steel))
        assertEquals(R.drawable.img_hw_prod_paint, ProductVisualHelper.getProductThumbnailRes(paint))
        assertEquals(R.drawable.img_hw_prod_pipe, ProductVisualHelper.getProductThumbnailRes(pipe))
        assertNull(ProductVisualHelper.getProductThumbnailRes(roofing))
    }
}
