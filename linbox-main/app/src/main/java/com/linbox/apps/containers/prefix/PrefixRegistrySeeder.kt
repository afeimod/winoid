package com.linbox.apps.containers.prefix

import android.content.Context
import com.linbox.apps.containers.ContainerAudio
import com.linbox.apps.containers.ContainerData
import com.linbox.apps.containers.ContainerManager
import com.linbox.apps.containers.launcher.JsonRegistry
import com.linbox.apps.containers.launcher.WineRuntime
import com.linbox.apps.containers.launcher.WineServerUtils
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 前缀注册表种子（v8 重制）：模板实例化 / wineboot 构建后的全部
 * per-container 注册表落位，一律经 [JsonRegistry] 直写 hive（零 wine
 * 进程拉起，构建链不存在挂死面）。
 *
 * 吸收自旧 WineRegistry 的散落逻辑并按"种子"语义重组：
 *  - [ensureEmulateModeset]：无 RandR X 环境的显示模式虚拟化（v2.3 核心
 *    修复保留 —— termux-x11/libXlorie 不支持 RandR，EmulateModeset=Y 让
 *    模式切换在 win32u 内虚拟化成功，否则所有游戏 D3D 设备创建失败）；
 *  - [setVirtualDesktopRegistry]：独立窗口（-f）的 wine 桌面注册表控制；
 *  - [seedGlobalDllOverrides]：全局 DllOverrides（dinput/xinput=
 *    builtin,native；direct3d 全家 + wincomponents = native,builtin）；
 *  - [seedAudioDriver]：[Software\Wine\Drivers] Audio=（winecfg 手改跟随）；
 *  - [seedModernLook]：ClearType / 拖动内容 / light 主题 / 壁纸；
 *  - [sanitizeTabtipAutostart]：预置 tabtip.exe 自启动根除；
 *  - [seedEnableLUA]：UAC 关闭（runAsAdmin 默认语义，Bannerlator 同款）。
 */
object PrefixRegistrySeeder {

    // ------------------------------------------------------------------
    // EmulateModeset
    // ------------------------------------------------------------------

    private fun modesetMarker(prefix: File) = File(prefix, ".linbox-emulate-modeset")

    /**
     * 确保注册表已写入 EmulateModeset=Y（幂等，标记文件防重复）。
     *
     * @return true 表示已就位（含标记命中）。
     */
    fun ensureEmulateModeset(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        val prefix = File(container.prefixPath)
        if (!File(prefix, "system.reg").isFile) return true   // 前缀未建：留给下次启动
        if (modesetMarker(prefix).isFile) return true
        log("写入 EmulateModeset=Y（显示模式虚拟化——修复游戏枚举不到显示模式/设备创建失败）……")
        return try {
            val edits = JSONArray().put(
                JSONObject()
                    .put("hive", "HKCU")
                    .put("key", "Software\\Wine\\X11 Driver")
                    .put("values", JSONArray().put(
                        JSONObject()
                            .put("name", "EmulateModeset")
                            .put("type", "sz")
                            .put("data", "Y")
                    ))
            )
            val err = JsonRegistry.apply(prefix, resolved, container, env, edits, log)
            if (err == null) {
                runCatching { modesetMarker(prefix).createNewFile() }
                true
            } else {
                log("警告: EmulateModeset 写入失败（$err；下次启动自动重试）")
                false
            }
        } catch (e: Exception) {
            log("警告: EmulateModeset 写入异常：${e.message}")
            false
        }
    }

    // ------------------------------------------------------------------
    // 虚拟桌面（-f 注册表档）
    // ------------------------------------------------------------------

    private fun vdMarker(prefix: File) = File(prefix, ".linbox-vd")

    /**
     * 独立窗口模式（-f）的虚拟桌面**注册表**控制：
     * enable=true → HKCU\Software\Wine\Explorer "Desktop"="Default" +
     * Desktops "Default"="WxH"（wine 桌面常驻，命令行不包 explorer）；
     * enable=false → 删两键（防旧 -f 残留双窗口 + 清蓝底）。
     * -d/-v 模式的 explorer /desktop=shell,WxH 由命令行层处理，不经此函数。
     */
    fun setVirtualDesktopRegistry(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        enable: Boolean,
        resolution: String,
        log: (String) -> Unit = {}
    ) {
        val prefix = File(container.prefixPath)
        if (!File(prefix, "system.reg").isFile) return
        val want = if (enable && resolution.isNotEmpty()) "Default@$resolution" else "off"
        val mark = vdMarker(prefix)
        if (mark.isFile && runCatching { mark.readText().trim() == want }.getOrDefault(false)) {
            return
        }
        runCatching {
            val edits = JSONArray()
            if (enable && resolution.isNotEmpty()) {
                edits.put(
                    JSONObject()
                        .put("hive", "HKCU")
                        .put("key", "Software\\Wine\\Explorer")
                        .put("values", JSONArray().put(
                            JSONObject().put("name", "Desktop")
                                .put("type", "sz").put("data", "Default")
                        ))
                )
                edits.put(
                    JSONObject()
                        .put("hive", "HKCU")
                        .put("key", "Software\\Wine\\Explorer\\Desktops")
                        .put("values", JSONArray().put(
                            JSONObject().put("name", "Default")
                                .put("type", "sz").put("data", resolution)
                        ))
                )
            } else {
                edits.put(
                    JSONObject()
                        .put("hive", "HKCU")
                        .put("key", "Software\\Wine\\Explorer")
                        .put("values", JSONArray().put(
                            JSONObject().put("name", "Desktop")
                                .put("type", "delete")
                        ))
                )
                edits.put(
                    JSONObject()
                        .put("hive", "HKCU")
                        .put("key", "Software\\Wine\\Explorer\\Desktops")
                        .put("delete", true)
                )
            }
            val err = JsonRegistry.apply(prefix, resolved, container, env, edits, log)
            if (err != null) {
                log("⚠ 虚拟桌面注册表 JSON 直写失败：$err（下次启动重试）")
                return
            }
            runCatching {
                mark.parentFile?.mkdirs()
                mark.writeText(want)
            }
            log(
                if (enable) "独立窗口(-f)：虚拟桌面注册表已写入（Explorer Desktops Default=$resolution，JSON 直写）"
                else "虚拟桌面注册表已清除（关闭 wine 桌面/清蓝底，JSON 直写）"
            )
        }.onFailure { log("⚠ 虚拟桌面注册表写入异常：${it.message}（下次启动重试）") }
    }

    // ------------------------------------------------------------------
    // EnableLUA / 全局 DllOverrides / 音频驱动
    // ------------------------------------------------------------------

    /**
     * UAC 关闭（EnableLUA=0）：安装器/工具查询提权令牌时拒绝运行的根因
     * 对策（Bannerlator runAsAdmin 默认语义）。幂等（值已对则零写）。
     */
    fun seedEnableLUA(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        val prefix = File(container.prefixPath)
        if (!File(prefix, "system.reg").isFile) return true
        if (readRegSz(File(prefix, "system.reg"), "Software\\Microsoft\\Windows\\CurrentVersion\\Policies\\System", "EnableLUA") == "0") {
            return true
        }
        val edits = JSONArray().put(
            JSONObject()
                .put("hive", "HKLM")
                .put("key", "Software\\Microsoft\\Windows\\CurrentVersion\\Policies\\System")
                .put("values", JSONArray().put(
                    JSONObject().put("name", "EnableLUA")
                        .put("type", "dword").put("data", 0)
                ))
        )
        val err = JsonRegistry.apply(prefix, resolved, container, env, edits)
        if (err != null) {
            log("⚠ EnableLUA=0 写入失败（$err；下次启动自动重试）")
            return false
        }
        log("EnableLUA=0 已落位（UAC 关闭，容器以提权令牌运行 —— 安装器兼容）")
        return true
    }

    /**
     * 全局 [Software\Wine\DllOverrides] 落位（assets
     * builtin/wineprefix/wine_dll_overrides.json + wincomponents.json 数据
     * 驱动；dinput/xinput=builtin,native，direct3d(dx8_11/dx12)+全
     * wincomponents=native,builtin —— 原生 dll 缺席自动回退 builtin）。
     */
    fun seedGlobalDllOverrides(
        context: Context?,
        resolved: WineRuntime.Resolved?,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        if (context == null) {
            log("⚠ 全局 DllOverrides 注入跳过：无 Context（APK 资产不可读；下次启动会再试）")
            return false
        }
        if (!File(container.prefixPath, "user.reg").isFile) return true
        val overrides = LinkedHashMap<String, String>()
        try {
            context.assets.open("builtin/wineprefix/wine_dll_overrides.json")
                .bufferedReader().use { r ->
                    val obj = JSONObject(r.readText())
                    obj.optJSONObject("default")?.let { d ->
                        for (k in d.keys()) overrides[k] = d.optString(k)
                    }
                    val d3d = obj.optJSONObject("direct3d")
                    d3d?.optJSONArray("dx8_11")?.let { a ->
                        for (i in 0 until a.length()) overrides.put(a.optString(i), "native,builtin")
                    }
                    d3d?.optJSONArray("dx12")?.let { a ->
                        for (i in 0 until a.length()) overrides.put(a.optString(i), "native,builtin")
                    }
                }
            context.assets.open("builtin/wineprefix/wincomponents/wincomponents.json")
                .bufferedReader().use { r ->
                    val obj = JSONObject(r.readText())
                    for (identifier in obj.keys()) {
                        obj.optJSONObject(identifier)?.optJSONArray("dlnames")?.let { a ->
                            for (i in 0 until a.length()) overrides.put(a.optString(i), "native,builtin")
                        }
                    }
                }
        } catch (e: Exception) {
            log("⚠ 全局 DllOverrides 资产解析失败：${e.message}")
            return false
        }
        if (overrides.isEmpty()) return true
        val values = JSONArray()
        overrides.forEach { (dll, order) ->
            values.put(
                JSONObject()
                    .put("name", dll)
                    .put("type", "sz")
                    .put("data", order)
            )
        }
        val edits = JSONArray().put(
            JSONObject()
                .put("hive", "HKCU")
                .put("key", "Software\\Wine\\DllOverrides")
                .put("values", values)
        )
        val err = JsonRegistry.apply(
            File(container.prefixPath), resolved, container, env, edits
        )
        if (err != null) {
            log("⚠ 全局 DllOverrides 注入失败：$err（下次启动自动重试）")
            return false
        }
        log(
            "全局 [Software\\Wine\\DllOverrides] 已落位（${overrides.size} 项：dinput/xinput=builtin,native，" +
                "direct3d(dx8_11/dx12)+全 wincomponents=native,builtin —— 原生 dll 缺席自动回退 builtin）"
        )
        return true
    }

    /**
     * 音频驱动键落位（容器档 → [Software\Wine\Drivers] Audio=）。
     * 检测到 winecfg 手改时容器档跟随持久化（多驱动组合串保留原样）。
     */
    fun seedAudioDriver(
        context: Context?,
        resolved: WineRuntime.Resolved?,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        if (context == null) return false
        if (!File(container.prefixPath, "user.reg").isFile) return true
        val (value, human) = when (container.audio) {
            ContainerAudio.ALSA -> "alsa" to "winealsa（经 alsa-plugins pulse 桥 → 守护 → sles-sink）"
            ContainerAudio.OFF -> "" to "空（不加载音频驱动）"
            else -> "pulse" to "winepulse（原生 libpulse → 守护 → sles-sink）"
        }
        val current = readUserRegSz(container.prefixPath, "Software\\Wine\\Drivers", "Audio")
        if (current != null && current != value) {
            val follow = when (current.lowercase().trim()) {
                "alsa" -> ContainerAudio.ALSA
                "pulse" -> ContainerAudio.PULSE
                "" -> ContainerAudio.OFF
                else -> null // 多驱动组合（"pulse,alsa" 等逗号串）：保留注册表原样
            }
            if (follow == null) {
                log("音频: winecfg 手改 Audio=\"$current\"（多驱动组合）—— 保留注册表值，容器档 ${container.audio.id} 不动")
                return true
            }
            if (follow != container.audio) {
                val err = ContainerManager.update(container.copy(audio = follow))
                log("音频: 检测到 winecfg 手改 Audio=\"${if (current.isEmpty()) "（空=禁用）" else current}\" —— 容器档跟随为 ${follow.id}" +
                    if (err == null) "（已持久化；原 ${container.audio.id}）" else "（⚠ 持久化失败：$err；本次会话仍按 $follow 生效）")
            }
            return true
        }
        val edits = JSONArray().put(
            JSONObject()
                .put("hive", "HKCU")
                .put("key", "Software\\Wine\\Drivers")
                .put("values", JSONArray().put(
                    JSONObject()
                        .put("name", "Audio")
                        .put("type", "sz")
                        .put("data", value)
                ))
        )
        val err = JsonRegistry.apply(
            File(container.prefixPath), resolved, container, env, edits
        )
        if (err != null) {
            log("⚠ 音频驱动键写入失败：$err（下次启动自动重试）")
            return false
        }
        log("音频驱动已落位 [Software\\Wine\\Drivers] Audio=${if (value.isEmpty()) "（空=禁用）" else value} —— $human")
        return true
    }

    // ------------------------------------------------------------------
    // 现代化外观
    // ------------------------------------------------------------------

    private fun modernUiMarker(prefix: File) = File(prefix, ".linbox-modern-ui")

    /**
     * wine 窗口现代化外观（ClearType / 拖动内容 / light 主题 / 现代配色 /
     * 程序生成渐变壁纸），JSON 直写零进程。幂等（标记文件）。
     */
    fun seedModernLook(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit = {}
    ): Boolean {
        val prefix = File(container.prefixPath)
        if (!File(prefix, "system.reg").isFile) return true
        if (modernUiMarker(prefix).isFile) return true
        log("应用 wine 窗口现代化外观（ClearType / 拖动内容 / light 主题 / 现代配色 / 壁纸，JSON 直写）……")
        return try {
            val linboxDir = File(prefix, "drive_c/linbox")
            linboxDir.mkdirs()

            val wallpaperWin = if (generateModernWallpaper(File(linboxDir, "wallpaper.bmp"))) {
                "C:\\linbox\\wallpaper.bmp"
            } else ""

            val theme = findModernTheme(prefix)

            val edits = JSONArray()
            val desktop = JSONObject()
                .put("hive", "HKCU")
                .put("key", "Control Panel\\Desktop")
                .put(
                    "values", JSONArray()
                        .put(JSONObject().put("name", "FontSmoothing").put("type", "sz").put("data", "2"))
                        .put(JSONObject().put("name", "FontSmoothingType").put("type", "dword").put("data", 2))
                        .put(JSONObject().put("name", "FontSmoothingGamma").put("type", "dword").put("data", 1000))
                        .put(JSONObject().put("name", "FontSmoothingOrientation").put("type", "dword").put("data", 1))
                        .put(JSONObject().put("name", "DragFullWindows").put("type", "sz").put("data", "1"))
                )
            if (wallpaperWin.isNotEmpty()) {
                desktop.getJSONArray("values")
                    .put(JSONObject().put("name", "Wallpaper").put("type", "sz").put("data", wallpaperWin))
                    .put(JSONObject().put("name", "WallpaperStyle").put("type", "sz").put("data", "2"))
                    .put(JSONObject().put("name", "TileWallpaper").put("type", "sz").put("data", "0"))
            }
            edits.put(desktop)
            edits.put(
                JSONObject()
                    .put("hive", "HKCU")
                    .put("key", "Control Panel\\Colors")
                    .put(
                        "values", JSONArray()
                            .put(JSONObject().put("name", "Background").put("type", "sz").put("data", "47 54 68"))
                            .put(JSONObject().put("name", "Highlight").put("type", "sz").put("data", "0 120 215"))
                            .put(JSONObject().put("name", "HotTrackingColor").put("type", "sz").put("data", "0 102 204"))
                    )
            )
            if (theme != null) {
                edits.put(
                    JSONObject()
                        .put("hive", "HKCU")
                        .put("key", "Software\\Microsoft\\Windows\\CurrentVersion\\ThemeManager")
                        .put(
                            "values", JSONArray()
                                .put(JSONObject().put("name", "ThemeActive").put("type", "sz").put("data", "1"))
                                .put(JSONObject().put("name", "DllName").put("type", "sz").put("data", theme.second))
                                .put(JSONObject().put("name", "ColorName").put("type", "sz").put("data", theme.third))
                                .put(JSONObject().put("name", "SizeName").put("type", "sz").put("data", "NormalSize"))
                        )
                )
            }
            runCatching {
                File(linboxDir, "modern-ui.json").writeText(edits.toString(2))
            }

            val err = JsonRegistry.apply(prefix, resolved, container, env, edits, log)
            if (err == null) {
                runCatching {
                    modernUiMarker(prefix).writeText(
                        buildString {
                            appendLine("applied=1")
                            appendLine("wallpaper=${wallpaperWin.isNotEmpty()}")
                            appendLine("theme=${theme?.first ?: "none"}")
                        }
                    )
                }
                log("wine 窗口现代化外观已生效（主题=${theme?.first ?: "未启用（前缀无内置主题文件）"}，壁纸=${if (wallpaperWin.isNotEmpty()) "已安装" else "生成失败跳过"}；JSON 直写零进程）")
                true
            } else {
                log("警告: 现代化外观 JSON 直写失败（$err；下次启动自动重试）")
                false
            }
        } catch (e: Exception) {
            log("警告: 现代化外观应用异常：${e.message}（下次启动自动重试）")
            false
        }
    }

    /**
     * 探测前缀内可用的现代视觉主题（大小写不敏感；Linux 文件系统区分
     * 大小写，注册表 DllName 必须与实际目录/文件名逐字一致才能被 uxtheme
     * 打开）。light（wine 9.x+/10 扁平现代主题）优先，aero（Win7 风）兜底。
     */
    private fun findModernTheme(prefix: File): Triple<String, String, String>? {
        return runCatching {
            val windows = File(prefix, "drive_c/windows")
            if (!windows.isDirectory) return@runCatching null
            val res = windows.listFiles().orEmpty()
                .firstOrNull { it.isDirectory && it.name.equals("resources", true) }
            val themes = (res ?: windows).listFiles().orEmpty()
                .firstOrNull { it.isDirectory && it.name.equals("themes", true) }
                ?: return@runCatching null
            for ((label, color) in listOf("light" to "Blue", "aero" to "NormalColor")) {
                val dir = themes.listFiles().orEmpty()
                    .firstOrNull { it.isDirectory && it.name.equals(label, true) } ?: continue
                val f = dir.listFiles().orEmpty()
                    .firstOrNull { it.isFile && it.name.equals("$label.msstyles", true) } ?: continue
                // 从 msstyles 文件回溯到 windows 目录，用实际名拼 Windows 路径
                // （保真大小写，避免注册表值指向不存在的路径）
                val parts = ArrayDeque<String>()
                var node: File? = f
                while (node != null && node != windows) {
                    parts.addFirst(node.name)
                    node = node.parentFile
                }
                if (parts.isEmpty()) continue
                return@runCatching Triple(label, "C:\\windows\\" + parts.joinToString("\\"), color)
            }
            null
        }.getOrNull()
    }

    /**
     * 生成现代化渐变壁纸（24bit BMP，1600×900，bottom-up，BI_RGB）。
     * 深空蓝 → 湖蓝垂直渐变，右上角叠加青蓝辉光，底部微光地平线 ——
     * 无外部依赖、纯像素数学，写入前缀一次。
     */
    private fun generateModernWallpaper(out: File): Boolean {
        return try {
            val w = 1600
            val h = 900
            val rowBytes = w * 3
            val pad = (4 - (rowBytes % 4)) % 4
            val imageSize = (rowBytes + pad) * h
            val bos = java.io.ByteArrayOutputStream(54 + imageSize)
            fun le32(v: Int) {
                bos.write(v and 0xff); bos.write((v shr 8) and 0xff)
                bos.write((v shr 16) and 0xff); bos.write((v shr 24) and 0xff)
            }
            fun le16(v: Int) {
                bos.write(v and 0xff); bos.write((v shr 8) and 0xff)
            }
            // BITMAPFILEHEADER
            bos.write('B'.code); bos.write('M'.code)
            le32(54 + imageSize); le32(0); le32(54)
            // BITMAPINFOHEADER
            le32(40); le32(w); le32(h); le16(1); le16(24); le32(0)
            le32(imageSize); le32(2835); le32(2835); le32(0); le32(0)
            // 像素（BMP 自底向上）
            val glowX = w * 0.76f; val glowY = h * 0.24f; val glowR = h * 0.92f
            fun cap(v: Float) = v.coerceIn(0f, 255f).toInt()
            for (y in h - 1 downTo 0) {
                val ty = y.toFloat() / (h - 1)
                for (x in 0 until w) {
                    var r = 16f + (38f - 16f) * ty
                    var g = 26f + (74f - 26f) * ty
                    var b = 44f + (110f - 44f) * ty
                    // 右上辉光
                    val dx = x - glowX; val dy = y - glowY
                    val dist = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
                    if (dist < glowR) {
                        val f = (1f - dist / glowR); val glow = f * f * f
                        r += glow * 26f; g += glow * 64f; b += glow * 92f
                    }
                    // 底部地平线微光
                    val hz = ty * ty * 14f
                    r += hz * 0.3f; g += hz * 0.6f; b += hz
                    bos.write(cap(b)); bos.write(cap(g)); bos.write(cap(r))   // BGR
                }
                repeat(pad) { bos.write(0) }
            }
            out.writeBytes(bos.toByteArray())
            true
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------------
    // tabtip 净化
    // ------------------------------------------------------------------

    /**
     * 预置 tabtip.exe 自启动根除：删 exe 本体（wine 上游无此程序，纯生态
     * 包资产）+ 剥 user/system/userdef.reg 的 Run/RunOnce 段 tabtip 值。
     * 快路径（deep=false，会话启动用）：exe 缺席时 3 次存在性检查即返回。
     */
    fun sanitizeTabtipAutostart(
        resolved: WineRuntime.Resolved,
        container: ContainerData,
        env: Map<String, String>,
        log: (String) -> Unit,
        deep: Boolean = false
    ) {
        val prefix = File(container.prefixPath)
        val exePaths = listOf(
            File(prefix, "drive_c/windows/system32/tabtip.exe"),
            File(prefix, "drive_c/windows/syswow64/tabtip.exe"),
            File(prefix, "drive_c/windows/SysWOW64/tabtip.exe")
        )
        val exeHit = exePaths.any { it.isFile }
        if (!exeHit && !deep) return
        var changed = false
        // ① 删除预置注入的 tabtip.exe 本体
        for (p in exePaths) {
            if (p.isFile && runCatching { p.delete() }.getOrDefault(false)) {
                changed = true
                log("已删除预置 tabtip.exe（${p.parentFile?.name}/tabtip.exe）—— wineboot 自启动拉起源根除（wine 上游无此程序，纯生态包资产）")
            }
        }
        // ② Run/RunOnce 段内的 tabtip 值行剥除
        for (name in listOf("user.reg", "system.reg", "userdef.reg")) {
            val reg = File(prefix, name)
            if (!reg.isFile) continue
            val text = runCatching { reg.readText() }.getOrNull() ?: continue
            if (!text.contains("tabtip", ignoreCase = true)) continue
            var removed = 0
            val out = StringBuilder()
            var inRun = false
            for (line in text.lineSequence()) {
                val t = line.trim()
                val isSection = t.startsWith("[") && t.endsWith("]")
                if (isSection) {
                    inRun = t.contains("CurrentVersion", ignoreCase = true) &&
                        t.contains("Run", ignoreCase = true)
                } else if (inRun && t.contains("tabtip", ignoreCase = true)) {
                    removed++
                    continue
                }
                out.appendLine(line)
            }
            if (removed > 0) {
                // 写前保险：server 仍在跑时先收尾（防内存缓存回写覆盖直写）
                if (WineServerUtils.isServerRunning(container.prefixPath)) {
                    runCatching { WineServerUtils.stop(resolved, container, env) }
                }
                runCatching { reg.writeText(out.toString()) }
                    .onSuccess {
                        changed = true
                        log("已剥除 $name 中 $removed 条 tabtip 自启动值（Run/RunOnce 段）")
                    }
                    .onFailure { log("⚠ $name tabtip 值剥除写回失败：${it.message}（exe 已删，自启动已失效）") }
            }
        }
        if (changed) {
            log("tabtip 预置自启动已根除（删 exe + 剥 Run 值；后台扫杀线程与会话看门狗继续作为二线防线）")
        }
    }

    // ------------------------------------------------------------------
    // 读取工具
    // ------------------------------------------------------------------

    /** user.reg 内指定段指定 sz 值读取（无则 null）。 */
    internal fun readUserRegSz(
        prefixPath: String,
        keyPath: String,
        valueName: String
    ): String? = runCatching {
        val f = File(prefixPath, "user.reg")
        if (!f.isFile) return null
        val section = "[$keyPath]"
        val inSection: (String) -> Boolean = { it.startsWith(section) }
        val lines = f.readLines()
        var idx = lines.indexOfFirst(inSection)
        if (idx < 0) return null
        idx++
        while (idx < lines.size && !lines[idx].startsWith("[")) {
            val m = Regex("^\\\"${Regex.escape(valueName)}\\\"=\\\"(.*)\\\"$").find(lines[idx])
            if (m != null) return m.groupValues[1]
            idx++
        }
        null
    }.getOrNull()

    /** 任意 hive 文件内指定段指定 sz 值读取（EnableLUA 等探值用）。 */
    internal fun readRegSz(file: File, keyPath: String, valueName: String): String? =
        runCatching {
            if (!file.isFile) return null
            val section = "[$keyPath]"
            val lines = file.readLines()
            var idx = lines.indexOfFirst { it.startsWith(section) }
            if (idx < 0) return null
            idx++
            while (idx < lines.size && !lines[idx].startsWith("[")) {
                val m = Regex("^\\\"${Regex.escape(valueName)}\\\"=\\\"(.*)\\\"$").find(lines[idx])
                    ?: Regex("^\\\"${Regex.escape(valueName)}\\\"=dword:([0-9a-fA-F]+)$").find(lines[idx])
                if (m != null) return m.groupValues[1]
                idx++
            }
            null
        }.getOrNull()
}
