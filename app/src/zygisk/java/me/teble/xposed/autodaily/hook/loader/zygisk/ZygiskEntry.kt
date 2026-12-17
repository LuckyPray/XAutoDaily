package me.teble.xposed.autodaily.hook.loader.zygisk

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.Context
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
import me.teble.xposed.autodaily.hook.core.Unhook
import me.teble.xposed.autodaily.hook.core.hookAfter
import me.teble.xposed.autodaily.hook.core.hookBefore
import me.teble.xposed.autodaily.hook.enums.QQTypeEnum
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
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
    fun init(processName: String, dataDir: String, apkPath: String, hiddenApiExempted: Boolean) {
        val pkg = processName.substringBefore(':')
        if (pkg != QQTypeEnum.QQ.packageName) return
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

            if (!hiddenApiExempted) {
                runCatching {
                    HiddenApiBypass.addHiddenApiExemptions("L")
                }.onFailure {
                    log(Log.WARN, TAG, "HiddenApiBypass failed (native exemption may still be active)", it)
                }
            }

            if (processName == pkg) {
                val nativeDir = prepareNativeLibs(apkPath, dataDir)
                NativeLibs.register(nativeDir)
            }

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

        ZipFile(apkPath).use { zip ->
            val soEntries = zip.entries().asSequence()
                .filter { entry ->
                    !entry.isDirectory &&
                        entry.name.startsWith("lib/arm64-v8a/") &&
                        entry.name.endsWith(".so") &&
                        !entry.name.endsWith("/libxazygisk.so")
                }
                .toList()

            val wanted = HashSet<String>(soEntries.size)
            soEntries.forEach { entry ->
                val fileName = entry.name.substringAfterLast('/')
                if (fileName.isEmpty() || fileName == "." || fileName == "..") {
                    log(Log.WARN, TAG, "skip invalid native library entry: ${entry.name}")
                    return@forEach
                }
                wanted.add(fileName)

                val outFile = File(outDir, fileName)
                try {
                    if (isNativeLibUpToDate(outFile, entry)) {
                        ensureReadOnly(outFile)
                    } else {
                        extractNativeLibrary(zip, entry, outFile)
                        ensureReadOnly(outFile)
                    }
                } catch (t: Throwable) {
                    log(Log.ERROR, TAG, "failed to prepare native library: ${outFile.name}", t)
                }
            }

            outDir.listFiles()?.forEach { f ->
                if (f.isFile && f.extension == "so" && f.name !in wanted) {
                    f.setWritable(true)
                    f.delete()
                }
            }
        }

        return outDir
    }

    private fun isNativeLibUpToDate(outFile: File, entry: ZipEntry): Boolean {
        if (!outFile.isFile) return false
        val expectedSize = entry.size
        val expectedCrc = entry.crc
        if (expectedSize < 0 || expectedCrc < 0) return false
        if (outFile.length() != expectedSize) return false
        return computeCrc32(outFile) == expectedCrc
    }

    private fun computeCrc32(file: File): Long {
        val crc = CRC32()
        val buf = ByteArray(32 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    private fun extractNativeLibrary(
        zip: ZipFile,
        entry: ZipEntry,
        outFile: File,
    ) {
        val tmpFile = File(outFile.parentFile, "${outFile.name}.${Process.myPid()}.tmp")
        try {
            tmpFile.delete()
            val crc = CRC32()
            val buf = ByteArray(32 * 1024)
            var totalBytes = 0L
            zip.getInputStream(entry).use { input ->
                tmpFile.outputStream().use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        crc.update(buf, 0, n)
                        output.write(buf, 0, n)
                        totalBytes += n
                    }
                    output.flush()
                }
            }

            if (entry.size >= 0 && totalBytes != entry.size) {
                error("extracted size mismatch for ${entry.name}: expected=${entry.size}, actual=$totalBytes")
            }
            if (entry.crc >= 0 && crc.value != entry.crc) {
                error("extracted CRC32 mismatch for ${entry.name}: expected=${entry.crc}, actual=${crc.value}")
            }

            // Set read-only before atomic rename so concurrent host processes never observe a writable .so.
            tmpFile.setReadOnly()
            if (!tmpFile.renameTo(outFile)) {
                if (outFile.exists()) {
                    outFile.setWritable(true)
                    if (!outFile.delete()) {
                        error("failed to remove stale native library: ${outFile.absolutePath}")
                    }
                }
                if (!tmpFile.renameTo(outFile)) {
                    error("failed to replace native library: ${outFile.absolutePath}")
                }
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

    @SuppressLint("SoonBlockedPrivateApi", "PrivateApi", "DiscouragedPrivateApi")
    private fun installHostBootstrap(pkg: String, apkPath: String, processName: String) {
        val hostBootstrapped = AtomicBoolean(false)
        val bootstrapHooks = CopyOnWriteArrayList<Unhook>()

        fun onHostClassLoaderReady(source: String, hostLoader: ClassLoader) {
            if (!hostBootstrapped.compareAndSet(false, true)) return
            bootstrapHooks.forEach { runCatching { it.unhook() } }
            bootstrapHooks.clear()
            log(Log.INFO, TAG, "host ClassLoader captured via $source process=$processName loader=$hostLoader")
            ModuleEntry.handleLoadHost(
                packageName = pkg,
                processName = processName,
                classLoader = hostLoader,
                modPath = apkPath,
            )
            log(Log.INFO, TAG, "host bootstrap initialized process=$processName")
        }

        // 1. Primary: Instrumentation.newApplication(ClassLoader, String, Context)
        // Public SDK method (never hidden, never inlined into LoadedApk.makeApplicationInner),
        // invoked after host ClassLoader creation and before Application.attachBaseContext/onCreate.
        runCatching {
            val newApplication = Instrumentation::class.java.getDeclaredMethod(
                "newApplication",
                ClassLoader::class.java,
                String::class.java,
                Context::class.java,
            )
            val unhook = newApplication.hookBefore { param ->
                val context = param.args.getOrNull(2) as? Context ?: return@hookBefore
                if (context.packageName != pkg) return@hookBefore
                val hostLoader = param.args.getOrNull(0) as? ClassLoader ?: return@hookBefore
                onHostClassLoaderReady("Instrumentation.newApplication", hostLoader)
            }
            if (unhook !== Unhook.NOOP) {
                bootstrapHooks.add(unhook)
            } else {
                log(Log.WARN, TAG, "Instrumentation.newApplication hook unavailable")
            }
        }.onFailure {
            log(Log.WARN, TAG, "failed to hook Instrumentation.newApplication", it)
        }

        // 2. Secondary: LoadedApk.createOrUpdateClassLoaderLocked(List)
        // Large synchronized method (not inlined in boot-framework.oat).
        runCatching {
            val loadedApkClass = Class.forName("android.app.LoadedApk")
            val mPackageNameField = loadedApkClass.getDeclaredField("mPackageName").apply {
                isAccessible = true
            }
            val mClassLoaderField = loadedApkClass.getDeclaredField("mClassLoader").apply {
                isAccessible = true
            }
            val createOrUpdate = loadedApkClass.getDeclaredMethod(
                "createOrUpdateClassLoaderLocked",
                List::class.java,
            )
            val unhook = createOrUpdate.hookAfter { param ->
                if (param.throwable != null) return@hookAfter
                val loadedApk = param.thisObject ?: return@hookAfter
                val loadedPkg = mPackageNameField.get(loadedApk) as? String ?: return@hookAfter
                if (loadedPkg != pkg) return@hookAfter
                val hostLoader = mClassLoaderField.get(loadedApk) as? ClassLoader ?: return@hookAfter
                onHostClassLoaderReady("LoadedApk.createOrUpdateClassLoaderLocked", hostLoader)
            }
            if (unhook !== Unhook.NOOP) {
                bootstrapHooks.add(unhook)
            } else {
                log(Log.WARN, TAG, "LoadedApk.createOrUpdateClassLoaderLocked hook unavailable")
            }
        }.onFailure {
            log(Log.WARN, TAG, "failed to hook LoadedApk.createOrUpdateClassLoaderLocked", it)
        }

        // 3. Tertiary: LoadedApk.createAppFactory -> AppComponentFactory.instantiateClassLoader
        runCatching {
            val loadedApkClass = Class.forName("android.app.LoadedApk")
            val createAppFactory = loadedApkClass.getDeclaredMethod(
                "createAppFactory",
                ApplicationInfo::class.java,
                ClassLoader::class.java,
            )
            val unhook = createAppFactory.hookAfter { param ->
                if (param.throwable != null || hostBootstrapped.get()) return@hookAfter
                val appInfo = param.args.getOrNull(0) as? ApplicationInfo ?: return@hookAfter
                if (appInfo.packageName != pkg) return@hookAfter
                val factory = param.result ?: return@hookAfter
                runCatching {
                    val instantiate = factory.javaClass.getMethod(
                        "instantiateClassLoader",
                        ClassLoader::class.java,
                        ApplicationInfo::class.java,
                    )
                    val innerUnhook = instantiate.hookAfter { p2 ->
                        if (p2.throwable != null) return@hookAfter
                        val info = p2.args.getOrNull(1) as? ApplicationInfo
                        if (info != null && info.packageName != pkg) return@hookAfter
                        val hostLoader = p2.result as? ClassLoader ?: return@hookAfter
                        onHostClassLoaderReady("AppComponentFactory.instantiateClassLoader", hostLoader)
                    }
                    if (innerUnhook !== Unhook.NOOP) {
                        bootstrapHooks.add(innerUnhook)
                    }
                }.onFailure {
                    log(Log.WARN, TAG, "failed to hook instantiateClassLoader", it)
                }
            }
            if (unhook !== Unhook.NOOP) {
                bootstrapHooks.add(unhook)
            }
        }.onFailure {
            log(Log.WARN, TAG, "failed to hook LoadedApk.createAppFactory", it)
        }

        // 4. Final safety net: Instrumentation.callApplicationOnCreate(Application)
        // Guarantees host initialization runs before Application.onCreate() even if
        // TinkerStartupHook or BaseApplicationImpl.onCreate hook could not trigger.
        runCatching {
            val callAppOnCreate = Instrumentation::class.java.getDeclaredMethod(
                "callApplicationOnCreate",
                Application::class.java,
            )
            val appOnCreateHooks = CopyOnWriteArrayList<Unhook>()
            val beforeUnhook = callAppOnCreate.hookBefore { param ->
                val app = param.args.getOrNull(0) as? Application ?: return@hookBefore
                val appPkg = app.packageName ?: app.applicationInfo?.packageName
                if (appPkg != pkg) return@hookBefore
                ModuleEntry.ensureHostInitialized(
                    application = app,
                    packageName = pkg,
                    processName = processName,
                    modPath = apkPath,
                )
            }
            val afterUnhook = callAppOnCreate.hookAfter { param ->
                val app = param.args.getOrNull(0) as? Application ?: return@hookAfter
                val appPkg = app.packageName ?: app.applicationInfo?.packageName
                if (appPkg != pkg) return@hookAfter
                ModuleEntry.onHostApplicationCreated()
                appOnCreateHooks.forEach { runCatching { it.unhook() } }
                appOnCreateHooks.clear()
            }
            if (beforeUnhook !== Unhook.NOOP) appOnCreateHooks.add(beforeUnhook)
            if (afterUnhook !== Unhook.NOOP) appOnCreateHooks.add(afterUnhook)
        }.onFailure {
            log(Log.WARN, TAG, "failed to hook Instrumentation.callApplicationOnCreate", it)
        }

        if (bootstrapHooks.isEmpty()) {
            log(Log.ERROR, TAG, "no host ClassLoader bootstrap hooks could be installed")
        }
    }
}
