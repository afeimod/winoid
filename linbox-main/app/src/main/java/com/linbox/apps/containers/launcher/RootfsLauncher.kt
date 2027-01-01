package com.linbox.apps.containers.launcher

import android.content.Context
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.ContainerFlags
import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.GuanliSupport
import com.linbox.apps.containers.launch.LaunchPipeline
import com.linbox.apps.containers.launch.WineSessionManager
import com.linbox.apps.containers.launch.stages.CommandStage
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * RootfsLauncher —— v8 架构下的**稳定门面**（薄层，仅为 API 兼容保留）。
 *
 * 实现已完全重制（见 docs/prefix-architecture.md）：
 *  - 启动逻辑 → [LaunchPipeline]（九阶段管线 + [WineSessionManager] 会话簿记）；
 *  - 前缀构建 → com.linbox.apps.containers.prefix（模板化供给 + 增量维护）；
 *  - 环境装配 → com.linbox.apps.containers.launch.env（WineEnvBuilder 分层）。
 *
 * 本对象的存在使全部 UI / 门面调用点（ContainerScreens、shellui、
 * WineSessionLauncher、X11Surface 等）零改动 —— 新调用方请直接使用
 * [LaunchPipeline] / [WineSessionManager]。
 */
@Deprecated(
    "v8：启动/前缀逻辑已重制为管线架构。新代码请使用 LaunchPipeline / WineSessionManager。",
    level = DeprecationLevel.WARNING
)
object RootfsLauncher {

    // ------------------------------------------------------------------
    // 会话视图（WineSessionManager 委托）
    // ------------------------------------------------------------------

    val activeSessions: Map<String, WineSession?>
        get() = WineSessionManager.activeSessions

    val lastLogs: LinkedHashMap<String, StringBuilder>
        get() = WineSessionManager.lastLogs

    /** 前缀构建进行中的容器名（null = 无）；UI 据此自动弹出前缀日志窗口。 */
    val prefixBuildFlow: StateFlow<String?>
        get() = WineSessionManager.prefixBuildFlow

    /** v8.5.2：前缀构建完成事件（容器名/成功与否/tfm.exe 启动结果/时间戳）。 */
    val prefixBuildDone: StateFlow<WineSessionManager.PrefixBuildDone?>
        get() = WineSessionManager.prefixBuildDone

    /** v8.5.2：清除指定容器的前缀构建完成事件（UI 完成卡自动/手动消失）。 */
    fun clearPrefixBuildDone(name: String) = WineSessionManager.clearPrefixDoneIf(name)

    fun prefixLogOf(key: String): String = WineSessionManager.prefixLogOf(key)

    fun clearPrefixLog(key: String) = WineSessionManager.clearPrefixLog(key)

    internal fun prefixLogLine(key: String, line: String) =
        WineSessionManager.prefixLogLine(key, line)

    // ------------------------------------------------------------------
    // 启动入口
    // ------------------------------------------------------------------

    /**
     * 在指定容器中运行 exe。
     *
     * 同步预检（rootfs 就绪 / wine 可解析）立即给出错误；通过后异步执行
     * 完整启动管线，日志进 lastLogs。
     */
    fun runExe(context: Context, container: ContainerData, exe: String, args: String): String? {
        precheckRun(container)?.let { return it }
        val base = buildList {
            add(exe)
            args.trim().takeIf { it.isNotEmpty() }?.let {
                addAll(it.split(Regex("\\s+")))
            }
        }
        // 高级启动选项按 startfex.sh / startwine.sh 语义追加在 exe 之后：
        // 强制DX11 → -dx11；OpenGL → --rendering-driver opengl3；
        // Unity → -force-gfx-direct；自定义参数（uargs）同位追加。
        val wineArgs = base + launchAdditionalArgs(container, base)
        return LaunchPipeline.submit(context, container, wineArgs, freshSession = true)
    }

    private fun launchAdditionalArgs(container: ContainerData, base: List<String>): List<String> =
        buildList {
            if (container.hasFlag(ContainerFlags.UNITY) &&
                base.none { it == "-force-gfx-direct" }
            ) add("-force-gfx-direct")
            if (container.hasFlag(ContainerFlags.OPENGL) &&
                base.none { it == "--rendering-driver" }
            ) { add("--rendering-driver"); add("opengl3") }
            if (container.hasFlag(ContainerFlags.DX11) &&
                base.none { it == "-dx11" }
            ) add("-dx11")
            container.uargs.trim().takeIf { it.isNotEmpty() }?.let {
                addAll(it.split(Regex("\\s+")).filter { t -> t.isNotBlank() })
            }
        }

    /** 运行前同步预检（rootfs 就绪 / wine 目录可解析）。 */
    fun precheckRun(container: ContainerData): String? =
        LaunchPipeline.precheckRun(container)

    /** 运行 wine 命令（wineboot / winecfg / regedit 等宿主工具会话）。 */
    fun runWineCmd(context: Context, container: ContainerData, wineCmd: String): String? {
        if (!ContainerManager.rootfsReady()) {
            return "rootfs 未就绪：请先导入包含 linbox-container 的 bionic rootfs"
        }
        val wineArgs = wineCmd.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (wineArgs.isEmpty()) return "空的 wine 命令"
        return LaunchPipeline.submit(context, container, wineArgs, freshSession = false)
    }

    // ------------------------------------------------------------------
    // 停止 / 安装
    // ------------------------------------------------------------------

    fun stopContainer(context: Context?, name: String): String? =
        LaunchPipeline.stopContainer(context, name)

    fun stopContainerQuietly(name: String) =
        LaunchPipeline.stopContainerQuietly(name)

    /** 安装 wine（本地 tar / URL 下载 → 槽位）。 */
    fun installWine(
        context: Context,
        src: String,
        slotName: String?,
        mkDefault: Boolean
    ): String? {
        if (!ContainerManager.rootfsReady()) {
            return "rootfs 未就绪：请先导入包含 linbox-container 的 bionic rootfs"
        }
        val key = "__install__"
        val sink = SessionLogSink(key, WineSessionManager.newSessionLog(key))
        sink.log("[LinBox] 安装 wine（原生链）：$src" + (slotName?.let { "（槽位 $it）" } ?: ""))
        WineSessionManager.lastLogs[key] = sink.text

        Thread({
            try {
                val slot = slotName?.trim().orEmpty()
                val local: File = if (src.trim().startsWith("http://") || src.trim().startsWith("https://")) {
                    sink.log("[LinBox] 下载中：${src.trim()}")
                    try {
                        GuanliSupport.WineOps.download(src.trim()) { sink.log(it) }
                    } catch (e: Exception) {
                        sink.stamp("下载失败：${e.message ?: e.javaClass.simpleName}")
                        return@Thread
                    }
                } else {
                    File(src.trim()).also { if (!it.isFile) {
                        sink.stamp("文件不存在：${src.trim()}")
                        return@Thread
                    } }
                }
                val arch = "x86_64"
                sink.log("[LinBox] 解包安装 → ${ContainerManager.WINE_OPT_DIR}/$slot")
                val err = GuanliSupport.WineOps.installFromTar(local.absolutePath, slot, arch)
                if (err != null) {
                    sink.stamp("安装失败：$err")
                    return@Thread
                }
                val finalSlot = slot.ifBlank {
                    local.nameWithoutExtension.let { n ->
                        n.removeSuffix(".tar").removePrefix("wine-").ifEmpty { "wine" }.let { "wine-$it" }
                    }
                }.replace(Regex("[^A-Za-z0-9._-]"), "-")
                if (mkDefault) {
                    val derr = GuanliSupport.WineOps.setDefaultWine(finalSlot)
                    if (derr != null) sink.stamp("⚠ 设默认槽位失败：$derr")
                    else sink.stamp("已设默认 wine 槽位：$finalSlot")
                }
                sink.stamp("安装完成：$finalSlot（${ContainerManager.WINE_OPT_DIR}/$finalSlot）")
            } catch (e: Exception) {
                sink.stamp("安装异常：${e.message ?: e.javaClass.simpleName}")
            }
        }, "linbox-install-wine").apply { isDaemon = true; start() }
        return null
    }

    // ------------------------------------------------------------------
    // X11 / 路径工具（直通）
    // ------------------------------------------------------------------

    fun x11SocketReady(): Boolean = X11Support.x11SocketReady()

    fun ensureX11Window(context: Context) = X11Support.ensureX11Window(context)

    /** exe 所在目录（Unix 路径直取父目录 / Windows 盘符经 dosdevices 映射）。 */
    fun resolveExeWorkingDir(exe: String?, container: ContainerData): File? =
        CommandStage.resolveExeWorkingDir(exe, container)

    /** CPU 亲和包装（cores= / PRIMARY_CORES / 自动大核簇）。 */
    fun applyTasksetAffinity(
        command: List<String>,
        env: Map<String, String>,
        pal4AutoSingleCore: Boolean,
        log: (String) -> Unit
    ): List<String> = CommandStage.applyTasksetAffinity(command, env, pal4AutoSingleCore, log)

    /** wine / wineserver / wineboot 命令特判构建。 */
    fun buildCommand(
        resolved: WineRuntime.Resolved,
        wineArgs: List<String>,
        dmode: String,
        resolution: String
    ): List<String> = CommandStage.buildCommand(resolved, wineArgs, dmode, resolution)

    /** 当前 X 屏幕分辨率（实时值 → 落盘值 → 默认）。 */
    fun currentXScreenResolution(): String = LaunchPipeline.currentXScreenResolution()
}
