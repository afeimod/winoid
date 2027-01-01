package com.linbox.apps.containers.prefix

import android.content.Context
import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.launcher.WineRuntime
import com.termux.x11.controller.core.TarCompressorUtils
import java.io.File
import org.json.JSONObject

/**
 * 前缀模板仓库（v8 重制核心件，参考 Bannerlator prefixPack 模型）。
 *
 * bionic wine 前缀的"构建"不再依赖设备上现场跑 wineboot —— 预构建的
 * **前缀模板包**（prefix-pack.tar.zst：注册表 hive + drive_c 骨架 +
 * dosdevices + .update-timestamp）解压即得可用前缀，秒级完成；增量维护
 * 由 [PrefixMaintainer] 按 .update-timestamp 与 wine.inf mtime 的比对
 * 驱动（仅 wine 槽位变更时跑一次有界 wineboot -u）。
 *
 * 模板来源四级（先到先得）：
 *  1. **wine 槽位自带** `<wineDir>/prefix-pack.tar.zst` —— CI 构建 wine 时
 *     附带（build-prefix-pack 工作流产物，随 wine tar 一起装进槽位）；
 *  2. **设备黄金模板** `<WINE_OPT>/prefix-template/<fingerprint>/prefix-pack.tar.zst`
 *     —— 本机 wineboot 成功后自动快照（[PrefixPackWriter]），同指纹永久复用，
 *     "第一个容器慢、之后全部秒开"；
 *  3. 「/opt 生态包」 `<optRoot>/prefix/pack/` 目录下任意 `*.tar.zst` —— 用户手动放入 /
 *     生态包发行（可放 .tar.xz）；
 *  4. **APK 内置资产** `builtin/prefix/prefix-pack.tar.zst` —— 骨架级模板
 *     （注册表种子 + 目录树；首启仍需一次增量 wineboot，但免从零全量构建）。
 */
object PrefixTemplateStore {

    /** 模板包标准文件名（.tar.zst）。 */
    const val PACK_NAME = "prefix-pack.tar.zst"

    /** 模板包内自描述清单（解压后位于前缀根）。 */
    const val MANIFEST_NAME = ".prefix-pack-manifest.json"

    /** 黄金模板根目录（设备端快照仓库）。 */
    val GOLDEN_ROOT: File get() = File(ContainerManager.WINE_OPT_DIR, "prefix-template")

    /** 模板来源。 */
    enum class Source(val label: String) {
        WINE_SLOT("wine槽位自带"),
        GOLDEN("设备黄金模板"),
        OPT_ECOSYSTEM("/opt 生态包"),
        APK_ASSET("APK 内置资产")
    }

    /** 模板清单（包内 MANIFEST_NAME；缺省字段按骨架级处理）。 */
    data class Manifest(
        val format: Int,
        val wineSlot: String,
        val wineInfMtime: Long,
        val arch: String,
        val mode: String,          // full = 完整 hive（免 wineboot）；skeleton = 骨架（首启增量 wineboot）；
                                   // component = 组件化（drive_c/directx xz + hive.xz，实例化时
                                   // PrefixAssetInflater 解压后即完整 hive，同样免 wineboot）
        val createdAt: Long,
        val entries: Int,
        val appVersion: String
    ) {
        /** 完整级（免 wineboot）：full 直接是完整 hive；component 经
         * PrefixAssetInflater 解压后为完整 hive（实例化链内已消化）。 */
        val isFull: Boolean get() = mode == "full" || mode == "component"
    }

    /** 定位结果：包文件 + 来源 + 清单（清单缺失时 null = 按骨架处理）。 */
    data class TemplatePack(val file: File, val source: Source, val manifest: Manifest?)

    /**
     * wine 槽位指纹（模板身份）：槽位名 + wine.inf mtime（秒）。
     * wine 升级 / 重装（mtime 变化）→ 指纹变化 → 黄金模板自动换代。
     */
    fun fingerprint(resolved: WineRuntime.Resolved): String {
        val inf = wineInf(resolved)
        val mtime = if (inf.isFile) inf.lastModified() / 1000L else 0L
        val safeName = resolved.wineDir.name.replace(Regex("[^A-Za-z0-9._-]"), "-")
        return "$safeName-$mtime"
    }

    /** wine.inf 标准三候选位置。 */
    fun wineInf(resolved: WineRuntime.Resolved): File =
        listOf(
            File(resolved.wineDir, "share/wine/wine.inf"),
            File(resolved.wineDir, "files/share/wine/wine.inf"),
            File(resolved.wineDir, "share/default/wine.inf")
        ).firstOrNull { it.isFile } ?: File(resolved.wineDir, "share/wine/wine.inf")

    /** 黄金模板目录（按指纹隔离，多 wine 版本共存）。 */
    fun goldenDir(resolved: WineRuntime.Resolved): File =
        File(GOLDEN_ROOT, fingerprint(resolved))

    /** 黄金模板包文件。 */
    fun goldenPack(resolved: WineRuntime.Resolved): File =
        File(goldenDir(resolved), PACK_NAME)

    /**
     * 按四级优先级定位可用模板。任一级存在且可读即返回；全无 → null
     * （调用方走 wineboot 回退构建）。
     */
    fun locate(
        context: Context?,
        resolved: WineRuntime.Resolved
    ): TemplatePack? {
        // 1) wine 槽位自带
        File(resolved.wineDir, PACK_NAME).takeIf { it.isFile && it.length() > 1024 }?.let {
            return TemplatePack(it, Source.WINE_SLOT, readManifestOf(it))
        }
        // 2) 设备黄金模板
        goldenPack(resolved).takeIf { it.isFile && it.length() > 1024 }?.let {
            return TemplatePack(it, Source.GOLDEN, readManifestOf(it))
        }
        // 3) /opt 生态包（pack/ 子目录任意 *.tar.zst / *.tar.xz，最新优先）
        optPackCandidates(resolved)?.let {
            return TemplatePack(it, Source.OPT_ECOSYSTEM, readManifestOf(it))
        }
        // 4) APK 内置资产
        if (context != null && hasApkAsset(context)) {
            return TemplatePack(
                File(context.filesDir, "builtin-prefix-pack.tar.zst"),
                Source.APK_ASSET,
                null
            )
        }
        return null
    }

    // ------------------------------------------------------------------
    // v8.5.2：/opt 生态组件归档防误判（构建前缀双重解压根因）
    // ------------------------------------------------------------------

    /**
     * /opt/prefix 生态的**组件归档**基名（任意归档扩展名均属组件资产，
     * 由 [OptPrefixAssets] 在前缀就绪后解压到 drive_c/，绝非前缀模板包）。
     *
     * 历史 bug（用户 2026-11-17 反馈"drive_c.tar.xz 解压两次，一次到
     * containers/容器名/prefix/ 错误目录"）：`optPackCandidates` 曾把
     * `<rootfs>/opt/prefix` 目录本身也列为模板包来源，其下任意 `.tar.xz`
     * （drive_c.tar.xz / directx.tar.xz / fix-fonts.tar.xz）被
     * `maxByOrNull(lastModified)` 选中后，`instantiateFromTemplate` 把
     * **drive_c 的内容**（windows/、users/、Program Files/…）整包解压到
     * **前缀根** `containers/<name>/prefix/`（错误目录）；随后
     * `OptPrefixAssets.bootstrap` 又把同一个归档正确解压到 drive_c/ ——
     * 即"解压两次，一次错一次对"。且 arm64ec 的"跳过 directx"提示也
     * 因此形同虚设（跳过前就被误判路径解进了前缀根 —— "只提示跳过
     * 其实没跳过"）。
     */
    private val COMPONENT_ARCHIVE_BASES = setOf("drive_c", "directx", "fix-fonts")

    /** 归档扩展名（剥掉后取基名比对组件名）。 */
    private val ARCHIVE_EXT_RE = Regex("\\.(tar\\.(xz|gz|bz2|zst)|txz|tgz)$")

    /** 文件名是否为 /opt 生态组件归档（drive_c/directx/fix-fonts 任意扩展名）。 */
    private fun isComponentArchive(name: String): Boolean {
        val base = name.lowercase().replace(ARCHIVE_EXT_RE, "")
        return base in COMPONENT_ARCHIVE_BASES
    }

    /** /opt 生态 pack 目录内的候选包（取 mtime 最新；组件归档一律排除）。 */
    private fun optPackCandidates(resolved: WineRuntime.Resolved): File? {
        val roots = buildList {
            add(File("${ContainerManager.ROOTFS_ROOT}/opt/prefix/pack"))
            add(File(resolved.wineDir, "opt/prefix/pack"))
            // 兼容：模板包直接放 /opt/prefix 根目录的用法（文件名非组件名
            // 才会命中 —— prefix-pack.tar.zst / 自命名模板包照常可用）
            add(File("${ContainerManager.ROOTFS_ROOT}/opt/prefix"))
        }
        for (dir in roots) {
            if (!dir.isDirectory) continue
            val packs = dir.listFiles { f ->
                f.isFile && (
                    f.name.endsWith(".tar.zst") || f.name.endsWith(".tar.xz") ||
                        f.name == PACK_NAME
                    ) && !isComponentArchive(f.name)
            }.orEmpty()
            packs.maxByOrNull { it.lastModified() }?.let { return it }
        }
        return null
    }

    private fun hasApkAsset(context: Context): Boolean = runCatching {
        context.assets.open("builtin/prefix/prefix-pack.tar.zst").use { s ->
            s.read() >= 0
        }
        true
    }.getOrDefault(false)

    /**
     * APK 资产流式落到临时文件（TarCompressorUtils 需要文件句柄；只在
     * 确认资产存在后调用一次，落位后同会话内复用）。
     */
    internal fun stageApkAsset(context: Context, out: File): Boolean = runCatching {
        context.assets.open("builtin/prefix/prefix-pack.tar.zst").use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
        true
    }.getOrDefault(false)

    /** 读取 tar 包内清单（单条目流式提取，不解压整包）。 */
    private fun readManifestOf(pack: File): Manifest? = runCatching {
        val type = sniffType(pack) ?: return null
        // TarCompressorUtils 无单条目读取接口 —— 用临时解压到独立目录的
        // 方式成本过高；改为在"实例化后"读取前缀根的 MANIFEST_NAME。
        // 这里只回 null，清单语义由 PrefixFactory 在解压后统一处理。
        null
    }.getOrDefault(null)

    /** 从已解压的前缀根读取清单。 */
    fun readManifestFrom(prefixDir: File): Manifest? = runCatching {
        val f = File(prefixDir, MANIFEST_NAME)
        if (!f.isFile) return null
        val o = JSONObject(f.readText())
        Manifest(
            format = o.optInt("format", 1),
            wineSlot = o.optString("wineSlot", ""),
            wineInfMtime = o.optLong("wineInfMtime", -1L),
            arch = o.optString("arch", ""),
            mode = o.optString("mode", "skeleton"),
            createdAt = o.optLong("createdAt", 0L),
            entries = o.optInt("entries", 0),
            appVersion = o.optString("appVersion", "")
        )
    }.getOrNull()

    /**
     * 解压模板包到前缀目录（已由调用方清场）。
     * APK 资产先落位临时文件再解压；其余来源直接解压。
     */
    fun extract(pack: TemplatePack, context: Context?, destPrefix: File, log: (String) -> Unit): Boolean {
        val (file, type) = when (pack.source) {
            Source.APK_ASSET -> {
                val staged = File(destPrefix.parentFile ?: destPrefix, ".linbox-staged-apk-pack.tar.zst")
                if (!staged.isFile || staged.length() < 1024) {
                    if (context == null || !stageApkAsset(context, staged)) {
                        log("⚠ APK 内置前缀模板落位失败（资产读取异常）")
                        return false
                    }
                }
                staged to TarCompressorUtils.Type.ZSTD
            }
            else -> pack.file to (sniffType(pack.file) ?: TarCompressorUtils.Type.ZSTD)
        }
        if (!file.isFile || file.length() <= 1024) {
            log("⚠ 前缀模板包不可读：${file.absolutePath}（${file.length()}B）")
            return false
        }
        val ok = runCatching { TarCompressorUtils.extract(type, file, destPrefix) }
            .getOrDefault(false)
        if (ok) {
            log("前缀模板已解压（${pack.source.label} → ${destPrefix.absolutePath}）")
        } else {
            log("⚠ 前缀模板解压失败：${file.name}（${pack.source.label}；回退 wineboot 构建）")
        }
        if (pack.source == Source.APK_ASSET) {
            runCatching { file.delete() }
        }
        return ok
    }

    /** 魔数嗅探压缩类型（zstd / xz / gzip / plain tar）。 */
    internal fun sniffType(file: File): TarCompressorUtils.Type? = runCatching {
        java.io.RandomAccessFile(file, "r").use { raf ->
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
                    if (m == 5 && String(magic) == "ustar") TarCompressorUtils.Type.PLAIN
                    else null
                }
            }
        }
    }.getOrNull()
}
