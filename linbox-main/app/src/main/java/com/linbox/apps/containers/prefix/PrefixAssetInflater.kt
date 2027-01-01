package com.linbox.apps.containers.prefix

import com.linbox.apps.containers.ContainerBackend
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launcher.WineRuntime
import com.termux.x11.controller.core.TarCompressorUtils
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream

/**
 * 前缀根打包资产自解器（v8.3，用户："别忘了构建完成后自动解压一下那两个
 * xz 和 system 以及 user 注册表（arm64ec 跳过一个 xz）"）。
 *
 * ## 背景
 * 前缀模板包由用户自行打进（不再依赖 CI 现场 wineboot 构建）。用户模板包
 * 里携带的是**组件化资产**而非已铺开的目录树：
 *
 * ```
 * <prefix>/drive_c.tar.xz     → 解压到 <prefix>/drive_c/（字体/Program Files/
 *                               users 等驱动器内容）
 * <prefix>/directx.tar.xz     → 解压到 <prefix>/drive_c/（DirectX 运行库等
 *                               x86 预置件；arm64ec **跳过这一个**——
 *                               x86 预置 DLL 会破坏 arm64ec 前缀的加载序）
 * <prefix>/system.reg.xz      → xz 解压为 <prefix>/system.reg
 * <prefix>/user.reg.xz        → xz 解压为 <prefix>/user.reg
 * <prefix>/userdef.reg.xz     → xz 解压为 <prefix>/userdef.reg
 * ```
 *
 * ## 行为
 *  - 归档扩展名自适应：`.tar.xz / .txz / .tar.gz / .tgz / .tar`（魔数嗅探，
 *    不信任扩展名）；
 *  - 解压成功即删除源归档（幂等：归档消失 = 已消费；arm64ec 跳过的
 *    directx 归档改名 `.arm64ec-skip` 后不再重复判定）；
 *  - 注册表 .xz 解压为同名 hive（覆盖既有同名文件 —— 用户打进模板包的
 *    hive 就是要用的那份）；
 *  - 调用点：① [PrefixFactory.instantiateFromTemplate] 模板解压后、
 *    LayerDllSync/就绪判定前（模板包携带的 system.reg 直接作为就绪判据）；
 *    ② [PrefixStage.runPostChain]（wineboot 构建路径 + 补漏重试，先于
 *    /opt/prefix 生态注入 —— 用户模板 hive 是基底，生态 .reg 增量叠加上层）。
 */
object PrefixAssetInflater {

    /** 归档基名 → 解压目标（均为前缀根相对）。 */
    private val TAR_ARCHIVES = listOf("drive_c", "directx")

    /** arm64ec 跳过的归档（x86 预置件）。 */
    private const val ARM64EC_SKIP_ARCHIVE = "directx"

    /** 单文件 xz 解压目标（前缀根 hive）。 */
    private val HIVE_XZ = listOf("system.reg.xz", "user.reg.xz", "userdef.reg.xz")

    /** arm64ec 跳过标记后缀（改名后不再命中扫描 → 天然幂等）。 */
    private const val ARM64EC_SKIP_SUFFIX = ".arm64ec-skip"

    /** 归档候选扩展名（与 [OptPrefixAssets.extractOptArchive] 同序）。 */
    private val ARCHIVE_EXTS = listOf(".tar.xz", ".txz", ".tar.gz", ".tgz", ".tar")

    /** 是否 arm64ec 形态（与 OptPrefixAssets 同判据）。 */
    fun isArm64ec(resolved: WineRuntime.Resolved, container: ContainerData): Boolean =
        resolved.arch == WineRuntime.Arch.AARCH64 ||
            container.backend == ContainerBackend.ARM64EC

    /**
     * 扫描并消费前缀根的打包资产。
     *
     * @return true 全部处理成功（或无可处理项）。
     */
    fun inflate(
        prefix: File,
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        log: (String) -> Unit
    ): Boolean {
        if (!prefix.isDirectory) return false
        val arm64ec = isArm64ec(resolved, container)
        var ok = true
        var acted = false

        // ---- ① drive_c / directx 归档 ----
        for (base in TAR_ARCHIVES) {
            val archive = ARCHIVE_EXTS.map { File(prefix, "$base$it") }
                .firstOrNull { it.isFile } ?: continue
            if (base == ARM64EC_SKIP_ARCHIVE && arm64ec) {
                val marked = File(prefix, archive.name + ARM64EC_SKIP_SUFFIX)
                if (runCatching { archive.renameTo(marked) }.getOrDefault(false)) {
                    log("arm64ec 形态：跳过 ${archive.name}（x86 预置件，解压会破坏 arm64ec 前缀加载序）→ 已标记 $ARM64EC_SKIP_SUFFIX 不再重复判定")
                } else {
                    log("arm64ec 形态：跳过 ${archive.name}（x86 预置件）")
                }
                acted = true
                continue
            }
            // drive_c / directx 归档均解压到 drive_c/（生态包惯例：条目为
            // drive_c 根相对路径，如 windows/…、users/…）
            val dest = File(prefix, "drive_c")
            acted = true
            if (extractTarInto(archive, dest, log)) {
                runCatching { archive.delete() }
            } else {
                ok = false
            }
        }

        // ---- ② 注册表 hive 单文件 xz ----
        for (name in HIVE_XZ) {
            val src = File(prefix, name)
            if (!src.isFile) continue
            acted = true
            val outName = name.removeSuffix(".xz")
            if (decompressXzTo(src, File(prefix, outName), log)) {
                runCatching { src.delete() }
                log("注册表 $outName 已由 $name 解压就位（模板包携带 hive）")
            } else {
                ok = false
            }
        }

        if (!acted) return true
        log(
            "前缀打包资产自解完成（${if (arm64ec) "arm64ec 形态：drive_c.xz 已解压，directx.xz 按规则跳过" else "drive_c/directx xz 与注册表 hive 全量解压"}）"
        )
        return ok
    }

    /** 归档解压到目标目录（魔数嗅探；失败保留源文件待下次重试）。 */
    private fun extractTarInto(archive: File, dest: File, log: (String) -> Unit): Boolean {
        return runCatching {
            val type = PrefixTemplateStore.sniffType(archive)
            if (type == null) {
                log("⚠ ${archive.name} 魔数无法识别，跳过（保留文件）")
                return false
            }
            dest.mkdirs()
            val ok = TarCompressorUtils.extract(type, archive, dest)
            if (ok) {
                log("已解压 ${archive.name} → ${dest.absolutePath}")
            } else {
                log("⚠ ${archive.name} 解压失败（保留文件，下次启动重试）")
            }
            ok
        }.getOrDefault(false)
    }

    /** 单文件 xz 解压（system.reg.xz → system.reg；失败保留源文件）。 */
    private fun decompressXzTo(src: File, dest: File, log: (String) -> Unit): Boolean {
        return runCatching {
            BufferedInputStream(FileInputStream(src), 1 shl 16).use { input ->
                XZCompressorInputStream(input).use { xz ->
                    val tmp = File(dest.parentFile, "${dest.name}.linbox-tmp")
                    BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { output ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = xz.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                        }
                    }
                    if (dest.isFile && !dest.delete()) {
                        log("⚠ 无法覆盖 ${dest.name}（被占用？）—— 保留原文件，${src.name} 留待下次")
                        runCatching { tmp.delete() }
                        return false
                    }
                    if (!tmp.renameTo(dest)) {
                        log("⚠ ${dest.name} 落盘失败（保留 ${src.name}，下次启动重试）")
                        runCatching { tmp.delete() }
                        return false
                    }
                }
            }
            true
        }.getOrElse {
            log("⚠ ${src.name} 解压异常：${it.message}（保留文件，下次启动重试）")
            false
        }
    }
}
