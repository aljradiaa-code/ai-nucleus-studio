package com.ainucleus.studio.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.ui.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: AppViewModel, nav: NavHostController) {
    val messages by vm.chatMessages.collectAsState()
    val isGenerating by vm.isGenerating.collectAsState()
    val partial by vm.chatPartial.collectAsState()
    val activeModel by vm.activeModel.collectAsState()
    val settings = vm.settings
    val ragEnabled = remember { mutableStateOf(settings.ragEnabled) }
    var input by remember { mutableStateOf("") }
    var elapsedSec by remember { mutableStateOf(0L) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(isGenerating) {
        if (!isGenerating) { elapsedSec = 0; return@LaunchedEffect }
        val start = System.currentTimeMillis()
        while (true) {
            elapsedSec = (System.currentTimeMillis() - start) / 1000
            delay(250)
        }
    }

    LaunchedEffect(messages.size, isGenerating) {
        val last = messages.size - (if (isGenerating) 0 else 1)
        if (last >= 0) listState.animateScrollToItem(last)
    }

    Column(Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (activeModel == null) "لا يوجد نموذج نشط" else "نشط: ${activeModel!!.name}",
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("RAG", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = ragEnabled.value, onCheckedChange = { ragEnabled.value = it; settings.ragEnabled = it })
                }
            }
        }
        if (isGenerating) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("جارٍ التوليد… ${elapsedSec}ث • ${partial.length} حرفاً", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.stopChat() }) { Text("إيقاف") }
                }
            }
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            if (messages.isEmpty() && !isGenerating) {
                item { Text("ابدأ المحادثة…", style = MaterialTheme.typography.bodyMedium) }
            }
            items(messages) { msg ->
                val isUser = msg.role == "user"
                Surface(
                    color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (isUser) "أنت" else "المساعد", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            if (!isUser) {
                                if (msg.usedRag) Text(" • RAG", style = MaterialTheme.typography.labelSmall)
                                if (msg.literal) Text(" • اقتباس حرفي من المصدر", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                if (msg.elapsedMs > 0) Text(" • ${msg.elapsedMs / 1000.0} ث", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                        Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                        if (!isUser && msg.sources.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("المصادر المستخدمة (${msg.sources.size})" + (msg.grounding?.takeIf { it > 0f }?.let { " • الارتكاز ${(it * 100).toInt()}%" } ?: ""), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            msg.sources.forEachIndexed { i, s ->
                                val score = msg.sourceScores.getOrNull(i)
                                Text(
                                    "• [S${i + 1}] ${s.documentName} — صفحة ${s.pageNumber}" + (s.heading?.let { " • $it" } ?: "") + (if (score != null) " • ارتباط ${"%.2f".format(score)}" else ""),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
            if (isGenerating) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text("المساعد • يكتب…", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text(partial.ifBlank { "…" }, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 4.dp) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("اكتب رسالة…") },
                    maxLines = 4,
                    enabled = !isGenerating
                )
                Spacer(Modifier.width(8.dp))
                if (isGenerating) {
                    IconButton(onClick = { vm.stopChat() }) {
                        Icon(Icons.Filled.Stop, contentDescription = "إيقاف التوليد", tint = MaterialTheme.colorScheme.error)
                    }
                } else {
                    IconButton(
                        onClick = {
                            if (input.isNotBlank() && !isGenerating) {
                                val text = input; input = ""
                                vm.sendChat(text, ragEnabled.value)
                            }
                        },
                        enabled = input.isNotBlank() && activeModel != null
                    ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال") }
                }
            }
        }
    }
}
