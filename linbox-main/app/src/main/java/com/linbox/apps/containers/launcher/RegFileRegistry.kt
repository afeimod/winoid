package com.linbox.apps.containers.launcher

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * v10【安卓原生注册表导入】：.reg 文件本机解析引擎 —— /opt/prefix 下
 * user.reg / system.reg / fix-services.reg 的注册通道（用户定稿：“注册到
 * wine，可以用安卓原生注册，也可以调用 wine 的注册表编辑器直接注册”）。
 *
 * ## 背景（旧链路的病灶）
 *
 * v3.3.40 ~ v9.x 的 ④b 步骤把三个 .reg 拼成 merged.reg 后拉起单个
 * `wine regedit /S` 客户端进程导入 —— 冻结/残留的 wineserver 会让
 * regedit 客户端**永久阻塞在 socket 握手**上（v8.3 加了 180s 限时只是
 * 截断，注册表一个键都没进去；设备实测“卡了几分钟都没成”）。
 * v10 起【安卓原生注册】为主通道：本引擎在 App 侧把 .reg 文本解析成
 * [JsonRegistry] schema 的 JSON 编辑数组，经 [JsonRegistry.apply] 直接
 * 合并进前缀 user.reg / system.reg / userdef.reg —— **零 wine 进程
 * 拉起**，构建链不存在挂死面；解析失败的文件才回退【直接调用 wine
 * 注册表编辑器】（WineRegistry.regeditDirectImport，先收尾 wineserver
 * 再逐文件 `regedit /S`）。
 *
 * ## 支持的三种 .reg 格式（同一解析器逐段自适应）
 *
 *  1. `Windows Registry Editor Version 5.00`（Windows regedit 导出，
 *     常为 UTF-16LE+BOM）—— 段路径**绝对**（`[HKEY_CURRENT_USER\…]`，
 *     单反斜杠分隔）；字符串仅 `\\`、`\"` 转义；
 *  2. `REGEDIT4`（ANSI 文本）—— 段路径同上（绝对）；
 *  3. `WINE REGISTRY Version 2`（wine 前缀原生格式）—— 段路径**相对**
 *     hive（`[Software\\Wine\\…]` 双反斜杠转义，段头可带时间戳），
 *     归属 hive 由文件头 `;; All keys relative to REGISTRY\…` 注释或
 *     文件名约定（user.reg→HKCU / system.reg→HKLM / fix-services.reg
 *     →HKLM）推断；字符串转义含 `\xHH`；EXPAND_SZ/MULTI_SZ 有内联
 *     `str(2):"…"` / `str(7):"a","b"` 形态。
 *
 * 三种格式的值行语法（`dword:` / `hex:` / `hex(2):` / `hex(7):` /
 * `hex(b):` / `@=` 默认值 / `"名"=-` 删值 / `[-HKEY…]` 删段 / hex 折行
 * 续行）全部兼容 —— 与 wine regedit 导入语义（reg_import.c）逐条对齐。
 *
 * ## 段路径 → 前缀文件映射（wine WINE REGISTRY Version 2 布局）
 *
 *  - `HKEY_CURRENT_USER` / `HKCU` → user.reg；
 *  - `HKEY_LOCAL_MACHINE` / `HKLM` → system.reg；
 *  - `HKEY_CLASSES_ROOT` / `HKCR` → system.reg（等价
 *    `Software\Classes\<key>`，经 JsonRegistry 的 HKCR 归一）；
 *  - `HKEY_USERS\.Default` / `HKU\.Default` → userdef.reg；
 *  - `HKEY_USERS\S-1-…`（真实 SID）→ user.reg（剥掉 SID 段 —— 单用户
 *    wine 前缀里当前用户 SID 即 HKCU 的别名）；
 *  - `HKEY_CURRENT_CONFIG` / `HKCC` → system.reg 的
 *    `System\CurrentControlSet\Hardware Profiles\Current`；
 *  - `HKEY_DYN_DATA` / `HKEY_PERFORMANCE_DATA` → wine 无对应 hive，
 *    跳过并记录；
 *  - 相对段（wine 格式）→ 归属 hive 取“relative to”注释 → 文件名约定。
 *
 * ## wineserver 一致性
 *
 * 本引擎只做解析（零 IO 副作用）；合并由 [JsonRegistry.apply] 执行 ——
 * 其内部在 wineserver 存活时先三段式收尾（内存注册表缓存落盘）再直写，
 * 与 App 全部既有注册表写入（EmulateModeset / DllOverrides / 字体注册 /
 * 函数库）同一通路、同一保证。
 */
object RegFileRegistry {

    /**
     * 解析结果。
     *
     * @param edits     JsonRegistry schema 的编辑数组（hive/key/values /
     *                  delete —— 直接喂 [JsonRegistry.apply]）
     * @param sections  成功解析的段数（含删除段）
     * @param values    成功解析的值数（含删除值）
     * @param skipped   无法映射/识别而被跳过的段（路径 + 原因，日志可见）
     * @param failure   null = 可用（含“空文件/仅头行”这种无需导入的形态）；
     *                  非 null = 整文件不可解析（调用方回退 regedit 直导）
     */
    class ParseOutcome(
        val edits: JSONArray,
        val sections: Int,
        val values: Int,
        val skipped: List<String>,
        val failure: String?
    )

    /** 按文件名给相对段（wine 格式）的默认 hive 归属。 */
    fun hiveHintFor(fileName: String): String? = when (fileName.lowercase()) {
        "user.reg" -> "HKCU"
        "system.reg" -> "HKLM"
        "userdef.reg" -> "HKU\\.Default"
        // 服务修复表 —— 内容约定 HKLM\SYSTEM\CurrentControlSet\Services
        "fix-services.reg" -> "HKLM"
        else -> null
    }

    /**
     * 解析一个 .reg 文件（编码/格式自适应）→ JSON 编辑数组。
     *
     * @param src         源文件（/opt/prefix 生态资产；只读，绝不修改）
     * @param defaultHive 相对段的兜底 hive（[hiveHintFor]；文件头
     *                    “relative to”注释命中时被其覆盖）
     */
    fun parseToEdits(
        src: File,
        defaultHive: String?,
        log: (String) -> Unit = {}
    ): ParseOutcome {
        val raw = try {
            src.readBytes()
        } catch (e: Exception) {
            return ParseOutcome(JSONArray(), 0, 0, emptyList(), "读取失败：${e.message}")
        }
        if (raw.isEmpty()) {
            return ParseOutcome(JSONArray(), 0, 0, emptyList(), null)
        }
        // ---- 编码探测（wine regedit 同源规则：UTF-16LE(BOM) / UTF-8；
        //      UTF-16LE 无 BOM 时首字节 '['=0x5B 后跟 0x00 也能认出）----
        val text: String
        val encLabel: String
        when {
            raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() -> {
                text = String(raw, 2, raw.size - 2, Charsets.UTF_16LE); encLabel = "UTF-16LE(BOM)"
            }
            raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() ->
                return ParseOutcome(JSONArray(), 0, 0, emptyList(),
                    "UTF-16BE 编码不受支持（wine regedit 同样拒绝；请转存 UTF-8 或 UTF-16LE）")
            raw.size >= 2 && raw[0] == '['.code.toByte() && raw[1] == 0x00.toByte() -> {
                text = String(raw, 0, raw.size - (raw.size % 2), Charsets.UTF_16LE); encLabel = "UTF-16LE(无BOM)"
            }
            raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte() -> {
                text = String(raw, 3, raw.size - 3, Charsets.UTF_8); encLabel = "UTF-8(BOM)"
            }
            else -> {
                text = String(raw, Charsets.UTF_8); encLabel = "UTF-8/ANSI"
            }
        }
        log("→ ${src.name}: ${raw.size / 1024}KB，编码 $encLabel，安卓原生解析……")
        return parseText(text, defaultHive)
    }

    /** 文本解析（内部直通入口，便于对算法做单元验证）。 */
    internal fun parseText(text: String, defaultHive: String?): ParseOutcome {
        val unified = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = unified.split('\n')
        val edits = JSONArray()
        val skipped = ArrayList<String>()
        var hiveHint = defaultHive
        var contentLines = 0

        // ---- 段累积状态 ----
        var curHive: String? = null
        var curKey: String? = null
        var curDeleteKey = false
        var curValues: JSONArray? = null
        var sectionCount = 0
        var valueCount = 0

        fun flushSection() {
            val hive = curHive ?: return
            val key = curKey ?: return
            val values = curValues
            if (curDeleteKey) {
                edits.put(JSONObject().put("hive", hive).put("key", key).put("delete", true))
                sectionCount++
            } else if (values != null && values.length() > 0) {
                edits.put(JSONObject().put("hive", hive).put("key", key).put("values", values))
                sectionCount++
            }
            curHive = null
            curKey = null
            curDeleteKey = false
            curValues = null
        }

        // ---- 值行解析（单段累积器；hex 折行续行在此汇合后进入）----
        fun parseValueLine(line: String) {
            val values = curValues ?: return
            val (name, rhs) = parseNameAndRhs(line) ?: run {
                skipped.add("值行无法识别：${line.take(60)}")
                return
            }
            val value = parseRhs(name, rhs)
            if (value != null) {
                values.put(value)
                valueCount++
            } else {
                skipped.add("值语法无法识别：${line.take(60)}")
            }
        }

        var i = 0
        while (i < lines.size) {
            var line = lines[i].trim()
            i++
            if (line.isEmpty()) continue

            // ---- 注释：`;; All keys relative to …` 是 wine 格式的 hive
            //      归属权威提示（优先于文件名约定）；其余注释忽略 ----
            if (line.startsWith(";")) {
                val compact = line.lowercase().replace(" ", "").replace("\\", "")
                when {
                    compact.contains("relativetoregistryuser.default") ->
                        hiveHint = "HKU\\.Default"
                    compact.contains("relativetoregistrymachine") ->
                        hiveHint = "HKLM"
                    compact.contains("relativetoregistryuser") ->
                        hiveHint = "HKCU"
                }
                continue
            }

            // ---- 头行（三种格式）忽略 —— 值/段语法本就逐行自适应 ----
            val lower = line.lowercase()
            if (lower == "regedit4" || lower.startsWith("wine registry version") ||
                lower.startsWith("windows registry editor")
            ) {
                continue
            }

            // ---- hex 折行续行（regedit 导出格式：长 hex 以单个尾部反斜杠
            //      折行；字符串值里偶数个尾部反斜杠 = 转义，不是续行）。
            //      拼接完成的整条值行落入下方统一分派。 ----
            if (!line.startsWith("[") && trailingBackslashes(line) % 2 == 1) {
                val sb = StringBuilder(line.dropLast(1))   // 剥掉续行标记
                while (i < lines.size) {
                    val next = lines[i].trim()
                    if (next.startsWith("[")) break        // 防御：段头截断
                    i++
                    sb.append(next)
                    if (trailingBackslashes(sb.toString()) % 2 == 1) {
                        sb.setLength(sb.length - 1)         // 仍是续行：剥标记继续
                    } else {
                        break                               // 汇合完成
                    }
                }
                line = sb.toString()
            }

            contentLines++

            // ---- 段头 ----
            if (line.startsWith("[")) {
                flushSection()
                val body = line.substring(1)
                val deleteKey = body.startsWith("-")
                val pathRaw = (if (deleteKey) body.substring(1) else body)
                    .substringBefore(']')
                    .trim()
                if (pathRaw.isEmpty()) {
                    skipped.add("段头为空（`$line`）")
                    continue
                }
                val mapped = mapSection(pathRaw, hiveHint)
                if (mapped == null) {
                    skipped.add(pathRaw.take(80))
                    continue
                }
                curHive = mapped.first
                curKey = mapped.second
                curDeleteKey = deleteKey
                curValues = JSONArray()
                continue
            }

            // ---- 值行 ----
            if (line.startsWith("\"") || line.startsWith("@=")) {
                if (curHive == null || curKey == null) {
                    skipped.add("段外值行（无有效段头）：${line.take(60)}")
                    continue
                }
                parseValueLine(line)
            } else {
                skipped.add("无法识别的行：${line.take(60)}")
            }
        }
        flushSection()

        val failure = if (sectionCount == 0 && contentLines > 0) {
            "无有效注册表段（$contentLines 行内容均无法识别；详见 skipped 明细）"
        } else null
        return ParseOutcome(edits, sectionCount, valueCount, skipped, failure)
    }

    // ------------------------------------------------------------------
    // 段路径 → (hive, key)
    // ------------------------------------------------------------------

    /** 根键令牌 → hive（小写比较）。 */
    private val ROOT_TOKENS: Map<String, String> = mapOf(
        "hkey_current_user" to "HKCU", "hkcu" to "HKCU",
        "hkey_local_machine" to "HKLM", "hklm" to "HKLM",
        "hkey_classes_root" to "HKCR", "hkcr" to "HKCR",
        "hkey_users" to "HKU_ROOT", "hku" to "HKU_ROOT",
        "hkey_current_config" to "HKCC", "hkcc" to "HKCC",
        "hkey_dyn_data" to "UNSUPPORTED", "hkey_performance_data" to "UNSUPPORTED"
    )

    /**
     * 段路径映射：绝对路径按根键拆分；相对路径（wine 格式）归属
     * [hiveHint]。反斜杠形态自适应（wine 双写 / Windows 单写）。
     * @return null = 无法映射（调用方计入 skipped）。
     */
    private fun mapSection(pathRaw: String, hiveHint: String?): Pair<String, String>? {
        // 反斜杠形态归一：wine 格式双写 → 单写（Windows 格式本就单写）
        val path = if (pathRaw.contains("\\\\")) pathRaw.replace("\\\\", "\\") else pathRaw

        val sep = path.indexOf('\\')
        val rootToken = (if (sep >= 0) path.substring(0, sep) else path).lowercase()
        val rest = if (sep >= 0) path.substring(sep + 1) else ""

        val root = ROOT_TOKENS[rootToken]
        if (root == null) {
            // 相对段（wine 格式）：文件头注释/文件名约定的 hive 归属
            val hive = hiveHint ?: return null
            if (path.isEmpty()) return null
            return hive to path
        }
        return when (root) {
            "HKCU" -> if (rest.isEmpty()) null else "HKCU" to rest
            "HKLM" -> if (rest.isEmpty()) null else "HKLM" to rest
            "HKCR" -> if (rest.isEmpty()) null else "HKCR" to rest
            "HKCC" ->
                // HKCC = HKLM\System\CurrentControlSet\Hardware Profiles\Current
                "HKLM" to "System\\CurrentControlSet\\Hardware Profiles\\Current" +
                    if (rest.isEmpty()) "" else "\\$rest"
            "UNSUPPORTED" -> null
            else -> {
                // HKEY_USERS：.Default → userdef.reg；真实 SID（S-1-…）→
                // 剥 SID 段映射 HKCU（单用户前缀里当前用户 SID 即 HKCU 别名）
                if (rest.isEmpty()) return null
                val dot = rest.indexOf('\\')
                val head = if (dot >= 0) rest.substring(0, dot) else rest
                val tail = if (dot >= 0) rest.substring(dot + 1) else ""
                when {
                    head.equals(".Default", true) ->
                        if (tail.isEmpty()) null else "HKU\\.Default" to tail
                    head.startsWith("S-1-", true) -> {
                        if (tail.isEmpty()) null else "HKCU" to tail
                    }
                    else -> null
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 值行解析
    // ------------------------------------------------------------------

    /** 数值行 `名=右值` 拆分（名 = `"转义名"` 或 `@`）。 */
    private fun parseNameAndRhs(line: String): Pair<String, String>? {
        if (line.startsWith("@")) {
            if (line.length < 2 || line[1] != '=') return null
            return "@" to line.substring(2).trim()
        }
        if (!line.startsWith("\"")) return null
        var i = 1
        while (i < line.length) {
            val c = line[i]
            if (c == '\\') { i += 2; continue }          // 转义字符跳过
            if (c == '"') break
            i++
        }
        if (i >= line.length) return null                 // 没有闭合引号
        val rawName = line.substring(1, i)
        var j = i + 1
        while (j < line.length && line[j] == ' ') j++
        if (j >= line.length || line[j] != '=') return null
        return unescape(rawName) to line.substring(j + 1).trim()
    }

    /** 右值 → JSON 值对象（JsonRegistry schema）。 */
    private fun parseRhs(name: String, rhs: String): JSONObject? {
        if (rhs == "-") {
            return JSONObject().put("name", name).put("type", "delete")
        }
        if (rhs.startsWith("\"")) {
            val raw = scanQuoted(rhs) ?: return null
            return JSONObject().put("name", name).put("type", "sz")
                .put("data", unescape(raw))
        }
        if (rhs.startsWith("dword:", ignoreCase = true)) {
            val hex = rhs.substring(6).trim()
            val okHex = hex.isNotEmpty() && hex.length <= 8 &&
                hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            if (!okHex) return null
            return JSONObject().put("name", name).put("type", "dword")
                .put("data", hex.toLong(16))
        }
        if (rhs.startsWith("hex(b):", ignoreCase = true)) {
            val v = qwordOf(parseHexBytes(rhs.substring(7)))
            return JSONObject().put("name", name).put("type", "qword").put("data", v)
        }
        if (rhs.startsWith("hex(7):", ignoreCase = true)) {
            val bytes = parseHexBytes(rhs.substring(7))
            val parts = JSONArray()
            decodeUtf16OrAnsi(bytes).split('\u0000')
                .dropLastWhile { it.isEmpty() }
                .forEach { parts.put(it) }
            return JSONObject().put("name", name).put("type", "multi_sz").put("data", parts)
        }
        if (rhs.startsWith("hex(2):", ignoreCase = true)) {
            return JSONObject().put("name", name).put("type", "expand_sz")
                .put("data", decodeUtf16OrAnsi(parseHexBytes(rhs.substring(7))).trimEnd('\u0000'))
        }
        if (rhs.startsWith("hex(1):", ignoreCase = true)) {
            return JSONObject().put("name", name).put("type", "sz")
                .put("data", decodeUtf16OrAnsi(parseHexBytes(rhs.substring(7))).trimEnd('\u0000'))
        }
        if (rhs.startsWith("hex(0):", ignoreCase = true)) {
            return JSONObject().put("name", name).put("type", "none")
        }
        if (rhs.startsWith("hex:", ignoreCase = true)) {
            return JSONObject().put("name", name).put("type", "binary")
                .put("data", hexString(parseHexBytes(rhs.substring(4))))
        }
        if (rhs.startsWith("hex(", ignoreCase = true)) {
            // 未知类型码（REG_LINK 等）：按二进制原样保留，类型信息不丢
            val close = rhs.indexOf(')')
            if (close < 0 || close + 1 >= rhs.length || rhs[close + 1] != ':') return null
            return JSONObject().put("name", name).put("type", "binary")
                .put("data", hexString(parseHexBytes(rhs.substring(close + 2))))
        }
        // wine 内联形态：str(2):"…"（EXPAND_SZ）/ str(7):"a","b"（MULTI_SZ）
        if (rhs.startsWith("str(2):", ignoreCase = true)) {
            val raw = scanQuoted(rhs.substring(7).trim()) ?: return null
            return JSONObject().put("name", name).put("type", "expand_sz")
                .put("data", unescape(raw))
        }
        if (rhs.startsWith("str(7):", ignoreCase = true)) {
            val parts = JSONArray()
            var s = rhs.substring(7).trim()
            while (s.startsWith("\"")) {
                val raw = scanQuoted(s) ?: return null
                parts.put(unescape(raw))
                s = s.substring(raw.length + 2).trim()
                if (s.startsWith(",")) s = s.substring(1).trim()
            }
            return JSONObject().put("name", name).put("type", "multi_sz").put("data", parts)
        }
        return null
    }

    /** 引号串扫描（尊重 `\\` 与 `\"` 转义；返回内部原文）。 */
    private fun scanQuoted(s: String): String? {
        if (!s.startsWith("\"")) return null
        var i = 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\') { i += 2; continue }
            if (c == '"') return s.substring(1, i)
            i++
        }
        return null
    }

    /**
     * 转义解码（wine server/registry.c 同源）：`\\`→`\`、`\"`→`"`、
     * `\xHH`→原始字节；其余 `\c` 保持原样（Windows regedit 语义）。
     * 输出经字节汇合后按 UTF-8 还原 —— 与 [JsonRegistry] 的
     * escapeRegText 编码完美互逆（中文等多字节字符经 \xHH 序列不损）。
     */
    private fun unescape(s: String): String {
        val out = java.io.ByteArrayOutputStream(s.length + 8)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\') {
                val bytes = c.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes)
                i++
                continue
            }
            if (i + 1 >= s.length) {                     // 尾部孤立反斜杠
                out.write('\\'.code); i++; continue
            }
            when (val n = s[i + 1]) {
                '\\' -> { out.write('\\'.code); i += 2 }
                '"' -> { out.write('"'.code); i += 2 }
                'x', 'X' -> {
                    var j = i + 2
                    var val_ = 0
                    var digits = 0
                    while (j < s.length && digits < 2) {
                        val d = s[j].digitToIntOrNull(16) ?: break
                        val_ = (val_ shl 4) or d
                        digits++; j++
                    }
                    if (digits > 0) {
                        out.write(val_ and 0xFF)
                        i = j
                    } else {
                        out.write('\\'.code); i++       // `\x` 非十六进制：原样
                    }
                }
                else -> {                                // `\c` 未知转义：原样保留
                    out.write('\\'.code)
                    val bytes = n.toString().toByteArray(Charsets.UTF_8)
                    out.write(bytes)
                    i += 2
                }
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** hex 数据列（`de,ad,be,ef` 形态，容忍空格/空段/尾逗号）→ 字节表。 */
    private fun parseHexBytes(s: String): List<Int> {
        val out = ArrayList<Int>(s.length / 3 + 1)
        for (tok in s.split(',')) {
            val t = tok.trim()
            if (t.isEmpty()) continue
            val v = t.toIntOrNull(16) ?: continue
            out.add(v and 0xFF)
        }
        return out
    }

    /** hex(2)/hex(7)/hex(1) 的字节流 → 字符串（UTF-16LE 探测，否则 ANSI）。 */
    private fun decodeUtf16OrAnsi(bytes: List<Int>): String {
        if (bytes.isEmpty()) return ""
        val even = bytes.size % 2 == 0
        val looksUtf16 = even && (1 until bytes.size step 2).all { bytes[it] == 0 } &&
            bytes[0] != 0
        return if (looksUtf16) {
            val padded = if (even) bytes else bytes + 0
            val chars = StringBuilder(padded.size / 2)
            var k = 0
            while (k + 1 < padded.size) {
                chars.append(((padded[k + 1] shl 8) or padded[k]).toChar())
                k += 2
            }
            chars.toString()
        } else {
            val arr = ByteArray(bytes.size) { idx -> bytes[idx].toByte() }
            String(arr, Charsets.UTF_8)
        }
    }

    private fun qwordOf(bytes: List<Int>): Long {
        var v = 0L
        for (k in 7 downTo 0) v = (v shl 8) or ((bytes.getOrElse(k) { 0 }) and 0xFF).toLong()
        return v
    }

    private fun hexString(bytes: List<Int>): String =
        bytes.joinToString("") { it.toString(16).padStart(2, '0').uppercase() }

    /** 尾部连续反斜杠个数（奇数 = hex 折行续行标记）。 */
    private fun trailingBackslashes(s: String): Int {
        var n = 0
        var i = s.length - 1
        while (i >= 0 && s[i] == '\\') { n++; i-- }
        return n
    }
}
