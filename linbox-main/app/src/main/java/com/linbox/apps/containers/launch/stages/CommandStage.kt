package com.linbox.apps.containers.launch.stages

import android.system.Os
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.util.SafeFileOps
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 命令阶段：argv 终装（外部存储零拷贝直读改写）→ 仙剑四兼容 → 命令
 * 构建（wine / wineserver / wineboot 特判 + 虚拟桌面包桌）→ CPU 亲和
 * （taskset 前缀包装）→ 工作目录（跟随 exe 所在目录）。
 */
object CommandStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "command"

    override fun run(ctx: PipelineContext): StageOutcome {
        val container = ctx.container

        // 外部存储零拷贝直读：exe 位于 /storage/emulated 等外部存储时按
        // 原路径直接启动，不复制任何文件 —— wine 经 Z: 盘 rootfs 入口
        // 直读游戏文件（PE 可执行段由 wine 的匿名内存回退加载）。
        val effectiveArgs = prepareNoexecDirectRead(ctx.argv, container) { ctx.stamp(it) }

        // 仙剑四 DXVK/FEX 兼容（命中 → 单核亲和联动）
        val pal4Hit = runCatching {
            EnvSupport.applyPal4Compat(
                ctx.env, effectiveArgs, container, { ctx.stamp(it) },
                arm64ec = ctx.resolved.backend == com.linbox.apps.containers.ContainerBackend.ARM64EC
            )
        }.getOrDefault(false)

        // 命令构建（wine / wineserver / wineboot 特判 + -d/-v explorer 包桌）
        val command0 = buildCommand(ctx.resolved, effectiveArgs, ctx.dmode, ctx.resolution)

        // CPU 亲和（taskset 前缀包装；cores 未配置时自动钉大核簇）
        val command = applyTasksetAffinity(command0, ctx.env, pal4Hit) { ctx.stamp(it) }

        // 工作目录跟随 exe 所在目录（DX9 等大量游戏按 CWD 相对路径找
        // media\ 等资源）
        val workingDir = resolveExeWorkingDir(effectiveArgs.firstOrNull(), container)
            ?: EnvSupport.HOME_DIR
        if (workingDir != EnvSupport.HOME_DIR) {
            ctx.stamp("工作目录=exe 所在目录 $workingDir（media 等相对路径可解析）")
        }

        ctx.command = command
        ctx.workingDir = workingDir
        ctx.stamp(
            "启动: ${command.joinToString(" ")}\n" +
                "环境: DISPLAY=${if (ctx.isPrefixSession) "（无头：已剥离，wineboot 零弹窗）" else ctx.env["DISPLAY"]} WINEPREFIX=${ctx.env["WINEPREFIX"]} " +
                "HOME=${ctx.env["HOME"]} LANG=${ctx.env["LANG"]}"
        )
        return StageOutcome.Continue
    }

    // ------------------------------------------------------------------
    // 命令构建
    // ------------------------------------------------------------------

    /** wine / wineserver / wineboot 特判 + -d/-v 虚拟桌面包桌。 */
    fun buildCommand(
        resolved: WineRuntime.Resolved,
        wineArgs: List<String>,
        dmode: String,
        resolution: String
    ): List<String> {
        val first = wineArgs.firstOrNull()
        if (first == "wineserver") {
            val bin = WineRuntime.hostToolBin(resolved, first)
            return WineRuntime.hostCommand(resolved, bin) + wineArgs.drop(1)
        }
        val cmd = WineRuntime.wineCommand(resolved)
        if (first == "wineboot") {
            // v8.5：无头直跑 —— 不再包 explorer /desktop 虚拟桌面。
            // 旧包装把 wineboot 关进 X11 桌面窗口：构建期在用户屏幕上拉
            // 出 explorer 桌面 + 「正在更新 Wine 配置」对话框（用户实测
            // 2026-11-17 截图实锤）；配合 ExecStage 的 DISPLAY 硬剥离，
            // 构建全程零 X11 窗口，进度全部走 App 内置构建卡片/日志。
            return cmd + wineArgs
        }
        if ((dmode == "d" || dmode == "v") && resolution.isNotEmpty()) {
            return cmd + listOf("explorer", "/desktop=shell,$resolution") + wineArgs
        }
        return cmd + wineArgs
    }

    // ------------------------------------------------------------------
    // CPU 亲和
    // ------------------------------------------------------------------

    private var tasksetProbe: Pair<String, Boolean>? = null

    /** taskset 前缀包装（PRIMARY_CORES → cores= → 自动大核簇 → pal4 单核）。 */
    fun applyTasksetAffinity(
        command: List<String>,
        env: Map<String, String>,
        pal4AutoSingleCore: Boolean,
        log: (String) -> Unit
    ): List<String> {
        var cores = env["PRIMARY_CORES"]?.trim().orEmpty()
        if (cores.isEmpty() && pal4AutoSingleCore) {
            cores = "0"
            log("仙剑四兼容：未配置 cores，本次自动单核（多核竞态崩溃规避，CPU核心 页可改回）")
        }
        if (cores.isEmpty()) {
            val autoBig = EnvSupport.autoPrimaryCores()
            if (autoBig.isNotEmpty()) {
                cores = autoBig.joinToString(",")
                log("CPU 亲和默认开启：未配置 cores，自动钉大核簇 cpu$cores（/sys cpufreq 探测；容器「CPU核心」页可改回）")
            }
        }
        if (cores.isEmpty()) return command
        val total = Runtime.getRuntime().availableProcessors()
        val parsed = EnvSupport.parseCoreSpec(cores)
            .filter { it in 0 until total }.distinct().sorted()
        if (parsed.isEmpty()) {
            log("PRIMARY_CORES=$cores 无有效核心号（设备共 $total 核），跳过核绑定")
            return command
        }
        val probe = probeTaskset()
        if (probe == null) {
            log("PRIMARY_CORES=$cores 但未找到可用 taskset（rootfs/system 均无），跳过核绑定 —— 保持系统调度")
            return command
        }
        val (tasksetBin, supportsCList) = probe
        val finalCmd = if (supportsCList) {
            listOf(tasksetBin, "-c", parsed.joinToString(",")) + command
        } else {
            var mask = 0L
            parsed.forEach { mask = mask or (1L shl it) }
            listOf(tasksetBin, java.lang.Long.toHexString(mask)) + command
        }
        log(
            "核绑定: taskset ${if (supportsCList) "-c ${parsed.joinToString(",")}" else "mask=${EnvSupport.formatCoreSpec(parsed)}"}" +
                "（cores=$cores，wine 及全部子进程继承；taskset=$tasksetBin）"
        )
        return finalCmd
    }

    private fun probeTaskset(): Pair<String, Boolean>? {
        tasksetProbe?.let { return it }
        val candidates = listOf(
            File("${ContainerManager.ROOTFS_ROOT}/usr/bin/taskset"),
            File("${ContainerManager.ROOTFS_ROOT}/usr/local/bin/taskset"),
            File("/system/bin/taskset")
        )
        val bin = candidates.firstOrNull { it.isFile && it.canExecute() } ?: return null
        val trueBin = listOf(File("/system/bin/true"), File("/system/bin/id"))
            .firstOrNull { it.isFile && it.canExecute() }
        var supportsC = false
        if (trueBin != null) {
            supportsC = runCatching {
                val p = ProcessBuilder(bin.absolutePath, "-c", "0", trueBin.absolutePath)
                    .start()
                val ok = p.waitFor(3, TimeUnit.SECONDS)
                ok && p.exitValue() == 0
            }.getOrDefault(false)
        }
        val result = bin.absolutePath to supportsC
        tasksetProbe = result
        return result
    }

    // ------------------------------------------------------------------
    // 外部存储直读与工作目录
    // ------------------------------------------------------------------

    /** exe 所在目录（Unix 路径直取父目录 / Windows 盘符经 dosdevices 映射）。 */
    fun resolveExeWorkingDir(exe: String?, container: ContainerData): File? {
        if (exe == null) return null
        val p = exe.trim()
        if (p.isEmpty()) return null
        if (p.startsWith("/")) {
            return File(p).parentFile?.takeIf { it.isDirectory }
        }
        val winPath = Regex("^([A-Za-z]):[\\\\/](.*)$").find(p) ?: return null
        val drive = winPath.groupValues[1].lowercase() + ":"
        val rest = winPath.groupValues[2].replace('\\', '/')
        val base = File(File(container.prefixPath, "dosdevices"), drive)
        if (!base.isDirectory) return null
        if (rest.isBlank()) return base
        return File(base, rest).parentFile?.takeIf { it.isDirectory } ?: base
    }

    /** 外部存储路径是否位于 noexec 挂载（/proc/self/mounts 最长前缀匹配）。 */
    fun isNoexecPath(path: String): Boolean {
        return try {
            val target = File(path).absolutePath
            var bestLen = -1
            var noexec = false
            File("/proc/self/mounts").readLines().forEach { line ->
                val parts = line.split(' ')
                if (parts.size >= 4) {
                    val mnt = unescapeMountPath(parts[1])
                    val isPrefix = target == mnt || target.startsWith("$mnt/")
                    if (isPrefix && mnt.length > bestLen) {
                        bestLen = mnt.length
                        noexec = parts[3].split(',').any { it == "noexec" }
                    }
                }
            }
            bestLen >= 0 && noexec
        } catch (_: Exception) {
            false
        }
    }

    private fun unescapeMountPath(s: String): String =
        s.replace("\\040", " ").replace("\\011", "\t").replace("\\134", "\\")

    /** 外部存储 Unix 路径 → Z: 盘 DOS 路径改写（dosdevices 已有直读盘则不改）。 */
    fun normalizeStorageExePath(
        unixPath: String,
        container: ContainerData,
        log: (String) -> Unit
    ): String? {
        if (!unixPath.startsWith("/storage/") && !unixPath.startsWith("/sdcard/")) return null

        val dd = File(File(container.prefixPath), "dosdevices")
        if (dd.isDirectory) {
            dd.listFiles().orEmpty().forEach { drive ->
                if (drive.name.matches(Regex("^[a-z]:$"))) {
                    val target = runCatching { Os.readlink(drive.absolutePath) }.getOrNull()
                    if (target != null && target.startsWith("/") &&
                        (unixPath == target || unixPath.startsWith("$target/"))
                    ) return null
                }
            }
        }

        val zLink = File(dd, "z:")
        val zTarget = runCatching { Os.readlink(zLink.absolutePath) }.getOrNull()
        if (zTarget != ContainerManager.ROOTFS_ROOT) return null
        val prefix = if (unixPath.startsWith("/storage/")) {
            if (!File(ContainerManager.ROOTFS_ROOT, "storage").exists()) return null
            "/storage"
        } else {
            if (!File(ContainerManager.ROOTFS_ROOT, "sdcard").exists()) return null
            "/sdcard"
        }
        val dos = "Z:" + unixPath.removePrefix(prefix).replace('/', '\\')
        log("外部存储路径改写: $unixPath → $dos（Z: 盘 rootfs 入口直达，零拷贝）")
        return dos
    }

    /** 外部存储 exe 直读预检 + 旧版执行区残留清理。 */
    fun prepareNoexecDirectRead(
        wineArgs: List<String>,
        container: ContainerData,
        log: (String) -> Unit
    ): List<String> {
        val exePath = wineArgs.firstOrNull()?.trim() ?: return wineArgs
        if (!exePath.startsWith("/")) return wineArgs
        val exeFile = File(exePath)
        if (!exeFile.isFile) return wineArgs
        val onExternalStorage = exePath.startsWith("/storage/") || exePath.startsWith("/sdcard/")
        if (!onExternalStorage) return wineArgs

        val srcDir = exeFile.parentFile ?: return wineArgs

        val effectiveArgs = normalizeStorageExePath(exePath, container, log)?.let { dos ->
            listOf(dos) + wineArgs.drop(1)
        } ?: wineArgs

        runCatching {
            if (!srcDir.canRead()) {
                log("警告: 无外部存储读权限（$srcDir 不可读）—— 直读模式需要「所有文件访问」权限")
                log("→ Android 设置 → 应用 → LinBox → 权限 → 允许管理所有文件，授权后重试")
                log("→ 无权限时 wine 打不开游戏文件（media/资源错误正由此而来）")
            } else {
                log("外部存储零拷贝直读: $srcDir（exe/dll/数据件全部原地直读，无任何复制；noexec=${isNoexecPath(exePath)}）")
            }

            val legacyDirs = listOf(
                File(File(File(ContainerManager.ROOTFS_ROOT, "home/.linbox/games"), container.name), srcDir.name),
                File(File(File(ContainerManager.CONTAINERS_ROOT, container.name), "games"), srcDir.name)
            )
            legacyDirs.forEach { legacy ->
                if (legacy.exists()) {
                    val bytes = runCatching {
                        legacy.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    }.getOrDefault(0L)
                    if (SafeFileOps.deleteTree(legacy)) {
                        log("已清理旧版执行区残留 ${legacy.path}（释放约 ${bytes / 1024 / 1024}MB）")
                        runCatching {
                            legacy.parentFile
                                ?.takeIf { it.isDirectory && it.list().orEmpty().isEmpty() }
                                ?.delete()
                        }
                    }
                }
            }

            log("→ 以原路径启动: $exeFile")
            log("→ 若游戏报 noexec/media 错误：请用含 0011/0014 系列补丁的新 CI 重装 wine 包（匿名内存回退；arm64ec 原生执行必需）")
        }.onFailure {
            log("警告: 直读预检异常（${it.message ?: it.javaClass.simpleName}）—— 仍按原路径启动")
        }
        return effectiveArgs
    }
}
