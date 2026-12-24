package com.ainucleus.studio.ui.screens.evolution

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import kotlinx.coroutines.launch

@Composable
fun EvolutionScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState(); val scope = rememberCoroutineScope(); val scroll = rememberScrollState()
    var status by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "سجل تطور النموذج") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                val logs by vm.evolutionRepo.observe(active!!.id).collectAsState(initial = emptyList())
                if (logs.isEmpty()) Text("لا توجد أحداث.")
                else LazyColumn(Modifier.heightIn(max = 400.dp)) { items(logs) { log -> Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) { Column(Modifier.padding(8.dp)) { val color = when (log.severity) { "success" -> Color(0xFF16A34A); "warning" -> Color(0xFFD97706); "error" -> Color(0xFFDC2626); else -> MaterialTheme.colorScheme.primary }; Text(log.title, style = MaterialTheme.typography.bodyMedium, color = color); Text(log.description, style = MaterialTheme.typography.bodySmall); Text(log.eventType, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) } } } }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "نقاط الضعف") {
            if (active != null) { val ws by vm.evolutionRepo.observeWeaknesses(active!!.id).collectAsState(initial = emptyList()); if (ws.isEmpty()) Text("لا توجد نقاط ضعف.") else LazyColumn(Modifier.heightIn(max = 300.dp)) { items(ws) { w -> Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) { Column(Modifier.padding(8.dp)) { Text(w.description, style = MaterialTheme.typography.bodyMedium); Text("الحالة: ${w.status}", style = MaterialTheme.typography.labelSmall) } } } } }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "النسخ الاحتياطي") { if (active != null) { Button(onClick = { scope.launch { val f = vm.evolutionRepo.backup(active!!); status = "نسخة: ${f.name}" } }) { Text("نسخة احتياطية") } }; status?.let { Text(it, modifier = Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.primary) } }
    }
}
