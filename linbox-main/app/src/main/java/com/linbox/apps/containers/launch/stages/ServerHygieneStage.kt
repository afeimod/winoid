package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.WineSessionManager
import com.linbox.apps.containers.launcher.WineServerUtils

/**
 * wineserver 卫生阶段：
 *  - freshSession（runExe 游戏会话）：照旧必清（替换旧会话语义）；
 *  - 前缀构建会话（wineboot）：无条件硬清 —— 挂死/冻结的旧 wineserver
 *    守护（setsid 脱离会话树 + cgroup freezer 冻结）会让新客户端连上旧
 *    socket 后永久阻塞在握手 receive_fd 上；
 *  - 其余工具命令：容器无运行中会话时才清理（不打断运行中会话）。
 *
 * 暖启动：无运行中会话且非前缀构建时，存活且健康的 wineserver（真实
 * 客户端 cmd /c exit 探测通过）直接复用 —— arm64ec 冷启动 server +
 * 重读注册表是二次启动明显偏慢的主因；探测超时（冻结/挂死）自动退回
 * 三段式全量清理（-k/-w 优雅 + /proc 扫描 SIGKILL + 残留 socket 清除）。
 */
object ServerHygieneStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "server-hygiene"

    override fun run(ctx: PipelineContext): StageOutcome {
        val hasRunningSession = WineSessionManager.hasRunningSession(ctx.key)
        if (ctx.freshSession || ctx.isPrefixSession || !hasRunningSession) {
            WineServerUtils.ensureCleanBeforeStart(
                ctx.resolved, ctx.container, ctx.env, { ctx.stamp(it) },
                warmStart = !ctx.isPrefixSession && !hasRunningSession
            )
        }
        return StageOutcome.Continue
    }
}
