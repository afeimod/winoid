package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.GuanliSupport
import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.env.VulkanActivation
import com.linbox.apps.containers.launcher.WrapperDriverSupport
import java.io.File

/**
 * 驱动包阶段：图形/翻译层 tar 的物化解压（运行会话先解压选中槽位）+
 * Vulkan 驱动激活计划的计算与验证（激活注入由环境层 VulkanIcdLayer 执行）。
 *
 * 解压目标矩阵（与旧链路逐字对齐）：
 *  - zink(/opt/zink)、wined3d(/opt/vkord3d)、dxvk(/opt/dxvk1)、
 *    fexcore(/opt/fexcore)、vkd3d12(/opt/vkd3d12) —— 前两者外均落
 *    容器 C 盘 windows；
 *  - d7d8（/opt/d7d8）：d3d9/d3d11 强制档、default 还原档 → C 盘 windows，
 *    ddraw 同级绘制档 → 本次启动 exe 同目录；
 *  - wrapper(/opt/wrapper)、turnip(/opt/tz)、yuzu(/opt/yuzu) —— 独立
 *    目录驱动模型（自生成 ICD，rootfs 零覆盖，多版本共存），槽位未装
 *    而 /opt 有包时自动安装。
 *
 * Vulkan 激活验证（不可用槽位显式回退 Mesa 内置 Turnip，原因逐条进
 * 会话日志：glibc 构建 / 非 ELF / 缺哪个依赖，全部点名）。
 */
object DriverPackStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "driver-pack"

    override fun run(ctx: PipelineContext): StageOutcome {
        val container = ctx.container
        val prefixWin = File(container.prefixPath, "drive_c/windows")

        if (ctx.freshSession) {
            // ---- 图形/翻译层 tar 物化 ----
            listOf(
                Triple("Zink", container.zink, File(com.linbox.apps.containers.ContainerManager.ROOTFS_ROOT, "usr/lib")),
                Triple("WineD3D", container.wined3d, prefixWin),
                Triple("DXVK", container.dxvk, prefixWin),
                Triple("FEXCore", container.fexcore, prefixWin),
                Triple("VKD3D12", container.vkd3d12, prefixWin)
            ).forEach { (label, slot, dest) ->
                if (slot.isNotBlank() && slot != "off" && slot != ContainerData.DXVK_AUTO) {
                    val dir = when (label) {
                        "Zink" -> "zink"
                        "WineD3D" -> "vkord3d"
                        "FEXCore" -> "fexcore"
                        "VKD3D12" -> "vkd3d12"
                        else -> "dxvk1"
                    }
                    val tar = GuanliSupport.scanOpt(dir).firstOrNull { it.display == slot }
                    if (tar == null) {
                        ctx.stamp("⚠ 驱动槽位 $dir/$slot 未找到对应 tar 包（继续启动）")
                    } else {
                        runCatching { dest.mkdirs() }
                        val err = GuanliSupport.extractTarTo(tar.path, dest) { ctx.stamp(it) }
                        if (err != null) {
                            ctx.stamp("⚠ 驱动 ${tar.display} 解压失败：$err（继续启动）")
                        } else {
                            ctx.stamp("驱动包 ${tar.display}（$label）已解压 → ${dest.absolutePath}")
                            // dxvk tar 槽位接管时作废 APK 内置注入指纹 ——
                            // 切回 auto 档时强制重铺，防 stale DLL 残留
                            if (label == "DXVK") {
                                runCatching {
                                    File(File(container.prefixPath), "linboxmeta/.linbox-dxvk-applied").delete()
                                }
                            }
                        }
                    }
                }
            }

            // ---- d7d8 实现方式（/opt/d7d8 生态包） ----
            applyD7d8(ctx, prefixWin)

            // ---- Vulkan 驱动槽位自动安装（升级免重选的兼容入口） ----
            listOf(
                "wrapper" to container.wrapper,
                "tz" to container.turnip,
                "yuzu" to container.turnip
            ).forEach { (optDir, slot) ->
                if (slot.isNotBlank() && slot != "off" && WrapperDriverSupport.icdFor(slot) == null) {
                    val tar = GuanliSupport.scanOpt(optDir).firstOrNull { it.display == slot }
                    if (tar == null) {
                        ctx.stamp("⚠ Vulkan 驱动槽位 /opt/$optDir/$slot 未找到对应包且未安装（继续启动，走 Mesa 内置）")
                    } else {
                        val err = runCatching { WrapperDriverSupport.install(tar.path) { ctx.stamp(it) } }
                            .getOrElse { "安装异常：${it.message}" }
                        if (err != null) {
                            ctx.stamp("⚠ Vulkan 驱动 ${tar.display} 安装失败：$err（继续启动，走 Mesa 内置）")
                        }
                    }
                }
            }
        }

        // ---- Vulkan 驱动激活计划（wrapper/turnip 任一选中时） ----
        computeVulkanActivation(ctx)
        return StageOutcome.Continue
    }

    /** d7d8：强制档/还原档/ddraw 同级绘制。 */
    private fun applyD7d8(ctx: PipelineContext, prefixWin: File) {
        runCatching {
            val container = ctx.container
            val d7d8Tars = GuanliSupport.scanOpt("d7d8")
            if (d7d8Tars.isEmpty()) return
            val modes = container.d7d8Set
            fun pickTar(vararg names: String): GuanliSupport.OptTar? {
                val lower = names.map { it.lowercase() }
                d7d8Tars.firstOrNull {
                    it.fileName.lowercase() in lower || it.display.lowercase() in lower
                }?.let { return it }
                val kw = when (lower.firstOrNull()) {
                    "d7d8to9.tar.gz" -> "to9"
                    "d7d8to11.tar.gz" -> "to11"
                    else -> return null
                }
                return d7d8Tars.firstOrNull { it.display.lowercase().contains(kw) }
            }
            val cWin = File(container.prefixPath, "drive_c/windows")
            val forceTar = when {
                ContainerData.D7D8_D3D9 in modes -> pickTar("D7D8to9.tar.gz")
                ContainerData.D7D8_D3D11 in modes -> pickTar("D7D8to11.tar.gz")
                else -> null
            }
            if (forceTar != null) {
                runCatching { cWin.mkdirs() }
                val err = GuanliSupport.extractTarTo(forceTar.path, cWin) { ctx.stamp(it) }
                if (err != null) {
                    ctx.stamp("⚠ d7d8 ${forceTar.display} 解压失败：$err（继续启动）")
                } else {
                    ctx.stamp("d7d8 强制档 ${forceTar.display} 已解压 → ${cWin.absolutePath}")
                }
            } else {
                // 默认（不勾选任何）= 恢复官方 ddraw/d3d8.dll
                val defaultTar = d7d8Tars.firstOrNull {
                    it.display.lowercase().contains("default")
                }
                if (defaultTar != null) {
                    runCatching { cWin.mkdirs() }
                    val err = GuanliSupport.extractTarTo(defaultTar.path, cWin) { ctx.stamp(it) }
                    if (err != null) {
                        ctx.stamp("⚠ d7d8 默认还原包 ${defaultTar.display} 解压失败：$err（继续启动）")
                    } else {
                        ctx.stamp("d7d8 默认档 ${defaultTar.display} 已解压（还原官方 ddraw/d3d8.dll）→ ${cWin.absolutePath}")
                    }
                }
            }
            // ddraw 同级绘制：解压 ddraw.tar.gz 到本次启动 exe 的同目录
            if (ContainerData.D7D8_DDRAW in modes) {
                val exePath = ctx.argv.firstOrNull { it.isNotBlank() }
                val exeDir = exePath?.let { CommandStage.resolveExeWorkingDir(it, container) }
                if (exeDir == null) {
                    ctx.stamp("⚠ d7d8 ddraw 同级绘制：未选定游戏 exe 或目录不存在（请先选择 exe），跳过")
                } else {
                    val ddrawTar = d7d8Tars.firstOrNull {
                        it.fileName.equals("ddraw.tar.gz", ignoreCase = true) ||
                            it.display.equals("ddraw", ignoreCase = true)
                    } ?: d7d8Tars.firstOrNull {
                        val n = it.display.lowercase()
                        n.contains("ddraw") && !n.contains("to9") &&
                            !n.contains("to11") && !n.contains("default")
                    }
                    if (ddrawTar == null) {
                        ctx.stamp("⚠ d7d8 ddraw 同级绘制：/opt/d7d8 下未找到 ddraw.tar.gz（跳过）")
                    } else {
                        val err = GuanliSupport.extractTarTo(ddrawTar.path, exeDir) { ctx.stamp(it) }
                        if (err != null) {
                            ctx.stamp("⚠ d7d8 ddraw 同级绘制解压失败：$err（继续启动）")
                        } else {
                            ctx.stamp("d7d8 ddraw 同级绘制 ${ddrawTar.display} 已解压 → ${exeDir.absolutePath}")
                        }
                    }
                }
            }
        }
    }

    /** Vulkan 激活计划：验证可用性，不可用显式回退 Mesa 内置（path.conf 同步回写）。 */
    private fun computeVulkanActivation(ctx: PipelineContext) {
        val container = ctx.container
        val resolved = ctx.resolved
        val activeVkSlot = when {
            container.wrapper.isNotBlank() && container.wrapper != "off" ->
                "wrapper:${container.wrapper}"
            container.turnip.isNotBlank() && container.turnip != "off" ->
                "turnip:${container.turnip}"
            else -> return   // Mesa 内置档：零注入
        }
        val slotName = activeVkSlot.substringAfter(':')

        // 系统专有驱动档（wrapper="system"）：先确保 wrapper 栈就位
        if (slotName == WrapperDriverSupport.SYSTEM_SLOT) {
            val stackOk = runCatching {
                WrapperDriverSupport.ensureWrapperStackAvailable(ctx.appContext) { ctx.stamp(it) }
            }.getOrDefault(false)
            if (!stackOk) {
                ctx.stamp("⚠ 系统驱动：wrapper 栈不可用（资产缺失/安装失败），回退 Mesa 内置 Turnip")
            }
        }

        // 激活计划（ELF 平台识别 + wrapper 栈路由 + 依赖闭环预检）
        var act = WrapperDriverSupport.activationFor(slotName)
        // android 平台驱动（高通/联发科专有 yuzu 包，无 X11 WSI）若无
        // wrapper 栈可路由 → 自动安装内置 wrapper 栈后重算一次
        if (act != null && !act.wrapperStack && !act.x11wsi) {
            val stackOk = runCatching {
                WrapperDriverSupport.ensureWrapperStackAvailable(ctx.appContext) { ctx.stamp(it) }
            }.getOrDefault(false)
            if (stackOk) {
                act = WrapperDriverSupport.activationFor(slotName)
                if (act?.wrapperStack == true) {
                    ctx.stamp("已自动安装内置 wrapper 栈：专有驱动 $slotName 经 adrenotools 路由（X11 WSI 由 wrapper 提供）")
                }
            }
        }

        // 回退时 path.conf 一并回写 Mesa 内置（防 conf 残留旧 ICD 误导
        // glibc/startwine 链路）
        val fallbackStockConf = {
            val stockIcd = WrapperDriverSupport.bundledTurnipIcd()
            if (stockIcd != null) {
                runCatching {
                    GuanliSupport.syncPathConfVkIcd(stockIcd.absolutePath, resolved.wineDir) { ctx.stamp(it) }
                }.onFailure { ctx.stamp("⚠ path.conf 回写异常：${it.message}（不影响本次会话）") }
            }
        }

        when {
            act == null -> {
                ctx.stamp(
                    if (slotName == WrapperDriverSupport.SYSTEM_SLOT)
                        "⚠ 系统驱动档不可用：wrapper 栈未就位（内置资产安装失败？），回退 Mesa 内置 Turnip"
                    else
                        "⚠ Vulkan 驱动 $slotName 的 ICD 清单未就位（安装失败或包内无 libvulkan*.so），回退 Mesa 内置 Turnip"
                )
                fallbackStockConf()
            }
            act.platform == WrapperDriverSupport.DriverPlatform.GLIBC -> {
                ctx.stamp("⚠ Vulkan 驱动 $slotName 是 glibc 构建（DT_NEEDED 含 libc.so.6），bionic 原生 wine 无法 dlopen —— 回退 Mesa 内置 Turnip")
                ctx.stamp("   出路：① 改装 bionic 构建的 turnip 驱动包（LinBox CI 产物 linbox-turnip-driver-*-bionic.tar.gz）② 或装含 libvulkan_wrapper.so 的 wrapper 栈包经 adrenotools 路由")
                fallbackStockConf()
            }
            act.platform == WrapperDriverSupport.DriverPlatform.UNKNOWN -> {
                ctx.stamp("⚠ Vulkan 驱动 $slotName 无法识别 ABI（ICD 目标非有效 ARM64 ELF，文件损坏？）—— 回退 Mesa 内置 Turnip")
                fallbackStockConf()
            }
            act.missingDeps.isNotEmpty() -> {
                ctx.stamp("⚠ Vulkan 驱动 $slotName 依赖未闭环：${act.missingDeps.joinToString("、")}（驱动目录/rootfs/usr/lib/系统库均未找到）—— 回退 Mesa 内置 Turnip")
                ctx.stamp("   出路：换完整驱动包，或把缺的 .so 一并放进驱动包重新安装（wrapper 栈常见缺 libandroid-sysvshm.so）")
                fallbackStockConf()
            }
            else -> {
                // 激活成功：NDK 依赖前置解析（wrapper 栈 verneed 校验兜底）
                if (act.wrapperStack) {
                    val ndkLinked = WrapperDriverSupport.ensureNdkDeps()
                    if (ndkLinked > 0) {
                        ctx.stamp("NDK 依赖前置解析：rootfs/usr/lib 新建 $ndkLinked 个系统库软链（libbinder_ndk 链 verneed 校验兜底）")
                    }
                }
                ctx.vulkanActivation = VulkanActivation(
                    icd = act.icd,
                    driverDir = act.driverDir,
                    adrenotoolsDriverDir = act.adrenotoolsDriverDir,
                    adrenotoolsDriverName = act.adrenotoolsDriverName,
                    adrenotoolsHooksDir = act.adrenotoolsHooksDir,
                    adrenotoolsTempDir = act.adrenotoolsTempDir,
                    wrapperStack = act.wrapperStack,
                    x11wsi = act.x11wsi,
                    routedFromWrapperSlot = act.routedFromWrapperSlot
                )
                if (act.wrapperStack) {
                    ctx.stamp(
                        "wrapper 栈激活（${
                            if (act.routedFromWrapperSlot != null) "android 平台驱动，经 ${act.routedFromWrapperSlot} 的 wrapper 栈路由"
                            else "本槽位 wrapper 栈"
                        }）：adrenotools 加载 ${act.adrenotoolsDriverName ?: "系统专有驱动"}，X11 WSI 由 wrapper 提供" +
                            (act.adrenotoolsHooksDir?.let { "（hooks=${it.name}/）" } ?: "")
                    )
                } else {
                    ctx.stamp(
                        "Vulkan 驱动激活（$activeVkSlot）：VK_ICD_FILENAMES → ${act.icd.absolutePath}" +
                            "（bionic ✓，X11 WSI ${if (act.x11wsi) "✓" else "✗ android 平台构建"}）"
                    )
                    if (!act.x11wsi) {
                        ctx.stamp("⚠ 该驱动为 android 平台构建（无 X11 WSI）且无 wrapper 栈可路由：DXVK 交换链可能创建失败")
                        ctx.stamp("   出路：装一个含 libvulkan_wrapper.so 的 wrapper 栈包（自动路由）或换 X11 平台构建包")
                    }
                }
                // 激活成功即落 conf —— path.conf 的 VK_ICD_FILENAMES 行原位
                // 改写为本驱动 ICD（conf 与容器选择永远一致）
                runCatching {
                    GuanliSupport.syncPathConfVkIcd(act.icd.absolutePath, resolved.wineDir) { ctx.stamp(it) }
                }.getOrElse { ctx.stamp("⚠ path.conf 同步异常：${it.message}（不影响本次会话）") }
                if (WrapperDriverSupport.shouldForceZink(container.gallium)) {
                    ctx.stamp("GL 联动 zink：GALLIUM_DRIVER=zink（GL over Vulkan → 用户驱动；环境层注入）")
                } else {
                    ctx.stamp("GL 保持 ${container.gallium}（用户显式选择，仅 Vulkan 侧走用户驱动）")
                }
                ctx.stamp("（切回 Mesa 内置 Turnip：图形驱动页选回默认即可，零文件读写）")
            }
        }
    }
}
