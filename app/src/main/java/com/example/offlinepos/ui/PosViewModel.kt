package com.example.offlinepos.ui

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.offlinepos.Repository.Actor
import com.example.offlinepos.Repository.CheckoutRepository
import com.example.offlinepos.Repository.CheckoutResult
import com.example.offlinepos.Repository.PaymentRequest
import com.example.offlinepos.Sync.BackupManager
import com.example.offlinepos.Sync.GoogleOAuthManager
import com.example.offlinepos.Sync.SyncWorker
import com.example.offlinepos.Sync.GoogleDriveSyncManager
import com.example.offlinepos.Sync.GoogleDriveSyncWorker
import com.example.offlinepos.Sync.RealtimeDriveSyncCoordinator
import com.example.offlinepos.Sync.RecordLevelSyncManager
import com.example.offlinepos.ai.AiAction
import com.example.offlinepos.ai.AiActionType
import com.example.offlinepos.ai.AiChatMessage
import com.example.offlinepos.ai.AiPosEngine
import com.example.offlinepos.ai.MessageSender
import com.example.offlinepos.data.local.AppDatabase
import com.example.offlinepos.data.local.AuditEventEntity
import com.example.offlinepos.data.local.CustomerEntity
import com.example.offlinepos.data.local.DebtTransactionEntity
import com.example.offlinepos.data.local.ParkedOrderEntity
import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.PurchaseEntity
import com.example.offlinepos.data.local.SaleEntity
import com.example.offlinepos.data.local.SaleItemEntity
import com.example.offlinepos.data.local.ShiftReportEntity
import com.example.offlinepos.data.local.StockMovementEntity
import com.example.offlinepos.data.local.SupplierEntity
import com.example.offlinepos.data.local.ReceiptTemplateEntity
import com.example.offlinepos.data.local.ReturnTransactionEntity
import com.example.offlinepos.data.local.effectiveQuantity
import com.example.offlinepos.data.local.effectiveStock
import com.example.offlinepos.domain.Money
import kotlinx.coroutines.flow.map
import com.example.offlinepos.hardware.PdfReceiptHelper
import org.json.JSONArray
import org.json.JSONObject
import com.example.offlinepos.domain.CartItem
import com.example.offlinepos.domain.CartTotals
import com.example.offlinepos.domain.ProductDraft
import com.example.offlinepos.domain.TotalsResult
import com.example.offlinepos.domain.calculateTotals
import com.example.offlinepos.hardware.BluetoothPrinterHelper
import com.example.offlinepos.hardware.ThermalPrinterManager
import com.example.offlinepos.hardware.UsbPrinterHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import com.example.offlinepos.server.LocalPosServer
import com.example.offlinepos.server.RemoteProductDto
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.roundToLong
import java.util.Locale
import java.util.UUID
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.AccountPicker
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.auth.UserRecoverableAuthException
import com.example.offlinepos.notifications.DailyReportBotNotifier
import com.example.offlinepos.notifications.DailyReportData

class PosViewModel(private val context: Context) : ViewModel() {
    private var db = AppDatabase.get(context)
    private val deviceId = "SAN-THIT-POS-01"

    val storeConfig = StoreConfig(context)
    private val _storeProfile = MutableStateFlow(storeConfig.getProfile())
    val storeProfile: StateFlow<StoreProfile> = _storeProfile.asStateFlow()

    private val checkoutRepo = CheckoutRepository(
        db = db,
        now = { System.currentTimeMillis() },
        newId = { UUID.randomUUID().toString() },
        businessDate = { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()) },
        deviceId = deviceId,
    )

    private val backupManager = BackupManager(
        db = db,
        now = { System.currentTimeMillis() },
    )

    val cartManager = com.example.offlinepos.managers.CartManager()
    val inventoryManager = com.example.offlinepos.managers.InventoryManager(
        productDao = db.productDao(),
        operationsDao = db.operationsDao(),
        db = db,
        context = context,
        coroutineScope = viewModelScope,
        onTriggerSync = { triggerAutoDriveSync(it) },
        onBannerMessage = { setBanner(it) }
    )
    val customerDebtManager = com.example.offlinepos.managers.CustomerDebtManager(
        customerDao = db.customerDao(),
        db = db,
        context = context,
        coroutineScope = viewModelScope,
        onTriggerSync = { triggerAutoDriveSync(it) }
    )

    // Local POS Server for Staff Clients over Wi-Fi
    private val _isServerRunning = MutableStateFlow(false)
    val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    private val _serverUrl = MutableStateFlow("")
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    private val _serverIp = MutableStateFlow("127.0.0.1")
    val serverIp: StateFlow<String> = _serverIp.asStateFlow()

    private val _serverReceivedCount = MutableStateFlow(0)
    val serverReceivedCount: StateFlow<Int> = _serverReceivedCount.asStateFlow()

    private val _isStaffClientMode = MutableStateFlow(storeConfig.isStaffClientMode())
    val isStaffClientMode: StateFlow<Boolean> = _isStaffClientMode.asStateFlow()

    var localServer: LocalPosServer? = null
        private set

    // Current cashier / actor
    private val _actor = MutableStateFlow(Actor(userId = "SanThit", canApplyDiscount = true))
    val actor: StateFlow<Actor> = _actor.asStateFlow()

    // Products Flow
    val allProducts: StateFlow<List<ProductEntity>> = db.productDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeProducts: StateFlow<List<ProductEntity>> = db.productDao().observeActive()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Categories Flow
    val categories: StateFlow<List<String>> = db.productDao().observeCategories()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Sales Flow
    val salesHistory: StateFlow<List<SaleEntity>> = db.checkoutDao().observeSales()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // All Sale Items Flow (For In-Depth Product & Periodic Reorder Analytics)
    val allSaleItems: StateFlow<List<SaleItemEntity>> = db.checkoutDao().observeAllSaleItems()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allReturnTransactions = db.checkoutDao().observeAllReturnTransactions()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Audit Events Flow
    val auditEvents: StateFlow<List<AuditEventEntity>> = db.checkoutDao().observeAuditEvents()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Customers Flow
    val customers: StateFlow<List<CustomerEntity>> = db.customerDao().observeAllCustomers()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Parked Orders Flow
    val parkedOrders: StateFlow<List<ParkedOrderEntity>> = db.operationsDao().observeParkedOrders()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Purchases Flow
    val purchases: StateFlow<List<PurchaseEntity>> = db.operationsDao().observeAllPurchases()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val stockMovements: StateFlow<List<StockMovementEntity>> = db.operationsDao().observeStockMovements()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // AI Stock Predictions Flow (Sales velocity & days remaining forecasting)
    val stockPredictions: StateFlow<List<com.example.offlinepos.domain.StockPredictionItem>> = kotlinx.coroutines.flow.combine(
        activeProducts,
        salesHistory,
        allSaleItems
    ) { prods, sales, items ->
        com.example.offlinepos.domain.StockPredictionEngine.calculatePredictions(prods, sales, items)
    }.catch { emit(emptyList()) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Shifts Flow
    val shifts: StateFlow<List<ShiftReportEntity>> = db.operationsDao().observeAllShifts()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Outbox Sync Pending Count Flow
    val outboxPendingCount: StateFlow<Int> = db.outboxDao().observePendingCount()
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    // Suppliers Flow
    val suppliers: StateFlow<List<SupplierEntity>> = db.supplierDao().getAllSuppliers()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Receipt Templates Flow
    val receiptTemplates: StateFlow<List<ReceiptTemplateEntity>> = db.receiptTemplateDao().getAllTemplates()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Default Receipt Template Flow
    val defaultReceiptTemplate: StateFlow<ReceiptTemplateEntity?> = db.receiptTemplateDao().getDefaultTemplate()
        .catch { emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Return Transactions Flow
    val returnTransactions: StateFlow<List<ReturnTransactionEntity>> = db.checkoutDao().observeAllReturnTransactions()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 1st and 15th BI Reports Flow
    val biMonthlyReport: StateFlow<com.example.offlinepos.ai.BusinessIntelligenceEngine.BiMonthlyReport?> = kotlinx.coroutines.flow.combine(
        activeProducts,
        salesHistory,
        allSaleItems,
        purchases,
        suppliers
    ) { prods, sales, items, purch, sups ->
        com.example.offlinepos.ai.BusinessIntelligenceEngine.generateBiMonthlyReport(
            products = prods,
            sales = sales,
            saleItems = items,
            purchases = purch,
            returns = returnTransactions.value,
            suppliers = sups
        ) as com.example.offlinepos.ai.BusinessIntelligenceEngine.BiMonthlyReport?
    }.catch { emit(null) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // 12-Month Annual Seasonal Predictions Flow
    val seasonalPredictions: StateFlow<List<com.example.offlinepos.ai.BusinessIntelligenceEngine.MonthlySeasonalInsight>> = activeProducts
        .map { prods: List<ProductEntity> ->
            com.example.offlinepos.ai.BusinessIntelligenceEngine.generate12MonthSeasonalPredictions(prods)
        }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Single-user shop mode; no role/PIN switching.
    private val _currentRole = MutableStateFlow("CASHIER")
    val currentRole: StateFlow<String> = _currentRole.asStateFlow()

    // Search and Category Filter
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategory = MutableStateFlow("အားလုံး (All)")
    val selectedCategory: StateFlow<String> = _selectedCategory.asStateFlow()

    // Filtered Products
    val filteredProducts: StateFlow<List<ProductEntity>> = combine(
        activeProducts,
        searchQuery,
        selectedCategory,
    ) { products, query, category ->
        products.filter { product ->
            val matchesQuery = if (query.isBlank()) {
                true
            } else {
                product.name.contains(query, ignoreCase = true) ||
                    product.sku.contains(query, ignoreCase = true) ||
                    product.category.contains(query, ignoreCase = true) ||
                    (product.barcode != null && product.barcode.contains(query))
            }

            val matchesCategory = if (category == "အားလုံး (All)" || category == "All") {
                true
            } else {
                product.category.equals(category, ignoreCase = true)
            }

            matchesQuery && matchesCategory
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Cart state
    private val _cart = MutableStateFlow<List<CartItem>>(emptyList())
    val cart: StateFlow<List<CartItem>> = _cart.asStateFlow()

    // Calculated Totals
    private val _totals = MutableStateFlow(CartTotals(0, 0, 0, 0))
    val totals: StateFlow<CartTotals> = _totals.asStateFlow()

    fun totalsWithDeliveryFee(deliveryFeeMinor: Long): CartTotals {
        val fee = deliveryFeeMinor.coerceAtLeast(0L)
        return try {
            _totals.value.copy(
                deliveryFeeMinor = fee,
                totalMinor = Math.addExact(_totals.value.totalMinor, fee),
            )
        } catch (_: ArithmeticException) {
            _totals.value.copy(deliveryFeeMinor = fee, totalMinor = Long.MAX_VALUE)
        }
    }

    // Current Receipt after sale
    private val _receipt = MutableStateFlow<ReceiptData?>(null)
    val receipt: StateFlow<ReceiptData?> = _receipt.asStateFlow()

    // Selected product for double-tap Details Dialog
    private val _detailsProduct = MutableStateFlow<ProductEntity?>(null)
    val detailsProduct: StateFlow<ProductEntity?> = _detailsProduct.asStateFlow()

    // Selected roofing sheet product for Length/Quantity Calculator
    private val _roofingProduct = MutableStateFlow<ProductEntity?>(null)
    val roofingProduct: StateFlow<ProductEntity?> = _roofingProduct.asStateFlow()

    // Status / Toast Banner message
    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    // Date range filter for Sales Calendar
    private val _filterStartDate = MutableStateFlow(getStartOfToday())
    val filterStartDate: StateFlow<Long> = _filterStartDate.asStateFlow()

    private val _filterEndDate = MutableStateFlow(getEndOfToday())
    val filterEndDate: StateFlow<Long> = _filterEndDate.asStateFlow()

    // AI Engine and Chat State
    val aiEngine = AiPosEngine(context)

    private val _aiMessages = MutableStateFlow<List<AiChatMessage>>(
        listOf(
            AiChatMessage(
                id = "welcome",
                sender = MessageSender.AI,
                text = "မင်္ဂလာပါ! ကျွန်ုပ်သည် POS အကူအညီပေးသူ ဖြစ်ပါသည်။\n\nဆိုင်၏ ပစ္စည်းအသစ်ထည့်သွင်းခြင်း၊ ဈေးနှုန်း/Code ပြင်ဆင်ခြင်းနှင့် အရောင်းသုံးသပ်ချက်များကို စာရိုက်၍ တိုက်ရိုက် အမိန့်ပေးခိုင်းစေနိုင်ပါသည် (ဥပမာ - 'ဘိလပ်မြေ ၁၅၀၀၀ ဈေးဖြင့် ထည့်ပါ')။",
                timestampMs = System.currentTimeMillis(),
            )
        )
    )
    val aiMessages: StateFlow<List<AiChatMessage>> = _aiMessages.asStateFlow()

    private val _isAiThinking = MutableStateFlow(false)
    val isAiThinking: StateFlow<Boolean> = _isAiThinking.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                seedConstructionCatalogIfEmpty()
            } catch (e: Throwable) {
                android.util.Log.e("PosViewModel", "Failed to seed catalog", e)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            checkAndRunAutoDatabaseVacuum()
        }
        // Main POS Server stays OFF when the app opens. It starts only after
        // the user explicitly turns the Server switch ON in Settings.
    }

    private suspend fun seedConstructionCatalogIfEmpty() {
        try {
            val count = db.productDao().countProducts()
            if (count == 0) {
            val now = System.currentTimeMillis()
            val sampleItems = listOf(
                // Cement Category
                ProductEntity(
                    name = "Crown ဘိလပ်မြေ (Crown Cement)",
                    sku = "CEM-001",
                    barcode = "885011100001",
                    costPriceMinor = 24000,
                    sellPriceMinor = 26500,
                    stockQuantity = 200,
                    category = "ဘိလပ်မြေ",
                    isRoofingSheet = false,
                    lowStockThreshold = 20,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "AAA ဘိလပ်မြေ (AAA Cement)",
                    sku = "CEM-002",
                    barcode = "885011100002",
                    costPriceMinor = 23500,
                    sellPriceMinor = 26000,
                    stockQuantity = 150,
                    category = "ဘိလပ်မြေ",
                    isRoofingSheet = false,
                    lowStockThreshold = 20,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "Apache ဘိလပ်မြေ (Apache Cement)",
                    sku = "CEM-003",
                    barcode = "885011100003",
                    costPriceMinor = 23000,
                    sellPriceMinor = 25500,
                    stockQuantity = 120,
                    category = "ဘိလပ်မြေ",
                    isRoofingSheet = false,
                    lowStockThreshold = 15,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "ဆင် (Elephant) ဘိလပ်မြေ",
                    sku = "CEM-004",
                    barcode = "885011100004",
                    costPriceMinor = 25000,
                    sellPriceMinor = 27500,
                    stockQuantity = 100,
                    category = "ဘိလပ်မြေ",
                    isRoofingSheet = false,
                    lowStockThreshold = 20,
                    updatedAtEpochMs = now,
                ),

                // Roofing Category (သွပ်ပြား - Per Foot Calculation)
                ProductEntity(
                    name = "သွပ်ပြား အနီရောင် (Red Roofing Sheet)",
                    sku = "ROOF-RED",
                    barcode = "885022200001",
                    costPriceMinor = 4200,
                    sellPriceMinor = 5000,
                    stockQuantity = 300,
                    category = "သွပ်ပြား",
                    isRoofingSheet = true,
                    lowStockThreshold = 30,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "သွပ်ပြား အပြာရောင် (Blue Roofing Sheet)",
                    sku = "ROOF-BLU",
                    barcode = "885022200002",
                    costPriceMinor = 4200,
                    sellPriceMinor = 5000,
                    stockQuantity = 250,
                    category = "သွပ်ပြား",
                    isRoofingSheet = true,
                    lowStockThreshold = 25,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "သွပ်ပြား ငွေရောင် (Silver / Galvanized)",
                    sku = "ROOF-SLV",
                    barcode = "885022200003",
                    costPriceMinor = 3800,
                    sellPriceMinor = 4500,
                    stockQuantity = 350,
                    category = "သွပ်ပြား",
                    isRoofingSheet = true,
                    lowStockThreshold = 30,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "သွပ်ပြား အစိမ်းရောင် (Green Roofing Sheet)",
                    sku = "ROOF-GRN",
                    barcode = "885022200004",
                    costPriceMinor = 4300,
                    sellPriceMinor = 5200,
                    stockQuantity = 180,
                    category = "သွပ်ပြား",
                    isRoofingSheet = true,
                    lowStockThreshold = 20,
                    updatedAtEpochMs = now,
                ),

                // Steel & Rebar Category
                ProductEntity(
                    name = "သံချောင်း ၁၀ မီလီ (10mm Rebar)",
                    sku = "STL-10MM",
                    barcode = "885033300001",
                    costPriceMinor = 18000,
                    sellPriceMinor = 21000,
                    stockQuantity = 100,
                    category = "သံချောင်း",
                    isRoofingSheet = false,
                    lowStockThreshold = 10,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "သံချောင်း ၁၂ မီလီ (12mm Rebar)",
                    sku = "STL-12MM",
                    barcode = "885033300002",
                    costPriceMinor = 25000,
                    sellPriceMinor = 29000,
                    stockQuantity = 80,
                    category = "သံချောင်း",
                    isRoofingSheet = false,
                    lowStockThreshold = 10,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "သံကြိုးလိပ် (Binding Wire)",
                    sku = "STL-WIRE",
                    barcode = "885033300003",
                    costPriceMinor = 12000,
                    sellPriceMinor = 15000,
                    stockQuantity = 40,
                    category = "သံချောင်း",
                    isRoofingSheet = false,
                    lowStockThreshold = 5,
                    updatedAtEpochMs = now,
                ),

                // Paint Category
                ProductEntity(
                    name = "TOA 4Seasons အပြင်သုတ်ဆေး (White)",
                    sku = "PNT-TOA-W",
                    barcode = "885044400001",
                    costPriceMinor = 45000,
                    sellPriceMinor = 52000,
                    stockQuantity = 30,
                    category = "ဆေးသုတ်",
                    isRoofingSheet = false,
                    lowStockThreshold = 5,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "Premier သံချေးချွတ်ဆေး (Primer)",
                    sku = "PNT-PRM",
                    barcode = "885044400002",
                    costPriceMinor = 22000,
                    sellPriceMinor = 27000,
                    stockQuantity = 25,
                    category = "ဆေးသုတ်",
                    isRoofingSheet = false,
                    lowStockThreshold = 5,
                    updatedAtEpochMs = now,
                ),

                // PVC Pipes Category
                ProductEntity(
                    name = "Elephant PVC ပိုက် (၄ လက်မ)",
                    sku = "PVC-4IN",
                    barcode = "885055500001",
                    costPriceMinor = 14000,
                    sellPriceMinor = 17500,
                    stockQuantity = 60,
                    category = "ပိုက်နှင့်ဆက်စပ်",
                    isRoofingSheet = false,
                    lowStockThreshold = 10,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "PVC တံတောင်ဆစ် (Elbow 4\")",
                    sku = "PVC-ELB-4",
                    barcode = "885055500002",
                    costPriceMinor = 2500,
                    sellPriceMinor = 3500,
                    stockQuantity = 120,
                    category = "ပိုက်နှင့်ဆက်စပ်",
                    isRoofingSheet = false,
                    lowStockThreshold = 15,
                    updatedAtEpochMs = now,
                ),

                // Hardware & Nails
                ProductEntity(
                    name = "သွပ်မှို ၁ ဘူး (Roofing Nails)",
                    sku = "HDW-RNAIL",
                    barcode = "885066600001",
                    costPriceMinor = 15000,
                    sellPriceMinor = 18500,
                    stockQuantity = 50,
                    category = "သံမှို / ကိရိယာ",
                    isRoofingSheet = false,
                    lowStockThreshold = 8,
                    updatedAtEpochMs = now,
                ),
                ProductEntity(
                    name = "ကွန်ကရစ်မှို ၃ လက်မ (Concrete Nails)",
                    sku = "HDW-CNAIL",
                    barcode = "885066600002",
                    costPriceMinor = 8000,
                    sellPriceMinor = 10500,
                    stockQuantity = 40,
                    category = "သံမှို / ကိရိယာ",
                    isRoofingSheet = false,
                    lowStockThreshold = 5,
                    updatedAtEpochMs = now,
                ),
            )

            sampleItems.forEach {
                db.productDao().insert(it)
            }
        }
    } catch (e: Throwable) {
        android.util.Log.e("PosViewModel", "Database seeding exception", e)
    }
}

    fun updateStoreProfile(profile: StoreProfile) {
        storeConfig.saveProfile(profile)
        _storeProfile.value = profile
        setBanner("ဆိုင်အချက်အလက်များကို သိမ်းဆည်းပြီးပါပြီ")
    }

    fun setTaxRate(@Suppress("UNUSED_PARAMETER") percent: Double) {
        // Tax is disabled by design for this POS. Keep legacy callers safe at 0%.
        val updatedProfile = _storeProfile.value.copy(taxRatePercent = 0.0)
        updateStoreProfile(updatedProfile)
        refreshCartTax(0.0)
    }

    fun refreshCartTax(rate: Double = _storeProfile.value.taxRatePercent) {
        val currentList = _cart.value.map { item ->
            val singleItemTax = ((item.unitPriceMinor * rate) / 100.0).roundToLong()
            item.copy(lineTaxMinor = singleItemTax * item.quantity)
        }
        _cart.value = currentList
        recalculateTotals(currentList)
    }

    fun saveStoreLogo(uri: Uri, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Delete previous custom logos
                context.filesDir.listFiles { _, name -> name.startsWith("store_custom_logo") }?.forEach {
                    try { it.delete() } catch (_: Exception) {}
                }

                val timestamp = System.currentTimeMillis()
                val targetFile = File(context.filesDir, "store_custom_logo_$timestamp.jpg")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                    }
                }

                try {
                    val staticFile = File(context.filesDir, "store_custom_logo.jpg")
                    targetFile.copyTo(staticFile, overwrite = true)
                } catch (_: Exception) {}

                val updatedProfile = _storeProfile.value.copy(customLogoPath = targetFile.absolutePath)
                storeConfig.saveProfile(updatedProfile)
                _storeProfile.value = updatedProfile
                withContext(Dispatchers.Main) {
                    onResult(true, "ဆိုင် Logo ပုံကို အောင်မြင်စွာ ပြောင်းလဲပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "ပုံသိမ်းဆည်းခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    fun resetStoreLogo() {
        context.filesDir.listFiles { _, name -> name.startsWith("store_custom_logo") }?.forEach {
            try { it.delete() } catch (_: Exception) {}
        }
        val updatedProfile = _storeProfile.value.copy(customLogoPath = null)
        storeConfig.saveProfile(updatedProfile)
        _storeProfile.value = updatedProfile
        setBanner("မူလ Logo ပုံသို့ ပြန်လည်ပြောင်းလဲပြီးပါပြီ")
    }

    fun sendAiCommand(userPrompt: String) {
        if (userPrompt.isBlank()) return
        val userMsg = AiChatMessage(
            id = UUID.randomUUID().toString(),
            sender = MessageSender.USER,
            text = userPrompt.trim(),
            timestampMs = System.currentTimeMillis(),
        )
        _aiMessages.value = _aiMessages.value + userMsg
        _isAiThinking.value = true

        viewModelScope.launch {
            try {
                // Calculate today's start epoch
                val cal = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                val startOfDay = cal.timeInMillis
                val allSales = salesHistory.value
                val todaySales = allSales.filter { it.createdAtEpochMs >= startOfDay }
                val todayRevenue = todaySales.sumOf { it.totalMinor }
                val totalRevenue = allSales.sumOf { it.totalMinor }

                val allProds = activeProducts.value
                val lowStockList = allProds.filter { it.effectiveStock() <= it.lowStockThreshold }

                val allCust = customers.value
                val debtors = allCust.filter { it.currentDebtMinor > 0 }
                val totalDebt = debtors.sumOf { it.currentDebtMinor }

                val dbContext = com.example.offlinepos.ai.PosDatabaseContext(
                    products = allProds,
                    sales = allSales,
                    customers = allCust,
                    categories = categories.value,
                    storeProfile = _storeProfile.value,
                    totalRevenue = totalRevenue,
                    todayRevenue = todayRevenue,
                    todaySalesCount = todaySales.size,
                    lowStockCount = lowStockList.size,
                    lowStockProducts = lowStockList,
                    debtors = debtors,
                    totalDebtAmount = totalDebt,
                    purchases = purchases.value,
                    returnTransactions = returnTransactions.value,
                    saleItems = allSaleItems.value,
                    suppliers = suppliers.value,
                    biMonthlyReport = biMonthlyReport.value,
                    seasonalPredictions = seasonalPredictions.value,
                    allProductsForAnalytics = allProducts.value,
                )

                val (responseText, action) = aiEngine.processUserCommand(
                    userPrompt = userPrompt,
                    dbContext = dbContext,
                )
                val aiMsg = AiChatMessage(
                    id = UUID.randomUUID().toString(),
                    sender = MessageSender.AI,
                    text = responseText,
                    timestampMs = System.currentTimeMillis(),
                    action = action,
                )
                _aiMessages.value = _aiMessages.value + aiMsg

                if (aiEngine.isAutoExecute() && action != null) {
                    executeAiAction(action)
                }
            } catch (e: Exception) {
                val errorMsg = AiChatMessage(
                    id = UUID.randomUUID().toString(),
                    sender = MessageSender.AI,
                    text = "တောင်းပန်ပါသည်၊ အမိန့်ကို လုပ်ဆောင်ရာတွင် အမှားဖြစ်ပေါ်ခဲ့ပါသည်: ${e.message}",
                    timestampMs = System.currentTimeMillis(),
                )
                _aiMessages.value = _aiMessages.value + errorMsg
            } finally {
                _isAiThinking.value = false
            }
        }
    }

    fun requestStockRecommendationAi(prompt: String, onComplete: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val productsSnapshot = activeProducts.value
                val salesSnapshot = salesHistory.value
                val lowStock = productsSnapshot.filter { it.effectiveStock() <= it.lowStockThreshold }
                val debtors = customers.value.filter { it.currentDebtMinor > 0 }
                val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
                val dbContext = com.example.offlinepos.ai.PosDatabaseContext(
                    products = productsSnapshot,
                    sales = salesSnapshot,
                    customers = customers.value,
                    categories = categories.value,
                    storeProfile = _storeProfile.value,
                    totalRevenue = salesSnapshot.sumOf { it.totalMinor },
                    todayRevenue = salesSnapshot.filter { it.businessDate == today }.sumOf { it.totalMinor },
                    todaySalesCount = salesSnapshot.count { it.businessDate == today },
                    lowStockCount = lowStock.size,
                    lowStockProducts = lowStock,
                    debtors = debtors,
                    totalDebtAmount = debtors.sumOf { it.currentDebtMinor },
                )
                val (response, _) = aiEngine.processUserCommand(prompt, dbContext)
                onComplete(response)
            } catch (e: Exception) {
                onComplete("AI explanation မရနိုင်ပါ။ Offline forecast ကို ဆက်လက်အသုံးပြုပါ။ (${e.message ?: "network error"})")
            }
        }
    }

    fun executeAiAction(action: AiAction) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            try {
                when (val type = action.type) {
                    is AiActionType.AddProduct -> {
                        val entity = ProductEntity(
                            productId = 0,
                            name = type.name,
                            sku = type.sku,
                            barcode = type.barcode,
                            costPriceMinor = type.costPriceMinor,
                            sellPriceMinor = type.sellPriceMinor,
                            stockQuantity = type.stockQuantity,
                            category = type.category,
                            isRoofingSheet = false,
                            lowStockThreshold = 10,
                            imageUri = null,
                            updatedAtEpochMs = now,
                        )
                        db.productDao().insert(entity)
                    }
                    is AiActionType.UpdatePrice -> {
                        db.productDao().updatePrice(type.productId, type.newSellPriceMinor, now)
                    }
                    is AiActionType.BatchAdjustPriceByPercent -> {
                        val active = activeProducts.value
                        val mode = runCatching { com.example.offlinepos.ai.BatchFilterMode.valueOf(type.filterMode) }
                            .getOrDefault(com.example.offlinepos.ai.BatchFilterMode.KEYWORD)
                        val matched = if (type.affectedProductIds.isNotEmpty()) {
                            active.filter { type.affectedProductIds.contains(it.productId) }
                        } else {
                            com.example.offlinepos.ai.AiPosEngine.filterProductsForBatch(
                                products = active,
                                filterMode = mode,
                                targetValue = type.targetKeywordOrCategory,
                            )
                        }
                        val multiplier = 1.0 + (type.percentIncrease / 100.0)
                        matched.forEach { p ->
                            val newSellPrice = kotlin.math.round(p.sellPriceMinor * multiplier).toLong().coerceAtLeast(0L)
                            db.productDao().updatePrice(p.productId, newSellPrice, now)
                        }
                    }
                    is AiActionType.BatchAdjustPriceByAmount -> {
                        val active = activeProducts.value
                        val mode = runCatching { com.example.offlinepos.ai.BatchFilterMode.valueOf(type.filterMode) }
                            .getOrDefault(com.example.offlinepos.ai.BatchFilterMode.SKU_PREFIX)
                        val matched = if (type.affectedProductIds.isNotEmpty()) {
                            active.filter { type.affectedProductIds.contains(it.productId) }
                        } else {
                            com.example.offlinepos.ai.AiPosEngine.filterProductsForBatch(
                                products = active,
                                filterMode = mode,
                                targetValue = type.targetFilterValue,
                            )
                        }
                        matched.forEach { p ->
                            val newSellPrice = (p.sellPriceMinor + type.amountDeltaMinor).coerceAtLeast(0L)
                            db.productDao().updatePrice(p.productId, newSellPrice, now)
                        }
                    }
                    is AiActionType.UpdateSku -> {
                        db.productDao().updateSku(type.productId, type.newSku, now)
                    }
                    is AiActionType.UpdateBarcode -> {
                        db.productDao().updateBarcode(type.productId, type.newBarcode, now)
                    }
                    is AiActionType.ReplaceProductCode -> {
                        if (type.isBarcode) {
                            db.productDao().updateBarcode(type.productId, type.newCode, now)
                        } else {
                            db.productDao().updateSku(type.productId, type.newCode, now)
                        }
                    }
                    is AiActionType.BatchReplaceCodePrefix -> {
                        val active = activeProducts.value
                        active.forEach { p ->
                            val updatedSku = "${type.newPrefix}${p.sku.removePrefix(type.oldPrefix)}"
                            db.productDao().updateSku(p.productId, updatedSku, now)
                        }
                    }
                    is AiActionType.AdjustStock -> {
                        db.productDao().adjustStock(type.productId, type.adjustment, now)
                    }
                    is AiActionType.SetTaxRate -> {
                        setTaxRate(type.newTaxPercent)
                    }
                    is AiActionType.UpdateStoreProfile -> {
                        val current = _storeProfile.value
                        val updated = current.copy(
                            storeName = type.storeName ?: current.storeName,
                            phone = type.phone ?: current.phone,
                            address = type.address ?: current.address,
                        )
                        updateStoreProfile(updated)
                    }
                    is AiActionType.BatchReplaceCategory -> {
                        db.productDao().batchUpdateCategory(type.oldCategory, type.newCategory, now)
                    }
                    is AiActionType.AddPromoCode -> {
                        storeConfig.savePromoCode(
                            PromoCode(
                                code = type.code,
                                discountPercent = type.discountPercent,
                                discountFlatMinor = type.discountFlatMinor,
                                description = type.description,
                                isActive = true,
                            )
                        )
                    }
                    is AiActionType.ReplacePromoCode -> {
                        storeConfig.replacePromoCode(
                            oldCode = type.oldCode,
                            newPromo = PromoCode(
                                code = type.newCode,
                                discountPercent = type.discountPercent,
                                description = type.description,
                                isActive = true,
                            )
                        )
                    }
                    is AiActionType.ExecuteDynamicCode -> {
                        if (type.codeLanguage.equals("SQL", ignoreCase = true) && type.codeScript.isNotBlank()) {
                            try {
                                db.openHelper.writableDatabase.execSQL(type.codeScript)
                            } catch (e: Exception) {
                                // Handled
                            }
                        }
                    }
                    is AiActionType.ApplyCartDiscountByCode -> {
                        applyPromoCodeToCart(type.promoCode)
                    }
                }

                // Mark executed in chat list
                _aiMessages.value = _aiMessages.value.map { msg ->
                    if (msg.action?.id == action.id) {
                        msg.copy(action = msg.action.copy(isExecuted = true))
                    } else msg
                }

                // Log audit event
                db.checkoutDao().insertAudit(
                    AuditEventEntity(
                        eventId = UUID.randomUUID().toString(),
                        actorId = _actor.value.userId,
                        action = "AI_COMMAND_EXECUTED",
                        aggregateType = "AI_ACTION",
                        aggregateId = action.id,
                        reason = action.summary,
                        approverId = "AI_ENGINE",
                        createdAtEpochMs = now,
                        payloadHash = "",
                    )
                )

                setBanner("AI အမိန့် '${action.summary}' ကို အောင်မြင်စွာ လုပ်ဆောင်ပြီးပါပြီ")
                triggerAutoDriveSync("AI Action (${action.summary})")
            } catch (e: Exception) {
                setBanner("AI အမိန့် လုပ်ဆောင်ခြင်း မအောင်မြင်ပါ: ${e.message}")
            }
        }
    }

    fun clearAiChat() {
        _aiMessages.value = listOf(
            AiChatMessage(
                id = UUID.randomUUID().toString(),
                sender = MessageSender.AI,
                text = "AI စကားပြောမှတ်တမ်းကို ရှင်းလင်းပြီးပါပြီ။ မည်သည့်အရာကို ကူညီဆောင်ရွက်ပေးရမလဲခင်ဗျာ?",
                timestampMs = System.currentTimeMillis(),
            )
        )
    }

    fun getGeminiApiKey(): String = aiEngine.getApiKey()
    fun setGeminiApiKey(key: String) = aiEngine.saveApiKey(key)
    fun isAiAutoExecute(): Boolean = aiEngine.isAutoExecute()
    fun setAiAutoExecute(enabled: Boolean) = aiEngine.setAutoExecute(enabled)
    fun isAiSuperuserGranted(): Boolean = storeConfig.isAiSuperuserGranted()
    fun setAiSuperuserGranted(granted: Boolean) = storeConfig.setAiSuperuserGranted(granted)
    fun getLastCloudAiDiagnostic(): String = aiEngine.lastCloudDiagnostic

    fun testCloudAiConnection(onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val result = aiEngine.testCloudAiConnection()
            onComplete(result.first, result.second)
        }
    }

    fun applyBatchPriceAdjustment(
        filterMode: com.example.offlinepos.ai.BatchFilterMode,
        targetValue: String,
        isPercent: Boolean,
        isIncrease: Boolean,
        rawValue: Double,
        onComplete: (Boolean, String) -> Unit = { _, _ -> },
    ) {
        val active = activeProducts.value
        val matched = com.example.offlinepos.ai.AiPosEngine.filterProductsForBatch(
            products = active,
            filterMode = filterMode,
            targetValue = targetValue,
        )
        if (matched.isEmpty()) {
            val msg = "ကိုက်ညီသော ကုန်ပစ္စည်း ရှာမတွေ့ပါ"
            setBanner(msg)
            onComplete(false, msg)
            return
        }
        if (rawValue <= 0.0) {
            val msg = "တိုး/လျှော့မည့် နှုန်းထား မှန်ကန်စွာ ထည့်သွင်းပါ"
            setBanner(msg)
            onComplete(false, msg)
            return
        }

        val now = System.currentTimeMillis()
        val signedSign = if (isIncrease) 1 else -1
        val scopeLabel = when (filterMode) {
            com.example.offlinepos.ai.BatchFilterMode.SKU_PREFIX -> "SKU '${targetValue.trim()}*'"
            com.example.offlinepos.ai.BatchFilterMode.ALL -> "ပစ္စည်းအားလုံး"
            else -> "'${targetValue.trim()}'"
        }

        viewModelScope.launch {
            try {
                val samples = matched.take(6).map { p ->
                    val newPrice = if (isPercent) {
                        val pct = rawValue * signedSign
                        kotlin.math.round(p.sellPriceMinor * (1.0 + pct / 100.0)).toLong().coerceAtLeast(0L)
                    } else {
                        val delta = rawValue.roundToLong() * signedSign
                        (p.sellPriceMinor + delta).coerceAtLeast(0L)
                    }
                    "• [${p.sku}] ${p.name}: %,d Ks ➔ %,d Ks".format(p.sellPriceMinor, newPrice)
                }

                withContext(Dispatchers.IO) {
                    matched.forEach { p ->
                        val newPrice = if (isPercent) {
                            val pct = rawValue * signedSign
                            kotlin.math.round(p.sellPriceMinor * (1.0 + pct / 100.0)).toLong().coerceAtLeast(0L)
                        } else {
                            val delta = rawValue.roundToLong() * signedSign
                            (p.sellPriceMinor + delta).coerceAtLeast(0L)
                        }
                        db.productDao().updatePrice(p.productId, newPrice, now)
                    }

                    val actionLabel = if (isPercent) {
                        val signPrefix = if (isIncrease) "+" else "-"
                        "$scopeLabel (${matched.size} မျိုး) $signPrefix$rawValue% စျေးပြင်ခြင်း"
                    } else {
                        val signPrefix = if (isIncrease) "+" else "-"
                        "$scopeLabel (${matched.size} မျိုး) $signPrefix%,d Ks စျေးပြင်ခြင်း".format(rawValue.roundToLong())
                    }

                    db.checkoutDao().insertAudit(
                        AuditEventEntity(
                            eventId = UUID.randomUUID().toString(),
                            actorId = _actor.value.userId,
                            action = "BATCH_PRICE_ADJUST",
                            aggregateType = "PRODUCT",
                            aggregateId = targetValue.trim(),
                            reason = actionLabel,
                            approverId = _actor.value.userId,
                            createdAtEpochMs = now,
                            payloadHash = "",
                        )
                    )
                }

                val summaryTitle = if (isPercent) {
                    val signPrefix = if (isIncrease) "+" else "-"
                    "$scopeLabel ပစ္စည်း ${matched.size} မျိုးအား $signPrefix$rawValue% စျေးပြင်ဆင်ခြင်း"
                } else {
                    val signPrefix = if (isIncrease) "+" else "-"
                    "$scopeLabel ပစ္စည်း ${matched.size} မျိုးအား $signPrefix%,d Ks စျေးပြင်ဆင်ခြင်း".format(rawValue.roundToLong())
                }

                val actionType = if (isPercent) {
                    AiActionType.BatchAdjustPriceByPercent(
                        targetKeywordOrCategory = targetValue.trim().ifBlank { "ပစ္စည်းအားလုံး" },
                        percentIncrease = rawValue * signedSign,
                        matchedProductCount = matched.size,
                        affectedProductIds = matched.map { it.productId },
                        sampleAdjustments = samples,
                        filterMode = filterMode.name,
                    )
                } else {
                    AiActionType.BatchAdjustPriceByAmount(
                        targetFilterValue = targetValue.trim().ifBlank { "ပစ္စည်းအားလုံး" },
                        filterMode = filterMode.name,
                        amountDeltaMinor = rawValue.roundToLong() * signedSign,
                        matchedProductCount = matched.size,
                        affectedProductIds = matched.map { it.productId },
                        sampleAdjustments = samples,
                    )
                }

                val executedAction = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = summaryTitle,
                    type = actionType,
                    isExecuted = true,
                    privilegeLevel = "USER_BATCH",
                )
                val chatSummary = buildString {
                    appendLine("✅ **$summaryTitle ပြီးစီးပါပြီ**")
                    appendLine()
                    samples.forEach { appendLine(it) }
                    if (matched.size > 6) {
                        appendLine("• နှင့် အခြား ${matched.size - 6} မျိုး...")
                    }
                }.trim()
                _aiMessages.value = _aiMessages.value + AiChatMessage(
                    id = UUID.randomUUID().toString(),
                    sender = MessageSender.AI,
                    text = chatSummary,
                    timestampMs = now,
                    action = executedAction,
                )

                val bannerMsg = "$summaryTitle အောင်မြင်စွာ ပြင်ဆင်ပြီးပါပြီ"
                setBanner(bannerMsg)
                triggerAutoDriveSync("Batch Price ($summaryTitle)")
                onComplete(true, bannerMsg)
            } catch (e: Exception) {
                val err = "စျေးပြင်ဆင်ခြင်း မအောင်မြင်ပါ: ${e.message}"
                setBanner(err)
                onComplete(false, err)
            }
        }
    }

    fun getPromoCodes(): List<PromoCode> = storeConfig.getPromoCodes()

    fun applyPromoCodeToCart(promoCodeInput: String): Pair<Boolean, String> {
        val code = promoCodeInput.trim().uppercase()
        if (code.isBlank()) return Pair(false, "ကျေးဇူးပြု၍ Promo Code ရိုက်ထည့်ပါ")
        val promo = storeConfig.getPromoCodes().find { it.code.equals(code, ignoreCase = true) && it.isActive }
            ?: return Pair(false, "မှားယွင်းသော Promo Code သို့မဟုတ် သက်တမ်းကုန်သွားပါပြီ")

        val currentList = _cart.value.toMutableList()
        if (currentList.isEmpty()) {
            return Pair(false, "အော်ဒါထဲတွင် ပစ္စည်းမရှိပါ")
        }

        var totalDiscountApplied = 0L
        if (promo.discountPercent > 0) {
            val discFactor = promo.discountPercent / 100.0
            for (i in currentList.indices) {
                val item = currentList[i]
                val lineTotal = item.grossAmountMinor
                val lineDisc = (lineTotal * discFactor).roundToLong()
                currentList[i] = item.copy(lineDiscountMinor = lineDisc)
                totalDiscountApplied += lineDisc
            }
        } else if (promo.discountFlatMinor > 0) {
            var remaining = promo.discountFlatMinor
            for (i in currentList.indices) {
                val item = currentList[i]
                val lineTotal = item.grossAmountMinor
                val lineDisc = minOf(remaining, lineTotal)
                currentList[i] = item.copy(lineDiscountMinor = lineDisc)
                remaining -= lineDisc
                totalDiscountApplied += lineDisc
                if (remaining <= 0) break
            }
        }

        _cart.value = currentList
        recalculateTotals(currentList)
        val msg = "Promo Code '$code' အောင်မြင်စွာ အသုံးပြုပြီးပါပြီ (လျှော့ငွေ: %,d Ks)".format(totalDiscountApplied)
        setBanner(msg)
        return Pair(true, msg)
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSelectedCategory(category: String) {
        _selectedCategory.value = category
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun setBanner(message: String) {
        _bannerMessage.value = message
    }

    fun openProductDetails(product: ProductEntity) {
        _detailsProduct.value = product
    }

    fun dismissProductDetails() {
        _detailsProduct.value = null
    }

    fun openRoofingCalculator(product: ProductEntity) {
        _roofingProduct.value = product
    }

    fun dismissRoofingCalculator() {
        _roofingProduct.value = null
    }

    /**
     * Standard product add to cart with wholesale price support
     */
    fun addToCart(product: ProductEntity) {
        if (product.isRoofingSheet) {
            // Roofing sheet requires length in feet calculation!
            openRoofingCalculator(product)
            return
        }

        val currentList = _cart.value.toMutableList()
        val index = currentList.indexOfFirst { it.productId == product.productId }

        val currentTaxRate = _storeProfile.value.taxRatePercent
        if (index >= 0) {
            val existing = currentList[index]
            val stockAvail = product.effectiveStock()
            if (existing.effectiveQuantity + 1e-6 >= stockAvail) {
                setBanner("လက်ကျန်မလုံလောက်ပါ: ${Money.formatQty(stockAvail)} ${product.unitName} သာ ကျန်ရှိပါသည်")
                return
            }
            val newQty = existing.effectiveQuantity + 1.0
            val isWholesale = product.wholesaleMinQty > 0 && newQty >= product.wholesaleMinQty && product.wholesalePriceMinor > 0
            val effectivePrice = if (isWholesale) product.wholesalePriceMinor else product.sellPriceMinor
            val lineTax = ((effectivePrice.toDouble() * newQty * currentTaxRate) / 100.0).roundToLong()
            val intQty = kotlin.math.ceil(newQty).toLong().coerceAtLeast(1L)
            val decQty = if (kotlin.math.abs(newQty - kotlin.math.round(newQty)) < 1e-6) null else newQty
            currentList[index] = existing.copy(
                quantity = intQty,
                quantityDecimal = decQty,
                unitPriceMinor = effectivePrice,
                lineTaxMinor = lineTax,
                unitName = product.unitName,
                isWholesale = isWholesale,
                costPriceMinor = product.costPriceMinor,
            )
            if (isWholesale && !existing.isWholesale) {
                setBanner("လက်ကားဈေးနှုန်း (Wholesale) အလိုအလျောက် သတ်မှတ်ပေးလိုက်ပါသည်")
            }
        } else {
            if (product.effectiveStock() <= 0.0) {
                setBanner("ပစ္စည်း လက်ကျန် ကုန်နေပါသည်")
                return
            }
            val isWholesale = product.wholesaleMinQty in 1..1 && product.wholesalePriceMinor > 0
            val effectivePrice = if (isWholesale) product.wholesalePriceMinor else product.sellPriceMinor
            val singleTax = ((effectivePrice * currentTaxRate) / 100.0).roundToLong()
            currentList.add(
                CartItem(
                    productId = product.productId,
                    name = product.name,
                    unitPriceMinor = effectivePrice,
                    quantity = 1,
                    lineDiscountMinor = 0,
                    lineTaxMinor = singleTax,
                    unitName = product.unitName,
                    isWholesale = isWholesale,
                    costPriceMinor = product.costPriceMinor,
                )
            )
        }

        _cart.value = currentList
        recalculateTotals(currentList)
    }

    fun addToCartWholesale(product: ProductEntity, packs: Long = 1L) {
        val multiplier = if (product.wholesaleUnitMultiplier > 1L) product.wholesaleUnitMultiplier else 1L
        val requiredBaseUnits = packs * multiplier
        if (product.stockQuantity < requiredBaseUnits) {
            setBanner("လက်ကျန်မလုံလောက်ပါ: စုစုပေါင်း ${product.stockQuantity} ခုသာ ကျန်ရှိသဖြင့် $packs ${product.wholesaleUnitName} မရနိုင်ပါ")
            return
        }

        val currentList = _cart.value.toMutableList()
        val index = currentList.indexOfFirst { it.productId == product.productId && it.isWholesale }
        val currentTaxRate = _storeProfile.value.taxRatePercent
        val wholesalePrice = if (product.wholesalePriceMinor > 0) product.wholesalePriceMinor else product.sellPriceMinor * multiplier
        val singleTax = ((wholesalePrice * currentTaxRate) / 100.0).roundToLong()

        if (index >= 0) {
            val existing = currentList[index]
            val newPacks = existing.quantity + packs
            if (newPacks * multiplier > product.stockQuantity) {
                setBanner("လက်ကျန်မလုံလောက်ပါ: ${product.stockQuantity} ခုသာ ကျန်ရှိပါသည်")
                return
            }
            currentList[index] = existing.copy(
                quantity = newPacks,
                unitPriceMinor = wholesalePrice,
                lineTaxMinor = singleTax * newPacks,
                unitName = product.wholesaleUnitName,
                isWholesale = true,
                costPriceMinor = product.costPriceMinor * multiplier,
                unitMultiplier = multiplier,
            )
        } else {
            currentList.add(
                CartItem(
                    productId = product.productId,
                    name = "${product.name} (လက်ကား)",
                    unitPriceMinor = wholesalePrice,
                    quantity = packs,
                    lineDiscountMinor = 0,
                    lineTaxMinor = singleTax * packs,
                    unitName = product.wholesaleUnitName,
                    isWholesale = true,
                    costPriceMinor = product.costPriceMinor * multiplier,
                    unitMultiplier = multiplier,
                )
            )
        }

        _cart.value = currentList
        recalculateTotals(currentList)
        setBanner("'${product.name}' $packs ${product.wholesaleUnitName} ကို Cart ထဲ ထည့်သွင်းပြီးပါပြီ")
    }

    fun toggleCartItemWholesale(productId: Long) {
        val product = activeProducts.value.find { it.productId == productId } ?: return
        val currentList = _cart.value.toMutableList()
        val index = currentList.indexOfFirst { it.productId == productId }
        if (index < 0) return
        val item = currentList[index]
        val currentTaxRate = _storeProfile.value.taxRatePercent

        if (item.isWholesale) {
            val retailPrice = product.sellPriceMinor
            val singleTax = ((retailPrice * currentTaxRate) / 100.0).roundToLong()
            val retailQty = maxOf(1L, item.quantity * item.unitMultiplier)
            currentList[index] = item.copy(
                name = product.name,
                unitPriceMinor = retailPrice,
                quantity = retailQty,
                unitName = product.unitName,
                isWholesale = false,
                costPriceMinor = product.costPriceMinor,
                unitMultiplier = 1L,
                lineTaxMinor = singleTax * retailQty,
            )
        } else {
            val multiplier = if (product.wholesaleUnitMultiplier > 1L) product.wholesaleUnitMultiplier else 1L
            val wholesalePrice = if (product.wholesalePriceMinor > 0) product.wholesalePriceMinor else product.sellPriceMinor * multiplier
            val packs = maxOf(1L, item.quantity / multiplier)
            val singleTax = ((wholesalePrice * currentTaxRate) / 100.0).roundToLong()
            currentList[index] = item.copy(
                name = "${product.name} (လက်ကား)",
                unitPriceMinor = wholesalePrice,
                quantity = packs,
                unitName = product.wholesaleUnitName,
                isWholesale = true,
                costPriceMinor = product.costPriceMinor * multiplier,
                unitMultiplier = multiplier,
                lineTaxMinor = singleTax * packs,
            )
        }
        _cart.value = currentList
        recalculateTotals(currentList)
    }

    /**
     * Add Roofing Sheet with Length (Feet) × Quantity (Sheets).
     * Returns null on success, or an error message if validation fails.
     */
    fun addRoofingSheetToCart(product: ProductEntity, lengthFeet: Long, sheetQty: Long): String? {
        if (lengthFeet <= 0L) {
            return "ပေအရှည်ကို ၁ ပေနှင့်အထက် ရွေးချယ်/ရိုက်ထည့်ပါ"
        }
        if (sheetQty <= 0L) {
            return "ချပ်ရေကို ၁ ချပ်နှင့်အထက် ရိုက်ထည့်ပါ"
        }

        val liveProduct = activeProducts.value.find { it.productId == product.productId } ?: product
        val availableStock = liveProduct.effectiveStock()
        val alreadyInCartQty = _cart.value
            .filter { it.productId == liveProduct.productId }
            .sumOf { it.effectiveQuantity * it.unitMultiplier.toDouble() }
        val remainingStock = (availableStock - alreadyInCartQty).coerceAtLeast(0.0)

        if (availableStock <= 0.0) {
            return "လက်ကျန်မလုံလောက်ပါ: လက်ကျန် 0 ချပ်ဖြစ်နေပါသည် (ပစ္စည်းစာရင်းတွင် Stock-In ထည့်ပါ)"
        }
        if (sheetQty.toDouble() > remainingStock + 1e-6) {
            return if (alreadyInCartQty > 0.0) {
                "လက်ကျန်မလုံလောက်ပါ: အော်ဒါထဲတွင် ${Money.formatQty(alreadyInCartQty)} ချပ်ရှိပြီးဖြစ်၍ ${Money.formatQty(remainingStock)} ချပ်သာ ထပ်ထည့်နိုင်ပါသည်"
            } else {
                "လက်ကျန်မလုံလောက်ပါ: စုစုပေါင်း ${Money.formatQty(availableStock)} ချပ်သာ ကျန်ရှိပါသည်"
            }
        }

        val pricePerSheet = try {
            Math.multiplyExact(liveProduct.sellPriceMinor, lengthFeet)
        } catch (_: ArithmeticException) {
            return "ပေအရှည် သို့မဟုတ် ဈေးနှုန်း တွက်ချက်မှု ပမာဏ ကြီးလွန်းနေပါသည်"
        }
        try {
            Math.multiplyExact(pricePerSheet, sheetQty)
        } catch (_: ArithmeticException) {
            return "စုစုပေါင်း ကျသင့်ငွေ ပမာဏ ကြီးလွန်းနေပါသည်"
        }
        val costPerSheet = try {
            Math.multiplyExact(liveProduct.costPriceMinor, lengthFeet)
        } catch (_: ArithmeticException) {
            liveProduct.costPriceMinor * lengthFeet
        }

        val currentList = _cart.value.toMutableList()
        val currentTaxRate = _storeProfile.value.taxRatePercent
        val existingIdx = currentList.indexOfFirst {
            it.productId == liveProduct.productId && it.isRoofingSheet && it.roofingLengthFeet == lengthFeet
        }

        if (existingIdx >= 0) {
            val existing = currentList[existingIdx]
            val newQty = existing.quantity + sheetQty
            val lineTax = ((pricePerSheet.toDouble() * newQty * currentTaxRate) / 100.0).roundToLong()
            currentList[existingIdx] = existing.copy(
                name = "${liveProduct.name} (${lengthFeet} ပေ x ${newQty} ချပ်)",
                unitPriceMinor = pricePerSheet,
                quantity = newQty,
                lineTaxMinor = lineTax,
                costPriceMinor = costPerSheet,
            )
        } else {
            val lineTax = ((pricePerSheet.toDouble() * sheetQty * currentTaxRate) / 100.0).roundToLong()
            currentList.add(
                CartItem(
                    productId = liveProduct.productId,
                    name = "${liveProduct.name} (${lengthFeet} ပေ x ${sheetQty} ချပ်)",
                    unitPriceMinor = pricePerSheet,
                    quantity = sheetQty,
                    lineDiscountMinor = 0,
                    lineTaxMinor = lineTax,
                    unitName = "ချပ်",
                    costPriceMinor = costPerSheet,
                    isRoofingSheet = true,
                    roofingLengthFeet = lengthFeet,
                )
            )
        }

        _cart.value = currentList
        recalculateTotals(currentList)
        dismissRoofingCalculator()
        setBanner("သွပ်ပြား (${lengthFeet} ပေ x $sheetQty ချပ်) ကို အော်ဒါထဲသို့ ထည့်ပြီးပါပြီ")
        return null
    }

    fun updateQuantity(productId: Long, quantity: Long, lineKey: String? = null) {
        updateQuantity(productId, quantity.toDouble(), lineKey)
    }

    fun updateQuantity(productId: Long, quantity: Double, lineKey: String? = null) {
        val currentList = _cart.value.toMutableList()
        val index = currentList.indexOfFirst {
            if (lineKey != null) it.lineKey == lineKey else it.productId == productId
        }
        if (index >= 0) {
            if (!quantity.isFinite() || quantity <= 0.0) {
                currentList.removeAt(index)
            } else {
                val existing = currentList[index]
                val product = activeProducts.value.find { it.productId == productId }
                if (product != null) {
                    val otherUsed = currentList.filterIndexed { i, item ->
                        i != index && item.productId == productId
                    }.sumOf { it.effectiveQuantity * it.unitMultiplier.toDouble() }
                    val maxAllowed = (product.effectiveStock() - otherUsed) / existing.unitMultiplier.coerceAtLeast(1L).toDouble()
                    if (quantity > maxAllowed + 1e-6) {
                        setBanner("လက်ကျန်မလုံလောက်ပါ: ${Money.formatQty(maxAllowed.coerceAtLeast(0.0))} ${existing.unitName} သာ ကျန်ရှိပါသည်")
                        return
                    }
                }
                val intQty = kotlin.math.ceil(quantity).toLong().coerceAtLeast(1L)
                val decQty = if (kotlin.math.abs(quantity - kotlin.math.round(quantity)) < 1e-6) null else quantity
                val currentTaxRate = _storeProfile.value.taxRatePercent

                if (existing.isRoofingSheet) {
                    val lengthFeet = existing.roofingLengthFeet
                    val effectivePrice = if (product != null && lengthFeet != null) {
                        try {
                            Math.multiplyExact(product.sellPriceMinor, lengthFeet)
                        } catch (_: ArithmeticException) {
                            existing.unitPriceMinor
                        }
                    } else {
                        existing.unitPriceMinor
                    }
                    val lineTax = ((effectivePrice.toDouble() * quantity * currentTaxRate) / 100.0).roundToLong()
                    val newGross = (effectivePrice.toDouble() * quantity).roundToLong()
                    val baseName = product?.name ?: existing.name.substringBefore(" (")
                    val updatedName = if (lengthFeet != null) {
                        "$baseName (${lengthFeet} ပေ x ${Money.formatQty(quantity)} ချပ်)"
                    } else {
                        existing.name
                    }
                    currentList[index] = existing.copy(
                        name = updatedName,
                        quantity = intQty,
                        quantityDecimal = decQty,
                        unitPriceMinor = effectivePrice,
                        lineTaxMinor = lineTax,
                        lineDiscountMinor = existing.lineDiscountMinor.coerceIn(0L, newGross),
                        isWholesale = false,
                    )
                } else {
                    val isWholesale = product != null && product.wholesaleMinQty > 0 && quantity >= product.wholesaleMinQty && product.wholesalePriceMinor > 0
                    val effectivePrice = if (isWholesale) product!!.wholesalePriceMinor else (product?.sellPriceMinor ?: existing.unitPriceMinor)
                    val lineTax = ((effectivePrice.toDouble() * quantity * currentTaxRate) / 100.0).roundToLong()
                    val newGross = (effectivePrice.toDouble() * quantity).roundToLong()
                    currentList[index] = existing.copy(
                        quantity = intQty,
                        quantityDecimal = decQty,
                        unitPriceMinor = effectivePrice,
                        lineTaxMinor = lineTax,
                        lineDiscountMinor = existing.lineDiscountMinor.coerceIn(0L, newGross),
                        isWholesale = isWholesale,
                    )
                }
            }
            _cart.value = currentList
            recalculateTotals(currentList)
        }
    }

    fun removeFromCart(productId: Long, lineKey: String? = null) {
        val currentList = if (lineKey != null) {
            _cart.value.filter { it.lineKey != lineKey }
        } else {
            _cart.value.filter { it.productId != productId }
        }
        _cart.value = currentList
        recalculateTotals(currentList)
    }

    fun applyDiscount(productId: Long, discountAmountMinor: Long, lineKey: String? = null) {
        val currentList = _cart.value.toMutableList()
        val index = currentList.indexOfFirst {
            if (lineKey != null) it.lineKey == lineKey else it.productId == productId
        }
        if (index >= 0) {
            val existing = currentList[index]
            val maxDiscount = existing.grossAmountMinor
            val safeDiscount = discountAmountMinor.coerceIn(0, maxDiscount)
            currentList[index] = existing.copy(lineDiscountMinor = safeDiscount)
            _cart.value = currentList
            recalculateTotals(currentList)
        }
    }

    fun clearCart() {
        _cart.value = emptyList()
        _totals.value = CartTotals(0, 0, 0, 0)
    }

    private fun recalculateTotals(items: List<CartItem>) {
        if (items.isEmpty()) {
            _totals.value = CartTotals(0, 0, 0, 0)
            return
        }
        when (val res = calculateTotals(items)) {
            is TotalsResult.Ok -> _totals.value = res.totals
            is TotalsResult.Invalid -> {
                setBanner("တွက်ချက်မှု အမှား: ${res.reason}")
            }
        }
    }

    fun checkout(
        paymentMethod: String,
        tenderedMinor: Long,
        deliveryFeeMinor: Long = 0L,
        selectedCustomer: CustomerEntity? = null,
        splitCashMinor: Long = 0L,
        splitDigitalMinor: Long = 0L,
        pickupStatus: String = com.example.offlinepos.data.local.PickupStatus.PICKED_UP,
        expectedPickupDate: String? = null,
        pickupNote: String? = null,
        customCustomerName: String? = null,
        onComplete: (Boolean, String) -> Unit,
    ) {
        val cartItems = _cart.value
        if (cartItems.isEmpty()) {
            onComplete(false, "အော်ဒါထဲတွင် ပစ္စည်းမရှိပါ")
            return
        }
        val currentTotals = totalsWithDeliveryFee(deliveryFeeMinor)
        val isCredit = paymentMethod == "CREDIT"
        if (!isCredit && tenderedMinor < currentTotals.totalMinor) {
            onComplete(false, "ပေးငွေ မလုံလောက်ပါ")
            return
        }

        if (isCredit && selectedCustomer == null) {
            onComplete(false, "အကြွေးအရောင်းအတွက် ဝယ်သူကို ရွေးချယ်ပေးပါ")
            return
        }

        val resolvedCustomerName = selectedCustomer?.name ?: customCustomerName?.trim()?.ifBlank { null }

        viewModelScope.launch {
            val paymentRequest = PaymentRequest(
                method = paymentMethod,
                tenderedMinor = tenderedMinor,
                deliveryFeeMinor = deliveryFeeMinor,
                authorizationState = "APPROVED",
                providerReference = if (paymentMethod == "CASH") null else "TXN-${System.currentTimeMillis()}",
                manualRecorded = false,
                pickupStatus = pickupStatus,
                expectedPickupDate = expectedPickupDate,
                pickupNote = pickupNote,
                customerName = resolvedCustomerName,
                customerId = selectedCustomer?.customerId,
            )

            when (val result = checkoutRepo.checkout(cartItems, paymentRequest, _actor.value)) {
                is CheckoutResult.Committed -> {
                    if (storeConfig.isStaffClientMode() && storeConfig.getLastConnectedServerUrl().isNotBlank()) {
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            "offlinepos-outbox-sync",
                            ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<SyncWorker>()
                                .setConstraints(SyncWorker.constraints())
                                .setBackoffCriteria(SyncWorker.backoffPolicy, java.time.Duration.ofSeconds(30))
                                .build(),
                        )
                    } else {
                        WorkManager.getInstance(context).cancelUniqueWork("offlinepos-outbox-sync")
                    }
                    val items = cartItems.map { item ->
                        val effQty = item.effectiveQuantity
                        val intQty = kotlin.math.ceil(effQty).toLong().coerceAtLeast(1L)
                        SaleItemEntity(
                            saleId = result.saleId,
                            productId = item.productId,
                            productNameSnapshot = item.name,
                            unitPriceMinor = item.unitPriceMinor,
                            quantity = intQty,
                            lineDiscountMinor = item.lineDiscountMinor,
                            lineTaxMinor = item.lineTaxMinor,
                            lineTotalMinor = item.grossAmountMinor - item.lineDiscountMinor + item.lineTaxMinor,
                            unitName = item.unitName,
                            quantityDecimal = effQty,
                        )
                    }

                    // Handle Customer Credit Debt ledger
                    if (isCredit && selectedCustomer != null) {
                        val unpaidDebt = (currentTotals.totalMinor - tenderedMinor).coerceAtLeast(0L)
                        db.customerDao().addDebt(selectedCustomer.customerId, unpaidDebt)
                        db.customerDao().insertDebtTransaction(
                            DebtTransactionEntity(
                                customerId = selectedCustomer.customerId,
                                saleId = result.saleId,
                                type = "CREDIT_SALE",
                                amountMinor = unpaidDebt,
                                remainingBalanceMinor = selectedCustomer.currentDebtMinor + unpaidDebt,
                                note = "အကြွေးအရောင်း (Sale #${result.saleId.take(8)})",
                                cashierId = _actor.value.userId
                            )
                        )
                    }

                    val dateStr = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
                    val todayYmd = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                    val todaySalesCount = salesHistory.value.count { it.businessDate == todayYmd } + 1
                    val autoVoucherNo = com.example.offlinepos.domain.VoucherHelper.formatVoucherNumber(System.currentTimeMillis(), todaySalesCount)

                    val receiptData = ReceiptData(
                        saleId = result.saleId,
                        businessDate = dateStr,
                        items = items,
                        totals = currentTotals,
                        paymentMethod = paymentMethod,
                        tenderedMinor = tenderedMinor,
                        changeMinor = result.changeMinor,
                        timestampEpochMs = System.currentTimeMillis(),
                        cashierId = _actor.value.userId,
                        deviceId = deviceId,
                        customerName = resolvedCustomerName,
                        splitCashMinor = splitCashMinor,
                        splitDigitalMinor = splitDigitalMinor,
                        voucherNo = autoVoucherNo,
                        pickupStatus = pickupStatus,
                        expectedPickupDate = expectedPickupDate,
                        pickupNote = pickupNote,
                    )

                    _receipt.value = receiptData
                    if (ThermalPrinterManager.isAutoPrintEnabled(context)) {
                        viewModelScope.launch {
                            val defaultTmpl = defaultReceiptTemplate.value
                            if (defaultTmpl != null) {
                                ThermalPrinterManager.printCustomReceipt(context, receiptData, _storeProfile.value, defaultTmpl)
                            } else {
                                ThermalPrinterManager.printReceipt(context, receiptData, _storeProfile.value)
                            }
                        }
                    }
                    val cartProductIds = cartItems.map { it.productId }.distinct()
                    val selectedCustId = selectedCustomer?.customerId
                    clearCart()
                    if (Firebase.auth.currentUser != null) {
                        viewModelScope.launch(Dispatchers.IO) {
                            val committedSale = db.checkoutDao().getAllSales().find { it.saleId == result.saleId }
                            if (committedSale != null) {
                                val committedItems = db.checkoutDao().getItemsForSale(result.saleId)
                                val committedPayment = db.checkoutDao().getPaymentForSale(result.saleId)
                                val updatedProds = cartProductIds.mapNotNull { db.productDao().findById(it) }
                                val updatedCust = selectedCustId?.let { db.customerDao().getCustomerById(it) }
                                com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.syncSaleBundleAsync(
                                    context = context,
                                    db = db,
                                    sale = committedSale,
                                    items = committedItems,
                                    payment = committedPayment,
                                    updatedProducts = updatedProds,
                                    updatedCustomer = updatedCust,
                                    scope = viewModelScope,
                                )
                            }
                        }
                    }
                    val successMsg = if (isCredit) {
                        "အကြွေးအရောင်း မှတ်တမ်းတင်ပြီးပါပြီ (ဝယ်သူ: ${selectedCustomer?.name})"
                    } else {
                        "အရောင်းအောင်မြင်ပါသည်! ပြန်အမ်းငွေ: %,d Ks".format(result.changeMinor)
                    }
                    onComplete(true, successMsg)
                }
                is CheckoutResult.Rejected -> {
                    onComplete(false, result.reason)
                }
            }
        }
    }

    fun markSaleAsPickedUp(saleId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.checkoutDao().updatePickupStatus(saleId, com.example.offlinepos.data.local.PickupStatus.PICKED_UP)
            withContext(Dispatchers.Main) {
                setBanner("📦 ပစ္စည်း ထုတ်ပေးပြီးကြောင်း အောင်မြင်စွာ မှတ်တမ်းတင်ပြီးပါပြီ")
            }
            triggerAutoDriveSync("Mark Picked Up ($saleId)")
        }
    }

    // AI features are available directly; this app intentionally has no PIN system.
    // Google Account Backup State
    private val _googleAccount = MutableStateFlow(storeConfig.getGoogleAccount())
    val googleAccount: StateFlow<String?> = _googleAccount.asStateFlow()

    private val _lastGoogleBackupTime = MutableStateFlow(storeConfig.getLastGoogleBackupTime())
    val lastGoogleBackupTime: StateFlow<Long> = _lastGoogleBackupTime.asStateFlow()
    private val driveSyncManager = GoogleDriveSyncManager(context.applicationContext)

    private fun googleSignInOptions(): GoogleSignInOptions {
        val builder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(
                Scope(GoogleOAuthManager.SCOPE_DRIVE_APPDATA),
                Scope(GoogleOAuthManager.SCOPE_DRIVE_FILE)
            )
        val cid = GoogleOAuthManager.getClientId(context)
        if (cid.isNotBlank()) {
            builder.requestIdToken(cid)
            builder.requestServerAuthCode(cid, false)
        }
        return builder.build()
    }

    fun googleSignInIntent(): Intent {
        val options = googleSignInOptions()
        return GoogleSignIn.getClient(context, options).signInIntent
    }

    fun googleAccountPickerIntent(): Intent {
        return AccountPicker.newChooseAccountIntent(
            AccountPicker.AccountChooserOptions.Builder()
                .setAllowableAccountsTypes(listOf("com.google"))
                .build()
        )
    }

    fun handleGoogleSignInResult(data: Intent?): Boolean {
        return try {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            val account = task.getResult(ApiException::class.java)
            val email = account.email.orEmpty()
            val serverAuthCode = account.serverAuthCode
            if (!serverAuthCode.isNullOrBlank()) {
                viewModelScope.launch(Dispatchers.IO) {
                    GoogleOAuthManager(context).exchangeAuthorizationCode(serverAuthCode)
                }
            }
            if (email.isNotBlank()) {
                connectGoogleAccount(email)
                triggerAutoDriveSync("Google Sign-In Connect")
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getGoogleOAuthConsentUrl(): String {
        return GoogleOAuthManager(context).buildConsentUrl(loginHint = _googleAccount.value)
    }

    fun exchangeManualOAuthCode(code: String, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = GoogleOAuthManager(context).exchangeAuthorizationCode(code)
            withContext(Dispatchers.Main) {
                if (result.isSuccess) {
                    val email = result.getOrNull() ?: "Google Account"
                    connectGoogleAccount(email)
                    triggerAutoDriveSync("Manual OAuth Code Exchange")
                    onResult(true, "Google OAuth ချိတ်ဆက်မှု အောင်မြင်ပါသည် ($email)")
                } else {
                    val msg = result.exceptionOrNull()?.localizedMessage ?: "ကုတ် မမှန်ကန်ပါ"
                    onResult(false, "OAuth Code မမှန်ကန်ပါ: $msg")
                }
            }
        }
    }

    // App Appearance: Theme Mode State Flow
    private val _themeMode = MutableStateFlow(storeConfig.getThemeMode())
    val themeMode: StateFlow<StoreConfig.ThemeMode> = _themeMode.asStateFlow()

    fun setThemeMode(mode: StoreConfig.ThemeMode) {
        storeConfig.setThemeMode(mode)
        _themeMode.value = mode
    }

    // Sales & Inventory Preferences
    val currencySymbol = MutableStateFlow(storeConfig.getCurrencySymbol())
    fun setCurrencySymbol(sym: String) {
        storeConfig.setCurrencySymbol(sym)
        currencySymbol.value = sym
    }

    val isLowStockAlertEnabled = MutableStateFlow(storeConfig.isLowStockAlertEnabled())
    fun setLowStockAlertEnabled(enabled: Boolean) {
        storeConfig.setLowStockAlertEnabled(enabled)
        isLowStockAlertEnabled.value = enabled
    }

    val isPasscodeLockEnabled = MutableStateFlow(storeConfig.isPasscodeLockEnabled())
    fun setPasscodeLockEnabled(enabled: Boolean) {
        storeConfig.setPasscodeLockEnabled(enabled)
        isPasscodeLockEnabled.value = enabled
    }

    val authRecoveryIntent: StateFlow<Intent?> = RealtimeDriveSyncCoordinator.authRecoveryIntent

    fun clearAuthRecoveryIntent() {
        RealtimeDriveSyncCoordinator.clearAuthRecoveryIntent()
    }

    fun syncGoogleDriveNow(onComplete: (Boolean, String) -> Unit) {
        val email = _googleAccount.value
        if (email.isNullOrBlank()) {
            onComplete(false, "Google Account ကို အရင်ချိတ်ဆက်ပါ")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val recordResult = RecordLevelSyncManager(context.applicationContext).sync(email)
            val snapshotResult = driveSyncManager.uploadLatestBackup(email)
            withContext(Dispatchers.Main) {
                if (recordResult.isSuccess && snapshotResult.isSuccess) {
                    recordGoogleBackupSuccess()
                    val count = recordResult.getOrNull() ?: 0
                    onComplete(true, "Google Drive သို့ အောင်မြင်စွာ Two-way Sync & Backup ပြုလုပ်ပြီးပါပြီ ($count records)")
                } else {
                    val ex = recordResult.exceptionOrNull() ?: snapshotResult.exceptionOrNull()
                    val msg = when (ex) {
                        is UserRecoverableAuthException -> "Google Drive အသုံးပြုခွင့် ခွင့်ပြုချက် (Permission) အတည်ပြုရန် လိုအပ်ပါသည်"
                        else -> "Google Drive Sync မအောင်မြင်ပါ: ${ex?.localizedMessage ?: "စစ်ဆေးရန်လိုပါသည်"}"
                    }
                    onComplete(false, msg)
                }
            }
        }
    }

    /**
     * Diagnostic tool to test connection to Google Drive API step-by-step
     */
    fun testGoogleDriveConnection(onComplete: (Boolean, String) -> Unit) {
        val email = _googleAccount.value
        if (email.isNullOrBlank()) {
            onComplete(false, "Google Account ကို အရင်ချိတ်ဆက်ထားရန် လိုအပ်ပါသည်")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 1. Check Internet connection
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                val activeNetwork = cm?.activeNetwork
                val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
                val hasInternet = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

                if (!hasInternet) {
                    withContext(Dispatchers.Main) {
                        onComplete(false, "အင်တာနက် လိုင်းမမိပါ (Wi-Fi သို့မဟုတ် Mobile Data ဖွင့်ထားခြင်း ရှိ/မရှိ စစ်ဆေးပါ)")
                    }
                    return@launch
                }

                // 2. Fetch Access Token
                val token = GoogleOAuthManager(context).getValidAccessToken(email)
                if (token.isBlank()) {
                    withContext(Dispatchers.Main) {
                        onComplete(false, "Google OAuth Access Token မရရှိပါ (Google Sign-In သို့မဟုတ် Browser ဖြင့် ပြန်လည် ခွင့်ပြုပါ)")
                    }
                    return@launch
                }

                // 3. Test Google Drive API endpoint
                val url = java.net.URL("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=1&fields=files(id,name)")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 15000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/json")
                }

                val code = conn.responseCode
                val responseBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                conn.disconnect()

                withContext(Dispatchers.Main) {
                    when (code) {
                        in 200..299 -> {
                            onComplete(true, "✓ Google Drive API ချိတ်ဆက်မှု အောင်မြင်ပါသည် (အင်တာနက်နှင့် ခွင့်ပြုချက် အားလုံး အဆင်ပြေပါသည်)")
                        }
                        401 -> {
                            onComplete(false, "⚠️ OAuth Token သက်တမ်းကုန်နေပါသည် (HTTP 401: ပြန်လည် Login ဝင်ပါ)")
                        }
                        403 -> {
                            if (responseBody.contains("disabled", ignoreCase = true) || responseBody.contains("not been used", ignoreCase = true)) {
                                onComplete(false, "⚠️ Google Cloud Console တွင် 'Google Drive API' ကို မဖွင့်ရသေးပါ (Google Cloud > APIs & Services > Library တွင် Enable ပြုလုပ်ပေးပါ)")
                            } else {
                                onComplete(false, "⚠️ Google Drive အသုံးပြုခွင့် ကန့်သတ်ချက် (HTTP 403: $responseBody)")
                            }
                        }
                        else -> {
                            onComplete(false, "⚠️ Google Drive ချိတ်ဆက်မှု အဆင်မပြေပါ (HTTP $code: $responseBody)")
                        }
                    }
                }
            } catch (authEx: com.google.android.gms.auth.UserRecoverableAuthException) {
                RealtimeDriveSyncCoordinator.setAuthRecoveryIntent(authEx.intent)
                withContext(Dispatchers.Main) {
                    onComplete(false, "⚠️ Google Drive ခွင့်ပြုချက် (Permission) အတည်ပြုရန် လိုအပ်ပါသည် ('ခွင့်ပြုချက် အတည်ပြုမည်' ကို နှိပ်ပါ)")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val msg = e.localizedMessage ?: e.message ?: "စစ်ဆေး၍မရပါ"
                    if (e is java.net.UnknownHostException || e is java.net.SocketTimeoutException) {
                        onComplete(false, "⏳ အင်တာနက် လိုင်းမငြိမ်ပါ သို့မဟုတ် googleapis.com သို့ ချိတ်မရပါ: $msg")
                    } else {
                        onComplete(false, "⚠️ စစ်ဆေးမှု မအောင်မြင်ပါ: $msg")
                    }
                }
            }
        }
    }

    fun restoreFromGoogleDrive(onComplete: (Boolean, String) -> Unit) {
        val email = _googleAccount.value
        if (email.isNullOrBlank()) {
            onComplete(false, "Google Account ကို အရင်ချိတ်ဆက်ပါ")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 1. Two-way record merge sync first to sync latest records
                val recordResult = RecordLevelSyncManager(context.applicationContext).sync(email)

                // 2. Also download latest backup database snapshot if available
                val targetFile = File(context.cacheDir, "drive_restore_snapshot.db")
                val downloadResult = driveSyncManager.downloadLatestBackup(email, targetFile)

                val mergedCount = recordResult.getOrNull() ?: 0
                if (downloadResult.isSuccess && targetFile.exists() && targetFile.length() > 0) {
                    // Re-merge from snapshot to ensure 100% receipt history
                    val uri = Uri.fromFile(targetFile)
                    mergeDatabaseWithReceiptsAndProducts(uri) { ok, msg ->
                        targetFile.delete()
                        recordGoogleBackupSuccess()
                        onComplete(true, "Google Drive မှ ဘောင်ချာမှတ်တမ်းများနှင့် အချက်အလက်များကို အောင်မြင်စွာ ရယူပေါင်းစပ်ပြီးပါပြီ")
                    }
                } else if (recordResult.isSuccess) {
                    recordGoogleBackupSuccess()
                    withContext(Dispatchers.Main) {
                        onComplete(true, "Google Drive မှ အချက်အလက် $mergedCount ခုကို အောင်မြင်စွာ Two-way Sync ပြုလုပ်ပြီးပါပြီ")
                    }
                } else {
                    val ex = recordResult.exceptionOrNull() ?: downloadResult.exceptionOrNull()
                    val msg = when (ex) {
                        is UserRecoverableAuthException -> "Google Drive ခွင့်ပြုချက် (Permission) အတည်ပြုရန် လိုအပ်ပါသည်"
                        else -> "Google Drive မှ ဒေတာရယူခြင်း မအောင်မြင်ပါ: ${ex?.localizedMessage ?: "စစ်ဆေးပါ"}"
                    }
                    withContext(Dispatchers.Main) {
                        onComplete(false, msg)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onComplete(false, "Google Drive Restore မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    val isDriveSyncing: StateFlow<Boolean> = RealtimeDriveSyncCoordinator.isSyncing
    val driveSyncStatus: StateFlow<String?> = RealtimeDriveSyncCoordinator.syncStatus

    // Firebase Auth & Cloud Firestore Sync
    val firebaseUser: StateFlow<com.google.firebase.auth.FirebaseUser?> = com.example.offlinepos.firebase.FirebaseAuthManager.currentUser
    val isFirebaseSigningIn: StateFlow<Boolean> = com.example.offlinepos.firebase.FirebaseAuthManager.isSigningIn
    val firebaseAuthError: StateFlow<String?> = com.example.offlinepos.firebase.FirebaseAuthManager.authError
    val isFirestoreSyncing: StateFlow<Boolean> = com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.isSyncing
    val firestoreSyncStatus: StateFlow<String?> = com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.syncStatus
    val lastFirestoreSyncTime: StateFlow<Long> = com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.lastSyncTimeEpochMs

    fun signInWithGoogle(activity: android.app.Activity, onComplete: (Boolean, String?) -> Unit = { _, _ -> }) {
        com.example.offlinepos.firebase.FirebaseAuthManager.signInWithGoogle(activity, viewModelScope) { success, err ->
            if (success) {
                val email = com.example.offlinepos.firebase.FirebaseAuthManager.currentUser.value?.email ?: ""
                setBanner("✓ Google Account ($email) ဖြင့် Firebase Login အောင်မြင်ပါသည် — Cloud Sync စတင်နေပါသည်")
                triggerFirestoreSync("Google Sign-In Success")
            } else {
                val shortSummary = err?.lineSequence()?.firstOrNull()?.take(110) ?: "ထပ်မံကြိုးစားပါ"
                setBanner("⚠️ $shortSummary")
            }
            onComplete(success, err)
        }
    }

    fun clearFirebaseAuthError() {
        com.example.offlinepos.firebase.FirebaseAuthManager.clearError()
    }

    fun signOutGoogle(activity: android.app.Activity? = null) {
        com.example.offlinepos.firebase.FirebaseAuthManager.signOut(context, viewModelScope) {
            setBanner("Google Account မှ ထွက်ပြီးပါပြီ")
        }
    }

    fun triggerFirestoreSync(reason: String = "Manual Sync") {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.syncAll(
                    context = context,
                    db = db,
                    storeName = _storeProfile.value.storeName,
                    storeConfig = storeConfig,
                    reason = reason,
                )
            }
            setBanner(res.message)
        }
    }

    fun restoreFromFirebase(replaceLocal: Boolean = true, onComplete: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.restoreAll(
                    context = context,
                    db = db,
                    storeConfig = storeConfig,
                    replaceLocal = replaceLocal,
                )
            }
            if (res.success) {
                _storeProfile.value = storeConfig.getProfile()
                currencySymbol.value = storeConfig.getCurrencySymbol()
            }
            setBanner(res.message)
            onComplete(res.success, res.message)
        }
    }

    // Automated Telegram & Viber Bot Reporting Methods
    suspend fun buildDailyReportData(
        cashSales: Long? = null,
        digitalSales: Long? = null,
        creditSales: Long? = null,
        expense: Long? = null,
        expectedCash: Long? = null,
        actualCash: Long? = null,
        diff: Long? = null
    ): DailyReportData = withContext(Dispatchers.IO) {
        val startOfToday = getStartOfToday()
        val allSales = salesHistory.value.filter { it.createdAtEpochMs >= startOfToday && it.status != com.example.offlinepos.data.local.SaleStatus.VOIDED }
        val billsCount = allSales.size
        val totalSalesMinor = allSales.sumOf { it.totalMinor }
        val cashMinor = cashSales ?: allSales.filter { it.paymentMethod == "CASH" }.sumOf { it.totalMinor }
        val digitalMinor = digitalSales ?: allSales.filter { it.paymentMethod == "DIGITAL" }.sumOf { it.totalMinor }
        val creditMinor = creditSales ?: allSales.filter { it.paymentMethod == "CREDIT" }.sumOf { it.totalMinor }
        val expenseMinor = expense ?: 0L

        // Calculate Cost of Goods Sold for profit
        var totalCostMinor = 0L
        val activeProds = allProducts.value.associateBy { it.productId }
        for (sale in allSales) {
            val items = db.checkoutDao().getItemsForSale(sale.saleId)
            for (item in items) {
                val prod = activeProds[item.productId]
                val unitCost = prod?.costPriceMinor ?: 0L
                totalCostMinor += (unitCost.toDouble() * item.effectiveQuantity()).roundToLong()
            }
        }
        val totalProfitMinor = (totalSalesMinor - totalCostMinor - expenseMinor).coerceAtLeast(0L)

        // Low stock products
        val lowStock = activeProducts.value
            .filter { it.isActive && it.effectiveStock() <= it.lowStockThreshold }
            .sortedBy { it.effectiveStock() }
            .map { it.name to it.stockQuantity }

        DailyReportData(
            storeName = _storeProfile.value.storeName,
            cashierName = _actor.value.userId,
            totalSalesMinor = totalSalesMinor,
            totalProfitMinor = totalProfitMinor,
            totalBillsCount = billsCount,
            cashSalesMinor = cashMinor,
            digitalSalesMinor = digitalMinor,
            creditSalesMinor = creditMinor,
            expensesMinor = expenseMinor,
            expectedCashMinor = expectedCash ?: cashMinor,
            actualCashMinor = actualCash ?: cashMinor,
            differenceMinor = diff ?: 0L,
            lowStockItems = lowStock
        )
    }

    fun dispatchDailyReportNow(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val report = buildDailyReportData()
                val summary = DailyReportBotNotifier.dispatchDailyClosingReport(context, report)
                withContext(Dispatchers.Main) {
                    onResult(true, "သတင်းပို့မှု အခြေအနေ: $summary")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "သတင်းပို့မရပါ: ${e.message}")
                }
            }
        }
    }

    fun testTelegramBot(token: String, chatId: String, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val storeName = _storeProfile.value.storeName
            val text = "🔔 <b>[$storeName] Telegram Bot ချိတ်ဆက်မှု အောင်မြင်ပါသည်!</b>\nနေ့စဉ် ဆိုင်ပိတ်ချိန်တိုင်း အရောင်း၊ အမြတ်ငွေနှင့် လက်ကျန်နည်းပစ္စည်း အစီရင်ခံစာကို ဤနေရာသို့ အလိုအလျောက် ပေးပို့ပေးပါမည်။"
            val res = DailyReportBotNotifier.sendTelegramMessage(token, chatId, text)
            withContext(Dispatchers.Main) { onResult(res.first, res.second) }
        }
    }

    fun testViberBot(token: String, receiverId: String, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val storeName = _storeProfile.value.storeName
            val text = "🔔 [$storeName] Viber Bot ချိတ်ဆက်မှု အောင်မြင်ပါသည်!\nနေ့စဉ် ဆိုင်ပိတ်ချိန်တိုင်း အရောင်း၊ အမြတ်ငွေနှင့် လက်ကျန်နည်းပစ္စည်း အစီရင်ခံစာကို အလိုအလျောက် ပေးပို့ပေးပါမည်။"
            val res = DailyReportBotNotifier.sendViberMessage(token, receiverId, text)
            withContext(Dispatchers.Main) { onResult(res.first, res.second) }
        }
    }

    /**
     * Real-time Firebase Firestore Auto-Sync trigger.
     * Runs in a background coroutine if online, and queues with WorkManager for offline resilience.
     */
    fun triggerAutoDriveSync(reason: String = "Data Change") {
        triggerFirebaseRealtimeSync(reason)
    }

    fun triggerFirebaseRealtimeSync(reason: String = "Data Change") {
        com.example.offlinepos.firebase.FirebaseFirestoreSyncManager.triggerRealtimeSync(
            context = context,
            db = db,
            storeName = _storeProfile.value.storeName,
            storeConfig = storeConfig,
            reason = reason,
        )
    }

    private fun enqueueGoogleDriveSync(reason: String = "Auto Sync") {
        triggerFirebaseRealtimeSync(reason)
    }

    fun connectGoogleAccount(email: String) {
        val trimmed = email.trim()
        if (trimmed.contains("@")) {
            storeConfig.setGoogleAccount(trimmed)
            _googleAccount.value = trimmed
            setBanner("Google အကောင့် ($trimmed) ဖြင့် ချိတ်ဆက်ပြီးပါပြီ")
            triggerAutoDriveSync("Initial Connect")
        } else {
            setBanner("မှန်ကန်သော Google Email လိပ်စာ ရိုက်ထည့်ပါ")
        }
    }

    fun disconnectGoogleAccount() {
        storeConfig.clearGoogleAccount()
        _googleAccount.value = null
        WorkManager.getInstance(context).cancelUniqueWork("google-drive-sync-queue")
        WorkManager.getInstance(context).cancelUniqueWork("google-drive-sync-now")
        GoogleSignIn.getClient(context, googleSignInOptions()).signOut()
        GoogleOAuthManager(context).clearTokens()
        setBanner("Google အကောင့် ချိတ်ဆက်မှု ဖြုတ်ပြီးပါပြီ")
    }

    fun recordGoogleBackupSuccess() {
        val now = System.currentTimeMillis()
        storeConfig.setLastGoogleBackupTime(now)
        _lastGoogleBackupTime.value = now
    }

    fun updateProduct(product: ProductEntity, onComplete: ((Boolean, String) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val updated = product.copy(updatedAtEpochMs = System.currentTimeMillis())
                val rows = db.productDao().update(updated)
                withContext(Dispatchers.Main) {
                    if (rows > 0) {
                        setBanner("'${product.name}' ၏ အချက်အလက်များကို အောင်မြင်စွာ ပြင်ဆင်ပြီးပါပြီ")
                        triggerAutoDriveSync("Update Product (${product.name})")
                        onComplete?.invoke(true, "အောင်မြင်စွာ ပြင်ဆင်ပြီးပါပြီ")
                    } else {
                        setBanner("ပြင်ဆင်မှု မအောင်မြင်ပါ")
                        onComplete?.invoke(false, "ပြင်ဆင်မှု မအောင်မြင်ပါ")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setBanner("အမှားဖြစ်ပေါ်ပါသည်: ${e.localizedMessage}")
                    onComplete?.invoke(false, e.localizedMessage ?: "Unknown error")
                }
            }
        }
    }

    fun moveProductsToGroup(
        productIds: List<Long>,
        targetGroup: String,
        onComplete: ((Boolean, String) -> Unit)? = null,
    ) {
        val cleanGroup = targetGroup.trim()
        if (cleanGroup.isBlank()) {
            val msg = "ပြောင်းရွေ့မည့် Group အမည်ကို ရွေးချယ် သို့မဟုတ် ရိုက်ထည့်ပါ"
            setBanner(msg)
            onComplete?.invoke(false, msg)
            return
        }
        val distinctIds = productIds.distinct()
        if (distinctIds.isEmpty()) {
            val msg = "ပြောင်းရွေ့မည့် ကုန်ပစ္စည်း မရွေးချယ်ရသေးပါ"
            setBanner(msg)
            onComplete?.invoke(false, msg)
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val now = System.currentTimeMillis()
                var updatedRows = 0
                distinctIds.chunked(500).forEach { chunk ->
                    updatedRows += db.productDao().moveProductsToCategory(
                        productIds = chunk,
                        newCategory = cleanGroup,
                        now = now,
                    )
                }
                withContext(Dispatchers.Main) {
                    if (updatedRows > 0) {
                        val msg = "ကုန်ပစ္စည်း $updatedRows မျိုးကို '$cleanGroup' Group ထဲသို့ ပြောင်းရွေ့ပြီးပါပြီ"
                        setBanner(msg)
                        triggerAutoDriveSync("Move $updatedRows products to group $cleanGroup")
                        onComplete?.invoke(true, msg)
                    } else {
                        val msg = "Group ပြောင်းရွေ့မှု မအောင်မြင်ပါ"
                        setBanner(msg)
                        onComplete?.invoke(false, msg)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val msg = "Group ပြောင်းရွေ့ရာတွင် အမှားဖြစ်ပေါ်ပါသည်: ${e.localizedMessage}"
                    setBanner(msg)
                    onComplete?.invoke(false, msg)
                }
            }
        }
    }

    // Customer CRM & Debt
    fun createCustomer(name: String, phone: String, address: String, creditLimit: Long, dueDateEpochMs: Long? = null, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val customer = CustomerEntity(
                    name = name,
                    phone = phone,
                    address = address,
                    creditLimitMinor = creditLimit,
                    currentDebtMinor = 0L,
                    creditDueDateEpochMs = dueDateEpochMs,
                    createdAtEpochMs = System.currentTimeMillis()
                )
                db.customerDao().insertCustomer(customer)
                withContext(Dispatchers.Main) {
                    triggerAutoDriveSync("New Customer ($name)")
                    onResult(true, "ဝယ်သူ '$name' ကို စာရင်းသွင်းပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "ဝယ်သူသွင်းခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    fun recordRepayment(customerId: Long, amount: Long, note: String, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.customerDao().recordRepayment(customerId, amount, note, _actor.value.userId)
                withContext(Dispatchers.Main) {
                    triggerAutoDriveSync("Debt Repayment")
                    onResult(true, "အကြွေးဆပ်ငွေ %,d Ks လက်ခံပြီးပါပြီ".format(amount))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "အကြွေးဆပ်ငွေမှတ်တမ်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    fun getCustomerTransactions(customerId: Long) = db.customerDao().observeTransactionsForCustomer(customerId)

    fun deleteCustomer(customerId: Long, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.customerDao().deleteCustomer(customerId)
                RecordLevelSyncManager(context.applicationContext).recordTombstone(db, "customers", customerId.toString())
                withContext(Dispatchers.Main) {
                    onResult(true, "ဝယ်သူအချက်အလက်ကို အောင်မြင်စွာ ဖျက်ပစ်ပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "ဖျက်ပစ်ခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    // Supplier Management Functions
    fun saveSupplier(supplier: SupplierEntity, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (supplier.supplierId == 0L) {
                    db.supplierDao().insertSupplier(supplier)
                    withContext(Dispatchers.Main) {
                        onResult(true, "ကုန်သွင်းသူ '${supplier.name}' အား စာရင်းသွင်းပြီးပါပြီ")
                    }
                } else {
                    db.supplierDao().updateSupplier(supplier)
                    withContext(Dispatchers.Main) {
                        onResult(true, "ကုန်သွင်းသူ '${supplier.name}' အချက်အလက်များ အပ်ဒိတ်လုပ်ပြီးပါပြီ")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "အမှား: ${e.message}")
                }
            }
        }
    }

    fun deleteSupplier(supplierId: Long, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.supplierDao().deleteSupplierById(supplierId)
                withContext(Dispatchers.Main) {
                    onResult(true, "ကုန်သွင်းသူအား စာရင်းမှ ပယ်ဖျက်ပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "အမှား: ${e.message}")
                }
            }
        }
    }

    // Receipt Template Builder Functions
    fun saveReceiptTemplate(template: ReceiptTemplateEntity, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.receiptTemplateDao().insertOrUpdate(template)
                withContext(Dispatchers.Main) {
                    onResult(true, "ပြေစာပုံစံ '${template.name}' အား အောင်မြင်စွာ သိမ်းဆည်းပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "အမှား: ${e.message}")
                }
            }
        }
    }

    fun setDefaultReceiptTemplate(templateId: Int, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.receiptTemplateDao().setDefaultTemplate(templateId)
                withContext(Dispatchers.Main) {
                    onResult(true, "Template #$templateId အား Default အဖြစ် သတ်မှတ်ပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "အမှား: ${e.message}")
                }
            }
        }
    }

    fun exportProductsCsv(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val csv = buildString {
                    append(ProductCsv.HEADER).append('\n')
                    activeProducts.value.forEach { append(ProductCsv.encode(it)).append('\n') }
                }
                context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
                withContext(Dispatchers.Main) { setBanner("Product CSV export ပြီးပါပြီ") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { setBanner("CSV export မအောင်မြင်ပါ: ${e.message}") }
            }
        }
    }

    fun importProductsCsv(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("ဖိုင်ဖတ်၍ မရပါ")
                var imported = 0
                text.lineSequence().drop(1).filter { it.isNotBlank() }.forEach { line ->
                    val cols = ProductCsv.parseRow(line)
                    if (cols.size < 10) return@forEach
                    val sku = cols[1].trim()
                    if (sku.isBlank()) return@forEach
                    val now = System.currentTimeMillis()
                    val existing = db.productDao().findBySku(sku)
                    val product = ProductEntity(
                        productId = existing?.productId ?: 0L,
                        name = cols[0].trim(), sku = sku, barcode = cols[2].trim().ifBlank { null },
                        category = cols[3].trim().ifBlank { "အထွေထွေ" },
                        costPriceMinor = cols[4].toLongOrNull() ?: 0L,
                        sellPriceMinor = cols[5].toLongOrNull() ?: 0L,
                        stockQuantity = cols[6].toLongOrNull() ?: 0L,
                        lowStockThreshold = cols[7].toLongOrNull() ?: 3L,
                        unitName = cols[8].trim().ifBlank { "ခု" },
                        isActive = cols[9].toBooleanStrictOrNull() ?: true,
                        updatedAtEpochMs = now,
                    )
                    if (existing == null) db.productDao().insert(product) else db.productDao().update(product)
                    imported++
                }
                withContext(Dispatchers.Main) { setBanner("Product CSV import ပြီးပါပြီ ($imported ခု)") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { setBanner("CSV import မအောင်မြင်ပါ: ${e.message}") }
            }
        }
    }

    // Hold / Park Orders
    fun parkCurrentCart(tag: String) {
        val currentList = _cart.value
        if (currentList.isEmpty()) return
        val currentTot = _totals.value
        viewModelScope.launch(Dispatchers.IO) {
            val jsonArray = JSONArray()
            currentList.forEach { item ->
                val obj = JSONObject().apply {
                    put("productId", item.productId)
                    put("name", item.name)
                    put("unitPriceMinor", item.unitPriceMinor)
                    put("quantity", item.quantity)
                    put("quantityDecimal", item.effectiveQuantity)
                    put("lineDiscountMinor", item.lineDiscountMinor)
                    put("lineTaxMinor", item.lineTaxMinor)
                    put("unitName", item.unitName)
                    put("isWholesale", item.isWholesale)
                    put("costPriceMinor", item.costPriceMinor)
                    put("isRoofingSheet", item.isRoofingSheet)
                    if (item.roofingLengthFeet != null) put("roofingLengthFeet", item.roofingLengthFeet)
                }
                jsonArray.put(obj)
            }
            val parkId = UUID.randomUUID().toString()
            val order = ParkedOrderEntity(
                parkId = parkId,
                tag = tag,
                itemsJson = jsonArray.toString(),
                totalMinor = currentTot.totalMinor,
                itemCount = currentList.size.toLong(),
                createdAtEpochMs = System.currentTimeMillis()
            )
            db.operationsDao().insertParkedOrder(order)
            withContext(Dispatchers.Main) {
                clearCart()
                setBanner("အော်ဒါ '$tag' ကို ဆိုင်းငံ့ထားပြီးပါပြီ")
            }
        }
    }

    fun resumeParkedOrder(parkId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val order = parkedOrders.value.find { it.parkId == parkId } ?: return@launch
            try {
                val array = JSONArray(order.itemsJson)
                val restoredItems = mutableListOf<CartItem>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val qtyLong = obj.getLong("quantity")
                    val qtyDecRaw = obj.optDouble("quantityDecimal", -1.0)
                    val qtyDec = if (qtyDecRaw > 0.0 && kotlin.math.abs(qtyDecRaw - kotlin.math.round(qtyDecRaw)) >= 1e-6) qtyDecRaw else null
                    val roofLen = if (obj.has("roofingLengthFeet")) obj.optLong("roofingLengthFeet", 0L).takeIf { it > 0L } else null
                    restoredItems.add(
                        CartItem(
                            productId = obj.getLong("productId"),
                            name = obj.getString("name"),
                            unitPriceMinor = obj.getLong("unitPriceMinor"),
                            quantity = qtyLong,
                            quantityDecimal = qtyDec,
                            lineDiscountMinor = obj.optLong("lineDiscountMinor", 0L),
                            lineTaxMinor = obj.optLong("lineTaxMinor", 0L),
                            unitName = obj.optString("unitName", "ခု"),
                            isWholesale = obj.optBoolean("isWholesale", false),
                            costPriceMinor = obj.optLong("costPriceMinor", 0L),
                            isRoofingSheet = obj.optBoolean("isRoofingSheet", roofLen != null),
                            roofingLengthFeet = roofLen,
                        )
                    )
                }
                db.operationsDao().deleteParkedOrder(parkId)
                RecordLevelSyncManager(context.applicationContext).recordTombstone(db, "parked_orders", parkId)
                withContext(Dispatchers.Main) {
                    _cart.value = restoredItems
                    recalculateTotals(restoredItems)
                    setBanner("ဆိုင်းငံ့အော်ဒါ '${order.tag}' ကို ပြန်လည်ဖွင့်လိုက်ပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setBanner("အော်ဒါပြန်ဖွင့်ခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    fun deleteParkedOrder(parkId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.operationsDao().deleteParkedOrder(parkId)
            withContext(Dispatchers.Main) {
                setBanner("ဆိုင်းငံ့အော်ဒါကို ဖျက်လိုက်ပါပြီ")
            }
        }
    }

    // Stock-In Purchase & Restocking
    fun recordStockInPurchase(
        productId: Long,
        productName: String,
        supplierName: String,
        quantity: Long,
        unitCost: Long,
        invoiceRef: String,
        note: String,
        updateMasterCost: Boolean = true,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val totalCost = quantity * unitCost
                val purchase = PurchaseEntity(
                    productId = productId,
                    productName = productName,
                    supplierName = supplierName,
                    quantity = quantity,
                    unitCostMinor = unitCost,
                    totalCostMinor = totalCost,
                    invoiceRef = invoiceRef,
                    note = note,
                    createdAtEpochMs = System.currentTimeMillis()
                )
                db.operationsDao().insertPurchase(purchase)
                val now = System.currentTimeMillis()
                db.productDao().adjustStock(productId, quantity, now)
                if (updateMasterCost && unitCost > 0) {
                    db.productDao().updateCostPrice(productId, unitCost, now)
                }

                withContext(Dispatchers.Main) {
                    triggerAutoDriveSync("Purchase/Stock In ($productName)")
                    onResult(true, "'$productName' အဝင် (+$quantity) စာရင်းသွင်းပြီးပါပြီ")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "ပစ္စည်းအဝင်သွင်းခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    // Database Optimization & Compacting (VACUUM & PRAGMA optimize)
    fun runDatabaseVacuumMaintenance(onComplete: (com.example.offlinepos.data.local.DatabaseMaintenanceResult) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.example.offlinepos.data.local.AppDatabase.vacuumAndOptimizeDatabase(context)
            if (result.isSuccess) {
                try {
                    val prefs = context.getSharedPreferences("pos_maintenance_prefs", Context.MODE_PRIVATE)
                    prefs.edit().putLong("last_db_vacuum_epoch_ms", System.currentTimeMillis()).apply()
                } catch (_: Exception) {}
            }
            withContext(Dispatchers.Main) {
                setBanner(result.message)
                onComplete(result)
            }
        }
    }

    private fun checkAndRunAutoDatabaseVacuum() {
        try {
            val prefs = context.getSharedPreferences("pos_maintenance_prefs", Context.MODE_PRIVATE)
            val lastRun = prefs.getLong("last_db_vacuum_epoch_ms", 0L)
            val now = System.currentTimeMillis()
            val sevenDaysMs = 7L * 24L * 60L * 60L * 1000L
            if (now - lastRun >= sevenDaysMs) {
                val result = com.example.offlinepos.data.local.AppDatabase.vacuumAndOptimizeDatabase(context)
                if (result.isSuccess) {
                    prefs.edit().putLong("last_db_vacuum_epoch_ms", now).apply()
                    android.util.Log.i("PosViewModel", "Auto VACUUM & Optimize executed: ${result.sizeFormatted}")
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("PosViewModel", "Auto VACUUM failed", e)
        }
    }

    // Shift Closing & Z-Report
    fun recordShiftClosing(
        openingCash: Long,
        cashSales: Long,
        digitalSales: Long,
        creditSales: Long,
        expense: Long,
        expectedCash: Long,
        actualCash: Long,
        diff: Long,
        note: String,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val now = System.currentTimeMillis()
                val shift = ShiftReportEntity(
                    cashierName = _actor.value.userId,
                    openTimeEpochMs = getStartOfToday(),
                    closeTimeEpochMs = now,
                    openingCashMinor = openingCash,
                    cashSalesMinor = cashSales,
                    digitalSalesMinor = digitalSales,
                    creditSalesMinor = creditSales,
                    expenseMinor = expense,
                    expectedCashMinor = expectedCash,
                    actualCashCountedMinor = actualCash,
                    differenceMinor = diff,
                    status = "CLOSED",
                    note = note
                )
                db.operationsDao().insertShift(shift)

                var botSummary = ""
                if (storeConfig.isAutoSendReportsEnabled()) {
                    try {
                        val report = buildDailyReportData(
                            cashSales = cashSales,
                            digitalSales = digitalSales,
                            creditSales = creditSales,
                            expense = expense,
                            expectedCash = expectedCash,
                            actualCash = actualCash,
                            diff = diff
                        )
                        botSummary = DailyReportBotNotifier.dispatchDailyClosingReport(context, report)
                    } catch (e: Exception) {
                        botSummary = "Bot သတင်းပို့ အသိပေးချက်: ${e.message}"
                    }
                }

                withContext(Dispatchers.Main) {
                    triggerAutoDriveSync("Shift Cash Report")
                    val msg = if (botSummary.isNotBlank()) {
                        "နေ့ချုပ်စာရင်း (Z-Report) အောင်မြင်စွာ ပိတ်ပြီးပါပြီ\n($botSummary)"
                    } else {
                        "နေ့ချုပ်စာရင်း (Z-Report) အောင်မြင်စွာ ပိတ်ပြီးပါပြီ"
                    }
                    onResult(true, msg)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, "နေ့ချုပ်ပိတ်ခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    // Barcode scanner handling
    fun handleScannedBarcode(barcode: String, onNotFound: () -> Unit = {}) {
        val clean = barcode.trim()
        val foundProduct = activeProducts.value.find {
            it.barcode.equals(clean, ignoreCase = true) || it.sku.equals(clean, ignoreCase = true)
        }
        if (foundProduct != null) {
            addToCart(foundProduct)
            setBanner("Barcode '${foundProduct.name}' ကို Cart ထဲ ထည့်ပြီးပါပြီ")
        } else {
            setBanner("Barcode '$clean' ဖြင့် ပစ္စည်း ရှာမတွေ့ပါ")
            onNotFound()
        }
    }

    // PDF Receipt Export & Share
    fun sharePdfReceipt(receipt: ReceiptData) {
        PdfReceiptHelper.generateAndSharePdf(context, receipt, _storeProfile.value)
    }

    fun dismissReceipt() {
        _receipt.value = null
    }

    suspend fun buildReceiptData(sale: SaleEntity): ReceiptData {
        val dbItems = db.checkoutDao().getItemsForSale(sale.saleId)
        val items = if (dbItems.isNotEmpty()) {
            dbItems
        } else {
            allSaleItems.value.filter { it.saleId == sale.saleId }
        }
        val payment = db.checkoutDao().getPaymentForSale(sale.saleId)
        val autoVoucherNo = com.example.offlinepos.domain.VoucherHelper.getVoucherNumber(sale, salesHistory.value)
        return ReceiptData(
            saleId = sale.saleId,
            businessDate = sale.businessDate,
            items = items,
            totals = CartTotals(
                subtotalMinor = sale.subtotalMinor,
                discountMinor = sale.discountMinor,
                taxMinor = sale.taxMinor,
                totalMinor = sale.totalMinor,
                deliveryFeeMinor = sale.deliveryFeeMinor,
            ),
            paymentMethod = payment?.method ?: sale.paymentMethod,
            tenderedMinor = payment?.tenderedMinor ?: if (sale.paymentMethod == "CREDIT") 0L else sale.totalMinor,
            changeMinor = payment?.changeMinor ?: 0,
            timestampEpochMs = sale.createdAtEpochMs,
            cashierId = sale.cashierId,
            deviceId = sale.deviceId,
            customerName = sale.customerName,
            splitCashMinor = sale.splitCashMinor,
            splitDigitalMinor = sale.splitDigitalMinor,
            saleStatus = sale.status,
            voucherNo = autoVoucherNo,
            pickupStatus = sale.pickupStatus,
            expectedPickupDate = sale.expectedPickupDate,
            pickupNote = sale.pickupNote,
        )
    }

    fun viewPastReceipt(sale: SaleEntity) {
        viewModelScope.launch {
            _receipt.value = buildReceiptData(sale)
        }
    }

    /**
     * Copy user-picked photo from Gallery into internal storage
     */
    fun saveImageFromGalleryUri(uri: Uri): String? {
        return try {
            val imageDir = File(context.filesDir, "product_images").apply { mkdirs() }
            val destFile = File(imageDir, "prod_${System.currentTimeMillis()}.jpg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }
            destFile.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    fun addNewProduct(draft: ProductDraft, sku: String, onResult: (Boolean, String) -> Unit) {
        val errors = draft.validate()
        if (errors.isNotEmpty()) {
            onResult(false, errors.first())
            return
        }

        viewModelScope.launch {
            try {
                val now = System.currentTimeMillis()
                val newEntity = ProductEntity(
                    name = draft.name,
                    sku = sku.ifBlank { "PROD-${System.currentTimeMillis() % 10000}" },
                    barcode = draft.barcode,
                    costPriceMinor = draft.costPriceMinor,
                    sellPriceMinor = draft.sellPriceMinor,
                    stockQuantity = draft.stockQuantity,
                    category = draft.category.ifBlank { "အထွေထွေ" },
                    isRoofingSheet = draft.isRoofingSheet,
                    lowStockThreshold = draft.lowStockThreshold,
                    imageUri = draft.imageUri,
                    unitName = draft.unitName.ifBlank { "ခု" },
                    wholesalePriceMinor = draft.wholesalePriceMinor,
                    wholesaleMinQty = draft.wholesaleMinQty,
                    wholesaleUnitName = draft.wholesaleUnitName.ifBlank { "ဖာ" },
                    wholesaleUnitMultiplier = maxOf(draft.wholesaleUnitMultiplier, 1L),
                    updatedAtEpochMs = now,
                )
                db.productDao().insert(newEntity)
                triggerAutoDriveSync("Add Product (${draft.name})")
                onResult(true, "ကုန်ပစ္စည်း အသစ်ကို အောင်မြင်စွာ ထည့်သွင်းပြီးပါပြီ")
            } catch (e: Exception) {
                onResult(false, e.message ?: "ကုန်ပစ္စည်းထည့်သွင်းခြင်း မအောင်မြင်ပါ")
            }
        }
    }

    fun adjustStock(productId: Long, adjustment: Long) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val before = db.productDao().findById(productId)?.stockQuantity ?: return@launch
            if (db.productDao().adjustStock(productId, adjustment, now) == 1) {
                db.operationsDao().insertStockMovement(
                    StockMovementEntity(
                        movementId = UUID.randomUUID().toString(), productId = productId,
                        movementType = "ADJUSTMENT", quantityChange = adjustment,
                        quantityBefore = before, quantityAfter = before + adjustment,
                        reason = "Manual inventory adjustment", createdAtEpochMs = now,
                    )
                )
                triggerAutoDriveSync("Stock Adjustment")
                setBanner("လက်ကျန်စာရင်း ပြင်ဆင်ပြီးပါပြီ")
            }
        }
    }

    fun refundSale(saleId: String, onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val success = db.checkoutDao().refundSale(saleId, System.currentTimeMillis(), _actor.value.userId)
                withContext(Dispatchers.Main) {
                    if (success) {
                        triggerAutoDriveSync("Refund Sale")
                    }
                    onComplete(success, if (success) "Sale #${saleId.take(8)} ကို Return/Refund ပြုလုပ်ပြီး stock ပြန်တိုးပေးပါပြီ" else "ဤ sale ကို Return မလုပ်နိုင်ပါ (ပြီးသားဖြစ်နိုင်ပါသည်)")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onComplete(false, "Return မအောင်မြင်ပါ: ${e.message}") }
            }
        }
    }

    fun refundSaleItems(
        saleId: String,
        quantitiesByLineId: Map<Long, Long>,
        refundMethod: String = "CASH",
        refundReference: String? = null,
        reason: String? = null,
        onComplete: (Boolean, String) -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val success = db.checkoutDao().refundSaleItems(
                    saleId = saleId,
                    requestedReturns = quantitiesByLineId,
                    now = System.currentTimeMillis(),
                    actorId = _actor.value.userId,
                    refundMethod = refundMethod,
                    refundReference = refundReference,
                    reason = reason,
                )
                withContext(Dispatchers.Main) {
                    if (success) {
                        triggerAutoDriveSync("Refund Items")
                    }
                    onComplete(
                        success,
                        if (success) "Sale #${saleId.take(8)} အတွင်း ရွေးချယ်ထားသော ပစ္စည်းများကို Return ပြုလုပ်ပြီး stock ပြန်တိုးပေးပါပြီ"
                        else "ဤ sale အတွင်း ရွေးချယ်ထားသော return quantity မမှန်ကန်ပါ",
                    )
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onComplete(false, "Partial return မအောင်မြင်ပါ: ${e.message}") }
            }
        }
    }

    fun archiveProduct(productId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val existing = db.productDao().findById(productId) ?: return@launch
            val hasHistory = db.productDao().countSalesForProduct(productId) > 0 ||
                db.productDao().countPurchasesForProduct(productId) > 0
            if (hasHistory) {
                db.productDao().archive(productId, now)
            } else {
                db.productDao().deleteById(productId)
            }
            RecordLevelSyncManager(context.applicationContext).recordTombstone(db, "products", existing.sku)
            withContext(Dispatchers.Main) {
                if (_cart.value.any { it.productId == productId }) {
                    removeFromCart(productId)
                }
                if (_detailsProduct.value?.productId == productId) {
                    dismissProductDetails()
                }
                triggerAutoDriveSync("Archive Product")
                setBanner("ကုန်ပစ္စည်း '${existing.name}' ကို စာရင်းမှ ဖျက်သိမ်းပြီးပါပြီ")
            }
        }
    }

    fun activateProduct(productId: Long) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            db.productDao().activate(productId, now)
            triggerAutoDriveSync("Activate Product")
            setBanner("ကုန်ပစ္စည်းကို ပြန်လည်အသုံးပြုနိုင်ပါပြီ")
        }
    }

    /**
     * Print receipt via Bluetooth Thermal Printer
     */
    fun printReceiptBluetooth(device: BluetoothDevice, receipt: ReceiptData, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val paperWidth = ThermalPrinterManager.getPaperWidth(context).dots
            val kick = ThermalPrinterManager.isKickDrawerEnabled(context)
            val cutMode = ThermalPrinterManager.getCutMode(context)
            val result = BluetoothPrinterHelper.printReceipt(
                device = device,
                receipt = receipt,
                profile = _storeProfile.value,
                paperWidthDots = paperWidth,
                kickDrawer = kick,
                cutMode = cutMode,
            )
            onResult(result.first, result.second)
        }
    }

    /**
     * Print receipt via USB Thermal Printer directly
     */
    fun printReceiptUsb(device: android.hardware.usb.UsbDevice, receipt: ReceiptData, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val paperWidth = ThermalPrinterManager.getPaperWidth(context).dots
            val kick = ThermalPrinterManager.isKickDrawerEnabled(context)
            val cutMode = ThermalPrinterManager.getCutMode(context)
            val result = UsbPrinterHelper.printReceipt(
                context = context,
                device = device,
                receipt = receipt,
                profile = _storeProfile.value,
                paperWidthDots = paperWidth,
                kickDrawer = kick,
                cutMode = cutMode,
            )
            onResult(result.first, result.second)
        }
    }

    /**
     * Print receipt using the currently configured Thermal Printer (Bluetooth or USB)
     */
    fun printReceiptUnified(receipt: ReceiptData, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val defaultTmpl = defaultReceiptTemplate.value
            val result = if (defaultTmpl != null) {
                ThermalPrinterManager.printCustomReceipt(context, receipt, _storeProfile.value, defaultTmpl)
            } else {
                ThermalPrinterManager.printReceipt(context, receipt, _storeProfile.value)
            }
            onResult(result.first, result.second)
        }
    }

    /**
     * Print receipt using a specific custom layout template (Slots 1 to 5)
     */
    fun printCustomReceiptUnified(receipt: ReceiptData, template: ReceiptTemplateEntity, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val result = ThermalPrinterManager.printCustomReceipt(context, receipt, _storeProfile.value, template)
            onResult(result.first, result.second)
        }
    }

    /**
     * Print a test receipt to verify connection, alignment, and paper cut
     */
    fun printTestReceipt(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val result = ThermalPrinterManager.printTestReceipt(context, _storeProfile.value)
            onResult(result.first, result.second)
        }
    }

    /**
     * SQLite Database Export & Share (Google Drive / Files)
     * Backs up full SQLite database including vouchers/receipts history, sales, sale_items,
     * payments, debt transactions, customers, and products.
     */
    fun exportDatabaseFile(): File? {
        return try {
            val dbFile = context.getDatabasePath("offline_pos.db")
            if (!dbFile.exists()) return null
            // Flush WAL first so all committed sales receipts and items are checkpointed
            db.openHelper.writableDatabase
                .query(SimpleSQLiteQuery("PRAGMA wal_checkpoint(TRUNCATE)"))
                .use { it.moveToFirst() }
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val targetFile = File(exportDir, "tr_pos_full_backup_$timeStamp.db")

            var vacuumSuccess = false
            try {
                targetFile.delete()
                db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("VACUUM INTO ?", arrayOf(targetFile.absolutePath)))
                    .use { it.moveToFirst() }
                vacuumSuccess = targetFile.exists() && targetFile.length() > 0
            } catch (_: Throwable) {
                vacuumSuccess = false
            }

            if (!vacuumSuccess) {
                FileInputStream(dbFile).use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            SQLiteDatabase.openDatabase(targetFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { checkDb ->
                checkDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    require(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Backup integrity check မအောင်မြင်ပါ" }
                }
            }
            exportDir.listFiles { file -> (file.name.startsWith("tr_pos_full_backup_") || file.name.startsWith("santhit_pos_backup_")) && file.extension == "db" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(5)
                ?.forEach { it.delete() }
            targetFile
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Export all Receipt & Sales History into an Excel-ready UTF-8 CSV file.
     */
    suspend fun exportReceiptsCsvFile(): File? = withContext(Dispatchers.IO) {
        try {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val targetFile = File(exportDir, "tr_pos_receipts_history_$timeStamp.csv")

            val salesList = salesHistory.value.sortedByDescending { it.createdAtEpochMs }
            val sdf = SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault())

            val sb = StringBuilder()
            // UTF-8 BOM for Excel Burmese text support
            sb.append("\uFEFF")
            sb.append("ဘောင်ချာအမှတ် (Voucher No),ရက်စွဲ (Date),ဝယ်သူ (Customer),ငွေပေးချေမှု (Payment),စုစုပေါင်း (Total Ks),လျှော့ဈေး (Discount Ks),ကောင်တာ (Cashier),အခြေအနေ (Status),ဝယ်ယူပစ္စည်းများ (Items)\n")

            for (sale in salesList) {
                val items = db.checkoutDao().getItemsForSale(sale.saleId)
                val itemsSummary = items.joinToString(" | ") { item ->
                    "${item.productNameSnapshot} (${item.quantity} ခု @ ${"%,d".format(item.unitPriceMinor)} Ks)"
                }.replace("\"", "\"\"")

                val dateStr = sdf.format(Date(sale.createdAtEpochMs))
                val customer = (sale.customerName ?: "အထွေထွေ ဝယ်သူ").replace("\"", "\"\"")
                val cashier = sale.cashierId.replace("\"", "\"\"")

                sb.append("\"${sale.saleId}\",")
                sb.append("\"$dateStr\",")
                sb.append("\"$customer\",")
                sb.append("\"${sale.paymentMethod}\",")
                sb.append("${sale.totalMinor},")
                sb.append("${sale.discountMinor},")
                sb.append("\"$cashier\",")
                sb.append("\"${sale.status}\",")
                sb.append("\"$itemsSummary\"\n")
            }

            targetFile.writeText(sb.toString(), Charsets.UTF_8)
            targetFile
        } catch (e: Exception) {
            null
        }
    }

    /**
     * SQLite Database Import & Restore (Full Replacement)
     */
    fun importDatabaseFile(sourceUri: Uri, onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            var tempFile: File? = null
            try {
                val dbFile = context.getDatabasePath("offline_pos.db")
                val parent = dbFile.parentFile ?: error("Database folder မတွေ့ပါ")
                parent.mkdirs()
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                val staged = File(parent, "offline_pos.db.restore.$timestamp.tmp")
                tempFile = staged

                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(staged).use { output ->
                        input.copyTo(output)
                    }
                } ?: error("ရွေးထားသော backup ဖိုင်ကို ဖတ်မရပါ")

                require(staged.length() >= 16) { "Backup ဖိုင်အရွယ်အစား မမှန်ပါ" }
                SQLiteDatabase.openDatabase(staged.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { imported ->
                    imported.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                        require(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Backup integrity check မအောင်မြင်ပါ" }
                    }
                    imported.rawQuery("SELECT COUNT(*) FROM products", null).use { cursor ->
                        require(cursor.moveToFirst()) { "products table မတွေ့ပါ" }
                        val productCount = cursor.getInt(0)
                        require(productCount >= 0) { "products count မမှန်ပါ" }
                    }
                }

                // Preserve the current database before replacement.
                AppDatabase.closeAndReset()
                val oldBackup = File(parent, "offline_pos.db.pre_restore_$timestamp.bak")
                if (dbFile.exists()) require(dbFile.renameTo(oldBackup)) { "လက်ရှိ database backup မလုပ်နိုင်ပါ" }
                if (!staged.renameTo(dbFile)) {
                    oldBackup.takeIf { it.exists() }?.renameTo(dbFile)
                    error("Restore database ကို အစားထိုးမရပါ")
                }

                // Reopen DB instance; the Activity will recreate so all Room Flows bind to the new file.
                db = AppDatabase.get(context)
                withContext(Dispatchers.Main) {
                    onComplete(true, "ဒေတာဘေ့စ် (ဘောင်ချာမှတ်တမ်းနှင့် ပစ္စည်းများ) ကို အောင်မြင်စွာ Restore ပြုလုပ်ပြီးပါပြီ။")
                }
            } catch (e: Exception) {
                tempFile?.takeIf { it.exists() }?.delete()
                withContext(Dispatchers.Main) {
                    onComplete(false, "Restore ပြုလုပ်ခြင်း မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    /**
     * Merge both Products AND Receipt / Sales History from a backup file into current database.
     */
    fun mergeDatabaseWithReceiptsAndProducts(sourceUri: Uri, onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            var staged: File? = null
            try {
                val parent = context.cacheDir
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                staged = File(parent, "db_merge_$timestamp.db")
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(staged).use { output -> input.copyTo(output) }
                } ?: error("ရွေးထားသော backup ဖိုင်ကို ဖတ်မရပါ")

                var productsImported = 0
                var salesImported = 0
                var customersImported = 0

                SQLiteDatabase.openDatabase(staged.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sourceDb ->
                    sourceDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                        require(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Backup integrity check မအောင်မြင်ပါ" }
                    }

                    // 1. Merge Products
                    try {
                        sourceDb.rawQuery("SELECT * FROM products", null).use { cursor ->
                            val nameIdx = cursor.getColumnIndex("name")
                            val skuIdx = cursor.getColumnIndex("sku")
                            val barcodeIdx = cursor.getColumnIndex("barcode")
                            val costIdx = cursor.getColumnIndex("costPriceMinor")
                            val sellIdx = cursor.getColumnIndex("sellPriceMinor")
                            val stockIdx = cursor.getColumnIndex("stockQuantity")
                            val activeIdx = cursor.getColumnIndex("isActive")
                            val updatedIdx = cursor.getColumnIndex("updatedAtEpochMs")
                            val categoryIdx = cursor.getColumnIndex("category")
                            val roofIdx = cursor.getColumnIndex("isRoofingSheet")
                            val lowIdx = cursor.getColumnIndex("lowStockThreshold")
                            val imageIdx = cursor.getColumnIndex("imageUri")
                            val wholesaleIdx = cursor.getColumnIndex("wholesalePriceMinor")
                            val wholesaleMinIdx = cursor.getColumnIndex("wholesaleMinQty")
                            val unitIdx = cursor.getColumnIndex("unitName")

                            while (cursor.moveToNext()) {
                                val sku = if (skuIdx >= 0) cursor.getString(skuIdx)?.trim().orEmpty() else ""
                                val barcode = if (barcodeIdx >= 0) cursor.getString(barcodeIdx)?.trim()?.ifBlank { null } else null
                                if (sku.isBlank()) continue
                                if (db.productDao().findBySku(sku) != null) continue

                                db.productDao().insert(
                                    ProductEntity(
                                        name = if (nameIdx >= 0) cursor.getString(nameIdx) else "Unnamed",
                                        sku = sku,
                                        barcode = barcode,
                                        costPriceMinor = if (costIdx >= 0) cursor.getLong(costIdx) else 0L,
                                        sellPriceMinor = if (sellIdx >= 0) cursor.getLong(sellIdx) else 0L,
                                        stockQuantity = if (stockIdx >= 0) cursor.getLong(stockIdx) else 0L,
                                        isActive = if (activeIdx >= 0) cursor.getInt(activeIdx) != 0 else true,
                                        updatedAtEpochMs = if (updatedIdx >= 0) cursor.getLong(updatedIdx) else System.currentTimeMillis(),
                                        category = if (categoryIdx >= 0) cursor.getString(categoryIdx) else "General",
                                        isRoofingSheet = if (roofIdx >= 0) cursor.getInt(roofIdx) != 0 else false,
                                        lowStockThreshold = if (lowIdx >= 0) cursor.getLong(lowIdx) else 5L,
                                        imageUri = if (imageIdx >= 0) cursor.getString(imageIdx) else null,
                                        wholesalePriceMinor = if (wholesaleIdx >= 0) cursor.getLong(wholesaleIdx) else 0L,
                                        wholesaleMinQty = if (wholesaleMinIdx >= 0) cursor.getLong(wholesaleMinIdx) else 0L,
                                        unitName = if (unitIdx >= 0) cursor.getString(unitIdx) ?: "ခု" else "ခု",
                                    )
                                )
                                productsImported++
                            }
                        }
                    } catch (_: Exception) {}

                    val sqlite = db.openHelper.writableDatabase
                    sqlite.beginTransaction()
                    try {
                        // 2. Merge Sales (ဘောင်ချာမှတ်တမ်း)
                        try {
                            sourceDb.rawQuery("SELECT * FROM sales", null).use { cursor ->
                                val columns = cursor.columnNames
                                while (cursor.moveToNext()) {
                                    val saleIdIdx = cursor.getColumnIndex("saleId")
                                    if (saleIdIdx < 0) continue
                                    val saleId = cursor.getString(saleIdIdx)
                                    if (saleId.isBlank()) continue

                                    var exists = false
                                    sqlite.query(SimpleSQLiteQuery("SELECT 1 FROM sales WHERE saleId = ? LIMIT 1", arrayOf(saleId))).use { c ->
                                        if (c.moveToFirst()) exists = true
                                    }
                                    if (!exists) {
                                        val names = columns.toList()
                                        val args = names.map { col ->
                                            val idx = cursor.getColumnIndex(col)
                                            when (cursor.getType(idx)) {
                                                android.database.Cursor.FIELD_TYPE_NULL -> null
                                                android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(idx)
                                                android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(idx)
                                                android.database.Cursor.FIELD_TYPE_STRING -> cursor.getString(idx)
                                                android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(idx)
                                                else -> cursor.getString(idx)
                                            }
                                        }.toTypedArray()

                                        sqlite.execSQL(
                                            "INSERT OR IGNORE INTO sales (${names.joinToString(",")}) VALUES (${names.joinToString(",") { "?" }})",
                                            args
                                        )
                                        salesImported++
                                    }
                                }
                            }
                        } catch (_: Exception) {}

                        // 3. Merge Sale Items
                        try {
                            sourceDb.rawQuery("SELECT * FROM sale_items", null).use { cursor ->
                                val columns = cursor.columnNames
                                while (cursor.moveToNext()) {
                                    val lineIdIdx = cursor.getColumnIndex("lineId")
                                    val lineId = if (lineIdIdx >= 0) cursor.getLong(lineIdIdx) else 0L

                                    var exists = false
                                    if (lineId > 0) {
                                        sqlite.query(SimpleSQLiteQuery("SELECT 1 FROM sale_items WHERE lineId = ? LIMIT 1", arrayOf(lineId))).use { c ->
                                            if (c.moveToFirst()) exists = true
                                        }
                                    }
                                    if (!exists) {
                                        val names = columns.filter { it != "lineId" }
                                        val args = names.map { col ->
                                            val idx = cursor.getColumnIndex(col)
                                            when (cursor.getType(idx)) {
                                                android.database.Cursor.FIELD_TYPE_NULL -> null
                                                android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(idx)
                                                android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(idx)
                                                android.database.Cursor.FIELD_TYPE_STRING -> cursor.getString(idx)
                                                android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(idx)
                                                else -> cursor.getString(idx)
                                            }
                                        }.toTypedArray()

                                        sqlite.execSQL(
                                            "INSERT INTO sale_items (${names.joinToString(",")}) VALUES (${names.joinToString(",") { "?" }})",
                                            args
                                        )
                                    }
                                }
                            }
                        } catch (_: Exception) {}

                        // 4. Merge Payments
                        try {
                            sourceDb.rawQuery("SELECT * FROM payments", null).use { cursor ->
                                val columns = cursor.columnNames
                                while (cursor.moveToNext()) {
                                    val paymentIdIdx = cursor.getColumnIndex("paymentId")
                                    val paymentId = if (paymentIdIdx >= 0) cursor.getString(paymentIdIdx) else ""
                                    val saleIdIdx = cursor.getColumnIndex("saleId")
                                    val saleId = if (saleIdIdx >= 0) cursor.getString(saleIdIdx) else ""

                                    var exists = false
                                    if (paymentId.isNotBlank()) {
                                        sqlite.query(SimpleSQLiteQuery("SELECT 1 FROM payments WHERE paymentId = ? LIMIT 1", arrayOf(paymentId))).use { c ->
                                            if (c.moveToFirst()) exists = true
                                        }
                                    } else if (saleId.isNotBlank()) {
                                        sqlite.query(SimpleSQLiteQuery("SELECT 1 FROM payments WHERE saleId = ? LIMIT 1", arrayOf(saleId))).use { c ->
                                            if (c.moveToFirst()) exists = true
                                        }
                                    }
                                    if (!exists) {
                                        val names = columns.toList()
                                        val args = names.map { col ->
                                            val idx = cursor.getColumnIndex(col)
                                            when (cursor.getType(idx)) {
                                                android.database.Cursor.FIELD_TYPE_NULL -> null
                                                android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(idx)
                                                android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(idx)
                                                android.database.Cursor.FIELD_TYPE_STRING -> cursor.getString(idx)
                                                android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(idx)
                                                else -> cursor.getString(idx)
                                            }
                                        }.toTypedArray()

                                        sqlite.execSQL(
                                            "INSERT OR IGNORE INTO payments (${names.joinToString(",")}) VALUES (${names.joinToString(",") { "?" }})",
                                            args
                                        )
                                    }
                                }
                            }
                        } catch (_: Exception) {}

                        // 5. Merge Customers
                        try {
                            sourceDb.rawQuery("SELECT * FROM customers", null).use { cursor ->
                                val columns = cursor.columnNames
                                while (cursor.moveToNext()) {
                                    val phoneIdx = cursor.getColumnIndex("phone")
                                    val phone = if (phoneIdx >= 0) cursor.getString(phoneIdx)?.trim().orEmpty() else ""
                                    if (phone.isNotBlank()) {
                                        var exists = false
                                        sqlite.query(SimpleSQLiteQuery("SELECT 1 FROM customers WHERE phone = ? LIMIT 1", arrayOf(phone))).use { c ->
                                            if (c.moveToFirst()) exists = true
                                        }
                                        if (exists) continue
                                    }

                                    val names = columns.filter { it != "customerId" }
                                    val args = names.map { col ->
                                        val idx = cursor.getColumnIndex(col)
                                        when (cursor.getType(idx)) {
                                            android.database.Cursor.FIELD_TYPE_NULL -> null
                                            android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(idx)
                                            android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(idx)
                                            android.database.Cursor.FIELD_TYPE_STRING -> cursor.getString(idx)
                                            android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(idx)
                                            else -> cursor.getString(idx)
                                        }
                                    }.toTypedArray()

                                    sqlite.execSQL(
                                        "INSERT INTO customers (${names.joinToString(",")}) VALUES (${names.joinToString(",") { "?" }})",
                                        args
                                    )
                                    customersImported++
                                }
                            }
                        } catch (_: Exception) {}

                        sqlite.setTransactionSuccessful()
                    } finally {
                        sqlite.endTransaction()
                    }
                }

                staged.delete()
                withContext(Dispatchers.Main) {
                    val summary = "ဒေတာ ပေါင်းစပ်မှု အောင်မြင်ပါသည်: ဘောင်ချာမှတ်တမ်း $salesImported စောင်၊ ကုန်ပစ္စည်း $productsImported ခု၊ ဝယ်သူ $customersImported ဦး ပေါင်းထည့်ပြီးပါပြီ"
                    onComplete(true, summary)
                }
            } catch (e: Exception) {
                staged?.delete()
                withContext(Dispatchers.Main) {
                    onComplete(false, "Merge မအောင်မြင်ပါ: ${e.message}")
                }
            }
        }
    }

    fun mergeProductsFromDatabase(sourceUri: Uri, onComplete: (Boolean, String) -> Unit) {
        mergeDatabaseWithReceiptsAndProducts(sourceUri, onComplete)
    }

    fun setDateFilter(startMs: Long, endMs: Long) {
        _filterStartDate.value = startMs
        _filterEndDate.value = endMs
    }

    // Local POS Server Management
    fun startLocalServer() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (localServer == null) {
                    localServer = LocalPosServer(
                        context = context,
                        port = storeConfig.getServerPort(),
                        onProductReceived = { dto -> insertRemoteProduct(dto) },
                        onGetProducts = { db.productDao().observeActive().first() },
                        onGetCategories = { db.productDao().observeCategories().first() },
                        getStoreName = { storeProfile.value.storeName }
                    )
                }
                val started = localServer?.start() == true
                _isServerRunning.value = started
                if (started) {
                    _serverIp.value = localServer?.getLocalIpAddress() ?: "127.0.0.1"
                    _serverUrl.value = localServer?.getServerUrl() ?: ""
                    setBanner("🟢 POS Server စတင်လည်ပတ်ပါပြီ (${_serverUrl.value})")
                } else {
                    setBanner("⚠️ Server ဖွင့်၍မရပါ (Port အလုပ်များနေနိုင်ပါသည်)")
                }
            } catch (e: Exception) {
                _isServerRunning.value = false
                setBanner("Server စတင်ရာတွင် အမှားဖြစ်ပေါ်ပါသည်: ${e.message}")
            }
        }
    }

    fun stopLocalServer() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                localServer?.stop()
                localServer = null // Critical: ensure clean recreation upon turning back ON
                _isServerRunning.value = false
                setBanner("🔴 Server ရပ်တန့်လိုက်ပါပြီ")
            } catch (e: Exception) {
                _isServerRunning.value = false
            }
        }
    }

    fun setStaffClientMode(isClient: Boolean) {
        storeConfig.setStaffClientMode(isClient)
        _isStaffClientMode.value = isClient
        if (isClient) {
            stopLocalServer()
        }
    }

    suspend fun insertRemoteProduct(dto: RemoteProductDto): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val cleanName = dto.name.trim()
            val cleanBarcode = dto.barcode?.trim()?.ifBlank { null }
            val cleanSku = dto.sku.trim().ifBlank { "PROD-${System.currentTimeMillis() % 1000000}" }
            val skuConflict = db.productDao().findBySku(cleanSku)
            if (skuConflict != null && (cleanBarcode.isNullOrBlank() || skuConflict.barcode != cleanBarcode)) {
                return@withContext Pair(false, "SKU [$cleanSku] သည် [${skuConflict.name}] တွင် အသုံးပြုပြီးသားဖြစ်ပါသည်။ Conflict ကို စစ်ဆေးပြီးမှ ထပ်ထည့်ပါ။")
            }

            // 1. If barcode exists, check if product already in database
            if (!cleanBarcode.isNullOrBlank()) {
                val existing = db.productDao().findByBarcode(cleanBarcode)
                if (existing != null) {
                    val updated = existing.copy(
                        name = if (cleanName.isNotBlank()) cleanName else existing.name,
                        sellPriceMinor = if (dto.sellPriceMinor > 0) dto.sellPriceMinor else existing.sellPriceMinor,
                        costPriceMinor = if (dto.costPriceMinor > 0) dto.costPriceMinor else existing.costPriceMinor,
                        stockQuantity = existing.stockQuantity + dto.stockQuantity,
                        updatedAtEpochMs = now,
                        category = if (dto.category.isNotBlank() && dto.category != "အထွေထွေ") dto.category else existing.category
                    )
                    db.productDao().update(updated)
                    _serverReceivedCount.value = _serverReceivedCount.value + 1
                    withContext(Dispatchers.Main) {
                        setBanner("📢 ဝန်ထမ်း (${dto.staffName}) မှ [${cleanName}] လက်ကျန် +${dto.stockQuantity} ကို ပေါင်းထည့်ပေးပို့လိုက်ပါပြီ")
                        triggerAutoDriveSync("Remote Stock Update ($cleanName)")
                    }
                    return@withContext Pair(true, "[${cleanName}] လက်ကျန်ကို +${dto.stockQuantity} ခုဖြင့် အောင်မြင်စွာ တိုးမြှင့်ပေါင်းထည့်ပြီးပါပြီ")
                }
            }

            // 2. If same name exists, update stock
            val existingByName = activeProducts.value.find { it.name.trim().equals(cleanName, ignoreCase = true) }
            if (existingByName != null) {
                val updated = existingByName.copy(
                    stockQuantity = existingByName.stockQuantity + dto.stockQuantity,
                    sellPriceMinor = if (dto.sellPriceMinor > 0) dto.sellPriceMinor else existingByName.sellPriceMinor,
                    costPriceMinor = if (dto.costPriceMinor > 0) dto.costPriceMinor else existingByName.costPriceMinor,
                    updatedAtEpochMs = now,
                    category = if (dto.category.isNotBlank() && dto.category != "အထွေထွေ") dto.category else existingByName.category,
                    imageUri = dto.imageUri ?: existingByName.imageUri,
                )
                db.productDao().update(updated)
                _serverReceivedCount.value = _serverReceivedCount.value + 1
                withContext(Dispatchers.Main) {
                    setBanner("📢 ဝန်ထမ်း (${dto.staffName}) မှ [${cleanName}] လက်ကျန် +${dto.stockQuantity} ကို ပေါင်းထည့်ပေးပို့လိုက်ပါပြီ")
                    triggerAutoDriveSync("Remote Stock Update ($cleanName)")
                }
                return@withContext Pair(true, "[${cleanName}] လက်ကျန်ကို +${dto.stockQuantity} ခုဖြင့် အောင်မြင်စွာ တိုးမြှင့်ပေါင်းထည့်ပြီးပါပြီ")
            }

            // 3. Insert new product into Database
            val newEntity = ProductEntity(
                name = cleanName,
                sku = cleanSku,
                barcode = cleanBarcode,
                costPriceMinor = dto.costPriceMinor,
                sellPriceMinor = dto.sellPriceMinor,
                stockQuantity = dto.stockQuantity,
                category = dto.category.ifBlank { "အထွေထွေ" },
                isRoofingSheet = false,
                lowStockThreshold = dto.lowStockThreshold,
                unitName = dto.unitName.ifBlank { "ခု" },
                imageUri = dto.imageUri,
                updatedAtEpochMs = now,
            )
            try {
                db.productDao().insert(newEntity)
            } catch (e: Exception) {
                return@withContext Pair(false, "Barcode/SKU conflict ဖြစ်နေပါသည်။ ရှိပြီးသား product ကို မဖျက်ဘဲ conflict ကို အရင်ဖြေရှင်းပါ။")
            }
            _serverReceivedCount.value = _serverReceivedCount.value + 1
            withContext(Dispatchers.Main) {
                setBanner("📢 ဝန်ထမ်း (${dto.staffName}) မှ ကုန်ပစ္စည်းအသစ် [${cleanName}] (${dto.stockQuantity} ခု) ကို ပေါင်းထည့်ပေးပို့လိုက်ပါပြီ")
                triggerAutoDriveSync("Remote Add Product ($cleanName)")
            }
            Pair(true, "ကုန်ပစ္စည်း အသစ် [${cleanName}] ကို Database ထဲသို့ အောင်မြင်စွာ ပေါင်းထည့်ပြီးပါပြီ")
        } catch (e: Exception) {
            Pair(false, e.message ?: "ထည့်သွင်းခြင်း မအောင်မြင်ပါ")
        }
    }

    override fun onCleared() {
        super.onCleared()
        localServer?.stop()
    }

    companion object {
        fun getStartOfToday(): Long {
            return Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        fun getEndOfToday(): Long {
            return Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        }
    }
}
