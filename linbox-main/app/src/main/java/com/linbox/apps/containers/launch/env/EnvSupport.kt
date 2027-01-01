package com.linbox.apps.containers.launch.env

import android.content.Context
import com.linbox.apps.containers.Box64Preset
import com.linbox.apps.containers.ContainerLangs
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.launcher.FexConfSupport
import com.linbox.apps.containers.launcher.WineRuntime
import java.io.File

/**
 * rootfs 环境白名单构建基础层（v8 前缀/启动架构重制，自旧 WineEnvironment 演化）。
 *
 * 职责：提供启动链与外部模块（WineServerUtils / WineLibrary / GuanliSupport /
 * ApkConfStore / OptEcosystemSupport / 容器 UI）共用的**基础环境变量构建**与
 * 「/opt 生态配置 IO」。会话级的环境**叠加顺序**（base → GPU → ICD → box64 →
 * compat → fex → perf → dxvk → optConf → tuning → user）由
 * [WineEnvBuilder] 以分层方式编排，本对象只提供各层的内容实现。
 *
 * 隔离原则不变：App 一次性构建 rootfs 视角的完整白名单，经
 * NativeShellExecutor 的 ProcessBuilder environment() 直接写入子进程 ——
 * wine 看到的环境与终端会话完全无关（LD_PRELOAD 劫持、Termux lib 污染、
 * 残留 DISPLAY 连错 X 等串扰从结构上根除）。
 */
object EnvSupport {

    private val RFS_ROOT = ContainerManager.ROOTFS_ROOT
    private val RFS_USR = "$RFS_ROOT/usr"
    private val APP_PREFIX = ContainerManager.APP_PREFIX

    /**
     * 无头构建环境剥离键（v8.5）。
     *
     * wineboot 是纯命令行构建动作，不需要任何显示服务；环境里只要
     * 有 DISPLAY，wineboot 就会在 X11 上弹「正在更新位于 … 的 Wine
     * 配置」进度对话框（v8.3 只禁了 mono/gecko 弹窗、去了 explorer
     * 包桌，但会话 env 的 DISPLAY=:1 仍把该对话框带回来）。所有
     * wineboot 执行点（构建会话 / 回退构建 / 增量更新 / 补救重跑）
     * 必须经 NativeShellExecutor.dropEnv 硬删这三个键 —— 剥离后
     * winex11 驱动初始化失败、win32u 回落 null 显示驱动，wineboot
     * 全程零 GUI（CI 无头构建同一语义）。
     */
    val HEADLESS_DROP_KEYS = arrayOf("DISPLAY", "XAUTHORITY", "WAYLAND_DISPLAY")

    /**
     * 系统库直通目录（rootfs/usr/lib/linbox-syslibs）。
     *
     * rootfs 的 libandroid-stub 代理桩 libbinder_ndk.so（无 DT_SONAME，
     * targetSdk>=23 时 bionic 不做 basename 回退）会在 LD_LIBRARY_PATH 里
     * 遮蔽 /system/lib64 真身，wine dlopen wrapper 栈 ICD 时 verneed 子依赖
     * 按 soname 匹配落空 → ICD 被忽略 → "Found no drivers!"。直通目录内放
     * 指向真身的 symlink（带正确 soname + verdef）并前插 LD_LIBRARY_PATH。
     *
     * @return 直通目录路径；系统库缺失时 null（零动作）。
     */
    private fun ensureSyslibPassthrough(): String? {
        if (!File("/system/lib64/libbinder_ndk.so").isFile) return null
        val dir = File("$RFS_USR/lib/linbox-syslibs")
        val names = listOf(
            "libbinder_ndk.so", "libnativewindow.so", "libhardware.so",
            "libsync.so", "libcutils.so"
        )
        var made = 0
        if (dir.isDirectory || dir.mkdirs()) {
            for (n in names) {
                val target = File("/system/lib64/$n")
                if (!target.isFile) continue
                val link = File(dir, n)
                // 链接就位且指向不变 → 零动作（避免每次启动重做 5 个链接的写放大）
                val linkPath = link.toPath()
                val targetPath = java.nio.file.Paths.get("/system/lib64/$n")
                val healthy = java.nio.file.Files.isSymbolicLink(linkPath) &&
                    runCatching {
                        java.nio.file.Files.readSymbolicLink(linkPath) == targetPath
                    }.getOrDefault(false)
                if (healthy) { made++; continue }
                runCatching {
                    if (link.exists() || link.isSymlinkSafe()) link.delete()
                    java.nio.file.Files.createSymbolicLink(linkPath, targetPath)
                    made++
                }
            }
        }
        return if (made > 0) dir.absolutePath else null
    }

    /** File 符号链接存在性判断（不跟随目标；ls -l 语义）。 */
    private fun File.isSymlinkSafe(): Boolean = runCatching {
        java.nio.file.Files.isSymbolicLink(toPath())
    }.getOrDefault(false)

    /** 容器运行的家目录（rootfs home）。 */
    val HOME_DIR = File("$RFS_ROOT/home")

    /** XDG_RUNTIME_DIR / TMPDIR（rootfs 自管 tmp）。 */
    val RUNTIME_DIR = File("$RFS_USR/tmp")

    // ------------------------------------------------------------------
    // 1) 基础环境
    // ------------------------------------------------------------------

    /**
     * 构建 rootfs 基础环境（不含 WINEPREFIX / 音频 / GPU / box64 ——
     * 那些由 [WineEnvBuilder] 的对应层叠加）。
     */
    fun buildBaseEnv(container: ContainerData, wineDir: File): Map<String, String> {
        val env = LinkedHashMap<String, String>()

        // 前缀 / 临时目录 / 家目录 → rootfs 自己的一套
        env["PREFIX"] = RFS_USR
        env["TMPDIR"] = RUNTIME_DIR.absolutePath
        env["HOME"] = HOME_DIR.absolutePath
        env["XDG_RUNTIME_DIR"] = RUNTIME_DIR.absolutePath
        env["XDG_CONFIG_HOME"] = "$RFS_ROOT/home/.config"
        env["XDG_CACHE_HOME"] = "$RFS_ROOT/home/.cache"
        env["XDG_DATA_HOME"] = "$RFS_ROOT/home/.local/share"

        // 语言三档判定：显式语言档直接用；auto（显式选择"跟随 /opt/locale.conf"）
        // 读生态包 locale.conf，无则兜底；其余（旧容器/非法值）→ zh_CN.UTF-8。
        // bionic 无 locale 数据，wine 界面语言由 ntdll 按 LC_ALL 直读
        // （0009-android-locale-lc-all 补丁），本变量的值真正决定 LCID/ACP。
        val lang = when {
            container.lang == ContainerLangs.AUTO -> readOptLocale(wineDir) ?: "zh_CN.UTF-8"
            container.lang in ContainerLangs.CHOICES -> container.lang
            else -> "zh_CN.UTF-8"
        }
        env["LANG"] = lang
        env["LC_ALL"] = lang

        // 动态库搜索路径：系统库直通目录 → rootfs usr/lib → usr/local/lib →
        // wine 槽位 lib → /opt lib → fex lib → /system/lib64
        val syslibsDir = ensureSyslibPassthrough()
        val lp = buildList {
            if (syslibsDir != null) add(syslibsDir)
            add("$RFS_USR/lib")
            if (File("$RFS_USR/local/lib").isDirectory) add("$RFS_USR/local/lib")
            if (File(wineDir, "lib").isDirectory) add("${wineDir.absolutePath}/lib")
            if (File("$RFS_USR/opt/lib").isDirectory) add("$RFS_USR/opt/lib")
            if (File("$RFS_USR/opt/fex/lib").isDirectory) add("$RFS_USR/opt/fex/lib")
            if (File("/system/lib64").isDirectory) add("/system/lib64")
        }
        env["LD_LIBRARY_PATH"] = lp.joinToString(":")

        // v8.5：wine loader 的 ntdll.so / 内置 unix 库定位兑底 ——
        // WINEDLLPATH/<arch>-unix/ntdll.so 是 wine 10.0 loader 的独立
        // 搜索路径（10.0 bin/wine 实文件形态与 10.17+ lib 侧符号链接
        // 形态双兼容）。CI build_prefix.py 同源注入；槽位无 lib/wine
        // （布局异常）时不设，用户环境层仍可覆盖（见 WINEDLLPATH 白名单）。
        val libWine = File(wineDir, "lib/wine")
        if (libWine.isDirectory) {
            env["WINEDLLPATH"] = libWine.absolutePath
        }

        // PATH → rootfs 优先，App 前缀仅兜底
        env["PATH"] =
            "$RFS_USR/bin:$RFS_USR/local/bin:/system/bin:/system/xbin:$APP_PREFIX/bin"

        // X11：立即强制 :1（不沿用继承值；LINBOX_DISPLAY 保留为覆盖口）
        val override = System.getenv("LINBOX_DISPLAY")
        env["DISPLAY"] = if (!override.isNullOrBlank()) override else ":1"

        // XKB / Mesa 基础（rootfs 自带的一套）
        env["XKB_CONFIG_ROOT"] = "$RFS_USR/share/X11/xkb"
        env["MESA_SHADER_CACHE_DISABLE"] = "false"
        env["MESA_SHADER_CACHE_MAX_SIZE"] = "512MB"
        env["mesa_glthread"] = "true"

        // GStreamer：插件路径显式指向 rootfs；注册表缓存 fork 在 Android 上
        // 偶发卡死，直接关掉
        if (File("$RFS_USR/lib/gstreamer-1.0").isDirectory) {
            env["GST_PLUGIN_SYSTEM_PATH"] = "$RFS_USR/lib/gstreamer-1.0"
            env["GST_REGISTRY_FORK"] = "false"
        }
        return env
    }

    // ------------------------------------------------------------------
    // 2) GPU / Mesa
    // ------------------------------------------------------------------

    /** 依容器 gallium 配置注入 Mesa 渲染器变量（auto 档分层探测）。 */
    fun applyGpuEnv(env: MutableMap<String, String>, container: ContainerData) {
        val raw = if (container.gallium.equals("auto", true) || container.gallium.isBlank())
            "auto" else container.gallium.trim().lowercase()
        val gallium = when (raw) {
            "llvmpipe" -> "softpipe"
            // auto 分层探测：① dri+msm（Adreno DRM 可达）→ freedreno 原生 GL；
            // ② kgsl / Vulkan ICD 可达 → zink+turnip；③ 泛 dri → freedreno；
            // ④ softpipe 兜底
            "auto" -> when {
                isAarch64() && hasMsmDrmAccess() -> "freedreno"
                isAarch64() && hasVulkanIcd() -> "zink"
                isAarch64() && hasDrmAccess() -> "freedreno"
                else -> "softpipe"
            }
            else -> raw
        }
        when (gallium) {
            "zink" -> {
                env["GALLIUM_DRIVER"] = "zink"
                env["ZINK_DESCRIPTORS"] = "lazy"
                env["ZINK_DEBUG"] = "compact"
                // Turnip 崩溃规避仅此一项（sysmem 会腰斩 GPU 带宽，不设）
                env.putIfAbsent("TU_DEBUG", "noconform")
                // termux-x11/libXlorie 软渲染 X server 没有 DRI3 呈现通路，
                // kopper 自建 swapchain 每帧反而多一次回读慢路径
                env.putIfAbsent("LIBGL_KOPPER_DISABLE", "true")
            }
            "freedreno" -> {
                env["GALLIUM_DRIVER"] = "freedreno"
            }
            else -> {
                // softpipe（含旧 llvmpipe 归一值）—— 软件渲染节奏配套
                env["GALLIUM_DRIVER"] = "softpipe"
                env["LIBGL_ALWAYS_SOFTWARE"] = "1"
                env.putIfAbsent("vblank_mode", "0")
            }
        }
    }

    /** /dev/dri 渲染节点可达性探测（freedreno/zink 的 auto 档依据）。 */
    private fun hasDrmAccess(): Boolean = try {
        File("/dev/dri/renderD128").canRead() ||
            File("/dev/dri/card0").canRead() ||
            File("/dev/kgsl-3d0").canRead()
    } catch (_: Exception) {
        false
    }

    /** Adreno DRM 渲染节点探测（auto 档 freedreno 优先的依据）。 */
    private fun hasMsmDrmAccess(): Boolean = try {
        val drm = File("/sys/class/drm")
        drm.listFiles { f -> f.name.startsWith("renderD") }?.any { node ->
            runCatching {
                val name = File(node, "device/driver").canonicalFile.name
                name == "msm" || name == "adreno"
            }.getOrDefault(false)
        } == true
    } catch (_: Exception) {
        false
    }

    private fun hasVulkanIcd(): Boolean = try {
        val icdRoot = File("$RFS_USR/share/vulkan/icd.d")
        (icdRoot.isDirectory &&
            icdRoot.listFiles { f -> f.name.endsWith(".json") }?.isNotEmpty() == true) ||
            hasDrmAccess()
    } catch (_: Exception) {
        false
    }

    // ------------------------------------------------------------------
    // 3) Box64
    // ------------------------------------------------------------------

    /**
     * box64 / fexcore 后端的 DYNAREC 与运行库变量。
     *
     * BOX64_LD_LIBRARY_PATH 构造顺序：wine unix 库目录（i386-unix、
     * x86_64-unix）→ x86_64-bionic 依赖闭包 → glibc 目录前插。缺
     * x86_64-bionic 闭包的旧包由调用方（EnvironmentStage）给出重装指引。
     */
    fun applyBox64Env(
        env: MutableMap<String, String>,
        container: ContainerData,
        wineDir: File,
        @Suppress("UNUSED_PARAMETER") context: Context? = null,
        @Suppress("UNUSED_PARAMETER") log: (String) -> Unit = {}
    ) {
        env.putIfAbsent("BOX64_LOG", "0")
        env["BOX64_NOBANNER"] = "1"
        env["BOX64_DYNAREC_TRACE"] = "0"
        // BOX64_ENVFILE 让 rootfs 的 /usr/etc/box64.box64rc 真正生效
        // （上游 box64 只读 /etc 或 termux 内置路径，rootfs 内文件天然读不到）
        val box64rc = File("$RFS_USR/etc/box64.box64rc")
        if (box64rc.isFile && !container.env.contains("BOX64_ENVFILE=")) {
            env["BOX64_ENVFILE"] = box64rc.absolutePath
        }
        // BOX64_PATH —— wine 槽位 bin（box64 对仿真进程的 exec 在此找目标）
        val wineBinDir = File(wineDir, "bin")
        if (wineBinDir.isDirectory) {
            env["BOX64_PATH"] = wineBinDir.absolutePath
        }
        // wine 槽位自身的 unix 库目录前插
        val wineUnixLibDirs = listOf(
            File(wineDir, "lib/wine/i386-unix"),
            File(wineDir, "lib/wine/x86_64-unix")
        ).filter { it.isDirectory }
        if (wineUnixLibDirs.isNotEmpty()) {
            val existing0 = env["BOX64_LD_LIBRARY_PATH"]
            val prefix0 = wineUnixLibDirs.joinToString(":") { it.absolutePath }
            env["BOX64_LD_LIBRARY_PATH"] = if (existing0.isNullOrBlank()) prefix0
            else "$prefix0:$existing0"
        }
        // wine 包自带的 x86_64-bionic 依赖闭包（存在才追加）
        val bionicLibDir = File(wineDir, "lib/x86_64-bionic")
        val bionicGstDir = File(bionicLibDir, "gstreamer-1.0")
        if (bionicLibDir.isDirectory) {
            env["BOX64_LD_LIBRARY_PATH"] = bionicLibDir.absolutePath +
                (env["BOX64_LD_LIBRARY_PATH"]?.let { ":$it" } ?: "")
            if (bionicGstDir.isDirectory) {
                // x86_64 gstreamer 只认 x86_64 插件
                env["GST_PLUGIN_SYSTEM_PATH"] = bionicGstDir.absolutePath
            }
        }
        // x86_64 glibc 运行库（容器内跑常规 glibc x86_64 Linux 程序时用）
        val glibcDir = File("$RFS_USR/lib/x86_64-linux-gnu")
        if (glibcDir.isDirectory) {
            val existing = env["BOX64_LD_LIBRARY_PATH"]
            env["BOX64_LD_LIBRARY_PATH"] = if (existing.isNullOrBlank()) {
                glibcDir.absolutePath
            } else {
                "${glibcDir.absolutePath}:$existing"
            }
        }
        env.putIfAbsent("BOX64_DYNAREC", "1")
        env.putIfAbsent("BOX64_X11GLX", "1")
        // 四档 DYNAREC 预设（SAFEFLAGS 全档 0 —— 用户设备实测 1/2 触发
        // ntdll 早期 SIGSEGV 的定稿保留）
        when (container.preset) {
            Box64Preset.STABILITY -> {
                env["BOX64_DYNAREC_SAFEFLAGS"] = "0"
                env["BOX64_DYNAREC_FASTNAN"] = "0"
                env["BOX64_DYNAREC_FASTROUND"] = "0"
                env["BOX64_DYNAREC_X87DOUBLE"] = "1"
                env["BOX64_DYNAREC_BIGBLOCK"] = "0"
                env["BOX64_DYNAREC_STRONGMEM"] = "2"
                env["BOX64_DYNAREC_FORWARD"] = "128"
                env["BOX64_DYNAREC_CALLRET"] = "0"
                env["BOX64_DYNAREC_WAIT"] = "0"
            }
            Box64Preset.COMPATIBILITY -> {
                env["BOX64_DYNAREC_BIGBLOCK"] = "0"
                env["BOX64_DYNAREC_SAFEFLAGS"] = "0"
                env["BOX64_DYNAREC_FASTNAN"] = "0"
                env["BOX64_DYNAREC_FASTROUND"] = "0"
                env["BOX64_DYNAREC_X87DOUBLE"] = "1"
                env["BOX64_DYNAREC_STRONGMEM"] = "1"
                env["BOX64_DYNAREC_FORWARD"] = "128"
                env["BOX64_DYNAREC_CALLRET"] = "0"
                env["BOX64_DYNAREC_WAIT"] = "1"
            }
            Box64Preset.INTERMEDIATE -> {
                env["BOX64_DYNAREC_BIGBLOCK"] = "1"
                env["BOX64_DYNAREC_SAFEFLAGS"] = "0"
                env["BOX64_DYNAREC_FASTNAN"] = "1"
                env["BOX64_DYNAREC_FASTROUND"] = "0"
                env["BOX64_DYNAREC_X87DOUBLE"] = "1"
                env["BOX64_DYNAREC_STRONGMEM"] = "0"
                env["BOX64_DYNAREC_FORWARD"] = "128"
                env["BOX64_DYNAREC_CALLRET"] = "1"
                env["BOX64_DYNAREC_WAIT"] = "1"
            }
            Box64Preset.PERFORMANCE -> {
                env["BOX64_DYNAREC_BIGBLOCK"] = "3"
                env["BOX64_DYNAREC_SAFEFLAGS"] = "0"
                env["BOX64_DYNAREC_FASTNAN"] = "1"
                env["BOX64_DYNAREC_FASTROUND"] = "1"
                env["BOX64_DYNAREC_X87DOUBLE"] = "0"
                env["BOX64_DYNAREC_STRONGMEM"] = "0"
                env["BOX64_DYNAREC_FORWARD"] = "512"
                env["BOX64_DYNAREC_CALLRET"] = "1"
                env["BOX64_DYNAREC_WAIT"] = "1"
                env["BOX64_MMAP32"] = "1"
            }
        }
    }

    // ------------------------------------------------------------------
    // 4) 性能基线 / DXVK / FEX / wine 兼容
    // ------------------------------------------------------------------

    /**
     * 全局性能基线（容器出厂调优串；box64 / arm64ec 两线共用）。
     * 全部 putIfAbsent —— opt conf 与容器 env= 在其后可逐项覆盖。
     */
    fun applyPerfBaselineEnv(env: MutableMap<String, String>, log: (String) -> Unit = {}) {
        // Mesa / 呈现
        env.putIfAbsent("MESA_VK_WSI_PRESENT_MODE", "mailbox")
        env.putIfAbsent("MESA_NO_ERROR", "1")
        env.putIfAbsent("MESA_DEBUG", "silent")
        env.putIfAbsent("ZINK_DESCRIPTORS", "lazy")
        env.putIfAbsent("ZINK_DEBUG", "compact")
        // DXVK
        env.putIfAbsent("DXVK_DISABLE_TIMELINE_SEMAPHORES", "1")
        env.putIfAbsent("DXVK_ASYNC", "1")
        env.putIfAbsent("DXVK_GPLASYNCCACHE", "1")
        env.putIfAbsent("DXVK_LOG_LEVEL", "none")
        env.putIfAbsent("DXVK_HUD", "0")
        val cacheDir = File("$RFS_ROOT/home/.cache/dxvk-state")
        runCatching { cacheDir.mkdirs() }
        env.putIfAbsent("DXVK_STATE_CACHE_PATH", cacheDir.absolutePath)
        // wine 行为
        env.putIfAbsent("WINEDEBUG", "-all")
        env.putIfAbsent("WINE_GST_NO_GL", "1")
        env.putIfAbsent("WINE_NO_DUPLICATE_EXPLORER", "1")
        env.putIfAbsent("WINE_DISABLE_FULLSCREEN_HACK", "1")
        env.putIfAbsent(
            "GST_PLUGIN_FEATURE_RANK",
            "ximagesink:3000,avdec_wmav1:512,avdec_wmav2:512,avdec_wmapro:512"
        )
        log(
            "性能基线（容器调优串）：mailbox 呈现 + GL NO_ERROR + " +
                "DXVK 异步编译/状态缓存 + WINEDEBUG=-all（opt conf / 容器 env= 可逐项覆盖）"
        )
    }

    /**
     * FEX 运行时配置文件（~/.fex-emu/Config.json —— libwow64fex/libarm64ecfex
     * 的实证配置通道；FEX_* env 在部分构建上不生效，双通道保险）。
     * FEX 配置页值并入；未配置时回落容器预设档四档语义。幂等。
     */
    fun ensureFexConfigFile(
        env: MutableMap<String, String>,
        container: ContainerData,
        log: (String) -> Unit = {},
        @Suppress("UNUSED_PARAMETER") context: Context? = null
    ) {
        val presetDefaults = when (container.preset) {
            Box64Preset.STABILITY -> mapOf(
                "TSOEnabled" to "1", "HalfBarrierTSOEnabled" to "1",
                "VectorTSOEnabled" to "0", "MemcpySetTSOEnabled" to "0",
                "X87ReducedPrecision" to "0", "Multiblock" to "0"
            )
            Box64Preset.COMPATIBILITY -> mapOf(
                "TSOEnabled" to "1", "HalfBarrierTSOEnabled" to "0",
                "VectorTSOEnabled" to "0", "MemcpySetTSOEnabled" to "0",
                "X87ReducedPrecision" to "0", "Multiblock" to "1"
            )
            Box64Preset.INTERMEDIATE -> mapOf(
                "TSOEnabled" to "0", "HalfBarrierTSOEnabled" to "0",
                "VectorTSOEnabled" to "0", "MemcpySetTSOEnabled" to "0",
                "X87ReducedPrecision" to "0", "Multiblock" to "1"
            )
            Box64Preset.PERFORMANCE -> mapOf(
                "TSOEnabled" to "0", "HalfBarrierTSOEnabled" to "0",
                "VectorTSOEnabled" to "0", "MemcpySetTSOEnabled" to "0",
                "X87ReducedPrecision" to "1", "Multiblock" to "1",
                "DisableL2Cache" to "0", "DynamicL1Cache" to "0"
            )
        }
        val fexTabMap = mapOf(
            "FEX_TSOENABLED" to "TSOEnabled",
            "FEX_VECTORTSOENABLED" to "VectorTSOEnabled",
            "FEX_HALFBARRIERTSOENABLED" to "HalfBarrierTSOEnabled",
            "FEX_MEMCPYSETTSOENABLED" to "MemcpySetTSOEnabled",
            "FEX_X87REDUCEDPRECISION" to "X87ReducedPrecision",
            "FEX_MULTIBLOCK" to "Multiblock",
            "FEX_DISABLEL2CACHE" to "DisableL2Cache",
            "FEX_DYNAMICL1CACHE" to "DynamicL1Cache",
            "FEX_MAXINST" to "MaxInst"
        )
        val active = runCatching { FexConfSupport.activeValues() }.getOrDefault(emptyMap())
        val conf = LinkedHashMap<String, String>(presetDefaults)
        fexTabMap.forEach { (envName, cfgKey) ->
            active[envName]?.takeIf { it.isNotBlank() }?.let { conf[cfgKey] = it }
        }
        val json = "{\"Config\":{" + conf.entries.joinToString(",") { (k, v) -> "\"$k\":\"$v\"" } + "}}"
        runCatching {
            val fexDir = File("${env["HOME"] ?: "$RFS_ROOT/home"}/.fex-emu")
            fexDir.mkdirs()
            val f = File(fexDir, "Config.json")
            if (!f.isFile || f.readText() != json) f.writeText(json)
            env.putIfAbsent("FEX_DISKCACHE", "1")
            val tabInUse = active.isNotEmpty()
            log(
                "FEX 配置: ~/.fex-emu/Config.json 已就绪（" +
                    (if (tabInUse) "FEX 配置页 fex_active.conf ${active.size} 项已并入" else "容器预设档四档语义") +
                    "；FEX_DISKCACHE=1；env 通道 FEX_* 同值双保险）"
            )
        }.onFailure { log("⚠ FEX 配置写入失败：${it.message}（不影响启动，env 侧档位仍生效）") }
    }

    /**
     * DXVK 真激活：dxvk 槽位激活时经 WINEDLLOVERRIDES 注入 D3D/DXGI 全家
     * native,builtin（会话级、可逆、不碰注册表）；off 档零注入。
     */
    fun applyDxvkEnv(env: MutableMap<String, String>, container: ContainerData, log: (String) -> Unit = {}) {
        val dxvkActive = container.dxvk.isNotBlank() && container.dxvk != "off"
        if (!dxvkActive) {
            log("DXVK 未激活（dxvk=off → wined3d 内置路径，零覆盖注入）")
            return
        }
        val override = "d3d8,d3d9,d3d10,d3d10_1,d3d10core,d3d11,d3d12,d3d12core,ddraw,dxgi=native,builtin"
        val existing = env["WINEDLLOVERRIDES"]
        env["WINEDLLOVERRIDES"] = if (existing.isNullOrBlank()) override else "$override;$existing"
        log("DXVK 激活：D3D/DXGI 全家 native,builtin（恢复其激活语义）")
    }

    /**
     * Android 沙箱兼容默认 + arm64ec 仿真器 DLL 选择：
     *  - WINEESYNC=1 / WINEFSYNC=0（futex_waitv 探测被 seccomp 击杀）；
     *  - WINELOADERNOEXEC=1（wine ≤10 首进程跳过 preloader 重执行）；
     *  - WINE_DISABLE_KERNEL_WRITEWATCH=1（userfaultfd 裸 syscall → SIGSYS 159 根治）；
     *  - WINEDLLOVERRIDES=winedbg=d（崩溃直接退出，不弹 32 位调试器）；
     *  - aarch64 形态：HODLL64=libarm64ecfex / HODLL=libwow64fex（dll 存在即
     *    注入；用户 env=/启动参数显式值最高优先，键名规范为大写）。
     */
    fun applyWineCompatEnv(
        env: MutableMap<String, String>,
        arch: WineRuntime.Arch,
        wineDir: File,
        userEnv: String = "",
        @Suppress("UNUSED_PARAMETER") fexMode: Boolean = false,
        @Suppress("UNUSED_PARAMETER") wowboxMode: Boolean = false
    ) {
        env.putIfAbsent("WINEESYNC", "1")
        env.putIfAbsent("WINEFSYNC", "0")
        env.putIfAbsent("WINELOADERNOEXEC", "1")
        env.putIfAbsent("WINE_DISABLE_KERNEL_WRITEWATCH", "1")
        env.putIfAbsent("WINEDLLOVERRIDES", "winedbg=d")
        if (arch != WineRuntime.Arch.AARCH64) return
        // 大小写归一：wine 读大写 HODLL/HODLL64（0010/0011 补丁与 hangover ABI）
        val userHodll64 = extractEnvTokenIgnoreCase(userEnv, "HODLL64")
        val userHodll = extractEnvTokenIgnoreCase(userEnv, "HODLL")
        if (userHodll64 != null) {
            env["HODLL64"] = userHodll64
        } else if (probeEmulatorDll(wineDir, "libarm64ecfex.dll")) {
            env["HODLL64"] = "libarm64ecfex.dll"
        }
        if (userHodll != null) {
            env["HODLL"] = userHodll
        } else if (probeEmulatorDll(wineDir, "libwow64fex.dll")) {
            env["HODLL"] = "libwow64fex.dll"
        }
    }

    /** env 字符串里大小写不敏感地取 KEY=VALUE 的值（键边界精确匹配）。 */
    internal fun extractEnvTokenIgnoreCase(userEnv: String, key: String): String? {
        val re = Regex("(?i)^${Regex.escape(key)}=(.+)$")
        return userEnv.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            .firstNotNullOfOrNull { token -> re.matchEntire(token)?.groupValues?.get(1) }
    }

    /** 仿真器 PE DLL 探测（多 wine 布局直通）。 */
    private fun probeEmulatorDll(wineDir: File, name: String): Boolean =
        listOf("lib/wine/aarch64-windows", "lib/wine/arm64ec-windows", "lib/wine/x86_64-windows")
            .any { File(File(wineDir, it), name).isFile }

    /**
     * arm64ec 线性能档位（性能旋钮在 FEX 侧不在 box64 侧；putIfAbsent，
     * opt conf 与容器 env= 在其后仍可覆盖）。
     */
    fun applyFexPresetEnv(
        env: MutableMap<String, String>,
        container: ContainerData,
        log: (String) -> Unit = {},
        @Suppress("UNUSED_PARAMETER") context: Context? = null
    ) {
        when (container.preset) {
            Box64Preset.STABILITY -> {
                env.putIfAbsent("FEX_VECTORTSOENABLED", "1")
                env.putIfAbsent("FEX_MEMCPYSETTSOENABLED", "1")
                log("性能档 arm64ec 线生效（FEX）：向量/REP-MOVS TSO 兜底（稳定优先）")
            }
            Box64Preset.COMPATIBILITY -> {
                env.putIfAbsent("FEX_VECTORTSOENABLED", "1")
                log("性能档 arm64ec 线生效（FEX）：向量 TSO 兜底（兼容优先）")
            }
            Box64Preset.INTERMEDIATE -> {
                env.putIfAbsent("FEX_DISABLEL2CACHE", "0")
                log("性能档 arm64ec 线生效（FEX）：JIT L2 cache 查找启用（进阶）")
            }
            Box64Preset.PERFORMANCE -> {
                env.putIfAbsent("FEX_DISABLEL2CACHE", "0")
                env.putIfAbsent("FEX_DYNAMICL1CACHE", "0")
                env.putIfAbsent("FEX_X87REDUCEDPRECISION", "1")
                log("性能档 arm64ec 线生效（FEX）：JIT L1/L2 全量缓存 + x87 64 位精算提速（渲染毛刺→降一档即回）")
            }
        }
    }

    // ------------------------------------------------------------------
    // 5) 调优 / 附加环境 / 游戏兼容
    // ------------------------------------------------------------------

    /**
     * 容器调优环境注入（帧率上限 / Unity 单线程 / MangoHud / 核心集）。
     * 在 applyExtraEnv 之前 —— 用户 env= 仍可覆盖一切。
     */
    fun applyTuningEnv(env: MutableMap<String, String>, container: ContainerData) {
        val frame = container.frame.trim()
        if (frame.isNotEmpty() && frame != "0") {
            env["DXVK_FRAME_RATE"] = frame
        }
        if (container.hasFlag(com.linbox.apps.containers.ContainerFlags.UNITY)) {
            env["BOX64_UNITYPLAYER"] = "1"
        }
        val mh = container.mangohud.trim()
        if (mh.isNotEmpty()) {
            env["MANGOHUD"] = "1"
            env["MANGOHUD_CONFIG"] = mh
        }
        val cores = container.cores.trim()
        if (cores.isNotEmpty()) {
            env["PRIMARY_CORES"] = cores
            val total = Runtime.getRuntime().availableProcessors()
            val primary = parseCoreSpec(cores).filter { it in 0 until total }.toSortedSet()
            val secondary = (0 until total).filter { it !in primary }
            env["SECONDARY_CORES"] = formatCoreSpec(secondary)
        }
    }

    /** "0-3" / "0,1,2" → [0,1,2,3]。 */
    internal fun parseCoreSpec(spec: String): List<Int> {
        val out = mutableListOf<Int>()
        spec.split(',', ';').forEach { part ->
            val p = part.trim()
            if (p.isEmpty()) return@forEach
            if (p.contains('-')) {
                val range = p.split('-', limit = 2)
                val s = range.getOrNull(0)?.trim()?.toIntOrNull()
                val e = range.getOrNull(1)?.trim()?.toIntOrNull()
                if (s != null && e != null && s <= e) {
                    out.addAll(s..e)
                }
            } else {
                p.toIntOrNull()?.let { out.add(it) }
            }
        }
        return out
    }

    /**
     * 大核簇自动探测（读 /sys cpufreq 分簇；任一 sysfs 条目缺失、单簇 SoC、
     * big 簇即全部核心 → 返回空，保持系统默认调度零绑定零风险）。
     */
    fun autoPrimaryCores(): List<Int> {
        val total = Runtime.getRuntime().availableProcessors()
        if (total <= 1) return emptyList()
        val freqs = (0 until total).mapNotNull { cpu ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
                    .readText().trim().toLongOrNull()?.let { cpu to it }
            }.getOrNull()
        }
        if (freqs.size < total) return emptyList()
        val maxFreq = freqs.maxOf { it.second }
        val big = freqs.filter { it.second >= maxFreq }.map { it.first }
        return if (big.size >= total) emptyList() else big.sorted()
    }

    /** [0,1,2,3] → "0-3"（连续段折叠）。 */
    internal fun formatCoreSpec(cores: List<Int>): String {
        if (cores.isEmpty()) return ""
        val sorted = cores.distinct().sorted()
        val parts = mutableListOf<String>()
        var start = sorted[0]
        var end = sorted[0]
        for (i in 1 until sorted.size) {
            if (sorted[i] == end + 1) {
                end = sorted[i]
            } else {
                parts.add(if (start != end) "$start-$end" else "$start")
                end = sorted[i]
                start = sorted[i]
            }
        }
        parts.add(if (start != end) "$start-$end" else "$start")
        return parts.joinToString(",")
    }

    /** 音频关闭（audio=off）：清空 PULSE_SERVER，wine 走无声。 */
    fun applyAudioOff(env: MutableMap<String, String>) {
        env["PULSE_SERVER"] = ""
    }

    /**
     * 仙剑四（PAL4）DXVK 兼容补丁：命中已知问题游戏 → 合成 conf
     * （/opt/dxvk.conf 全量 + d3d9.floatEmulation=Strict + presentInterval=1）
     * 写入前缀，DXVK_CONFIG_FILE 指向它；arm64ec 线同步把 FEX
     * X87ReducedPrecision 拉回 80 位全精度。仅命中启动生效。
     *
     * @return true = 命中仙剑四（调用方据此做单核亲和等附加兼容动作）
     */
    fun applyPal4Compat(
        env: MutableMap<String, String>,
        args: List<String>,
        container: ContainerData,
        log: (String) -> Unit,
        arm64ec: Boolean = false
    ): Boolean {
        val exe = args.firstOrNull { it.endsWith(".exe", ignoreCase = true) }
            ?: args.firstOrNull { it.endsWith(".EXE") }
            ?: return false
        val lower = exe.lowercase()
        val isPal4 = lower.contains("仙剑") || lower.contains("pal4")
        if (!isPal4) return false
        return runCatching {
            val prefix = env["WINEPREFIX"]?.takeIf { it.isNotBlank() } ?: container.prefixPath
            val base = File("${com.linbox.apps.containers.GuanliSupport.OPT_ROOT}/dxvk.conf")
            val out = File(prefix, ".linbox-dxvk-appfix.conf")
            val text = buildString {
                if (base.isFile) append(base.readText())
                if (isNotEmpty() && !endsWith("\n")) append('\n')
                append("\n# LinBox appfix（仙剑奇侠传四：D3D9 浮点语义 + 呈现节流）\n")
                append("d3d9.floatEmulation = Strict\n")
                // PAL4 为 2007 年 60fps 级 RPG，FIFO 呈现根治 IMMEDIATE 闪屏
                append("d3d9.presentInterval = 1\n")
            }
            out.parentFile?.mkdirs()
            out.writeText(text)
            env["DXVK_CONFIG_FILE"] = out.absolutePath
            log("DXVK 兼容补丁: ${File(exe).name} → d3d9.floatEmulation=Strict + presentInterval=1（浮点语义 + 闪屏 FIFO 呈现；仅本次启动生效）")

            // arm64ec 第二死因：FES x87 精度（游戏本体 x87 由 FEX 解释，
            // PERFORMANCE 档 64 位精算喂出错位指针 → 拉回 80 位全精度）
            if (arm64ec) {
                val fexConf = File("${env["HOME"] ?: "$RFS_ROOT/home"}/.fex-emu/Config.json")
                if (fexConf.isFile) {
                    val original = fexConf.readText()
                    val rewritten = original
                        .replace("\"X87ReducedPrecision\":\"1\"", "\"X87ReducedPrecision\":\"0\"")
                    if (rewritten != original) {
                        fexConf.writeText(rewritten)
                        log("FEX 兼容补丁: X87ReducedPrecision=1→0（仙剑四引擎依赖 x87 80 位中间精度；其他容器下次启动自动恢复预设）")
                    }
                }
            }
            log("仙剑四附加建议：该游戏 2007 引擎存在多核竞态崩溃（社区共识），CPU核心 页选单核最稳；未配置 cores 时启动链将自动单核")
            true
        }.getOrElse {
            log("⚠ 仙剑四 appfix 注入异常：${it.message}（不影响启动）")
            false
        }
    }

    // ------------------------------------------------------------------
    // 6) /opt 生态配置
    // ------------------------------------------------------------------

    /**
     * /opt 生态根目录探测。候选顺序：rootfs/opt → wine 槽位目录 → 槽位内
     * opt/ 子目录 → rootfs/opt/opt → rootfs/usr/opt。判定条件：conf 目录 /
     * locale.conf / prefix 目录 / dxvk1 目录任一存在。无则 null（/opt 功能
     * 自动旁路）。
     */
    fun optRoot(wineDir: File? = null): File? =
        listOfNotNull(
            File("$RFS_ROOT/opt"),
            wineDir,
            wineDir?.let { File(it, "opt") },
            File("$RFS_ROOT/opt/opt"),
            File("$RFS_USR/opt")
        ).firstOrNull { optHasMarkers(it) }

    /** /opt 生态标记物（任一存在即认定该候选是生态根）。 */
    private fun optHasMarkers(root: File): Boolean =
        File(root, "conf").isDirectory ||
            File(root, "locale.conf").isFile ||
            File(root, "prefix").isDirectory ||
            File(root, "dxvk1").isDirectory

    /** /opt 生态探测结果描述（会话日志可见，"路径对不对"一目了然）。 */
    fun optProbeReport(wineDir: File? = null): String {
        val candidates = listOfNotNull(
            "rootfs/opt" to File("$RFS_ROOT/opt"),
            wineDir?.let { "wine槽位 ${it.name}" to it },
            "rootfs/opt/opt" to File("$RFS_ROOT/opt/opt"),
            wineDir?.let { "wine槽位/${it.name}/opt" to File(it, "opt") },
            "rootfs/usr/opt" to File("$RFS_USR/opt")
        )
        return candidates.joinToString("；") { (label, root) ->
            if (optHasMarkers(root)) {
                val bits = mutableListOf<String>()
                File(root, "conf").takeIf { it.isDirectory }?.let {
                    bits.add("conf ${it.listFiles { f -> f.name.endsWith(".conf") }?.size ?: 0} 项")
                }
                File(root, "prefix").takeIf { it.isDirectory }?.let { bits.add("prefix ✓") }
                File(root, "locale.conf").takeIf { it.isFile }?.let { bits.add("locale.conf ✓") }
                File(root, "dxvk1").takeIf { it.isDirectory }?.let { bits.add("dxvk1 ✓") }
                "$label ✓（${bits.joinToString(", ")}）"
            } else if (root.isDirectory) {
                val listing = root.listFiles()
                    ?.sortedBy { it.name }
                    ?.take(8)
                    ?.joinToString(" ") { f -> if (f.isDirectory) "${f.name}/" else f.name }
                    .orEmpty()
                if (listing.isEmpty()) "$label ✗（目录存在但为空）"
                else "$label ✗（无 conf/locale.conf/prefix/dxvk1 —— 实际内容: $listing）"
            } else "$label ✗（目录不存在）"
        }
    }

    /**
     * 解析 conf 全部 KEY=VALUE —— 委托 [ApkConfStore.mergedConfMap]
     * （统一源：App 内部 linbox-conf 与 /opt 生态逐文件 mtime 新者胜；
     * 同名键后写覆盖）。
     */
    fun readOptConfs(wineDir: File? = null): Map<String, String> =
        com.linbox.apps.containers.launcher.ApkConfStore.mergedConfMap(wineDir)

    /**
     * 单行 KEY=VALUE 解析：export 前缀剥离 → 键名校验 → 行内注释剥离 →
     * 成对引号剥离。
     */
    internal fun parseConfLine(raw: String): Pair<String, String>? {
        var line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return null
        line = line.removePrefix("export ").trim()
        val eq = line.indexOf('=')
        if (eq <= 0) return null
        val key = line.substring(0, eq).trim()
        if (!key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) return null
        return key to stripInlineComment(line.substring(eq + 1).trim())
    }

    /** 值的行内注释剥离（引号区段外的 ` #…` 截断）+ 成对引号剥离。 */
    internal fun stripInlineComment(value: String): String {
        val out = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (quote == null && (c == '"' || c == '\'')) {
                quote = c; out.append(c); i++; continue
            }
            if (quote != null) {
                if (c == quote) quote = null
                out.append(c); i++; continue
            }
            if (c == '#' && (i == 0 || value[i - 1].isWhitespace())) break
            out.append(c); i++
        }
        var v = out.toString().trim()
        if (v.length >= 2 &&
            ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))
        ) {
            v = v.substring(1, v.length - 1).trim()
        }
        return v
    }

    /**
     * sh `$VAR` / `${VAR}` 引用展开（scope 中不存在的引用保持字面 —— 比
     * sh 的静默展开为空更可诊断）。
     */
    internal fun expandShellVars(value: String, scope: Map<String, String>): String {
        if (!value.contains('$')) return value
        val sb = StringBuilder(value.length + 32)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c != '$') { sb.append(c); i++; continue }
            if (i + 1 >= value.length) { sb.append(c); break }
            val braced = value[i + 1] == '{'
            val nameStart = if (braced) i + 2 else i + 1
            var j = nameStart
            while (j < value.length && (value[j].isLetterOrDigit() || value[j] == '_')) j++
            val name = value.substring(nameStart, j)
            if (name.isEmpty()) { sb.append(c); i++; continue }
            val closeOk = !braced || (j < value.length && value[j] == '}')
            if (!closeOk) { sb.append(c); i++; continue }
            sb.append(scope[name] ?: "$$name")
            i = if (braced) j + 1 else j
        }
        return sb.toString()
    }

    /**
     * MIDI SoundFont 自动探测：rootfs 预置 .sf2 音色库（或生态包
     * MIDI_SF2_PATH）时设 WINE_MIDI_SOUNDFONT（midimap 内置软合成可用）。
     */
    fun applyMidiSoundfontEnv(env: MutableMap<String, String>, log: (String) -> Unit = {}) {
        if (!env["WINE_MIDI_SOUNDFONT"].isNullOrBlank()) return
        env["MIDI_SF2_PATH"]?.takeIf { it.isNotBlank() }?.let { p ->
            val f = File(p)
            if (f.isFile && f.length() > 0) {
                env["WINE_MIDI_SOUNDFONT"] = f.absolutePath
                log("MIDI 音色库: ${f.name}（来自 MIDI_SF2_PATH）→ WINE_MIDI_SOUNDFONT")
                return
            }
        }
        val dirs = listOf(
            "$RFS_ROOT/usr/share/soundfonts",
            "$RFS_ROOT/usr/local/share/soundfonts",
            "$RFS_ROOT/usr/share/sounds/sf2",
            "$RFS_ROOT/opt/soundfonts",
            "$RFS_ROOT/opt/midi_server"
        )
        val sf2 = dirs.asSequence()
            .map { File(it) }
            .filter { it.isDirectory }
            .flatMap { it.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".sf2") }?.asSequence() ?: emptySequence() }
            .firstOrNull { it.length() > 1024 * 1024 } ?: return
        env["WINE_MIDI_SOUNDFONT"] = sf2.absolutePath
        log("MIDI 音色库: ${sf2.name} → WINE_MIDI_SOUNDFONT（midimap 内置软合成可用）")
    }

    /** locale.conf → 语言（统一源委托 ApkConfStore.mergedLocale）。 */
    fun readOptLocale(wineDir: File? = null): String? =
        com.linbox.apps.containers.launcher.ApkConfStore.mergedLocale(wineDir)

    /**
     * 应用 /opt 生态环境（conf **source 语义**）：
     *  - 全部 KEY=VALUE 都 export（仅 [CONF_BLOCKED_KEYS] 关键变量不透传）；
     *  - PATH 合并而非覆盖；GLIBC_BIN 兜底导出；
     *  - 容器选中 wrapper/turnip 槽位时 VK_ICD_FILENAMES / VK_DRIVER_FILES
     *    受保护（conf 不得把所选驱动顶回 turnip）；
     *  - 容器 env=（applyExtraEnv，链路最后）仍可覆盖一切。
     */
    fun applyOptConfEnv(
        env: MutableMap<String, String>,
        container: ContainerData,
        wineDir: File? = null,
        log: (String) -> Unit = {},
        precomputedConf: Map<String, String>? = null
    ) {
        com.linbox.apps.containers.launcher.ApkConfStore.ensure(null)
        log(com.linbox.apps.containers.launcher.ApkConfStore.probeLine(wineDir))
        val conf = precomputedConf ?: readOptConfs(wineDir)
        if (conf.isEmpty()) {
            log("conf 源: 双源均无可解析的 KEY=VALUE 配置（App 内部 + /opt 生态）")
            return
        }
        val userEnv = container.env
        val vkSlotActive = (container.wrapper.isNotBlank() && container.wrapper != "off") ||
            (container.turnip.isNotBlank() && container.turnip != "off")
        val vkGuarded = mutableListOf<String>()
        val applied = mutableListOf<String>()
        val blocked = mutableListOf<String>()
        // $VAR 展开作用域：当前 env 优先，conf 自身已解析值作第二来源
        val expandScope = LinkedHashMap<String, String>(env)
        conf.forEach { (k, v) -> expandScope.putIfAbsent(k, v) }
        conf.forEach { (k, rawV) ->
            val v = expandShellVars(rawV, expandScope)
            when {
                userEnv.contains("$k=") -> {
                    log("opt conf: $k 被容器 env= 显式配置覆盖，保留容器值")
                }
                k in CONF_BLOCKED_KEYS -> blocked.add(k)
                vkSlotActive && (k == "VK_ICD_FILENAMES" || k == "VK_DRIVER_FILES") ->
                    vkGuarded.add(k)
                k == "PATH" -> {
                    // 合并而非覆盖：conf PATH 里 env PATH 缺失的目录前置补入
                    val cur = env["PATH"] ?: ""
                    val have = cur.split(':').filter { it.isNotBlank() }.toSet()
                    val add = v.split(':').filter { it.isNotBlank() && it !in have }
                    if (add.isNotEmpty()) {
                        env["PATH"] = (add + cur).joinToString(":")
                        applied.add("PATH+=${add.joinToString(":")}")
                    }
                }
                else -> {
                    env[k] = v
                    applied.add("$k=$v")
                }
            }
        }
        if (blocked.isNotEmpty()) {
            log("opt 生态: ${blocked.joinToString(", ")} 属 App 链路关键变量（WINEPREFIX/加载器/X11/动态库路径），conf 值不透传")
        }
        if (vkGuarded.isNotEmpty()) {
            log(
                "opt 生态: ${vkGuarded.joinToString(", ")} 被容器 Vulkan 驱动选择接管" +
                    "（wrapper=${container.wrapper.ifBlank { "—" }} / turnip=${container.turnip.ifBlank { "—" }}）" +
                    "，conf 值不透传 —— 启动链已注入所选驱动 ICD（选了 wrapper 不再被 path.conf 顶回 turnip）"
            )
        }
        log(
            if (applied.isEmpty()) "opt 生态: conf ${conf.size} 项解析后无新增导出（全部被容器 env= 覆盖或为关键变量）"
            else "opt 生态: conf ${conf.size} 项已 source（export ${applied.size} 项: ${applied.joinToString(", ").take(400)}）"
        )
        // GLIBC_BIN 兜底导出（glibc 链路惯例，rootfs 脚本消费）
        if (!env.containsKey("GLIBC_BIN") && !userEnv.contains("GLIBC_BIN=")) {
            val glibcBin = File("$RFS_USR/local/bin")
            if (glibcBin.isDirectory) {
                env["GLIBC_BIN"] = glibcBin.absolutePath
                log("opt 生态: export GLIBC_BIN=${glibcBin.absolutePath}（glibc 链路惯例）")
            }
        }
    }

    /**
     * conf 值不得覆盖 App 链路关键变量（wine/box64 进程生存所需）。
     */
    private val CONF_BLOCKED_KEYS = setOf(
        "WINEPREFIX", "WINE", "WINELOADER", "WINESERVER", "WINEDLLPATH", "WINEDLLDIR",
        "WINELOADERNOEXEC", "WINEBOOT",
        "DISPLAY", "XAUTHORITY", "WAYLAND_DISPLAY", "XDG_RUNTIME_DIR",
        "HOME", "PWD", "SHELL", "USER", "LOGNAME", "TERM",
        "TMPDIR", "TEMP", "TMP", "PULSE_SERVER",
        "LD_PRELOAD", "LD_LIBRARY_PATH", "LD_DEBUG",
        "BOX64_PATH", "BOX64_LD_LIBRARY_PATH"
    )

    /**
     * 用户附加环境 + DLL 覆盖：env= 空格分隔 K=V 原样透传（构建链最后，
     * 用户可覆盖任何上游变量）；dxoverrides 前插 WINEDLLOVERRIDES。
     */
    fun applyExtraEnv(env: MutableMap<String, String>, container: ContainerData) {
        val extra = container.env.trim()
        if (extra.isNotEmpty()) {
            extra.split(Regex("\\s+")).forEach { token ->
                val eq = token.indexOf('=')
                if (eq > 0) {
                    env[token.substring(0, eq)] = token.substring(eq + 1)
                }
            }
        }
        val ovr = container.dxoverrides.trim()
        if (ovr.isNotEmpty()) {
            val existing = env["WINEDLLOVERRIDES"]
            env["WINEDLLOVERRIDES"] = if (existing.isNullOrBlank()) {
                ovr
            } else {
                "$ovr:$existing"
            }
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private fun isAarch64(): Boolean {
        val arch = System.getProperty("os.arch", "aarch64").lowercase()
        return arch == "aarch64" || arch == "arm64"
    }

    /** 兜底目录创建（wineserver tmp / X11 socket / XDG 家目录 / 前缀 / logs）。 */
    fun ensureRuntimeDirs(container: ContainerData) {
        runCatching {
            RUNTIME_DIR.mkdirs()
            File(ContainerManager.X11_SOCK_DIR).mkdirs()
            File(RUNTIME_DIR, "pulse").mkdirs()
            File("$RFS_ROOT/home/.config").mkdirs()
            File("$RFS_ROOT/home/.cache").mkdirs()
            File("$RFS_ROOT/home/.local/share").mkdirs()
            File(container.prefixPath).mkdirs()
            File("${ContainerManager.CONTAINERS_ROOT}/logs").mkdirs()
        }
    }
}
