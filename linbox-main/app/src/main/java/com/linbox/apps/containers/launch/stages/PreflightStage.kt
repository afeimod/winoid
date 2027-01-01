package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launcher.ApkConfStore
import com.linbox.apps.containers.launcher.WinePatchDetector
import com.linbox.apps.containers.launcher.WineRuntime
import java.io.File

/**
 * 预检阶段：conf 统一源就位 → wine 运行时解析（含 loader 布局自愈与
 * 探测补丁改写）→ wine 包补丁状态检测（noexec 回退 / 中文 locale 缺失
 * 的可照做重装指引）→ home 乱码文件隔离。
 */
object PreflightStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "preflight"

    override fun run(ctx: PipelineContext): StageOutcome {
        // conf 统一源就位（assets 种子 + 生态一次性导入）—— App 内部
        // linbox-conf/ 成为权威源，后续 opt-conf 层合并读
        ApkConfStore.ensure(ctx.appContext)

        // wine 运行时解析（目录 / ELF 形态 / 后端；内联布局自愈 + 探测补丁）
        val resolved = try {
            WineRuntime.resolve(ctx.container)
        } catch (e: IllegalStateException) {
            return StageOutcome.Abort(e.message ?: "wine 运行时解析失败")
        }
        ctx.resolved = resolved
        ctx.stamp(
            "wine=${resolved.wineDir.name} 形态=${resolved.arch.id} " +
                "后端=${resolved.backend.id}"
        )

        // wine 包补丁状态检测（结果按槽位 mtime 缓存）：
        //  - arm64ec/hangover 原生执行 + 缺 noexec 回退 → 外部存储 media 报错
        //  - 缺 locale 补丁 + 容器语言为中日韩 → 界面恒英文、ACP=1252
        val patchState = WinePatchDetector.stateOf(resolved.wineDir)
        val nativeExecBackend = resolved.backend == com.linbox.apps.containers.ContainerBackend.ARM64EC ||
            resolved.backend == com.linbox.apps.containers.ContainerBackend.HANGOVER
        if (nativeExecBackend && !patchState.noexecFallback) {
            ctx.stamp("⚠ wine 包缺 noexec 回退补丁（对 arm64ec 原生执行是硬伤）")
            WinePatchDetector.noexecGuidanceLines(resolved.wineDir).forEach { ctx.stamp(it) }
        } else if (patchState.noexecFallback) {
            ctx.stamp("wine 包包含 noexec 回退补丁（LinBox-noexec-fallback ✓，外部存储零拷贝直读可用）")
        }
        val effectiveLang = (ctx.env["LANG"] ?: "").trim().lowercase()
        if (!patchState.localeLcAll &&
            (effectiveLang.startsWith("zh") || effectiveLang.startsWith("ja") || effectiveLang.startsWith("ko"))
        ) {
            ctx.stamp("⚠ wine 包缺中文 locale 补丁（LC_ALL 直读未编入）")
            WinePatchDetector.localeGuidanceLines(resolved.wineDir).forEach { ctx.stamp(it) }
        } else if (patchState.localeLcAll) {
            ctx.stamp("wine 包包含 locale 补丁（LinBox-locale-lc-all ✓，LC_ALL 直接决定 wine 语言/代码页）")
        }

        // home 顶层乱码文件隔离（历史会话 CWD=home 时崩溃转储落盘；
        // 存量乱码文件移入 .linbox/quarantine 供人工甄别，不自动删除）
        quarantineHomeGarbageFiles { ctx.stamp(it) }

        return StageOutcome.Continue
    }

    private fun quarantineHomeGarbageFiles(log: (String) -> Unit) {
        val home = com.linbox.apps.containers.launch.env.EnvSupport.HOME_DIR
        val quarantine = File(home, ".linbox/quarantine")
        runCatching {
            val suspectBlocks = setOf(
                Character.UnicodeBlock.BENGALI, Character.UnicodeBlock.TAMIL,
                Character.UnicodeBlock.TELUGU, Character.UnicodeBlock.KANNADA,
                Character.UnicodeBlock.MALAYALAM, Character.UnicodeBlock.GUJARATI,
                Character.UnicodeBlock.GURMUKHI, Character.UnicodeBlock.SINHALA,
                Character.UnicodeBlock.MYANMAR, Character.UnicodeBlock.KHMER,
                Character.UnicodeBlock.LAO, Character.UnicodeBlock.THAANA,
                Character.UnicodeBlock.TIBETAN, Character.UnicodeBlock.MONGOLIAN,
                Character.UnicodeBlock.ETHIOPIC, Character.UnicodeBlock.CHEROKEE,
                Character.UnicodeBlock.OGHAM, Character.UnicodeBlock.RUNIC,
                Character.UnicodeBlock.YI_SYLLABLES,
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
            )
            var moved = 0
            home.listFiles { f -> f.isFile }?.forEach { f ->
                val name = f.name
                val suspicious = name.contains('\uFFFD') || name.length > 96 || name.any {
                    val b = Character.UnicodeBlock.of(it)
                    b != null && b in suspectBlocks
                }
                if (suspicious) {
                    quarantine.mkdirs()
                    val stamp = System.currentTimeMillis()
                    val safe = name.take(48).replace(Regex("[\\x00-\\x1f]"), "?")
                    if (f.renameTo(File(quarantine, "$stamp-$safe"))) moved++
                }
            }
            if (moved > 0) log("home 清理: $moved 个乱码文件移入 home/.linbox/quarantine（可人工甄别后删除）")
        }
    }
}
