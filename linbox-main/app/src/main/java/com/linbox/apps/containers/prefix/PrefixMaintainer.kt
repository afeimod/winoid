package com.linbox.apps.containers.prefix

import android.content.Context
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.JsonRegistry
import com.linbox.apps.containers.launcher.NativeShellExecutor
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * 前缀维护器（v8 重制核心件，Bannerlator updatePrefixBeforeSession 模型）。
 *
 * 两个职责：
 *
 * 1. **增量更新（.update-timestamp 驱动）** —— 与 wineboot 的
 *    update_timestamp() 同一套判定：前缀内 .update-timestamp 记录的是
 *    wine.inf 的 mtime（秒）；wine 槽位升级/重装后 mtime 不再一致 → 跑
 *    一次**有界** `wineboot -u`（180s，WINEDLLOVERRIDES 追加 mscoree=d
 *    抑制 Mono 下载弹窗），随后等 wineserver 自行退出刷注册表（30s，
 *    仅最后手段强杀）。戳一致的启动**零 wineboot** —— 这是模板化前缀
 *    "秒开"的关键。戳值 "disable" 可整体退出（上游语义）。
 *
 * 2. **注册表卫生** —— wine.inf 源头剥除 AppDefaults 游戏 hack（proton
 *    树 31 条，wineboot -u 不再重导入）+ 前缀存量 AppDefaults 段剥除
 *    （管理器 per-exe 账本白名单保护）+ tabtip 深度净化 + 全局
 *    DllOverrides / 音频驱动键兜底。
 */
object PrefixMaintainer {

    private val STAMP_NAME = ".update-timestamp"

    /** 增量 wineboot 的有界超时（秒）。 */
    internal const val UPDATE_TIMEOUT_SEC = 180L

    /** wineserver 自行退出（刷注册表落盘）的等待上限（毫秒）。 */
    private const val SERVER_FLUSH_WAIT_MS = 30_000L

    // ------------------------------------------------------------------
    // .update-timestamp 戳管理（wineboot update_timestamp 同语义）
    // ------------------------------------------------------------------

    private fun stampFile(container: ContainerData): File =
        File(container.prefixPath, STAMP_NAME)

    /** 读戳：前导数字（无 → -1）；"disable" 前缀 → [STAMP_DISABLED]。 */
    internal const val STAMP_DISABLED = -2L

    fun readStamp(container: ContainerData): Long {
        val f = stampFile(container)
        if (!f.isFile) return -1L
        val current = runCatching { f.readText() }.getOrNull()?.trim() ?: return -1L
        if (current.startsWith("disable")) return STAMP_DISABLED
        var i = 0
        while (i < current.length && Character.isDigit(current[i])) i++
        if (i == 0) return -1L
        return runCatching { current.substring(0, i).toLong() }.getOrDefault(-1L)
    }

    /** 写戳（wine.inf mtime，秒）。 */
    fun writeStamp(container: ContainerData, resolved: WineRuntime.Resolved): Boolean =
        runCatching {
            val inf = PrefixTemplateStore.wineInf(resolved)
            val mtime = if (inf.isFile) inf.lastModified() / 1000L else 0L
            stampFile(container).writeText(mtime.toString())
            true
        }.getOrDefault(false)

    /** wine.inf mtime（秒）。 */
    fun wineInfStamp(resolved: WineRuntime.Resolved): Long {
        val inf = PrefixTemplateStore.wineInf(resolved)
        return if (inf.isFile) inf.lastModified() / 1000L else -1L
    }

    // ------------------------------------------------------------------
    // 增量更新
    // ------------------------------------------------------------------

    /** 增量更新结果。 */
    enum class UpdateResult { UP_TO_DATE, UPDATED, FAILED }

    /**
     * 戳不一致时跑有界增量 wineboot -u（Bannerlator 同款：
     * mscoree=d 追加在 WINEDLLOVERRIDES 尾部 —— 后写条目胜出，压过用户
     * 已有条目；游戏会话不受影响，.NET 游戏仍正常加载容器自己的 mscoree）。
     *
     * @return 戳一致返回 UP_TO_DATE；更新完成且戳刷新返回 UPDATED；
     *         超时/失败返回 FAILED（不阻断会话 —— ntdll 会在首进程时
     *         自行触发同款更新，此处只是把它提前到无显示依赖的位置）。
     */
    fun updateIfStale(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit
    ): UpdateResult {
        val inf = PrefixTemplateStore.wineInf(resolved)
        if (!inf.isFile) return UpdateResult.UP_TO_DATE
        val infMtime = inf.lastModified() / 1000L
        val stamped = readStamp(container)
        if (stamped == STAMP_DISABLED) {
            log("前缀更新：.update-timestamp=disable（显式退出增量 wineboot，跳过）")
            return UpdateResult.UP_TO_DATE
        }
        if (stamped == infMtime) return UpdateResult.UP_TO_DATE

        log("前缀更新：.update-timestamp=$stamped != wine.inf mtime=$infMtime（wine 槽位升级/重装）→ 增量 wineboot -u（≤${UPDATE_TIMEOUT_SEC}s，无头）")
        val t0 = System.currentTimeMillis()
        val cmd = WineRuntime.wineCommand(resolved) + listOf("wineboot", "-u")
        return try {
            val executor = NativeShellExecutor.create()
                .setCommand(*cmd.toTypedArray())
                .putEnv(env)
                .putEnv("WINEPREFIX", container.prefixPath)
                .putEnv("WINEDLLOVERRIDES", withMscoreeDisabled(env["WINEDLLOVERRIDES"]))
                // v8.5：增量更新无头 —— 会话 env 的 DISPLAY=:1 不剥的话，
                // wineboot 会在游戏启动路径上弹「正在更新 Wine 配置」框
                .dropEnv(*EnvSupport.HEADLESS_DROP_KEYS)
                .setWorkingDir(EnvSupport.RUNTIME_DIR)
                .onStdOut { log(it) }
                .onStdErr { log(it) }
                .exec()
            val finished = runCatching {
                executor.waitFor(UPDATE_TIMEOUT_SEC, TimeUnit.SECONDS)
            }.getOrDefault(false)
            if (!finished) {
                runCatching { executor.stopAndWait(true, 10, TimeUnit.SECONDS) }
                log("⚠ 前缀增量更新超时（>${UPDATE_TIMEOUT_SEC}s），已终止 —— 首进程的 ntdll 内建更新兜底")
                UpdateResult.FAILED
            } else {
                // 等 wineserver 自行退出（退出时刷注册表 hive 落盘）
                waitForServerFlush(container, log)
                val after = readStamp(container)
                val ok = after == infMtime || File(container.prefixPath, "system.reg").isFile
                log(
                    "前缀增量更新结束（${System.currentTimeMillis() - t0}ms，" +
                        ".update-timestamp: $stamped → $after）" +
                        if (ok) "" else " —— 戳未刷新，下次启动重试"
                )
                if (after == infMtime) UpdateResult.UPDATED
                else if (ok) UpdateResult.UPDATED.also { writeStamp(container, resolved) }
                else UpdateResult.FAILED
            }
        } catch (e: Exception) {
            log("⚠ 前缀增量更新异常：${e.message}（不阻断会话）")
            UpdateResult.FAILED
        }
    }

    /** 等 wineserver 自行退出（注册表落盘）；超时最后手段强杀。 */
    private fun waitForServerFlush(container: ContainerData, log: (String) -> Unit) {
        val deadline = System.currentTimeMillis() + SERVER_FLUSH_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!WineServerUtils.isServerRunning(container.prefixPath)) return
            runCatching { Thread.sleep(200) }
        }
        if (WineServerUtils.isServerRunning(container.prefixPath)) {
            log("wineserver 更新后未自行退出（30s）—— 强制收尾（注册表已由 wineserver 定期刷新机制落盘）")
            runCatching {
                WineServerUtils.stop(null, container, emptyMap())
            }
        }
    }

    /** overrides（WINEDLLOVERRIDES 值，可空）尾部追加 mscoree,gecko=d
     * （v8.3：gecko 一并禁用 —— 无头增量更新零弹窗，与
     * PrefixFallbackBuilder 的无头快速构建同源）。 */
    internal fun withMscoreeDisabled(overrides: String?): String {
        var o = overrides?.trim() ?: ""
        while (o.endsWith(";")) o = o.substring(0, o.length - 1).trim()
        return if (o.isEmpty()) "mscoree,gecko=d" else "$o;mscoree,gecko=d"
    }

    // ------------------------------------------------------------------
    // 注册表卫生
    // ------------------------------------------------------------------

    /**
     * 注册表卫生（每次启动幂等重跑）：
     *  ① wine.inf 源头剥除 AppDefaults 游戏 hack（wineboot -u 不再重导入）；
     *  ② user.reg + system.reg 存量 AppDefaults 段剥除（白名单 = 管理器
     *     per-exe 账本，用户配置不误删）；
     *  ③ tabtip 深度净化；
     *  ④ 全局 DllOverrides / 音频驱动键兜底。
     */
    fun sanitizeRegistryHygiene(
        context: Context?,
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        val prefix = File(container.prefixPath)
        if (!File(prefix, "user.reg").isFile && !File(prefix, "system.reg").isFile) return true
        return runCatching {
            if (WineServerUtils.isServerRunning(container.prefixPath)) {
                log("注册表卫生：收尾 wineserver（内存缓存落盘，防回写覆盖直写）……")
                runCatching { WineServerUtils.stop(resolved, container, env) }
                    .onFailure { log("⚠ wineserver 收尾失败：${it.message}（继续，尽力而为）") }
            }
            runCatching { sanitizeWineInf(resolved, log) }
                .onFailure { log("⚠ wine.inf 源头剥除异常：${it.message}（不影响启动）") }
            val protected = readAppDefaultsLedger(prefix).keys.map { it.lowercase() }.toSet()
            var removed = 0
            listOf("user.reg", "system.reg").forEach { name ->
                removed += stripAppDefaultsSections(File(prefix, name), protected, log)
            }
            if (removed > 0) {
                val keep = if (protected.isEmpty()) "（无）"
                else "（保留：${protected.joinToString(",")}）"
                log(
                    "已剥除前缀 $removed 个 AppDefaults per-exe 段（user.reg/system.reg；wine.inf 与" +
                        "生态包打入的游戏加载序垃圾，恢复 wine 全局默认加载序；管理器 per-exe 配置$keep 不受影响）"
                )
            }
            runCatching {
                PrefixRegistrySeeder.sanitizeTabtipAutostart(resolved, container, env, log, deep = true)
            }.onFailure { log("⚠ tabtip 自启动剥除异常：${it.message}（不影响启动，后台扫杀仍在线）") }
            PrefixRegistrySeeder.seedGlobalDllOverrides(context, resolved, container, env, log)
            PrefixRegistrySeeder.seedAudioDriver(context, resolved, container, env, log)
            true
        }.getOrElse {
            log("⚠ 注册表卫生异常：${it.message}")
            false
        }
    }

    /** 全量剥除（无白名单；外部诊断入口）。 */
    fun sanitizeAppDefaults(prefix: File, log: (String) -> Unit = {}): Int {
        return stripAppDefaultsSections(File(prefix, "user.reg"), emptySet(), log)
    }

    /** user.reg/system.reg 的 AppDefaults 段剥除（protected 中的 exe 保留）。 */
    private fun stripAppDefaultsSections(
        file: File,
        protectedExes: Set<String>,
        log: (String) -> Unit = {}
    ): Int {
        if (!file.isFile) return 0
        val lines = runCatching { file.readLines() }.getOrNull() ?: return 0
        val headerPrefix = "[Software\\\\Wine\\\\AppDefaults"
        val out = ArrayList<String>(lines.size)
        var skipping = false
        var removed = 0
        for (line in lines) {
            if (line.startsWith("[")) {
                if (line.startsWith(headerPrefix)) {
                    val idx = line.indexOf("AppDefaults")
                    val tail = if (idx >= 0) line.substring(idx + "AppDefaults".length) else ""
                    val exe = if (tail.startsWith("\\\\"))
                        tail.substring(2).substringBefore("\\\\").substringBefore(']').trim().lowercase()
                    else ""
                    skipping = exe !in protectedExes
                    if (skipping) removed++ else out.add(line)
                } else {
                    skipping = false
                    out.add(line)
                }
            } else if (!skipping) {
                out.add(line)
            }
        }
        if (removed == 0) return 0
        val tmp = File(file.parentFile, ".${file.name}.linbox-cleanup")
        runCatching {
            tmp.writeText(out.joinToString("\n") + "\n")
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.onFailure {
            tmp.delete()
            log("⚠ ${file.name} AppDefaults 段剥除写回失败：${it.message}")
            return 0
        }
        return removed
    }

    /** 管理器 per-exe 账本（drive_c/linbox/appdefaults.json，双格式兼容）。 */
    private fun readAppDefaultsLedger(prefix: File): Map<String, Map<String, String>> {
        val f = File(prefix, "drive_c/linbox/appdefaults.json")
        val text = runCatching { f.readText() }.getOrNull() ?: return emptyMap()
        return runCatching {
            val trimmed = text.trim()
            when {
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    val out = LinkedHashMap<String, Map<String, String>>()
                    for (exe in obj.keys()) {
                        val m = obj.optJSONObject(exe) ?: continue
                        val dlls = LinkedHashMap<String, String>()
                        for (dll in m.keys()) dlls[dll] = m.optString(dll)
                        if (dlls.isNotEmpty()) out[exe.lowercase()] = dlls
                    }
                    out
                }
                trimmed.startsWith("[") -> {
                    val arr = JSONArray(trimmed)
                    val out = LinkedHashMap<String, Map<String, String>>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val exe = Regex("AppDefaults\\\\(.+?)\\\\DllOverrides")
                            .find(o.optString("key"))?.groupValues?.get(1) ?: continue
                        val dlls = LinkedHashMap<String, String>()
                        val values = o.optJSONArray("values") ?: continue
                        for (j in 0 until values.length()) {
                            val v = values.optJSONObject(j) ?: continue
                            if (v.optString("type") == "sz") {
                                dlls[v.optString("name")] = v.optString("data")
                            }
                        }
                        if (dlls.isNotEmpty()) out[exe.lowercase()] = dlls
                    }
                    out
                }
                else -> emptyMap()
            }
        }.getOrElse { emptyMap() }
    }

    /** wine.inf 的 AppDefaults 行剥除（proton 树游戏 hack 源头根治）。 */
    private fun sanitizeWineInf(resolved: WineRuntime.Resolved, log: (String) -> Unit): Int {
        val candidates = listOf(
            File(resolved.wineDir, "share/wine/wine.inf"),
            File(resolved.wineDir, "files/share/wine/wine.inf"),
            File(resolved.wineDir, "share/default/wine.inf")
        )
        var total = 0
        for (inf in candidates) {
            if (!inf.isFile) continue
            val text = runCatching { inf.readText() }.getOrNull() ?: continue
            val sb = StringBuilder(text.length)
            var removed = 0
            text.lineSequence().forEach { line ->
                val t = line.trimStart()
                val isHack = (t.startsWith("HKCU,") || t.startsWith("HKLM,")) &&
                    t.contains("AppDefaults")
                if (isHack) removed++ else sb.append(line).append('\n')
            }
            if (removed > 0) {
                runCatching {
                    val tmp = File(inf.parentFile, ".${inf.name}.linbox-strip")
                    tmp.writeText(sb.toString())
                    if (!tmp.renameTo(inf)) {
                        inf.writeText(sb.toString())
                        tmp.delete()
                    }
                    total += removed
                    log(
                        "已剥除 ${inf.name} 的 $removed 行 AppDefaults 游戏 hack" +
                            "（源头根治：wineboot -u 不再重导入 —— per-exe 块从此绝根）"
                    )
                }.onFailure { log("⚠ ${inf.name} 源头剥除失败：${it.message}（前缀侧每次启动仍会段剥除兜底）") }
            }
        }
        return total
    }

    // ------------------------------------------------------------------
    // AppDefaults DllOverrides 一次性清洗（旧前缀升级路径）
    // ------------------------------------------------------------------

    private fun appDefaultsPurgeMarker(prefix: File) = File(prefix, ".linbox-appdefaults-purged")

    /**
     * 旧前缀的 AppDefaults DllOverrides 全量清洗（一次性，标记文件幂等）。
     */
    fun purgeAppDefaultsDllOverrides(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        val prefix = File(container.prefixPath)
        if (appDefaultsPurgeMarker(prefix).isFile) return true
        val userReg = File(prefix, "user.reg")
        if (!userReg.isFile) return true
        return try {
            val sections = LinkedHashMap<String, MutableList<String>>()
            var cur: String? = null
            userReg.readLines().forEach { line ->
                if (line.startsWith("[")) {
                    val path = Regex("^\\[([^\\]]*)\\]").find(line)?.groupValues?.get(1).orEmpty()
                    cur = if (path.contains("AppDefaults") && path.endsWith("DllOverrides")) path else null
                    cur?.let { sections.getOrPut(it) { mutableListOf() } }
                } else {
                    val key = cur ?: return@forEach
                    if (line.isBlank()) return@forEach
                    val names = sections.getOrPut(key) { mutableListOf() }
                    val vm = Regex("^\"(.*)\"=").find(line)
                    when {
                        vm != null -> names.add(vm.groupValues[1])
                        line.startsWith("@=") -> names.add("@")
                    }
                }
            }
            if (sections.isEmpty()) {
                runCatching { appDefaultsPurgeMarker(prefix).createNewFile() }
                log("AppDefaults DllOverrides 清洗：无需清洗（user.reg 无游戏级 DLL 加载序）")
                return true
            }
            val totalValues = sections.values.sumOf { it.size }
            log("清洗 AppDefaults DllOverrides（${sections.keys.size} 个游戏键 / $totalValues 个值 —— 恢复 wine 默认加载序）……")
            val edits = JSONArray()
            sections.forEach { (key, names) ->
                val values = JSONArray()
                names.forEach { n ->
                    values.put(JSONObject().put("name", n).put("type", "delete"))
                }
                edits.put(
                    JSONObject()
                        .put("hive", "HKCU")
                        .put("key", key.replace("\\\\", "\\"))
                        .put("values", values)
                )
            }
            val err = JsonRegistry.apply(
                File(container.prefixPath), resolved, container, env,
                edits, log
            )
            if (err == null) {
                runCatching { appDefaultsPurgeMarker(prefix).createNewFile() }
                log("清洗 AppDefaults DllOverrides 完成 ✓（JSON 直删；键壳保留无碍；/opt/prefix 导入侧此后自动剥段）")
                true
            } else {
                log("警告: AppDefaults 清洗 JSON 直删失败（$err；下次启动重试）")
                false
            }
        } catch (e: Exception) {
            log("警告: AppDefaults 清洗异常: ${e.message}（下次启动重试）")
            false
        }
    }

    /** .reg 文本内 AppDefaults\DllOverrides 段剥除（导入前预处理用）。 */
    internal fun stripAppDefaultsDllOverrides(text: String): Pair<String, Int>? {
        if (!text.contains("AppDefaults")) return null
        val sb = StringBuilder(text.length)
        var skipping = false
        var removed = 0
        text.lineSequence().forEach { line ->
            if (line.startsWith("[")) {
                val path = Regex("^\\[([^\\]]*)\\]").find(line)?.groupValues?.get(1).orEmpty()
                skipping = path.contains("AppDefaults") && path.endsWith("DllOverrides")
                if (skipping) removed++
            }
            if (!skipping) sb.append(line).append('\n')
        }
        return if (removed > 0) sb.toString() to removed else null
    }
}
