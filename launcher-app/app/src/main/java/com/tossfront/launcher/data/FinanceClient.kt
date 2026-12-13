package com.tossfront.launcher.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

data class FxQuoteUi(
    val code: String,          // USD, JPY, EUR, CNY
    val label: String,         // 미국 USD, 일본 JPY(100)
    val unitLabel: String,     // 1 USD, 100 JPY
    val priceText: String,     // 1,322.90
    val changeText: String,    // +3.40
    val ratioText: String,     // +0.26%
    val direction: String      // RISING | FALLING | UNCHANGED
)

data class StockQuoteUi(
    val symbol: String,        // KOSPI, .IXIC, 005930, 000660, NVDA.O
    val name: String,          // 코스피, 나스닥, 삼성전자, SK하이닉스
    val market: String,        // KR_IDX, US_IDX, KR, US
    val priceText: String,     // 186,700
    val changeText: String,    // +4,300
    val ratioText: String,     // +2.36%
    val direction: String,     // RISING | FALLING | UNCHANGED
    val status: String = ""    // OPEN | CLOSE
)

data class FinanceSnapshotUi(
    val exchangeRates: List<FxQuoteUi> = emptyList(),
    val stocks: List<StockQuoteUi> = emptyList(),
    val updatedAt: String = ""
)

class FinanceClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.KOREA)

    suspend fun fetchAll(
        currencyCodesRaw: String,
        stockSymbolsRaw: String
    ): FinanceSnapshotUi = withContext(Dispatchers.IO) {
        val fxCodes = currencyCodesRaw
            .split(",", " ", "\n")
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { listOf("USD", "JPY", "EUR", "CNY") }

        val stockSyms = stockSymbolsRaw
            .split(",", "\n")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { listOf("KOSPI", ".IXIC", "005930", "000660") }

        coroutineScope {
            val fxDeferred = fxCodes.map { code -> async { fetchFx(code) } }
            val stockDeferred = stockSyms.map { sym -> async { fetchStockOrIndex(sym) } }
            val fxList = fxDeferred.awaitAll().filterNotNull()
            val stockList = stockDeferred.awaitAll().filterNotNull()
            FinanceSnapshotUi(
                exchangeRates = fxList,
                stocks = stockList,
                updatedAt = ZonedDateTime.now().format(timeFmt)
            )
        }
    }

    private fun getJson(url: String): JSONObject? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string()?.trim().orEmpty()
                if (body.isBlank()) null else JSONObject(body)
            }
        }.getOrNull()
    }

    private fun fetchFx(rawCode: String): FxQuoteUi? {
        val code = rawCode.uppercase(Locale.US).removePrefix("FX_").removeSuffix("KRW")
        val reuters = "FX_${code}KRW"
        val url = "https://m.stock.naver.com/front-api/marketIndex/productDetail?category=exchange&reutersCode=$reuters"
        val root = getJson(url) ?: return null
        val r = root.optJSONObject("result") ?: return null
        val rawPrice = r.optString("calcPrice", "").trim()
        if (rawPrice.isBlank()) return null

        val priceNum = rawPrice.replace(",", "").toDoubleOrNull()
        val formattedPrice = if (priceNum != null) {
            String.format(Locale.US, "%,.2f", priceNum)
        } else rawPrice

        val dirName = r.optJSONObject("fluctuationsType")?.optString("name", "")?.uppercase(Locale.US).orEmpty()
        val dir = normalizeDirection(dirName, r.optString("fluctuations", ""))
        val fluc = formatSigned(r.optString("fluctuations", "0"), dir)
        val ratio = formatSigned(r.optString("fluctuationsRatio", "0"), dir) + "%"

        val label = when (code) {
            "USD" -> "미국 USD"
            "JPY" -> "일본 JPY"
            "EUR" -> "유럽 EUR"
            "CNY" -> "중국 CNY"
            "GBP" -> "영국 GBP"
            "HKD" -> "홍콩 HKD"
            else -> r.optString("name", code).ifBlank { code }
        }
        val unitLabel = if (code == "JPY") "100엔" else "1 $code"

        return FxQuoteUi(
            code = code,
            label = label,
            unitLabel = unitLabel,
            priceText = formattedPrice,
            changeText = fluc,
            ratioText = ratio,
            direction = dir
        )
    }

    private fun fetchStockOrIndex(rawSymbol: String): StockQuoteUi? {
        val raw = rawSymbol.trim()
        if (raw.isBlank()) return null
        val colonIdx = raw.indexOf(':')
        val sym = if (colonIdx > 0) raw.substring(0, colonIdx).trim() else raw
        val customLabel = if (colonIdx > 0) raw.substring(colonIdx + 1).trim() else ""
        if (sym.isBlank()) return null
        val upper = sym.uppercase(Locale.US)

        // 1. Korean Indices (KOSPI, KOSDAQ, KPI200)
        if (upper in setOf("KOSPI", "KOSDAQ", "KPI200")) {
            val obj = getJson("https://m.stock.naver.com/api/index/$upper/basic") ?: return null
            val fallbackName = when (upper) {
                "KOSPI" -> "코스피"
                "KOSDAQ" -> "코스닥"
                "KPI200" -> "코스피200"
                else -> upper
            }
            return parseStockJson(obj, upper, fallbackName, "KR_IDX", customLabel)
        }

        // 2. US / Global Indices (.IXIC, NASDAQ, .INX, SP500, .DJI, DOW, .NDX, .SOX, .RUT)
        val normalizedGlobalIdx = when (upper) {
            "NASDAQ", "^IXIC", ".IXIC" -> ".IXIC" to "나스닥"
            "SP500", "S&P500", "^GSPC", ".INX" -> ".INX" to "S&P 500"
            "DOW", "^DJI", ".DJI" -> ".DJI" to "다우존스"
            "NDX", "NASDAQ100", "^NDX", ".NDX" -> ".NDX" to "나스닥 100"
            "SOX", "^SOX", ".SOX" -> ".SOX" to "필라델피아 반도체"
            "RUT", "^RUT", ".RUT" -> ".RUT" to "러셀 2000"
            else -> if (upper.startsWith(".")) upper to upper else null
        }
        if (normalizedGlobalIdx != null) {
            val (code, fallbackName) = normalizedGlobalIdx
            val obj = getJson("https://api.stock.naver.com/index/$code/basic") ?: return null
            return parseStockJson(obj, code, fallbackName, "US_IDX", customLabel)
        }

        // 3. Korean 6-digit stock code (e.g., 005930, 000660, 005930.KS)
        val krClean = upper.removeSuffix(".KS").removeSuffix(".KQ")
        if (krClean.length == 6 && krClean.all { it.isDigit() }) {
            val obj = getJson("https://m.stock.naver.com/api/stock/$krClean/basic") ?: return null
            return parseStockJson(obj, krClean, krClean, "KR", customLabel)
        }

        // 4. US Stocks & ETFs (e.g., NVDA, NVDA.O, TSLA, AAPL, MSFT, QQQ, SCHD, VOO)
        val candidates = if (upper.contains(".")) listOf(upper) else listOf("$upper.O", "$upper.N", "$upper.A")
        for (cand in candidates) {
            val obj = getJson("https://api.stock.naver.com/stock/$cand/basic")
            if (obj != null && obj.optString("closePrice", "").isNotBlank()) {
                return parseStockJson(obj, cand, upper, "US", customLabel)
            }
        }
        return null
    }

    private fun parseStockJson(
        obj: JSONObject,
        symbol: String,
        fallbackName: String,
        market: String,
        customLabel: String = ""
    ): StockQuoteUi? {
        val price = obj.optString("closePrice", "").trim()
        if (price.isBlank()) return null

        val name = customLabel.ifBlank {
            obj.optString("stockName", "")
                .ifBlank { obj.optString("indexName", "") }
                .ifBlank { fallbackName }
        }
        val diffRaw = obj.optString("compareToPreviousClosePrice", "0").trim()
        val ratioRaw = obj.optString("fluctuationsRatio", "0").trim()
        val dirName = obj.optJSONObject("compareToPreviousPrice")?.optString("name", "")?.uppercase(Locale.US).orEmpty()
        val dir = normalizeDirection(dirName, diffRaw)

        return StockQuoteUi(
            symbol = symbol,
            name = name,
            market = market,
            priceText = price,
            changeText = formatSigned(diffRaw, dir),
            ratioText = formatSigned(ratioRaw, dir) + "%",
            direction = dir,
            status = obj.optString("marketStatus", "").uppercase(Locale.US)
        )
    }

    private fun normalizeDirection(rawName: String, rawDiff: String): String {
        return when {
            rawName.contains("RIS") || rawName.contains("UPPER") -> "RISING"
            rawName.contains("FALL") || rawName.contains("LOWER") -> "FALLING"
            rawDiff.trim().startsWith("-") -> "FALLING"
            (rawDiff.replace(",", "").toDoubleOrNull() ?: 0.0) > 0.0 -> "RISING"
            else -> "UNCHANGED"
        }
    }

    private fun formatSigned(raw: String, direction: String): String {
        val clean = raw.trim().removePrefix("+").removePrefix("-")
        if (clean.isBlank() || clean == "0" || clean == "0.00") return "0"
        return when (direction) {
            "RISING" -> "+$clean"
            "FALLING" -> "-$clean"
            else -> clean
        }
    }
}
