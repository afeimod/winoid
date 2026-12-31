package com.winoid.desktop

import org.json.JSONObject

/** Android GPU and Bionic modes apply paired GL 3.3 / GLSL 330 overrides. */
internal object MinecraftRendererConfig {
    fun mode(requested: String) = when (requested) {
        "android", "android-compat", "zink", "gles-system", "zink-system", "zink-custom" -> requested
        "software" -> "software"
        else -> "android"
    }

    fun usesBionic(mode: String) = mode in listOf("gles-system", "zink-system", "zink-custom")
    fun usesGpu(mode: String) = mode in listOf("android", "android-compat", "zink") || usesBionic(mode)
    fun bionicBackend(mode: String) = when (mode) {
        "gles-system" -> "gles"
        "zink-system" -> "zink"
        "zink-custom" -> "zink-custom"
        else -> throw IllegalArgumentException("gpu_backend_invalid")
    }
    fun hostBackend(mode: String) = when {
        usesBionic(mode) -> mode
        mode == "zink" -> "zink-turnip"
        usesGpu(mode) -> "kgsl"
        else -> "none"
    }
    fun systemDriver(mode: String) = when {
        mode == "gles-system" -> "android-system-egl-gles"
        mode == "zink-system" -> "android-system-vulkan"
        mode == "zink-custom" -> "bionic-custom-vulkan-adrenotools"
        mode == "zink" -> "mesa-zink-turnip-kgsl"
        usesGpu(mode) -> "mesa-freedreno-kgsl"
        else -> "none"
    }

    fun libraryDirectories(mode: String, graphics: String): List<String> =
        (if (usesGpu(mode) && !usesBionic(mode)) listOf("$graphics/mesa/lib") else emptyList()) + "$graphics/lib"

    /** The host integration test reads the same asset; driver selection cannot drift. */
    fun environment(config: JSONObject, requestedMode: String, graphics: String, cache: String): Map<String, String> {
        val selected = mode(requestedMode)
        val replacements = mapOf("GRAPHICS" to graphics, "CACHE" to cache)
        return buildMap {
            for (section in listOf(config.getJSONObject("common"), config.getJSONObject("modes").getJSONObject(selected))) {
                for (key in section.keys()) {
                    var value = section.getString(key)
                    for ((name, path) in replacements) value = value.replace("\${" + name + "}", path)
                    put(key, value)
                }
            }
        }
    }
}
