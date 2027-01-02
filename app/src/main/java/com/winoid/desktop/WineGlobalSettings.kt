package com.winoid.desktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal object WineGlobalSettings {
    private fun catalog(context: Context) = JSONObject(context.assets.open("wine-global/catalog.json").bufferedReader().use { it.readText() })
    private fun preferences(context: Context) = context.getSharedPreferences("wine-global", Context.MODE_PRIVATE)
    private fun strings(values: JSONArray) = (0 until values.length()).map { values.getString(it) }
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun displaySize(value: String): Pair<Int, Int>? {
        if (!value.matches(Regex("[1-9][0-9]{2,3}x[1-9][0-9]{2,3}"))) return null
        val (width, height) = value.split('x').map(String::toInt)
        return (width to height).takeIf { width in 640..MinecraftDisplayConfig.MAX_WIDTH && height in 360..MinecraftDisplayConfig.MAX_HEIGHT }
    }

    fun state(context: Context): JSONObject {
        return resolve(catalog(context), JSONObject(preferences(context).getString("settings", "{}")!!))
    }

    internal fun resolve(catalog: JSONObject, saved: JSONObject): JSONObject {
        val settings = JSONObject(catalog.getJSONObject("defaults").toString())
        for (key in settings.keys().asSequence().toList()) if (saved.has(key)) {
            if (key == "resolution") {
                val value = saved.optString(key)
                if (value == "auto" || displaySize(value) != null) settings.put(key, value)
                continue
            }
            val allowed = when (key) {
                "graphics" -> listOf("dxvk", "wined3d")
                "translator" -> listOf("builtin", "fexcore", "wowbox64")
                "locale" -> strings(catalog.getJSONArray("locales"))
                "fonts" -> emptyList()
                else -> strings(catalog.getJSONObject("components").getJSONArray(key)) +
                    if (key in listOf("wined3d", "vkd3d")) listOf("builtin") else emptyList()
            }
            if (key == "fonts" && saved.get(key) is Boolean || saved.optString(key) in allowed) settings.put(key, saved.get(key))
        }
        val environment = JSONObject(catalog.getJSONObject("environment").toString())
        saved.optJSONObject("environment")?.let { overrides ->
            for (key in overrides.keys()) if (environment.has(key)) {
                val choices = catalog.getJSONObject("choices").optJSONArray(key)
                if (choices == null || overrides.optString(key) in strings(choices)) environment.put(key, overrides.getString(key))
            }
        }
        settings.put("environment", environment)
        return JSONObject().put("catalog", catalog).put("settings", settings)
    }

    fun save(context: Context, value: JSONObject): JSONObject {
        val catalog = catalog(context)
        val defaults = catalog.getJSONObject("defaults")
        require(value.keys().asSequence().toSet() == defaults.keys().asSequence().toSet() + "environment") { "wine_invalid_settings" }
        require(value.getString("graphics") in listOf("dxvk", "wined3d")) { "wine_invalid_settings" }
        require(value.getString("translator") in listOf("builtin", "fexcore", "wowbox64")) { "wine_invalid_settings" }
        require(value.getString("locale") in strings(catalog.getJSONArray("locales"))) { "wine_invalid_settings" }
        value.getBoolean("fonts")
        require(value.getString("resolution") == "auto" || displaySize(value.getString("resolution")) != null) { "wine_invalid_resolution" }
        for (kind in listOf("dxvk", "wined3d", "vkd3d", "fexcore", "wowbox64")) {
            val allowed = strings(catalog.getJSONObject("components").getJSONArray(kind)) +
                if (kind in listOf("wined3d", "vkd3d")) listOf("builtin") else emptyList()
            require(value.getString(kind) in allowed) { "wine_invalid_settings" }
        }
        val environment = value.getJSONObject("environment")
        require(environment.keys().asSequence().toSet() == catalog.getJSONObject("environment").keys().asSequence().toSet()) { "wine_invalid_settings" }
        for (key in environment.keys()) {
            val content = environment.getString(key)
            require(content.length <= 1024 && content.none { it == '\u0000' || it == '\n' || it == '\r' }) { "wine_invalid_settings" }
            catalog.getJSONObject("choices").optJSONArray(key)?.let { options ->
                require(content in strings(options)) { "wine_invalid_settings" }
            }
        }
        check(preferences(context).edit().putString("settings", value.toString()).commit())
        return state(context)
    }

    private fun loaders(game: File) = game.walkTopDown().maxDepth(8).onEnter { it.name != ".winoid-wine" }.filter {
        it.isFile && it.name in listOf("wine", "wine64") &&
            (it.parentFile?.name == "bin" || it.parentFile?.name?.endsWith("-unix") == true)
    }.map { it.relativeTo(game).invariantSeparatorsPath }.sortedWith(compareByDescending<String> { it.length }.thenBy { it }).toList()

    fun isWine(game: File) = BionicWineEnvironment.declared(game) || loaders(game).isNotEmpty()

    data class Prepared(val root: File, val entry: String, val size: Pair<Int, Int>?, val graphics: String)

    fun prepare(context: Context, game: File, session: File, entry: String): Prepared? {
        val loaderPaths = loaders(game)
        val bionic = BionicWineEnvironment.declared(game)
        if (loaderPaths.isEmpty() && !bionic) return null
        val state = state(context)
        val catalog = state.getJSONObject("catalog")
        val settings = state.getJSONObject("settings")
        val pin = catalog.getString("sha256")
        val global = File(Arm64Environment.base(context), "wine-global/$pin")
        if (!File(global, ".ready").isFile) {
            val stage = File(global.parentFile, "stage")
            LinuxRuntimeImage.deleteTree(stage)
            check(stage.mkdirs())
            try {
                val archive = File(stage, "payload.zip")
                context.assets.open("wine-global/payload.zip").use { input -> archive.outputStream().use { input.copyTo(it) } }
                val hash = MessageDigest.getInstance("SHA-256")
                archive.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) { val count = input.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) }
                }
                require(hash.digest().joinToString("") { "%02x".format(it) } == pin) { "wine_invalid_assets" }
                var total = 0L
                ZipInputStream(archive.inputStream().buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        require(LinuxApeConfig.safePath(entry.name)) { "wine_invalid_assets" }
                        val target = File(stage, entry.name)
                        require(!target.exists() && target.canonicalPath.startsWith(stage.canonicalPath + "/"))
                        target.parentFile!!.mkdirs()
                        target.outputStream().use { output ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                val count = zip.read(buffer); if (count < 0) break
                                total += count; require(total <= 2L * 1024 * 1024 * 1024)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
                archive.delete()
                File(stage, "fonts.conf").writeText("""<?xml version="1.0"?><!DOCTYPE fontconfig SYSTEM "fonts.dtd"><fontconfig><dir prefix="relative">fonts</dir><dir>/app/fonts</dir><dir>/usr/share/fonts</dir><cachedir prefix="xdg">fontconfig</cachedir></fontconfig>""")
                File(stage, ".ready").writeText(pin)
                LinuxRuntimeImage.deleteTree(global)
                check(stage.renameTo(global))
                global.parentFile!!.listFiles().orEmpty().filter {
                    it != global && it.name.matches(Regex("[a-f0-9]{64}"))
                }.forEach(LinuxRuntimeImage::deleteTree)
            } finally { LinuxRuntimeImage.deleteTree(stage) }
        }
        val graphics = settings.getString("graphics")
        val translator = settings.getString("translator")
        val overrides = mutableListOf("mscoree,mshtml,winemenubuilder.exe=")
        val d3dVersion = settings.getString(graphics)
        val d3d = File(global, "components/$graphics/$d3dVersion")
        val managedD3d = listOf("d3d8", "d3d9", "d3d10", "d3d10_1", "d3d10core", "d3d11", "dxgi", "wined3d", "ddraw")
        for (name in managedD3d) {
            val native = d3d.walkTopDown().any { it.isFile && it.name == "$name.dll" }
            overrides += name + if (native) "=n,b" else "=b"
        }
        val vkd3d = settings.getString("vkd3d")
        overrides += "d3d12,d3d12core=" + if (vkd3d == "builtin") "b" else "n,b"
        val values = linkedMapOf(
            "WINOID_WINE_LOCALE" to settings.getString("locale"),
            "WINOID_WINE_GRAPHICS" to graphics, "WINOID_WINE_D3D_VERSION" to d3dVersion,
            "WINOID_WINE_VKD3D" to vkd3d, "WINOID_WINE_TRANSLATOR" to translator,
            "WINOID_WINE_FEX_VERSION" to settings.getString("fexcore"),
            "WINOID_WINE_TRANSLATOR_VERSION" to if (translator == "builtin") "builtin" else settings.getString(translator),
            "WINOID_WINE_CPU" to if (translator == "wowbox64") "wowbox64.dll" else "libwow64fex.dll",
            "WINOID_WINE_FONTS" to if (settings.getBoolean("fonts")) "1" else "0",
            "WINOID_WINE_FONT_FAMILY" to "Sarasa Mono SC",
            "WINOID_WINE_OVERRIDES" to overrides.joinToString(";"))
        val environment = settings.getJSONObject("environment")
        for (key in environment.keys().asSequence().sorted()) values[key] = environment.getString(key)
        var configuration = values.entries.joinToString("\n", postfix = "\n") { "export " + it.key + "=" + quote(it.value) }
        configuration += "export WINOID_WINE_REVISION=" + quote(digest((pin + game.name + configuration).toByteArray())) + "\n"
        File(session, "wine-global.conf").writeText(configuration)
        if (bionic) {
            upgradeBionicScripts(game, global)
            val bin = File(game, ".winoid-wine/bin").apply { mkdirs() }
            val runtime = File(context.filesDir, "rootfs/usr/opt")
            val real = File(runtime, "lib/wine/aarch64-unix/wine").takeIf { it.isFile } ?: File(runtime, "bin/wine")
            File(bin, "wine").apply {
                writeText("#!/system/bin/sh\nexec /system/bin/sh " + quote(File(global, "loader.sh").path) + " " + quote(real.path) + " \"\$@\"\n")
                check(setExecutable(true, true))
            }
            val flock = File(bin, "flock")
            val helper = File(context.applicationInfo.nativeLibraryDir, "libwinoid_wine_flock.so").path
            if (!java.nio.file.Files.isSymbolicLink(flock.toPath()) || java.nio.file.Files.readSymbolicLink(flock.toPath()).toString() != helper) {
                java.nio.file.Files.deleteIfExists(flock.toPath())
                android.system.Os.symlink(helper, flock.path)
            }
        } else upgradeBundledScripts(game, global)
        return Prepared(global, if (bionic) entry else installLaunchers(game, entry), displaySize(settings.getString("resolution")), graphics)
    }

    internal fun upgradeBionicScripts(game: File, global: File) {
        for ((sourceName, targetName) in listOf("bionic-start.sh" to "start.sh",
            "bionic-graphics.sh" to "bionic-graphics.sh", "wine-launch.sh" to "launch.sh")) {
            val source = File(global, sourceName)
            if (source.isFile) File(game, targetName).apply {
                writeText(source.readText())
                check(setExecutable(true, true))
            }
        }
    }

    internal fun upgradeBundledScripts(game: File, global: File) {
        val start = File(game, "start.sh")
        val launch = File(game, "launch.sh")
        if (!start.isFile || !launch.isFile || start.length() > 256 * 1024 || launch.length() > 256 * 1024) return
        if (!start.readText().contains("export WINOID_WINE_GL=") || !launch.readText().contains("WINE_PROGRAM=wfm.exe")) return
        for (name in listOf("start.sh", "launch.sh", "proton-start.sh")) {
            val source = File(global, "wine-$name")
            val target = File(game, name)
            if (source.isFile && target.isFile) {
                target.writeText(source.readText())
                check(target.setExecutable(true, true))
            }
        }
    }

    internal fun installLaunchers(game: File, entry: String): String {
        val loaderPaths = loaders(game)
        val wrappers = loaderPaths.mapIndexed { index, path -> path to ".winoid-wine/loader-$index" }.toMap()
        for ((path, wrapperPath) in wrappers) {
            val wrapper = File(game, wrapperPath)
            wrapper.parentFile!!.mkdirs()
            wrapper.writeText("#!/bin/sh\nexec /bin/sh \"\$WINOID_WINE_GLOBAL/loader.sh\" " + quote("/app/$path") + " \"\$@\"\n")
            check(wrapper.setExecutable(true, true))
        }
        for (name in listOf("wine", "wine64")) {
            val path = loaderPaths.firstOrNull { File(it).name == name } ?: continue
            val command = File(game, ".winoid-wine/bin/$name")
            command.parentFile!!.mkdirs()
            command.writeText("#!/bin/sh\nexec /bin/sh \"\$WINOID_WINE_GLOBAL/loader.sh\" " + quote("/app/$path") + " \"\$@\"\n")
            check(command.setExecutable(true, true))
        }
        for (script in game.walkTopDown().maxDepth(8).onEnter { it.name !in listOf(".winoid-wine", "notices") }.filter { it.isFile && (it.extension == "sh" || it.relativeTo(game).invariantSeparatorsPath == entry) && it.length() <= 256 * 1024 }) {
            val original = script.readText()
            if (!original.startsWith("#!") || !original.lineSequence().first().contains("sh")) continue
            var updated = original
            for ((path, wrapper) in wrappers) updated = updated.replace(path, wrapper)
            // Upgrade already installed Wine/Proton APEs as well as new packages.
            updated = updated.replace("WINE_DESKTOP=1024x720", "WINE_DESKTOP=\"\${WINOID_WINE_DESKTOP:-1024x720}\"")
            if (updated != original) script.writeText(updated)
        }
        return wrappers[entry] ?: entry
    }
}
