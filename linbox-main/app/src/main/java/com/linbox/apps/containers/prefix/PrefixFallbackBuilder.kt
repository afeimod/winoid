package com.linbox.apps.containers.prefix

import android.system.Os
import com.linbox.apps.containers.ContainerBackend
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.NativeShellExecutor
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * wineboot 回退构建器（v8 重制）—— 模板缺失时的兜底路径（保留原
 * initializePrefixIfNeeded 的全部实战防线），以及加载器冒烟测试 /
 * 挂死现场取证（挂死诊断三件套）。
 *
 * 与旧版的行为差异：
 *  - v8.3（用户：“构建前缀为何还是老的构建方式，快速构建是不需要
 *    运行 x11 界面的”）—— 无头快速构建：不再包 explorer /desktop
 *    虚拟桌面；mscoree/gecko 双禁用后 wineboot 弹窗源清零；
 *  - v8.5（用户实测截图：构建中仍弹「正在更新 Wine 配置」对话框）——
 *    根因补刀：会话 env 的 DISPLAY=:1 没剥，wineboot 自身进度框照弹。
 *    本版对 wineboot 执行硬删 DISPLAY/XAUTHORITY/WAYLAND_DISPLAY
 *    （dropEnv 晚于 putEnv），winex11 初始化失败回落 null 显示驱动，
 *    全程零 X11 窗口；
 *  - 构建成功后调用 [PrefixPackWriter.snapshotGolden] 把成品前缀快照成
 *    设备黄金模板 —— 同 wine 指纹的**下一个容器**起全部走模板秒开，
 *    wineboot 全量构建在本机最多发生一次。
 */
object PrefixFallbackBuilder {

    /** wineboot 总超时（分钟/次）。 */
    private const val TIMEOUT_MIN = 15L

    /** 连续静默看门狗（分钟；取证不杀）。 */
    private const val WATCHDOG_SILENCE_MIN = 4L

    private val smokeTested = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /**
     * wineboot 无头快速构建前缀（有界 + 重试 + 看门狗 + 退出码解读）。
     *
     * v8.3：不再包 explorer /desktop 虚拟桌面 —— wineboot 本身不需要
     * X11 界面（mono/gecko 已由 WINEDLLOVERRIDES 双禁用，全程无弹窗），
     * 免去拉起 explorer.exe 桌面进程的开销与 X11 窗口干扰，构建更快。
     *
     * @param vdResolution 仅保留签名兼容（无头构建不消费）。
     * @return true 构建成功（system.reg 落盘）。
     */
    fun build(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        vdResolution: String,
        log: (String) -> Unit
    ): Boolean {
        log("模板不可用 → wineboot 无头快速构建（有界 ${TIMEOUT_MIN} 分钟 × 2 次 + 静默看门狗；DISPLAY 已剥离 + 不启动 X11 桌面 + mono/gecko 已禁用，全程零弹窗）")
        return try {
            if (!loaderSmokeTest(resolved, container, env, log)) {
                log("→ 加载器冒烟测试未通过，已放弃 wineboot（结论见上；请先解决该问题再重建容器）")
                return false
            }
            // v8.3：无头直跑 wineboot -u —— 不再包 explorer /desktop 虚拟桌面
            //（旧方式要在 X11 里开一个 wine 桌面窗口，既慢又干扰；
            // mscoree/gecko 双禁用后 wineboot 全程无 GUI，无需任何桌面）
            val cmdPrefix = WineRuntime.wineCommand(resolved)
            var lastCode = -1
            for (attempt in 1..2) {
                val lastOutputAt = AtomicLong(System.currentTimeMillis())
                val watchdog = Thread({
                    while (true) {
                        try { Thread.sleep(30_000L) } catch (_: InterruptedException) { return@Thread }
                        if (File(container.prefixPath, "system.reg").isFile) return@Thread
                        if (System.currentTimeMillis() - lastOutputAt.get() >= WATCHDOG_SILENCE_MIN * 60_000L) {
                            log("wineboot 已 $WATCHDOG_SILENCE_MIN 分钟连续无任何输出且 system.reg 未落盘 ——")
                            log("（无头构建无弹窗等待；疑似挂死）提前抓取进程现场：")
                            dumpWineHangSnapshot(resolved, container, log)
                            return@Thread
                        }
                    }
                }, "linbox-prefix-watchdog").apply { isDaemon = true; start() }
                val executor = NativeShellExecutor.create()
                    .setCommand(*cmdPrefix.toTypedArray(), "wineboot", "-u")
                    .putEnv(env)
                    // v8.3：mscoree + gecko 双禁用（旧版只禁 mscoree，gecko
                    // 安装器仍可能弹窗等待）；winedbg=d 为 Android 沙箱默认
                    .putEnv("WINEDLLOVERRIDES", "mscoree,gecko=d;winedbg=d")
                    .putEnv("WINEPREFIX", container.prefixPath)
                    // v8.5：无头硬剥离 DISPLAY 等显示键 —— v8.3 只禁了
                    // mono/gecko 弹窗，但 env 里的 DISPLAY=:1 仍会让
                    // wineboot 弹「正在更新 Wine 配置」进度框（游戏会话
                    // 内弹到游戏画面上）；dropEnv 晚于 putEnv 生效，硬删。
                    .dropEnv(*EnvSupport.HEADLESS_DROP_KEYS)
                    .setWorkingDir(EnvSupport.RUNTIME_DIR)
                    .onStdOut { lastOutputAt.set(System.currentTimeMillis()); log(it) }
                    .onStdErr { lastOutputAt.set(System.currentTimeMillis()); log(it) }
                    .exec()
                val finished = runCatching {
                    executor.waitFor(TIMEOUT_MIN, TimeUnit.MINUTES)
                }.getOrDefault(false)
                watchdog.interrupt()
                if (!finished) {
                    dumpWineHangSnapshot(resolved, container, log)
                    runCatching { executor.stopAndWait(true, 10, TimeUnit.SECONDS) }
                    lastCode = -1
                    log("wineboot 第 ${attempt} 次超时（>${TIMEOUT_MIN} 分钟无退出），已强制结束" +
                        if (attempt == 1) "，清残留后重试一次…" else "")
                    log("→ 典型原因：残留/冻结的 wineserver 使客户端阻塞在握手（自动硬清理）/ 提示框等待确认 / 早期初始化崩溃；请把本窗口日志反馈给开发者")
                } else {
                    lastCode = runCatching { executor.waitFor() }.getOrDefault(-1)
                }
                if (File(container.prefixPath, "system.reg").isFile) break
                if (lastCode == 0) break
                if (lastCode != 0 && finished) {
                    log("wineboot 第 ${attempt} 次退出码 $lastCode（前缀 system.reg 未落盘）" +
                        if (attempt == 1) "，重试一次…" else "")
                    when (lastCode) {
                        159 -> log("→ 159 = SIGSYS：fsync 的 futex_waitv 能力探测被 Android seccomp 击杀 —— 旧包无 __ANDROID__ 守卫，请用新 CI 重编")
                        139 -> log("→ 139 = SIGSEGV：loader/早期初始化段错误（贴日志给开发者）")
                        126, 127 -> log("→ $lastCode = 可执行体无法启动（box64/wine 路径或权限问题）")
                    }
                }
                if (attempt == 1) {
                    runCatching {
                        WineServerUtils.ensureCleanBeforeStart(resolved, container, env, log = { log(it) })
                    }
                }
            }
            if (lastCode == 0 || File(container.prefixPath, "system.reg").isFile) {
                log("wineboot 构建完成（前缀 system.reg 已落盘）")
                // 黄金模板快照：同 wine 指纹的下一个容器秒开
                runCatching { PrefixPackWriter.snapshotGolden(resolved, container, log) }
                    .onFailure { log("⚠ 黄金模板快照失败：${it.message}（不影响本容器，仅后续容器仍需 wineboot）") }
                true
            } else {
                log("wineboot 构建失败（退出码 $lastCode，159=SIGSYS/旧包fsync、1=加载失败、-1=超时强杀）")
                log("→ 请用新 CI 构建的 wine 包（fsync 守卫 + 自包含依赖库 + noexec 回退补丁）后重建容器")
                false
            }
        } catch (e: Exception) {
            log("wineboot 初始化异常：${e.message}")
            false
        }
    }

    // ------------------------------------------------------------------
    // 加载器冒烟测试
    // ------------------------------------------------------------------

    /**
     * 加载器冒烟测试（wine --version 60s 探活；持久标记 + 内存缓存双
     * 幂等，只缓存成功结果）。失败不拦截（异常 ≠ loader 坏）。
     */
    internal fun loaderSmokeTest(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit
    ): Boolean {
        val cacheKey = "${resolved.wineDir.absolutePath}|${resolved.backend.id}|${container.name}"
        smokeTested[cacheKey]?.let { return it }
        val sm = File(resolved.wineDir, ".linbox-smoketest-ok")
        val wantMtime = runCatching { resolved.wineBinary.lastModified() }.getOrDefault(-1L)
        if (sm.isFile && wantMtime > 0) {
            val recorded = runCatching { sm.readText().trim().toLongOrNull() }.getOrNull()
            if (recorded == wantMtime) {
                smokeTested[cacheKey] = true
                log("加载器冒烟测试: 持久标记命中（wine 主程序未变化，免重测）")
                return true
            }
        }
        log("加载器冒烟测试: ${WineRuntime.wineCommand(resolved).joinToString(" ")} --version …")
        val testEnv = LinkedHashMap(env)
        testEnv.remove("WINELOADERNOEXEC")
        val output = StringBuilder()
        return try {
            val executor = NativeShellExecutor.create()
                .setCommand(*WineRuntime.wineCommand(resolved).toTypedArray(), "--version")
                .putEnv(testEnv)
                .putEnv("WINEPREFIX", container.prefixPath)
                .setWorkingDir(EnvSupport.RUNTIME_DIR)
                .onStdOut { synchronized(output) { output.append(it).append('\n') } }
                .onStdErr { synchronized(output) { output.append(it).append('\n') } }
                .exec()
            val finished = runCatching {
                executor.waitFor(60, TimeUnit.SECONDS)
            }.getOrDefault(false)
            val code = runCatching { executor.waitFor() }.getOrDefault(-1)
            val text = synchronized(output) { output.toString().trim() }
            val ok = finished && code == 0 && text.isNotEmpty()
            if (ok) {
                log("加载器正常: ${text.lineSequence().first().take(60)}")
            } else if (!finished) {
                runCatching { executor.stopAndWait(true, 5, TimeUnit.SECONDS) }
                log("加载器冒烟测试超时（60 秒无退出）—— loader 本身挂死，非 wineboot 逻辑问题")
                log("→ 高度可疑：wine ≤10 树（proton_8/9/10 等）的 wine-preloader 预加载器交接（启动链已停用 bin/*-preloader，若仍挂请发回下方现场）；hangover-10.18+/wine-11 树无此路径")
                dumpWineHangSnapshot(resolved, container, log)
            } else {
                log("加载器冒烟测试失败: 退出码 $code，输出：${if (text.isEmpty()) "（无任何输出）" else text.take(400)}")
                when (code) {
                    159 -> log("→ 159 = SIGSYS：fsync futex_waitv 探测被 seccomp 击杀（旧包无 __ANDROID__ 守卫；探测改写通常已免重编根治，若仍出现请反馈）")
                    139 -> log("→ 139 = SIGSEGV：loader 段错误")
                    126, 127 -> log("→ $code = 可执行体无法启动（路径/权限）")
                    else -> {
                        if (text.isEmpty()) {
                            log("→ 秒退且无输出：box64/wine loader 阶段阵亡 —— 两类高发：①旧包缺 lib/x86_64-bionic 依赖闭包（box64 \"Symbol shm_open not found\"，stderr 常被丢失）；②wine-preloader 预加载器在 box64 仿真下跑不通（启动链已停用）。仍需重编时请用新 CI（闭包 + 探测守卫 + 预加载器禁用）")
                        }
                    }
                }
            }
            // 只缓存成功结果：失败不缓存（用户重装/重编 wine 包后下次自动重测）
            if (ok) {
                smokeTested[cacheKey] = true
                if (wantMtime > 0) {
                    runCatching { sm.writeText(wantMtime.toString()) }
                }
            }
            ok
        } catch (e: Exception) {
            log("加载器冒烟测试异常: ${e.message}")
            // 异常不代表 loader 坏（可能是执行器问题）—— 放行，让 wineboot 自己给证据
            true
        }
    }

    // ------------------------------------------------------------------
    // 挂死现场取证
    // ------------------------------------------------------------------

    /**
     * wine 挂死现场取证（/proc 进程扫描 + wineserver 目录 + 各线程
     * wchan；只取证不杀进程）。
     */
    internal fun dumpWineHangSnapshot(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        log: (String) -> Unit
    ) {
        runCatching {
            val markers = listOf(
                resolved.wineDir.absolutePath,
                container.prefixPath,
                "wineboot", "wineserver", "explorer.exe",
                "services.exe", "winedevice.exe", "plugplay.exe", "start.exe"
            )
            val procs = File("/proc").listFiles { f -> f.name.toIntOrNull() != null }
                .orEmpty().mapNotNull { proc ->
                    val cmdline = runCatching {
                        File(proc, "cmdline").readText().replace('\u0000', ' ').trim()
                    }.getOrNull() ?: return@mapNotNull null
                    if (markers.any { cmdline.contains(it) }) proc to cmdline else null
                }
            val serverRoot = File(container.prefixPath, ".wineserver")
            if (serverRoot.isDirectory) {
                val subdirs = serverRoot.listFiles()?.filter { it.isDirectory } ?: emptyList()
                log("wineserver 目录: ${serverRoot.absolutePath}（${subdirs.size} 个 server 会话目录）")
                for (dir in subdirs) {
                    val sock = File(dir, "socket").exists()
                    val lock = File(dir, "lock").exists()
                    log("    ${dir.name}: socket=${if (sock) "存在" else "无"} lock=${if (lock) "存在" else "无"}")
                }
            } else {
                log("wineserver 目录: 不存在（$serverRoot —— 客户端将拉起全新 server）")
            }
            if (procs.isEmpty()) {
                log("挂死现场: 未找到 wine 相关进程（可能已退出/被杀）")
                return
            }
            log("挂死现场（${procs.size} 个 wine 相关进程；R=运行 S=睡眠 D=IO阻塞 Z=僵尸）:")
            for ((proc, cmdline) in procs) {
                val state = runCatching {
                    File(proc, "stat").readText().split(" ").getOrNull(2) ?: "?"
                }.getOrDefault("?")
                log("  pid=${proc.name} state=$state cmd=${cmdline.take(120)}")
                if (cmdline.contains("wineserver")) {
                    val cwd = runCatching { Os.readlink("/proc/${proc.name}/cwd") }.getOrNull()
                    if (cwd != null) log("    wineserver cwd=$cwd")
                }
                val tasks = runCatching {
                    File(proc, "task").listFiles { f -> f.name.toIntOrNull() != null }
                }.getOrNull() ?: continue
                for (task in tasks.take(24)) {
                    val tid = task.name
                    val tState = runCatching {
                        File(task, "stat").readText().split(" ").getOrNull(2) ?: "?"
                    }.getOrDefault("?")
                    val wchan = runCatching {
                        File(task, "wchan").readText().trim().ifEmpty { "?" }
                    }.getOrDefault("?")
                    log("    tid=$tid state=$tState wchan=$wchan")
                }
            }
        }
    }
}
