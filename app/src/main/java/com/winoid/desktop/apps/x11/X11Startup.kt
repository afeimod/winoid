package com.winoid.desktop.apps.x11

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winoid.desktop.LinuxStartup
import com.winoid.desktop.LinuxSteps
import com.winoid.desktop.LocalLinuxEnglish
import com.winoid.desktop.displayAccent
import com.winoid.desktop.linuxMotion
import com.winoid.desktop.linuxSurface
import com.winoid.desktop.linuxText
import com.winoid.desktop.terminalAccent
import com.winoid.desktop.apps.terminal.TerminalHost
import com.winoid.desktop.apps.terminal.termux.LinBoxShellBridge
import com.winoid.desktop.apps.terminal.termux.TermuxBootstrapInstaller
import com.winoid.desktop.apps.terminal.termux.TermuxBootstrapInstaller.InstallState
import com.winoid.desktop.apps.terminal.termux.TermuxEnvironment
import com.winoid.desktop.apps.x11.integration.X11Integration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.TimeUnit

/** Run the installed launcher separately from any interactive terminal session. */
internal object X11Startup {
    const val DISPLAY = ":13"
    const val START_COMMAND = "winoid-x11 " + DISPLAY
    const val DOCTOR_COMMAND = "winoid-x11 doctor"
    private const val LOG_COMMAND = "cat \"\$TMPDIR/winoid-x11-start.log\""

    enum class Phase(val status: String, val step: Int) {
        Idle("disconnected", -1), Preparing("preparing", 0), Starting("starting", 1), Connecting("connecting", 2)
    }

    data class Failure(val zh: String, val en: String, val detail: String? = null, val showLog: Boolean = false) {
        fun title(english: Boolean) = if (english) en else zh
        fun message(english: Boolean) = listOfNotNull(title(english), detail).joinToString("\n")
        val logCommand get() = LOG_COMMAND.takeIf { showLog }
    }

    private class StartupException(val failure: Failure) : Exception(failure.en)

    var phase by mutableStateOf(Phase.Idle)
        private set
    var failure by mutableStateOf<Failure?>(null)
        private set
    private var task: Job? = null
    val busy get() = phase != Phase.Idle

    fun start(context: Context) {
        if (busy || X11Integration.connected) return
        val app = context.applicationContext
        failure = null
        phase = Phase.Preparing
        task = X11Integration.scope.launch {
            try {
                if (!X11WindowController.isSessionAlive()) {
                    withContext(Dispatchers.IO) {
                        TermuxBootstrapInstaller.installIfNeeded(app, { LinBoxShellBridge.start(app) }, {})
                    }
                    val state = TermuxBootstrapInstaller.state.first { it is InstallState.Installed || it is InstallState.Failed }
                    if (state is InstallState.Failed) throw StartupException(Failure(
                        "Linux 环境准备失败", "Could not prepare the Linux environment", state.message))
                    if (!X11WindowController.isSessionAlive() && !X11Integration.connected) {
                        phase = Phase.Starting
                        runInterruptible(Dispatchers.IO) { runLauncher(app) }
                    }
                }
                if (!X11Integration.connected && !X11Integration.captureOnly) {
                    phase = Phase.Connecting
                    X11ResolutionLink.currentView()?.let(X11WindowController::connectLorieView)
                    if (withTimeoutOrNull(12000) {
                        while (!X11Integration.connected) delay(150)
                    } == null) throw StartupException(Failure(
                        "连接 X 服务超时，请在终端检查组件。", "The X server did not connect in time. Check the components in Terminal."))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StartupException) {
                if (!X11Integration.connected) failure = e.failure
            } catch (e: Exception) {
                if (!X11Integration.connected) failure = Failure("无法启动 X 服务", "Could not start the X server", e.message)
            } finally {
                phase = Phase.Idle
            }
        }
    }

    fun reset() {
        task?.cancel()
        failure = null
    }

    private fun runLauncher(app: Context) {
        val bin = TermuxEnvironment.binDir(app)
        val env = TermuxEnvironment.buildEnvironment(app, false)
        val log = File(TermuxEnvironment.tmpDir(app).apply { mkdirs() }, "winoid-x11-start.log")
        val process = ProcessBuilder(File(bin, "sh").path, File(bin, "winoid-x11").path, DISPLAY).apply {
            directory(TermuxEnvironment.homeDir(app))
            env.forEach { environment()[it.substringBefore('=')] = it.substringAfter('=') }
            redirectErrorStream(true)
            redirectOutput(log)
        }.start()
        try {
            process.outputStream.close()
            if (!process.waitFor(30, TimeUnit.SECONDS)) throw StartupException(Failure(
                "X 服务启动超时", "The X server launcher timed out", showLog = true))
            val code = process.exitValue()
            if (code != 0) throw StartupException(Failure(
                "启动脚本退出（状态码 $code）", "The launcher exited with status $code", showLog = true))
        } finally {
            if (process.isAlive) process.destroy()
        }
    }
}

@Composable
internal fun X11WaitingPanel(state: X11WindowController.State) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val install by TermuxBootstrapInstaller.state.collectAsState()
    val installing = install as? InstallState.Installing
    val busy = X11Startup.busy
    val found = state != X11WindowController.State.Connected && X11WindowController.isSessionAlive()
    val failure = X11Startup.failure
    var copied by remember { mutableStateOf<String?>(null) }
    var copyCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(copyCount) { if (copied != null) { delay(1800); copied = null } }
    val motion = linuxMotion()
    val phase = if (!busy && found && failure == null) X11Startup.Phase.Connecting else X11Startup.phase
    val english = LocalLinuxEnglish.current
    val title = when {
        failure != null -> linuxText("未能连接 X11", "Could not connect to X11")
        phase == X11Startup.Phase.Preparing -> linuxText("正在准备 Linux 环境", "Preparing Linux")
        phase == X11Startup.Phase.Connecting -> linuxText("正在连接 X 服务", "Connecting to the X server")
        phase == X11Startup.Phase.Starting -> linuxText("正在启动 X 服务", "Starting the X server")
        else -> linuxText("启动 X11 显示", "Start X11 Display")
    }
    val detail = failure?.message(english) ?: when {
        phase == X11Startup.Phase.Preparing -> if (installing == null) linuxText("正在检查本地组件。", "Checking local components.")
            else if (english) "Installing local Linux components." else installing.message
        phase == X11Startup.Phase.Starting -> linuxText("正在启动显示 :13，并检查可用的桌面环境。", "Starting display :13 and checking for a desktop environment.")
        phase == X11Startup.Phase.Connecting -> linuxText("连接成功后将自动显示画面，无需重复启动。", "The display will open automatically once connected.")
        else -> linuxText("默认显示号 :13。若已安装桌面环境，启动时会自动尝试打开。", "Display :13 is used by default. An installed desktop environment will launch automatically when available.")
    }
    val steps = LinuxSteps(listOf(linuxText("准备环境", "Prepare"), linuxText("启动服务", "Launch"),
        linuxText("连接显示", "Connect")), phase.step)
    LinuxStartup(title, detail, x11 = true, busy = busy || (found && failure == null), failed = failure != null, steps = steps,
        progress = if (phase == X11Startup.Phase.Preparing) installing?.progress else null) {
        if (!busy) {
            Button(onClick = { X11Startup.start(context) }, colors = ButtonDefaults.buttonColors(
                containerColor = displayAccent, contentColor = linuxSurface)) {
                Text(when {
                    found -> linuxText("重新连接", "Reconnect")
                    failure != null -> linuxText("重试启动", "Try again")
                    else -> linuxText("启动 X 服务", "Start X server")
                })
            }
        }
        for (command in listOfNotNull(X11Startup.START_COMMAND, X11Startup.DOCTOR_COMMAND, failure?.logCommand)) {
            val copy = linuxText("复制命令", "Copy command")
            val copiedLabel = linuxText("已复制", "Copied")
            val shape = RoundedCornerShape(8.dp)
            val highlight by animateColorAsState(if (copied == command) Color(0xFF194845) else Color(0x66040B18),
                tween(if (motion) 150 else 0), label = "command copied")
            Row(Modifier.fillMaxWidth().clip(shape).background(highlight)
                .clickable(onClickLabel = copy) {
                    clipboard.setText(AnnotatedString(command))
                    copied = command
                    copyCount++
                }.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(command, Modifier.weight(1f).padding(end = 6.dp), fontFamily = FontFamily.Monospace, color = Color.White, fontSize = 12.sp)
                Text(if (copied == command) copiedLabel else linuxText("复制", "Copy"),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (copied == command) terminalAccent else displayAccent, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { TerminalHost.onDesktopCommand?.invoke("start", "terminal") }, modifier = Modifier.weight(1f)) {
                Text(linuxText("打开终端", "Open Terminal"), color = displayAccent)
            }
            TextButton(onClick = { X11Desktop.open(context) }, modifier = Modifier.weight(1f), enabled = !busy) {
                Text(linuxText("兼容全屏模式", "Compatibility mode"), color = displayAccent.copy(if (busy) .5f else 1f))
            }
        }
    }
}
