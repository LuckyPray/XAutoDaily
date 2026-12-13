package me.teble.xposed.autodaily.hook.loader.zygisk

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.annotation.Keep
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.hook.ModuleEntry
import me.teble.xposed.autodaily.hook.base.modulePath
import me.teble.xposed.autodaily.hook.core.HookEngineManager
import me.teble.xposed.autodaily.hook.core.InjectionGuard
import me.teble.xposed.autodaily.hook.core.NativeLibs
import me.teble.xposed.autodaily.hook.core.hookAfter
import me.teble.xposed.autodaily.hook.enums.QQTypeEnum
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

@Keep
object ZygiskEntry {

    private const val TAG = "XALog-Zygisk"

    @JvmStatic
    private external fun nativeArtInit(): Boolean

    @JvmStatic
    private external fun nativeLog(priority: Int, tag: String, msg: String)

    @JvmStatic
    private external fun nativeIsDebugLogging(): Boolean

    private val debugLogging by lazy { runCatching { nativeIsDebugLogging() }.getOrDefault(false) }

    fun log(priority: Int, tag: String, msg: String, t: Throwable? = null) {
        if (priority < Log.INFO && !debugLogging) return
        val text = if (t == null) msg else "$msg\n${Log.getStackTraceString(t)}"
        Log.println(priority, tag, text)
        runCatching { nativeLog(priority, tag, text) }
    }

    private fun nativeLogInfo(tag: String, msg: String) = log(Log.INFO, tag, msg)

    @JvmStatic
    @Keep
    fun init(processName: String, dataDir: String, apkPath: String) {
        val pkg = processName.substringBefore(':')
        if (!QQTypeEnum.contain(pkg)) return
        if (Build.VERSION.SDK_INT !in 33..37) {
            log(Log.ERROR, TAG, "Unsupported Android API ${Build.VERSION.SDK_INT}; Zygisk requires Android 13–17")
            return
        }

        if (!InjectionGuard.tryAcquire(InjectionGuard.MODE_ZYGISK)) {
            nativeLogInfo(TAG, "init blocked: ${InjectionGuard.activeMode()} already active")
            Log.w(TAG, "Zygisk init blocked, another injection mode is already active")
            return
        }

        try {
            modulePath = apkPath
            nativeLogInfo(TAG, "init: $processName module=${BuildConfig.VERSION_NAME} (zygisk mode claimed)")

            val nativeDir = prepareNativeLibs(apkPath, dataDir)
            NativeLibs.register(nativeDir)

            if (!nativeArtInit()) {
                Log.e(TAG, "nativeArtInit failed, abort")
                nativeLogInfo(TAG, "nativeArtInit failed, abort")
                return
            }

            if (HookEngineManager.isInitialized) return
            HookEngineManager.engine = ZygiskHookEngine()

            installHostBootstrap(pkg, apkPath, processName)
            Log.i(TAG, "ZygiskEntry.init: $processName bootstrap installed (apk=$apkPath)")
            nativeLogInfo(TAG, "init done: $processName")
        } catch (t: Throwable) {
            Log.e(TAG, "ZygiskEntry.init failed", t)
            log(Log.ERROR, TAG, "init failed", t)
        }
    }

    private fun prepareNativeLibs(apkPath: String, dataDir: String): File {
        val outDir = File(dataDir, "files/.xautodaily").apply {
            if (!exists() && !mkdirs()) {
                error("failed to create native library directory: $absolutePath")
            }
            if (!isDirectory) {
                error("native library path is not a directory: $absolutePath")
            }
        }

        val apkFingerprint = readTrimmed(File(outDir, "main.apk.sha256"))
        val libsFingerprint = readTrimmed(File(outDir, "libs.sha256"))
        val libsUpToDate = apkFingerprint != null && apkFingerprint == libsFingerprint

        ZipFile(apkPath).use { zip ->
            val soEntries = zip.entries().asSequence()
                .filter { entry ->
                    !entry.isDirectory &&
                        entry.name.startsWith("lib/arm64-v8a/") &&
                        entry.name.endsWith(".so") &&
                        !entry.name.endsWith("/libxazygisk.so")
                }
                .toList()

            var allOk = true
            soEntries.forEach { entry ->
                val fileName = entry.name.substringAfterLast('/')
                if (fileName.isEmpty() || fileName == "." || fileName == "..") {
                    log(Log.WARN, TAG, "skip invalid native library entry: ${entry.name}")
                    return@forEach
                }

                val outFile = File(outDir, fileName)
                try {
                    if (!libsUpToDate || !outFile.isFile) {
                        extractNativeLibrary(zip, entry, outFile)
                        ensureReadOnly(outFile)
                    }
                } catch (t: Throwable) {
                    allOk = false
                    log(Log.ERROR, TAG, "failed to prepare native library: ${outFile.name}", t)
                }
            }

            if (!libsUpToDate) {
                if (allOk && apkFingerprint != null) {
                    File(outDir, "libs.sha256").writeText(apkFingerprint)
                }

                val wanted = soEntries.mapTo(mutableSetOf()) { it.name.substringAfterLast('/') }
                outDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.extension == "so" && f.name !in wanted) {
                        f.setWritable(true)
                        f.delete()
                    }
                }
            }
        }

        return outDir
    }

    private fun readTrimmed(file: File): String? =
        if (file.isFile) file.readText().trim().takeIf { it.isNotEmpty() } else null

    private fun extractNativeLibrary(
        zip: ZipFile,
        entry: ZipEntry,
        outFile: File,
    ) {
        val tmpFile = File(outFile.parentFile, "${outFile.name}.${Process.myPid()}.tmp")
        try {
            tmpFile.delete()
            zip.getInputStream(entry).use { input ->
                tmpFile.outputStream().use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }

            if (entry.size >= 0 && tmpFile.length() != entry.size) {
                error("extracted size mismatch for ${entry.name}: expected=${entry.size}, actual=${tmpFile.length()}")
            }

            if (outFile.exists()) {
                outFile.setWritable(true)
                if (!outFile.delete()) {
                    error("failed to remove stale native library: ${outFile.absolutePath}")
                }
            }

            if (!tmpFile.renameTo(outFile)) {
                error("failed to replace native library: ${outFile.absolutePath}")
            }
        } finally {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }

    private fun ensureReadOnly(file: File) {
        check(file.isFile) { "native library does not exist: ${file.absolutePath}" }
        check(file.setReadOnly()) { "failed to make native library read-only: ${file.absolutePath}" }
        check(!file.canWrite()) { "native library is still writable: ${file.absolutePath}" }
    }

    @SuppressLint("SoonBlockedPrivateApi", "PrivateApi")
    private fun installHostBootstrap(pkg: String, apkPath: String, processName: String) {
        val loadedApkClass = Class.forName("android.app.LoadedApk")
        val createAppFactory = loadedApkClass.getDeclaredMethod(
            "createAppFactory",
            ApplicationInfo::class.java,
            ClassLoader::class.java,
        )
        createAppFactory.hookAfter { param ->
            if (param.throwable != null) return@hookAfter
            val appInfo = param.args.getOrNull(0) as? ApplicationInfo ?: return@hookAfter
            if (appInfo.packageName != pkg) return@hookAfter
            val factory = param.result ?: return@hookAfter
            installClassLoaderBootstrap(factory, pkg, apkPath, processName)
        }
    }

    private fun installClassLoaderBootstrap(
        factory: Any,
        pkg: String,
        apkPath: String,
        processName: String,
    ) {
        val instantiate = factory.javaClass.getMethod(
            "instantiateClassLoader",
            ClassLoader::class.java,
            ApplicationInfo::class.java,
        )
        instantiate.hookAfter { p2 ->
            if (p2.throwable != null) return@hookAfter
            val hostLoader = p2.result as? ClassLoader ?: return@hookAfter
            ModuleEntry.handleLoadHost(
                packageName = pkg,
                processName = processName,
                classLoader = hostLoader,
                modPath = apkPath,
            )
            log(Log.INFO, TAG, "host bootstrap initialized process=$processName")
        }
    }
}
