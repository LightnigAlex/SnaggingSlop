package com.snaggingslop.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.snaggingslop.app.SnagsApp
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.ui.screens.ExportScreen
import com.snaggingslop.app.ui.screens.HomeScreen
import com.snaggingslop.app.ui.screens.PhotoViewerScreen
import com.snaggingslop.app.ui.screens.RoomsScreen
import com.snaggingslop.app.ui.screens.SettingsScreen
import com.snaggingslop.app.ui.screens.SetupScreen
import com.snaggingslop.app.ui.screens.SnagDetailScreen
import com.snaggingslop.app.ui.screens.SnagEditScreen
import com.snaggingslop.app.ui.screens.SnagListScreen
import com.snaggingslop.app.ui.theme.SnagsTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val repo = (application as SnagsApp).repository
        setContent { SnagsTheme { SnagsRoot(repo) } }
    }

    override fun onStart() {
        super.onStart()
        // Coming back to the app is a good moment to catch up.
        val repo = (application as SnagsApp).repository
        lifecycleScope.launch { repo.sync() }
    }
}

object Routes {
    const val SETUP = "setup"
    const val HOME = "home"
    const val LIST = "snags?room={room}&status={status}"
    const val DETAIL = "snag/{uid}"
    const val EDIT = "edit?uid={uid}&room={room}"
    const val PHOTOS = "photos/{uid}/{index}"
    const val EXPORT = "export"
    const val SETTINGS = "settings"
    const val ROOMS = "rooms"
    const val SERVER = "server"

    fun list(room: Int? = null, status: String? = null) =
        "snags?room=${room ?: -1}&status=${status ?: ""}"
    fun detail(uid: String) = "snag/$uid"
    fun newSnag(room: Int? = null) = "edit?uid=&room=${room ?: -1}"
    fun edit(uid: String) = "edit?uid=$uid&room=-1"
    fun photos(uid: String, index: Int) = "photos/$uid/$index"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector, val target: String = route)

@Composable
fun SnagsRoot(repo: Repository) {
    val server by repo.server.collectAsStateWithLifecycle()
    val local by repo.local.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val nav = rememberNavController()

    CompositionLocalProvider(LocalSnackbar provides snackbar, LocalServerUrl provides (server?.url ?: "")) {
        val tabs = listOf(
            Tab(Routes.HOME, "Rooms", Icons.Default.Home),
            Tab(Routes.LIST, "All snags", Icons.AutoMirrored.Filled.List, Routes.list()),
            Tab(Routes.EXPORT, "Export", SnagIcons.Document),
            Tab(Routes.SETTINGS, "Settings", Icons.Default.Settings),
        )
        val entry by nav.currentBackStackEntryAsState()
        val route = entry?.destination?.route
        // The bottom bar shows on the top-level screens (and the all-snags list, not a room's list).
        val showBar = tabs.any { it.route == route } &&
            !(route == Routes.LIST && (entry?.arguments?.getInt("room") ?: -1) != -1)

        Scaffold(
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (showBar) NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = { nav.switchTab(tab.target) },
                            icon = { Icon(tab.icon, null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = Routes.HOME,
                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            ) {
                composable(Routes.SETUP) {
                    SetupScreen(repo, editing = false, onDone = {
                        nav.navigate(Routes.HOME) { popUpTo(Routes.SETUP) { inclusive = true } }
                    }, onCancel = {})
                }
                composable(Routes.HOME) {
                    if (server == null && !local) {
                        LaunchedEffect(Unit) {
                            nav.navigate(Routes.SETUP) { popUpTo(Routes.HOME) { inclusive = true } }
                        }
                    } else {
                        HomeScreen(repo, nav)
                    }
                }
                composable(
                    Routes.LIST,
                    arguments = listOf(
                        navArgument("room") { type = NavType.IntType; defaultValue = -1 },
                        navArgument("status") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { e ->
                    SnagListScreen(
                        repo, nav,
                        roomId = e.arguments?.getInt("room")?.takeIf { it != -1 },
                        initialStatus = e.arguments?.getString("status").orEmpty(),
                    )
                }
                composable(Routes.DETAIL, arguments = listOf(navArgument("uid") { type = NavType.StringType })) { e ->
                    SnagDetailScreen(repo, nav, e.arguments!!.getString("uid")!!)
                }
                composable(
                    Routes.EDIT,
                    arguments = listOf(
                        navArgument("uid") { type = NavType.StringType; defaultValue = "" },
                        navArgument("room") { type = NavType.IntType; defaultValue = -1 },
                    ),
                ) { e ->
                    SnagEditScreen(
                        repo, nav,
                        uid = e.arguments?.getString("uid")?.takeIf { it.isNotEmpty() },
                        initialRoom = e.arguments?.getInt("room")?.takeIf { it != -1 },
                    )
                }
                composable(
                    Routes.PHOTOS,
                    arguments = listOf(
                        navArgument("uid") { type = NavType.StringType },
                        navArgument("index") { type = NavType.IntType },
                    ),
                ) { e ->
                    PhotoViewerScreen(repo, nav, e.arguments!!.getString("uid")!!, e.arguments!!.getInt("index"))
                }
                composable(Routes.EXPORT) { ExportScreen(repo) }
                composable(Routes.SETTINGS) { SettingsScreen(repo, nav) }
                composable(Routes.ROOMS) { RoomsScreen(repo, nav) }
                composable(Routes.SERVER) {
                    SetupScreen(repo, editing = true, onDone = {
                        nav.navigate(Routes.HOME) { popUpTo(nav.graph.id) { inclusive = true } }
                    }, onCancel = { nav.popBackStack() })
                }
            }
        }
    }
}

/** Bottom-bar navigation: one copy of each tab, state restored when you come back. */
fun NavHostController.switchTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
