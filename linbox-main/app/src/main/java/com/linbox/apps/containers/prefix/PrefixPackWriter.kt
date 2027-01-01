package com.linbox.apps.containers.prefix

import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launcher.WineRuntime
import java.io.File
import org.json.JSONObject

/**
 * 前缀模板打包器（v8 重制核心件）：把一台设备上成功构建的前缀快照成
 * **设备黄金模板**（tar.zst），同 wine 指纹的后续容器全部秒级实例化，
 * wineboot 全量构建在本机每个 wine 版本最多发生一次。
 *
 * 打包规则（对齐 Bannerlator prefixPack 语义 + LinBox 自身幂等标记体系）：
 *  - 排除 .wineserver/（运行时套接字）、linboxmeta/（per-container 幂等
 *    标记：DXVK/函数库/opt-prefix/modeset/现代化外观 —— 新容器应重跑）、
 *    .linbox-regtmp/、system32 与 syswow64（wine 层 PE 副本 —— 实例化时
 *    [LayerDllSync] 从 wine 目录现铺，模板保持精简）；
 *  - 保留三个注册表 hive、dosdevices 符号链接（tar 以 LF_SYMLINK 条目
 *    保真）、drive_c 其余全部（字体/Program Files/用户布局）与
 *    .update-timestamp（wineboot 构建时写入 —— 与 wine.inf mtime 一致，
 *    实例化后的容器**零 wineboot**）；
 *  - 附 .prefix-pack-manifest.json 清单（format/wineSlot/wineInfMtime/
 *    arch/mode=full/entries）。
 *
 * CI 侧等价物见 tools/prefix-pack/make_prefix_pack.py（build-prefix-pack
 * 工作流），设备黄金模板是它在设备上的自举镜像。
 */
object PrefixPackWriter {

    /** 模板内排除的顶层条目（前缀根相对名）。 */
    private val EXCLUDE_TOP = setOf(
        ".wineserver", "linboxmeta", ".linbox-regtmp", "system.reg.lock",
        ".linbox-staged-apk-pack.tar.zst", PrefixTemplateStore.MANIFEST_NAME
    )

    /** 打包时排除的 drive_c 子树（wine 层 PE 副本，实例化时 LayerDllSync 重铺）。 */
    private val EXCLUDE_DRIVE_C = setOf("system32", "syswow64")

    /** 压缩级别（zstd；一次性成本换模板体积）。 */
    private const val ZSTD_LEVEL = 10

    /**
     * 快照黄金模板（已存在同指纹模板时跳过，force=true 覆盖）。
     *
     * @return true 快照成功（或已存在）。
     */
    fun snapshotGolden(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        log: (String) -> Unit,
        force: Boolean = false
    ): Boolean {
        return runCatching {
            val prefix = File(container.prefixPath)
            if (!File(prefix, "system.reg").isFile || !File(prefix, "user.reg").isFile) {
                log("黄金模板快照跳过：前缀未完整（system.reg/user.reg 需双落盘）")
                return false
            }
            val pack = PrefixTemplateStore.goldenPack(resolved)
            val dir = pack.parentFile
            if (pack.isFile && !force) {
                log("黄金模板已存在（${pack.absolutePath}）—— 免重建")
                return true
            }
            val t0 = System.currentTimeMillis()

            // ① 清单临时写入前缀根（打包后删除）
            val inf = PrefixTemplateStore.wineInf(resolved)
            val manifest = JSONObject()
                .put("format", 1)
                .put("wineSlot", resolved.wineDir.name)
                .put("wineInfMtime", if (inf.isFile) inf.lastModified() / 1000L else 0L)
                .put("arch", resolved.arch.id)
                .put("mode", "full")
                .put("createdAt", System.currentTimeMillis())
                .put("appVersion", appVersionLine())
                .put("source", "device-golden")
            val manifestFile = File(prefix, PrefixTemplateStore.MANIFEST_NAME)
            runCatching { manifestFile.writeText(manifest.toString(2)) }

            // ② 打包（自有通道：commons-compress 流式 + 顶层/drive_c 二级过滤规则）
            dir.mkdirs()
            val ok = packWithFilter(prefix, pack, log)
            runCatching { manifestFile.delete() }
            if (!ok) {
                runCatching { pack.delete() }
                log("⚠ 黄金模板打包失败（见上；不影响本容器）")
                return false
            }
            val sizeMb = pack.length() / 1024 / 1024
            log(
                "黄金模板已快照：${pack.absolutePath}（${sizeMb}MB，" +
                    "${System.currentTimeMillis() - t0}ms）—— 同 wine 指纹的下一个容器起免 wineboot 秒开"
            )
            true
        }.getOrElse {
            log("⚠ 黄金模板快照异常：${it.message}")
            false
        }
    }

    /**
     * 自有打包通道：tar（GNU long file）+ zstd 流，前缀根相对条目，
     * 顶层与 drive_c 二级排除规则，符号链接以 LF_SYMLINK 条目保真。
     */
    private fun packWithFilter(prefix: File, pack: File, log: (String) -> Unit): Boolean {
        return try {
            val counted = intArrayOf(0)
            java.io.BufferedOutputStream(pack.outputStream(), 1 shl 16).use { bos ->
                val zos = org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream(
                    bos, ZSTD_LEVEL
                )
                val tar = org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(zos).apply {
                    setLongFileMode(org.apache.commons.compress.archivers.tar.TarArchiveOutputStream.LONGFILE_GNU)
                }
                fun addFile(f: File, entryName: String) {
                    try {
                        val entry = tar.createArchiveEntry(f, entryName)
                        tar.putArchiveEntry(entry)
                        java.io.BufferedInputStream(java.io.FileInputStream(f), 1 shl 16).use { ins ->
                            ins.copyTo(tar)
                        }
                        tar.closeArchiveEntry()
                        counted[0]++
                    } catch (e: Exception) {
                        log("⚠ 模板跳过文件 $entryName：${e.message}")
                    }
                }
                fun addLink(f: File, entryName: String) {
                    try {
                        val entry = org.apache.commons.compress.archivers.tar.TarArchiveEntry(
                            entryName, org.apache.commons.compress.archivers.tar.TarConstants.LF_SYMLINK
                        )
                        entry.linkName = android.system.Os.readlink(f.absolutePath)
                        tar.putArchiveEntry(entry)
                        tar.closeArchiveEntry()
                    } catch (_: Exception) {
                    }
                }
                fun walk(dir: File, basePath: String, exclude: Set<String>) {
                    val files = dir.listFiles() ?: return
                    for (f in files) {
                        if (f.name in exclude) continue
                        val entryName = basePath + f.name
                        if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                            addLink(f, entryName)
                        } else if (f.isDirectory) {
                            try {
                                val entry = tar.createArchiveEntry(f, "$entryName/")
                                tar.putArchiveEntry(entry)
                                tar.closeArchiveEntry()
                            } catch (_: Exception) {
                            }
                            walk(f, "$entryName/", emptySet())
                        } else {
                            addFile(f, entryName)
                        }
                    }
                }
                // 前缀根：顶层过滤 + drive_c 二级过滤
                for (f in prefix.listFiles().orEmpty()) {
                    if (f.name in EXCLUDE_TOP) continue
                    if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                        addLink(f, f.name)
                    } else if (f.isDirectory) {
                        try {
                            val entry = tar.createArchiveEntry(f, "${f.name}/")
                            tar.putArchiveEntry(entry)
                            tar.closeArchiveEntry()
                        } catch (_: Exception) {
                        }
                        walk(f, "${f.name}/", if (f.name == "drive_c") EXCLUDE_DRIVE_C else emptySet())
                    } else {
                        addFile(f, f.name)
                    }
                }
                tar.finish()
            }
            log("模板打包完成（${counted[0]} 个文件条目）")
            true
        } catch (e: Exception) {
            log("⚠ 模板打包异常：${e.message}")
            false
        }
    }

    private fun appVersionLine(): String = try {
        val ctx = com.linbox.LinBoxApp.get()
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${ctx.packageName} ${pi.versionName ?: "?"}"
    } catch (_: Exception) {
        "?"
    }
}
