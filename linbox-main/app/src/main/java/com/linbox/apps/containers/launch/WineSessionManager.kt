package com.linbox.apps.containers.launch

import com.linbox.apps.containers.launcher.SessionLogSink
import com.linbox.apps.containers.launcher.WineSession
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 会话管理器（v8 重制，自旧 RootfsLauncher 的会话簿记演化）。
 *
 * 职责边界：**只管簿记**（会话表 / 世代令牌 / 日志环形 / 前缀构建流 /
 * 会话日志文件落盘），不碰启动链语义 —— 链路本身在 [LaunchPipeline]。
 *
 * 世代令牌：同容器并发提交时最新令牌胜出，旧链在 exec 前自检令牌失配
 * 即放弃 —— 替代旧版"同名旧会话先回收"语义。
 */
object WineSessionManager {

    /** 允许的最大并发会话数（超龄会话先回收）。 */
    private const val MAX_SESSIONS = 8

    /** 真实会话表：容器名（或 "__install__"）→ 会话。 */
    private val sessions = LinkedHashMap<String, WineSession>()

    /**
     * 启动链进行中的容器 → 世代令牌（同容器并发提交时最新令牌胜出）。
     */
    private val pendingLaunches = ConcurrentHashMap<String, Long>()

    /**
     * UI 会话视图：真实会话 + 启动中的容器（后者值为 null 占位，
     * containsKey 语义成立）。
     */
    val activeSessions: Map<String, WineSession?>
        get() = synchronized(sessions) {
            val view = LinkedHashMap<String, WineSession?>(sessions)
            for (k in pendingLaunches.keys) view.putIfAbsent(k, null)
            view
        }

    /** 每容器最近一次启动的日志（简易环形，UI 查看）。 */
    val lastLogs = LinkedHashMap<String, StringBuilder>()

    /** 前缀构建进行中的容器名（null = 无）；UI 据此自动弹出前缀日志窗口。 */
    private val _prefixBuildFlow = MutableStateFlow<String?>(null)
    val prefixBuildFlow: StateFlow<String?> get() = _prefixBuildFlow

    /**
     * v8.5.2：前缀构建完成事件（用户："构建前缀完成后应该提示完成"）。
     *
     * UI 在 prefixBuildFlow → null 后据此展示"构建完成 ✓"卡片
     * （成功/失败两个分支），带时间戳供新鲜度判定；新构建开始时
     * （markPrefixBuilding）自动作废旧完成事件。
     */
    data class PrefixBuildDone(
        val container: String,
        val ok: Boolean,
        val at: Long = System.currentTimeMillis(),
        /** 成功时是否已启动 /opt/apps/tfm.exe（未找到/失败则 false）。 */
        val tfmLaunched: Boolean = false
    )

    private val _prefixBuildDone = MutableStateFlow<PrefixBuildDone?>(null)
    val prefixBuildDone: StateFlow<PrefixBuildDone?> get() = _prefixBuildDone

    /** 前缀构建专用日志通道（容器名 → 累积文本，与主会话日志分离）。 */
    private val prefixLogLock = Any()
    private val prefixLogs = LinkedHashMap<String, StringBuilder>()

    /** 登记启动令牌（并发提交时最新者胜）。 */
    fun submitToken(key: String): Long {
        val token = System.nanoTime()
        pendingLaunches[key] = token
        return token
    }

    /** 令牌仍然有效（未被"停止"或更新的启动请求取代）。 */
    fun tokenValid(key: String, token: Long): Boolean = pendingLaunches[key] == token

    /** 撤销令牌（会话结束 / 停止容器）。 */
    fun clearToken(key: String) {
        pendingLaunches.remove(key)
    }

    /** 令牌存在（启动链进行中）。 */
    fun hasPending(key: String): Boolean = pendingLaunches.containsKey(key)

    // ------------------------------------------------------------------
    // 前缀构建流（UI 自动弹窗 + 专用日志通道）
    // ------------------------------------------------------------------

    fun prefixLogLine(key: String, line: String) {
        synchronized(prefixLogLock) {
            prefixLogs.getOrPut(key) { StringBuilder() }.append(line).append('\n')
        }
    }

    fun prefixLogOf(key: String): String = synchronized(prefixLogLock) {
        prefixLogs[key]?.toString() ?: ""
    }

    fun clearPrefixLog(key: String) = synchronized(prefixLogLock) { prefixLogs.remove(key) }

    fun markPrefixBuilding(key: String?) {
        _prefixBuildFlow.value = key
        // 新构建开始：作废同容器的旧完成事件（防上一轮"完成 ✓"残留）
        if (key != null) _prefixBuildDone.value?.let {
            if (it.container == key) _prefixBuildDone.value = null
        }
    }

    /** 仅当当前前缀构建流属于 key 时清除（并发启动防误清）。 */
    fun clearPrefixBuildingIf(key: String) {
        if (_prefixBuildFlow.value == key) _prefixBuildFlow.value = null
    }

    /** v8.5.2：登记前缀构建完成事件（成功/失败 + tfm.exe 启动结果）。 */
    fun markPrefixDone(key: String, ok: Boolean, tfmLaunched: Boolean = false) {
        _prefixBuildDone.value = PrefixBuildDone(key, ok, System.currentTimeMillis(), tfmLaunched)
    }

    /** v8.5.2：清除前缀构建完成事件（UI 自动消失回调 / 新一轮构建）。 */
    fun clearPrefixDoneIf(key: String) {
        if (_prefixBuildDone.value?.container == key) _prefixBuildDone.value = null
    }

    // ------------------------------------------------------------------
    // 会话登记
    // ------------------------------------------------------------------

    fun registerSession(key: String, session: WineSession) {
        synchronized(sessions) {
            sessions.remove(key)?.finishIfRunning()
            sessions[key] = session
            trimSessionsLocked()
        }
    }

    fun unregisterSession(key: String) {
        val removed = synchronized(sessions) { sessions.remove(key) }
        removed?.sink?.close()
    }

    /** 摘除会话并停止其进程（stopContainer 语义）。 */
    fun stopSession(key: String) {
        val removed = synchronized(sessions) { sessions.remove(key) }
        removed?.let {
            it.stopAndWait()
            it.sink.close()
        }
    }

    fun hasRunningSession(key: String): Boolean =
        synchronized(sessions) { sessions.containsKey(key) }

    private fun trimSessionsLocked() {
        while (sessions.size > MAX_SESSIONS) {
            val eldest = sessions.entries.firstOrNull() ?: break
            eldest.value.finishIfRunning()
            sessions.remove(eldest.key)
            eldest.value.sink.close()
        }
    }

    internal fun onSessionExit(key: String, code: Int, sink: SessionLogSink) {
        sink.log(
            "\n[进程退出码: $code] 会话结束 " +
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\n"
        )
        unregisterSession(key)
    }

    /** 会话日志文件落位（Download/LinBox 优先，容器 logs 兜底）。 */
    fun newSessionLog(containerName: String): File? {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val safe = containerName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(40).ifEmpty { "default" }
        for (dir in listOf(
            File("/storage/emulated/0/Download/LinBox"),
            File("${com.linbox.apps.containers.ContainerManager.CONTAINERS_ROOT}/logs")
        )) {
            try {
                if (!dir.isDirectory) dir.mkdirs()
                if (!dir.isDirectory || !dir.canWrite()) continue
                val f = File(dir, "wine-$safe-$stamp.log")
                if (!f.createNewFile() && !f.isFile) continue
                return f
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** 启动链线程池：cached + daemon（链内含 X11 就绪等待 / wineserver 收尾 / 前缀供给 —— 绝不能占主线程）。 */
    val LAUNCH_EXECUTOR: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "linbox-launcher").apply { isDaemon = true }
    }
}
