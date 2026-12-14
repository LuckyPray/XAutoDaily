package me.teble.xposed.autodaily.utils

import android.content.Context
import cn.hutool.core.io.FileUtil
import cn.hutool.core.io.IoUtil
import me.teble.xposed.autodaily.hook.base.moduleClassLoader
import me.teble.xposed.autodaily.hook.base.modulePath
import me.teble.xposed.autodaily.hook.core.NativeLibs
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

object NativeUtil {

    private val is64Bit: Boolean
        get() {
            val clazz = Class.forName("dalvik.system.VMRuntime")
            return clazz.invoke("getRuntime")!!.invoke("is64Bit") as Boolean
        }

    private fun getLibFilePath(name: String): String {
        return if (is64Bit) "lib/arm64-v8a/lib${name}.so" else "lib/armeabi-v7a/lib$name.so"
    }

    private fun openLibStream(soPath: String): InputStream {
        moduleClassLoader.getResourceAsStream(soPath)?.let { return it }
        if (modulePath.isNotEmpty()) {
            val zip = ZipFile(modulePath)
            val entry = zip.getEntry(soPath)
            if (entry != null) {
                val raw = zip.getInputStream(entry)
                return object : java.io.FilterInputStream(raw) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            zip.close()
                        }
                    }
                }
            }
            zip.close()
        }
        error("Native library entry not found: $soPath")
    }

    fun getNativeLibrary(context: Context, libName: String): File {
        NativeLibs.pathOf(libName)?.let { preExtracted ->
            LogUtil.i("使用预解压so文件 -> ${preExtracted.path}")
            return preExtracted
        }
        val soDir = File(context.filesDir, "xa_lib")
        if (soDir.isFile) {
            soDir.delete()
        }
        if (!soDir.exists()) {
            soDir.mkdirs()
        }
        val soPath = getLibFilePath(libName)
        val soFile = File(soDir, libName)
        val libStream = BufferedInputStream(openLibStream(soPath))
        val tmpSoFile = File(soDir, "$libName.tmp")
        try {
            FileUtil.writeFromStream(libStream, tmpSoFile)
            if (!soFile.exists()) {
                LogUtil.i("so文件不存在，正在尝试加载")
                tmpSoFile.renameTo(soFile)
                soFile.setReadOnly()
            } else {
                val oldStream = FileUtil.getInputStream(soFile)
                val newStream = FileUtil.getInputStream(tmpSoFile)
                if (!IoUtil.contentEquals(oldStream, newStream)) {
                    LogUtil.i("so文件版本存在更新，正在重新加载")
                    soFile.setWritable(true)
                    soFile.delete()
                    tmpSoFile.renameTo(soFile)
                    soFile.setReadOnly()
                }
            }
            LogUtil.i("加载so文件成功 -> ${soFile.path}")
            return soFile
        } catch (e: Exception) {
            LogUtil.e(e)
            throw e
        } finally {
            if (tmpSoFile.exists()) {
                tmpSoFile.delete()
            }
        }
    }
}