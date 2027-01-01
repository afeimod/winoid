package com.linbox.apps.containers.launch.stages

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.linbox.apps.containers.ContainerFlags
import com.linbox.apps.containers.GuanliSupport
import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.WineSessionManager
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.NativeShellExecutor
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineSession
import com.linbox.apps.containers.launcher.X11Support
import com.linbox.apps.containers.prefix.PrefixFallbackBuilder
import com.linbox.apps.containers.prefix.PrefixMaintainer
import com.linbox.apps.containers.prefix.PrefixRegistrySeeder
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 执行阶段：NativeShellExecutor 直 exec（无 bash/PTY/终端环节）→ 会话
 * 登记 → 前缀会话滚动静默看门狗（4 分钟取证 / 8 分钟自动恢复）→ tabtip
 * 会话级扫杀 → F5 任务管理器随容器启动 → onExit 续链（wineboot 会话的
 * postChain 收尾；v8.5 构建全程零 X11 窗口）。
 *
 * v8.5.2（用户："构建前缀完成后应该提示完成并以设置的窗口启动
 * opt/apps/tfm.exe"）：构建期仍零 X11（wineboot 无头），但**收尾**改为
 * 可视闭环 —— 构建完成 → 完成提示（日志决策行 + 完成事件流 + 主线程
 * toast）→ 按容器显示设置（dmode/screen）拉起 X11 窗口并启动
 * /opt/apps/tfm.exe 作为就绪可视信号（取代 v8.5.1 移除的 taskmgr）。
 */
object ExecStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "exec"

    override fun run(ctx: PipelineContext): StageOutcome {
        val command = ctx.command
        if (command.isEmpty()) {
            return StageOutcome.Abort("命令构建结果为空（CommandStage 未产出）")
        }
        val workingDir = ctx.workingDir ?: EnvSupport.RUNTIME_DIR

        // ---- 看门狗状态（滚动静默窗口：任何输出都刷新窗口） ----
        val lastOutputAt = AtomicLong(System.currentTimeMillis())
        val sessionEnded = AtomicBoolean(false)

        val executor = NativeShellExecutor.create()
            .setCommand(*command.toTypedArray())
            .putEnv(ctx.env)
            // v8.5：前缀构建会话（wineboot）无头化 —— 硬剥离显示入口。
            // wineboot 是纯命令行构建动作，环境里只要有 DISPLAY，就会在
            // X11 上弹「正在更新 Wine 配置」进度框；且本会话 DisplayStage
            // 已不拉 X11（零桌面窗口）。剥离后 winex11 初始化失败 → null
            // 显示驱动，wineboot 零 GUI 跑完（与 CI 无头构建同源）。
            // dropEnv 在覆盖层之后应用：putEnv(ctx.env) 带进来的
            // DISPLAY=:1 也会被删掉。
            .apply {
                if (ctx.isPrefixSession) {
                    dropEnv(*EnvSupport.HEADLESS_DROP_KEYS)
                }
            }
            .setWorkingDir(workingDir)
            .onStdOut {
                lastOutputAt.set(System.currentTimeMillis())
                ctx.log(it)
                if (ctx.isPrefixSession) WineSessionManager.prefixLogLine(ctx.key, it)
            }
            .onStdErr {
                lastOutputAt.set(System.currentTimeMillis())
                ctx.log(it)
                if (ctx.isPrefixSession) WineSessionManager.prefixLogLine(ctx.key, it)
            }
            .onExit { code ->
                sessionEnded.set(true)
                // wineboot 会话先收尾摘牌，续链（postChain）随后在本会话
                //（前缀构建窗口）内完成；构建期全程零 X11 窗口
                WineSessionManager.onSessionExit(ctx.key, code, ctx.sink)
                if (ctx.isPrefixSession) {
                    // v8.5：补一条决策行，让「构建为什么零弹窗」在日志里可审计
                    ctx.prefixStamp("wineboot 无头退出（全程零 X11 窗口）—— 进入解压/注册表续链")
                    runCatching {
                        PrefixStage.runPostChain(ctx)
                    }.onFailure {
                        ctx.stamp("警告: wineboot 后续链异常: ${it.message}（下次启动自动重试）")
                        WineSessionManager.prefixLogLine(ctx.key, "wineboot 后续链异常: ${it.message}")
                    }
                    // ---- v8.5.2：完成提示 + 以设置的窗口启动 tfm.exe ----
                    val ok = File(ctx.container.prefixPath, "system.reg").isFile
                    val tfmLaunched = if (ok) launchPostBuildApp(ctx) else false
                    if (ok) {
                        ctx.prefixStamp(
                            "前缀构建完成（wineboot → 解压 → 注册表 → 就绪）" +
                                if (tfmLaunched) "—— 已按容器显示设置启动 tfm.exe"
                                else "—— tfm.exe 未启动（见上方日志），可直接运行程序"
                        )
                        WineSessionManager.prefixLogLine(ctx.key, "前缀构建完成")
                    } else {
                        ctx.prefixStamp("⚠ 前缀构建未完成（system.reg 仍缺失）—— 前缀未就绪，下次启动自动重试")
                        WineSessionManager.prefixLogLine(ctx.key, "前缀构建未完成")
                    }
                    WineSessionManager.markPrefixDone(ctx.key, ok, tfmLaunched)
                    WineSessionManager.clearPrefixBuildingIf(ctx.key)
                    notifyPrefixDone(ctx, ok)
                }
            }
            .exec()

        // ---- 前缀会话看门狗：连续 4 分钟静默取证、8 分钟判定挂死自动恢复 ----
        if (ctx.isPrefixSession) {
            val prefixMarker = File(ctx.container.prefixPath, "system.reg")
            Thread({
                var snapshotted = false
                while (true) {
                    try { Thread.sleep(30_000L) } catch (_: InterruptedException) { return@Thread }
                    if (sessionEnded.get() || prefixMarker.isFile) return@Thread
                    val silentMs = System.currentTimeMillis() - lastOutputAt.get()
                    // 连续 4 分钟静默：先取证一次（mono/gecko 提示框等待
                    // 用户确认属正常场景；等待期间有输出则窗口刷新）
                    if (silentMs >= 4 * 60_000L && !snapshotted) {
                        snapshotted = true
                        ctx.stamp("wineboot 会话已 4 分钟连续无输出且 system.reg 未落盘 —— 疑似挂死，抓取进程现场：")
                        PrefixFallbackBuilder.dumpWineHangSnapshot(ctx.resolved, ctx.container) { ctx.stamp(it) }
                        continue
                    }
                    // 连续 8 分钟静默：判定挂死 → 自动恢复（终止会话；onExit
                    // 照常触发 → postChain 续链 → system.reg 缺失路径自动
                    // 重跑 wineboot -u —— "挂死一次 = 前缀永远建不起来"的
                    // 死循环从此拆掉）
                    if (silentMs >= 8 * 60_000L) {
                        ctx.stamp("wineboot 会话连续 8 分钟无输出且前缀未落盘 —— 判定挂死，自动恢复：终止会话（wineserver 由续链收尾），随后自动重跑 wineboot")
                        runCatching { executor.stopAndWait(true, 10, TimeUnit.SECONDS) }
                        ctx.stamp("→ 已自动恢复（挂死现场已记录于上方日志）；将自动重跑一次 wineboot（如前缀仍未就绪）")
                        ctx.stamp("→ 若再次挂死：请把本窗口完整日志（含进程现场与清理决策行）反馈给开发者")
                        WineSessionManager.clearPrefixBuildingIf(ctx.key)
                        return@Thread
                    }
                }
            }, "linbox-prefix-session-watchdog").apply { isDaemon = true; start() }
        }

        // ---- 会话登记（UI 即时可见运行状态） ----
        WineSessionManager.registerSession(ctx.key, WineSession(ctx.key, executor, ctx.sink))

        // ---- tabtip 会话级扫杀（每 3s，wineserver 消失自止，全局单例防叠加） ----
        startTabtipSuppression()

        // ---- F5 任务管理器随容器启动 ----
        if (ctx.freshSession && ctx.container.hasFlag(ContainerFlags.F5TASK)) {
            val f5 = File("${GuanliSupport.OPT_ROOT}/apps/f5taskmgr.exe")
            if (f5.isFile) {
                runCatching {
                    NativeShellExecutor.create()
                        .setCommand(
                            *(WineRuntime.wineCommand(ctx.resolved) + listOf(f5.absolutePath)).toTypedArray()
                        )
                        .putEnv(ctx.env)
                        .setWorkingDir(EnvSupport.RUNTIME_DIR)
                        .exec()
                }.onSuccess {
                    ctx.stamp("F5任务管理器已随容器启动（${f5.path}）")
                }.onFailure {
                    ctx.stamp("⚠ F5任务管理器启动失败：${it.message}（不影响主程序）")
                }
            } else {
                ctx.stamp("⚠ F5任务管理器未找到（${f5.path}），跳过")
            }
        }
        return StageOutcome.Continue
    }

    // ------------------------------------------------------------------
    // v8.5.2：构建收尾（完成提示 + tfm.exe 以设置的窗口启动）
    // ------------------------------------------------------------------

    /**
     * 前缀构建完成后的收尾启动：拉起 X11 → 按容器显示设置（dmode/screen）
     * 启动 /opt/apps/tfm.exe。
     *
     * 窗口语义与游戏会话（CommandStage.buildCommand / PrefixStage 的
     * -f 注册表种子）逐款对齐：
     *  - dmode=d/v + 分辨率 → `wine explorer /desktop=shell,WxH tfm.exe`
     *    （命令行虚拟桌面）；
     *  - dmode=f + 分辨率 → 先写注册表虚拟桌面（Explorer Desktops），
     *    再直跑 `wine tfm.exe`（前缀会话的 PrefixStage 跳过了该种子，
     *    此处补齐）；
     *  - 其余（off / 未配分辨率）→ 直跑（跟随 X11 窗口）。
     *
     * tfm.exe 不存在时仅记日志跳过（不阻断，构建结果与它无关）。
     *
     * @return true 表示已提交启动。
     */
    private fun launchPostBuildApp(ctx: PipelineContext): Boolean {
        // 1) tfm.exe 定位（/opt 生态根 rootfs/opt 或 wine 槽位 opt，与
        //    install.bat / f5taskmgr 同源探测序）
        val optRoots = buildList {
            addAll(
                listOfNotNull(EnvSupport.optRoot(ctx.resolved.wineDir))
            )
            add(File(GuanliSupport.OPT_ROOT))
        }
        val tfm = optRoots.map { File(it, "apps/tfm.exe") }
            .firstOrNull { it.isFile }
        if (tfm == null) {
            ctx.prefixStamp(
                "⚠ 未找到 opt/apps/tfm.exe（探测: " +
                    optRoots.joinToString("、") { "${it.absolutePath}/apps" } +
                    "）—— 跳过收尾启动，前缀已就绪可直接运行程序"
            )
            return false
        }

        // 2) 拉起 X11（构建期全程无头；收尾按用户要求以设置的窗口打开）
        runCatching { X11Support.ensureX11Window(ctx.appContext) { ctx.stamp(it) } }
            .onFailure { ctx.stamp("警告: X11 窗口拉起异常: ${it.message}（继续启动 tfm.exe）") }
        val display = ctx.env["DISPLAY"] ?: ":1"
        if (!X11Support.awaitSocketReady(display) { ctx.stamp(it) }) {
            ctx.stamp("警告: X 服务未就绪（$display）—— tfm.exe 可能无显示，稍后游戏会话会重试拉起")
        }

        // 3) 显示模式（容器设置的窗口）
        val dmode = ctx.container.dmode.id
        val screen = ctx.container.screen.trim()
        val resolution = if (Regex("^\\d+x\\d+$").matches(screen)) screen else ""
        if (dmode == "f") {
            // -f 注册表虚拟桌面种子（前缀会话跳过，此处按设置补齐）
            runCatching {
                PrefixRegistrySeeder.setVirtualDesktopRegistry(
                    ctx.resolved, ctx.container, ctx.env,
                    enable = resolution.isNotEmpty(), resolution = resolution
                ) { ctx.stamp(it) }
            }.onFailure { ctx.stamp("警告: -f 虚拟桌面注册表写入异常: ${it.message}（不影响启动）") }
        }

        // 4) 命令构建（与 CommandStage.buildCommand 游戏分支同款窗口语义）
        val base = WineRuntime.wineCommand(ctx.resolved)
        val command = if ((dmode == "d" || dmode == "v") && resolution.isNotEmpty()) {
            base + listOf("explorer", "/desktop=shell,$resolution", tfm.absolutePath)
        } else {
            base + listOf(tfm.absolutePath)
        }
        val windowDesc = when {
            (dmode == "d" || dmode == "v") && resolution.isNotEmpty() ->
                "explorer 虚拟桌面 $resolution（dmode=$dmode）"
            dmode == "f" && resolution.isNotEmpty() ->
                "独立窗口 $resolution（-f 注册表虚拟桌面）"
            else -> "跟随 X11 窗口（dmode=$dmode）"
        }
        ctx.prefixStamp("前缀就绪 —— 以设置的窗口启动 ${tfm.path}（$windowDesc）……")
        return runCatching {
            NativeShellExecutor.create()
                .setCommand(*command.toTypedArray())
                // 注意：不剥显示键 —— wineboot 的 dropEnv 只作用于其自身
                // 进程；tfm.exe 是 GUI 程序，需要 ctx.env 里的 DISPLAY
                .putEnv(ctx.env)
                .setWorkingDir(EnvSupport.RUNTIME_DIR)
                .onStdOut { ctx.log(it) }
                .onStdErr { ctx.log(it) }
                .exec()
            true
        }.getOrElse {
            ctx.prefixStamp("⚠ tfm.exe 启动异常: ${it.message}（前缀已就绪，不影响后续使用）")
            false
        }
    }

    /** 构建完成 toast（主线程；应用级 context，任何页面可见）。 */
    private fun notifyPrefixDone(ctx: PipelineContext, ok: Boolean) {
        runCatching {
            val appCtx = ctx.appContext
            val name = ctx.container.name
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    Toast.makeText(
                        appCtx,
                        if (ok) "「$name」前缀构建完成" else "「$name」前缀构建未完成，请查看日志",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // tabtip 扫杀
    // ------------------------------------------------------------------

    private val tabtipSuppressing = AtomicBoolean(false)

    /**
     * tabtip.exe 会话级压制：wine 会话存活期间的后台扫杀（每 3s，
     * wineserver 消失自止，全局单例防叠加）—— 生态包预置的 tabtip
     * 自启动把 MFC 老游戏的窗口过程拖进 oleacc 查询崩溃的载体。
     */
    private fun startTabtipSuppression() {
        if (!tabtipSuppressing.compareAndSet(false, true)) return
        Thread({
            try {
                while (true) {
                    var serverAlive = false
                    val procs = File("/proc").listFiles { f -> f.name.all { it.isDigit() } }
                    if (procs.isNullOrEmpty()) break
                    for (p in procs) {
                        val cmd = runCatching {
                            File(p, "cmdline").readBytes().toString(Charsets.ISO_8859_1)
                        }.getOrNull() ?: continue
                        if (cmd.contains("wineserver")) {
                            serverAlive = true
                        } else if (cmd.contains("tabtip.exe")) {
                            runCatching { android.os.Process.sendSignal(p.name.toInt(), 9) }
                        }
                    }
                    if (!serverAlive) break
                    Thread.sleep(3000)
                }
            } catch (_: InterruptedException) {
            } catch (_: Throwable) {
            } finally {
                tabtipSuppressing.set(false)
            }
        }, "linbox-tabtip-suppress").apply { isDaemon = true; start() }
    }
}
