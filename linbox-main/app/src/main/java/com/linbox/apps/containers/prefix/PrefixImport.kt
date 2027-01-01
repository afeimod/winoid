package com.linbox.apps.containers.prefix

import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.NativeShellExecutor
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * wine regedit 直导通道（v8 重制，原 WineRegistry.regeditDirectImport 迁移）。
 *
 * 主通道（RegFileRegistry 安卓原生解析 → JsonRegistry 直写）失败时的回退：
 * 逐文件调用 wine 的注册表编辑器静默导入。挂死防线：导入前先收尾
 * wineserver（旧链路"卡几分钟没成"的握手挂死根除）+ 90s 限时兜底。
 */
object PrefixImport {

    /**
     * .reg 规范化（以副本导入，/opt 源文件不改）：
     * UTF-16LE/UTF-8 BOM → UTF-8；CRLF → LF；AppDefaults\DllOverrides 段
     * 剥除；缺头行补 "WINE REGISTRY Version 2"（wine 风格双反斜杠）或
     * "Windows Registry Editor Version 5.00"。
     *
     * @return 规范化副本（无需规范化 → null，调用方用原文件）。
     */
    fun normalizeRegForBionic(src: File, workDir: File, log: (String) -> Unit): File? {
        return runCatching {
            val raw = src.readBytes()
            if (raw.isEmpty()) return null
            val actions = mutableListOf<String>()
            val body: String = when {
                raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() -> {
                    actions.add("UTF-16LE→UTF-8")
                    String(raw, 2, raw.size - 2, Charsets.UTF_16LE)
                }
                raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte() -> {
                    actions.add("剥离 UTF-8 BOM")
                    String(raw, 3, raw.size - 3, Charsets.UTF_8)
                }
                else -> String(raw, Charsets.UTF_8)
            }
            val unified = body.replace("\r\n", "\n").replace('\r', '\n')
            if (unified != body) actions.add("CRLF→LF")
            val text = PrefixMaintainer.stripAppDefaultsDllOverrides(unified)?.let { (stripped, sections) ->
                actions.add("剥除 AppDefaults\\DllOverrides $sections 段")
                stripped
            } ?: unified
            val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val hasHeader = firstLine.startsWith("WINE REGISTRY") ||
                firstLine.equals("REGEDIT4", ignoreCase = true) ||
                firstLine.startsWith("Windows Registry Editor")
            val finalText = if (hasHeader) text else {
                val firstKey = text.lineSequence()
                    .firstOrNull { it.trim().startsWith("[") }?.trim().orEmpty()
                val wineStyle = firstKey.contains("\\\\")
                actions.add(
                    if (wineStyle) "补 WINE REGISTRY Version 2 头行"
                    else "补 Windows Registry Editor Version 5.00 头行"
                )
                (if (wineStyle) "WINE REGISTRY Version 2\n\n" else "Windows Registry Editor Version 5.00\n\n") + text
            }
            if (actions.isEmpty()) return null
            workDir.mkdirs()
            val out = File(workDir, src.name)
            out.writeText(finalText)
            log("→ 规范化: ${src.name}（${actions.joinToString("、")}）—— 以副本导入，/opt 源文件未改")
            out
        }.getOrNull()
    }

    /**
     * wine regedit /S 静默导入（先收尾 wineserver；90s 限时）。
     *
     * @return true 导入成功。
     */
    fun regeditDirectImport(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        reg: File,
        workDir: File,
        log: (String) -> Unit
    ): Boolean {
        log("regedit 直导: ${reg.name}（先收尾 wineserver，再 wine regedit /S 静默导入）")
        runCatching {
            if (WineServerUtils.isServerRunning(container.prefixPath)) {
                WineServerUtils.stop(resolved, container, env)
            }
        }.onFailure { log("⚠ wineserver 收尾失败（${it.message}；继续尝试导入）") }
        val normalized = runCatching { normalizeRegForBionic(reg, workDir, log) }.getOrNull() ?: reg
        return try {
            val executor = NativeShellExecutor.create()
                .setCommand(
                    *WineRuntime.wineCommand(resolved).toTypedArray(),
                    "regedit", "/S", normalized.absolutePath
                )
                .putEnv(env)
                .putEnv("WINEPREFIX", container.prefixPath)
                .putEnv("WINEDEBUG", "-all")
                .setWorkingDir(EnvSupport.RUNTIME_DIR)
                .exec()
            val finished = runCatching { executor.waitFor(90, TimeUnit.SECONDS) }
                .getOrDefault(false)
            if (!finished) {
                runCatching { executor.stopAndWait(true, 10, TimeUnit.SECONDS) }
                log("警告: regedit 直导 ${reg.name} 超时（90s），已终止（下次重建容器重试）")
                false
            } else {
                val code = runCatching { executor.exitValue() }.getOrDefault(-1)
                runCatching {
                    if (WineServerUtils.isServerRunning(container.prefixPath)) {
                        WineServerUtils.stop(resolved, container, env)
                    }
                }
                if (code == 0) {
                    log("regedit 直导: ${reg.name} ✓（wine 注册表编辑器静默导入成功）")
                    true
                } else {
                    log("警告: regedit 直导 ${reg.name} 退出码 $code（下次重建容器重试）")
                    false
                }
            }
        } catch (e: Exception) {
            log("警告: regedit 直导 ${reg.name} 异常: ${e.message}（下次重建容器重试）")
            false
        }
    }
}
