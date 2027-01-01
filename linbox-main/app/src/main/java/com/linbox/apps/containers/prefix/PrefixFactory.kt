package com.linbox.apps.containers.prefix

import android.content.Context
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launch.WineSessionManager
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.util.SafeFileOps
import java.io.File

/**
 * 前缀工厂（v8 重制核心件）—— bionic wine 前缀构建的统一入口。
 *
 * 完全取代旧链路"首次启动 → 现场 wineboot -i（分钟级、挂死面大、靠
 * 看门狗兜底）"的模型，改为三级供给：
 *
 * ```
 * ensurePrefix(container)
 *   ├─ 前缀就绪（system.reg）→ 戳比对 → 一致：READY（零 wineboot，秒开）
 *   │                                    不一致：增量 wineboot -u（≤180s）→ UPDATED
 *   ├─ 前缀缺失 → 模板定位（四级来源）
 *   │     ├─ 有模板 → 清场解压 + LayerDllSync + dosdevices + 种子
 *   │     │           → 骨架级（manifest.mode=skeleton）→ 增量 wineboot -u → UPDATED
 *   │     │           → 完整级（mode=full）→ INSTANTIATED（零 wineboot）
 *   │     └─ 无模板 → wineboot 回退构建（冒烟+看门狗+重试）→ FALLBACK_BUILT
 *   │                   └─ 成功即快照设备黄金模板（同指纹永久免 wineboot）
 *   └─ 任何失败 → FAILED（会话日志给出完整证据链）
 * ```
 *
 * 就绪后的完整种子链（dosdevices/注册表卫生/全局 DllOverrides/音频键/
 * modeset/现代化外观/函数库/DXVK/locale）由启动管线 PrefixStage 幂等
 * 执行，与本工厂解耦。
 */
object PrefixFactory {

    /** 前缀供给结果。 */
    enum class ProvisionResult(val label: String) {
        READY("已就绪（零 wineboot）"),
        UPDATED("增量更新完成"),
        INSTANTIATED("模板实例化（秒级）"),
        FALLBACK_BUILT("wineboot 回退构建完成"),
        FAILED("前缀供给失败")
    }

    /**
     * 确保容器前缀可用（启动管线 PrefixStage / 容器创建预制共用入口）。
     *
     * @param vdResolution wineboot 回退构建时的虚拟桌面分辨率（模板路径
     *        不消费）。
     */
    fun ensurePrefix(
        context: Context?,
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        vdResolution: String = "",
        allowWineboot: Boolean = true,
        log: (String) -> Unit = {}
    ): ProvisionResult {
        // ---- 1) 已就绪：戳比对 → 快路径或增量更新 ----
        if (PrefixLayout.isPrefixReady(container)) {
            return when (PrefixMaintainer.updateIfStale(resolved, container, env, log)) {
                PrefixMaintainer.UpdateResult.UP_TO_DATE -> ProvisionResult.READY
                PrefixMaintainer.UpdateResult.UPDATED -> ProvisionResult.UPDATED
                PrefixMaintainer.UpdateResult.FAILED -> ProvisionResult.READY.also {
                    log("⚠ 增量更新未确认成功 —— 继续会话（ntdll 首进程内建更新兜底）")
                }
            }
        }

        // ---- 2) 未就绪：模板优先 ----
        val pack = PrefixTemplateStore.locate(context, resolved)
        if (pack != null) {
            log("前缀模板命中：${pack.source.label}（${pack.file.name}）")
            if (instantiateFromTemplate(context, resolved, container, pack, log)) {
                val manifest = PrefixTemplateStore.readManifestFrom(File(container.prefixPath))
                return if (manifest != null && manifest.isFull) {
                    ProvisionResult.INSTANTIATED
                } else {
                    // 骨架级模板：一次有界增量 wineboot 把 hive 补全
                    log("骨架级模板（无完整 hive）→ 增量 wineboot -u 补全（≤${PrefixMaintainer.UPDATE_TIMEOUT_SEC}s）")
                    if (!allowWineboot) {
                        log("当前上下文不允许 wineboot（容器创建预制）—— 留待首次启动补全")
                        ProvisionResult.INSTANTIATED
                    } else {
                        when (PrefixMaintainer.updateIfStale(resolved, container, env, log)) {
                            PrefixMaintainer.UpdateResult.UPDATED,
                            PrefixMaintainer.UpdateResult.UP_TO_DATE -> ProvisionResult.UPDATED
                            PrefixMaintainer.UpdateResult.FAILED -> ProvisionResult.FAILED.also {
                                log("⚠ 骨架模板增量补全失败 —— 请查看上方日志（下次启动自动重试）")
                            }
                        }
                    }
                }
            }
            // 模板解压失败 → 落到回退构建
        } else {
            log("无可用前缀模板（wine 槽位/黄金模板//opt 生态/APK 资产四级均未命中）")
        }

        // ---- 3) 回退：有界 wineboot ----
        if (!allowWineboot) {
            log("当前上下文不允许 wineboot（容器创建预制）—— 前缀留待首次启动构建")
            return ProvisionResult.FAILED
        }
        PrefixLayout.ensureSkeletonDirs(container)
        return if (PrefixFallbackBuilder.build(resolved, container, env, vdResolution, log)) {
            ProvisionResult.FALLBACK_BUILT
        } else {
            ProvisionResult.FAILED
        }
    }

    /**
     * 解压产物是否具备前缀模板特征（防御非模板归档误判）。
     *
     * 合法模板（full / skeleton / component 三布局）至少携带其一：
     *  - system.reg / user.reg（full、skeleton 的注册表 hive）
     *  - .prefix-pack-manifest.json（make_prefix_pack.py / PrefixPackWriter 清单）
     *  - .update-timestamp（full --keep-stamp 布局）
     *  - drive_c.tar.xz / system.reg.xz / user.reg.xz（component 布局，
     *    由 PrefixAssetInflater 随后自解）
     */
    private fun looksLikePrefixTemplate(prefix: File): Boolean {
        val markers = listOf(
            "system.reg", "user.reg", "userdef.reg",
            PrefixTemplateStore.MANIFEST_NAME, ".update-timestamp"
        )
        if (markers.any { File(prefix, it).isFile }) return true
        val compRe = Regex("^(drive_c|directx|system\\.reg|user\\.reg|userdef\\.reg)\\.(tar\\.(xz|txz|gz|tgz|zst)|xz|tar)$")
        return prefix.listFiles()
            .orEmpty()
            .any { it.isFile && compRe.matchEntire(it.name.lowercase()) != null }
    }

    /**
     * 模板实例化：清场 → 解压 → DLL 铺设 → dosdevices → 基础种子。
     *
     * @return true 实例化成功（system.reg 落盘或骨架就位）。
     */
    private fun instantiateFromTemplate(
        context: Context?,
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        pack: PrefixTemplateStore.TemplatePack,
        log: (String) -> Unit
    ): Boolean {
        val t0 = System.currentTimeMillis()
        val prefix = File(container.prefixPath)
        return runCatching {
            // 清场：半成品/残留一律重来（system.reg 缺失的目录没有可保内容）
            if (prefix.exists()) {
                if (!SafeFileOps.deleteTree(prefix)) {
                    log("⚠ 前缀目录清场未完成（部分文件被占用）—— 继续尝试覆盖解压")
                }
            }
            prefix.mkdirs()

            if (!PrefixTemplateStore.extract(pack, context, prefix, log)) {
                return false
            }

            // v8.5.2：解压结果防御校验 —— 模板包解出来必须至少含一个
            // 前缀特征件（注册表 hive / 清单 / 时间戳 / 组件化 xz）。
            // 防“非模板归档被误当模板包”的历史事故：解压成功但内容是
            // 别的东西（如 drive_c 内容直接铺在前缀根）时，残留文件会
            // 与 wineboot 产物混在前缀里（windows/、users/ 落在
            // containers/<name>/prefix/ 根下）—— 判定无效即清场回退，
            // 宁可多一次 wineboot 也不留脏前缀。
            if (!looksLikePrefixTemplate(prefix)) {
                log("⚠ 模板包解压产物缺少前缀特征件（无 system.reg / 清单 / 组件化 xz）—— 判定非前缀模板，清场回退 wineboot 构建")
                if (SafeFileOps.deleteTree(prefix)) {
                    prefix.mkdirs()
                }
                return false
            }

            // v8.3：模板包携带的组件化资产自解（drive_c/directx xz +
            // system/user 注册表 hive；arm64ec 跳过 directx）—— 在
            // LayerDllSync 与就绪判定之前，模板携带的 system.reg
            // 直接作为就绪判据
            runCatching {
                PrefixAssetInflater.inflate(prefix, resolved, container, log)
            }.onFailure { log("⚠ 前缀打包资产自解异常：${it.message}（不影响后续链）") }

            // wine 层 PE DLL 铺设（创建规则：已存在不动）
            LayerDllSync.syncAtCreation(resolved, container, log)

            // 盘符矩阵（z:→rootfs 重指 / c:/d:/e:/x: 补齐 / storage 入口）
            PrefixLayout.ensureDosdevices(container, log)

            // 基础种子：UAC 关闭（安装器兼容）
            runCatching {
                PrefixRegistrySeeder.seedEnableLUA(resolved, container, emptyMap(), log)
            }

            val ready = File(prefix, "system.reg").isFile
            log(
                "前缀模板实例化${if (ready) "成功" else "完成（骨架级）"}" +
                    "（${(System.currentTimeMillis() - t0) / 1000.0}s，来源=${pack.source.label}）" +
                    if (ready) " —— 免 wineboot" else " —— 首启增量补全"
            )
            ready
        }.getOrElse {
            log("⚠ 前缀模板实例化异常：${it.message}（回退 wineboot 构建）")
            false
        }
    }

    // ------------------------------------------------------------------
    // 容器创建预制（后台、无 wineboot）
    // ------------------------------------------------------------------

    /**
     * 容器创建时的后台预制：仅模板路径（快、零 wine、不弹窗）；模板缺失
     * 时静默留给首次启动。fire-and-forget，日志进容器日志目录。
     */
    fun precreateAsync(context: Context, container: ContainerData) {
        Thread({
            runCatching {
                if (PrefixLayout.isPrefixReady(container)) return@Thread
                if (!com.linbox.apps.containers.ContainerManager.rootfsReady()) return@Thread
                // v8.5.2：竞态保护 —— 创建容器后 UI 立即提交 wineboot 构建
                // 会话（创建即构建前缀）；此时模板预制线程若还在解压/清场，
                // 两者会交叉写前缀目录。已有运行会话/启动链时让位，前缀
                // 交给会话链构建。
                if (WineSessionManager.activeSessions.containsKey(container.name) ||
                    WineSessionManager.hasPending(container.name)
                ) {
                    return@Thread
                }
                val resolved = runCatching {
                    WineRuntime.resolve(container)
                }.getOrNull() ?: return@Thread
                val logFile = File(
                    File("${com.linbox.apps.containers.ContainerManager.CONTAINERS_ROOT}/logs"),
                    "precreate-${container.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}.log"
                )
                val log: (String) -> Unit = { line ->
                    runCatching { logFile.appendText(line + "\n") }
                }
                log("[$container] 容器创建预制：模板化前缀（免 wineboot）")
                val result = ensurePrefix(
                    context.applicationContext, resolved, container,
                    emptyMap(), allowWineboot = false, log = log
                )
                log("[$container] 预制结果：${result.label}")
            }
        }, "linbox-prefix-precreate").apply { isDaemon = true; start() }
    }
}
