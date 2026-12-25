package com.ainucleus.studio.ui.nav

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.AppViewModelFactory
import com.ainucleus.studio.ui.screens.arena.ArenaScreen
import com.ainucleus.studio.ui.screens.backtest.BacktestScreen
import com.ainucleus.studio.ui.screens.chat.ChatScreen
import com.ainucleus.studio.ui.screens.diagnostics.DiagnosticsScreen
import com.ainucleus.studio.ui.screens.evaluation.EvaluationScreen
import com.ainucleus.studio.ui.screens.evolution.EvolutionScreen
import com.ainucleus.studio.ui.screens.knowledge.KnowledgeScreen
import com.ainucleus.studio.ui.screens.modelstore.ModelStoreScreen
import com.ainucleus.studio.ui.screens.portfolio.PortfolioScreen
import com.ainucleus.studio.ui.screens.settings.SettingsScreen
import com.ainucleus.studio.ui.screens.specialization.SpecializationScreen
import com.ainucleus.studio.ui.screens.teacher.TeacherScreen
import com.ainucleus.studio.ui.screens.training.TrainingScreen
import com.ainucleus.studio.ui.screens.trading.TradingChartScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation() {
    val app = LocalContext.current.applicationContext as AIApplication
    val vm: AppViewModel = viewModel(factory = AppViewModelFactory(app))
    val nav: NavHostController = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: Screen.Arena.route
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val current = Screen.mainScreens.firstOrNull { it.route == currentRoute } ?: Screen.Arena

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Text("AI Nucleus Studio", modifier = Modifier.padding(16.dp))
                    Screen.mainScreens.forEach { screen ->
                        NavigationDrawerItem(
                            label = { Text(screen.titleAr) },
                            selected = screen.route == currentRoute,
                            icon = { Icon(screen.icon, contentDescription = screen.titleAr) },
                            onClick = {
                                nav.navigate(screen.route) {
                                    launchSingleTop = true
                                    popUpTo(Screen.Arena.route)
                                }
                                scope.launch { drawerState.close() }
                            }
                        )
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(current.titleAr) },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = "القائمة")
                        }
                    }
                )
            }
        ) { pad ->
            NavHost(
                navController = nav,
                startDestination = Screen.Arena.route,
                modifier = Modifier.padding(pad)
            ) {
                composable(Screen.Arena.route) { ArenaScreen(vm, nav) }
                composable(Screen.ModelStore.route) { ModelStoreScreen(vm, nav) }
                composable(Screen.Chat.route) { ChatScreen(vm, nav) }
                composable(Screen.Knowledge.route) { KnowledgeScreen(vm, nav) }
                composable(Screen.Teacher.route) { TeacherScreen(vm, nav) }
                composable(Screen.Training.route) { TrainingScreen(vm, nav) }
                composable(Screen.Specialization.route) { SpecializationScreen(vm, nav) }
                composable(Screen.Evaluation.route) { EvaluationScreen(vm, nav) }
                composable(Screen.Evolution.route) { EvolutionScreen(vm, nav) }
                composable(Screen.Trading.route) { TradingChartScreen(vm, nav) }
                composable(Screen.Backtest.route) { BacktestScreen(vm, nav) }
                composable(Screen.Portfolio.route) { PortfolioScreen(vm, nav) }
                composable(Screen.Settings.route) { SettingsScreen(vm, nav) }
                composable(Screen.Diagnostics.route) { DiagnosticsScreen(vm, nav) }
            }
        }
    }
}
