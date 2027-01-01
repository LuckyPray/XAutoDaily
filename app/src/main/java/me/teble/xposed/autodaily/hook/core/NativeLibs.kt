package me.teble.xposed.autodaily.hook.core

import java.io.File

internal object NativeLibs {
    @Volatile
    private var nativeDir: File? = null

    fun register(dir: File) {
        nativeDir = dir
    }

    fun pathOf(name: String): File? {
        val dir = nativeDir ?: return null
        val so = File(dir, "lib$name.so")
        return so.takeIf { it.isFile && it.canRead() }
    }
}
