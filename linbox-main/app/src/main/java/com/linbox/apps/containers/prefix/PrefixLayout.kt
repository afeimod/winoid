package com.linbox.apps.containers.prefix

import android.system.Os
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.ContainerManager
import java.io.File
import java.nio.file.Files

/**
 * 前缀布局（v8 重制）：dosdevices 盘符矩阵 + 目录骨架。
 *
 * 盘符语义（用户红线保留）：
 *  - z: → **内部 rootfs**（绝不直链宿主根 —— 任何一次沿链接的误删都不可
 *    接受；wine 需要的 HOME / /opt / /usr 本来就在 rootfs 内，外部存储
 *    统一走 d:/e: 直读盘）；
 *  - c: → ../drive_c（wine 默认布局）；
 *  - d: → /storage/emulated/0/Download、e: → /storage/emulated/0/exagear
 *    （存在才建，不留死链，不覆盖用户已有映射）；
 *  - x: → 前缀内 drive_x（前缀资源盘惯例）。
 * rootfs 根下补 storage → /storage、sdcard → /storage/emulated/0 两条
 * 入口（Z:\storage\emulated\0\… 与 Android 原生路径逐段一致）。
 */
object PrefixLayout {

    /** dosdevices 盘符目录。 */
    fun dosdevices(container: ContainerData): File =
        File(container.prefixPath, "dosdevices")

    /**
     * 确保前缀的 dosdevices 盘符映射完整（幂等：仅缺失/指向错误时补建
     * 或重指；前缀尚未初始化时跳过）。
     */
    fun ensureDosdevices(container: ContainerData, log: (String) -> Unit = {}) {
        runCatching {
            val prefix = File(container.prefixPath)
            val dd = File(prefix, "dosdevices")
            if (!dd.isDirectory) return

            val z = File(dd, "z:")
            // z: → 内部 rootfs（绝不直链 /storage/emulated/0）
            val zTarget = ContainerManager.ROOTFS_ROOT
            val zCur = runCatching { Os.readlink(z.absolutePath) }.getOrNull()
            when {
                zCur == zTarget -> Unit   // 已直链内部 rootfs
                zCur != null -> runCatching {   // 旧链接（含 wineboot 默认的 z:→/）：重指
                    z.delete()
                    Os.symlink(zTarget, z.absolutePath)
                    log("已重指 dosdevices z: → 内部 rootfs（旧: $zCur —— 外部存储只经 d:/e: 直读盘触达，杜绝删容器误伤 /storage）")
                }.onFailure { log("警告: z: 盘重指失败（${it.message}）") }
                !z.exists() -> runCatching {
                    Os.symlink(zTarget, z.absolutePath)
                    log("已补 dosdevices z: → 内部 rootfs（HOME、/opt 等 rootfs 路径经 Z: 可达；外部存储走 d:/e: 直读盘）")
                }.onFailure { log("警告: z: 盘补建失败（${it.message}）") }
                else -> log("提示: dosdevices z: 为用户自建目录/文件，保持不动")
            }

            val c = File(dd, "c:")
            if (!c.exists()) {
                val driveC = File(prefix, "drive_c")
                driveC.mkdirs()
                try {
                    Os.symlink("../drive_c", c.absolutePath)
                    log("已补 dosdevices c: → ../drive_c")
                } catch (e: Exception) {
                    log("警告: c: 盘补建失败（${e.message}）")
                }
            }

            // d:/e: 外部存储直读盘（仅目标目录存在且盘符缺失时补建）
            listOf(
                "d:" to "/storage/emulated/0/Download",
                "e:" to "/storage/emulated/0/exagear"
            ).forEach { (drive, targetPath) ->
                val target = File(targetPath)
                val link = File(dd, drive)
                if (!link.exists() && target.isDirectory) {
                    try {
                        Os.symlink(targetPath, link.absolutePath)
                        log("已补 dosdevices $drive → $targetPath（盘符矩阵惯例）")
                    } catch (e: Exception) {
                        log("警告: $drive 盘补建失败（${e.message}）")
                    }
                }
            }

            // x: 盘 → 前缀内 drive_x
            runCatching {
                val driveX = File(prefix, "drive_x")
                if (!driveX.isDirectory) driveX.mkdirs()
                val link = File(dd, "x:")
                if (!link.exists()) {
                    Os.symlink(driveX.absolutePath, link.absolutePath)
                    log("已补 dosdevices x: → $driveX（前缀资源盘惯例）")
                }
            }.onFailure { log("警告: x: 盘补建失败（${it.message}）") }

            // Z: 盘（内部 rootfs）补齐外部存储访问入口
            ensureRootfsStorageEntries(log)
        }
    }

    /**
     * rootfs 根下 storage → /storage、sdcard → /storage/emulated/0 两条
     * 符号链接入口（Z:\storage\emulated\0\… 与 Android 原生路径一致）。
     */
    fun ensureRootfsStorageEntries(log: (String) -> Unit) {
        runCatching {
            val root = File(ContainerManager.ROOTFS_ROOT)
            if (!root.isDirectory) return
            listOf(
                "storage" to "/storage",
                "sdcard" to "/storage/emulated/0"
            ).forEach { (name, target) ->
                val link = File(root, name)
                val isLink = Files.isSymbolicLink(link.toPath())
                val cur = if (isLink) {
                    runCatching { Os.readlink(link.absolutePath) }.getOrNull()
                } else null
                when {
                    cur == target -> Unit
                    isLink -> runCatching {
                        Files.deleteIfExists(link.toPath())
                        Os.symlink(target, link.absolutePath)
                        log("已重指 rootfs/$name → $target（Z:\\$name 外部存储访问入口）")
                    }.onFailure { log("警告: rootfs/$name 重指失败（${it.message}）") }
                    !link.exists() -> runCatching {
                        Os.symlink(target, link.absolutePath)
                        log("已补 rootfs/$name → $target（Z:\\$name 外部存储访问入口）")
                    }.onFailure { log("警告: rootfs/$name 补建失败（${it.message}）") }
                    else -> log("提示: rootfs/$name 已存在且非链接（用户数据），保持不动")
                }
            }
        }
    }

    /**
     * 前缀目录骨架（骨架级模板 / wineboot 意外中断后的兜底）：
     * 注册表 hive 占位目录 + drive_c/windows 标准树。
     */
    fun ensureSkeletonDirs(container: ContainerData): Boolean = runCatching {
        val prefix = File(container.prefixPath)
        val dirs = listOf(
            "drive_c/windows/system32",
            "drive_c/windows/syswow64",
            "drive_c/windows/Fonts",
            "drive_c/windows/inf",
            "drive_c/windows/help",
            "drive_c/windows/temp",
            "drive_c/windows/syswow64/windows",
            "drive_c/Program Files",
            "drive_c/Program Files (x86)",
            "drive_c/ProgramData",
            "drive_c/users/Public/Desktop",
            "drive_c/users/Public/Start Menu",
            "drive_c/tmp",
            "dosdevices",
            "linboxmeta"
        )
        for (d in dirs) File(prefix, d).mkdirs()
        true
    }.getOrDefault(false)

    /**
     * 前缀就绪判据：system.reg + user.reg 双 hive 落盘（旧版只看
     * system.reg；user.reg 同步落盘才是 wineboot 完整走完的信号）。
     * 兼容旧前缀：system.reg 在即视为就绪（user.reg 缺失时
     * PrefixMaintainer 的增量更新会补齐）。
     */
    fun isPrefixReady(container: ContainerData): Boolean =
        File(container.prefixPath, "system.reg").isFile

    /** 完整就绪（双 hive）。 */
    fun isPrefixComplete(container: ContainerData): Boolean =
        File(container.prefixPath, "system.reg").isFile &&
            File(container.prefixPath, "user.reg").isFile
}
