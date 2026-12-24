package com.ainucleus.studio.ui.screens.portfolio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeStatus
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.launch

@Composable
fun PortfolioScreen(vm: AppViewModel, nav: NavHostController) {
    val portfolio by vm.portfolio.collectAsState(); val trades by vm.trades.collectAsState(); val active by vm.activeModel.collectAsState()
    val scope = rememberCoroutineScope(); val scroll = rememberScrollState(); var askStatus by remember { mutableStateOf<String?>(null) }
    // تحديث المحفظة الورقية تلقائياً عند فتح الشاشة أو تبديل النموذج النشط
    LaunchedEffect(active?.id) { active?.let { vm.loadPortfolio(it.id) } }
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "المحفظة") { StatRow("الرصيد", String.format("%.2f", portfolio.balance)); StatRow("حقوق الملكية", String.format("%.2f", portfolio.equity)); portfolio.openTrade?.let { Spacer(Modifier.height(8.dp)); Text("صفقة مفتوحة:", fontWeight = FontWeight.SemiBold); StatRow("الاتجاه", if (it.direction == TradeDirection.LONG) "شراء" else "بيع"); StatRow("الدخول", "${it.entryPrice}") } }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "إحصاءات الأداء") { StatRow("إجمالي الصفقات", "${portfolio.totalTrades}"); StatRow("الرابحة", "${portfolio.winningTrades}"); StatRow("الخاسرة", "${portfolio.losingTrades}"); StatRow("معدل الربح", "${(portfolio.winRate * 100).toInt()}%"); StatRow("إجمالي PnL", String.format("%.2f", portfolio.totalPnl)); StatRow("أقصى تراجع", "${(portfolio.maxDrawdown * 100).toInt()}%") }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "الصفقات (${trades.size})") { if (trades.isEmpty()) Text("لا توجد صفقات.") else LazyColumn(Modifier.heightIn(max = 400.dp)) { items(trades.takeLast(50).reversed()) { t -> Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) { Column(Modifier.padding(8.dp)) { Text("${if (t.direction == TradeDirection.LONG) "🟢 شراء" else "🔴 بيع"} ${t.symbol} @ ${t.entryPrice}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold); if (t.status == TradeStatus.CLOSED) Text("خروج: ${t.exitPrice} | PnL: ${String.format("%.2f", t.pnl)}", style = MaterialTheme.typography.bodySmall) else Text("مفتوحة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) } } } } }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "المعلم الخارجي") { Button(onClick = { scope.launch { if (active != null && vm.teacherService.canAutoRequest()) { askStatus = "جارٍ…"; try { val r = vm.teacherService.chat(listOf(com.ainucleus.studio.data.teacher.TeacherService.ChatMessage("user", "حلل محفظتي: ${portfolio.totalTrades} صفقة، PnL ${portfolio.totalPnl}."))); askStatus = r.take(300) } catch (e: Exception) { askStatus = "خطأ: ${e.message}" } } else askStatus = "تعذّر الطلب" } }) { Text("اسأل المعلم (${vm.teacherService.remainingRequests()} متبقية)") }; askStatus?.let { Text(it, modifier = Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall) } }
        Spacer(Modifier.height(8.dp)); if (active != null) Button(onClick = { vm.loadPortfolio(active!!.id) }, modifier = Modifier.fillMaxWidth()) { Text("تحديث") }
    }
}
