package com.ainucleus.studio.ui.screens.specialization

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.settings.AnswerRules
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import kotlinx.coroutines.launch

@Composable
fun SpecializationScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState(); val profile by vm.specialization.collectAsState()
    val scope = rememberCoroutineScope(); val scroll = rememberScrollState()
    var name by remember { mutableStateOf(profile?.modelName ?: active?.name ?: "") }
    var domain by remember { mutableStateOf(profile?.domain ?: "عام") }
    var subs by remember { mutableStateOf(profile?.subSpecializations?.joinToString("، ") ?: "") }
    var language by remember { mutableStateOf(profile?.language ?: "Arabic") }
    var useSources by remember { mutableStateOf(profile?.answerRules?.useSources ?: true) }
    var avoidGuess by remember { mutableStateOf(profile?.answerRules?.avoidGuessing ?: true) }
    var verify by remember { mutableStateOf(profile?.answerRules?.verifyAnswers ?: true) }
    var specialized by remember { mutableStateOf(profile?.answerRules?.specializedResponses ?: true) }
    LaunchedEffect(active) { if (active != null && profile == null) vm.loadSpecialization(active!!) }
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "ملف تعريف التخصص") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else { OutlinedTextField(name, { name = it }, label = { Text("اسم النموذج") }, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(4.dp)); OutlinedTextField(domain, { domain = it }, label = { Text("التخصص الرئيسي") }, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(4.dp)); OutlinedTextField(subs, { subs = it }, label = { Text("التخصصات الفرعية") }, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(4.dp)); OutlinedTextField(language, { language = it }, label = { Text("لغة الإجابة") }, modifier = Modifier.fillMaxWidth()) }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "قواعد الإجابة") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("استخدام المصادر"); Switch(useSources, { useSources = it }) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("تجنّب التخمين"); Switch(avoidGuess, { avoidGuess = it }) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("التحقق"); Switch(verify, { verify = it }) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("ردود متخصصة"); Switch(specialized, { specialized = it }) }
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { if (active != null) { val p = SpecializationProfile(modelId = active!!.id, modelName = name, domain = domain, subSpecializations = subs.split("،").map { it.trim() }.filter { it.isNotBlank() }, language = language, answerRules = AnswerRules(useSources, avoidGuess, verify, specialized)); vm.setSpecialization(p); scope.launch { vm.evolutionRepo.log(active!!.id, "specialization", "حفظ ملف التخصص", "المجال: $domain") } } }, modifier = Modifier.fillMaxWidth(), enabled = active != null) { Text("حفظ") }
    }
}
