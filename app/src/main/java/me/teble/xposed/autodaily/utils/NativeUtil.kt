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

    private fun openLibStream(soPath: String): Pair<ZipFile?, InputStream> {
        moduleClassLoader.getResourceAsStream(soPath)?.let {
            return null to BufferedInputStream(it)
        }
        val apkPath = modulePath
        if (apkPath.isNotEmpty()) {
            val zip = ZipFile(apkPath)
            val entry = zip.getEntry(soPath)
            if (entry != null) {
                return zip to BufferedInputStream(zip.getInputStream(entry))
            }
            zip.close()
        }
        error("Native library not found: $soPath")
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
        val tmpSoFile = File(soDir, "$libName.tmp")
        var zipFile: ZipFile? = null
        try {
            val (openedZip, libStream) = openLibStream(soPath)
            zipFile = openedZip
            libStream.use { input ->
                FileUtil.writeFromStream(input, tmpSoFile)
            }
            if (!soFile.exists()) {
                LogUtil.i("so文件不存在，正在尝试加载")
                tmpSoFile.renameTo(soFile)
            } else {
                val same = FileUtil.getInputStream(soFile).use { oldStream ->
                    FileUtil.getInputStream(tmpSoFile).use { newStream ->
                        IoUtil.contentEquals(oldStream, newStream)
                    }
                }
                if (!same) {
                    LogUtil.i("so文件版本存在更新，正在重新加载")
                    soFile.setWritable(true)
                    soFile.delete()
                    tmpSoFile.renameTo(soFile)
                }
            }
            soFile.setReadOnly()
            LogUtil.i("加载so文件成功 -> ${soFile.path}")
            return soFile
        } catch (e: Exception) {
            LogUtil.e(e)
            throw e
        } finally {
            runCatching { zipFile?.close() }
            if (tmpSoFile.exists()) {
                tmpSoFile.delete()
            }
        }
    }
}
