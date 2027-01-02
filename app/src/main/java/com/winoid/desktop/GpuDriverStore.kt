package com.winoid.desktop

import android.content.Context
import android.os.Build
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Optional per-app Bionic Vulkan driver installed in private storage. */
internal object GpuDriverStore {
    private fun repository(context: Context): GpuDriverRepository {
        val repository = GpuDriverRepository(File(Arm64Environment.base(context), "gpu-drivers"), Build.VERSION.SDK_INT)
        if (Build.VERSION.SDK_INT >= 28) {
            val bundled = JSONObject(context.assets.open("gpu-wrapper/builtin.json").bufferedReader().use { it.readText() })
            repository.ensureBundled(bundled.getString("archiveSha256"), bundled.getString("librarySha256"),
                bundled.getString("name")) { context.assets.open("gpu-wrapper/builtin.tzst") }
        }
        return repository
    }
    private fun missingLibraries(context: Context) = listOf("libadrenotools.so", "libhook_impl.so", "libmain_hook.so",
        "libwinoid_vulkan.so", "libwinoid_zink.so", "libwinoid_linux_gpu.so")
        .filter { !File(context.applicationInfo.nativeLibraryDir, it).isFile }
    @Synchronized fun state(context: Context): JSONObject {
        val missing = missingLibraries(context)
        val state = repository(context).state()
        val drivers = JSONArray().put(JSONObject().put("id", "system").put("loader", "system")
            .put("name", "Android 原生驱动 / Android native driver").put("library", "Vulkan / GLES").put("builtIn", true))
        val installed = state.getJSONArray("drivers")
        for (index in 0 until installed.length()) drivers.put(installed.getJSONObject(index))
        state.put("drivers", drivers)
        if (state.isNull("selectedId")) state.put("selectedId", "system").put("loader", "system")
            .put("name", "Android 原生驱动 / Android native driver")
        return state.put("adrenotoolsReady", Build.VERSION.SDK_INT >= 28 && missing.isEmpty())
            .put("minApi", 28).put("deviceApi", Build.VERSION.SDK_INT).put("missingLibraries", JSONArray(missing))
    }
    @Synchronized fun customDriver(context: Context): File? {
        return selection(context)?.file
    }
    @Synchronized fun selection(context: Context): GpuDriverRepository.Selection? {
        require(Build.VERSION.SDK_INT >= 28) { "gpu_driver_android_version" }
        require(missingLibraries(context).isEmpty()) { "gpu_driver_loader_missing" }
        return repository(context).selection()
    }
    @Synchronized fun wineSelection(context: Context): GpuDriverRepository.Selection? = repository(context).selection()
    @Synchronized fun wineWrapper(context: Context): GpuDriverRepository.Selection {
        val repository = repository(context)
        val bundled = JSONObject(context.assets.open("gpu-wrapper/builtin.json").bufferedReader().use { it.readText() })
        return repository.installedSelection(bundled.getString("archiveSha256").take(32))
    }
    @Synchronized fun select(context: Context, id: String): JSONObject {
        repository(context).select(id)
        return state(context)
    }
    @Synchronized fun install(context: Context, uri: Uri): JSONObject {
        context.contentResolver.openInputStream(uri)?.use { repository(context).install(it) }
            ?: throw IllegalArgumentException("gpu_driver_read_failed")
        return state(context)
    }
}
