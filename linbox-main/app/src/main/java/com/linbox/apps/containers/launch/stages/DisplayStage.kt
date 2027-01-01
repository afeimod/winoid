package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launcher.X11Support
import java.io.File

/**
 * 显示阶段：X11 就绪（App 内嵌 termux-x11/libXlorie，app_process 直启
 * 不经脚本）→ socket 显式等待 → 显示模式握手（写 .linbox-x11-res，
 * X11ResolutionLink 即时把 X 屏幕切到目标分辨率；握手先于前缀供给 ——
 * 随后的 wineboot / explorer 虚拟桌面以同一分辨率创建）。
 *
 * v8.5：前缀构建会话（isPrefixSession）**完全不触碰 X11** —— 不拉
 * X 服务、不开桌面窗口。此前 wineboot 本体虽已无头化（ExecStage 剥
 * DISPLAY），但本阶段照旧拉起 X11 桌面窗口、收尾还弹 taskmgr，用户
 * 看到的就是「构建前缀仍然调用了 x11 界面」。构建期进度全部走 App
 * 内置构建卡片/日志，真实游戏会话才需要显示服务。
 */
object DisplayStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "display"

    override fun run(ctx: PipelineContext): StageOutcome {
        if (ctx.isPrefixSession) {
            // v8.5：前缀构建零 X11 —— 不 ensureX11Window / 不 awaitSocketReady
            ctx.stamp("前缀构建会话：跳过 X11（不拉 X 服务、不开桌面窗口、收尾无 taskmgr）—— 全程无头，进度看构建日志")
        } else {
            // X11 桌面窗口 + 原生 X 服务拉起 + 显式等 socket
            X11Support.ensureX11Window(ctx.appContext) { ctx.stamp(it) }
            X11Support.awaitSocketReady(ctx.env["DISPLAY"] ?: ":1") { ctx.stamp(it) }
        }

        // 显示模式握手（dmode + 分辨率 → X 屏）：照常落盘 —— 前缀会话
        // 里它只影响后续真实会话的虚拟桌面注册表种子，无任何 X 调用
        val dmode = ctx.container.dmode.id
        val screen = ctx.container.screen.trim()
        val resolution = if (Regex("^\\d+x\\d+$").matches(screen)) screen else ""
        val resFile = File("${ContainerManager.APP_PREFIX}/tmp/.linbox-x11-res")
        runCatching {
            resFile.parentFile?.mkdirs()
            if ((dmode == "d" || dmode == "v" || dmode == "f") && resolution.isNotEmpty()) {
                resFile.writeText(resolution)
            } else {
                resFile.writeText("native")
            }
        }
        ctx.dmode = dmode
        ctx.resolution = resolution
        return StageOutcome.Continue
    }
}
