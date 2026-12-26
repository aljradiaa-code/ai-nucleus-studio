package com.ainucleus.studio.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.Intent
import androidx.navigation.NavHostController
import androidx.compose.ui.platform.LocalContext
import com.ainucleus.studio.BuildConfig
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SecretTextField
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import com.ainucleus.studio.ui.nav.Screen

@Composable
fun SettingsScreen(vm: AppViewModel, nav: NavHostController) {
    var ctx by remember { mutableStateOf(vm.settings.contextLength.toString()) }
    var threads by remember { mutableStateOf(vm.settings.threadCount.toString()) }
    var temp by remember { mutableStateOf(vm.settings.temperature.toString()) }
    var topK by remember { mutableStateOf(vm.settings.ragTopK.toString()) }
    var ragOn by remember { mutableStateOf(vm.settings.ragEnabled) }
    var ragDense by remember { mutableStateOf(vm.settings.ragDenseEnabled) }
    var gate by remember { mutableStateOf(vm.settings.minAccuracyGate.toString()) }
    var twelveDataKey by remember { mutableStateOf(vm.settings.twelveDataApiKey) }
    var dataProvider by remember { mutableStateOf(vm.settings.dataProvider) }
    var tradingSymbol by remember { mutableStateOf(vm.settings.tradingSymbol) }
    var pollingInterval by remember { mutableStateOf(vm.settings.pollingIntervalSeconds.toString()) }
    var verifyBeforeLoad by remember { mutableStateOf(vm.settings.verifyModelBeforeLoad) }

    ScreenScroll {
        SectionCard(title = "إعدادات المحرك") {
            OutlinedTextField(ctx, { ctx = it; ctx.toIntOrNull()?.let { v -> vm.settings.contextLength = v } }, label = { Text("طول السياق") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp)); OutlinedTextField(threads, { threads = it; threads.toIntOrNull()?.let { v -> vm.settings.threadCount = v } }, label = { Text("عدد الخيوط") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp)); OutlinedTextField(temp, { temp = it; temp.toFloatOrNull()?.let { v -> vm.settings.temperature = v } }, label = { Text("درجة الحرارة") }, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "إعدادات RAG") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("تفعيل RAG"); Switch(ragOn, { ragOn = it; vm.settings.ragEnabled = it }) }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("الاسترجاع الدلالي (تضمينات)", style = MaterialTheme.typography.bodyMedium)
                    Text("معطّل افتراضياً: الاسترجاع المعجمي BM25 سريع ولا يحتاج تضميناً بطيئاً", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                Switch(ragDense, { ragDense = it; vm.settings.ragDenseEnabled = it })
            }
            Spacer(Modifier.height(4.dp)); OutlinedTextField(topK, { topK = it; topK.toIntOrNull()?.let { v -> vm.settings.ragTopK = v } }, label = { Text("عدد المصادر (K)") }, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "بوابة الجودة") {
            OutlinedTextField(gate, { gate = it; gate.toFloatOrNull()?.let { v -> vm.settings.minAccuracyGate = v } }, label = { Text("الحد الأدنى للدقة") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("التحقق من سلامة النموذج قبل التحميل", style = MaterialTheme.typography.bodyMedium)
                    Text("يفحص SHA-256 وبنية GGUF قبل كل تحميل (موصى به)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                Switch(verifyBeforeLoad, { verifyBeforeLoad = it; vm.settings.verifyModelBeforeLoad = it })
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "مزود بيانات التداول") {
            Text("اختر المزود:", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(4.dp))
            Row {
                FilterChip(selected = dataProvider == "twelvedata", onClick = { dataProvider = "twelvedata"; vm.settings.dataProvider = "twelvedata"; if (tradingSymbol == "BTCUSDT") { tradingSymbol = "XAU/USD"; vm.settings.tradingSymbol = "XAU/USD" } }, label = { Text("Twelve Data (XAU/USD)") }, modifier = Modifier.padding(end = 4.dp))
                FilterChip(selected = dataProvider == "binance", onClick = { dataProvider = "binance"; vm.settings.dataProvider = "binance"; if (tradingSymbol == "XAU/USD") { tradingSymbol = "BTCUSDT"; vm.settings.tradingSymbol = "BTCUSDT" } }, label = { Text("Binance (عملات رقمية)") }, modifier = Modifier.padding(end = 4.dp))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(tradingSymbol, { tradingSymbol = it; vm.settings.tradingSymbol = it }, label = { Text("الرمز") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(4.dp))
            Text(if (dataProvider == "twelvedata") "الرمز الافتراضي: XAU/USD (الذهب)" else "الرمز الافتراضي: BTCUSDT (Bitcoin)", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(pollingInterval, { pollingInterval = it; it.toIntOrNull()?.let { v -> vm.settings.pollingIntervalSeconds = v } }, label = { Text("فاصل جلب السعر (ثانية)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(4.dp))
            Text("افتراضي: 150 ثانية (2.5 دقيقة). المخطط المجاني: 8 طلبات/دقيقة. للخطط المدفوعة يمكن تقليله لـ 30 ثانية.", style = MaterialTheme.typography.bodySmall)
            Text("Binance يستخدم WebSocket مستمر — لا يتأثر بهذا الإعداد.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "Twelve Data API (للذهب والفوركس)") {
            SecretTextField(twelveDataKey, { twelveDataKey = it; vm.settings.twelveDataApiKey = it }, label = "مفتاح API", modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text("المخطط المجاني: 8 طلبات/دقيقة. نطلب كل 2.5 دقيقة (150 ثانية) لكل فريم.", style = MaterialTheme.typography.bodySmall)
            Text("الفريمات: 5د، 15د، 1س، 4س", style = MaterialTheme.typography.bodySmall)
            Text("احصل على مفتاح مجاني من: twelvedata.com", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(8.dp))
        CrashLogSection(onOpenDiagnostics = { nav.navigate(Screen.Diagnostics.route) })
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "معلومات التطبيق") {
            StatRow("الاسم", "AI Nucleus Studio"); StatRow("الإصدار", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"); StatRow("minSdk", "Android 10 (29)"); StatRow("targetSdk", "Android 14 (34)")
            StatRow("المحرك", vm.engineBackendName)
        }
    }
}

/**
 * سجل الأعطال: يعرض وجود أي أعطال محفوظة (أعطال الأصلي SIGSEGV أو استثناءات
 * Java غير المعالَجة) مع زر مشاركة السجل نصياً وزر حذف.
 * هذا هو أداة التشخيص الدائمة — أي انهيار مستقبلي يترك سجلاً قابلاً للمشاركة.
 */
@Composable
private fun CrashLogSection(onOpenDiagnostics: () -> Unit = {}) {
    val context = LocalContext.current
    var crashSummary by remember { mutableStateOf("لا أعطال مسجلة") }
    var hasCrash by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            val f = java.io.File(context.filesDir, "crash_java.log")
            val n = java.io.File(context.filesDir, "crash_native.log")
            val count = listOf(f, n).filter { it.exists() && it.length() > 0 }.sumOf { it.readText().split("===== ").count { l -> l.startsWith("JAVA CRASH") || l.startsWith("NATIVE CRASH") } }
            hasCrash = count > 0
            crashSummary = if (count > 0) "$count عطلاً مسجلاً — اضغط مشاركة لإرسال التفاصيل" else "لا أعطال مسجلة"
        } catch (_: Throwable) {}
    }

    SectionCard(title = "سجل الأعطال (التشخيص)") {
        Text(crashSummary, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(6.dp))
        Row {
            OutlinedButton(onClick = {
                try {
                    val f = java.io.File(context.filesDir, "crash_java.log")
                    val n = java.io.File(context.filesDir, "crash_native.log")
                    val log = buildString {
                        append("AI Nucleus Studio — سجل الأعطال\n\n")
                        if (f.exists()) append("--- Java ---\n").append(f.readText().take(20000))
                        if (n.exists()) append("--- Native ---\n").append(n.readText().take(20000))
                        if (!f.exists() && !n.exists()) append("لا توجد أعطال مسجلة\n")
                    }
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, log)
                        putExtra(Intent.EXTRA_SUBJECT, "AI Nucleus crash log")
                    }
                    context.startActivity(Intent.createChooser(send, "مشاركة سجل الأعطال"))
                } catch (_: Throwable) {}
            }, modifier = Modifier.padding(end = 8.dp)) { Text("مشاركة السجل") }
            OutlinedButton(onClick = {
                try {
                    java.io.File(context.filesDir, "crash_java.log").delete()
                    java.io.File(context.filesDir, "crash_native.log").delete()
                    crashSummary = "لا أعطال مسجلة"; hasCrash = false
                } catch (_: Throwable) {}
            }) { Text("حذف السجل") }
            OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.padding(start = 8.dp)) { Text("فتح شاشة التشخيص") }
        }
    }
}
