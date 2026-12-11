package app.clouddrop.android.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import app.clouddrop.android.ui.AnimatedButton as Button
import androidx.compose.material3.MaterialTheme
import app.clouddrop.android.ui.AnimatedOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import app.clouddrop.android.ui.AnimatedTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.AppSettings
import app.clouddrop.android.data.Stats
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.MetricTile
import app.clouddrop.android.ui.PageHeading
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SettingsViewModel : ViewModel() {

    data class State(
        val baseUrl: String = "",
        val loggedIn: Boolean = false,
        val busy: Boolean = false,
        val parallel: Int = 3,
        val stats: Stats? = null,
        val version: String = "",
        val message: String? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        reload()
        refreshStats()
    }

    fun reload() {
        _state.update {
            it.copy(
                baseUrl = AppGraph.settings.serverBaseUrl,
                parallel = AppGraph.settings.parallelParts,
            )
        }
    }

    fun saveBaseUrl(url: String) {
        AppGraph.settings.serverBaseUrl = AppSettings.normalize(url)
        AppGraph.api.refreshBaseUrl()
        reload()
        _state.update { it.copy(message = "服务器地址已保存") }
        refreshStats()
    }

    fun setParallel(n: Int) {
        AppGraph.settings.parallelParts = n
        reload()
    }

    fun login(password: String) {
        if (password.isBlank()) {
            _state.update { it.copy(error = "请输入管理员密码") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                AppGraph.api.refreshBaseUrl()
                AppGraph.api.login(password)
                _state.update { it.copy(busy = false, loggedIn = true, message = "登录成功") }
                refreshStats()
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message ?: "登录失败") }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            AppGraph.api.logout()
            _state.update { it.copy(busy = false, loggedIn = false, stats = null, message = "已退出登录") }
        }
    }

    fun refreshStats() {
        viewModelScope.launch {
            try {
                AppGraph.api.refreshBaseUrl()
                val loggedIn = withContext(Dispatchers.IO) { AppGraph.loggedIn }
                val health = AppGraph.api.health()
                val stats = if (loggedIn) runCatching { AppGraph.api.stats() }.getOrNull() else null
                _state.update { it.copy(loggedIn = loggedIn, stats = stats, version = health.version) }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "无法连接服务器") }
            }
        }
    }

    fun clearMessages() = _state.update { it.copy(message = null, error = null) }
}

@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val state by vm.state.collectAsState()
    var urlInput by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val scheme = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(state.baseUrl) {
        if (urlInput.isEmpty()) urlInput = state.baseUrl
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .padding(bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeading(
            title = "设置",
            subtitle = "连接、账号与传输偏好",
            eyebrow = "PREFERENCES",
        )

        SectionCard {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("连接状态", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (state.loggedIn) "已连接管理员账号" else "尚未登录管理员账号",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                StatusChip(
                    if (state.loggedIn) "已登录" else "未登录",
                    if (state.loggedIn) Tone.Good else Tone.Warn,
                )
            }
            if (state.stats != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricTile(
                        label = "已用空间",
                        value = formatBytes(state.stats!!.usedBytes),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "云端文件",
                        value = state.stats!!.readyFiles.toString(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        SectionCard(title = "服务器地址") {
            Text(
                "填写 CloudDrop Worker 的服务地址。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Worker 地址") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(
                    onClick = { vm.saveBaseUrl(urlInput) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("保存地址") }
                OutlinedButton(
                    onClick = { vm.refreshStats() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("测试连接") }
            }
            Text(
                "例：https://clouddrop-api.你的子域.workers.dev",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "管理员账号") {
            Text(
                if (state.loggedIn) {
                    "会话凭据已加密保存在本机。"
                } else {
                    "登录后可查看存储用量和管理云端文件。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (!state.loggedIn) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("管理员密码") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        vm.login(password)
                        password = ""
                    },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(if (state.busy) "正在登录…" else "登录")
                }
            } else {
                OutlinedButton(
                    onClick = { vm.logout() },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(if (state.busy) "正在退出…" else "退出登录")
                }
            }
        }

        SectionCard(title = "传输偏好") {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("并发分片数", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "当前设置：${state.parallel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                StatusChip("${state.parallel} 路并发", Tone.Neutral)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                listOf(1, 2, 3, 4, 5).forEach { n ->
                    OutlinedButton(
                        onClick = { vm.setParallel(n) },
                        shape = RoundedCornerShape(13.dp),
                    ) {
                        Text(if (n == state.parallel) "✓ $n" else "$n")
                    }
                }
            }
            Text(
                "Wi-Fi 下通常可使用 3 路；蜂窝网络可适当降低。分片大小由文件体积自动决定。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "存储用量") {
            val stats = state.stats
            if (stats == null) {
                Text(
                    if (state.loggedIn) "正在读取存储统计…" else "登录后可查看存储统计。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                MetaRow("已使用", formatBytes(stats.usedBytes))
                MetaRow("空间上限", formatBytes(stats.limitBytes))
                MetaRow("文件数量", stats.readyFiles.toString())
                MetaRow("今日存储写操作", stats.r2ClassA.toString())
                if (stats.r2Alert) {
                    Text(
                        "应用侧存储写操作计数偏高，请到 Backblaze 控制台核对实际用量与费用。",
                        color = scheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        state.message?.let { message ->
            SectionCard {
                Text(message, color = scheme.primary, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { vm.clearMessages() }) { Text("关闭") }
            }
        }
        state.error?.let { error ->
            SectionCard {
                Text(error, color = scheme.error, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { vm.clearMessages() }) { Text("关闭") }
            }
        }

        SectionCard(title = "关于 CloudDrop") {
            MetaRow("应用版本", "1.0.8")
            if (state.version.isNotBlank()) MetaRow("服务端版本", state.version)
            MetaRow("包名", "app.clouddrop.android")
            Text(
                "CloudDrop 使用 Workers、D1、Backblaze B2 与 Pages 提供文件中转服务。各服务有免费额度，超出额度可能收费；应用侧额度保护不等于云服务账户账单硬上限。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "开源许可") {
            Text(
                "本应用包含基于 KernelSU FloatingBottomBar 移植并修改的导航组件，整合版本按 GNU GPL-3.0 授权。软件不提供任何担保；你可以依照 GPL-3.0 条款复制、分发和修改。原 CloudDrop 代码的 MIT 许可文本保留在源码仓库的 LICENSE-MIT 文件中。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = {
                    uriHandler.openUri("https://github.com/giangnam728828-rgb/clouddrop/blob/prototype/liquid-glass-navigation/LICENSE")
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) { Text("查看 GPL-3.0 许可证") }
            TextButton(
                onClick = {
                    uriHandler.openUri("https://github.com/giangnam728828-rgb/clouddrop/blob/prototype/liquid-glass-navigation/THIRD_PARTY_NOTICES.md")
                },
            ) { Text("查看第三方组件与来源") }
        }
    }
}
