package com.winoid.desktop.apps.terminal.termux

import android.content.Context
import android.util.Log
import kotlinx.coroutines.launch
import com.linbox.LinBoxApp
import com.winoid.desktop.apps.terminal.TerminalHost
import com.linbox.core.theme.WindowsVariant
import android.content.Intent
import android.net.Uri
import com.winoid.desktop.BuildConfig
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.IOException

/**
 * LinBox 桌面命令桥：读取 Termux shell 写入 FIFO 的命令并分发到桌面。
 *
 * shell 侧（$PREFIX/etc/profile.d/linbox.sh）：
 *   `_linbox_send "theme win11"` → 写入 $PREFIX/var/linbox.cmd
 * App 侧（本类）：
 *   后台线程循环 open FIFO → 逐行读取 → 主线程分发。
 *
 * FIFO 语义保证：写端（shell 函数用后台子 shell）永不阻塞终端；
 * 读端在所有写端关闭后读到 EOF，重新 open 等待下一位写者，
 * 因此不会丢命令也不会卡 shell。
 */
object LinBoxShellBridge {

    private const val TAG = "LinBoxShellBridge"

    @Volatile private var thread: Thread? = null
    @Volatile private var running = false

    /** 启动命令桥（幂等；bootstrap 安装完成后调用）。 */
    fun start(context: Context) {
        val fifoPath = TermuxEnvironment.commandFifoPath(context)
        if (!File(fifoPath).exists()) {
            Log.w(TAG, "FIFO 不存在，命令桥不启动: $fifoPath")
            return
        }
        if (running) return
        running = true
        thread = Thread({
            readLoop(fifoPath)
        }, "linbox-shell-bridge").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun readLoop(fifoPath: String) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        while (running) {
            try {
                // 阻塞直到有写者打开 FIFO；EOF 后重开
                BufferedReader(FileReader(fifoPath)).use { reader ->
                    while (running) {
                        val line = reader.readLine() ?: break
                        val cmd = line.trim()
                        if (cmd.isEmpty()) continue
                        main.post { dispatch(cmd) }
                    }
                }
            } catch (e: IOException) {
                if (!running) break
                Log.w(TAG, "FIFO 读取异常，1s 后重试: ${e.message}")
                try {
                    Thread.sleep(1000)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 命令分发（主线程）
    // ------------------------------------------------------------------

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    private fun dispatch(raw: String) {
        try {
            val parts = raw.split(" ", limit = 2)
            val command = parts[0].lowercase()
            val args = parts.getOrElse(1) { "" }.trim()
            val desktop = TerminalHost.onDesktopCommand
            if (desktop != null) {
                desktop(command, args)
                return
            }
            when (command) {
                "theme" -> {
                    val variant = when (args.lowercase()) {
                        "win95", "95" -> WindowsVariant.WIN95
                        "xp", "winxp" -> WindowsVariant.WIN_XP
                        "win7", "7" -> WindowsVariant.WIN7
                        "win10", "10" -> WindowsVariant.WIN10
                        "win11", "11" -> WindowsVariant.WIN11
                        else -> null
                    }
                    if (variant != null) scope.launch { LinBoxApp.get().themeManager.setTheme(variant) }
                }
                "open" -> {
                    if (args.isNotEmpty()) {
                        val url = if (args.contains(":") || args.startsWith("/")) args else "https://$args"
                        TerminalHost.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                "winver" -> Log.i(TAG, "Winoid ${BuildConfig.VERSION_NAME}")
                "apps" -> Log.i(TAG, "terminal / x11 / settings / browser")
                else -> Log.w(TAG, "Desktop callback required: $raw")
            }
        } catch (e: Exception) { Log.e(TAG, "Desktop command failed: $raw", e) }
    }
}
