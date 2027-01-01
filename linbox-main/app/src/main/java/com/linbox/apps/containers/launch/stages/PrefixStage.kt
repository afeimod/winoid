package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.ContainerBackend
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.GuanliSupport
import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.WineSessionManager
import com.linbox.apps.containers.launch.env.WineEnvBuilder
import com.linbox.apps.containers.launcher.NativeShellExecutor
import com.linbox.apps.containers.launcher.WineLibrary
import com.linbox.apps.containers.launcher.WineLocaleSupport
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import com.linbox.apps.containers.prefix.OptPrefixAssets
import com.linbox.apps.containers.prefix.PrefixAssetInflater
import com.linbox.apps.containers.prefix.PrefixFactory
import com.linbox.apps.containers.prefix.PrefixLayout
import com.linbox.apps.containers.prefix.PrefixMaintainer
import com.linbox.apps.containers.prefix.PrefixRegistrySeeder
import com.linbox.apps.terminal.termux.LinBoxTzstAssets
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 前缀阶段（v8 重制核心）—— 旧链路步骤 7.6/8/9/10/11 的完全重组：
 *
 * ```
 * wine 本地化（wine.mo + CJK 字体）
 *   → [非宿主工具] PrefixFactory.ensurePrefix（模板化供给/增量维护/wineboot 回退）
 *   → [非宿主工具] runPostChain（生态资产 + 注册表卫生 + 布局种子 + DXVK + 函数库）
 *   → [非宿主工具] 虚拟桌面（-f）注册表
 *   → tabtip 快路径净化
 *   → 尾部环境层（tuning + user —— 用户可覆盖一切上游变量）
 * ```
 *
 * wineboot 命令会话（宿主工具）跳过供给与种子（wineboot 本身就是构建
 * 动作），其后续链由 ExecStage 在进程退出后补跑（v8.5：无 taskmgr
 * 收尾 —— 前缀构建全程零 X11 窗口；v8.5.2：收尾的完成提示与
 * /opt/apps/tfm.exe 启动由 ExecStage 负责 —— 构建期无头不变，
 * 收尾才拉 X11）。
 */
object PrefixStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "prefix"

    override fun run(ctx: PipelineContext): StageOutcome {
        // wine 本地化（翻译先于前缀供给 —— wineboot 的 mono/gecko 提示框
        // 直接是中文；字体需前缀就绪，未就绪时由后续启动自动补装，幂等）
        WineLocaleSupport.ensure(ctx.appContext, ctx.resolved, ctx.container, ctx.env) { ctx.stamp(it) }

        if (ctx.isPrefixSession) {
            WineSessionManager.markPrefixBuilding(ctx.key)
        }

        if (!ctx.isHostToolCommand) {
            // 存储空间预警（前缀供给要写上千个文件，空间不足时静默失败）
            runCatching {
                val freeMb = File(ctx.container.prefixPath).usableSpace / 1024 / 1024
                if (freeMb < 512) {
                    ctx.stamp("警告: 内部存储空间仅剩 ${freeMb}MB —— 前缀构建（写入上千文件）与 /opt/prefix 资产解压很可能因磁盘满而失败")
                    ctx.stamp("→ 建议：先清理内部存储（如旧容器/不再使用的游戏），空间充足后重建容器")
                }
            }
            if (ctx.isPrefixSession) {
                // v8.5：wineboot 无头快速构建三重保险 —— ①不包 explorer
                // /desktop 虚拟桌面（CommandStage）；②DISPLAY 等显示键硬
                // 剥离（ExecStage dropEnv + DisplayStage 不拉 X11）；
                // ③mono/gecko 双禁用 —— 构建全程零 X11 窗口（含收尾，
                // 不再弹 taskmgr），进度只在下方日志滚动
                ctx.prefixStamp("前缀构建进行中（无头模式：不拉 X 服务 + DISPLAY 已剥离 + 不启动 X11 桌面 + mono/gecko 已禁用，全程零弹窗）—— 构建日志实时滚动")
            }

            // ---- 前缀供给（v8 模板化核心） ----
            val wasReady = PrefixLayout.isPrefixReady(ctx.container)
            if (!wasReady) WineSessionManager.markPrefixBuilding(ctx.key)
            try {
                val result = PrefixFactory.ensurePrefix(
                    ctx.appContext, ctx.resolved, ctx.container, ctx.env,
                    vdResolution = ctx.resolution
                ) { line -> ctx.prefixStamp(line) }
                ctx.prefixStamp("前缀供给：${result.label}")
                if (result == PrefixFactory.ProvisionResult.FAILED) {
                    // 与旧链路同语义：不硬中止 —— wine 首进程的内建初始化与
                    // postChain 的 system.reg 缺失重跑两条兑底路径继续工作
                    ctx.stamp("⚠ 前缀供给未确认成功 —— 继续会话（首进程内建初始化 + postChain 重跑双兑底）")
                }
            } finally {
                if (!wasReady) WineSessionManager.clearPrefixBuildingIf(ctx.key)
            }

            // ---- 供给后续链（生态资产 + 注册表卫生 + 种子 + DXVK + 函数库） ----
            runPostChain(ctx)

            // ---- 虚拟桌面（-f）注册表 ----
            val vdOn = ctx.dmode == com.linbox.apps.containers.DisplayMode.F.id && ctx.resolution.isNotEmpty()
            PrefixRegistrySeeder.setVirtualDesktopRegistry(
                ctx.resolved, ctx.container, ctx.env,
                enable = vdOn, resolution = ctx.resolution
            ) { ctx.stamp(it) }
            val vdNote = when (ctx.dmode) {
                com.linbox.apps.containers.DisplayMode.F.id -> "虚拟桌面=注册表(-f)"
                com.linbox.apps.containers.DisplayMode.D.id,
                com.linbox.apps.containers.DisplayMode.V.id -> "虚拟桌面=explorer 包桌"
                else -> "无 wine 桌面（真全屏）"
            }
            if (ctx.resolution.isNotEmpty()) {
                ctx.stamp("显示模式 dmode=${ctx.dmode} 分辨率=${ctx.resolution}（X11 握手已写入；$vdNote）")
            } else if (ctx.dmode != com.linbox.apps.containers.DisplayMode.OFF.id) {
                ctx.stamp("显示模式 dmode=${ctx.dmode} 但未配置分辨率（跟随窗口）—— 请在容器设置选择虚拟分辨率")
            }

            // ---- tabtip 快路径净化（exe 缺席时 3 次存在性检查即返回） ----
            runCatching {
                PrefixRegistrySeeder.sanitizeTabtipAutostart(
                    ctx.resolved, ctx.container, ctx.env,
                    log = { ctx.stamp(it) }
                )
            }.onFailure { ctx.stamp("⚠ tabtip 自启动净化异常：${it.message}（不影响启动）") }
        }

        // ---- 尾部环境层（tuning + user：链路最后，可覆盖一切） ----
        if (ctx.isPrefixSession) {
            ctx.prefixStamp("前缀构建会话：保持 HODLL64/HODLL 仿真器注入（Wow64Install 段需 32 位 rundll32；剥离会导致 syswow64 为空）；本会话不拉 X11，收尾亦无 taskmgr —— 构建完成即就绪，可直接运行程序")
        }
        WineEnvBuilder.assemble(WineEnvBuilder.TAIL_LAYERS, ctx.envInput, ctx.env)

        return StageOutcome.Continue
    }

    /**
     * 前缀后续链（wineboot 会话退出后 / 游戏会话供给后共用）：
     * wineserver 确定性收尾 → system.reg 缺失自动重跑（box64 139 解释器
     * 兜底）→ /opt/prefix 生态资产 → 注册表卫生 → dosdevices/modeset/
     * 现代化外观 → DXVK 注入 → 函数库。
     *
     * v8.5：不再提供 taskmgr 收尾（旧版把“前缀就绪可视信号”弹在
     * X11 桌面窗口上 —— 前缀构建全程零 X11 后该窗口已不存在）。
     * v8.5.2：就绪可视信号恢复且可控 —— ExecStage 在本链结束后提示
     * “构建完成”并按容器显示设置（dmode/screen）拉起 X11 窗口启动
     * /opt/apps/tfm.exe（构建期仍全程无头）。
     */
    fun runPostChain(ctx: PipelineContext) {
        val resolved = ctx.resolved
        val container = ctx.container
        val env = ctx.env
        val prefixLog: (String) -> Unit = { line ->
            ctx.stamp(line)
            WineSessionManager.prefixLogLine(ctx.key, line)
        }

        // (-1) wineserver 确定性收尾 + system.reg 缺失自动重跑
        runCatching {
            if (WineServerUtils.isServerRunning(container.prefixPath)) {
                prefixLog("wineboot 会话收尾：wineserver 注册表缓存落盘（system.reg 探测前的确定性收尾）……")
                WineServerUtils.stop(resolved, container, env)
            }
        }.onFailure { prefixLog("警告: wineserver 收尾异常（${it.message}）—— 继续，system.reg 探测照常") }
        val systemReg = File(container.prefixPath, "system.reg")
        if (!systemReg.isFile) {
            prefixLog("前缀未就绪（system.reg 缺失）→ 自动重跑一次 wineboot -u 修复……")
            var rbCode = -1
            runCatching {
                val rbCmd = WineRuntime.wineCommand(resolved) + listOf("wineboot", "-u")
                val rb = NativeShellExecutor.create()
                    .setCommand(*rbCmd.toTypedArray())
                    .putEnv(env)
                    .putEnv("WINEDLLOVERRIDES", "mscoree=disabled")
                    .putEnv("WINEPREFIX", container.prefixPath)
                    // v8.5：补救重跑同样无头 —— 不剥 DISPLAY 的话这
                    // 条路径会把「正在更新配置」框弹到用户屏幕上
                    .dropEnv(*com.linbox.apps.containers.launch.env.EnvSupport.HEADLESS_DROP_KEYS)
                    .setWorkingDir(com.linbox.apps.containers.launch.env.EnvSupport.RUNTIME_DIR)
                    .onStdOut { prefixLog(it) }
                    .onStdErr { prefixLog(it) }
                    .exec()
                val finished = runCatching { rb.waitFor(300, TimeUnit.SECONDS) }.getOrDefault(false)
                if (!finished) {
                    runCatching { rb.stopAndWait(true, 10, TimeUnit.SECONDS) }
                    prefixLog("警告: wineboot 重试超时（300s），已终止 —— 前缀构建链继续（失败步骤下次启动自动重试）")
                } else {
                    rbCode = runCatching { rb.exitValue() }.getOrDefault(-1)
                    prefixLog(
                        "wineboot 重试结束（退出码=$rbCode，" +
                            "system.reg ${if (systemReg.isFile) "已生成 ✓" else "仍缺失 ✗"}）"
                    )
                }
            }.onFailure { prefixLog("警告: wineboot 重试异常: ${it.message}") }
            if (!systemReg.isFile && rbCode == 139 &&
                resolved.backend == ContainerBackend.BOX64
            ) {
                prefixLog("wineboot 重试段错误（139，box64 dynarec 地址空间布局型随机崩溃）→ 以 BOX64_DYNAREC=0（解释器模式）再兜底一次……")
                runCatching {
                    val rb2 = NativeShellExecutor.create()
                        .setCommand(*(WineRuntime.wineCommand(resolved) + listOf("wineboot", "-u")).toTypedArray())
                        .putEnv(env)
                        .putEnv("WINEDLLOVERRIDES", "mscoree=disabled")
                        .putEnv("WINEPREFIX", container.prefixPath)
                        .putEnv("BOX64_DYNAREC", "0")
                        // v8.5：解释器模式兜底同源无头（见上 rb 处注释）
                        .dropEnv(*com.linbox.apps.containers.launch.env.EnvSupport.HEADLESS_DROP_KEYS)
                        .setWorkingDir(com.linbox.apps.containers.launch.env.EnvSupport.RUNTIME_DIR)
                        .onStdOut { prefixLog(it) }
                        .onStdErr { prefixLog(it) }
                        .exec()
                    val finished2 = runCatching { rb2.waitFor(600, TimeUnit.SECONDS) }.getOrDefault(false)
                    if (!finished2) {
                        runCatching { rb2.stopAndWait(true, 10, TimeUnit.SECONDS) }
                        prefixLog("警告: 解释器模式 wineboot 兜底超时（600s），已终止 —— 下次启动自动重试")
                    } else {
                        prefixLog(
                            "解释器模式兜底结束（退出码=${runCatching { rb2.exitValue() }.getOrDefault(-1)}，" +
                                "system.reg ${if (systemReg.isFile) "已生成 ✓" else "仍缺失 ✗"}）" +
                                (if (!systemReg.isFile) " —— 建议换用新版 box64（LinBox CI 已构建 v0.4.4+，仓库 Projects/box64）" else "")
                        )
                    }
                }.onFailure { prefixLog("警告: 解释器模式兜底异常: ${it.message}") }
            }
        }

        // (0a) v8.3：前缀根打包资产自解（模板包携带的 drive_c/directx xz +
        //      system/user 注册表 hive；arm64ec 跳过 directx）—— 先于
        //      /opt/prefix 生态注入（用户模板 hive 是基底，生态 .reg 增量
        //      叠加在其上层）
        runCatching {
            PrefixAssetInflater.inflate(
                File(container.prefixPath), resolved, container, prefixLog
            )
        }.onFailure {
            ctx.stamp("警告: 前缀打包资产自解异常: ${it.message}（下次启动自动重试）")
        }

        // (0) /opt/prefix 生态预置资产（幂等）
        runCatching {
            OptPrefixAssets.bootstrap(resolved, container, env, prefixLog)
        }.onFailure {
            ctx.stamp("警告: /opt/prefix 预置资产注入异常: ${it.message}（下次启动自动重试）")
        }

        // (1) 注册表卫生（幂等）
        runCatching {
            PrefixMaintainer.sanitizeRegistryHygiene(ctx.appContext, resolved, container, env, prefixLog)
        }.onFailure {
            ctx.stamp("警告: 注册表卫生异常: ${it.message}（下次启动自动重试）")
        }

        // (2)-(6) 布局 / 显示模式虚拟化 / 现代化外观 / DXVK / 函数库
        run {
            PrefixLayout.ensureDosdevices(container) { ctx.stamp(it) }
            PrefixRegistrySeeder.ensureEmulateModeset(resolved, container, env) { ctx.stamp(it) }
            PrefixRegistrySeeder.seedModernLook(resolved, container, env) { ctx.stamp(it) }
            val dxvkTarSlot = container.dxvk != ContainerData.DXVK_AUTO &&
                container.dxvk != ContainerData.DXVK_OFF &&
                GuanliSupport.scanOpt("dxvk1").any { it.display == container.dxvk }
            runCatching {
                LinBoxTzstAssets.applyDxvkToContainer(
                    ctx.appContext,
                    File(container.prefixPath),
                    dxvkEnabled = container.dxvk != ContainerData.DXVK_OFF && !dxvkTarSlot,
                    wineArch = if (resolved.backend == ContainerBackend.ARM64EC) "aarch64" else "x86_64"
                ) { ctx.stamp(it) }
            }.onFailure {
                ctx.stamp("警告: DXVK 注入异常: ${it.message}（下次启动自动重试）")
            }
            runCatching {
                WineLibrary.ensureApplied(resolved, container, env) { ctx.stamp(it) }
            }.onFailure {
                ctx.stamp("警告: 函数库设置注入异常: ${it.message}（下次启动自动重试）")
            }
        }

        // (7) v8.5：前缀构建会话收尾 = 日志决策行；v8.5.2 起完成提示与
        //     tfm.exe 启动由 ExecStage 续接（构建无头不变，收尾才拉 X11）
        if (ctx.isPrefixSession) {
            prefixLog("解压与注册全部完成 —— 前缀就绪，容器可正常使用（存在 opt/apps/tfm.exe 时将按显示设置启动）")
        }
    }
}
