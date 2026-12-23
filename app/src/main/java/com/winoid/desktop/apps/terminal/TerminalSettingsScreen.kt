package com.winoid.desktop.apps.terminal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.linbox.LinBoxApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** All terminal-specific Linbox preferences, available without the Linbox settings app. */
@Composable
fun TerminalSettingsScreen(onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val settings = LinBoxApp.get().settingsStore
    val scope = rememberCoroutineScope()
    val color by settings.terminalBgColor.collectAsState(initial = "default")
    val image by settings.terminalBgImage.collectAsState(initial = false)
    val transparency by settings.terminalBgTransparency.collectAsState(initial = 0f)
    val language by settings.language.collectAsState(initial = "zh-CN")
    val cpuAwake by settings.devKeepCpuAwake.collectAsState(initial = false)
    var message by remember { mutableStateOf("") }
    var customColor by remember(color) { mutableStateOf(if (color == "default") "#0C0C0C" else color) }
    val chooseImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val target = File(context.filesDir, "terminal_bg.jpg")
                    val stage = File(context.filesDir, "terminal_bg.pending")
                    context.contentResolver.openInputStream(uri)?.use { input -> stage.outputStream().use { input.copyTo(it) } }
                        ?: error("Cannot open image")
                    val check = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(stage.absolutePath, check)
                    require(check.outWidth > 0 && check.outHeight > 0) { "Unsupported image" }
                    stage.copyTo(target, overwrite = true)
                    stage.delete()
                }
                settings.setTerminalBgImage(true)
                message = "背景图片已保存"
            } catch (e: Exception) { message = "图片保存失败：${e.message}" }
        }
    }
    val settingsScheme = darkColorScheme(
        primary = Color(0xFFD4B5FF),
        onPrimary = Color(0xFF24123D),
        surface = Color(0xFF151515),
        onSurface = Color(0xFFF4F0FA),
        onSurfaceVariant = Color(0xFFC9C2D2),
        outline = Color(0xFF9B91A8)
    )
    MaterialTheme(colorScheme = settingsScheme) {
        Surface(Modifier.fillMaxSize(), color = Color(0xff151515), contentColor = Color(0xFFF4F0FA)) {
        CompositionLocalProvider(LocalContentColor provides Color(0xFFF4F0FA)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onBack) { Text("返回终端") }
                Text("Winoid 终端设置", style = MaterialTheme.typography.titleLarge)
            }
            Text("背景颜色（图片启用时保留此设置）")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("default" to "默认", "#000000" to "纯黑", "#1E1E1E" to "深灰", "#0D1B2A" to "深蓝", "#0B2011" to "墨绿", "#2A0E0E" to "酒红").forEach { (key, label) ->
                    TextButton(onClick = { scope.launch { settings.setTerminalBgColor(key) } }, modifier = Modifier.weight(1f)) {
                        Text(if (color == key) "✓$label" else label)
                    }
                }
            }
            OutlinedTextField(value = customColor, onValueChange = { customColor = it }, label = { Text("自定义颜色 #RRGGBB") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                runCatching { android.graphics.Color.parseColor(customColor) }.onSuccess {
                    scope.launch { settings.setTerminalBgColor(customColor) }
                }.onFailure { message = "请输入有效颜色" }
            }) { Text("应用颜色") }
            Text(if (image) "自定义背景：已启用，图片和快捷键栏使用统一背景" else "自定义背景：未启用")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { chooseImage.launch("image/*") }) { Text("选择图片…") }
                OutlinedButton(onClick = { scope.launch {
                    settings.setTerminalBgImage(false)
                    withContext(Dispatchers.IO) { File(context.filesDir, "terminal_bg.jpg").delete() }
                } }) { Text("恢复纯色背景") }
            }
            var slider by remember(transparency) { mutableFloatStateOf(transparency) }
            Text("背景透明度 ${(slider * 100).toInt()}%（文字保持清晰）")
            Slider(value = slider, onValueChange = { slider = it }, onValueChangeFinished = {
                scope.launch { settings.setTerminalBgTransparency(slider) }
            }, valueRange = 0f..1f)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("后台 CPU 保持唤醒", modifier = Modifier.weight(1f))
                Switch(checked = cpuAwake, onCheckedChange = { enabled -> scope.launch {
                    settings.setDevKeepCpuAwake(enabled)
                    TerminalKeepAliveService.setCpuAwake(context, enabled)
                } })
            }
            Text("显示语言")
            Row {
                TextButton(onClick = { scope.launch { settings.setLanguage("zh-CN") } }) { Text(if (language == "zh-CN") "✓简体中文" else "简体中文") }
                TextButton(onClick = { scope.launch { settings.setLanguage("en-US") } }) { Text(if (language == "en-US") "✓English" else "English") }
            }
            Text("字号可通过终端菜单的 A− / A+ 或双指缩放调整。Ctrl / Alt 点击为单次粘滞，长按锁定。")
            Text("会话离开窗口后继续运行；新建会话会终止原 shell。")
            if (message.isNotEmpty()) Text(message, color = Color(0xFFFFB4AB))
        }
        }
        }
    }
}
