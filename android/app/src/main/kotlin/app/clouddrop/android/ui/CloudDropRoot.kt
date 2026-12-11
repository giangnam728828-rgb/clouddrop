package app.clouddrop.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home as HomeFilled
import androidx.compose.material.icons.filled.Settings as SettingsFilled
import androidx.compose.material.icons.filled.TaskAlt as TaskAltFilled
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.clouddrop.android.ui.files.FilesScreen
import app.clouddrop.android.ui.files.FilesViewModel
import app.clouddrop.android.ui.home.HomeScreen
import app.clouddrop.android.ui.home.HomeViewModel
import app.clouddrop.android.ui.settings.SettingsScreen
import app.clouddrop.android.ui.settings.SettingsViewModel
import app.clouddrop.android.ui.tasks.TasksScreen
import app.clouddrop.android.ui.tasks.TasksViewModel
import app.clouddrop.android.ui.upload.UploadScreen
import app.clouddrop.android.ui.upload.UploadViewModel
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import kotlinx.coroutines.launch

private val NAV_ITEMS = listOf(
    GlassNavItem("home", "首页", Icons.Outlined.Home, Icons.Filled.HomeFilled),
    GlassNavItem("files", "文件", Icons.Outlined.FolderOpen, Icons.Filled.Folder),
    GlassNavItem("tasks", "任务", Icons.Outlined.TaskAlt, Icons.Filled.TaskAltFilled),
    GlassNavItem("settings", "设置", Icons.Outlined.Settings, Icons.Filled.SettingsFilled),
)

@Composable
fun CloudDropRoot() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val backdrop = rememberLayerBackdrop()
    // Upload selection callbacks are hosted at the activity root; keep this lightweight VM here.
    val uploadVm: UploadViewModel = viewModel()

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) uploadVm.addDocuments(uris)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) uploadVm.addTree(uri)
    }

    fun toast(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    fun copyLink(url: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("CloudDrop 分享链接", url))
        toast("分享链接已复制")
    }

    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast("没有可打开该链接的应用")
        }
    }

    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: "home"
    val showBottomBar = currentRoute != "upload"

    // Lumen's source/surface layout: the entire screen (including scrollable content)
    // is captured first; the dock is a sibling surface drawn over it, not Scaffold's
    // reserved bottom slot. This lets content visibly pass behind the glass.
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop),
        ) {
            GlassPageBackground {
                NavHost(
                    navController = nav,
                    startDestination = "home",
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                    // Cross-fading two complete page trees forces extra compositing
                    // while the live backdrop is sampled. Keep swaps immediate; the
                    // dock still provides its own spring selection animation.
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    composable("home") {
                        val homeVm: HomeViewModel = viewModel()
                        HomeScreen(
                            vm = homeVm,
                            onGoUpload = { nav.navigate("upload") { launchSingleTop = true } },
                            onGoFiles = { nav.navigate("files") { launchSingleTop = true } },
                            onGoTasks = { nav.navigate("tasks") { launchSingleTop = true } },
                            onGoSettings = { nav.navigate("settings") { launchSingleTop = true } },
                        )
                    }
                    composable("upload") {
                        LaunchedEffect(uploadVm) {
                            uploadVm.started.collect { count ->
                                toast("已创建 $count 个上传任务")
                                nav.navigate("tasks") { launchSingleTop = true }
                            }
                        }
                        UploadScreen(
                            vm = uploadVm,
                            onPickFiles = { filePicker.launch(arrayOf("*/*")) },
                            onPickFolder = { folderPicker.launch(null) },
                            onGoTasks = { nav.navigate("tasks") { launchSingleTop = true } },
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("files") {
                        val filesVm: FilesViewModel = viewModel()
                        FilesScreen(vm = filesVm, onCopy = { copyLink(it) }, onOpenUrl = { openUrl(it) })
                    }
                    composable("tasks") {
                        val tasksVm: TasksViewModel = viewModel()
                        TasksScreen(
                            vm = tasksVm,
                            appContext = context,
                            onCopy = { copyLink(it) },
                            onOpen = { openUrl(it) },
                        )
                    }
                    composable("settings") {
                        val settingsVm: SettingsViewModel = viewModel()
                        SettingsScreen(vm = settingsVm)
                    }
                }
            }
        }

        if (showBottomBar) {
                GlassBottomNavigation(
                    items = NAV_ITEMS,
                    selectedRoute = currentRoute,
                    backdrop = backdrop,
                    onSelect = { route ->
                        when {
                            route == "home" -> {
                                // The home destination is the permanent root. Pop back to
                                // its existing entry instead of navigating to a saved copy.
                                nav.popBackStack(route = "home", inclusive = false)
                            }
                            currentRoute != route -> {
                                // Main tabs are peers, not a stack of independent copies.
                                // Reset to the home root before opening another tab so
                                // returning to Home always reveals the actual HomeScreen.
                                nav.navigate(route) {
                                    popUpTo("home") {
                                        inclusive = false
                                    }
                                    launchSingleTop = true
                                }
                            }
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (showBottomBar) 98.dp else 16.dp),
        )
    }
}
