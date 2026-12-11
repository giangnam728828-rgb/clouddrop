package app.clouddrop.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.launch

private data class NavItem(val route: String, val label: String, val icon: ImageVector)

private val NAV_ITEMS = listOf(
    NavItem("home", "首页", Icons.Filled.Home),
    NavItem("upload", "上传", Icons.Filled.Add),
    NavItem("files", "文件", Icons.Filled.List),
    NavItem("tasks", "任务", Icons.Filled.Refresh),
    NavItem("settings", "设置", Icons.Filled.Settings),
)

@Composable
fun CloudDropRoot() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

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

    // 上传任务在后台创建云端文件记录后，主动同步文件页；避免首次进入时请求过早而漏掉新文件。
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

    // 导航层统一监听当前目标；每次进入文件 tab 都主动拉取最新云端列表。
    LaunchedEffect(currentRoute) {
        if (currentRoute == "files") filesVm.refresh()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                NAV_ITEMS.forEach { item ->
                    NavigationBarItem(
                        selected = currentRoute == item.route,
                        onClick = {
                            if (currentRoute != item.route) {
                                nav.navigate(item.route) {
                                    // Bottom tabs are top-level destinations. Avoid restoring
                                    // stale saved UI state from a previously selected tab.
                                    popUpTo(nav.graph.startDestinationId) {
                                        saveState = false
                                    }
                                    launchSingleTop = true
                                    restoreState = false
                                }
                            }
                        },
                        icon = { Icon(item.icon, contentDescription = item.label) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "home",
            modifier = Modifier.padding(padding),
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
