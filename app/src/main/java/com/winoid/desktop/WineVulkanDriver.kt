package com.winoid.desktop

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Vulkan is selected independently of Wine's OpenGL transport. */
internal object WineVulkanDriver {
    data class Prepared(val directory: File?, val state: JSONObject)
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    internal fun source(requested: String, renderer: String): String = if (requested != "renderer") requested else when (renderer) {
        "software" -> "software"
        "gles-system", "zink-system" -> "system"
        "zink-custom" -> "custom"
        else -> "turnip"
    }

    internal fun manifest(directory: File, library: File, guestLibrary: String): JSONObject {
        val supplied = directory.walkTopDown().maxDepth(5).filter { it.isFile && it.extension == "json" && it.length() <= 65536 }.mapNotNull { file ->
            runCatching { JSONObject(file.readText()) }.getOrNull()?.takeIf {
                it.optJSONObject("ICD")?.optString("library_path")?.substringAfterLast('/') == library.name
            }
        }.firstOrNull() ?: JSONObject().put("file_format_version", "1.0.0")
            .put("ICD", JSONObject().put("api_version", "1.0.0"))
        supplied.getJSONObject("ICD").put("library_path", guestLibrary)
        return supplied
    }

    internal fun needsWrapper(loader: String, info: GpuDriverElf.Info): Boolean =
        loader != "wrapper" && info.needed.none { it.startsWith("libxcb") || it.startsWith("libX11") } &&
            "vkCreateXcbSurfaceKHR" !in info.exports && "vkCreateXlibSurfaceKHR" !in info.exports

    fun prepare(context: Context, game: File, session: File, renderer: String, bionic: Boolean = false): Prepared {
        val environment = WineGlobalSettings.state(context).getJSONObject("settings").getJSONObject("environment")
        val source = source(environment.optString("WINOID_WINE_VULKAN", "renderer"), renderer)
        val customIcd = environment.optString("WINOID_WINE_VULKAN_ICD")
        val values = linkedMapOf("WINOID_WINE_VULKAN_SOURCE" to source)
        val state = JSONObject().put("source", source).put("libc", if (bionic) "bionic" else "glibc")
        var directory: File? = null
        if (customIcd.isNotEmpty()) {
            values["WINOID_WINE_VULKAN_ICD"] = customIcd
            state.put("icd", customIcd)
        } else if (bionic && source in listOf("system", "custom")) {
            val selected = if (source == "custom") GpuDriverStore.wineSelection(context) else null
            val bridge = listOf("share/vulkan/icd.d/sysvk_icd.json", "lib/sysvk_icd.json").map { File(game, it) }.firstOrNull { it.isFile }
            if (source == "system" && bridge != null) {
                values["WINOID_WINE_VULKAN_ICD"] = bridge.path
            } else if (source == "system" || selected != null) {
                val info = selected?.let { GpuDriverElf.inspect(it.file.readBytes(), bionicOnly = true) }
                val wrap = selected == null || needsWrapper(selected.loader, info!!)
                val driver = if (wrap) GpuDriverStore.wineWrapper(context) else selected!!
                directory = driver.file.parentFile!!
                val icd = File(session, "wine-icd.json")
                icd.writeText(manifest(driver.packageDirectory, driver.file, driver.file.path).toString())
                values["WINOID_WINE_VULKAN_ICD"] = icd.path
                val paths = mutableListOf(directory.path)
                if (wrap || driver.loader == "wrapper") {
                    paths += GpuDriverSupport.prepare(context).path
                    val native = context.applicationInfo.nativeLibraryDir
                    values["WINOID_WINE_DRIVER_PRELOAD"] = File(native, "libadrenotools.so").path
                    values["ADRENOTOOLS_HOOKS_PATH"] = "$native/"
                    if (wrap && selected != null) {
                        paths += selected.file.parentFile!!.path
                        values["ADRENOTOOLS_DRIVER_PATH"] = selected.file.parentFile!!.path + "/"
                        values["ADRENOTOOLS_DRIVER_NAME"] = selected.file.name
                    }
                }
                values["WINOID_WINE_DRIVER_LIBRARY_PATH"] = paths.distinct().joinToString(":")
                state.put("route", if (wrap) "wrapper" else driver.loader).put("icd", icd.path)
                    .put("library", selected?.file?.name ?: driver.file.name)
            }
        } else if (source == "custom") {
            val selected = GpuDriverStore.wineSelection(context)
            if (selected != null) {
                directory = selected.file.parentFile!!
                val library = "/opt/winoid/wine-driver/" + selected.file.name
                File(session, "wine-icd.json").writeText(manifest(selected.packageDirectory, selected.file, library).toString())
                values["WINOID_WINE_VULKAN_ICD"] = "/run/winoid-gpu/wine-icd.json"
                values["WINOID_WINE_DRIVER_LIBRARY_PATH"] = "/opt/winoid/wine-driver"
                state.put("loader", selected.loader).put("library", selected.file.name).put("sha256", selected.sha256)
            }
        } else if (source == "system") {
            // A package can provide a system-Vulkan bridge matching its libc.
            // Never substitute the bundled Turnip ICD when that bridge is absent.
            val bridge = listOf("share/vulkan/icd.d/sysvk_icd.json", "lib/sysvk_icd.json").firstOrNull { File(game, it).isFile }
            if (bridge != null) values["WINOID_WINE_VULKAN_ICD"] = "/app/$bridge"
        }
        File(session, "wine-vulkan.conf").writeText(values.entries.joinToString("\n", postfix = "\n") {
            "export " + it.key + "=" + quote(it.value)
        })
        return Prepared(directory, state)
    }
}
