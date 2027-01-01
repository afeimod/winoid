package com.linbox.apps.containers.prefix

import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launcher.WineRuntime
import java.io.File
import java.io.FileInputStream

/**
 * wine 层 PE DLL 铺设（v8 重制，Bannerlator copyLayerDlls 语义移植）。
 *
 * wine 的 PE 侧 DLL（lib/wine/&lt;arch&gt;-windows/）默认**不进前缀** ——
 * wineboot 只建 hive 与目录树，system32/syswow64 里的 DLL 靠加载器从
 * wine 目录现取。问题：DXVK/游戏安装器/组件安装器都假设 system32 里有
 * 实体 DLL（setupapi 的 fake-DLL 安装同款假设）。本对象把 wine 层 PE 文件
 * **复制**（非软链）进前缀：
 *  - arm64ec 形态：aarch64-windows → drive_c/windows/system32；
 *  - 其余形态：x86_64-windows → system32；
 *  - 恒定：i386-windows → syswow64；
 *  - 跳过 tabtip.exe（LinBox 会话级压制 + 预置自启动根除）与 icu.dll
 *    （wine 运行时自管，实体副本反而遮蔽）；
 *  - arm64ec 的 aarch64-windows/iexplore.exe 缺 i386 兼容位时回退取
 *    i386-windows 版（Bannerlator 同款特例）。
 *
 * 两种模式（Bannerlator 语义）：
 *  - [syncAtCreation]：目标已存在 → 不动（创建规则 —— 用户的原生覆盖
 *    /DXVK/组件 DLL 永不被碰）；
 *  - [refreshLayer]：目标已存在但仍是 wine 内置桩（DOS stub 带
 *    "Wine builtin DLL" 标记）→ 覆盖（wine 槽位升级的就地刷新规则 ——
 *    原生替换永不覆盖）。
 *
 * 幂等指纹：linboxmeta/.linbox-layerdll-&lt;fingerprint&gt; 存在即跳过
 * （wine 槽位/版本不变时零 IO）。
 */
object LayerDllSync {

    /** wine 内置桩 DOS stub 标记串（winebuild 产物）。 */
    private const val BUILTIN_MARK_PREFIX_LEN = 256

    /** 指纹标记文件（前缀 linboxmeta/ 内）。 */
    private fun marker(container: ContainerData, fingerprint: String): File =
        File(File(container.prefixPath, "linboxmeta"), ".linbox-layerdll-$fingerprint")

    /**
     * 创建时铺设（跳过已存在）。前缀刚从模板解压 / wineboot 刚建完后调用。
     *
     * @return 写入文件数（0 = 指纹命中或无源可铺）。
     */
    fun syncAtCreation(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        log: (String) -> Unit = {}
    ): Int {
        val fp = PrefixTemplateStore.fingerprint(resolved)
        if (marker(container, fp).isFile) {
            return 0
        }
        val written = doSync(resolved, container, overwriteBuiltins = false, log = log)
        runCatching {
            marker(container, fp).parentFile?.mkdirs()
            marker(container, fp).writeText("written=$written\n")
        }
        return written
    }

    /**
     * wine 槽位变更后就地刷新（仅覆盖仍是内置桩的目标）。
     *
     * @return 写入文件数。
     */
    fun refreshLayer(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        log: (String) -> Unit = {}
    ): Int {
        val fp = PrefixTemplateStore.fingerprint(resolved)
        if (marker(container, fp).isFile) return 0
        val written = doSync(resolved, container, overwriteBuiltins = true, log = log)
        runCatching {
            marker(container, fp).parentFile?.mkdirs()
            marker(container, fp).writeText("written=$written\nrefresh=1\n")
        }
        return written
    }

    /** 执行铺设（架构分流 + 两模式规则）。 */
    private fun doSync(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        overwriteBuiltins: Boolean,
        log: (String) -> Unit
    ): Int {
        val wineDir = resolved.wineDir
        val arm64ec = resolved.arch == WineRuntime.Arch.AARCH64
        val systemSrc = if (arm64ec) "aarch64-windows" else "x86_64-windows"
        var written = copyLayerDlls(
            wineDir, arm64ec, systemSrc, "system32", container, overwriteBuiltins
        )
        written += copyLayerDlls(
            wineDir, arm64ec, "i386-windows", "syswow64", container, overwriteBuiltins
        )
        if (written > 0) {
            log(
                "wine 层 PE DLL 铺设：$written 个文件 → " +
                    "drive_c/windows/{system32(${if (arm64ec) "aarch64" else "x86_64"}),syswow64(i386)}" +
                    "（${if (overwriteBuiltins) "槽位刷新：仅覆盖内置桩，原生替换不动" else "创建规则：已存在文件不动"}）"
            )
        }
        return written
    }

    /**
     * 复制一个架构目录的 PE 文件到前缀 windows/<dstName>/。
     *
     * @return 写入文件数。
     */
    private fun copyLayerDlls(
        layerDir: File,
        arm64ec: Boolean,
        srcName: String,
        dstName: String,
        container: ContainerData,
        overwriteBuiltins: Boolean
    ): Int {
        val srcDir = File(layerDir, "lib/wine/$srcName")
        val srcfiles = srcDir.listFiles { f -> f.isFile } ?: return 0
        var written = 0
        for (file in srcfiles) {
            var src = file
            val dllName = file.name
            // arm64ec 的 iexplore.exe 无 64 位构建 → 取 i386 版
            if (dllName == "iexplore.exe" && arm64ec && srcName == "aarch64-windows") {
                src = File(layerDir, "lib/wine/i386-windows/iexplore.exe")
                if (!src.isFile) continue
            }
            if (dllName == "tabtip.exe" || dllName == "icu.dll") continue
            val dstFile = File(
                File(container.prefixPath, "drive_c/windows"), "$dstName/$dllName"
            )
            if (dstFile.exists()) {
                if (!overwriteBuiltins || !isWineBuiltinPe(dstFile)) continue
            }
            runCatching {
                dstFile.parentFile?.mkdirs()
                if (src.copyTo(dstFile, overwrite = true).isFile) written++
            }
        }
        return written
    }

    /**
     * 文件是否为 wine 内置桩 PE（DOS stub 后 256 字节内带 "Wine builtin
     * DLL" / "Wine placeholder DLL" 标记 —— setupapi fake-DLL 安装的同一
     * 判据）。原生替换（DXVK / wowbox64 / 游戏安装的 DLL）无此标记。
     */
    fun isWineBuiltinPe(file: File): Boolean {
        val head = ByteArray(BUILTIN_MARK_PREFIX_LEN)
        val n: Int
        try {
            FileInputStream(file).use { ins -> n = ins.read(head) }
        } catch (_: Exception) {
            return false
        }
        if (n < 64 || head[0] != 'M'.code.toByte() || head[1] != 'Z'.code.toByte()) return false
        val stub = String(head, 0, n, Charsets.ISO_8859_1)
        return stub.contains("Wine builtin DLL") || stub.contains("Wine placeholder DLL")
    }
}
