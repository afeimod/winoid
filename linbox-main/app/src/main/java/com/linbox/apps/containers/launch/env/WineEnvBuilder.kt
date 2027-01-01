package com.linbox.apps.containers.launch.env

import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launcher.WineRuntime
import java.io.File

/**
 * 会话环境分层装配器（v8 重制核心件）。
 *
 * 取代旧链路在 1600 行 launch() 里按步骤号手工排列的 apply* 调用序列：
 * 环境变量按**层**声明、按**固定顺序**合并 —— 层序即优先级（后者覆盖
 * 前者，用户层恒在最后），每层一行决策日志，装配全程可审计：
 *
 * ```
 * Base（rootfs 白名单）→ Gpu（Mesa/gallium）→ VulkanIcd（用户驱动激活）
 *   → Box64（DYNAREC/库路径）→ WineCompat（Android 沙箱默认/HODLL）
 *   → Fex（arm64ec 性能档）→ PerfBaseline（出厂调优串）→ Dxvk（真激活）
 *   → OptConf（/opt 生态 source 语义）→ [Tuning+User 在 PrefixStage 尾部]
 * ```
 *
 * 内容实现全部在 [EnvSupport]（与旧 WineEnvironment 逐字对齐），本文件
 * 只负责"顺序与可观测性"。
 */

/** 分层装配输入（EnvironmentStage 从管线上下文构造）。 */
class EnvLayerInput(
    val container: ContainerData,
    val resolved: WineRuntime.Resolved,
    /** 启动参数里提取的 hodll=/hodll64= token（提升为环境变量）。 */
    val argEnvTokens: List<String> = emptyList(),
    /** 是否前缀构建会话（wineboot）。 */
    val isPrefixSession: Boolean = false,
    /** 启动链已算好的 conf 快照（免二次读盘）。 */
    val confSnapshot: Map<String, String>? = null,
    /** Vulkan 驱动激活计划（DriverPackStage 计算；null = Mesa 内置档）。 */
    val vulkanActivation: VulkanActivation? = null,
    val stamp: (String) -> Unit = {}
)

/** Vulkan 驱动激活计划（WrapperDriverSupport.activationFor 的透传载体）。 */
data class VulkanActivation(
    val icd: File,
    val driverDir: File,
    val adrenotoolsDriverDir: File?,
    val adrenotoolsDriverName: String?,
    val adrenotoolsHooksDir: File?,
    val adrenotoolsTempDir: File?,
    val wrapperStack: Boolean,
    val x11wsi: Boolean,
    val routedFromWrapperSlot: String?
)

/** 环境层：按序合并进会话 env。 */
interface EnvLayer {
    val id: String
    fun apply(input: EnvLayerInput, env: MutableMap<String, String>)
}

/** 装配器：固定层序执行 + 逐层决策日志。 */
object WineEnvBuilder {

    /** 会话主链层序（Tuning/User 层由 PrefixStage 尾部单独应用）。 */
    val SESSION_LAYERS: List<EnvLayer> = listOf(
        BaseEnvLayer,
        GpuEnvLayer,
        VulkanIcdLayer,
        Box64EnvLayer,
        WineCompatLayer,
        FexPresetLayer,
        PerfBaselineLayer,
        DxvkEnvLayer,
        OptConfLayer
    )

    /** 尾部层（用户最终覆盖；前缀/注册表步骤全部就绪后应用）。 */
    val TAIL_LAYERS: List<EnvLayer> = listOf(
        TuningEnvLayer
    )

    /** 按层序装配（每层一行日志；层内异常不中断 —— 记警告后继续）。 */
    fun assemble(
        layers: List<EnvLayer>,
        input: EnvLayerInput,
        env: MutableMap<String, String>
    ) {
        for (layer in layers) {
            runCatching { layer.apply(input, env) }
                .onFailure {
                    input.stamp("⚠ 环境层 ${layer.id} 异常：${it.message}（跳过该层，继续装配）")
                }
        }
    }
}

/** 基础白名单 + WINEPREFIX + 运行时目录兜底。 */
object BaseEnvLayer : EnvLayer {
    override val id = "base"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        env.putAll(EnvSupport.buildBaseEnv(input.container, input.resolved.wineDir))
        env["WINEPREFIX"] = input.container.prefixPath
        EnvSupport.ensureRuntimeDirs(input.container)
    }
}

/** Mesa/gallium 渲染器选择（auto 分层探测）。 */
object GpuEnvLayer : EnvLayer {
    override val id = "gpu"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        EnvSupport.applyGpuEnv(env, input.container)
    }
}

/** Vulkan 用户驱动激活（ICD + LD_LIBRARY_PATH 前插 + adrenotools 四件套 + zink 联动）。 */
object VulkanIcdLayer : EnvLayer {
    override val id = "vulkan-icd"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        val act = input.vulkanActivation ?: return
        env["VK_ICD_FILENAMES"] = act.icd.absolutePath
        env["VK_LOADER_DEBUG"] = "error"
        val ldParts = buildList {
            add(act.driverDir.absolutePath)
            if (act.adrenotoolsDriverDir != null && act.adrenotoolsDriverDir != act.driverDir) {
                add(act.adrenotoolsDriverDir.absolutePath)
            }
            env["LD_LIBRARY_PATH"]?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
        env["LD_LIBRARY_PATH"] = ldParts.joinToString(":")
        if (act.wrapperStack) {
            act.adrenotoolsHooksDir?.let { env["ADRENOTOOLS_HOOKS_PATH"] = it.absolutePath }
            act.adrenotoolsTempDir?.let { runCatching { it.mkdirs() } }
            val name = act.adrenotoolsDriverName
            val dir = act.adrenotoolsDriverDir
            if (name != null && dir != null) {
                env["ADRENOTOOLS_DRIVER_PATH"] = dir.absolutePath.let {
                    if (it.endsWith("/")) it else "$it/"
                }
                env["ADRENOTOOLS_DRIVER_NAME"] = name
            }
        }
        if (com.linbox.apps.containers.launcher.WrapperDriverSupport.shouldForceZink(input.container.gallium)) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
            env["GALLIUM_DRIVER"] = "zink"
            env.putIfAbsent("ZINK_DESCRIPTORS", "lazy")
            env.putIfAbsent("ZINK_DEBUG", "compact")
            env.putIfAbsent("TU_DEBUG", "noconform")
        }
    }
}

/** Box64 / FEXCore 后端（DYNAREC 四档 + 依赖闭包路径）。 */
object Box64EnvLayer : EnvLayer {
    override val id = "box64"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        val backend = input.resolved.backend
        if (backend != com.linbox.apps.containers.ContainerBackend.BOX64 &&
            backend != com.linbox.apps.containers.ContainerBackend.FEXCORE
        ) return
        EnvSupport.applyBox64Env(env, input.container, input.resolved.wineDir)
        // 前缀构建会话：SAFEFLAGS=0（用户设备实测 1/2 触发 ntdll 早期
        // SIGSEGV 的定稿保留；wineboot 是容器可用性的关键一次性路径）
        if (input.isPrefixSession) {
            env["BOX64_DYNAREC_SAFEFLAGS"] = "0"
        }
        // 依赖闭包缺失诊断（旧包没有 x86_64-bionic 目录，环境变量救不了
        // 缺文件 —— 重装指引直接写进会话日志）
        if (!File(input.resolved.wineDir, "lib/x86_64-bionic").isDirectory) {
            input.stamp(
                "警告: 该 wine 包缺少 lib/x86_64-bionic 依赖闭包（旧 CI 构建）——" +
                    "box64 加载 unix .so 时将报 Symbol shm_open not found；" +
                    "请用新 CI 重跑 build-wine-bionic（x86_64 形态）并重装该包"
            )
        }
    }
}

/** Android 沙箱兼容默认 + arm64ec 仿真器 DLL（HODLL/HODLL64）。 */
object WineCompatLayer : EnvLayer {
    override val id = "wine-compat"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        val userEnv = input.container.env +
            if (input.argEnvTokens.isEmpty()) "" else " " + input.argEnvTokens.joinToString(" ")
        EnvSupport.applyWineCompatEnv(
            env, input.resolved.arch, input.resolved.wineDir, userEnv
        )
    }
}

/** arm64ec 线性能档（FEX_* env + ~/.fex-emu/Config.json 双通道）。 */
object FexPresetLayer : EnvLayer {
    override val id = "fex-preset"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        if (input.resolved.backend != com.linbox.apps.containers.ContainerBackend.ARM64EC) return
        EnvSupport.applyFexPresetEnv(env, input.container, input.stamp)
        EnvSupport.ensureFexConfigFile(env, input.container, input.stamp)
    }
}

/** 全局性能基线（全 putIfAbsent，conf/env= 可覆盖）。 */
object PerfBaselineLayer : EnvLayer {
    override val id = "perf-baseline"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        EnvSupport.applyPerfBaselineEnv(env, input.stamp)
    }
}

/** DXVK 真激活（D3D/DXGI 全家 native,builtin）。 */
object DxvkEnvLayer : EnvLayer {
    override val id = "dxvk"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        EnvSupport.applyDxvkEnv(env, input.container, input.stamp)
    }
}

/** /opt 生态 conf（source 语义）+ MIDI 音色库探测。 */
object OptConfLayer : EnvLayer {
    override val id = "opt-conf"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        // 生态自愈（rootfs/opt 顶层生态 tar 包自动解包 + 套层候选）
        com.linbox.apps.containers.launcher.OptEcosystemSupport.ensure(
            input.resolved.wineDir, input.stamp
        )
        val snapshot = input.confSnapshot ?: EnvSupport.readOptConfs(input.resolved.wineDir)
        EnvSupport.applyOptConfEnv(
            env, input.container, input.resolved.wineDir, input.stamp, snapshot
        )
        EnvSupport.applyMidiSoundfontEnv(env, input.stamp)
    }
}

/** 容器调优 + 用户附加环境（链路最后：可覆盖一切上游变量）。 */
object TuningEnvLayer : EnvLayer {
    override val id = "tuning+user"
    override fun apply(input: EnvLayerInput, env: MutableMap<String, String>) {
        EnvSupport.applyTuningEnv(env, input.container)
        EnvSupport.applyExtraEnv(env, input.container)
    }
}
