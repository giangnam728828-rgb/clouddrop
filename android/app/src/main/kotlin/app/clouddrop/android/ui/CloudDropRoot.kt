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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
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
import app.clouddrop.android.data.AppGraph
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
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch

private val NAV_ITEMS = listOf(
    GlassNavItem("home", "首页", Icons.Outlined.Home),
    GlassNavItem("files", "文件", Icons.Outlined.FolderOpen),
    GlassNavItem("tasks", "任务", Icons.Outlined.TaskAlt),
    GlassNavItem("settings", "设置", Icons.Outlined.Settings),
)

@Composable
fun CloudDropRoot() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val backdrop = rememberLayerBackdrop()

    val homeVm: HomeViewModel = viewModel()
    val uploadVm: UploadViewModel = viewModel()
    val filesVm: FilesViewModel = viewModel()
    val tasksVm: TasksViewModel = viewModel()
    val settingsVm: SettingsViewModel = viewModel()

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

    LaunchedEffect(Unit) {
        uploadVm.started.collect { count ->
            toast("已创建 $count 个上传任务")
            nav.navigate("tasks") { launchSingleTop = true }
            homeVm.refresh()
            tasksVm.refresh()
        }
    }

    // Upload completion creates the cloud file record asynchronously; refresh both
    // visible summaries and the file list as soon as the engine reports its file ID.
    LaunchedEffect(Unit) {
        AppGraph.engine.changes.collect { taskId ->
            val task = AppGraph.db.getTask(taskId)
            if (task?.fileId != null) {
                filesVm.refresh()
                homeVm.refresh()
            }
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
                    enterTransition = {
                        fadeIn(spring(dampingRatio = 0.92f, stiffness = 420f)) +
                            scaleIn(
                                initialScale = 0.985f,
                                animationSpec = spring(dampingRatio = 0.90f, stiffness = 430f),
                            ) +
                            slideInHorizontally(
                                animationSpec = spring(dampingRatio = 0.92f, stiffness = 430f),
                                initialOffsetX = { fullWidth -> fullWidth / 34 },
                            )
                    },
                    exitTransition = {
                        fadeOut(tween(durationMillis = 115)) +
                            scaleOut(
                                targetScale = 0.992f,
                                animationSpec = tween(durationMillis = 150),
                            ) +
                            slideOutHorizontally(
                                animationSpec = tween(durationMillis = 155),
                                targetOffsetX = { fullWidth -> -fullWidth / 42 },
                            )
                    },
                    popEnterTransition = {
                        fadeIn(spring(dampingRatio = 0.92f, stiffness = 420f)) +
                            scaleIn(
                                initialScale = 0.985f,
                                animationSpec = spring(dampingRatio = 0.90f, stiffness = 430f),
                            ) +
                            slideInHorizontally(
                                animationSpec = spring(dampingRatio = 0.92f, stiffness = 430f),
                                initialOffsetX = { fullWidth -> -fullWidth / 34 },
                            )
                    },
                    popExitTransition = {
                        fadeOut(tween(durationMillis = 115)) +
                            scaleOut(
                                targetScale = 0.992f,
                                animationSpec = tween(durationMillis = 150),
                            ) +
                            slideOutHorizontally(
                                animationSpec = tween(durationMillis = 155),
                                targetOffsetX = { fullWidth -> fullWidth / 42 },
                            )
                    },
                ) {
                    composable("home") {
                        HomeScreen(
                            vm = homeVm,
                            onGoUpload = { nav.navigate("upload") { launchSingleTop = true } },
                            onGoFiles = { nav.navigate("files") { launchSingleTop = true } },
                            onGoTasks = { nav.navigate("tasks") { launchSingleTop = true } },
                            onGoSettings = { nav.navigate("settings") { launchSingleTop = true } },
                        )
                    }
                    composable("upload") {
                        UploadScreen(
                            vm = uploadVm,
                            onPickFiles = { filePicker.launch(arrayOf("*/*")) },
                            onPickFolder = { folderPicker.launch(null) },
                            onGoTasks = { nav.navigate("tasks") { launchSingleTop = true } },
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("files") {
                        FilesScreen(vm = filesVm, onCopy = { copyLink(it) }, onOpenUrl = { openUrl(it) })
                    }
                    composable("tasks") {
                        TasksScreen(
                            vm = tasksVm,
                            appContext = context,
                            onCopy = { copyLink(it) },
                            onOpen = { openUrl(it) },
                        )
                    }
                    composable("settings") {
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
                        if (currentRoute != route) {
                            nav.navigate(route) {
                                popUpTo(nav.graph.startDestinationId) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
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
