@file:Suppress("UnstableApiUsage")

import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifact
import com.android.build.gradle.tasks.PackageApplication
import com.cmgapps.license.AndroidLicensesTask
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.internal.os.OperatingSystem
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeFeatureFlag
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Paths
import java.security.KeyStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun findInPath(executable: String): String? {
    val pathEnv = System.getenv("PATH")
    return pathEnv.split(File.pathSeparator).map { folder ->
        Paths.get("${folder}${File.separator}${executable}${if (OperatingSystem.current().isWindows) ".exe" else ""}")
            .toFile()
    }.firstOrNull { path ->
        path.exists()
    }?.absolutePath
}

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.serialization)
    alias(libs.plugins.licenses)
    id("kotlin-parcelize")
    alias(libs.plugins.kotlinCompose)
}
val signingPropFile = File(projectDir, "signing.properties")
val performSigning = signingPropFile.exists()

val appVerCode: Int by lazy {
    val versionCode = SimpleDateFormat("yyMMddHH", Locale.ENGLISH).format(Date())
    println("versionCode: $versionCode")
    versionCode.toInt()
}
val buildNum: String get() = SimpleDateFormat("MMddHH", Locale.ENGLISH).format(Date())
val appVerName: String = "3.0.37"
val updateLog = """
【功能】
- 修复 a16+ 插件加载失败的问题
- 修复 旧版 QQ cookie 获取兼容问题
""".trimIndent()

licenses {
    additionalProjects(":dexkit", ":mmkv", ":stub", ":system")
    reports {
        html.enabled = false
        json {
            enabled = true
        }
    }
}

composeCompiler {
    includeSourceInformation = true

    featureFlags = setOf(
        ComposeFeatureFlag.StrongSkipping.disabled(),
        ComposeFeatureFlag.OptimizeNonSkippingGroups
    )
}

android {
    namespace = "me.teble.xposed.autodaily"
    compileSdk = libs.versions.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.buildTool.get()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "me.teble.xposed.autodaily"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = appVerCode
        versionName = appVerName

        buildFeatures {
            buildConfig = true
            aidl = true
            prefab = true
            compose = true
        }

        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=c++_static")
                val flags = arrayOf(
                    "-Wall",
                    "-Qunused-arguments",
                    "-fno-rtti",
                    "-fvisibility=hidden",
                    "-fvisibility-inlines-hidden",
                    "-Wno-unused-value",
                    "-Wno-unused-variable",
                    "-Wno-unused-command-line-argument",
                    "-DMMKV_DISABLE_CRYPT",
                )
                cppFlags("-std=c++20", *flags)
                cFlags("-std=c18", *flags)
                findInPath("ccache")?.let {
                    println("Using ccache $it")
                    arguments += "-DANDROID_CCACHE=$it"
                }
            }
        }
    }

    flavorDimensions += "loader"
    productFlavors {
        create("xposed") {
            dimension = "loader"
            isDefault = true
            ndk {
                abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
            }
            externalNativeBuild {
                cmake {
                    targets("xa_native")
                    abiFilters("armeabi-v7a", "arm64-v8a", "x86_64")
                    arguments += "-DXA_BUILD_ZYGISK=OFF"
                }
            }
        }
        create("zygisk") {
            dimension = "loader"
            ndk {
                abiFilters += "arm64-v8a"
            }
            externalNativeBuild {
                cmake {
                    targets("xa_native", "xa_zygisk")
                    abiFilters("arm64-v8a")
                    arguments += "-DXA_BUILD_ZYGISK=ON"
                }
            }
        }
    }

    signingConfigs {
        create("config") {
            if (performSigning) {
                val properties = Properties().apply {
                    load(signingPropFile.reader())
                }
                storeFile = File(properties.getProperty("storeFilePath"))
                storePassword = properties.getProperty("storePassword")
                keyAlias = properties.getProperty("keyAlias")
                keyPassword = properties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        all {
            signingConfig =
                if (performSigning) signingConfigs.getByName("config")
                else signingConfigs.getByName("debug")
        }
        val debug by getting {
            versionNameSuffix = ".$buildNum-debug"
            val debugFlags = arrayOf<String>(
                "-DMODULE_SIGNATURE=FF9FF61037FF85BEDDBA5C98A3CB7600",
                "-DPKG_NAME=${namespace}",
//                "-DTEST_SIGNATURE",
            )
            externalNativeBuild {
                cmake {
                    cppFlags += debugFlags
                    cFlags += debugFlags
                    arguments(
                        "-DCMAKE_CXX_FLAGS_DEBUG=-Og",
                        "-DCMAKE_C_FLAGS_DEBUG=-Og",
                    )
                }
            }
        }
        val release by getting {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("proguard-rules.pro")
            externalNativeBuild {
                cmake {
                    val releaseFlags = arrayOf<String>(
                        "-ffunction-sections",
                        "-fdata-sections",
                        "-Wl,--gc-sections",
                        "-Oz",
                        "-Wl,--exclude-libs,ALL",
                        "-flto=full",
                    )
                    cppFlags += releaseFlags
                    cFlags += releaseFlags
                    val configFlagsList = mutableListOf(
                        "-Oz",
                        "-DNDEBUG",
                        "-DPKG_NAME=${namespace}",
                    )
                    if (performSigning) {
                        val releaseSignatureMd5 = runCatching {
                            val properties = Properties().apply {
                                load(signingPropFile.reader())
                            }
                            val storeFile = File(properties.getProperty("storeFilePath"))
                            val storePassword = properties.getProperty("storePassword").toCharArray()
                            val keyAlias = properties.getProperty("keyAlias")
                            val ks = KeyStore.getInstance(KeyStore.getDefaultType())
                            storeFile.inputStream().use { ks.load(it, storePassword) }
                            val cert = ks.getCertificate(keyAlias) ?: return@runCatching null
                            val md5 = MessageDigest.getInstance("MD5").digest(cert.encoded)
                            md5.joinToString("") { "%02X".format(it) }
                        }.getOrNull() ?: "FF9FF61037FF85BEDDBA5C98A3CB7600"
                        configFlagsList += "-DMODULE_SIGNATURE=$releaseSignatureMd5"
                    } else {
                        configFlagsList += "-DSKIP_SIGNATURE_VERIFY"
                    }
                    val configFlags = configFlagsList.joinToString(" ")
                    arguments(
                        "-DCMAKE_BUILD_TYPE=Release",
                        "-DCMAKE_CXX_FLAGS_RELEASE=$configFlags",
                        "-DCMAKE_C_FLAGS_RELEASE=$configFlags",
                    )
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility(JavaVersion.VERSION_21)
        targetCompatibility(JavaVersion.VERSION_21)
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        freeCompilerArgs = listOf(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions",
            "-opt-in=kotlin.RequiresOptIn",
        )
    }

    lint {
        abortOnError = false
    }

    dependenciesInfo {
        includeInApk = false
    }
    androidResources {
        additionalParameters += arrayOf("--allow-reserved-package-id", "--package-id", "0x62")
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1+"
        }
    }
    packaging {
        resources {
            excludes += arrayOf("**")
        }
        jniLibs {
            useLegacyPackaging = true
            excludes += arrayOf(
                "lib/**/liblog.so",
                "lib/**/libz.so",
                "**/libxa_zygisk.so",
                "**/libandroidx.graphics.path.so",
            )
        }
    }
}

kotlin {
    jvmToolchain(libs.versions.jvm.target.get().toInt())
    sourceSets.all {
        languageSettings {
            enableLanguageFeature("ContextParameters")
        }
    }
}

@CacheableTask
abstract class GenerateLicenseAssetsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val reportFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        @Suppress("UNCHECKED_CAST")
        val dependencies = JsonSlurper().parse(reportFile.get().asFile) as List<Map<String, Any?>>
        check(dependencies.isNotEmpty()) { "License report is empty" }
        val normalized = dependencies.map { dependency ->
            val coordinates = dependency["mavenCoordinates"] as Map<*, *>
            val artifactId = coordinates["artifactId"] as String
            val name = (dependency["name"] as? String)
                ?.takeUnless { it.isBlank() || it.contains("\${") }
                ?: artifactId
            dependency + mapOf(
                "name" to name,
                "description" to (dependency["description"] as? String).orEmpty()
            )
        }.sortedBy { (it["name"] as String).lowercase(Locale.ROOT) }

        outputDirectory.file("licenses.json").get().asFile.apply {
            parentFile.mkdirs()
            writeText(JsonOutput.prettyPrint(JsonOutput.toJson(normalized)) + "\n")
        }
    }
}

androidComponents.onVariants { variant ->
    val variantName = variant.name.replaceFirstChar { it.uppercaseChar() }
    val licenseReportFile = layout.buildDirectory.file(
        "reports/licenses/license${variantName}Report/licenses.json"
    )
    val licenseReport = tasks.named<AndroidLicensesTask>("license${variantName}Report") {
        reports.json.outputLocation.set(licenseReportFile)
    }
    val licenseAssets = tasks.register<GenerateLicenseAssetsTask>("generate${variantName}LicenseAssets") {
        dependsOn(licenseReport)
        reportFile.set(licenseReportFile)
    }
    // 通过生成资源 API 保证清单先于 assets 合并完成，Debug / Release 各自生成。
    variant.sources.assets?.addGeneratedSourceDirectory(
        licenseAssets,
        GenerateLicenseAssetsTask::outputDirectory
    )
}

abstract class CopyApksTask : DefaultTask() {
    @get:Internal
    abstract val transformer: Property<(input: BuiltArtifact) -> File>

    @get:InputDirectory
    abstract val apkFolder: DirectoryProperty

    @get:OutputDirectory
    abstract val outFolder: DirectoryProperty

    @get:Internal
    abstract val transformationRequest: Property<ArtifactTransformationRequest<CopyApksTask>>

    @TaskAction
    fun taskAction() = transformationRequest.get().submit(this) { builtArtifact ->
        File(builtArtifact.outputFile).copyTo(transformer.get()(builtArtifact), true)
    }
}

androidComponents.onVariants { variant ->
    if (variant.name != "xposedRelease") return@onVariants
    val updateArtifact = project.tasks.register<CopyApksTask>(
        "copy${
            variant.name.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(
                    Locale.getDefault()
                ) else it.toString()
            }
        }Apk"
    )
    val transformationRequest = variant.artifacts.use(updateArtifact)
        .wiredWithDirectories(CopyApksTask::apkFolder, CopyApksTask::outFolder)
        .toTransformMany(SingleArtifact.APK)
    updateArtifact.configure {
        this.transformationRequest.set(transformationRequest)
        transformer.set { builtArtifact ->
            File(projectDir, "release/XAutoDaily_${builtArtifact.versionName}.apk")
        }
    }
    // update version.json
    findInPath("git")?.let {
        val appGradlePath = "app/build.gradle.kts"
        val cmdLine = if (OperatingSystem.current().isWindows) {
            arrayOf(
                "cmd",
                "/c",
                "for /f usebackq^ tokens^=2^ delims^=^\" %G in (`git diff $appGradlePath ^| findstr /r /c:\"^+val[ ]appVerName\"`) do @echo %G"
            )
        } else {
            arrayOf(
                "sh",
                "-c",
                "git diff $appGradlePath | grep -e '^+val appVerName' | awk -F '\"' '{print \$2}'"
            )
        }

        val output = providers.exec {
            isIgnoreExitValue = true
            commandLine(*cmdLine)
        }
        val stdout = output.standardOutput.asText.get()
        val exitValue = output.result.get().exitValue
        if (exitValue == 0 && stdout.isNotEmpty()) {
            println("version be updated to ${stdout.trim()}")
            val versionJson = File(project.rootDir, "app-meta.json")
            val formatTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .format(LocalDateTime.now())
            versionJson.writeText("""
                {
                    "versionName": "$appVerName",
                    "versionCode": $appVerCode,
                    "updateTime": "$formatTime",
                    "updateLog": "${updateLog.replace("\n", "\\n")}"
                }
            """.trimIndent())
        }
    }
}

fun sha256Bytes(file: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(8192)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
        }
    }
    return digest.digest()
}

fun findUniqueBytes(haystack: ByteArray, needle: ByteArray): Int {
    var found = -1
    val limit = haystack.size - needle.size
    var i = 0
    while (i <= limit) {
        var match = true
        for (j in needle.indices) {
            if (haystack[i + j] != needle[j]) {
                match = false
                break
            }
        }
        if (match) {
            check(found < 0) { "Seal slot marker appears multiple times in injector ELF" }
            found = i
        }
        i++
    }
    check(found >= 0) { "Seal slot marker not found in injector ELF" }
    return found
}

fun computeInjectorSha256(projectDir: File, ndkVersion: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("XAD_INJ_INPUTS_V1\nndk=$ndkVersion\n".toByteArray(StandardCharsets.UTF_8))
    val allowedExt = setOf("cpp", "h", "hpp", "S", "inc", "cmake")
    val cppRoot = File(projectDir, "src/zygisk/cpp")
    val inputs = mutableListOf<Pair<String, File>>()
    cppRoot.walkTopDown()
        .filter { it.isFile && (it.name == "CMakeLists.txt" || it.extension in allowedExt) }
        .forEach { file ->
            inputs.add("src/zygisk/cpp/${file.relativeTo(cppRoot).invariantSeparatorsPath}" to file)
        }
    val topCmake = File(projectDir, "src/main/cpp/CMakeLists.txt")
    check(topCmake.isFile) { "Missing ${topCmake.absolutePath}" }
    inputs.add("src/main/cpp/CMakeLists.txt" to topCmake)
    inputs.sortBy { it.first }
    check(inputs.size > 1) { "No Zygisk native inputs found under ${cppRoot.absolutePath}" }
    inputs.forEach { (relPath, file) ->
        val normalized = file.readText(StandardCharsets.UTF_8).replace("\r\n", "\n").toByteArray(StandardCharsets.UTF_8)
        digest.update("$relPath\n${normalized.size}\n".toByteArray(StandardCharsets.UTF_8))
        digest.update(normalized)
        digest.update('\n'.code.toByte())
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun sealZygiskInjector(soFile: File, apkFile: File, injectorHex: String): String {
    require(injectorHex.length == 64 && injectorHex.all { it in '0'..'9' || it in 'a'..'f' }) {
        "Invalid injector SHA-256 hex: $injectorHex"
    }
    val bytes = soFile.readBytes()
    val slotMagic = "XAD_SEAL_SLOT_V1".toByteArray(StandardCharsets.US_ASCII)
    val boundMagic = "XAD_SEAL_BOUNDV1".toByteArray(StandardCharsets.US_ASCII)
    require(slotMagic.size == 16 && boundMagic.size == 16)

    val offset = findUniqueBytes(bytes, slotMagic)
    check(offset % 8 == 0) { "Seal slot is not 8-byte aligned: offset=$offset" }
    check(offset + 64 <= bytes.size) { "Truncated seal slot at offset=$offset" }

    val buf = ByteBuffer.wrap(bytes, offset, 64).slice().order(ByteOrder.LITTLE_ENDIAN)
    buf.position(16)
    check(buf.getInt() == 1) { "Unexpected PayloadSeal version" }
    check(buf.getInt() == 0) { "PayloadSeal flags already set" }
    check(buf.getLong() == 0L) { "PayloadSeal apk_size already set" }
    val emptyHash = ByteArray(32)
    buf.get(emptyHash)
    check(emptyHash.all { it.toInt() == 0 }) { "PayloadSeal apk_sha256 already populated" }

    val apkSize = apkFile.length()
    check(apkSize > 0L) { "Empty Zygisk payload APK: ${apkFile.absolutePath}" }
    val apkDigest = sha256Bytes(apkFile)
    check(apkDigest.size == 32)

    buf.position(0)
    buf.put(boundMagic)
    buf.putInt(1)
    buf.putInt(1)
    buf.putLong(apkSize)
    buf.put(apkDigest)

    val injSlotMagic = ("XAD_INJ_SLOT_V1=" + "0".repeat(64)).toByteArray(StandardCharsets.US_ASCII)
    val injBoundBytes = ("XAD_INJ_BOUNDV1=$injectorHex").toByteArray(StandardCharsets.US_ASCII)
    require(injSlotMagic.size == 80 && injBoundBytes.size == 80)
    val injOffset = findUniqueBytes(bytes, injSlotMagic)
    check(injOffset % 8 == 0) { "InjectorSeal slot is not 8-byte aligned: offset=$injOffset" }
    check(injOffset + 80 <= bytes.size) { "Truncated InjectorSeal slot at offset=$injOffset" }
    System.arraycopy(injBoundBytes, 0, bytes, injOffset, injBoundBytes.size)

    soFile.writeBytes(bytes)
    return apkDigest.joinToString("") { "%02x".format(it) }
}

fun findZygiskSo(buildDir: File, buildType: String): File {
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

val osName = System.getProperty("os.name").lowercase(Locale.ENGLISH)
val executableSuffix = if (osName.contains("win")) ".exe" else ""
val ndkHost = when {
    osName.contains("win") -> "windows-x86_64"
    osName.contains("mac") -> "darwin-x86_64"
    else -> "linux-x86_64"
}

androidComponents.onVariants(androidComponents.selector().withFlavor("loader" to "zygisk")) { variant ->
    val capitalized = variant.name.replaceFirstChar { it.uppercaseChar() }
    val buildType = checkNotNull(variant.buildType)
    val typeName = buildType.replaceFirstChar { it.uppercaseChar() }
    // payload.cpp 通过 ZipFile.getInputStream 读取 DEX，ZygiskEntry 通过 ZipFile 解压 SO，
    // AGP 默认已保证 resources.arsc 不压缩以兼容 AssetManager，显式压缩 DEX 以减小 xautodaily.apk 体积。
    variant.packaging.dex.useLegacyPackaging.set(true)

    val payloadDirectory = layout.buildDirectory.dir("intermediates/zygiskPayload/$buildType")
    afterEvaluate {
        tasks.named<PackageApplication>("package$capitalized") {
            outputDirectory.set(payloadDirectory)
            ideModelOutputFile.set(payloadDirectory.map { it.file("output-metadata.json") })
        }
    }

    val stagedDirProvider = layout.buildDirectory.dir("zygisk-module-${variant.name}")
    val suffix = if (buildType == "release") "" else "-$buildType"
    val moduleZipProvider = layout.buildDirectory.file("outputs/zygisk/$buildType/XAutoDaily-zygisk-$appVerName$suffix.zip")

    val prepareTask = tasks.register("prepareZygiskModule$typeName") {
        group = "zygisk"
        dependsOn("externalNativeBuild$capitalized", "package$capitalized")
        inputs.dir(layout.projectDirectory.dir("src/main/zygisk-template"))
        inputs.dir(layout.projectDirectory.dir("src/zygisk/cpp"))
        inputs.file(layout.projectDirectory.file("src/main/cpp/CMakeLists.txt"))
        inputs.dir(payloadDirectory)
        inputs.property("versionName", appVerName)
        inputs.property("versionCode", appVerCode)
        inputs.property("ndkVersion", project.android.ndkVersion)
        inputs.file(
            layout.buildDirectory.file("intermediates/cmake/${variant.name}/obj/arm64-v8a/libxa_zygisk.so"),
        ).withPathSensitivity(PathSensitivity.NAME_ONLY)
        outputs.dir(stagedDirProvider)
        doLast {
            val outDir = stagedDirProvider.get().asFile
            delete(outDir)
            copy {
                from(layout.projectDirectory.dir("src/main/zygisk-template"))
                into(outDir)
            }
            outDir.walkTopDown().filter { it.isFile }.forEach { f ->
                if (f.extension == "sh" || f.name == "module.prop" || f.name == "update-binary" || f.name == "updater-script") {
                    f.writeText(f.readText(StandardCharsets.UTF_8).replace("\r\n", "\n"), StandardCharsets.UTF_8)
                }
            }
            val propFile = File(outDir, "module.prop")
            propFile.writeText(
                propFile.readText(StandardCharsets.UTF_8)
                    .replace("@VERSION@", appVerName)
                    .replace("@VERSION_CODE@", appVerCode.toString()),
                StandardCharsets.UTF_8,
            )

            val activeNdkVersion = project.android.ndkVersion
            val llvmStrip = File(
                project.android.sdkDirectory,
                "ndk/$activeNdkVersion/toolchains/llvm/prebuilt/$ndkHost/bin/llvm-strip$executableSuffix",
            )
            check(llvmStrip.isFile) { "llvm-strip not found at ${llvmStrip.absolutePath}" }
            val rawSo = findZygiskSo(layout.buildDirectory.asFile.get(), buildType)
            val strippedSo = File(outDir, "zygisk/arm64-v8a.so").apply { parentFile.mkdirs() }
            providers.exec {
                commandLine(llvmStrip.absolutePath, "-o", strippedSo.absolutePath, rawSo.absolutePath)
            }.result.get().assertNormalExitValue()

            val payloadApk = payloadDirectory.get().asFile.walkTopDown()
                .firstOrNull { it.isFile && it.extension == "apk" }
                ?: error("Zygisk payload APK missing under ${payloadDirectory.get().asFile.absolutePath}")
            val stagedApk = File(outDir, "xautodaily.apk")
            payloadApk.copyTo(stagedApk, overwrite = true)

            val injectorHex = computeInjectorSha256(layout.projectDirectory.asFile, activeNdkVersion)
            val sealHex = sealZygiskInjector(strippedSo, stagedApk, injectorHex)
            File(outDir, "xautodaily.sha256").writeText(sealHex, StandardCharsets.US_ASCII)
            logger.lifecycle(
                "Zygisk sealed: xautodaily.apk={} bytes, sha256={}, injector={}",
                stagedApk.length(),
                sealHex,
                injectorHex,
            )
        }
    }

    val packageTask = tasks.register("packageZygiskModule$typeName") {
        group = "zygisk"
        description = "Package the $buildType Zygisk module ZIP"
        dependsOn(prepareTask)
        inputs.dir(stagedDirProvider)
        outputs.file(moduleZipProvider)
        doLast {
            val outDir = stagedDirProvider.get().asFile
            val outZip = moduleZipProvider.get().asFile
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

    tasks.matching { it.name == "assemble$capitalized" }.configureEach {
        dependsOn(packageTask)
    }
}

tasks.register("packageZygiskModule") {
    group = "zygisk"
    dependsOn("packageZygiskModuleRelease")
}

configurations.all {
    exclude("org.jetbrains.kotlin", "kotlin-stdlib-jdk7")
    exclude("org.jetbrains.kotlin", "kotlin-stdlib-jdk8")
}

dependencies {
    implementation(project(":dexkit"))
    implementation(project(":mmkv"))
    compileOnly(project(":stub"))
    implementation(project(":system"))

    implementation(libs.androidx.multidex)
    implementation(libs.hiddenapibypass)

    add("xposedCompileOnly", libs.api)
    add("zygiskImplementation", libs.dexmaker)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.protobuf.kotlin.lite)
    compileOnly(libs.protoc)
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.kotlinx.datetime)


    implementation(libs.androidx.browser)
    // jetpack compose
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.compose.material)
    implementation(libs.androidx.compose.material.navigation)

    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.materialWindow)


    implementation(libs.androidx.material3.adaptive)
    implementation(libs.androidx.adaptive.layout)
    implementation(libs.androidx.adaptive.navigation)
    // ViewModel
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    // ViewModel utilities for Compose
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.hutool.core)
    implementation(libs.okhttp)
    // Other
    implementation(libs.aho.corasick.double.array.trie)
    implementation(libs.byte.buddy.android)
    implementation(libs.kaml)
    // implementation ("org.apache-extras.beanshell:bsh:2.0b6")
    // shizuku
    implementation(libs.shizuku.api)
    implementation(libs.provider)

    implementation(libs.androidx.navigation.compose)
}

val adbExecutableProvider = androidComponents.sdkComponents.adb

fun killApp(name: String) {
    val adbExecutable = adbExecutableProvider.get().asFile.absolutePath
    providers.exec {
        commandLine(adbExecutable, "shell", "am", "force-stop", name)
    }.standardOutput.asText.get().isNotEmpty()
}

fun startApp(name: String) {
    val adbExecutable = adbExecutableProvider.get().asFile.absolutePath
    providers.exec {
        commandLine(
            adbExecutable, "shell", "am", "start",
            "$(pm resolve-activity --components $name)"
        )
    }.standardOutput.asText.get().isNotEmpty()
}

fun restartApp(name: String) {
    killApp(name)
    startApp(name)
}

val restartQQ = tasks.register("restartQQ") {
    doLast {
        restartApp("com.tencent.mobileqq")
    }
}

val restartTim = tasks.register("restartTim") {
    doLast {
        restartApp("com.tencent.tim")
    }
}

fun registerOptimizeReleaseResTask(variantName: String): TaskProvider<Task> {
    val capitalizedVariant = variantName.replaceFirstChar { it.uppercaseChar() }
    return tasks.register("optimize${capitalizedVariant}Res") {
        doLast {
            val aapt2 = Paths.get(
                project.android.sdkDirectory.path,
                "build-tools", project.android.buildToolsVersion, "aapt2"
            )
            val zip = Paths.get(
                project.layout.buildDirectory.asFile.get().path, "intermediates",
                "optimized_processed_res", variantName, "resources-${variantName}-optimize.ap_"
            )
            if (zip.toFile().isFile) {
                val optimized = File("${zip}.opt")
                val cmd = providers.exec {
                    commandLine(aapt2, "optimize", "--collapse-resource-names", "-o", optimized, zip)
                    isIgnoreExitValue = true
                }
                if (cmd.result.get().exitValue == 0) {
                    delete(zip)
                    optimized.renameTo(zip.toFile())
                }
            }
        }
    }
}

val optimizeXposedReleaseRes = registerOptimizeReleaseResTask("xposedRelease")
val optimizeZygiskReleaseRes = registerOptimizeReleaseResTask("zygiskRelease")

tasks.whenTaskAdded {
    when (name) {
        "optimizeXposedReleaseResources" -> finalizedBy(optimizeXposedReleaseRes)
        "optimizeZygiskReleaseResources" -> finalizedBy(optimizeZygiskReleaseRes)
        "installXposedDebug" -> {
            // 不知道怎么判断，先这样写
//            finalizedBy(restartTim)
            finalizedBy(restartQQ)
        }
    }
}
