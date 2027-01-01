package me.teble.xposed.autodaily.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject

abstract class PrepareZygiskModuleTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:Inject
    abstract val fileSystemOperations: FileSystemOperations

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val templateDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val zygiskCppDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val topCmakeFile: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val payloadDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val cmakeSoFile: RegularFileProperty

    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val versionCode: Property<Int>

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Input
    abstract val buildType: Property<String>

    @get:Internal
    abstract val sdkDir: DirectoryProperty

    @get:Internal
    abstract val buildDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun prepare() {
        val outDir = outputDir.get().asFile
        fileSystemOperations.delete {
            delete(outDir)
        }
        fileSystemOperations.copy {
            from(templateDir)
            into(outDir)
        }

        outDir.walkTopDown().filter { it.isFile }.forEach { file ->
            if (file.extension == "sh" ||
                file.name == "module.prop" ||
                file.name == "update-binary" ||
                file.name == "updater-script"
            ) {
                file.writeText(file.readText(StandardCharsets.UTF_8).replace("\r\n", "\n"), StandardCharsets.UTF_8)
            }
        }

        val verName = versionName.get()
        val verCode = versionCode.get()
        val propFile = File(outDir, "module.prop")
        propFile.writeText(
            propFile.readText(StandardCharsets.UTF_8)
                .replace("@VERSION@", verName)
                .replace("@VERSION_CODE@", verCode.toString()),
            StandardCharsets.UTF_8,
        )

        val activeNdkVersion = ndkVersion.get()
        val osName = System.getProperty("os.name").lowercase(Locale.ENGLISH)
        val executableSuffix = if (osName.contains("win")) ".exe" else ""
        val ndkHost = when {
            osName.contains("win") -> "windows-x86_64"
            osName.contains("mac") -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val llvmStrip = File(
            sdkDir.get().asFile,
            "ndk/$activeNdkVersion/toolchains/llvm/prebuilt/$ndkHost/bin/llvm-strip$executableSuffix",
        )
        check(llvmStrip.isFile) { "llvm-strip not found at ${llvmStrip.absolutePath}" }

        val rawSo = findZygiskSo(
            cmakeSo = cmakeSoFile.get().asFile,
            buildDir = buildDir.get().asFile,
            buildType = buildType.get(),
        )
        val strippedSo = File(outDir, "zygisk/arm64-v8a.so").apply { parentFile.mkdirs() }
        execOperations.exec {
            commandLine(llvmStrip.absolutePath, "-o", strippedSo.absolutePath, rawSo.absolutePath)
        }.assertNormalExitValue()

        val payloadRoot = payloadDir.get().asFile
        val payloadApk = payloadRoot.walkTopDown()
            .firstOrNull { it.isFile && it.extension == "apk" }
            ?: error("Zygisk payload APK missing under ${payloadRoot.absolutePath}")
        val stagedApk = File(outDir, "xautodaily.apk")
        payloadApk.copyTo(stagedApk, overwrite = true)

        val injectorHex = ZygiskSeal.computeInjectorSha256(
            zygiskCppDir = zygiskCppDir.get().asFile,
            topCmakeFile = topCmakeFile.get().asFile,
            ndkVersion = activeNdkVersion,
        )
        val sealHex = ZygiskSeal.sealZygiskInjector(strippedSo, stagedApk, injectorHex)
        File(outDir, "xautodaily.sha256").writeText(sealHex, StandardCharsets.US_ASCII)
        logger.lifecycle(
            "Zygisk sealed: xautodaily.apk={} bytes, sha256={}, injector={}",
            stagedApk.length(),
            sealHex,
            injectorHex,
        )
    }

    private fun findZygiskSo(cmakeSo: File, buildDir: File, buildType: String): File {
        if (cmakeSo.isFile) return cmakeSo

        val capitalizedType = buildType.replaceFirstChar { it.uppercaseChar() }
        val candidates = listOf(
            File(buildDir, "intermediates/cmake/zygisk$capitalizedType/obj/arm64-v8a/libxa_zygisk.so"),
            File(buildDir, "intermediates/cmake/zygisk$buildType/obj/arm64-v8a/libxa_zygisk.so"),
        )
        candidates.firstOrNull { it.isFile }?.let { return it }

        val cxxDir = File(buildDir, "intermediates/cxx")
        if (cxxDir.isDirectory) {
            val typeFilter = if (buildType.equals("debug", ignoreCase = true)) "Debug" else "Rel"
            val found = cxxDir.walkTopDown()
                .filter {
                    it.isFile &&
                        it.name == "libxa_zygisk.so" &&
                        it.parentFile?.name == "arm64-v8a" &&
                        it.absolutePath.contains("obj")
                }
                .sortedByDescending { it.lastModified() }
                .toList()
            found.firstOrNull { it.absolutePath.contains(typeFilter, ignoreCase = true) }?.let { return it }
            found.firstOrNull()?.let { return it }
        }
        error("libxa_zygisk.so not found for buildType=$buildType under ${buildDir.absolutePath}")
    }
}

abstract class PackageZygiskModuleTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stagedDir: DirectoryProperty

    @get:OutputFile
    abstract val outputZip: RegularFileProperty

    @TaskAction
    fun packageModule() {
        val outDir = stagedDir.get().asFile
        val outZip = outputZip.get().asFile
        outZip.parentFile.mkdirs()
        val files = outDir.walkTopDown().filter { it.isFile }.sortedBy {
            it.relativeTo(outDir).invariantSeparatorsPath
        }.toList()
        ZipOutputStream(FileOutputStream(outZip).buffered()).use { zos ->
            zos.setLevel(Deflater.BEST_COMPRESSION)
            files.forEach { file ->
                val entryName = file.relativeTo(outDir).invariantSeparatorsPath
                val entry = ZipEntry(entryName).apply { time = 0L }
                zos.putNextEntry(entry)
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }
}
