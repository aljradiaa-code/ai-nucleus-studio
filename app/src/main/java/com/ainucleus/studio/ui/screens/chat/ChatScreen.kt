package com.ainucleus.studio.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.ui.AppViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: AppViewModel, nav: NavHostController) {
    val messages by vm.chatMessages.collectAsState()
    val isGenerating by vm.isGenerating.collectAsState()
    val activeModel by vm.activeModel.collectAsState()
    val settings = vm.settings
    val ragEnabled = remember { mutableStateOf(settings.ragEnabled) }
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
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
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            if (messages.isEmpty()) {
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
                        Text(if (isUser) "أنت" else "المساعد", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text(msg.content.ifBlank { if (isGenerating) "…" else "" }, style = MaterialTheme.typography.bodyMedium)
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
                    maxLines = 4
                )
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        if (input.isNotBlank() && !isGenerating) {
                            val text = input; input = ""
                            scope.launch { vm.sendChat(text, ragEnabled.value) }
                        }
                    },
                    enabled = !isGenerating && input.isNotBlank() && activeModel != null
                ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال") }
            }
        }
    }
}
