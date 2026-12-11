package app.clouddrop.android.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.AppSettings
import app.clouddrop.android.data.Stats
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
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
                loggedIn = AppGraph.loggedIn,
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
                val health = AppGraph.api.health()
                val stats = if (AppGraph.loggedIn) runCatching { AppGraph.api.stats() }.getOrNull() else null
                _state.update { it.copy(stats = stats, version = health.version) }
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

    LaunchedEffect(state.baseUrl) {
        if (urlInput.isEmpty()) urlInput = state.baseUrl
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(bottom = 118.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        SectionCard(title = "服务器") {
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Worker 地址") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { vm.saveBaseUrl(urlInput) }, modifier = Modifier.weight(1f)) { Text("保存地址") }
                OutlinedButton(onClick = { vm.refreshStats() }, modifier = Modifier.weight(1f)) { Text("测试连接") }
            }
            Text(
                "例：https://clouddrop-api.你的子域.workers.dev",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "管理员账号") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                StatusChip(if (state.loggedIn) "已登录" else "未登录", if (state.loggedIn) Tone.Good else Tone.Warn)
                Text(
                    if (state.loggedIn) "会话凭据由 Android Keystore 加密保存在本机" else "只有一个管理员账号，密码由部署者设置",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!state.loggedIn) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("管理员密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = {
                    vm.login(password)
                    password = ""
                }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.busy) "登录中…" else "登录")
                }
            } else {
                OutlinedButton(onClick = { vm.logout() }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("退出登录（清除本机会话）")
                }
            }
        }

        SectionCard(title = "上传参数") {
            Text("并发分片数：${state.parallel}", fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                listOf(1, 2, 3, 4, 5).forEach { n ->
                    OutlinedButton(onClick = { vm.setParallel(n) }) {
                        Text(if (n == state.parallel) "● $n" else "$n")
                    }
                }
            }
            Text(
                "Wi-Fi 下 3 个并发通常最快；蜂窝网络建议 2。分片大小由文件大小自动决定（默认 64MiB，片数超过 10000 自动加大）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "存储额度") {
            val stats = state.stats
            if (stats == null) {
                Text(
                    if (state.loggedIn) "加载中…" else "登录后可查看",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                MetaRow("已用", formatBytes(stats.usedBytes))
                MetaRow("上限", formatBytes(stats.limitBytes))
                MetaRow("文件数", "${stats.readyFiles}")
                MetaRow("对象存储写操作（今日）", "${stats.r2ClassA}")
                if (stats.r2Alert) {
                    Text("应用侧存储写操作计数偏高，请到 Backblaze 控制台核对实际用量与费用", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        state.message?.let {
            SectionCard {
                Text(it, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = { vm.clearMessages() }) { Text("知道了") }
            }
        }
        state.error?.let {
            SectionCard {
                Text(it, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { vm.clearMessages() }) { Text("关闭") }
            }
        }

        SectionCard(title = "关于") {
            MetaRow("应用", "CloudDrop")
            MetaRow("版本", "1.0.7" + if (state.version.isBlank()) "" else "（服务端 ${state.version}）")
            MetaRow("包名", "app.clouddrop.android")
            Text(
                "CloudDrop 使用 Workers + D1 + Backblaze B2 + Pages；各服务有免费额度，超出额度可能收费。" +
                    "应用级额度保护不等于 Cloudflare 账户账单硬上限，请自行留意控制台用量。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
