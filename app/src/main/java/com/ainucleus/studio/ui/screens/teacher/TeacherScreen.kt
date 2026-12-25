package com.ainucleus.studio.ui.screens.teacher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SecretTextField
import com.ainucleus.studio.ui.components.SectionCard
import kotlinx.coroutines.launch

@Composable
fun TeacherScreen(vm: AppViewModel, nav: NavHostController) {
    val scope = rememberCoroutineScope()
    var apiUrl by remember { mutableStateOf(vm.settings.teacherApiUrl) }
    var apiKey by remember { mutableStateOf(vm.settings.teacherApiKey) }
    var apiModel by remember { mutableStateOf(vm.settings.teacherModel) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var topic by remember { mutableStateOf("") }; var count by remember { mutableStateOf("10") }; var category by remember { mutableStateOf("qa") }
    var dsName by remember { mutableStateOf("dataset_${System.currentTimeMillis() / 1000}") }
    var kTopic by remember { mutableStateOf("") }; var kCount by remember { mutableStateOf("3") }
    var kStatus by remember { mutableStateOf<String?>(null) }; var kBusy by remember { mutableStateOf(false) }
    val active by vm.activeModel.collectAsState()
    ScreenScroll {
        SectionCard(title = "إعدادات المعلم الخارجي") {
            OutlinedTextField(apiUrl, { apiUrl = it; vm.settings.teacherApiUrl = it }, label = { Text("رابط API") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp)); SecretTextField(apiKey, { apiKey = it; vm.settings.teacherApiKey = it }, label = "مفتاح API", modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp)); OutlinedTextField(apiModel, { apiModel = it; vm.settings.teacherModel = it }, label = { Text("اسم النموذج") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp)); Button(onClick = {
                if (testing) return@Button
                testing = true; status = "جارٍ الاختبار…"
                scope.launch {
                    try {
                        val r = vm.teacherService.testConnection()
                        status = r.fold(onSuccess = { "متصل ✓: ${it.take(80)}" }, onFailure = { "فشل: ${it.message}" })
                    } finally { testing = false }
                }
            }, enabled = !testing) { Text(if (testing) "جارٍ اختبار الاتصال…" else "اختبار الاتصال") }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("طلبات المعلم: ${vm.teacherService.usedRequests()} / ${vm.teacherService.maxRequestsPerSession} (متبقٍ ${vm.teacherService.remainingRequests()})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.teacherService.resetRequestCount(); status = "صُفّر عدّاد الطلبات" }) { Text("تصفير") }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "توليد بيانات تعليمية") {
            Text("مولّد أمثلة تدريب جاهزة (LoRA/QLoRA). للتدريب الحديث: استخدم «التقطير الذكي» من مختبر التدريب — تقطير من كتبك، فحص جودة، تقسيم train/val، ثم حزمة Colab كاملة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                OutlinedTextField(topic, { topic = it }, label = { Text("الموضوع") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp)); Row { OutlinedTextField(count, { count = it }, label = { Text("العدد") }, modifier = Modifier.weight(1f)); Spacer(Modifier.width(8.dp)); OutlinedTextField(category, { category = it }, label = { Text("النوع") }, modifier = Modifier.weight(1f)) }
                Spacer(Modifier.height(4.dp)); OutlinedTextField(dsName, { dsName = it }, label = { Text("اسم Dataset") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp)); Button(onClick = { scope.launch { status = "جارٍ التوليد…"; try { val profile = com.ainucleus.studio.data.settings.SpecializationProfile.default(active!!); val ex = vm.teacherService.generateExamples(topic, emptyList(), count.toIntOrNull() ?: 10, category, profile); vm.teacherService.saveDataset(active!!.id, dsName, topic, ex); status = "تم حفظ ${ex.size} مثال" } catch (e: Exception) { status = "خطأ: ${e.message}" } } }, enabled = topic.isNotBlank()) { Text("توليد وحفظ Dataset") }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "تغذية معرفية محلية من المعلم") {
            Text("المعلم يجلب استراتيجيات ومعلومات تُخزَّن في ذاكرة النموذج المحلي ويتعلم منها عبر RAG — كما يتعلم من ملفات PDF، لا يُصدَّر شيء للخارج.", style = MaterialTheme.typography.bodySmall)
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(kTopic, { kTopic = it }, label = { Text("موضوع المعرفة (مثال: استراتيجية فيبوناتشي للذهب)") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedTextField(kCount, { kCount = it }, label = { Text("عدد الوحدات") }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        scope.launch {
                            kBusy = true
                            kStatus = "جارٍ جلب المعرفة من المعلم…"
                            val r = vm.teacherService.fetchKnowledge(active!!.id, kTopic, kCount.toIntOrNull() ?: 3)
                            kStatus = r.fold(
                                onSuccess = { n ->
                                    var msg = "خُزّنت $n وحدة معرفية في قاعدة معرفة النموذج المحلي."
                                    if (vm.isEngineLoaded) {
                                        msg += " جارٍ فهرستها في ذاكرة النموذج…"
                                        val p = vm.ragService.indexAll(active!!.id)
                                        msg += " تمت الفهرسة (${p.done} مقطعاً)."
                                    } else msg += " حمّل النموذج ثم ابنِ الفهرس من صفحة المعرفة."
                                    msg
                                },
                                onFailure = { "فشل: ${it.message}" }
                            )
                            kBusy = false
                        }
                    }, enabled = kTopic.isNotBlank() && !kBusy) { Text("جلب معرفة من المعلم") }
                }
                if (kBusy) { Spacer(Modifier.height(4.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                kStatus?.let { Spacer(Modifier.height(4.dp)); Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}
