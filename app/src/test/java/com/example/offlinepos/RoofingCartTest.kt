package com.example.offlinepos

import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.managers.CartManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RoofingCartTest {
    private fun sampleRoofingProduct(
        id: Long = 42L,
        sellPricePerFoot: Long = 5_000L,
        stock: Long = 100L,
    ) = ProductEntity(
        productId = id,
        name = "သွပ်ပြား အနီရောင်",
        sku = "ROOF-RED",
        barcode = null,
        costPriceMinor = 4_000L,
        sellPriceMinor = sellPricePerFoot,
        stockQuantity = stock,
        updatedAtEpochMs = 1_700_000_000_000L,
        category = "သွပ်ပြား",
        isRoofingSheet = true,
        unitName = "ချပ်",
    )

    @Test
    fun multiple_lengths_of_same_roofing_product_have_distinct_line_keys_and_totals() {
        val manager = CartManager()
        val prod = sampleRoofingProduct(sellPricePerFoot = 5_000L)

        manager.addRoofingSheetToCart(prod, lengthFeet = 8L, sheetQty = 5L, taxRatePercent = 0.0, deliveryFee = 0L)
        manager.addRoofingSheetToCart(prod, lengthFeet = 10L, sheetQty = 3L, taxRatePercent = 0.0, deliveryFee = 0L)

        val items = manager.cart.value
        assertEquals(2, items.size)
        assertNotEquals(items[0].lineKey, items[1].lineKey)
        // 8 * 5000 * 5 = 200,000; 10 * 5000 * 3 = 150,000 => 350,000
        assertEquals(350_000L, manager.cartTotals.value.totalMinor)
    }

    @Test
    fun adding_same_length_merges_sheet_quantity() {
        val manager = CartManager()
        val prod = sampleRoofingProduct(sellPricePerFoot = 5_000L)

        manager.addRoofingSheetToCart(prod, lengthFeet = 9L, sheetQty = 4L, taxRatePercent = 0.0, deliveryFee = 0L)
        manager.addRoofingSheetToCart(prod, lengthFeet = 9L, sheetQty = 6L, taxRatePercent = 0.0, deliveryFee = 0L)

        val items = manager.cart.value
        assertEquals(1, items.size)
        assertEquals(10L, items[0].quantity)
        assertEquals(45_000L, items[0].unitPriceMinor)
        assertEquals(450_000L, manager.cartTotals.value.totalMinor)
    }

    @Test
    fun update_quantity_preserves_per_sheet_price_for_roofing_sheet() {
        val manager = CartManager()
        val prod = sampleRoofingProduct(sellPricePerFoot = 5_000L)

        manager.addRoofingSheetToCart(prod, lengthFeet = 10L, sheetQty = 2L, taxRatePercent = 0.0, deliveryFee = 0L)
        val item = manager.cart.value.single()

        manager.updateQuantity(prod.productId, 5.0, listOf(prod), taxRatePercent = 0.0, deliveryFee = 0L, lineKey = item.lineKey)

        val updated = manager.cart.value.single()
        assertEquals(5L, updated.quantity)
        assertEquals(50_000L, updated.unitPriceMinor)
        assertEquals(250_000L, manager.cartTotals.value.totalMinor)
    }

    @Test
    fun remove_by_line_key_removes_only_matching_length() {
        val manager = CartManager()
        val prod = sampleRoofingProduct(sellPricePerFoot = 4_000L)

        manager.addRoofingSheetToCart(prod, lengthFeet = 6L, sheetQty = 2L, taxRatePercent = 0.0, deliveryFee = 0L)
        manager.addRoofingSheetToCart(prod, lengthFeet = 12L, sheetQty = 3L, taxRatePercent = 0.0, deliveryFee = 0L)

        val firstKey = manager.cart.value.first().lineKey
        manager.removeFromCart(prod.productId, taxRatePercent = 0.0, deliveryFee = 0L, lineKey = firstKey)

        val remaining = manager.cart.value
        assertEquals(1, remaining.size)
        assertEquals(12L, remaining[0].roofingLengthFeet)
        assertEquals(144_000L, manager.cartTotals.value.totalMinor)
    }
}
