package com.example.offlinepos.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.offlinepos.R
import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.effectiveStock
import com.example.offlinepos.domain.CartItem
import com.example.offlinepos.domain.Money
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File

private object HwBrandPalette {
    val ScreenBackground = Color(0xFFFFFFFF)
    val SoftSurface = Color(0xFFF7F8FA)
    val SearchBarBackground = Color(0xFFF2F4F7)
    val NavyDeep = Color(0xFF0B2C4A)
    val NavyMid = Color(0xFF103A5C)
    val TealSlash = Color(0xFF005F8F)
    val BrandOrange = Color(0xFFEE7A1D)
    val BrandOrangeSoft = Color(0xFFFFF4EC)
    val CardBorder = Color(0xFFE2E8F0)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF526071)
    val BadgeOutOfStock = Color(0xFFDC2626)
}

private data class HeroBannerSlide(
    val title: String,
    val ctaLabel: String,
)

/**
 * Hardware Storefront Thumbnail View matching the user's reference design:
 * - Store logo mark + store name + cart badge + toggle back to List View
 * - Soft rounded search bar ("ပစ္စည်း ရှာရန်")
 * - Navy gradient + hardware construction photo Hero Banner with 3-dot carousel
 * - "ကဏ္ဍများ" horizontal category image strip with extracted category photos
 * - Left/Right swipeable HorizontalPager showing 2-column thumbnail product cards per group
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun InventoryThumbnailView(
    products: List<ProductEntity>,
    categoryList: List<String>,
    selectedCategoryFilter: String,
    onSelectCategoryFilter: (String) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    storeProfile: StoreProfile,
    cart: List<CartItem>,
    totalCartItems: Double,
    totalAmountMinor: Long,
    showFloatingCart: Boolean,
    isSelectionMode: Boolean,
    selectedProductIds: Set<Long>,
    onNavigateBack: () -> Unit,
    onSwitchToListView: () -> Unit,
    onOpenCategoryDialog: () -> Unit,
    onOpenCart: (() -> Unit)?,
    onEnterSelectionMode: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onToggleSelectAllFiltered: (List<ProductEntity>) -> Unit,
    onToggleProductSelection: (ProductEntity) -> Unit,
    onOpenMoveSelectedGroup: () -> Unit,
    onOpenAddProduct: () -> Unit,
    onOpenProductDetails: (ProductEntity) -> Unit,
    onLongPressProduct: (ProductEntity) -> Unit,
    onQuickOrderProduct: (ProductEntity) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val mainListState = rememberLazyListState()
    val categoryRowState = rememberLazyListState()

    val safeCategories = remember(categoryList) {
        if (categoryList.isNotEmpty()) categoryList else listOf("အားလုံး")
    }
    val activeCategoryIndex = remember(safeCategories, selectedCategoryFilter) {
        safeCategories.indexOfFirst { it.equals(selectedCategoryFilter, ignoreCase = true) }
            .takeIf { it >= 0 } ?: 0
    }

    val categoryPagerState = rememberPagerState(
        initialPage = activeCategoryIndex,
        pageCount = { safeCategories.size }
    )

    // Sync external category selection (tap on category tile or dialog) -> HorizontalPager
    LaunchedEffect(activeCategoryIndex) {
        if (categoryPagerState.currentPage != activeCategoryIndex && !categoryPagerState.isScrollInProgress) {
            categoryPagerState.animateScrollToPage(activeCategoryIndex)
        }
        if (safeCategories.isNotEmpty()) {
            categoryRowState.animateScrollToItem(activeCategoryIndex)
        }
    }

    // Sync user left/right swipe on products pager -> selectedCategoryFilter & "ကဏ္ဍများ" row
    LaunchedEffect(categoryPagerState, safeCategories) {
        snapshotFlow { categoryPagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                val cat = safeCategories.getOrNull(settled)
                if (cat != null && !cat.equals(selectedCategoryFilter, ignoreCase = true)) {
                    onSelectCategoryFilter(cat)
                    categoryRowState.animateScrollToItem(settled)
                }
            }
    }

    val currentCategoryProducts = remember(products, searchQuery, selectedCategoryFilter) {
        products.filter { prod ->
            val matchesSearch = searchQuery.isBlank() ||
                prod.name.contains(searchQuery, ignoreCase = true) ||
                prod.sku.contains(searchQuery, ignoreCase = true) ||
                (prod.barcode?.contains(searchQuery, ignoreCase = true) == true)
            val matchesCat = selectedCategoryFilter == "အားလုံး" ||
                prod.category.equals(selectedCategoryFilter, ignoreCase = true)
            matchesSearch && matchesCat
        }
    }

    val heroSlides = remember {
        listOf(
            HeroBannerSlide(
                title = "အိမ်ဆောက်ရာမှာ\nလိုအပ်သမျှ\nတစ်နေရာတည်း",
                ctaLabel = "ပစ္စည်းကြည့်ရန်",
            ),
            HeroBannerSlide(
                title = "ကဏ္ဍအလိုက်\nဘယ်/ညာ ဆွဲ၍\nအမြန်ရွေးချယ်ပါ",
                ctaLabel = "ကဏ္ဍများကြည့်မည်",
            ),
            HeroBannerSlide(
                title = "သွပ်ပြား နှင့်\nလက်ကားဈေးများ\nချက်ချင်းတွက်ချက်ပါ",
                ctaLabel = "အော်ဒါစစ်ဆေးမည်",
            ),
        )
    }
    val heroPagerState = rememberPagerState(pageCount = { heroSlides.size })

    Scaffold(
        containerColor = HwBrandPalette.ScreenBackground,
        topBar = {
            if (isSelectionMode) {
                val allSelected = currentCategoryProducts.isNotEmpty() &&
                    currentCategoryProducts.all { it.productId in selectedProductIds }
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = onExitSelectionMode,
                            modifier = Modifier.testTag("exit_selection_mode_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Exit Selection Mode",
                                tint = HwBrandPalette.TextPrimary,
                            )
                        }
                    },
                    title = {
                        Text(
                            text = "${selectedProductIds.size} မျိုး ရွေးထားသည်",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = HwBrandPalette.TextPrimary,
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = { onToggleSelectAllFiltered(currentCategoryProducts) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("select_all_products_button")
                        ) {
                            Text(
                                text = if (allSelected) "အားလုံးဖြုတ်" else "အားလုံးရွေး",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = HwBrandPalette.BrandOrange,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = HwBrandPalette.BrandOrangeSoft,
                    )
                )
            } else {
                HardwareStoreTopHeader(
                    storeProfile = storeProfile,
                    cartCount = totalCartItems,
                    onNavigateBack = onNavigateBack,
                    onEnterSelectionMode = onEnterSelectionMode,
                    onSwitchToListView = onSwitchToListView,
                    onOpenCategoryDialog = onOpenCategoryDialog,
                    onOpenCart = onOpenCart,
                )
            }
        },
        floatingActionButton = {
            if (!isSelectionMode) {
                FloatingActionButton(
                    onClick = onOpenAddProduct,
                    modifier = Modifier
                        .padding(bottom = if (showFloatingCart) 76.dp else 0.dp)
                        .testTag("add_new_product_fab"),
                    containerColor = HwBrandPalette.NavyDeep,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(16.dp),
                    elevation = FloatingActionButtonDefaults.elevation(
                        defaultElevation = 3.dp,
                        pressedElevation = 6.dp,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add Product",
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(HwBrandPalette.ScreenBackground)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Soft Pill Search Bar ("ပစ္စည်း ရှာရန်")
                HardwareSearchBar(
                    query = searchQuery,
                    onQueryChange = onSearchQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )

                LazyColumn(
                    state = mainListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("inventory_thumbnail_scroll"),
                    contentPadding = PaddingValues(bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // 1. Hero Banner Carousel + 3-dot Indicator
                    item(key = "hero_banner") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            HorizontalPager(
                                state = heroPagerState,
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                pageSpacing = 12.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(178.dp)
                                    .testTag("thumbnail_hero_pager")
                            ) { pageIndex ->
                                val slide = heroSlides[pageIndex]
                                HardwareHeroBannerCard(
                                    slide = slide,
                                    onCtaClick = {
                                        when (pageIndex) {
                                            0 -> coroutineScope.launch {
                                                mainListState.animateScrollToItem(2)
                                            }
                                            1 -> onOpenCategoryDialog()
                                            else -> if (showFloatingCart && onOpenCart != null) {
                                                onOpenCart()
                                            } else {
                                                coroutineScope.launch {
                                                    mainListState.animateScrollToItem(2)
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                repeat(heroSlides.size) { idx ->
                                    val active = heroPagerState.currentPage == idx
                                    Box(
                                        modifier = Modifier
                                            .size(if (active) 8.dp else 7.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (active) HwBrandPalette.BrandOrange else Color(0xFFCBD5E1)
                                            )
                                            .clickable {
                                                coroutineScope.launch {
                                                    heroPagerState.animateScrollToPage(idx)
                                                }
                                            }
                                    )
                                }
                            }
                        }
                    }

                    // 2. "ကဏ္ဍများ" Horizontal Group Image Strip
                    item(key = "category_strip") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "ကဏ္ဍများ",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = HwBrandPalette.NavyDeep,
                                )
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = HwBrandPalette.SoftSurface,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onOpenCategoryDialog() }
                                        .testTag("thumbnail_all_groups_chip")
                                ) {
                                    Text(
                                        text = "${(safeCategories.size - 1).coerceAtLeast(0)} အုပ်စု ▾",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = HwBrandPalette.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            LazyRow(
                                state = categoryRowState,
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                itemsIndexed(safeCategories) { idx, cat ->
                                    val isSelected = idx == categoryPagerState.currentPage
                                    val count = if (cat == "အားလုံး") {
                                        products.size
                                    } else {
                                        products.count { it.category.equals(cat, ignoreCase = true) }
                                    }
                                    HardwareCategoryTile(
                                        category = cat,
                                        itemCount = count,
                                        isSelected = isSelected,
                                        isAllGroup = cat == "အားလုံး",
                                        onClick = {
                                            onSelectCategoryFilter(cat)
                                            coroutineScope.launch {
                                                categoryPagerState.animateScrollToPage(idx)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // 3. Active Category Title Header + Swipe Indicator
                    item(key = "section_header") {
                        val activeCat = safeCategories.getOrElse(categoryPagerState.currentPage) { "အားလုံး" }
                        val headerTitle = if (activeCat == "အားလုံး") {
                            "လူကြိုက်များသော ပစ္စည်းများ"
                        } else {
                            "$activeCat ($activeCategoryIndex/${(safeCategories.size - 1).coerceAtLeast(1)})"
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenCategoryDialog() },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = headerTitle,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = HwBrandPalette.NavyDeep,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "All Categories",
                                    tint = HwBrandPalette.NavyDeep,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "← ဘယ်/ညာ ဆွဲ၍ ကဏ္ဍ ပြောင်းကြည့်နိုင်ပါသည် →",
                                    fontSize = 11.5.sp,
                                    color = HwBrandPalette.TextSecondary,
                                )
                                Text(
                                    text = "${currentCategoryProducts.size} မျိုး",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = HwBrandPalette.BrandOrange,
                                )
                            }
                        }
                    }

                    // 4. Swipeable HorizontalPager for Products under Categories
                    item(key = "swipeable_category_products") {
                        HorizontalPager(
                            state = categoryPagerState,
                            verticalAlignment = Alignment.Top,
                            beyondViewportPageCount = 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateContentSize()
                                .testTag("inventory_category_pager")
                        ) { pageIndex ->
                            val pageCat = safeCategories.getOrElse(pageIndex) { "အားလုံး" }
                            val pageProducts = remember(products, searchQuery, pageCat) {
                                products.filter { prod ->
                                    val matchesSearch = searchQuery.isBlank() ||
                                        prod.name.contains(searchQuery, ignoreCase = true) ||
                                        prod.sku.contains(searchQuery, ignoreCase = true) ||
                                        (prod.barcode?.contains(searchQuery, ignoreCase = true) == true)
                                    val matchesCat = pageCat == "အားလုံး" ||
                                        prod.category.equals(pageCat, ignoreCase = true)
                                    matchesSearch && matchesCat
                                }
                            }

                            if (pageProducts.isEmpty()) {
                                HardwareEmptyCategoryCard(
                                    categoryName = pageCat,
                                    hasSearchQuery = searchQuery.isNotBlank(),
                                    onShowAll = {
                                        onSelectCategoryFilter("အားလုံး")
                                        coroutineScope.launch {
                                            categoryPagerState.animateScrollToPage(0)
                                        }
                                    },
                                    onAddProduct = onOpenAddProduct,
                                )
                            } else {
                                val rows = remember(pageProducts) { pageProducts.chunked(2) }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .testTag("inventory_grid"),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    rows.forEach { pair ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            pair.forEach { product ->
                                                val cartQty = remember(cart, product.productId) {
                                                    cart.filter { it.productId == product.productId }
                                                        .sumOf { it.effectiveQuantity }
                                                }
                                                HardwareThumbnailProductCard(
                                                    product = product,
                                                    cartQty = cartQty,
                                                    isSelectionMode = isSelectionMode,
                                                    isSelected = product.productId in selectedProductIds,
                                                    onCardClick = {
                                                        if (isSelectionMode) {
                                                            onToggleProductSelection(product)
                                                        } else {
                                                            onOpenProductDetails(product)
                                                        }
                                                    },
                                                    onCardLongClick = {
                                                        if (isSelectionMode) {
                                                            onToggleProductSelection(product)
                                                        } else {
                                                            onLongPressProduct(product)
                                                        }
                                                    },
                                                    onActionClick = {
                                                        if (isSelectionMode) {
                                                            onToggleProductSelection(product)
                                                        } else {
                                                            onQuickOrderProduct(product)
                                                        }
                                                    },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            if (pair.size == 1) {
                                                Spacer(modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Multi-select bottom action bar (Move Group)
            if (isSelectionMode) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (showFloatingCart) 78.dp else 12.dp, start = 16.dp, end = 16.dp)
                        .fillMaxWidth()
                        .testTag("multi_select_bottom_bar"),
                    shape = RoundedCornerShape(18.dp),
                    color = HwBrandPalette.NavyDeep,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (selectedProductIds.isEmpty()) {
                                    "ပြောင်းရွေ့မည့် ကုန်ပစ္စည်းများကို နှိပ်၍ ရွေးပါ"
                                } else {
                                    "${selectedProductIds.size} မျိုး ရွေးချယ်ထားသည်"
                                },
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onOpenMoveSelectedGroup,
                            enabled = selectedProductIds.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HwBrandPalette.BrandOrange,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("move_selected_to_group_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.DriveFileMove,
                                contentDescription = "Move Selected to Group",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Group ပြောင်းရွေ့မည်",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp,
                            )
                        }
                    }
                }
            }

            // Floating Cart Checkout Bar
            if (showFloatingCart && onOpenCart != null) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp, start = 16.dp, end = 16.dp)
                        .fillMaxWidth()
                        .clickable { onOpenCart() }
                        .testTag("inventory_floating_cart_bar"),
                    shape = RoundedCornerShape(28.dp),
                    color = HwBrandPalette.NavyDeep,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ShoppingCart,
                                contentDescription = "Cart",
                                tint = HwBrandPalette.BrandOrange,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "ဘောက်ချာတွင် ${Money.formatQty(totalCartItems)} ခု ရှိနေပါသည်",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                )
                                Text(
                                    text = "%,d Ks".format(totalAmountMinor),
                                    color = Color.White.copy(alpha = 0.9f),
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        Button(
                            onClick = onOpenCart,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HwBrandPalette.BrandOrange,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("inventory_checkout_button"),
                        ) {
                            Text("ငွေရှင်းမည်", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareStoreTopHeader(
    storeProfile: StoreProfile,
    cartCount: Double,
    onNavigateBack: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    onSwitchToListView: () -> Unit,
    onOpenCategoryDialog: () -> Unit,
    onOpenCart: (() -> Unit)?,
) {
    Surface(
        color = HwBrandPalette.ScreenBackground,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier.testTag("inventory_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = HwBrandPalette.NavyDeep,
                )
            }

            // Store Emblem Logo (custom logo if set, else default Santhit logo)
            StoreLogoAvatar(
                customLogoPath = storeProfile.customLogoPath,
                contentDescription = storeProfile.storeName.ifBlank { "Store Logo" },
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, HwBrandPalette.CardBorder, RoundedCornerShape(10.dp)),
            )

            Spacer(modifier = Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = storeProfile.storeName.ifBlank { "ဆန်းသစ်" },
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = HwBrandPalette.NavyDeep,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "အိမ်ဆောက်ပစ္စည်း အရောင်းဆိုင်",
                    fontSize = 11.sp,
                    color = HwBrandPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Multi-Select Group Move
            IconButton(
                onClick = onEnterSelectionMode,
                modifier = Modifier.testTag("inventory_multi_select_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Checklist,
                    contentDescription = "Multi-Select Move Group",
                    tint = HwBrandPalette.NavyDeep,
                )
            }

            // Switch back to untouched List View
            IconButton(
                onClick = onSwitchToListView,
                modifier = Modifier.testTag("toggle_grid_view_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ViewList,
                    contentDescription = "Switch to List View",
                    tint = HwBrandPalette.NavyDeep,
                )
            }

            // Group Dialog Shortcut
            IconButton(
                onClick = onOpenCategoryDialog,
                modifier = Modifier.testTag("category_filter_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Sell,
                    contentDescription = "Product Groups",
                    tint = HwBrandPalette.NavyDeep,
                )
            }

            // Cart Icon with Orange Badge (matching screenshot top-right)
            if (onOpenCart != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable { onOpenCart() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .testTag("inventory_top_cart_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.ShoppingCart,
                        contentDescription = "Shopping Cart",
                        tint = HwBrandPalette.NavyDeep,
                        modifier = Modifier.size(25.dp),
                    )
                    Surface(
                        shape = CircleShape,
                        color = HwBrandPalette.BrandOrange,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 1.dp, end = 0.dp)
                            .size(18.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = if (cartCount > 99) "99+" else Money.formatQty(cartCount),
                                color = Color.White,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = HwBrandPalette.SearchBarBackground,
        modifier = modifier
            .height(48.dp)
            .testTag("inventory_search_field"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search",
                tint = HwBrandPalette.TextSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = "ပစ္စည်း ရှာရန်",
                        fontSize = 14.sp,
                        color = HwBrandPalette.TextSecondary,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = HwBrandPalette.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    cursorBrush = SolidColor(HwBrandPalette.BrandOrange),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear Search",
                        tint = HwBrandPalette.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HardwareHeroBannerCard(
    slide: HeroBannerSlide,
    onCtaClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = HwBrandPalette.NavyDeep,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Right-side construction warehouse photo
            Image(
                painter = painterResource(id = R.drawable.img_hw_hero_photo),
                contentDescription = "Hardware Supply Banner",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(0.64f)
                    .fillMaxHeight(),
            )

            // Seamless diagonal navy & teal panel matching screenshot
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Diagonal bright teal accent slash
                val tealSlash = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w * 0.56f, 0f)
                    lineTo(w * 0.42f, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(path = tealSlash, color = HwBrandPalette.TealSlash)

                // Deep navy left main panel
                val navyPanel = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w * 0.51f, 0f)
                    lineTo(w * 0.37f, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(
                    path = navyPanel,
                    brush = Brush.verticalGradient(
                        colors = listOf(HwBrandPalette.NavyDeep, HwBrandPalette.NavyMid)
                    )
                )
            }

            // Headline + Orange CTA Pill
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.56f)
                    .padding(start = 16.dp, top = 16.dp, bottom = 14.dp, end = 8.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = slide.title,
                    color = Color.White,
                    fontSize = 16.5.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )

                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = HwBrandPalette.BrandOrange,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(22.dp))
                        .clickable { onCtaClick() }
                        .testTag("hero_banner_cta_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = slide.ctaLabel,
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareCategoryTile(
    category: String,
    itemCount: Int,
    isSelected: Boolean,
    isAllGroup: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(78.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 2.dp)
            .testTag("category_pill_$category"),
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (isSelected) HwBrandPalette.BrandOrangeSoft else HwBrandPalette.SoftSurface)
                .border(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) HwBrandPalette.BrandOrange else Color(0xFFEAEEF3),
                    shape = RoundedCornerShape(14.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            ProductVisualHelper.CategoryThumbnailVisual(
                category = category,
                isAllGroup = isAllGroup,
                modifier = Modifier.fillMaxSize(),
            )

            // Item count badge in top-right corner
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isSelected) HwBrandPalette.BrandOrange else HwBrandPalette.NavyDeep.copy(alpha = 0.82f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp),
            ) {
                Text(
                    text = "$itemCount",
                    color = Color.White,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = category,
            fontSize = 11.5.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) HwBrandPalette.BrandOrange else HwBrandPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HardwareThumbnailProductCard(
    product: ProductEntity,
    cartQty: Double,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stock = product.effectiveStock()
    val isOutOfStock = stock <= 0.0

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) HwBrandPalette.BrandOrangeSoft else HwBrandPalette.ScreenBackground,
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) HwBrandPalette.BrandOrange else HwBrandPalette.CardBorder,
        ),
        shadowElevation = 1.5.dp,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onCardClick,
                onLongClick = onCardLongClick,
            )
            .testTag("product_grid_${product.productId}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
        ) {
            // Product Image Stage
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFFAFBFD)),
                contentAlignment = Alignment.Center,
            ) {
                ProductVisualHelper.ProductVisual(
                    product = product,
                    modifier = Modifier.fillMaxSize(),
                )

                // Multi-select checkbox OR In-cart badge on top-left
                if (isSelectionMode) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onCardClick() },
                        colors = CheckboxDefaults.colors(
                            checkedColor = HwBrandPalette.BrandOrange,
                            checkmarkColor = Color.White,
                        ),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .testTag("select_grid_checkbox_${product.productId}"),
                    )
                } else if (cartQty > 0.0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = HwBrandPalette.BrandOrange,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp),
                    ) {
                        Text(
                            text = "ခြင်း ${Money.formatQty(cartQty)}",
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                // Stock indicator pill on top-right
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isOutOfStock) {
                        HwBrandPalette.BadgeOutOfStock.copy(alpha = 0.9f)
                    } else {
                        HwBrandPalette.NavyDeep.copy(alpha = 0.78f)
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp),
                ) {
                    Text(
                        text = if (isOutOfStock) "ကုန်" else "${Money.formatQty(stock)}",
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Product Name
            Text(
                text = product.name,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                color = HwBrandPalette.TextPrimary,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Price & Unit Line
            val unitSuffix = if (product.isRoofingSheet) "ပေ" else product.unitName.ifBlank { "ခု" }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "%,d Ks / %s".format(product.sellPriceMinor, unitSuffix),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = HwBrandPalette.NavyDeep,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Signature Orange Outlined Capsule Button (matches screenshot "ဈေးနှုန်းမေးရန် >")
            val ctaText = when {
                isSelectionMode -> if (isSelected) "ရွေးထားပြီး" else "ရွေးချယ်မည်"
                product.isRoofingSheet -> "ပေတွက်ထည့်"
                else -> "အော်ဒါထဲထည့်"
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("thumbnail_quick_action_${product.productId}"),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelectionMode && isSelected) HwBrandPalette.BrandOrange else Color.White,
                    border = BorderStroke(1.2.dp, HwBrandPalette.BrandOrange),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onActionClick() },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = ctaText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isSelectionMode && isSelected) Color.White else HwBrandPalette.BrandOrange,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = if (isSelectionMode && isSelected) Color.White else HwBrandPalette.BrandOrange,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareEmptyCategoryCard(
    categoryName: String,
    hasSearchQuery: Boolean,
    onShowAll: () -> Unit,
    onAddProduct: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = HwBrandPalette.SoftSurface,
        border = BorderStroke(1.dp, HwBrandPalette.CardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = if (hasSearchQuery) {
                    "\"$categoryName\" အုပ်စုထဲတွင် ရှာဖွေမှုနှင့် ကိုက်ညီသော ပစ္စည်း မရှိပါ"
                } else {
                    "\"$categoryName\" အုပ်စုထဲတွင် ပစ္စည်း မရှိသေးပါ"
                },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = HwBrandPalette.NavyDeep,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (categoryName != "အားလုံး") {
                    Button(
                        onClick = onShowAll,
                        colors = ButtonDefaults.buttonColors(containerColor = HwBrandPalette.BrandOrange),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text("အားလုံးကြည့်မည်", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Button(
                    onClick = onAddProduct,
                    colors = ButtonDefaults.buttonColors(containerColor = HwBrandPalette.NavyDeep),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Text("+ ပစ္စည်းအသစ်ထည့်", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
