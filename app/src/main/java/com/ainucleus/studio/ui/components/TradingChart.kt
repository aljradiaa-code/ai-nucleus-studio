package com.ainucleus.studio.ui.components

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.ChartSnapshot
import com.ainucleus.studio.data.trading.ChartSync
import com.ainucleus.studio.data.trading.Trade

/**
 * مكوّن الشارت الموحّد (Lightweight Charts داخل WebView) للاستخدام في شاشة التداول
 * وشاشة الباكتيست الحي معًا:
 *  - [candles] مصدر بيانات الشموع، و[trades] دفتر الصفقات (تُشتق منه العلامات).
 *  - التحديث تزايدي: إلحاق شمعة جديدة أو تحديث الأخيرة أو استبدال العلامات فقط.
 *  - [resetKey] عند تغيّره يُعاد ضبط الشارت بالكامل (تغيير تشغيل/تبديل فريم/ملف جديد).
 *  - الشارت للعرض فقط؛ لا يحتوي أي منطق حسابي.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TradingChart(
    candles: List<Candle>,
    symbol: String,
    timeframeLabel: String,
    modifier: Modifier = Modifier,
    trades: List<Trade> = emptyList(),
    resetKey: Any? = null
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageReady by remember { mutableStateOf(false) }
    val noReset = remember { Any() }
    var lastResetKey by remember { mutableStateOf<Any?>(noReset) }
    val lastSnapshot = remember { mutableStateOf(ChartSnapshot()) }

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(Color.parseColor("#0F172A"))
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        pageReady = true
                    }
                }
                loadUrl("file:///android_asset/trading/chart.html")
                webView = this
            }
        },
        modifier = modifier,
        // كل الأوامر تُرسل من التأثيرات أدناه بعد اكتمال تحميل الصفحة.
        update = {}
    )

    LaunchedEffect(webView, pageReady, symbol, timeframeLabel) {
        val wv = webView ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        wv.evaluateJavascript(
            "Android.setSymbol(${ChartSync.jsString(symbol)},${ChartSync.jsString(timeframeLabel)})",
            null
        )
    }

    LaunchedEffect(webView, pageReady, resetKey, candles, trades) {
        val wv = webView ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        val forceReset = resetKey != lastResetKey
        lastResetKey = resetKey
        val next = ChartSync.snapshot(candles, trades)
        val (snapshot, commands) = ChartSync.diff(lastSnapshot.value, next, forceReset)
        lastSnapshot.value = snapshot
        for (cmd in commands) wv.evaluateJavascript(cmd.toJs(), null)
    }
}
