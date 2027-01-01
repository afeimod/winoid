package com.linbox.apps.containers.launch

import android.content.Context
import android.os.Build
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.launch.env.EnvLayerInput
import com.linbox.apps.containers.launch.env.VulkanActivation
import com.linbox.apps.containers.launch.stages.AudioStage
import com.linbox.apps.containers.launch.stages.CommandStage
import com.linbox.apps.containers.launch.stages.DisplayStage
import com.linbox.apps.containers.launch.stages.DriverPackStage
import com.linbox.apps.containers.launch.stages.EnvironmentStage
import com.linbox.apps.containers.launch.stages.ExecStage
import com.linbox.apps.containers.launch.stages.PreflightStage
import com.linbox.apps.containers.launch.stages.PrefixStage
import com.linbox.apps.containers.launch.stages.ServerHygieneStage
import com.linbox.apps.containers.launcher.SessionLogSink
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import com.linbox.apps.containers.launcher.WineSession
import java.io.File

/**
 * 启动管线（v8 重制核心件）—— 完全取代旧 1600 行单体 launch()。
 *
 * 链路 = 显式有序的阶段（[LaunchStage]）序列，每阶段独立文件、单一职责、
 * 自带决策日志；阶段失败以 [StageOutcome.Abort] 显式中止（决策行进会话
 * 日志），异常一律兜底为 Abort —— 管线绝不向上抛。
 *
 * ```
 * Preflight → DriverPack → Environment → Display → Audio → ServerHygiene
 *   → Prefix（模板化供给/增量维护/种子链）→ Command → Exec
 * ```
 *
 * 与旧链路的步骤对应关系（行为语义逐一保留）：
 *  - PreflightStage  ← 旧 0/0.5 conf 就位 + 1 resolve + 3.5 补丁状态
 *  - DriverPackStage ← 旧 0 驱动 tar / 0.2 d7d8 / 0.5+6a Vulkan 激活
 *  - EnvironmentStage← 旧 2/3/6/6a/6b/6c（WineEnvBuilder 分层装配）
 *  - DisplayStage    ← 旧 4 X11 就绪 + 7.5 显示握手
 *  - AudioStage      ← 旧 7
 *  - ServerHygiene   ← 旧 5（暖启动 + 三段式清理）
 *  - PrefixStage     ← 旧 3.6/7.6/8/9/10/11（前缀供给 + 种子 + 尾部 env）
 *  - CommandStage    ← 旧 12（argv/直读/pal4/taskset/工作目录）
 *  - ExecStage       ← 旧 12b/13（exec/看门狗/tabtip/F5/会话登记）
 * ```
 */
object LaunchPipeline {

    /** 管线阶段（固定顺序；HOST_TOOL 会话由各阶段自检跳过不适步骤）。 */
    val STAGES: List<LaunchStage> = listOf(
        PreflightStage,
        DriverPackStage,
        EnvironmentStage,
        DisplayStage,
        AudioStage,
        ServerHygieneStage,
        PrefixStage,
        CommandStage,
        ExecStage
    )

    // ------------------------------------------------------------------
    // 对外入口
    // ------------------------------------------------------------------

    /** 运行前同步预检（rootfs 就绪 / wine 可解析）—— UI 按钮先行给出错误。 */
    fun precheckRun(container: ContainerData): String? {
        if (!ContainerManager.rootfsReady()) {
            return "rootfs 未就绪：请先导入包含 linbox-container 的 bionic rootfs"
        }
        return try {
            WineRuntime.resolve(container)
            null
        } catch (e: Exception) {
            e.message ?: "wine 运行时解析失败：${e.javaClass.simpleName}"
        }
    }

    /** 提交启动（同步预检 → 世代令牌 → 后台执行完整管线）。 */
    fun submit(
        context: Context,
        container: ContainerData,
        wineArgs: List<String>,
        freshSession: Boolean
    ): String? {
        val precheck = try {
            WineRuntime.resolve(container)
            null
        } catch (e: IllegalStateException) {
            e.message
        }
        if (precheck != null) return precheck

        val token = WineSessionManager.submitToken(container.name)
        val appContext = context.applicationContext
        WineSessionManager.LAUNCH_EXECUTOR.execute {
            run(appContext, container, wineArgs, token, freshSession)
        }
        return null
    }

    /** 完整管线（后台线程执行；绝不抛出）。 */
    fun run(
        context: Context,
        container: ContainerData,
        wineArgs: List<String>,
        token: Long,
        freshSession: Boolean
    ) {
        val ctx = PipelineContext(context, container, wineArgs, token, freshSession)
        ctx.openSessionHeader()
        for (stage in STAGES) {
            if (!WineSessionManager.tokenValid(ctx.key, token)) {
                ctx.stamp("启动已取消（会话在启动链中被停止或取代），${stage.id} 阶段不再执行")
                return
            }
            val outcome = runCatching { stage.run(ctx) }
                .getOrElse { StageOutcome.Abort("阶段 ${stage.id} 异常：${it.message ?: it.javaClass.simpleName}") }
            when (outcome) {
                is StageOutcome.Continue -> Unit
                is StageOutcome.Abort -> {
                    ctx.stamp("⛔ ${outcome.reason}")
                    ctx.stamp("会话未启动（管线在 ${stage.id} 阶段中止）；以上决策行即原因")
                    return
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 停止 / 安装
    // ------------------------------------------------------------------

    /** 停止容器会话 + wineserver 整树收尾。 */
    fun stopContainer(context: Context?, name: String): String? {
        WineSessionManager.clearToken(name)
        WineSessionManager.stopSession(name)
        WineSessionManager.lastLogs.remove(name)
        WineSessionManager.clearPrefixLog(name)
        WineSessionManager.clearPrefixBuildingIf(name)
        if (!ContainerManager.rootfsReady()) return null
        return try {
            val container = ContainerManager.get(name)
            if (container != null) {
                val resolved = runCatching { WineRuntime.resolve(container) }.getOrNull()
                val env = com.linbox.apps.containers.launch.env.EnvSupport.buildBaseEnv(
                    container,
                    resolved?.wineDir ?: File(ContainerManager.WINE_OPT_DIR, "wine")
                )
                WineServerUtils.stop(resolved, container, env)
            }
            null
        } catch (e: Exception) {
            "停止失败：${e.message}"
        }
    }

    fun stopContainerQuietly(name: String) {
        runCatching { stopContainer(null, name) }
    }

    /** 当前 X 屏幕分辨率（wineboot 虚拟桌面几何取值链）。 */
    fun currentXScreenResolution(): String {
        val sw = com.linbox.apps.x11.X11FitClient.screenW
        val sh = com.linbox.apps.x11.X11FitClient.screenH
        if (sw > 0 && sh > 0) return "${sw}x${sh}"
        com.linbox.apps.x11.X11ResolutionLink.readScreenSize()?.let { return it }
        return com.linbox.apps.x11.X11ResolutionLink.DEFAULT_RES
    }
}

/** 阶段结果。 */
sealed class StageOutcome {
    object Continue : StageOutcome()
    data class Abort(val reason: String) : StageOutcome()
}

/** 启动阶段。 */
interface LaunchStage {
    val id: String
    fun run(ctx: PipelineContext): StageOutcome
}

/**
 * 管线上下文：阶段的共享黑板。阶段间只经本类传递状态（env / argv /
 * 显示模式 / Vulkan 激活计划 / 最终命令），禁止跨阶段私有依赖。
 */
class PipelineContext(
    val appContext: Context,
    val container: ContainerData,
    initialWineArgs: List<String>,
    val token: Long,
    val freshSession: Boolean
) {
    val key: String = container.name
    internal val sink: SessionLogSink
    val env: LinkedHashMap<String, String> = LinkedHashMap()

    /** 会话 argv（hodll token 提升后；CommandStage 可能改写首元素）。 */
    var argv: List<String> = initialWineArgs

    /** 启动参数里提升为环境变量的 hodll=/hodll64= token。 */
    var argEnvTokens: List<String> = emptyList()

    /** 由 PreflightStage 填充。 */
    lateinit var resolved: WineRuntime.Resolved

    /** 宿主工具命令（wineserver / wineboot）：跳过前缀供给等步骤。 */
    val isHostToolCommand: Boolean
    val isPrefixSession: Boolean

    /** 显示模式与分辨率（DisplayStage 填充）。 */
    var dmode: String = ""
    var resolution: String = ""

    /** Vulkan 驱动激活计划（DriverPackStage 填充；null = Mesa 内置档）。 */
    var vulkanActivation: VulkanActivation? = null

    /** conf 快照（EnvironmentStage 前算好，免二次读盘）。 */
    var confSnapshot: Map<String, String>? = null

    /** 最终命令与工作目录（CommandStage 填充，ExecStage 消费）。 */
    var command: List<String> = emptyList()
    var workingDir: File? = null

    /** 环境层输入（EnvironmentStage 构造；PrefixStage 尾部复用 TAIL 层）。 */
    lateinit var envInput: EnvLayerInput

    init {
        val first = initialWineArgs.firstOrNull()
        isHostToolCommand = first == "wineserver" || first == "wineboot"
        isPrefixSession = first == "wineboot"
        // hodll token 提取（提升为环境变量，不再传给游戏 argv）
        val hodllTokenRe = Regex("(?i)^(hodll64|hodll)=\\S+$")
        argEnvTokens = initialWineArgs.filter { hodllTokenRe.matchEntire(it) != null }
        argv = if (argEnvTokens.isEmpty()) initialWineArgs
        else initialWineArgs.filter { hodllTokenRe.matchEntire(it) == null }
        sink = SessionLogSink(key, WineSessionManager.newSessionLog(key))
        WineSessionManager.lastLogs[key] = sink.text
    }

    /** 会话头（容器/参数/App/设备 —— 与旧版日志格式对齐）。 */
    fun openSessionHeader() {
        sink.log(
            buildString {
                append("===== LinBox wine 会话（v8 启动管线） =====\n")
                append("容器: $key\n")
                append("参数: ${argv.joinToString(" ")}\n")
                if (argEnvTokens.isNotEmpty()) {
                    append("环境注入（启动参数提取）: ${argEnvTokens.joinToString(" ")}\n")
                }
                append("App: ${appVersionLine()}\n")
                append("设备: Android ${Build.VERSION.RELEASE} " +
                    "(SDK ${Build.VERSION.SDK_INT}, ${Build.MODEL})\n")
            }
        )
        WineSessionManager.lastLogs[key] = sink.text
    }

    /** 决策行（带时间戳进会话日志 + lastLogs 刷新）。 */
    fun stamp(line: String) {
        sink.stamp(line)
        WineSessionManager.lastLogs[key] = sink.text
    }

    /** 普通行（子进程输出透传）。 */
    fun log(line: String) {
        sink.log(line)
        WineSessionManager.lastLogs[key] = sink.text
    }

    /** 决策行 + 前缀构建日志双通道。 */
    fun prefixStamp(line: String) {
        stamp(line)
        WineSessionManager.prefixLogLine(key, line)
    }

    fun prefixLog(line: String) {
        log(line)
        WineSessionManager.prefixLogLine(key, line)
    }

    private fun appVersionLine(): String = try {
        val pi = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        "${appContext.packageName} ${pi.versionName ?: "?"}"
    } catch (_: Exception) {
        "?"
    }
}
