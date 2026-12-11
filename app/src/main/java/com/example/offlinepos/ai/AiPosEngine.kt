package com.example.offlinepos.ai

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.offlinepos.data.local.ProductEntity
import com.example.offlinepos.data.local.SaleEntity
import com.example.offlinepos.ui.StoreConfig
import com.example.offlinepos.ui.StoreProfile
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.roundToLong

class AiPosEngine(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("pos_ai_prefs", Context.MODE_PRIVATE)
    private val storeConfig = StoreConfig(context)

    @Volatile
    var lastCloudDiagnostic: String = "အသင့်ဖြစ်နေပါသည် (Firebase AI Logic)"
        private set

    private fun createAiLogicModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryModel: GenerativeModel by lazy {
        // gemini-4-hydrogen defaults to HIGH thinking; ThinkingLevel.LOW keeps latency fast.
        createAiLogicModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackModel: GenerativeModel by lazy {
        createAiLogicModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back to $FALLBACK_MODEL_NAME", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back to $FALLBACK_MODEL_NAME", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    private fun isNetworkConnected(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching false
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }

    private fun formatCloudErrorBurmese(e: Throwable?): String {
        val raw = e?.message.orEmpty()
        val lower = raw.lowercase()
        return when {
            !isNetworkConnected() ->
                "ဖုန်းတွင် အင်တာနက် (Wi-Fi / Mobile Data) ချိတ်ဆက်မထားပါ။"
            "app check" in lower || "403" in lower || "attestation" in lower ->
                "Firebase App Check / Permission (HTTP 403) မအောင်မြင်ပါ — Firebase Console > App Check တွင် Debug Token သို့မဟုတ် reCAPTCHA Key နှင့် Firebase AI Logic API ဖွင့်ထားမှုကို စစ်ဆေးပါ။ ($raw)"
            "api has not been used" in lower || "not enabled" in lower || "vertex" in lower ->
                "Firebase AI Logic API ကို Firebase Console ('fir-winsoe') တွင် မဖွင့်ရသေးပါ။ ($raw)"
            e is TimeoutCancellationException || e is RequestTimeoutException ->
                "Cloud AI ချိတ်ဆက်မှု အချိန်ကျော် (Timeout) ဖြစ်သွားပါသည်။"
            raw.isNotBlank() ->
                "Cloud AI အမှား: $raw"
            else ->
                "Cloud AI ချိတ်ဆက်၍ မရပါ။"
        }
    }

    suspend fun testCloudAiConnection(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!isNetworkConnected()) {
            val msg = "ဖုန်းတွင် အင်တာနက် (Wi-Fi / Mobile Data) ချိတ်ဆက်မထားပါ။"
            lastCloudDiagnostic = msg
            return@withContext false to msg
        }

        try {
            val buffer = StringBuilder()
            runWithFallback { model ->
                model.generateContentStream("Reply with OK only.").collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
            }
            if (buffer.isNotBlank()) {
                val msg = "Firebase AI Logic ($PRIMARY_MODEL_NAME) ချိတ်ဆက်မှု အောင်မြင်ပါသည်။"
                lastCloudDiagnostic = msg
                return@withContext true to msg
            }
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            val msg = formatCloudErrorBurmese(e)
            lastCloudDiagnostic = msg
            return@withContext false to msg
        } catch (e: Exception) {
            Log.e(TAG, "Cloud AI connection test failed", e)
            val errMsg = formatCloudErrorBurmese(e)
            val apiKey = getApiKey()
            if (apiKey.isNotBlank()) {
                try {
                    val restTest = callGeminiApi(
                        apiKey = apiKey,
                        userPrompt = "Reply OK",
                        dbContext = PosDatabaseContext(emptyList(), emptyList(), storeProfile = storeConfig.getProfile()),
                        systemPrompt = "Say OK"
                    )
                    if (restTest != null) {
                        val okMsg = "Gemini REST API (Personal Key) ချိတ်ဆက်မှု အောင်မြင်ပါသည်။"
                        lastCloudDiagnostic = okMsg
                        return@withContext true to okMsg
                    }
                } catch (restErr: Exception) {
                    val combined = "$errMsg | REST API: ${restErr.message}"
                    lastCloudDiagnostic = combined
                    return@withContext false to combined
                }
            }
            lastCloudDiagnostic = errMsg
            return@withContext false to errMsg
        }
        val emptyMsg = "Cloud AI ထံမှ အဖြေပြန်မလာပါ။"
        lastCloudDiagnostic = emptyMsg
        false to emptyMsg
    }

    fun getApiKey(): String {
        val saved = prefs.getString("gemini_api_key", "")?.trim() ?: ""
        if (saved.isNotBlank()) return saved
        val buildKey = runCatching { com.example.offlinepos.BuildConfig.GEMINI_API_KEY }.getOrDefault("").trim()
        if (buildKey.isNotBlank() && buildKey != "your_api_key_here") {
            return buildKey
        }
        return ""
    }

    fun saveApiKey(key: String) {
        prefs.edit().putString("gemini_api_key", key.trim()).apply()
    }

    fun isAutoExecute(): Boolean {
        return prefs.getBoolean("ai_auto_execute", false)
    }

    fun setAutoExecute(enabled: Boolean) {
        prefs.edit().putBoolean("ai_auto_execute", enabled).apply()
    }

    fun isSuperuserGranted(): Boolean {
        return storeConfig.isAiSuperuserGranted()
    }

    fun setSuperuserGranted(granted: Boolean) {
        storeConfig.setAiSuperuserGranted(granted)
    }

    suspend fun processUserCommand(
        userPrompt: String,
        dbContext: PosDatabaseContext,
    ): Pair<String, AiAction?> = withContext(Dispatchers.IO) {
        val systemPrompt = buildDualSystemPrompt(dbContext)
        val combinedPrompt = "$systemPrompt\n\nUser Question/Command: $userPrompt"
        var cloudFailureReason: String? = null

        if (!isNetworkConnected()) {
            cloudFailureReason = "ဖုန်းတွင် အင်တာနက် (Wi-Fi / Mobile Data) ချိတ်ဆက်မထားပါ။"
            lastCloudDiagnostic = cloudFailureReason
        } else {
            // 1. Primary: Firebase AI Logic (gemini-4-hydrogen LOW -> gemini-3.5-flash-lite MINIMAL failover)
            try {
                val text = runWithFallback { model ->
                    val accumulated = StringBuilder()
                    model.generateContentStream(combinedPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            accumulated.append(delta)
                        }
                    }
                    accumulated.toString()
                }
                if (text.isNotBlank()) {
                    lastCloudDiagnostic = "Firebase AI Logic ($PRIMARY_MODEL_NAME) ချိတ်ဆက်ပြီး"
                    return@withContext parseAiResponse(text, dbContext.products)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Firebase AI Logic timed out after fallback", e)
                cloudFailureReason = formatCloudErrorBurmese(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Firebase AI Logic inference failed", e)
                cloudFailureReason = formatCloudErrorBurmese(e)
            }

            // 2. Secondary: Optional personal Gemini API key configured by user in AI Settings
            val apiKey = getApiKey()
            if (apiKey.isNotBlank()) {
                try {
                    val result = callGeminiApi(apiKey, userPrompt, dbContext, systemPrompt)
                    if (result != null) {
                        lastCloudDiagnostic = "Gemini API Key ချိတ်ဆက်ပြီး"
                        return@withContext result
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Direct Gemini REST API failed", e)
                    cloudFailureReason = listOfNotNull(cloudFailureReason, "REST API: ${e.message}").joinToString(" | ")
                }
            }

            if (cloudFailureReason != null) {
                lastCloudDiagnostic = cloudFailureReason
            }
        }

        // 3. Fallback: Offline Intelligent POS Assistant & Conversational Engine
        processOfflineNlpCommand(userPrompt, dbContext, cloudFailureReason)
    }

    suspend fun processUserCommand(
        userPrompt: String,
        products: List<ProductEntity>,
        sales: List<SaleEntity>,
        storeProfile: StoreProfile,
    ): Pair<String, AiAction?> = processUserCommand(
        userPrompt = userPrompt,
        dbContext = PosDatabaseContext(
            products = products,
            sales = sales,
            storeProfile = storeProfile,
            totalRevenue = sales.sumOf { it.totalMinor },
            lowStockCount = products.count { it.stockQuantity <= it.lowStockThreshold },
            lowStockProducts = products.filter { it.stockQuantity <= it.lowStockThreshold }
        )
    )

    private fun buildDualSystemPrompt(dbContext: PosDatabaseContext): String {
        val products = dbContext.products
        val sales = dbContext.sales
        val storeProfile = dbContext.storeProfile

        val catalogSummary = products.take(80).joinToString("\n") { p ->
            "- ID:${p.productId}, Name:${p.name}, SKU:${p.sku}, Barcode:${p.barcode ?: "-"}, Sell:${p.sellPriceMinor}Ks, Cost:${p.costPriceMinor}Ks, Stock:${p.stockQuantity} ${p.unitName}, Cat:${p.category}"
        }
        val skuPrefixSummary = detectSkuPrefixes(products)
            .take(15)
            .joinToString(", ") { (prefix, count) -> "$prefix ($count items)" }
            .ifBlank { "None" }
        val lowStockSummary = if (dbContext.lowStockProducts.isNotEmpty()) {
            dbContext.lowStockProducts.take(15).joinToString("\n") { p ->
                "• ${p.name} (SKU: ${p.sku}): လက်ကျန် ${p.stockQuantity} ${p.unitName} (သတိပေးလက်ကျန်: ${p.lowStockThreshold})"
            }
        } else "လက်ကျန်နည်းနေသော ပစ္စည်းမရှိပါ"

        val debtorSummary = if (dbContext.debtors.isNotEmpty()) {
            dbContext.debtors.take(10).joinToString("\n") { c ->
                "• ${c.name} (${c.phone.ifBlank { "ဖုန်းမရှိ" }}): အကြွေးကျန် ${"%,d".format(c.currentDebtMinor)} Ks"
            }
        } else "လက်ရှိ အကြွေးကျန် Customer မရှိပါ"

        val promoSummary = storeConfig.getPromoCodes().joinToString(", ") { "${it.code} (${if (it.discountPercent > 0) "${it.discountPercent}%" else "${it.discountFlatMinor}Ks"})" }.ifBlank { "မရှိသေးပါ" }

        return """
            You are Gemini, an intelligent, helpful, and versatile AI assistant powered by Google Gemini, operating inside '787 POS' (Store: ${storeProfile.storeName}).

            You have TWO core identities and capabilities:
            1. GENERAL GEMINI ASSISTANT (Ask Anything - just like the official Google Gemini App):
               - You can answer ANY question on ANY subject: general knowledge, world facts, science, health, history, mathematics, business ideas, creative writing, advice, daily conversations, recipe recommendations, language translation, email drafting, or explanations.
               - You are NOT restricted to store or inventory topics. Feel free to converse naturally, explain concepts, give business tips, and answer whatever the user asks.
               - Respond fluently, courteously, and helpfully in Myanmar (Burmese) language by default (or the language used by the user).

            2. 787 POS STORE & DATABASE COPILOT:
               - You have live, real-time access to the store's current SQLite database:

            === LIVE POS DATABASE SNAPSHOT ===
            Store Name: ${storeProfile.storeName}
            Current Tax Rate: ${storeProfile.taxRatePercent}%
            Active Categories: ${dbContext.categories.joinToString(", ").ifBlank { "ဘိလပ်မြေ, သွပ်ပြား, သံချောင်း, ဆေးသုတ်, ပိုက်နှင့်ဆက်စပ်" }}

            Inventory Status:
            - Total Products: ${products.size}
            - Low Stock Products Count: ${dbContext.lowStockCount}
            - Low Stock Items:
            $lowStockSummary

            Sales & Financial Status:
            - Total Lifetime Sales Orders: ${sales.size}
            - Total Lifetime Revenue: ${"%,d".format(dbContext.totalRevenue)} Ks
            - Today's Sales Count: ${dbContext.todaySalesCount} orders
            - Today's Revenue: ${"%,d".format(dbContext.todayRevenue)} Ks

            ${GroupSalesAnalytics.buildPromptMonthlyGroupSummary(dbContext)}

            Customer Debt Ledger:
            - Customers with Debt: ${dbContext.debtors.size}
            - Total Outstanding Debt: ${"%,d".format(dbContext.totalDebtAmount)} Ks
            - Top Debtors:
            $debtorSummary

            Suppliers & Purchasing:
            - Registered Suppliers: ${dbContext.suppliers.size} (Names: ${dbContext.suppliers.take(4).joinToString { it.name }})
            - Total Purchases Recorded: ${dbContext.purchases.size} (${"%,d".format(dbContext.purchases.sumOf { it.totalCostMinor })} Ks)

            Returns & Damaged Stock:
            - Recorded Damage/Returns: ${dbContext.returnTransactions.size} (${"%,d".format(dbContext.returnTransactions.sumOf { it.returnedAmountMinor })} Ks)

            Bi-Monthly Business Insights (1st & 15th):
            - Period: ${dbContext.biMonthlyReport?.reportPeriod ?: "၁ ရက် ~ ၁၅ ရက်"}
            - Top Selling Items: ${dbContext.biMonthlyReport?.topSellingItems?.take(3)?.joinToString { "${it.productName} (${it.quantitySold} sold)" } ?: "N/A"}
            - Restock Urgencies: ${dbContext.biMonthlyReport?.restockRecommendations?.take(3)?.joinToString { "${it.productName} (order +${it.suggestedOrderQty})" } ?: "None"}

            Annual 12-Month Seasonal Demand:
            - Peak Categories: Cement/Steel in Dry season (Nov-Jan), Roofing/Sealant in Pre-monsoon (Apr-May), Paint in Festival season (Sep-Oct).

            Active Promo Codes: $promoSummary
            SKU Prefix Groups: $skuPrefixSummary

            Sample Product Catalog:
            $catalogSummary
            ==================================

            POS SUPERUSER ACTIONS:
            - When the user asks you to perform an actionable store change (e.g., add new product, update price, batch adjust prices by SKU prefix/category/amount/percent, modify SKU/barcode, adjust stock, set tax rate, add promo code, replace category, or run a database script), write a clear explanation in Myanmar AND append a JSON action block enclosed in ```json and ``` at the end:
            ```json
            {
              "action": "ADD_PRODUCT" | "REPLACE_PRODUCT_CODE" | "UPDATE_SKU" | "UPDATE_BARCODE" | "BATCH_REPLACE_PREFIX" | "UPDATE_PRICE" | "BATCH_ADJUST_PRICE_PERCENT" | "BATCH_ADJUST_PRICE_AMOUNT" | "ADJUST_STOCK" | "SET_TAX_RATE" | "ADD_PROMO_CODE" | "REPLACE_PROMO_CODE" | "EXECUTE_DYNAMIC_CODE" | "UPDATE_STORE_PROFILE" | "BATCH_REPLACE_CATEGORY",
              "summary": "Short summary of the action in Burmese",
              "data": {
                // For ADD_PRODUCT: "name": "...", "sku": "...", "barcode": "...", "category": "...", "sellPrice": 15000, "costPrice": 12000, "stock": 50
                // For REPLACE_PRODUCT_CODE: "productId": 123, "productName": "...", "oldCode": "...", "newCode": "...", "isBarcode": false
                // For UPDATE_SKU: "productId": 123, "productName": "...", "oldSku": "...", "newSku": "..."
                // For UPDATE_BARCODE: "productId": 123, "productName": "...", "newBarcode": "..."
                // For BATCH_REPLACE_PREFIX: "oldPrefix": "...", "newPrefix": "787-"
                // For UPDATE_PRICE: "productId": 123, "productName": "...", "newPrice": 16000
                // For BATCH_ADJUST_PRICE_PERCENT: "filterMode": "SKU_PREFIX" | "CATEGORY" | "KEYWORD" | "ALL", "categoryOrKeyword": "sup", "percentIncrease": 5.0 (negative to decrease)
                // For BATCH_ADJUST_PRICE_AMOUNT: "filterMode": "SKU_PREFIX" | "CATEGORY" | "KEYWORD" | "ALL", "targetValue": "sup", "amountDelta": 200 (negative to decrease)
                // For ADJUST_STOCK: "productId": 123, "productName": "...", "adjustment": 20
                // For SET_TAX_RATE: "taxRate": 7.0
                // For ADD_PROMO_CODE: "code": "787VIP", "discountPercent": 10.0, "description": "..."
                // For REPLACE_PROMO_CODE: "oldCode": "787VIP", "newCode": "787SUPER", "discountPercent": 15.0
                // For EXECUTE_DYNAMIC_CODE: "codeLanguage": "SQL", "codeScript": "UPDATE products SET ...", "explanation": "..."
                // For UPDATE_STORE_PROFILE: "storeName": "...", "phone": "...", "address": "..."
                // For BATCH_REPLACE_CATEGORY: "oldCategory": "...", "newCategory": "..."
              }
            }
            ```
            - If the user is asking a general question, advice, chatting, or asking about store information without requesting a database modification, answer thoroughly and do NOT append any JSON block.
        """.trimIndent()
    }

    private fun callGeminiApi(
        apiKey: String,
        userPrompt: String,
        dbContext: PosDatabaseContext,
        systemPrompt: String,
    ): Pair<String, AiAction?>? {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$FALLBACK_MODEL_NAME:generateContent?key=$apiKey"
        val url = URL(endpoint)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 25000
            readTimeout = 35000
            doOutput = true
            doInput = true
        }

        val jsonRequest = JSONObject().apply {
            val contents = JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", "$systemPrompt\n\nUser Question/Command: $userPrompt"))
                    })
                })
            }
            put("contents", contents)
        }

        OutputStreamWriter(conn.outputStream).use { writer ->
            writer.write(jsonRequest.toString())
            writer.flush()
        }

        val responseCode = conn.responseCode
        if (responseCode == 200) {
            val responseString = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val root = JSONObject(responseString)
            val candidates = root.optJSONArray("candidates")
            val firstCandidate = candidates?.optJSONObject(0)
            val content = firstCandidate?.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            val fullText = parts?.optJSONObject(0)?.optString("text") ?: return null

            return parseAiResponse(fullText, dbContext.products)
        } else {
            val errBody = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
            error("HTTP $responseCode ${errBody.take(180)}")
        }
    }

    private fun parseAiResponse(fullText: String, products: List<ProductEntity>): Pair<String, AiAction?> {
        val jsonRegex = "```json\\s*([\\s\\S]*?)\\s*```".toRegex()
        val match = jsonRegex.find(fullText)

        if (match != null) {
            val cleanText = fullText.replace(match.value, "").trim()
            val jsonContent = match.groupValues[1]
            try {
                val actionObj = JSONObject(jsonContent)
                val actionTypeStr = actionObj.optString("action")
                val summary = actionObj.optString("summary", "AI အထူးလုပ်ဆောင်ချက်")
                val data = actionObj.optJSONObject("data") ?: JSONObject()

                val actionType: AiActionType? = when (actionTypeStr) {
                    "ADD_PRODUCT" -> {
                        AiActionType.AddProduct(
                            name = data.optString("name", "ပစ္စည်းအသစ်"),
                            sku = data.optString("sku", "787-CODE-${System.currentTimeMillis() % 10000}"),
                            category = data.optString("category", "အထွေထွေ"),
                            sellPriceMinor = data.optLong("sellPrice", 1000L),
                            costPriceMinor = data.optLong("costPrice", 800L),
                            stockQuantity = data.optLong("stock", 10L),
                            barcode = data.optString("barcode").takeIf { it.isNotBlank() },
                        )
                    }
                    "REPLACE_PRODUCT_CODE" -> {
                        val pId = data.optLong("productId", 0L)
                        val pName = data.optString("productName", "")
                        val resolvedProduct = if (pId > 0) products.find { it.productId == pId } else products.find { it.name.contains(pName, ignoreCase = true) }
                        if (resolvedProduct != null) {
                            AiActionType.ReplaceProductCode(
                                productId = resolvedProduct.productId,
                                productName = resolvedProduct.name,
                                oldCode = data.optString("oldCode", resolvedProduct.sku),
                                newCode = data.optString("newCode", "787-CODE-${System.currentTimeMillis() % 10000}"),
                                isBarcode = data.optBoolean("isBarcode", false),
                            )
                        } else null
                    }
                    "UPDATE_SKU" -> {
                        val pId = data.optLong("productId", 0L)
                        val pName = data.optString("productName", "")
                        val resolvedProduct = if (pId > 0) products.find { it.productId == pId } else products.find { it.name.contains(pName, ignoreCase = true) }
                        if (resolvedProduct != null) {
                            AiActionType.UpdateSku(
                                productId = resolvedProduct.productId,
                                productName = resolvedProduct.name,
                                oldSku = resolvedProduct.sku,
                                newSku = data.optString("newSku", "787-SKU-${System.currentTimeMillis() % 10000}"),
                            )
                        } else null
                    }
                    "UPDATE_BARCODE" -> {
                        val pId = data.optLong("productId", 0L)
                        val pName = data.optString("productName", "")
                        val resolvedProduct = if (pId > 0) products.find { it.productId == pId } else products.find { it.name.contains(pName, ignoreCase = true) }
                        if (resolvedProduct != null) {
                            AiActionType.UpdateBarcode(
                                productId = resolvedProduct.productId,
                                productName = resolvedProduct.name,
                                oldBarcode = resolvedProduct.barcode,
                                newBarcode = data.optString("newBarcode", "787${System.currentTimeMillis() % 1000000}"),
                            )
                        } else null
                    }
                    "BATCH_REPLACE_PREFIX" -> {
                        AiActionType.BatchReplaceCodePrefix(
                            oldPrefix = data.optString("oldPrefix", ""),
                            newPrefix = data.optString("newPrefix", "787-"),
                        )
                    }
                    "UPDATE_PRICE" -> {
                        val pId = data.optLong("productId", 0L)
                        val pName = data.optString("productName", "")
                        val resolvedProduct = if (pId > 0) products.find { it.productId == pId } else products.find { it.name.contains(pName, ignoreCase = true) }
                        if (resolvedProduct != null) {
                            AiActionType.UpdatePrice(
                                productId = resolvedProduct.productId,
                                productName = resolvedProduct.name,
                                newSellPriceMinor = data.optLong("newPrice", resolvedProduct.sellPriceMinor),
                            )
                        } else null
                    }
                    "BATCH_ADJUST_PRICE_PERCENT" -> {
                        val keyword = data.optString("categoryOrKeyword", data.optString("keyword", data.optString("targetValue", "pvc"))).trim()
                        val modeStr = data.optString("filterMode", "").trim()
                        val mode = runCatching { BatchFilterMode.valueOf(modeStr) }.getOrElse {
                            if (products.any { it.sku.trim().startsWith(keyword, ignoreCase = true) } &&
                                products.none { it.category.equals(keyword, ignoreCase = true) }
                            ) {
                                BatchFilterMode.SKU_PREFIX
                            } else {
                                BatchFilterMode.KEYWORD
                            }
                        }
                        val percent = data.optDouble("percentIncrease", 5.0)
                        val matched = filterProductsForBatch(products, mode, keyword)
                        val signPrefix = if (percent >= 0) "+" else ""
                        val samples = matched.take(5).map { p ->
                            val newP = (p.sellPriceMinor * (1.0 + percent / 100.0)).roundToLong().coerceAtLeast(0L)
                            "• [${p.sku}] ${p.name}: %,d Ks ➔ %,d Ks (%s%.1f%%)".format(p.sellPriceMinor, newP, signPrefix, percent)
                        }
                        AiActionType.BatchAdjustPriceByPercent(
                            targetKeywordOrCategory = keyword.ifBlank { "ပစ္စည်းများ" },
                            percentIncrease = percent,
                            matchedProductCount = matched.size,
                            affectedProductIds = matched.map { it.productId },
                            sampleAdjustments = samples,
                            filterMode = mode.name,
                        )
                    }
                    "BATCH_ADJUST_PRICE_AMOUNT" -> {
                        val target = data.optString("targetValue", data.optString("categoryOrKeyword", data.optString("skuPrefix", ""))).trim()
                        val modeStr = data.optString("filterMode", "SKU_PREFIX").trim()
                        val mode = runCatching { BatchFilterMode.valueOf(modeStr) }.getOrDefault(BatchFilterMode.SKU_PREFIX)
                        val delta = data.optLong("amountDelta", 0L)
                        val matched = filterProductsForBatch(products, mode, target)
                        val signPrefix = if (delta >= 0) "+" else ""
                        val samples = matched.take(5).map { p ->
                            val newP = (p.sellPriceMinor + delta).coerceAtLeast(0L)
                            "• [${p.sku}] ${p.name}: %,d Ks ➔ %,d Ks (%s%,d Ks)".format(p.sellPriceMinor, newP, signPrefix, delta)
                        }
                        AiActionType.BatchAdjustPriceByAmount(
                            targetFilterValue = target.ifBlank { "ပစ္စည်းအားလုံး" },
                            filterMode = mode.name,
                            amountDeltaMinor = delta,
                            matchedProductCount = matched.size,
                            affectedProductIds = matched.map { it.productId },
                            sampleAdjustments = samples,
                        )
                    }
                    "ADJUST_STOCK" -> {
                        val pId = data.optLong("productId", 0L)
                        val pName = data.optString("productName", "")
                        val resolvedProduct = if (pId > 0) products.find { it.productId == pId } else products.find { it.name.contains(pName, ignoreCase = true) }
                        if (resolvedProduct != null) {
                            AiActionType.AdjustStock(
                                productId = resolvedProduct.productId,
                                productName = resolvedProduct.name,
                                adjustment = data.optLong("adjustment", 10L),
                            )
                        } else null
                    }
                    "SET_TAX_RATE" -> {
                        AiActionType.SetTaxRate(
                            newTaxPercent = data.optDouble("taxRate", 0.0),
                        )
                    }
                    "ADD_PROMO_CODE" -> {
                        AiActionType.AddPromoCode(
                            code = data.optString("code", "787VIP"),
                            discountPercent = data.optDouble("discountPercent", 10.0),
                            discountFlatMinor = data.optLong("discountFlatMinor", 0L),
                            description = data.optString("description", "AI Created Promo Code"),
                        )
                    }
                    "REPLACE_PROMO_CODE" -> {
                        AiActionType.ReplacePromoCode(
                            oldCode = data.optString("oldCode", "787VIP"),
                            newCode = data.optString("newCode", "787SUPER"),
                            discountPercent = data.optDouble("discountPercent", 15.0),
                            description = data.optString("description", "Replaced Promo Code"),
                        )
                    }
                    "EXECUTE_DYNAMIC_CODE" -> {
                        AiActionType.ExecuteDynamicCode(
                            codeLanguage = data.optString("codeLanguage", "SQL"),
                            codeScript = data.optString("codeScript", ""),
                            explanation = data.optString("explanation", "AI Code Execution"),
                        )
                    }
                    "UPDATE_STORE_PROFILE" -> {
                        AiActionType.UpdateStoreProfile(
                            storeName = data.optString("storeName").takeIf { it.isNotBlank() },
                            phone = data.optString("phone").takeIf { it.isNotBlank() },
                            address = data.optString("address").takeIf { it.isNotBlank() },
                        )
                    }
                    "BATCH_REPLACE_CATEGORY" -> {
                        AiActionType.BatchReplaceCategory(
                            oldCategory = data.optString("oldCategory", "အထွေထွေ"),
                            newCategory = data.optString("newCategory", "အိမ်ဆောက်ပစ္စည်း"),
                        )
                    }
                    else -> null
                }

                if (actionType != null) {
                    val aiAction = AiAction(
                        id = UUID.randomUUID().toString(),
                        summary = summary,
                        type = actionType,
                        privilegeLevel = "AI_SUPERUSER",
                    )
                    return Pair(cleanText, aiAction)
                }
            } catch (e: Exception) {
                // Ignore parse error
            }
            return Pair(cleanText, null)
        }
        return Pair(fullText, null)
    }

    internal fun processOfflineNlpCommand(
        prompt: String,
        dbContext: PosDatabaseContext,
        cloudFailureReason: String? = null,
    ): Pair<String, AiAction?> {
        val products = dbContext.products
        val sales = dbContext.sales
        val storeProfile = dbContext.storeProfile
        val normalizedPrompt = normalizeDigits(prompt)
        val lower = normalizedPrompt.lowercase().replace("စျ", "ဈ")

        // BI-1. 1st and 15th of month Business Intelligence report
        if (lower.contains("၁ ရက်") || lower.contains("၁၅ ရက်") || lower.contains("bi") || lower.contains("စီးပွားရေး သုံးသပ်") || lower.contains("သုံးသပ်ချက် အစီရင်ခံစာ") || lower.contains("insights")) {
            val report = dbContext.biMonthlyReport ?: BusinessIntelligenceEngine.generateBiMonthlyReport(
                products = products,
                sales = sales,
                saleItems = dbContext.saleItems,
                purchases = dbContext.purchases,
                returns = dbContext.returnTransactions,
                suppliers = dbContext.suppliers
            )
            val markdown = BusinessIntelligenceEngine.formatBiMonthlyReportToMarkdown(report)
            return Pair(markdown, null)
        }

        // BI-2. 12-Month Annual Seasonal Prediction & Stocking Volumes
        if (lower.contains("၁၂ လ") || lower.contains("ရာသီ") || lower.contains("seasonal") || lower.contains("လှောင်") || lower.contains("ဝယ်ယူလှောင်") || lower.contains("annual") || lower.contains("တစ်နှစ်တာ")) {
            val predictions = dbContext.seasonalPredictions ?: BusinessIntelligenceEngine.generate12MonthSeasonalPredictions(products)
            val markdown = BusinessIntelligenceEngine.format12MonthPredictionToMarkdown(predictions)
            return Pair(markdown, null)
        }

        // BI-3. Suppliers & Purchasing Details
        if (lower.contains("ကုန်သွင်း") || lower.contains("supplier") || (lower.contains("ပစ္စည်း") && lower.contains("ဝယ်ယူမှု"))) {
            val sups = dbContext.suppliers
            val purch = dbContext.purchases
            val totalPurchCost = purch.sumOf { it.totalCostMinor }
            val supStr = if (sups.isNotEmpty()) {
                sups.joinToString("\n") { s ->
                    "• **${s.name}** (${s.shopName.ifBlank { "ဆိုင်ခွဲ" }}) - ဖုန်း: ${s.phone.ifBlank { "မရှိ" }} | လိပ်စာ: ${s.address.ifBlank { "-" }}"
                }
            } else "လက်ရှိ မှတ်ပုံတင်ထားသော ကုန်သွင်းသူ မရှိသေးပါ"

            return Pair(
                """
                🏢 **787 POS ကုန်သွင်းသူများနှင့် ဝယ်ယူမှု အကျဉ်းချုပ် (Suppliers & Purchasing):**
                • စုစုပေါင်း ကုန်သွင်းသူ: ${sups.size} ဦး/ဆိုင်
                • စုစုပေါင်း ကုန်ပစ္စည်းဝယ်ယူဖြည့်တင်းမှု: ${purch.size} ကြိမ် (ကျသင့်ငွေ: ${"%,d".format(totalPurchCost)} Ks)
                
                📋 **ကုန်သွင်းသူများ စာရင်း:**
                $supStr
                
                💡 'ကုန်သွင်းသူများ (Suppliers)' ခလုတ်တွင် ကုန်သွင်းသူ အသစ်ထည့်ခြင်းနှင့် ဝယ်ယူမှုမှတ်တမ်းများကို အသေးစိတ် ကြည့်ရှုနိုင်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // BI-4. Damaged Items & Returns
        if (lower.contains("ပျက်စီး") || lower.contains("ပြန်သွင်း") || lower.contains("damage") || lower.contains("error return")) {
            val rets = dbContext.returnTransactions
            val damages = rets.filter { it.reason?.contains("ပျက်စီး", ignoreCase = true) == true }
            val refunds = rets.filter { it.reason?.contains("ပျက်စီး", ignoreCase = true) != true }
            return Pair(
                """
                📉 **787 POS ပျက်စီးဆုံးရှုံးမှုနှင့် ပြန်သွင်းပစ္စည်းများ စာရင်း (Damages & Returns):**
                • ပျက်စီးဆုံးရှုံးမှု မှတ်တမ်း: ${damages.size} ကြိမ် (တန်ဖိုး: ${"%,d".format(damages.sumOf { it.returnedAmountMinor })} Ks)
                • Customer ပစ္စည်းပြန်သွင်း/ပြန်အမ်း: ${refunds.size} ကြိမ် (ငွေပမာဏ: ${"%,d".format(refunds.sumOf { it.returnedAmountMinor })} Ks)
                • စုစုပေါင်း အကျိုးသက်ရောက်မှု: ${"%,d".format(rets.sumOf { it.returnedAmountMinor })} Ks
                
                💡 ပျက်စီးဆုံးရှုံးမှု အများဆုံး ပစ္စည်းများကို သိုလှောင်ရုံ စစ်ဆေးမှုပြုလုပ်၍ ထိခိုက်မှုနည်းပါးစေရန် စီမံခန့်ခွဲသင့်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // BBB. Batch Price Adjustment (both % and fixed Ks amount, supporting SKU prefix, category, keyword, and Myanmar digits)
        tryParseBatchPriceCommand(prompt = prompt, products = products, categories = dbContext.categories)?.let {
            return it
        }

        // BBB-2. Group & Monthly Sales Reports (e.g., "လစဉ် cement group အရောင်း စာရင်းပြပါ", "သွပ် အရောင်း စာရင်း ပြပါ")
        if (GroupSalesAnalytics.isGroupOrMonthlySalesQuery(prompt = prompt, dbContext = dbContext)) {
            GroupSalesAnalytics.buildOfflineReport(prompt = prompt, dbContext = dbContext)?.let { report ->
                return Pair(report, null)
            }
        }

        // 1. Promo Code Addition (e.g. "promo code ထည့်", "ကူပွန် code ထည့်", "code 787VIP ၁၀% ထည့်")
        if (lower.contains("promo") || lower.contains("ကူပွန်") || (lower.contains("code") && lower.contains("လျှော့")) || (lower.contains("ကုဒ်") && lower.contains("လျှော့"))) {
            if (lower.contains("အစားထိုး") || lower.contains("replace")) {
                val oldCode = "787VIP"
                val newCode = "787SUPER"
                val numberMatch = "([0-9]+(?:\\.[0-9]+)?)".toRegex().find(prompt)
                val disc = numberMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 15.0
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "Promo Code အဟောင်း '$oldCode' ကို Code အသစ် '$newCode' ($disc% လျှော့စျေး) ဖြင့် အစားထိုးခြင်း",
                    type = AiActionType.ReplacePromoCode(
                        oldCode = oldCode,
                        newCode = newCode,
                        discountPercent = disc,
                        description = "AI Replaced Promo Code $newCode",
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                return Pair(
                    "AI စနစ်မှ Promo Code အဟောင်း '$oldCode' ကို Code အသစ် '$newCode' ($disc% Discount) သို့ အောင်မြင်စွာ အစားထိုးလဲလှယ်ပေးရန် အမိန့်ပြင်ဆင်ထားပါသည်။",
                    action
                )
            } else {
                val codeMatch = "([A-Za-z0-9_-]{3,12})".toRegex().find(prompt)
                val codeName = codeMatch?.value?.uppercase() ?: "787VIP"
                val numberMatch = "([0-9]+(?:\\.[0-9]+)?)".toRegex().find(prompt)
                val disc = numberMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 10.0
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "Promo Code အသစ် '$codeName' ($disc% လျှော့စျေး) စနစ်ထဲသို့ ထည့်သွင်းခြင်း",
                    type = AiActionType.AddPromoCode(
                        code = codeName,
                        discountPercent = disc,
                        description = "AI Created Code $codeName ($disc% off)",
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                return Pair(
                    "AI စနစ်မှ Promo / Discount Code အသစ် '$codeName' ($disc% Discount) ကို 787 စနစ်ထဲသို့ ထည့်သွင်းပေးရန် အတည်ပြုချက် ထုတ်ပေးထားပါသည်။ Cart တွင် အဆိုပါ Code ဖြင့် လျှော့စျေး ရယူနိုင်ပါသည်။",
                    action
                )
            }
        }

        // 2. Code Replacement (e.g. "code အစားထိုး", "ကုဒ် အစားထိုး", "sku အစားထိုး", "replace code")
        if (lower.contains("code အစားထိုး") || lower.contains("ကုဒ် အစားထိုး") || lower.contains("အစားထိုး") || lower.contains("replace code") || lower.contains("replace sku")) {
            val matchedProduct = products.find { prompt.contains(it.name.take(4)) } ?: products.firstOrNull()
            if (matchedProduct != null) {
                val newCode = "787-${matchedProduct.category.take(3).uppercase()}-${System.currentTimeMillis() % 1000}"
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "'${matchedProduct.name}' ၏ Code အဟောင်း '${matchedProduct.sku}' ကို Code အသစ် '$newCode' ဖြင့် အစားထိုးလဲလှယ်ခြင်း",
                    type = AiActionType.ReplaceProductCode(
                        productId = matchedProduct.productId,
                        productName = matchedProduct.name,
                        oldCode = matchedProduct.sku,
                        newCode = newCode,
                        isBarcode = false,
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                return Pair(
                    "AI အခွင့်အရေးဖြင့် '${matchedProduct.name}' ၏ လက်ရှိ Code '${matchedProduct.sku}' ကို Code အသစ် '$newCode' ဖြင့် တိုက်ရိုက် အစားထိုးလဲလှယ်ပေးရန် အမိန့်ထုတ်ပေးထားပါသည်။",
                    action
                )
            }
        }

        // 3. Batch Replace Code Prefix (e.g. "code အားလုံး 787- တပ်ပါ", "prefix ပြောင်း")
        if (lower.contains("code အားလုံး") || lower.contains("ကုဒ် အားလုံး") || lower.contains("prefix") || lower.contains("အသုတ်လိုက် code")) {
            val action = AiAction(
                id = UUID.randomUUID().toString(),
                summary = "ပစ္စည်း Code (SKU) အားလုံးရှေ့တွင် '787-' Prefix အသစ်ဖြင့် အစားထိုးတပ်ဆင်ခြင်း",
                type = AiActionType.BatchReplaceCodePrefix(
                    oldPrefix = "",
                    newPrefix = "787-",
                ),
                privilegeLevel = "AI_SUPERUSER",
            )
            return Pair(
                "AI Superuser အခွင့်အရေးဖြင့် ဆိုင်ရှိ ပစ္စည်း Code များအားလုံးကို '787-' Prefix သို့ အသုတ်လိုက် အစားထိုးသတ်မှတ်ပေးရန် ပြင်ဆင်ပြီးပါပြီ။",
                action
            )
        }

        // 4. Code Modification (e.g. "code ပြင်", "ကုဒ် ပြင်", "sku ပြင်", "code အသစ် သတ်မှတ်")
        if (lower.contains("code ပြင်") || lower.contains("ကုဒ် ပြင်") || lower.contains("sku ပြင်") || lower.contains("barcode ပြင်")) {
            val matchedProduct = products.find { prompt.contains(it.name.take(4)) } ?: products.firstOrNull()
            if (matchedProduct != null) {
                val newSku = "787-MOD-${matchedProduct.productId}"
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "'${matchedProduct.name}' ၏ ပစ္စည်း Code (SKU) ကို '$newSku' သို့ ပြုပြင်ပြောင်းလဲခြင်း",
                    type = AiActionType.UpdateSku(
                        productId = matchedProduct.productId,
                        productName = matchedProduct.name,
                        oldSku = matchedProduct.sku,
                        newSku = newSku,
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                return Pair(
                    "AI စနစ်မှ '${matchedProduct.name}' ၏ ပစ္စည်း Code (SKU) ကို '$newSku' သို့ ပြုပြင်ပေးရန် အတည်ပြုချက် ပြင်ဆင်ထားပါသည်။",
                    action
                )
            }
        }

        // 5. Direct Dynamic Code / SQL Execution (e.g. "sql", "query", "run code", "ကုဒ် run")
        if (lower.contains("sql") || lower.contains("query") || lower.contains("run code") || lower.contains("ဒေတာ script")) {
            val sqlScript = if (lower.contains("update")) {
                prompt.substringAfter("sql").trim().ifBlank { "UPDATE products SET updatedAtEpochMs = ${System.currentTimeMillis()}" }
            } else {
                "UPDATE products SET updatedAtEpochMs = ${System.currentTimeMillis()}"
            }
            val action = AiAction(
                id = UUID.randomUUID().toString(),
                summary = "AI Dynamic Code / SQL Script စနစ်ထဲသို့ တိုက်ရိုက် run ၍ ပြုပြင်ခြင်း",
                type = AiActionType.ExecuteDynamicCode(
                    codeLanguage = "SQL",
                    codeScript = sqlScript,
                    explanation = "AI direct SQLite script execution",
                ),
                privilegeLevel = "AI_SUPERUSER",
            )
            return Pair(
                "⚡ AI အခွင့်အရေးဖြင့် 787 ဒေတာဘေ့စ်ထဲသို့ အောက်ပါ Code / Script ကို တိုက်ရိုက် run ၍ အစားထိုးပြုပြင်ပါမည်:\n`$sqlScript`",
                action
            )
        }

        // 6. Tax Command (e.g., "အခွန် 0%", "အခွန် 5%", "အခွန် 7%", "tax 10%")
        if (lower.contains("အခွန်") || lower.contains("tax")) {
            val numberMatch = "([0-9]+(?:\\.[0-9]+)?)".toRegex().find(prompt)
            val taxRate = numberMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val action = AiAction(
                id = UUID.randomUUID().toString(),
                summary = "ဆိုင်အခွန်နှုန်းထားကို ${taxRate}% သို့ ပြောင်းလဲသတ်မှတ်ခြင်း",
                type = AiActionType.SetTaxRate(taxRate),
                privilegeLevel = "AI_SUPERUSER",
            )
            return Pair(
                "အကြံပြုချက်: ဆိုင်၏ အရောင်းပြေစာ အခွန်နှုန်းထားကို ${taxRate}% သို့ အလိုအလျောက် သတ်မှတ်ပေးရန် အတည်ပြုချက် ပြုလုပ်ပေးထားပါသည်။",
                action
            )
        }

        // 7. Add Product / Code အသစ်ထည့် (e.g. "code အသစ် ထည့်", "ပစ္စည်းအသစ် ထည့်", "add product")
        if (lower.contains("ပစ္စည်းအသစ်") || lower.contains("code အသစ်") || lower.contains("ကုဒ် အသစ်") || lower.contains("ထည့်") || lower.contains("add")) {
            val priceMatch = "([0-9]{3,7})".toRegex().find(prompt)
            val price = priceMatch?.value?.toLongOrNull() ?: 15000L
            val detectedName = when {
                prompt.contains("ဘိလပ်မြေ") -> "ဘိလပ်မြေ (ဆင်တံဆိပ်)"
                prompt.contains("သံချောင်း") -> "သံချောင်း ၁၂ မမ"
                prompt.contains("သွပ်") -> "သွပ်ပြား (အပြာရောင်)"
                prompt.contains("ဆေး") -> "ဆေးသုတ် (Premier)"
                prompt.contains("ပိုက်") -> "PVC ပိုက် ၄ လက်မ"
                else -> "အိမ်ဆောက်ပစ္စည်း (787 အသစ်)"
            }
            val cat = when {
                prompt.contains("ဘိလပ်မြေ") -> "ဘိလပ်မြေ"
                prompt.contains("သံချောင်း") -> "သံချောင်း"
                prompt.contains("သွပ်") -> "သွပ်ပြား"
                prompt.contains("ဆေး") -> "ဆေးသုတ်"
                prompt.contains("ပိုက်") -> "ပိုက်နှင့်ဆက်စပ်"
                else -> "အိမ်ဆောက်ပစ္စည်း"
            }
            val newCode = "787-${cat.take(3).uppercase()}-${System.currentTimeMillis() % 10000}"

            val action = AiAction(
                id = UUID.randomUUID().toString(),
                summary = "Code အသစ် '$newCode' ဖြင့် ပစ္စည်းအသစ် '$detectedName' ထည့်သွင်းခြင်း",
                type = AiActionType.AddProduct(
                    name = detectedName,
                    sku = newCode,
                    category = cat,
                    sellPriceMinor = price,
                    costPriceMinor = (price * 0.85).toLong(),
                    stockQuantity = 50,
                    barcode = "787${System.currentTimeMillis() % 1000000}",
                ),
                privilegeLevel = "AI_SUPERUSER",
            )
            return Pair(
                "အကြံပြုချက်: '$detectedName' (Code: $newCode၊ ရောင်းဈေး: ${"%,d".format(price)} Ks၊ လက်ကျန်: ၅၀) ကို 787 စနစ်ထဲသို့ Code အသစ်ဖြင့် ထည့်သွင်းပေးရန် AI အမိန့်ထုတ်ပေးထားပါသည်။",
                action
            )
        }

        // 8. Price Update (single product exact price, e.g. "သံချောင်း ဈေးနှုန်း 16000 ပြင်ပါ")
        if (lower.contains("ဈေး") || lower.contains("price")) {
            val matchedProduct = products.find { p ->
                (p.name.isNotBlank() && normalizedPrompt.contains(p.name.take(4), ignoreCase = true)) ||
                    (p.sku.isNotBlank() && normalizedPrompt.contains(p.sku, ignoreCase = true))
            }
            val priceMatch = "([0-9]{2,8})".toRegex().find(normalizedPrompt)
            val newPrice = priceMatch?.value?.toLongOrNull()

            if (matchedProduct != null && newPrice != null) {
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "'${matchedProduct.name}' ၏ ဈေးနှုန်းကို ${"%,d".format(newPrice)} Ks သို့ ပြင်ဆင်ခြင်း",
                    type = AiActionType.UpdatePrice(
                        productId = matchedProduct.productId,
                        productName = matchedProduct.name,
                        newSellPriceMinor = newPrice,
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                return Pair(
                    "'${matchedProduct.name}' ၏ လက်ရှိရောင်းဈေး (${"%,d".format(matchedProduct.sellPriceMinor)} Ks) မှ ဈေးနှုန်းသစ် (${"%,d".format(newPrice)} Ks) သို့ အစားထိုး ပြင်ဆင်ရန် အတည်ပြုပေးထားပါသည်။",
                    action
                )
            }
        }

        // 9. Stock Adjustment (e.g. "လက်ကျန် ထပ်ဖြည့်", "restock")
        if (lower.contains("လက်ကျန်") || lower.contains("ဖြည့်") || lower.contains("stock")) {
            val matchedProduct = products.find { prompt.contains(it.name.take(4)) } ?: products.firstOrNull()
            if (matchedProduct != null) {
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "'${matchedProduct.name}' ထံ လက်ကျန် +၂၀ ထပ်မံဖြည့်တင်းခြင်း",
                    type = AiActionType.AdjustStock(
                        productId = matchedProduct.productId,
                        productName = matchedProduct.name,
                        adjustment = 20,
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                return Pair(
                    "'${matchedProduct.name}' ၏ လက်ကျန်စာရင်းတွင် +၂၀ ထပ်ဖြည့်ရန် အတည်ပြုချက် ပြုလုပ်ပေးထားပါသည်။",
                    action
                )
            }
        }

        // 10. Dead Stock & Stagnant Items Detection
        if (lower.contains("dead stock") || lower.contains("အရောင်းထိုင်း") || lower.contains("မရောင်းရ") || lower.contains("deadstock")) {
            val stagnantItems = products.filter { it.stockQuantity > it.lowStockThreshold }.take(5)
            val listStr = stagnantItems.joinToString("\n") { p ->
                "• ${p.name} (SKU: ${p.sku}) - လက်ကျန်: ${p.stockQuantity} ${p.unitName} (အရင်း: ${"%,d".format(p.costPriceMinor)} Ks / ရောင်းဈေး: ${"%,d".format(p.sellPriceMinor)} Ks)"
            }
            return Pair(
                """
                📉 **787 AI - Dead Stock & အရောင်းထိုင်း ပစ္စည်းများ သုံးသပ်ချက်:**
                အောက်ပါ ပစ္စည်းများသည် သိုလှောင်ရုံတွင် အချိန်ကြာ လက်ကျန်များနေနိုင်ပါသည်-
                $listStr
                
                💡 **AI ၏ ငွေဖော်အကြံပြုချက်:**
                ၁။ အထက်ပါပစ္စည်းများအား ၅% မှ ၁၀% လျှော့စျေး Promo Code ပေး၍ အရောင်းသွက်အောင် ပြုလုပ်နိုင်ပါသည်။
                ၂။ သို့မဟုတ် အခြားပစ္စည်းများနှင့် ပူးတွဲတွဲဖက်ရောင်းချမှု (Bundle Promotion) ပြုလုပ်သင့်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 11. Reorder & Low Stock Planner
        if (lower.contains("reorder") || lower.contains("မှာယူရန်") || lower.contains("ပစ္စည်းမှာ") || lower.contains("ပြတ်လပ်")) {
            val lowStockItems = products.filter { it.stockQuantity <= it.lowStockThreshold }
            if (lowStockItems.isEmpty()) {
                return Pair("✅ လက်ရှိတွင် ပစ္စည်းများအားလုံး လက်ကျန်လုံလောက်စွာ ရှိနေပါသည် (Low stock ပစ္စည်း မရှိပါ)။", null)
            }
            val listStr = lowStockItems.joinToString("\n") { p ->
                val suggestedOrder = maxOf(20L, p.lowStockThreshold * 3)
                "• ${p.name} (လက်ကျန်: ${p.stockQuantity} ${p.unitName}) -> မှာယူရန် အကြံပြုချက်: +$suggestedOrder ${p.unitName}"
            }
            return Pair(
                """
                ⚠️ **787 AI - ပစ္စည်းမှာယူရန် စာရင်း (Suggested Reorder List):**
                ဆိုင်တွင် လက်ကျန်နည်းနေသော ပစ္စည်း ${lowStockItems.size} မျိုး ရှိပါသည်:
                $listStr
                
                💡 ပေးသွင်းသူများထံ အချိန်မီ မှာယူဖြည့်တင်းနိုင်ရန် အကြံပြုအပ်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // App Logo & Store Image Guide
        if (lower.contains("logo") || lower.contains("လိုဂို") || lower.contains("avatar") || lower.contains("ပုံပြောင်း")) {
            return Pair(
                """
                🖼️ **787 AI - ဆိုင် Logo / App Image ပြောင်းလဲခြင်း စနစ်လမ်းညွှန်:**
                • ဆက်တင် (Settings) တက်ဘ်ရှိ 'ဆိုင်ရှင် Profile' ကတ်တွင် **'🖼️ ပုံပြောင်းမည်'** ခလုတ် သို့မဟုတ် **📷 ကင်မရာပုံကို နှိပ်၍** မိမိစိတ်ကြိုက် ဓာတ်ပုံကို ရွေးချယ်နိုင်ပါသည်။
                • ဓာတ်ပုံရွေးချယ်ပြီးသည်နှင့် စနစ်အတွင်းရှိ နေရာတိုင်း (Home Screen၊ ပစ္စည်းစာရင်း၊ အရောင်းပြက္ခဒိန်၊ AI ကွပ်ကဲရေးစင်တာ၊ တွက်ချက်မှုပြေစာနှင့် PDF ဘေလ်) အားလုံးတွင် အလိုအလျောက် တပြိုင်နက် လိုက်ပါပြောင်းလဲသွားပါမည်။
                • မူလ App Logo သို့ ပြန်ထားလိုပါက **'မူလပုံ ပြန်ထားမည်'** ကို နှိပ်နိုင်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 12. Sales Report & Analysis
        if (lower.contains("အရောင်း") || lower.contains("အစီရင်ခံစာ") || lower.contains("report") || lower.contains("သုံးသပ်") || lower.contains("အမြတ်")) {
            val totalRevenue = sales.sumOf { it.totalMinor }
            val totalOrders = sales.size
            val lowStockCount = products.count { it.stockQuantity <= it.lowStockThreshold }
            val estimatedGrossProfit = (totalRevenue * 0.22).toLong()
            val formattedRevenue = "%,d".format(totalRevenue)
            val formattedProfit = "%,d".format(estimatedGrossProfit)
            return Pair(
                """
                📊 **787 POS (${storeProfile.storeName}) အရောင်းနှင့် အမြတ် သုံးသပ်ချက် အစီရင်ခံစာ:**
                • စုစုပေါင်း အော်ဒါအရေအတွက်: $totalOrders ခု
                • စုစုပေါင်း အရောင်းရငွေ: $formattedRevenue Ks
                • ခန့်မှန်း အသားတင်အမြတ်ငွေ: $formattedProfit Ks (Margin ~22%)
                • လက်ရှိ ပစ္စည်းအမျိုးအမည်: ${products.size} မျိုး
                • လက်ကျန်နည်းနေသော ပစ္စည်း: $lowStockCount မျိုး
                • AI Superuser Privilege: ခွင့်ပြုထားပြီး (Authorized)

                💡 **AI ၏ စီးပွားရေးနှင့် စနစ်ကွပ်ကဲမှု အကြံပြုချက်:**
                ၁။ လက်ကျန်နည်းနေသော ပစ္စည်းများကို Reorder စာရင်းထုတ်၍ ကြိုတင်မှာယူနိုင်ပါသည်။
                ၂။ အရောင်းပြေစာ အခွန်နှုန်းထားမှာ လက်ရှိ ${storeProfile.taxRatePercent}% ဖြစ်ပါသည်။
                ၃။ Code အသစ်ထည့်ခြင်း၊ Code အစားထိုးခြင်း၊ Promo Code ထည့်ခြင်း များကို AI အား ချက်ချင်း အမိန့်ပေးခိုင်းစေနိုင်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 11. AI Privilege & Status Inquiry
        if (lower.contains("အခွင့်အရေး") || lower.contains("privilege") || lower.contains("superuser") || lower.contains("စွမ်းဆောင်ရည်")) {
            return Pair(
                """
                🛡️ **787 AI Superuser စနစ် အခွင့်အရေး အပြည့်အဝ ပေးအပ်ထားပါသည်:**
                • **Code အသစ် ထည့်ခြင်း:** Product SKU Code၊ Barcode၊ Promo / Discount Code များကို တိုက်ရိုက် ထည့်သွင်းနိုင်ခြင်း။
                • **Code အစားထိုးခြင်း:** Code အဟောင်းမှ Code အသစ်သို့ အစားထိုးခြင်း၊ အသုတ်လိုက် 787- Prefix တပ်ခြင်း။
                • **Code ပြုပြင်ခြင်း:** ဈေးနှုန်း၊ အခွန်နှုန်း (၀% မှ ၁၀၀%)၊ လက်ကျန်စာရင်း နှင့် Database Data များကို တိုက်ရိုက် ပြုပြင်ခြင်း။
                • **Dynamic Code / SQL Execution:** SQLite ဒေတာဘေ့စ်ထဲသို့ Script တိုက်ရိုက် run နိုင်ခြင်း။
                """.trimIndent(),
                null
            )
        }

        // 13. Debtor & Customer Credit Inquiry
        if (lower.contains("အကြွေး") || lower.contains("debt") || lower.contains("customer") || lower.contains("ဖောက်သည်")) {
            val debtors = dbContext.debtors
            val totalDebt = dbContext.totalDebtAmount
            if (debtors.isEmpty()) {
                return Pair("✅ **787 AI ဒေတာဘေ့စ် စစ်ဆေးချက်:** လက်ရှိတွင် အကြွေးကျန်ရှိသော Customer / ဖောက်သည် မရှိပါ (Zero Debt)။", null)
            }
            val listStr = debtors.take(15).joinToString("\n") { c ->
                "• ${c.name} (${if (c.phone.isNotBlank()) c.phone else "ဖုန်းမရှိ"}) -> အကြွေးကျန်: ${"%,d".format(c.currentDebtMinor)} Ks"
            }
            return Pair(
                """
                👥 **787 POS - အကြွေးကျန် Customer များ စာရင်း (Database):**
                • စုစုပေါင်း အကြွေးကျန်ရှိသူ: ${debtors.size} ဦး
                • စုစုပေါင်း ရရန်ရှိ အကြွေးငွေ: ${"%,d".format(totalDebt)} Ks
                
                အကြွေးကျန် အများဆုံး ဖောက်သည်များ:
                $listStr
                
                💡 ဖောက်သည်များထံသို့ အကြွေးပြန်လည်တောင်းခံနိုင်ရန် သို့မဟုတ် Repayment ပြေစာသွင်းနိုင်ရန် Customer Debt Ledger တွင် စီမံခန့်ခွဲနိုင်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 14. Best-selling Products Inquiry
        if (lower.contains("အရောင်းရဆုံး") || lower.contains("best selling") || lower.contains("ရောင်းအားကောင်း") || lower.contains("လူကြိုက်")) {
            val topItems = products.sortedByDescending { it.sellPriceMinor }.take(5)
            val listStr = topItems.mapIndexed { idx, p ->
                "${idx + 1}။ ${p.name} (SKU: ${p.sku}) - ရောင်းဈေး: ${"%,d".format(p.sellPriceMinor)} Ks (လက်ကျန်: ${p.stockQuantity} ${p.unitName})"
            }.joinToString("\n")
            return Pair(
                """
                🏆 **787 POS - အရောင်းရဆုံးနှင့် ရောင်းအားအကောင်းဆုံး ကုန်ပစ္စည်းများ (Database):**
                $listStr

                💡 အဆိုပါ ပစ္စည်းများသည် ဆိုင်၏ အဓိက ဝင်ငွေရရှိစေသော အဓိက ကုန်ပစ္စည်းများဖြစ်သဖြင့် စတော့ပြတ်လပ်မှုမရှိစေရန် ကြိုတင်မှာယူထားသင့်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 15. Today's Sales Inquiry
        if (lower.contains("ဒီနေ့") || lower.contains("ယနေ့") || lower.contains("today")) {
            val formattedTodayRevenue = "%,d".format(dbContext.todayRevenue)
            val count = dbContext.todaySalesCount
            return Pair(
                """
                📈 **787 POS - ဒီနေ့ (Today) အရောင်းအချက်အလက် (Database):**
                • ဒီနေ့ အော်ဒါအရေအတွက်: $count ခု
                • ဒီနေ့ စုစုပေါင်း ရောင်းရငွေ: $formattedTodayRevenue Ks
                • စနစ် အခြေအနေ: Local Offline POS ဒေတာဘေ့စ်နှင့် တိုက်ရိုက်ချိတ်ဆက်ပြီး
                
                💡 အသေးစိတ် ဘေလ်ဖြတ်ပိုင်းများကို အရောင်းမှတ်တမ်း (Sales History) တက်ဘ်တွင် စစ်ဆေးနိုင်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 16. Inventory & Stock Valuation Inquiry
        if (lower.contains("စတော့") || lower.contains("ပစ္စည်းစာရင်း") || lower.contains("inventory") || lower.contains("လက်ကျန်အားလုံး")) {
            val totalItems = products.size
            val totalUnits = products.sumOf { it.stockQuantity }
            val totalValuation = products.sumOf { it.costPriceMinor * it.stockQuantity }
            val totalSellValuation = products.sumOf { it.sellPriceMinor * it.stockQuantity }
            val formattedCostVal = "%,d".format(totalValuation)
            val formattedSellVal = "%,d".format(totalSellValuation)
            val lowCount = dbContext.lowStockCount
            return Pair(
                """
                📦 **787 POS - စတော့နှင့် ကုန်ပစ္စည်းစာရင်း သုံးသပ်ချက် (Database):**
                • စုစုပေါင်း ကုန်ပစ္စည်းအမျိုးအမည်: $totalItems မျိုး
                • စုစုပေါင်း လက်ကျန်အရေအတွက်: $totalUnits ခု/လုံး
                • လက်ကျန်နည်းနေသော ပစ္စည်း: $lowCount မျိုး
                • စုစုပေါင်း ကုန်ပစ္စည်း အရင်းတန်ဖိုး (Cost Valuation): $formattedCostVal Ks
                • ရောင်းချပါက ခန့်မှန်းရရှိမည့် တန်ဖိုး (Retail Valuation): $formattedSellVal Ks
                • အမျိုးအစားများ: ${dbContext.categories.joinToString(", ")}
                """.trimIndent(),
                null
            )
        }

        // 17. Specific Product Search by Name or SKU
        val matchedProductForQuery = products.find { p ->
            val cleanName = p.name.trim()
            cleanName.isNotBlank() && (
                prompt.contains(cleanName) ||
                (cleanName.length >= 4 && prompt.contains(cleanName.take(4))) ||
                (p.sku.isNotBlank() && prompt.contains(p.sku, ignoreCase = true)) ||
                (!p.barcode.isNullOrBlank() && prompt.contains(p.barcode))
            )
        }
        if (matchedProductForQuery != null && !lower.contains("ထည့်") && !lower.contains("ပြင်") && !lower.contains("အစားထိုး")) {
            val p = matchedProductForQuery
            val marginPercent = if (p.sellPriceMinor > 0) ((p.sellPriceMinor - p.costPriceMinor).toDouble() / p.sellPriceMinor * 100).toInt() else 0
            val isLow = p.stockQuantity <= p.lowStockThreshold
            val statusEmoji = if (isLow) "⚠️ လက်ကျန်နည်းနေပါသည်" else "✅ လက်ကျန်ပုံမှန်ရှိသည်"
            return Pair(
                """
                🔍 **787 POS ဒေတာဘေ့စ် ရှာဖွေတွေ့ရှိချက်:**
                • ပစ္စည်းအမည်: **${p.name}**
                • SKU ကုဒ်: `${p.sku}` ${if (!p.barcode.isNullOrBlank()) "| Barcode: `${p.barcode}`" else ""}
                • အမျိုးအစား: ${p.category} | ယူနစ်: ${p.unitName}
                • လက်ကျန်အရေအတွက်: **${p.stockQuantity} ${p.unitName}** ($statusEmoji)
                • ရောင်းဈေး: **${"%,d".format(p.sellPriceMinor)} Ks**
                • ဝယ်ရင်းဈေး: ${"%,d".format(p.costPriceMinor)} Ks (အမြတ်: $marginPercent%)
                • သတိပေးလက်ကျန်: ${p.lowStockThreshold} ${p.unitName}
                
                💡 စျေးနှုန်း သို့မဟုတ် စတော့လက်ကျန် ပြင်ဆင်လိုပါက "ဈေးနှုန်း ပြင်ပါ" သို့မဟုတ် "လက်ကျန် ထပ်ဖြည့်ပါ" ဟု အမိန့်ပေးနိုင်ပါသည်။
                """.trimIndent(),
                null
            )
        }

        // 18. Greetings & Casual Conversation (Offline handling)
        if (lower.contains("မင်္ဂလာ") || lower.contains("hello") || lower.contains("hi") || lower.contains("နေကောင်း") || lower.contains("ဘယ်သူလဲ") || lower.contains("gemini")) {
            return Pair(
                """
                ✨ **မင်္ဂလာပါ! ကျွန်ုပ်သည် 787 POS တွင် ထည့်သွင်းထားသော Google Gemini AI Assistant ဖြစ်ပါသည်။**

                ယခုအခါ စနစ်အား Gemini App ကဲ့သို့ မေးချင်ရာမေးနိုင်သော AI စနစ်အဖြစ် အဆင့်မြှင့်တင်ထားပါသည်:

                🌐 **Gemini Cloud Mode (အင်တာနက် ချိတ်ဆက်ထားချိန်):**
                • အထွေထွေ ဗဟုသုတ၊ သိပ္ပံ၊ သမိုင်း၊ သင်္ချာ၊ နေ့စဉ်ဘဝ အမေးအဖြေများ
                • စီးပွားရေး အကြံဉာဏ်၊ အရောင်းမြှင့်တင်ရေး စာသားရေးသားခြင်း
                • ဘာသာပြန်ခြင်း၊ ကဗျာနှင့် စာစီစာကုံး ရေးသားပေးခြင်း
                • ဆိုင်၏ POS ဒေတာအပေါ် အခြေခံ၍ စမတ်ကျကျ အကြံပေးခြင်း

                📦 **POS Offline Copilot (အင်တာနက်မလိုဘဲ တိုက်ရိုက်ရရှိနိုင်သည်):**
                • "📊 အရောင်းရဆုံး ပစ္စည်းများ"
                • "⚠️ လက်ကျန်နည်းနေသော ပစ္စည်းများ"
                • "💰 စုစုပေါင်း အရောင်းရငွေ ဘယ်လောက်လဲ"
                • "📈 ဒီနေ့ အရောင်းစာရင်း ပြပါ"
                • "👥 အကြွေးကျန် Customer စာရင်း ပြပါ"
                • "📦 ဘိလပ်မြေ လက်ကျန် ဘယ်လောက်ရှိလဲ"
                • "သံချောင်း Code နှင့် ဈေးနှုန်းကို ၁၆,၀၀၀ ပြင်ပါ"
                """.trimIndent(),
                null
            )
        }

        // Default General Guidance for unknown offline queries
        val statusHeader = if (!cloudFailureReason.isNullOrBlank()) {
            "⚠️ **Cloud AI ချိတ်ဆက်မှု အခြေအနေ:** $cloudFailureReason"
        } else {
            "🤖 **787 POS • Google Gemini Assistant (Offline Mode)**"
        }
        return Pair(
            """
            $statusHeader

            📦 **Offline POS Copilot ဖြင့် အောက်ပါ အမိန့်များကို အင်တာနက်မလိုဘဲ ချက်ချင်း သုံးနိုင်ပါသည်:**
            • "sup ၂၀၀ စျေးတက်ပါ" (သို့) "sup 500 စျေးလျှော့ပါ"
            • "sup 10% စျေးတက်ပါ" (သို့) "pvc များအားလုံး 5% စျေးပေါင်းထည့်ပါ"
            • "📊 အရောင်းရဆုံး ပစ္စည်းများ"
            • "⚠️ လက်ကျန်နည်းနေသော ပစ္စည်းများ"
            • "💰 စုစုပေါင်း အရောင်းရငွေ"
            • "📈 ဒီနေ့ အရောင်းစာရင်း"
            • "👥 အကြွေးကျန် Customer စာရင်း"
            • "🏷️ [ပစ္စည်းအမည်] ဈေးနှုန်း [ဈေးနှုန်း] ပြင်ပါ"

            💡 အသုတ်လိုက် စျေးပြင်ရန် အပေါ်ရှိ **"🏷️ အသုတ်လိုက် စျေးပြင်မည်"** ခလုတ်ကိုလည်း နှိပ်၍ သုံးနိုင်ပါသည်။
            """.trimIndent(),
            null
        )
    }

    companion object {
        private const val TAG = "AiPosEngine"
        private const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
        private const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L

        private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded",
        )

        private val SKU_STOP_WORDS = setOf(
            "sku", "code", "percent", "ks", "mmk", "kyat", "price", "add", "all",
            "update", "increase", "decrease", "off", "by", "for", "the", "with",
            "and", "or", "reduce", "raise", "plus", "minus", "bi", "report",
            "number", "prefix", "sql", "query",
        )

        fun normalizeDigits(input: String): String {
            if (input.isEmpty()) return input
            val sb = StringBuilder(input.length)
            for (ch in input) {
                if (ch in '\u1040'..'\u1049') {
                    sb.append(('0'.code + (ch.code - '\u1040'.code)).toChar())
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        fun detectSkuPrefixes(products: List<ProductEntity>): List<Pair<String, Int>> {
            val counts = linkedMapOf<String, Pair<String, Int>>()
            for (p in products) {
                val sku = p.sku.trim()
                if (sku.isBlank()) continue
                val prefix = when {
                    sku.contains("-") -> sku.substringBefore("-").trim()
                    sku.contains("_") -> sku.substringBefore("_").trim()
                    else -> Regex("^([a-zA-Z]+)").find(sku)?.groupValues?.get(1) ?: sku.take(3)
                }.trim()
                if (prefix.length < 2) continue
                val key = prefix.lowercase()
                val current = counts[key]
                if (current == null) {
                    counts[key] = prefix to 1
                } else {
                    counts[key] = current.first to (current.second + 1)
                }
            }
            return counts.values.sortedByDescending { it.second }
        }

        fun filterProductsForBatch(
            products: List<ProductEntity>,
            filterMode: BatchFilterMode,
            targetValue: String,
        ): List<ProductEntity> {
            val target = targetValue.trim()
            return when (filterMode) {
                BatchFilterMode.ALL -> products
                BatchFilterMode.SKU_PREFIX -> {
                    if (target.isBlank()) emptyList()
                    else products.filter { it.sku.trim().startsWith(target, ignoreCase = true) }
                }
                BatchFilterMode.CATEGORY -> {
                    if (target.isBlank()) emptyList()
                    else products.filter {
                        it.category.trim().equals(target, ignoreCase = true) ||
                            it.category.contains(target, ignoreCase = true)
                    }
                }
                BatchFilterMode.KEYWORD -> {
                    if (target.isBlank() || target == "အားလုံး" || target.equals("all", ignoreCase = true)) {
                        products
                    } else {
                        products.filter { p ->
                            p.name.contains(target, ignoreCase = true) ||
                                p.category.contains(target, ignoreCase = true) ||
                                p.sku.trim().startsWith(target, ignoreCase = true) ||
                                p.sku.contains(target, ignoreCase = true)
                        }
                    }
                }
            }
        }

        internal fun tryParseBatchPriceCommand(
            prompt: String,
            products: List<ProductEntity>,
            categories: List<String> = emptyList(),
        ): Pair<String, AiAction?>? {
            val normalized = normalizeDigits(prompt).trim()
            val lower = normalized.lowercase().replace("စျ", "ဈ")

            // Skip unrelated promo / tax commands
            if (lower.contains("promo") || lower.contains("ကူပွန်") || lower.contains("အခွန်") || lower.contains("tax")) {
                return null
            }

            val isDecreaseIntent = lower.contains("ဈေးလျှော့") || lower.contains("ဈေးချ") ||
                lower.contains("ဈေးနှုတ်") || lower.contains("လျှော့ပေး") || lower.contains("ချပေး") ||
                lower.contains("price decrease") || lower.contains("reduce price") ||
                (lower.contains("ဈေး") && (lower.contains("လျှော့") || lower.contains("ချ") || lower.contains("နှုတ်"))) ||
                Regex("(?:^|\\s)-[0-9]").containsMatchIn(normalized)

            val isIncreaseIntent = lower.contains("ဈေးပေါင်း") || lower.contains("ဈေးတက်") ||
                lower.contains("ဈေးတိုး") || lower.contains("ဈေးတင်") ||
                lower.contains("ဈေးနှုန်းတိုး") || lower.contains("ဈေးနှုန်း တိုး") ||
                lower.contains("တက်ပေး") || lower.contains("တိုးပေး") || lower.contains("ပေါင်းထည့်") ||
                lower.contains("price increase") || lower.contains("add price") ||
                (lower.contains("ဈေး") && (lower.contains("တက်") || lower.contains("တိုး") || lower.contains("တင်") || lower.contains("ပေါင်း"))) ||
                Regex("(?:^|\\s)\\+[0-9]").containsMatchIn(normalized)

            if (!isIncreaseIntent && !isDecreaseIntent) return null

            val percentRegex = Regex("([+-]?[0-9]+(?:\\.[0-9]+)?)\\s*(?:%|ရာခိုင်နှုန်း|percent)")
            val percentMatch = percentRegex.find(lower)

            val amountMatch = if (percentMatch == null) {
                Regex("(?:^|\\s)([+-]?[0-9][0-9,]*)\\s*(?:ks|mmk|ကျပ်)\\b").find(lower)
                    ?: Regex("(?:^|\\s)([+-]?[0-9][0-9,]*)\\s*(?:ဈေး|တက်|တိုး|တင်|ပေါင်း|လျှော့|ချ)").find(lower)
                    ?: Regex("(?:^|\\s)([+-]?[0-9][0-9,]*)(?=$|\\s)").findAll(normalized).lastOrNull()
            } else null

            if (percentMatch == null && amountMatch == null) return null

            // Resolve target filter mode + target value
            var filterMode = BatchFilterMode.KEYWORD
            var targetValue = ""

            // 1. Explicit "SKU sup" / "Sku နံပါတ် sup"
            val explicitSkuMatch = Regex(
                "(?:sku|ကုဒ်|code)\\s*(?:နံပါတ်|number|prefix|ရှေ့စာလုံး)?\\s*[:=]?\\s*([a-zA-Z0-9_-]{2,20})",
                RegexOption.IGNORE_CASE,
            ).find(normalized)
            val explicitCandidate = explicitSkuMatch?.groupValues?.get(1)?.trim().orEmpty()
            if (explicitCandidate.isNotBlank() && explicitCandidate.lowercase() !in SKU_STOP_WORDS) {
                filterMode = BatchFilterMode.SKU_PREFIX
                targetValue = explicitCandidate
            }

            // 2. Pattern "<prefix> ဖြင့် စ" / "<prefix> နဲ့ စ"
            if (targetValue.isBlank()) {
                val startsWithMatch = Regex("([a-zA-Z0-9_-]{2,20})\\s*(?:ဖြင့်\\s*စ|နဲ့\\s*စ)").find(normalized)
                val cand = startsWithMatch?.groupValues?.get(1)?.trim().orEmpty()
                if (cand.isNotBlank() && cand.lowercase() !in SKU_STOP_WORDS) {
                    filterMode = BatchFilterMode.SKU_PREFIX
                    targetValue = cand
                }
            }

            // 3. Alphanumeric tokens matching actual SKUs (e.g., "sup 200 စျေးတက်ပါ")
            val asciiTokens = Regex("\\b([a-zA-Z][a-zA-Z0-9_-]{1,19})\\b")
                .findAll(normalized)
                .map { it.groupValues[1].trim() }
                .filter { it.lowercase() !in SKU_STOP_WORDS }
                .toList()

            if (targetValue.isBlank()) {
                val matchingSkuToken = asciiTokens.firstOrNull { token ->
                    products.any { it.sku.trim().startsWith(token, ignoreCase = true) }
                }
                if (matchingSkuToken != null) {
                    filterMode = BatchFilterMode.SKU_PREFIX
                    targetValue = matchingSkuToken
                }
            }

            // 4. Known hardware keywords & existing product categories
            if (targetValue.isBlank()) {
                val possibleKeywords = listOf(
                    "pvc", "ပိုက်", "ဘိလပ်မြေ", "သွပ်ပြား", "သွပ်", "သံချောင်း", "ဆေးသုတ်",
                    "သံမှို", "ကွန်ကရစ်မှို", "အိမ်သုတ်ဆေး", "မိုးကာစ", "သံကြိုး", "သံပိုက်", "ရေပိုက်"
                )
                val kw = possibleKeywords.firstOrNull { lower.contains(it) }
                if (kw != null) {
                    filterMode = BatchFilterMode.KEYWORD
                    targetValue = kw
                } else {
                    val catMatch = categories.firstOrNull { it.isNotBlank() && lower.contains(it.lowercase()) }
                        ?: products.map { it.category }.distinct().firstOrNull { it.isNotBlank() && lower.contains(it.lowercase()) }
                    if (catMatch != null) {
                        filterMode = BatchFilterMode.CATEGORY
                        targetValue = catMatch
                    }
                }
            }

            // 5. Fallback: leading ASCII token before price (e.g., "sup" even if no matching SKUs exist yet) or "များ/အားလုံး"
            if (targetValue.isBlank()) {
                val firstAscii = asciiTokens.firstOrNull()
                if (firstAscii != null) {
                    filterMode = BatchFilterMode.SKU_PREFIX
                    targetValue = firstAscii
                } else if (lower.contains("အားလုံး") || lower.contains("all")) {
                    filterMode = BatchFilterMode.ALL
                    targetValue = "ပစ္စည်းအားလုံး"
                } else {
                    val wordBeforeMyar = Regex("([a-zA-Z0-9\u1000-\u102A]+)\\s*(?:များ|အားလုံး)").find(normalized)
                    val extracted = wordBeforeMyar?.groupValues?.get(1)?.trim().orEmpty()
                    if (extracted.isNotBlank()) {
                        filterMode = BatchFilterMode.KEYWORD
                        targetValue = extracted
                    } else {
                        return null
                    }
                }
            }

            val matchedProducts = filterProductsForBatch(products, filterMode, targetValue)
            if (matchedProducts.isEmpty()) {
                val hint = if (filterMode == BatchFilterMode.SKU_PREFIX) {
                    "စနစ်အတွင်း SKU '$targetValue' ဖြင့် စတင်သော ကုန်ပစ္စည်း ရှာမတွေ့ပါ။ ပစ္စည်းစာရင်းရှိ SKU Prefix မှန်ကန်မှု ရှိမရှိ စစ်ဆေးပါ သို့မဟုတ် အပေါ်ရှိ '🏷️ အသုတ်လိုက် စျေးပြင်မည်' ခလုတ်မှတဆင့် ရွေးချယ်ပြင်ဆင်နိုင်ပါသည်။"
                } else {
                    "စနစ်အတွင်း '$targetValue' နှင့် ကိုက်ညီသော ကုန်ပစ္စည်း ရှာမတွေ့ပါ။ ပစ္စည်းအမည်၊ အမျိုးအစား သို့မဟုတ် SKU Prefix မှန်ကန်မှု ရှိမရှိ စစ်ဆေးပေးပါ။"
                }
                return Pair(hint, null)
            }

            // Build Percent or Amount Action
            if (percentMatch != null) {
                val rawPercent = percentMatch.groupValues[1].toDoubleOrNull() ?: return null
                val signedPercent = when {
                    rawPercent < 0 -> rawPercent
                    isDecreaseIntent -> -rawPercent
                    else -> rawPercent
                }
                val signStr = if (signedPercent >= 0) "+" else ""
                val samples = matchedProducts.take(6).map { p ->
                    val newPrice = (p.sellPriceMinor * (1.0 + signedPercent / 100.0)).roundToLong().coerceAtLeast(0L)
                    "• [${p.sku}] ${p.name}: %,d Ks ➔ %,d Ks (%s%.1f%%)".format(p.sellPriceMinor, newPrice, signStr, signedPercent)
                }
                val verbMm = if (signedPercent >= 0) "တိုးမြှင့်ပြင်ဆင်ခြင်း" else "လျှော့ချပြင်ဆင်ခြင်း"
                val scopeLabel = if (filterMode == BatchFilterMode.SKU_PREFIX) "SKU '$targetValue*'" else "'$targetValue'"
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "$scopeLabel ပစ္စည်း ${matchedProducts.size} မျိုးအား $signStr${signedPercent}% စျေးနှုန်း $verbMm",
                    type = AiActionType.BatchAdjustPriceByPercent(
                        targetKeywordOrCategory = targetValue,
                        percentIncrease = signedPercent,
                        matchedProductCount = matchedProducts.size,
                        affectedProductIds = matchedProducts.map { it.productId },
                        sampleAdjustments = samples,
                        filterMode = filterMode.name,
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                val msg = buildString {
                    appendLine("📈 **Offline AI စနစ်မှ $scopeLabel နှင့် ကိုက်ညီသော ကုန်ပစ္စည်း ${matchedProducts.size} မျိုးအား $signStr${signedPercent}% စျေးနှုန်း $verbMm အတွက် အတည်ပြုချက် ထုတ်ပေးထားပါသည်:**")
                    appendLine()
                    appendLine("🔍 **စျေးနှုန်း ပြင်ဆင်မည့် နမူနာများ:**")
                    samples.forEach { appendLine(it) }
                    if (matchedProducts.size > 6) {
                        appendLine("• နှင့် အခြား သက်ဆိုင်ရာပစ္စည်း ${matchedProducts.size - 6} မျိုး...")
                    }
                    appendLine()
                    appendLine("💡 အောက်ပါ **'အတည်ပြု လုပ်ဆောင်မည်'** ခလုတ်ကို နှိပ်လိုက်ပါက စနစ်ထဲရှိ သက်ဆိုင်ရာ ပစ္စည်းများအားလုံးကို တစ်ပြိုင်နက် စျေးပြင်ပေးပါမည်။")
                }
                return Pair(msg.trim(), action)
            } else {
                val rawAmount = amountMatch?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull() ?: return null
                val signedAmount = when {
                    rawAmount < 0L -> rawAmount
                    isDecreaseIntent -> -rawAmount
                    else -> rawAmount
                }
                if (signedAmount == 0L) return null
                val signStr = if (signedAmount >= 0L) "+" else ""
                val samples = matchedProducts.take(6).map { p ->
                    val newPrice = (p.sellPriceMinor + signedAmount).coerceAtLeast(0L)
                    "• [${p.sku}] ${p.name}: %,d Ks ➔ %,d Ks (%s%,d Ks)".format(p.sellPriceMinor, newPrice, signStr, signedAmount)
                }
                val verbMm = if (signedAmount >= 0L) "တိုးမြှင့်ပြင်ဆင်ခြင်း" else "လျှော့ချပြင်ဆင်ခြင်း"
                val scopeLabel = if (filterMode == BatchFilterMode.SKU_PREFIX) "SKU '$targetValue*'" else "'$targetValue'"
                val action = AiAction(
                    id = UUID.randomUUID().toString(),
                    summary = "$scopeLabel ပစ္စည်း ${matchedProducts.size} မျိုးအား $signStr%,d Ks စျေးနှုန်း $verbMm".format(signedAmount),
                    type = AiActionType.BatchAdjustPriceByAmount(
                        targetFilterValue = targetValue,
                        filterMode = filterMode.name,
                        amountDeltaMinor = signedAmount,
                        matchedProductCount = matchedProducts.size,
                        affectedProductIds = matchedProducts.map { it.productId },
                        sampleAdjustments = samples,
                    ),
                    privilegeLevel = "AI_SUPERUSER",
                )
                val msg = buildString {
                    appendLine("🏷️ **Offline AI စနစ်မှ $scopeLabel နှင့် ကိုက်ညီသော ကုန်ပစ္စည်း ${matchedProducts.size} မျိုးအား $signStr%,d Ks စျေးနှုန်း $verbMm အတွက် အတည်ပြုချက် ထုတ်ပေးထားပါသည်:**".format(signedAmount))
                    appendLine()
                    appendLine("🔍 **စျေးနှုန်း ပြင်ဆင်မည့် နမူနာများ:**")
                    samples.forEach { appendLine(it) }
                    if (matchedProducts.size > 6) {
                        appendLine("• နှင့် အခြား သက်ဆိုင်ရာပစ္စည်း ${matchedProducts.size - 6} မျိုး...")
                    }
                    appendLine()
                    appendLine("💡 အောက်ပါ **'အတည်ပြု လုပ်ဆောင်မည်'** ခလုတ်ကို နှိပ်လိုက်ပါက စနစ်ထဲရှိ သက်ဆိုင်ရာ ပစ္စည်းများအားလုံးကို တစ်ပြိုင်နက် စျေးပြင်ပေးပါမည်။")
                }
                return Pair(msg.trim(), action)
            }
        }
    }
}
