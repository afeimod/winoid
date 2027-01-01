package com.linbox.apps.containers.prefix

import com.linbox.apps.containers.ContainerBackend
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.JsonRegistry
import com.linbox.apps.containers.launcher.OptEcosystemSupport
import com.linbox.apps.containers.launcher.RegFileRegistry
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import com.linbox.apps.containers.launcher.NativeShellExecutor
import com.linbox.util.SafeFileOps
import com.termux.x11.controller.core.TarCompressorUtils
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import org.json.JSONArray

/**
 * /opt/prefix 生态预置资产注入（v8 重制，原 WineRegistry.bootstrapOptPrefix
 * 迁移 + 前缀模板体系的补充通道）。
 *
 * 生态包可在 /opt/prefix 下携带：drive_c/directx 归档（→ drive_c）、
 * start/（→ 开始菜单）、marlett.ttf（→ Fonts）、prefix 目录 *.json（JsonRegistry
 * 直写）+ user/system/fix-services.reg（RegFileRegistry 安卓原生解析 →
 * JSON 汇批直写，失败回退 [PrefixImport.regeditDirectImport]）、
 * fix-fonts 归档（→ windows）、apps/install.bat（运行库安装）、
 * dxvk1/ 最新归档（→ windows）。全部幂等（.linbox-opt-prefix 标记），
 * arm64ec 形态跳过 drive_c 与 directx 归档（v8.5.2：共享 /opt 生态的
 * 两个 xz 均为 x86 发行包内容，打进 arm64ec 前缀会破坏加载序）。
 */
object OptPrefixAssets {

    private fun marker(prefix: File) = File(prefix, ".linbox-opt-prefix")

    /**
     * 注入 /opt/prefix 预置资产（前缀就绪后调用；已注入/前缀未就绪 → true）。
     *
     * @return true 表示无需注入或注入完成。
     */
    fun bootstrap(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        val prefix = File(container.prefixPath)
        if (!File(prefix, "system.reg").isFile) {
            log("跳过 /opt/prefix 预置资产注入：前缀未就绪（system.reg 缺失）")
            val freeMb = runCatching { prefix.usableSpace / 1024 / 1024 }.getOrDefault(-1L)
            if (freeMb in 0..64) {
                log("→ 疑似根因：内部存储空间仅剩 ${freeMb}MB（前缀需写入上千个文件），请先清理空间再重建容器")
            }
            return true
        }
        if (marker(prefix).isFile) {
            log("/opt/prefix 已注入过（.linbox-opt-prefix 标记命中）—— 跳过重复注入")
            log("（如需重打注册表/资产：删除前缀内 .linbox-opt-prefix 标记或重建前缀）")
            return true
        }
        OptEcosystemSupport.ensure(resolved.wineDir, log)
        val root = EnvSupport.optRoot(resolved.wineDir)
        if (root == null) {
            log("跳过 /opt/prefix 预置资产注入：未检测到 /opt 生态")
            log("→ 探测明细: ${EnvSupport.optProbeReport(resolved.wineDir)}")
            log("→ 期望位置: /data/data/com.linbox/files/rootfs/opt/{conf,locale.conf,prefix,dxvk1} 或 wine 槽位目录内同名布局")
            return true
        }
        val pd = File(root, "prefix")
        if (!pd.isDirectory) {
            log("跳过 /opt/prefix 预置资产注入：$root 有 /opt 生态但无 prefix/ 目录（仅应用 conf/locale.conf）")
            return true
        }

        log("检测到 /opt/prefix 预置资产（${pd.absolutePath}），开始注入……")
        val driveC = File(prefix, "drive_c")
        val windows = File(driveC, "windows")

        val arm64ec = resolved.arch == WineRuntime.Arch.AARCH64 ||
            container.backend == ContainerBackend.ARM64EC

        // ① drive_c / directx 预置归档 —— v8.5.2：arm64ec **两个都跳过**。
        //    v8.3 曾让 arm64ec 仅跳 directx（"drive_c 照常解压"），用户
        //    2026-11-17 定稿：共享 rootfs 的 /opt/prefix/drive_c.tar.xz
        //    是 x86 发行包内容，打进 arm64ec 前缀同样破坏加载序 ——
        //    "arm64ec 应该跳过这个 drive_c.tar.xz 也没跳过"。现在
        //    arm64ec 前缀的 /opt 生态 drive_c/directx 预置解压全部跳过
        //    （前缀模板组件通道 [PrefixAssetInflater] 不受影响 —— 用户
        //    自打包的 arm64ec 安全内容照常解压）。
        if (arm64ec) {
            log("arm64ec 架构：跳过 drive_c.tar.xz 与 directx.tar.xz 预置解压（共享 /opt 生态为 x86 内容，会破坏 arm64ec 前缀加载序）")
        } else {
            extractOptArchive(pd, "drive_c", driveC, log)
            extractOptArchive(pd, "directx", driveC, log)
        }

        // ② 开始菜单
        val startDir = File(pd, "start")
        if (startDir.isDirectory) {
            val menu = File(driveC, "ProgramData/Microsoft/Windows/Start Menu")
            runCatching {
                menu.mkdirs()
                startDir.let { src ->
                    SafeFileOps.copyTree(src, menu).also {
                        if (!it) log("警告: 开始菜单复制未完成（部分文件失败）")
                    }
                }
                log("开始菜单快捷方式 → ${menu.absolutePath}")
            }.onFailure { log("警告: 开始菜单复制失败: ${it.message}") }
        }

        // ③ marlett 字体
        File(pd, "marlett.ttf").takeIf { it.isFile }?.let { src ->
            runCatching {
                File(windows, "Fonts").mkdirs()
                src.copyTo(File(windows, "Fonts/marlett.ttf"), overwrite = true)
                log("marlett.ttf → windows/Fonts")
            }.onFailure { log("警告: marlett.ttf 复制失败: ${it.message}") }
        }

        // ④ 注册表导入：a) prefix/*.json —— JsonRegistry 文本合并（零 wine
        //    进程）；b) user/system/fix-services.reg —— RegFileRegistry 安卓
        //    原生解析 → 汇批 JSON 直写；解析不了的文件回退 regedit 直导。
        val regTmpDir = File(prefix, ".linbox-regtmp")
        val regNames = listOf("user.reg", "system.reg", "fix-services.reg")
        runCatching {
            val jsonFiles = pd.listFiles { f ->
                f.isFile && f.name.endsWith(".json")
            }.orEmpty()
            for (jf in jsonFiles) {
                log("导入注册表(JSON): ${jf.name}")
                val err = JsonRegistry.applyJsonFile(
                    jf, prefix, resolved, container, env, log
                )
                if (err != null) log("警告: ${jf.name} JSON 直写失败（$err；继续其余步骤）")
                else log("导入注册表(JSON): ${jf.name} ✓（零 wine 进程）")
            }
        }.onFailure { log("警告: prefix/*.json 导入异常: ${it.message}（继续）") }
        run {
            val combined = JSONArray()
            val fallbacks = mutableListOf<File>()
            var parsedFiles = 0
            var totalSections = 0
            var totalValues = 0
            for (name in regNames) {
                val reg = File(pd, name)
                if (!reg.isFile) continue
                val outcome = RegFileRegistry.parseToEdits(
                    reg, RegFileRegistry.hiveHintFor(name), log
                )
                if (outcome.failure != null) {
                    log("警告: $name 安卓原生解析失败（${outcome.failure}）→ 回退 wine regedit 直接导入")
                    fallbacks.add(reg)
                    continue
                }
                for (k in 0 until outcome.edits.length()) {
                    combined.put(outcome.edits.get(k))
                }
                parsedFiles++
                totalSections += outcome.sections
                totalValues += outcome.values
                if (outcome.sections == 0) {
                    log("提示: $name 无可导入段（空文件/仅头行），跳过")
                }
                outcome.skipped.take(4).forEach { log("提示: $name 跳过 → $it") }
            }
            if (combined.length() > 0) {
                val err = JsonRegistry.apply(prefix, resolved, container, env, combined, log)
                if (err == null) {
                    log(
                        "导入注册表(安卓原生): $parsedFiles 个文件 / $totalSections 段 / " +
                            "$totalValues 值 → 前缀注册表直写 ✓（零 wine 进程）"
                    )
                } else {
                    log("警告: JSON 直写失败（$err）→ 全部 .reg 回退 wine regedit 直接导入")
                    fallbacks.clear()
                    regNames.forEach { n ->
                        File(pd, n).takeIf { it.isFile }?.let { fallbacks.add(it) }
                    }
                }
            }
            fallbacks.distinct().forEach { reg ->
                runCatching { PrefixImport.regeditDirectImport(resolved, container, env, reg, regTmpDir, log) }
                    .onFailure {
                        log("警告: regedit 直导 ${reg.name} 异常: ${it.message}（下次重建容器重试）")
                    }
            }
        }
        // ⑤c 注册表写完先收尾 wineserver（JSON 直写通道同样需要 ——
        //     wineboot 后 server 可能仍在，内存缓存回写会覆盖文件写入）
        runCatching {
            if (WineServerUtils.isServerRunning(container.prefixPath)) {
                log("注册表注入完成，收尾 wineserver（内存注册表缓存落盘）……")
                WineServerUtils.stop(resolved, container, env)
            }
        }

        // ⑤ fix-fonts 归档 → windows/
        extractOptArchive(pd, "fix-fonts", windows, log)

        // ⑤b 安装包自带运行库批处理（Physx/7-zip/VC++；无头静默跑，
        //     完后 wineserver -k 收尾落盘；arm64ec 跳过）
        val installBat = File(root, "apps/install.bat")
        if (installBat.isFile && arm64ec) {
            log("arm64ec 架构：跳过 install.bat 运行库安装（x86 运行库不适合 arm64 前缀）")
        } else if (installBat.isFile) {
            // v8.5：无头化 —— 旧版在 640x480 explorer 虚拟桌面里跑，
            // 构建期（同一张「构建中」卡片）屏幕上会闪 X11 桌面窗口；
            // 与 wineboot 同源剥离显示键，安装器窗口落在 null 驱动上
            // （静默安装不受影响），构建全程零 X11 窗口
            log("安装运行库（install.bat：Physx/7-zip/VC++，无头静默）……")
            runCatching {
                val cmd = NativeShellExecutor.create()
                    .setCommand(
                        *WineRuntime.wineCommand(resolved).toTypedArray(),
                        "start", "/unix", "/opt/apps/install.bat"
                    )
                    .putEnv(env)
                    .putEnv("WINEPREFIX", container.prefixPath)
                    .dropEnv(*EnvSupport.HEADLESS_DROP_KEYS)
                    .setWorkingDir(EnvSupport.RUNTIME_DIR)
                    .exec()
                val finished = runCatching { cmd.waitFor(600, TimeUnit.SECONDS) }.getOrDefault(false)
                if (!finished) {
                    runCatching { cmd.stopAndWait(true, 10, TimeUnit.SECONDS) }
                    log("警告: install.bat 执行超时（600s），已终止（继续其余步骤）")
                } else {
                    log("install.bat 执行结束（退出码 ${runCatching { cmd.waitFor() }.getOrDefault(-1)}）")
                }
                // 运行库装完立即收尾 wineserver，注册表落盘
                val serverBin = WineRuntime.hostToolBin(resolved, "wineserver")
                NativeShellExecutor.create()
                    .setCommand(serverBin.absolutePath, "-k")
                    .putEnv(env)
                    .putEnv("WINEPREFIX", container.prefixPath)
                    .setWorkingDir(EnvSupport.RUNTIME_DIR)
                    .exec()
                    .waitFor(15, TimeUnit.SECONDS)
            }.onFailure { log("警告: install.bat 执行异常: ${it.message}（继续）") }
        }

        // ⑥ dxvk（virgl 启用时跳过 —— 参考脚本同款条件）
        if (!File(root, "virgl/virgl-enabled").exists()) {
            val dxvkDir = File(root, "dxvk1")
            val archive = dxvkDir.takeIf { it.isDirectory }
                ?.listFiles { f ->
                    f.isFile && (
                        f.name.endsWith(".tar.gz") || f.name.endsWith(".tgz") ||
                            f.name.endsWith(".tar.xz") || f.name.endsWith(".txz") ||
                            f.name.endsWith(".tar")
                        )
                }
                ?.maxByOrNull { it.name }
            if (archive != null) {
                log("安装 dxvk: ${archive.name}")
                extractOptArchive(dxvkDir, archive.name, windows, log, explicit = archive.name)
            }
        }

        // ⑦ 收尾 wineserver 落盘注册表 —— 有存活 server 才动作
        runCatching {
            if (WineServerUtils.isServerRunning(container.prefixPath)) {
                val serverBin = WineRuntime.hostToolBin(resolved, "wineserver")
                NativeShellExecutor.create()
                    .setCommand(serverBin.absolutePath, "-k")
                    .putEnv(env)
                    .putEnv("WINEPREFIX", container.prefixPath)
                    .setWorkingDir(EnvSupport.RUNTIME_DIR)
                    .exec()
                    .waitFor(15, TimeUnit.SECONDS)
            }
        }

        // ⑧ 尾标记（.update-timestamp=disable 语义保留给生态包自带戳文件）
        runCatching { marker(prefix).writeText("applied=1\n") }
        log("/opt/prefix 预置资产注入完成")
        return true
    }

    /** 归档解压（候选扩展名探测；显式文件名可指定）。 */
    private fun extractOptArchive(
        dir: File,
        base: String,
        dest: File,
        log: (String) -> Unit,
        explicit: String? = null
    ) {
        val candidates = if (explicit != null) {
            listOf(File(dir, explicit))
        } else {
            listOf(".tar.xz", ".txz", ".tar").map { File(dir, "$base$it") }
        }
        val archive = candidates.firstOrNull { it.isFile } ?: return
        runCatching {
            val type = sniffTarType(archive)
                ?: run {
                    log("警告: ${archive.name} 魔数无法识别，跳过")
                    return
                }
            dest.mkdirs()
            val ok = TarCompressorUtils.extract(type, archive, dest)
            if (ok) {
                log("解压 ${archive.name} → ${dest.absolutePath}")
            } else {
                log("警告: ${archive.name} 解压失败（下次重建容器时重试）")
            }
        }.onFailure { log("警告: ${archive.name} 解压异常: ${it.message}") }
    }

    /** 魔数嗅探压缩类型。 */
    private fun sniffTarType(file: File): TarCompressorUtils.Type? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(6)
                val n = raf.read(head)
                val b = head.toList()
                when {
                    n >= 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte() ->
                        TarCompressorUtils.Type.GZIP
                    n >= 6 && b[0] == 0xfd.toByte() && b[1] == 0x37.toByte() &&
                        b[2] == 0x7a.toByte() && b[3] == 0x58.toByte() &&
                        b[4] == 0x5a.toByte() && b[5] == 0x00.toByte() ->
                        TarCompressorUtils.Type.XZ
                    n >= 4 && b[0] == 0x28.toByte() && b[1] == 0xb5.toByte() &&
                        b[2] == 0x2f.toByte() && b[3] == 0xfd.toByte() ->
                        TarCompressorUtils.Type.ZSTD
                    else -> {
                        raf.seek(257)
                        val magic = ByteArray(5)
                        val m = raf.read(magic)
                        if (m == 5 && String(magic) == "ustar") {
                            TarCompressorUtils.Type.PLAIN
                        } else null
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
