package com.example.offlinepos.ui

import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.offlinepos.R
import com.example.offlinepos.data.local.ProductEntity
import java.io.File

object ProductVisualHelper {

    fun getCategoryEmoji(category: String): String {
        val lower = category.lowercase()
        return when {
            lower.contains("ဘိလပ်မြေ") || lower.contains("cement") -> "🧱"
            lower.contains("သွပ်") || lower.contains("roof") -> "🏠"
            lower.contains("အုတ်") || lower.contains("ဘလောက်") || lower.contains("brick") || lower.contains("block") -> "🧱"
            lower.contains("သံ") || lower.contains("steel") || lower.contains("rebar") -> "🏗️"
            lower.contains("ဆေး") || lower.contains("paint") -> "🎨"
            lower.contains("လျှပ်စစ်") || lower.contains("မီး") || lower.contains("electric") -> "💡"
            lower.contains("ပိုက်") || lower.contains("pvc") || lower.contains("pipe") -> "🚰"
            lower.contains("မှို") || lower.contains("nail") || lower.contains("ကိရိယာ") || lower.contains("tool") -> "🔨"
            else -> "📦"
        }
    }

    fun getCategoryGradient(category: String): Brush {
        val lower = category.lowercase()
        return when {
            lower.contains("ဘိလပ်မြေ") || lower.contains("cement") -> Brush.linearGradient(
                listOf(Color(0xFF64748B), Color(0xFF475569))
            )
            lower.contains("သွပ်") || lower.contains("roof") -> Brush.linearGradient(
                listOf(Color(0xFF0284C7), Color(0xFF0369A1))
            )
            lower.contains("သံ") || lower.contains("steel") -> Brush.linearGradient(
                listOf(Color(0xFF334155), Color(0xFF1E293B))
            )
            lower.contains("ဆေး") || lower.contains("paint") -> Brush.linearGradient(
                listOf(Color(0xFFD97706), Color(0xFFEA580C))
            )
            lower.contains("ပိုက်") || lower.contains("pvc") -> Brush.linearGradient(
                listOf(Color(0xFF0D9488), Color(0xFF0F766E))
            )
            else -> Brush.linearGradient(
                listOf(Color(0xFF4B5563), Color(0xFF374151))
            )
        }
    }

    /**
     * Maps a product group/category name to the saved hardware thumbnail drawable.
     */
    @DrawableRes
    fun getCategoryThumbnailRes(category: String): Int? {
        val lower = category.trim().lowercase()
        if (lower.isBlank() || lower == "အားလုံး" || lower == "all") {
            return R.drawable.img_hw_hero_photo
        }
        return when {
            lower.contains("ဘိလပ်မြေ") || lower.contains("cement") || lower.contains("cem") ->
                R.drawable.img_hw_cat_cement
            lower.contains("အုတ်") || lower.contains("ဘလောက်") || lower.contains("သဲ") ||
                lower.contains("ကျောက်") || lower.contains("ကြွေ") || lower.contains("brick") ||
                lower.contains("block") || lower.contains("tile") ->
                R.drawable.img_hw_cat_brick
            lower.contains("ဆေး") || lower.contains("paint") ->
                R.drawable.img_hw_cat_paint
            lower.contains("လျှပ်စစ်") || lower.contains("ဝါယာ") || lower.contains("မီး") ||
                lower.contains("electric") || lower.contains("wire") || lower.contains("bulb") ->
                R.drawable.img_hw_cat_electric
            lower.contains("ပိုက်") || lower.contains("pvc") || lower.contains("pipe") ||
                lower.contains("ရေ") ->
                R.drawable.img_hw_cat_pipe
            lower.contains("သွပ်") || lower.contains("roof") || lower.contains("sheet") ->
                null // Handled with bespoke corrugated roofing sheet graphic
            lower.contains("သံမှို") || lower.contains("ကိရိယာ") || lower.contains("nail") ||
                lower.contains("tool") || lower.contains("hardware") ->
                R.drawable.img_hw_logo_mark
            lower.contains("သံ") || lower.contains("steel") || lower.contains("rebar") ||
                lower.contains("iron") ->
                R.drawable.img_hw_cat_steel
            else -> null
        }
    }

    /**
     * Maps a product entity to a realistic hardware product thumbnail drawable.
     */
    @DrawableRes
    fun getProductThumbnailRes(product: ProductEntity): Int? {
        if (product.isRoofingSheet) return null
        val combined = "${product.name} ${product.sku} ${product.category}".lowercase()
        return when {
            combined.contains("ဘိလပ်မြေ") || combined.contains("cement") ||
                combined.startsWith("cem") || combined.contains(" cem") ->
                R.drawable.img_hw_prod_cement
            combined.contains("ဆေး") || combined.contains("paint") || combined.contains("primer") ->
                R.drawable.img_hw_prod_paint
            combined.contains("ပိုက်") || combined.contains("pvc") || combined.contains("pipe") ||
                combined.contains("elbow") || combined.contains("tee") ->
                R.drawable.img_hw_prod_pipe
            combined.contains("အုတ်") || combined.contains("ဘလောက်") || combined.contains("brick") ||
                combined.contains("block") || combined.contains("ကြွေ") || combined.contains("tile") ->
                R.drawable.img_hw_cat_brick
            combined.contains("လျှပ်စစ်") || combined.contains("မီး") || combined.contains("ဝါယာ") ||
                combined.contains("electric") || combined.contains("bulb") || combined.contains("socket") ->
                R.drawable.img_hw_cat_electric
            combined.contains("သံချောင်း") || combined.contains("rebar") || combined.contains("steel") ||
                combined.contains("သံ") && !combined.contains("သံမှို") && !combined.contains("သွပ်") ->
                R.drawable.img_hw_prod_steel
            else -> getCategoryThumbnailRes(product.category)
        }
    }

    @Composable
    fun CategoryThumbnailVisual(
        category: String,
        modifier: Modifier = Modifier,
        isAllGroup: Boolean = false,
    ) {
        val lower = category.trim().lowercase()
        val resId = if (isAllGroup) R.drawable.img_hw_hero_photo else getCategoryThumbnailRes(category)

        when {
            resId != null -> {
                Image(
                    painter = painterResource(id = resId),
                    contentDescription = category,
                    contentScale = if (isAllGroup) ContentScale.Crop else ContentScale.Fit,
                    modifier = modifier
                        .clip(RoundedCornerShape(10.dp))
                        .then(if (!isAllGroup) Modifier.padding(4.dp) else Modifier),
                )
            }
            lower.contains("သွပ်") || lower.contains("roof") || lower.contains("sheet") -> {
                RoofingSheetGraphic(
                    modifier = modifier.padding(6.dp)
                )
            }
            else -> {
                Box(
                    modifier = modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(getCategoryGradient(category)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = getCategoryEmoji(category),
                        fontSize = 24.sp,
                    )
                }
            }
        }
    }

    @Composable
    fun RoofingSheetGraphic(modifier: Modifier = Modifier) {
        Canvas(modifier = modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val padX = w * 0.08f
            val padY = h * 0.16f
            val sheetW = w - padX * 2
            val sheetH = h - padY * 2

            // Shadow sheet underneath
            drawRoundRect(
                color = Color(0xFF0B2C4A).copy(alpha = 0.20f),
                topLeft = Offset(padX + 4.dp.toPx(), padY + 4.dp.toPx()),
                size = Size(sheetW, sheetH),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            )

            // Main vibrant roofing sheet body (sky blue / terracotta metallic tone)
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF1D4ED8), Color(0xFF0EA5E9))
                ),
                topLeft = Offset(padX, padY),
                size = Size(sheetW, sheetH),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            )

            // Corrugated ribs across the roofing sheet
            val ribs = 6
            val step = sheetW / ribs
            for (i in 1 until ribs) {
                val x = padX + step * i
                drawLine(
                    color = Color.White.copy(alpha = 0.55f),
                    start = Offset(x, padY + 3.dp.toPx()),
                    end = Offset(x - 2.dp.toPx(), padY + sheetH - 3.dp.toPx()),
                    strokeWidth = 2.dp.toPx()
                )
                drawLine(
                    color = Color(0xFF0B2C4A).copy(alpha = 0.35f),
                    start = Offset(x + 2.dp.toPx(), padY + 3.dp.toPx()),
                    end = Offset(x, padY + sheetH - 3.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx()
                )
            }

            // Orange highlight edge matching hardware brand theme
            val cornerPath = Path().apply {
                moveTo(padX, padY + sheetH * 0.72f)
                lineTo(padX + sheetW, padY + sheetH * 0.72f)
            }
            drawPath(cornerPath, color = Color(0xFFEE7A1D).copy(alpha = 0.7f))
        }
    }

    @Composable
    fun ProductVisual(
        product: ProductEntity,
        modifier: Modifier = Modifier,
        preferProductCutout: Boolean = true,
    ) {
        val customBitmap = remember(product.imageUri) {
            if (!product.imageUri.isNullOrBlank()) {
                try {
                    val file = File(product.imageUri)
                    if (file.exists()) {
                        BitmapFactory.decodeFile(file.absolutePath)
                    } else null
                } catch (e: Exception) {
                    null
                }
            } else null
        }

        val mappedDrawable = remember(product.productId, product.name, product.sku, product.category, product.isRoofingSheet) {
            if (preferProductCutout) getProductThumbnailRes(product) else getCategoryThumbnailRes(product.category)
        }

        when {
            customBitmap != null -> {
                Image(
                    bitmap = customBitmap.asImageBitmap(),
                    contentDescription = product.name,
                    contentScale = ContentScale.Crop,
                    modifier = modifier.clip(RoundedCornerShape(8.dp)),
                )
            }
            mappedDrawable != null -> {
                Image(
                    painter = painterResource(id = mappedDrawable),
                    contentDescription = product.name,
                    contentScale = ContentScale.Fit,
                    modifier = modifier
                        .clip(RoundedCornerShape(8.dp))
                        .padding(4.dp),
                )
            }
            product.isRoofingSheet || product.category.contains("သွပ်") -> {
                RoofingSheetGraphic(modifier = modifier.padding(6.dp))
            }
            else -> {
                val emoji = getCategoryEmoji(product.category)
                val brush = getCategoryGradient(product.category)

                Box(
                    modifier = modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(brush),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = emoji,
                        fontSize = 32.sp,
                    )
                }
            }
        }
    }
}

