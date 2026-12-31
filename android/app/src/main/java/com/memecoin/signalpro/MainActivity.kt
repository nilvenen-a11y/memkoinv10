package com.memecoin.signalpro

import android.os.Bundle
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

private val Bg = Color(0xFF0B1220)
private val Panel = Color(0xFF151F30)
private val Muted = Color(0xFF91A0B7)
private val Green = Color(0xFF16C784)
private val Red = Color(0xFFEA3943)

// Curated meme-token candidates. Each is still checked against Bybit's live
// instrument list; no CoinGecko ticker is blindly treated as a tradable symbol.
private const val TP1_MOVE_PCT = 3.0
private const val TP2_MOVE_PCT = 5.0

private val MEME_BASES = listOf(
    "DOGE", "SHIB", "PEPE", "BONK", "WIF", "FLOKI", "MEME", "BOME", "TURBO", "MEW",
    "POPCAT", "BRETT", "NEIRO", "MOG", "PONKE", "GOAT", "ACT", "PNUT", "WHY", "1000SATS",
    "1000CAT", "1000CHEEMS", "1000RATS", "1000TURBO", "LADYS", "BABYDOGE", "DOGS", "BAN",
    "MOODENG", "CHILLGUY", "HIPPO", "GIGA", "SPX", "TRUMP", "MELANIA", "KOMA", "ARC",
    "AVA", "FWOG", "MYRO", "SLERF", "JUP", "PENGU", "NEIROCTO", "CAT", "TOSHI"
)

data class Signal(
    val symbol: String, val side: String, val score: Int, val createdAt: String,
    val entry: Double, val stop: Double, val tp1: Double, val tp2: Double,
    val rr: Double, val explanation: String, val price: Double, val turnover: Double,
    val rsiValue: Double, val volumeRatio: Double, val trendConfirmed: Boolean,
    val confirmation15m: Boolean, val spreadPct: Double, val strength: String, val verdict: String, val plainAnalysis: String,
    val antiTrapPassed: Boolean, val antiTrapReasons: String
)

data class Candle(val time: Long, val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double)
data class Ticker(val symbol: String, val last: Double, val turnover: Double, val bid: Double, val ask: Double, val funding: Double)
data class AntiTrapResult(val passed: Boolean, val reasons: List<String>)

class BybitPublicApi {
    private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    private val root = "https://api.bybit.com"

    private suspend fun get(path: String): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(root + path).get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("Bybit HTTP ${r.code}")
            JSONObject(r.body?.string() ?: error("Empty Bybit response")).also {
                if (it.optInt("retCode", -1) != 0) error("Bybit: ${it.optString("retMsg")}")
            }
        }
    }

    suspend fun tickers(): Map<String, Ticker> {
        val instruments = get("/v5/market/instruments-info?category=linear&limit=1000")
            .getJSONObject("result").getJSONArray("list")
        val active = mutableSetOf<String>()
        for (i in 0 until instruments.length()) {
            val o = instruments.getJSONObject(i)
            if (o.optString("status") == "Trading" && o.optString("quoteCoin") == "USDT") active += o.optString("symbol")
        }
        val list = get("/v5/market/tickers?category=linear").getJSONObject("result").getJSONArray("list")
        val out = mutableMapOf<String, Ticker>()
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i); val symbol = o.optString("symbol")
            if (symbol !in active) continue
            val last = o.optString("lastPrice").toDoubleOrNull() ?: continue
            out[symbol] = Ticker(symbol, last, o.optString("turnover24h").toDoubleOrNull() ?: 0.0,
                o.optString("bid1Price").toDoubleOrNull() ?: 0.0,
                o.optString("ask1Price").toDoubleOrNull() ?: 0.0,
                o.optString("fundingRate").toDoubleOrNull() ?: 0.0)
        }
        return out
    }

    suspend fun candles(symbol: String, interval: String, limit: Int = 150): List<Candle> {
        val o = get("/v5/market/kline?category=linear&symbol=$symbol&interval=$interval&limit=$limit")
        val a = o.getJSONObject("result").getJSONArray("list")
        val rows = mutableListOf<Candle>()
        for (i in 0 until a.length()) {
            val x = a.getJSONArray(i)
            rows += Candle(x.getString(0).toLong(), x.getString(1).toDouble(), x.getString(2).toDouble(),
                x.getString(3).toDouble(), x.getString(4).toDouble(), x.getString(5).toDouble())
        }
        // Bybit includes the currently-forming candle at index zero; discard it.
        return rows.sortedBy { it.time }.dropLast(1)
    }

    suspend fun openInterestChangePct(symbol: String): Double? {
        val o = get("/v5/market/open-interest?category=linear&symbol=$symbol&intervalTime=5min&limit=2")
        val list = o.getJSONObject("result").getJSONArray("list")
        if (list.length() < 2) return null
        val newer = list.getJSONObject(0).optString("openInterest").toDoubleOrNull() ?: return null
        val older = list.getJSONObject(1).optString("openInterest").toDoubleOrNull() ?: return null
        if (older <= 0.0) return null
        return (newer - older) / older * 100.0
    }

    suspend fun orderBookImbalance(symbol: String): Double? {
        val o = get("/v5/market/orderbook?category=linear&symbol=$symbol&limit=50").getJSONObject("result")
        val bids = o.optJSONArray("b") ?: return null
        val asks = o.optJSONArray("a") ?: return null
        var bidNotional = 0.0
        var askNotional = 0.0
        for (i in 0 until bids.length()) {
            val level = bids.optJSONArray(i) ?: continue
            val price = level.optString(0).toDoubleOrNull() ?: continue
            val size = level.optString(1).toDoubleOrNull() ?: continue
            bidNotional += price * size
        }
        for (i in 0 until asks.length()) {
            val level = asks.optJSONArray(i) ?: continue
            val price = level.optString(0).toDoubleOrNull() ?: continue
            val size = level.optString(1).toDoubleOrNull() ?: continue
            askNotional += price * size
        }
        val total = bidNotional + askNotional
        if (total <= 0.0) return null
        return (bidNotional - askNotional) / total
    }

    // Recent public trades: approximate taker-flow delta (CVD proxy).
    // This is a short-window pressure estimate, not exchange-wide true CVD.
    suspend fun recentTradeDelta(symbol: String): Double? {
        val result = get("/v5/market/recent-trade?category=linear&symbol=$symbol&limit=100")
            .getJSONObject("result")
        val trades = result.optJSONArray("list") ?: return null
        var buy = 0.0
        var sell = 0.0
        for (i in 0 until trades.length()) {
            val trade = trades.optJSONObject(i) ?: continue
            val size = trade.optString("size").toDoubleOrNull() ?: continue
            when (trade.optString("side")) {
                "Buy" -> buy += size
                "Sell" -> sell += size
            }
        }
        val total = buy + sell
        if (total <= 0.0) return null
        return (buy - sell) / total
    }

    // Bybit account ratio is an aggregate long/short account ratio, not a
    // direct measure of all open positions or institutional positioning.
    suspend fun longShortAccountRatio(symbol: String): Double? {
        val result = get("/v5/market/account-ratio?category=linear&symbol=$symbol&period=5min&limit=1")
            .getJSONObject("result")
        val list = result.optJSONArray("list") ?: return null
        if (list.length() == 0) return null
        val row = list.optJSONObject(0) ?: return null
        val buy = row.optString("buyRatio").toDoubleOrNull() ?: return null
        val sell = row.optString("sellRatio").toDoubleOrNull() ?: return null
        if (sell <= 0.0) return null
        return buy / sell
    }
}

private fun ema(values: List<Double>, period: Int): Double {
    val k = 2.0 / (period + 1.0); var v = values.first()
    for (x in values.drop(1)) v = x * k + v * (1 - k)
    return v
}
private fun rsi(values: List<Double>, period: Int = 14): Double {
    val changes = values.zipWithNext { a, b -> b - a }.takeLast(period)
    val gain = changes.filter { it > 0 }.sum() / period
    val loss = -changes.filter { it < 0 }.sum() / period
    return if (loss == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + gain / loss)
}
private fun atr(c: List<Candle>, period: Int = 14): Double {
    val tr = c.zipWithNext().map { (p, x) -> max(x.high - x.low, max(abs(x.high - p.close), abs(x.low - p.close))) }
    return tr.takeLast(period).average()
}

class SignalVm : ViewModel() {
    var signals by mutableStateOf<List<Signal>>(emptyList())
    var history by mutableStateOf<List<Signal>>(emptyList())
    var status by mutableStateOf("Ready · waiting for scan")
    var loading by mutableStateOf(false)
    var error by mutableStateOf("")
    var threshold by mutableIntStateOf(85)
    var refreshSeconds by mutableIntStateOf(60)
    var scanned by mutableIntStateOf(0)
    private val api = BybitPublicApi()
    private var pollStarted = false

    fun scan() {
        if (loading) return
        viewModelScope.launch {
            loading = true; error = ""
            try {
                val tickerMap = api.tickers()
                val symbols = MEME_BASES.map { it + "USDT" }.filter { tickerMap.containsKey(it) }
                scanned = symbols.size
                val gate = Semaphore(4)
                val found = symbols.map { symbol -> async(Dispatchers.IO) {
                    gate.withPermit { try { evaluate(symbol, tickerMap.getValue(symbol)) } catch (_: Exception) { null } }
                } }.awaitAll().filterNotNull().sortedByDescending { it.score }
                signals = found.filter { it.score >= threshold }
                val now = System.currentTimeMillis()
                history = (found.filter { it.score >= threshold } + history).distinctBy { it.symbol + it.side + (it.createdAt.take(16)) }.take(250)
                status = "Bybit live · $scanned meme pairs · updated ${LocalTime.now().withNano(0)}"
            } catch (e: Exception) {
                error = e.message ?: "Network error"; status = "Scan failed · check internet connection"
            } finally { loading = false }
        }
    }

    private suspend fun evaluate(symbol: String, t: Ticker): Signal? {
        if (t.turnover < 1_000_000 || t.bid <= 0 || t.ask <= 0) return null
        val spread = (t.ask - t.bid) / ((t.ask + t.bid) / 2.0) * 100.0
        if (spread > 0.35 || abs(t.funding) > 0.003) return null
        val (m5, m15, h1) = coroutineScope {
            listOf(
                async { api.candles(symbol, "5") }, async { api.candles(symbol, "15") }, async { api.candles(symbol, "60") }
            ).awaitAll()
        }
        if (m5.size < 60 || m15.size < 60 || h1.size < 60) return null
        val close5 = m5.map { it.close }; val close15 = m15.map { it.close }; val close1 = h1.map { it.close }
        val last = m5.last(); val a = atr(m5)
        val atrPct = a / last.close * 100.0
        if (atrPct !in 0.15..8.0) return null
        val volAvg = m5.takeLast(21).dropLast(1).map { it.volume }.average()
        val volRatio = if (volAvg > 0) last.volume / volAvg else 0.0
        val typicalVol = m5.takeLast(20).map { ((it.high + it.low + it.close) / 3.0) * it.volume }
        val vwap = typicalVol.sum() / m5.takeLast(20).sumOf { it.volume }.coerceAtLeast(1e-12)
        val r = rsi(close5)
        val checksLong = listOf(
            last.close > ema(close15, 50), ema(close5, 9) > ema(close5, 21),
            ema(close15, 9) > ema(close15, 21), close1.last() > ema(close1, 50),
            r in 52.0..72.0, volRatio >= 1.5, last.close > vwap
        )
        val checksShort = listOf(
            last.close < ema(close15, 50), ema(close5, 9) < ema(close5, 21),
            ema(close15, 9) < ema(close15, 21), close1.last() < ema(close1, 50),
            r in 28.0..48.0, volRatio >= 1.5, last.close < vwap
        )
        val longScore = checksLong.count { it }; val shortScore = checksShort.count { it }
        val side = if (longScore > shortScore) "LONG" else "SHORT"
        val passed = max(longScore, shortScore); val score = (passed * 100.0 / 7.0).toInt()
        if (score < threshold || passed < 6) return null

        // STRICT ANTI-TRAP: any confirmed adverse condition blocks the candidate.
        // Missing OI/order-book data also blocks it (fail-closed policy).
        val antiTrapReasons = mutableListOf<String>()
        val prior = m5.takeLast(13).dropLast(1)
        if (prior.size >= 12) {
            val priorHigh = prior.maxOf { it.high }
            val priorLow = prior.minOf { it.low }
            val sweptHighAndRejected = last.high > priorHigh && last.close < priorHigh
            val sweptLowAndRejected = last.low < priorLow && last.close > priorLow
            if (side == "LONG" && sweptHighAndRejected) antiTrapReasons += "Вынос максимума с возвратом вниз — возможная ловушка LONG"
            if (side == "SHORT" && sweptLowAndRejected) antiTrapReasons += "Вынос минимума с возвратом вверх — возможная ловушка SHORT"
        }
        val antiTrapMarket = coroutineScope {
            val oi = async { runCatching { api.openInterestChangePct(symbol) }.getOrNull() }
            val book = async { runCatching { api.orderBookImbalance(symbol) }.getOrNull() }
            val tradeDelta = async { runCatching { api.recentTradeDelta(symbol) }.getOrNull() }
            val crowding = async { runCatching { api.longShortAccountRatio(symbol) }.getOrNull() }
            listOf(oi.await(), book.await(), tradeDelta.await(), crowding.await())
        }
        val oiChangePct = antiTrapMarket[0]
        val bookImbalance = antiTrapMarket[1]
        val tradeDelta = antiTrapMarket[2]
        val longShortRatio = antiTrapMarket[3]
        if (oiChangePct == null || bookImbalance == null || tradeDelta == null || longShortRatio == null) {
            antiTrapReasons += "Нет полного набора OI/стакан/сделки/long-short ratio — строгая проверка не пройдена"
        } else {
            val adverseCandle = if (side == "LONG") last.close < last.open else last.close > last.open
            if (oiChangePct > 1.0 && adverseCandle) antiTrapReasons += "OI растёт, последняя свеча закрылась против сигнала"
            if (side == "LONG" && bookImbalance < -0.25) antiTrapReasons += "Стакан заметно смещён к продавцам"
            if (side == "SHORT" && bookImbalance > 0.25) antiTrapReasons += "Стакан заметно смещён к покупателям"
            if (side == "LONG" && tradeDelta < -0.15) antiTrapReasons += "Последние сделки показывают перевес агрессивных продаж"
            if (side == "SHORT" && tradeDelta > 0.15) antiTrapReasons += "Последние сделки показывают перевес агрессивных покупок"
            if (side == "LONG" && longShortRatio > 2.5) antiTrapReasons += "Толпа чрезмерно перекошена в LONG"
            if (side == "SHORT" && longShortRatio < 0.4) antiTrapReasons += "Толпа чрезмерно перекошена в SHORT"
        }
        val antiTrapPassed = antiTrapReasons.isEmpty()
        if (!antiTrapPassed) return null

        // Explainable on-device quality grading; this is a rules engine, not an LLM.
        val trendConfirmed = if (side == "LONG") close1.last() > ema(close1, 50) else close1.last() < ema(close1, 50)
        val confirmation15m = if (side == "LONG") ema(close15, 9) > ema(close15, 21) else ema(close15, 9) < ema(close15, 21)
        val rsiHealthy = if (side == "LONG") r in 52.0..68.0 else r in 32.0..48.0
        val volumeStrong = volRatio >= 1.5
        val volumeAcceptable = volRatio >= 1.0
        // Spread is measured from the live best bid/ask. <=0.10% is preferred;
        // 0.10-0.20% is caution; >0.20% blocks a positive verdict.
        val spreadGood = spread <= 0.10
        val spreadAcceptable = spread <= 0.20
        val strength = when {
            score >= 90 && volumeStrong && rsiHealthy && trendConfirmed && confirmation15m && spreadGood -> "STRONG"
            score >= 85 && volumeAcceptable && trendConfirmed && confirmation15m && spreadAcceptable -> "GOOD"
            else -> "WEAK"
        }
        val verdict = when (strength) {
            "STRONG" -> "МОЖНО РАССМАТРИВАТЬ"
            "GOOD" -> "ЖДАТЬ ПОДТВЕРЖДЕНИЯ"
            else -> "НЕ ВХОДИТЬ"
        }
        val rsiText = if (rsiHealthy) "RSI в рабочем диапазоне" else "RSI неидеален"
        val volumeText = when { volRatio >= 1.5 -> "объём повышен"; volRatio >= 1.0 -> "объём достаточный"; else -> "объём слабый" }
        val trendText = if (trendConfirmed) "часовой тренд совпадает" else "часовой тренд не подтверждает направление"
        val confirmText = if (confirmation15m) "15m подтверждает сигнал" else "15m не подтверждает сигнал"
        val spreadText = when { spread <= 0.10 -> "спред хороший"; spread <= 0.20 -> "спред повышенный"; else -> "спред слишком широкий" }
        val plainAnalysis = "$passed из 7 условий. $volumeText (${"%.1f".format(volRatio)}x); $rsiText (${"%.1f".format(r)}); $trendText; $confirmText; $spreadText (${"%.3f".format(spread)}%). " +
            when (strength) {
                "STRONG" -> "Все ключевые фильтры согласованы, но сигнал не гарантирует прибыль. Проверь актуальную цену и риск."
                "GOOD" -> "Картина неплохая, но не все факторы сильные. Не спеши: дождись усиления объёма или нового подтверждения."
                else -> "Есть слабые места. Пропусти сигнал и дождись более согласованных объёма, RSI и тренда."
            }
        // Fixed gross price targets: TP1 +3%, TP2 +5% from the live entry.
        // Keep ATR-based stop distance only when it preserves at least 2:1 reward/risk to TP1.
        val entry = t.last
        val atrStopDistance = max(a * 1.5, entry * 0.003)
        val maxStopDistanceForTwoToOne = entry * (TP1_MOVE_PCT / 2.0 / 100.0)
        if (atrStopDistance > maxStopDistanceForTwoToOne) return null
        val dist = atrStopDistance
        val stop = if (side == "LONG") entry - dist else entry + dist
        val tp1 = if (side == "LONG") entry * (1.0 + TP1_MOVE_PCT / 100.0) else entry * (1.0 - TP1_MOVE_PCT / 100.0)
        val tp2 = if (side == "LONG") entry * (1.0 + TP2_MOVE_PCT / 100.0) else entry * (1.0 - TP2_MOVE_PCT / 100.0)
        return Signal(symbol, side, score, Instant.now().toString(), entry, stop, tp1, tp2, 2.0,
            "$passed/7 checks · OI/orderbook/recent trades/long-short ratio checked · 5m trigger, 15m confirmation, 1h trend · RSI ${"%.1f".format(r)} · volume ${"%.1f".format(volRatio)}x",
            t.last, t.turnover, r, volRatio, trendConfirmed, confirmation15m, spread, strength, verdict,
            "$plainAnalysis ANTI-TRAP: строгая проверка пройдена.",
            antiTrapPassed, "Проверка sweep, open interest и order book пройдена")
    }

    fun startPolling() {
        if (pollStarted) return
        pollStarted = true
        viewModelScope.launch { while (true) { scan(); delay(refreshSeconds * 1000L) } }
    }
}

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            startMonitor()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SignalApp() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        } else {
            startMonitor()
        }
    }

    private fun startMonitor() {
        val intent = Intent(this, SignalMonitorService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignalApp(vm: SignalVm = viewModel()) {
    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.scan() }
    MaterialTheme(colorScheme = darkColorScheme(primary = Green, background = Bg, surface = Panel, onBackground = Color.White)) {
        Scaffold(containerColor = Bg, topBar = {
            TopAppBar(title = { Column {
                Text("MEMECOIN AI", fontWeight = FontWeight.Bold, color = Color.White)
                Text("SIGNAL PRO · BYBIT · ON-DEVICE", style = MaterialTheme.typography.labelSmall, color = Muted)
            } }, actions = {
                IconButton(onClick = { vm.scan() }) { Icon(Icons.Default.Refresh, "Scan", tint = Color.White) }
                IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "Settings", tint = Color.White) }
            }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg))
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricCard("SIGNALS", vm.signals.size.toString(), Modifier.weight(1f))
                    MetricCard("LONG", vm.signals.count { it.side == "LONG" }.toString(), Modifier.weight(1f), Green)
                    MetricCard("SHORT", vm.signals.count { it.side == "SHORT" }.toString(), Modifier.weight(1f), Red)
                }
                Text(vm.status, color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Text("SCANNER · ${vm.scanned} pairs checked · threshold ${vm.threshold}%", color = Muted,
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp))
                if (vm.error.isNotBlank()) Text(vm.error, color = Red, modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Qualified signals", color = Color.White, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showHistory = !showHistory }) { Text(if (showHistory) "LIVE" else "HISTORY") }
                    if (vm.loading) CircularProgressIndicator(Modifier.size(18.dp), color = Green, strokeWidth = 2.dp)
                }
                val shown = if (showHistory) vm.history else vm.signals
                if (shown.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (vm.loading) "Scanning Bybit markets…" else "No qualifying signals", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text("The scanner runs locally on this phone.", color = Muted)
                        if (!vm.loading) TextButton(onClick = { vm.scan() }) { Text("SCAN NOW") }
                    }
                } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(shown) { SignalCard(it) }
                }
                Text("PUBLIC DATA ONLY · SIGNALS ONLY · NO ORDER EXECUTION", color = Muted,
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth().padding(12.dp), textAlign = TextAlign.Center)
            }
        }
        if (showSettings) AlertDialog(onDismissRequest = { showSettings = false }, title = { Text("Scanner settings") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Minimum signal score: ${vm.threshold}%", color = Color.White)
                Slider(value = vm.threshold.toFloat(), onValueChange = { vm.threshold = it.toInt() }, valueRange = 70f..100f, steps = 5)
                Text("Refresh interval", color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 120, 300).forEach { sec -> FilterChip(selected = vm.refreshSeconds == sec,
                        onClick = { vm.refreshSeconds = sec }, label = { Text("${sec}s") }) }
                }
                Text("No API key or server required. The app uses public Bybit market data. Background monitoring uses an Android foreground service. Keep its persistent notification enabled; Android battery controls may still restrict it.", color = Muted,
                    style = MaterialTheme.typography.bodySmall)
            } }, confirmButton = { TextButton(onClick = { showSettings = false; vm.scan() }) { Text("Save & scan") } })
    }
}

@Composable
fun MetricCard(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Color.White) {
    Column(modifier.background(Panel, RoundedCornerShape(14.dp)).padding(12.dp)) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelSmall)
        Text(value, color = valueColor, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
fun SignalCard(s: Signal) {
    var expanded by remember { mutableStateOf(false) }; val sideColor = if (s.side == "LONG") Green else Red
    val strengthColor = when (s.strength) { "STRONG" -> Color(0xFF16C784); "GOOD" -> Color(0xFFE6A23C); else -> Color(0xFFEA3943) }
    val strengthLabel = when (s.strength) { "STRONG" -> "СИЛЬНЫЙ"; "GOOD" -> "ХОРОШИЙ"; else -> "СЛАБЫЙ" }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).clickable { expanded = !expanded }.padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.symbol, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text(s.createdAt.take(19).replace("T", " "), color = Muted, style = MaterialTheme.typography.labelSmall)
            }
            Surface(color = sideColor.copy(alpha = .15f), shape = RoundedCornerShape(8.dp)) {
                Text(s.side, color = sideColor, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
            Spacer(Modifier.width(10.dp)); Text("${s.score}/100", color = Green, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = strengthColor.copy(alpha = .16f), shape = RoundedCornerShape(7.dp)) {
                Text(strengthLabel, color = strengthColor, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
            }
            Text(s.verdict, color = strengthColor, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Level("ENTRY", s.entry); Level("STOP", s.stop, Red); Level("TP1", s.tp1, Green)
        }
        if (expanded) {
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Muted.copy(alpha = .25f))
            Text("TP2: ${"%.8g".format(s.tp2)}", color = Green)
            Text("Risk / Reward: %.2f : 1".format(s.rr), color = Color.White)
            Text("24h turnover: $${"%.0f".format(s.turnover)}", color = Muted)
            val spreadColor = when { s.spreadPct <= 0.10 -> Green; s.spreadPct <= 0.20 -> Color(0xFFE6A23C); else -> Red }
            Text("SPREAD: ${"%.3f".format(s.spreadPct)}% · ${when { s.spreadPct <= 0.10 -> "ХОРОШИЙ"; s.spreadPct <= 0.20 -> "ПОВЫШЕННЫЙ"; else -> "ШИРОКИЙ — ПРОПУСТИТЬ" }}", color = spreadColor, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
            Text("Ориентир: до 0,10% хорошо · 0,10–0,20% осторожно · выше 0,20% не входить", color = Muted, style = MaterialTheme.typography.labelSmall)
            Text(s.explanation, color = Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Text("РАЗБОР ПРОСТЫМИ СЛОВАМИ", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            Text(s.plainAnalysis, color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            Text("ANTI-TRAP AI · ${if (s.antiTrapPassed) "ПРОЙДЕН" else "БЛОКИРОВКА"}",
                color = if (s.antiTrapPassed) Green else Red, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelMedium)
            Text(s.antiTrapReasons, color = Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(6.dp))
            Text("RSI: ${"%.1f".format(s.rsiValue)} · Volume: ${"%.1f".format(s.volumeRatio)}x · 15m: ${if (s.confirmation15m) "OK" else "NO"} · 1h: ${if (s.trendConfirmed) "OK" else "NO"}", color = Muted, style = MaterialTheme.typography.labelSmall)
        } else {
            val spreadColor = when { s.spreadPct <= 0.10 -> Green; s.spreadPct <= 0.20 -> Color(0xFFE6A23C); else -> Red }
            Text("SPREAD ${"%.3f".format(s.spreadPct)}%", color = spreadColor, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
            Text("Нажми для подробного разбора", color = Muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun Level(label: String, value: Double, color: Color = Color.White) {
    Column { Text(label, color = Muted, style = MaterialTheme.typography.labelSmall)
        Text(if (value == 0.0) "—" else "%.8g".format(value), color = color, fontWeight = FontWeight.SemiBold) }
}
