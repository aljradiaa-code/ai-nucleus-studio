package com.ainucleus.studio.ui.nav

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector

enum class Screen(val route: String, val titleAr: String, val icon: ImageVector) {
    Arena("arena", "ساحة النموذج", Icons.Filled.AutoAwesome),
    ModelStore("model_store", "مكتبة النماذج", Icons.Filled.CloudDownload),
    Chat("chat", "المحادثة", Icons.AutoMirrored.Filled.Chat),
    Knowledge("knowledge", "المعرفة", Icons.Filled.MenuBook),
    Teacher("teacher", "المعلّم", Icons.Filled.School),
    Training("training", "التدريب", Icons.Filled.Build),
    Specialization("specialization", "التخصص", Icons.Filled.Spa),
    Evaluation("evaluation", "التقييم", Icons.Filled.Quiz),
    Evolution("evolution", "التطوّر", Icons.Filled.History),
    Trading("trading", "التداول", Icons.Filled.TrendingUp),
    Backtest("backtest", "الباكتيست", Icons.Filled.ShowChart),
    Portfolio("portfolio", "المحفظة", Icons.Filled.AccountBalanceWallet),
    Settings("settings", "الإعدادات", Icons.Filled.Settings),
    Diagnostics("diagnostics", "التشخيص", Icons.Filled.MonitorHeart);
    companion object { val mainScreens = entries.toList() }
}
