package com.winoid.desktop

import java.io.File

/** Check the actual DT_NEEDED closure using the child process's search order. */
internal object GpuDriverDependencies {
    private val system = setOf("libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
        "libnativewindow.so", "libvulkan.so", "libsync.so", "libEGL.so", "libGLESv2.so")
    fun check(primary: File, directories: List<File>) {
        val visited = mutableSetOf<String>()
        fun visit(file: File) {
            if (!visited.add(file.canonicalPath)) return
            require(visited.size <= 128) { "gpu_driver_dependency_limit" }
            for (name in GpuDriverElf.inspect(file.readBytes()).needed) {
                require(name.matches(Regex("[A-Za-z0-9_.+-]+"))) { "gpu_driver_dependency_invalid" }
                if (name in system) continue
                val dependency = directories.asSequence().map { File(it, name) }.firstOrNull { it.isFile }
                    ?: throw IllegalArgumentException("gpu_driver_dependency_missing: $name (required by "+file.name+")")
                visit(dependency)
            }
        }
        visit(primary)
    }
}
