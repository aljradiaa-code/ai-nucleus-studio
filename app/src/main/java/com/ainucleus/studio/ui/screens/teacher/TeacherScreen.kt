package com.ainucleus.studio.ui.screens.teacher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SecretTextField
import com.ainucleus.studio.ui.components.SectionCard

@Composable
fun TeacherScreen(vm: AppViewModel, nav: NavHostController) {
    var apiUrl by remember { mutableStateOf(vm.settings.teacherApiUrl) }
    var apiKey by remember { mutableStateOf(vm.settings.teacherApiKey) }
    var apiModel by remember { mutableStateOf(vm.settings.teacherModel) }
    var topic by remember { mutableStateOf("") }
    var count by remember { mutableStateOf("10") }
    var category by remember { mutableStateOf("qa") }
    var dsName by remember { mutableStateOf("") }
    var kTopic by remember { mutableStateOf("") }
    var kCount by remember { mutableStateOf("3") }

    val active by vm.activeModel.collectAsState()
    val ui by vm.teacherUi.collectAsState()
    val spec by vm.specialization.collectAsState()
    val profile = active?.let { spec ?: vm.tradingProfile(it) }
    var requestTick by remember { mutableStateOf(0) }

    ScreenScroll {
        // بطاقة حالة ثابتة أعلى الشاشة: آخر رسالة + تقدم + عدّاد الطلبات
        SectionCard(title = "حالة المعلم") {
            profile?.let { p ->
                Text(
                    "التخصص المستخدم: ${p.domain}" +
                        if (p.subSpecializations.isNotEmpty()) " (${p.subSpecializations.joinToString("، ")})" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.height(4.dp))
            }
            if (ui.busy) {
                val p = ui.progress
                if (p != null) {
                    LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(4.dp))
            }
            val msg = ui.message
            Text(
                msg ?: "لا يوجد نشاط حالياً — اختبر الاتصال أو ولّد أمثلة أو اجلب معرفة.",
                style = MaterialTheme.typography.bodySmall,
                color = when (ui.ok) {
                    true -> MaterialTheme.colorScheme.primary
                    false -> MaterialTheme.colorScheme.error
                    null -> MaterialTheme.colorScheme.outline
                }
            )
            Spacer(Modifier.height(4.dp))
            // يُعاد بناء الصف عند تغيّر حالة المعلم أو بعد تصفير العدّاد ليقرأ القيم المحدَّثة
            key(ui, requestTick) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "طلبات المعلم: ${vm.teacherService.usedRequests()} / ${vm.teacherService.maxRequestsPerSession} (متبقٍ ${vm.teacherService.remainingRequests()})",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            vm.resetTeacherRequests()
                            requestTick++
                        },
                        enabled = !ui.busy
                    ) { Text("تصفير العدّاد") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        SectionCard(title = "إعدادات المعلم الخارجي") {
            OutlinedTextField(apiUrl, { apiUrl = it; vm.settings.teacherApiUrl = it }, label = { Text("رابط API") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            SecretTextField(apiKey, { apiKey = it; vm.settings.teacherApiKey = it }, label = "مفتاح API", modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(apiModel, { apiModel = it; vm.settings.teacherModel = it }, label = { Text("اسم النموذج") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(onClick = { vm.testTeacherConnection() }, enabled = !ui.busy) {
                Text(if (ui.busy) "جارٍ العمل…" else "اختبار الاتصال")
            }
        }
        Spacer(Modifier.height(8.dp))

        SectionCard(title = "توليد بيانات تعليمية") {
            Text(
                "مولّد أمثلة تدريب جاهزة (LoRA/QLoRA) مع بوابة جودة فعلية (درجة/لغة/تكرار) ومصدر مسجّل. للتدريب الحديث: استخدم «التقطير الذكي» من مختبر التدريب — تقطير من كتبك، فحص جودة، تقسيم train/val، ثم حزمة Colab كاملة.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
            if (active == null) {
                Spacer(Modifier.height(4.dp))
                Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            } else {
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(topic, { topic = it }, label = { Text("الموضوع") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Row {
                    OutlinedTextField(
                        count,
                        { count = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("العدد (دفعات ≤ 5)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(category, { category = it }, label = { Text("النوع") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(dsName, { dsName = it }, label = { Text("اسم Dataset (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val m = active ?: return@Button
                        val p = spec ?: vm.tradingProfile(m)
                        vm.generateTeacherDataset(
                            model = m,
                            topic = topic,
                            subTopics = p.subSpecializations,
                            count = count.toIntOrNull() ?: 10,
                            category = category,
                            datasetName = dsName
                        )
                    },
                    enabled = topic.isNotBlank() && !ui.busy
                ) { Text(if (ui.busy) "جارٍ العمل…" else "توليد وحفظ Dataset") }
            }
        }
        Spacer(Modifier.height(8.dp))

        SectionCard(title = "تغذية معرفية محلية من المعلم") {
            Text(
                "المعلم يجلب محتوى معرفياً يُقطَّع إلى وحدات (~480 حرفاً) ويُخزَّن في ذاكرة النموذج المحلي ويتعلم منه عبر RAG — كما يتعلم من ملفات PDF، لا يُصدَّر شيء للخارج.",
                style = MaterialTheme.typography.bodySmall
            )
            if (active == null) {
                Spacer(Modifier.height(4.dp))
                Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            } else {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(kTopic, { kTopic = it }, label = { Text("موضوع المعرفة (مثال: استراتيجية فيبوناتشي للذهب)") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        kCount,
                        { kCount = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("عدد الوحدات") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val m = active ?: return@Button
                            vm.fetchTeacherKnowledge(m, kTopic, kCount.toIntOrNull() ?: 3)
                        },
                        enabled = kTopic.isNotBlank() && !ui.busy
                    ) { Text("جلب معرفة من المعلم") }
                }
            }
        }
    }
}
