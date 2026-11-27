package top.lizec.phonedock

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.lizec.phonedock.core.LogEntry
import top.lizec.phonedock.runtime.DockRuntime
import top.lizec.phonedock.ui.theme.PhoneDockTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : ComponentActivity() {

    private val runtime by lazy { (application as PhoneDockApp).runtime }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PhoneDockTheme {
                SettingsScreen(runtime = runtime, onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(runtime: DockRuntime, onBack: () -> Unit) {
    var portText by remember { mutableStateOf(runtime.port.toString()) }
    var albumEnabled by remember { mutableStateOf(runtime.albumEnabled) }
    var message by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf(runtime.recentRequests) }
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val portRange = remember { DockRuntime.PORT_RANGE }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(text = "设置", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("返回") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("服务端口")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "接口监听端口，修改后需要重启服务才会生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { input -> portText = input.filter(Char::isDigit).take(5) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        label = { Text("${portRange.first} - ${portRange.last}") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            val value = portText.toIntOrNull()
                            message = if (value == null || value !in portRange) {
                                "端口需在 ${portRange.first}..${portRange.last} 之间"
                            } else {
                                runtime.port = value
                                "端口已保存，重启服务后生效"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("保存端口")
                    }
                }
            }

            SectionTitle("能力")
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(text = "相册", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "关闭后 album 相关接口返回 3003",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = albumEnabled,
                        onCheckedChange = { enabled ->
                            albumEnabled = enabled
                            runtime.albumEnabled = enabled
                            message = if (enabled) "相册能力已开启" else "相册能力已关闭"
                        },
                    )
                }
            }

            SectionTitle("安全")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "当前 Token",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = runtime.status().token,
                            style = MaterialTheme.typography.titleLarge,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Button(
                        onClick = {
                            runtime.resetToken()
                            message = "Token 已重置，立即生效"
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("重置 Token")
                    }
                }
            }

            SectionTitle("请求日志")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "最近请求", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "共 ${entries.size} 条，最多展示 50 条",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { entries = runtime.recentRequests }) { Text("刷新") }
                        TextButton(onClick = {
                            runtime.clearRequests()
                            entries = runtime.recentRequests
                        }) { Text("清空") }
                    }
                    if (entries.isEmpty()) {
                        Text(
                            text = "暂无请求",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        entries.take(50).forEachIndexed { index, entry ->
                            if (index > 0) HorizontalDivider()
                            LogRow(entry = entry, formatter = formatter)
                        }
                    }
                }
            }

            message?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LogRow(entry: LogEntry, formatter: SimpleDateFormat) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "${entry.method}  ${entry.path}",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = "${formatter.format(Date(entry.at))} · HTTP ${entry.httpStatus} · " +
                "code ${entry.code} · ${entry.durationMs}ms",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
