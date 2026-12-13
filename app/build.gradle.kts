@file:Suppress("UnstableApiUsage")

import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifact
import com.android.build.gradle.tasks.PackageApplication
import org.gradle.internal.os.OperatingSystem
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Paths
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.regex.Pattern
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
    id("com.android.application")
    id("kotlin-android")
    id("kotlinx-serialization")
}
val signingPropFile = File(projectDir, "signing.properties")
val performSigning = signingPropFile.exists()

val appVerCode: Int by lazy {
    val versionCode = SimpleDateFormat("yyMMddHH", Locale.ENGLISH).format(Date())
    println("versionCode: $versionCode")
    versionCode.toInt()
}
val buildNum: String get() = SimpleDateFormat("MMddHH", Locale.ENGLISH).format(Date())
val appVerName: String = "3.1.0-rc10"
val updateLog = """
【功能】
- 修复 a16+ 插件加载失败的问题
- 修复 旧版 QQ cookie 获取兼容问题
""".trimIndent()

android {
    namespace = "me.teble.xposed.autodaily"

    compileSdk = 33
    buildToolsVersion = "33.0.1"
    ndkVersion = (findProperty("xa.ndkVersion") as String?) ?: "27.0.12077973"

    defaultConfig {
        applicationId = "me.teble.xposed.autodaily"
        minSdk = 24
        targetSdk = 33
        versionCode = appVerCode
        versionName = appVerName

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
            externalNativeBuild {
                cmake {
                    targets("xa_native")
                    abiFilters("armeabi-v7a", "arm64-v8a")
                    arguments += "-DXA_BUILD_ZYGISK=OFF"
                }
            }
        }
        create("zygisk") {
            dimension = "loader"
            externalNativeBuild {
                cmake {
                    targets("xa_native", "xazygisk")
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

    buildFeatures {
        prefab = true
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
                    val configFlags = arrayOf(
                        "-Oz",
                        "-DNDEBUG",
                        "-DPKG_NAME=${namespace}",
                        "-DMODULE_SIGNATURE=FF9FF61037FF85BEDDBA5C98A3CB7600"
                    ).joinToString(" ")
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
        sourceCompatibility(JavaVersion.VERSION_11)
        targetCompatibility(JavaVersion.VERSION_11)
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "11"
        freeCompilerArgs = listOf(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions",
            "-opt-in=kotlin.RequiresOptIn",
        )
    }

    packagingOptions {
        resources {
            excludes += arrayOf("**")
        }
        jniLibs.excludes += arrayOf("lib/**/liblog.so", "lib/**/libz.so", "**/libxazygisk.so")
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
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = rootProject.extra["composeVersion"] as String
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1+"
        }
    }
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

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(8192)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun cap(s: String): String =
    if (s.isEmpty()) s else s[0].toUpperCase() + s.substring(1)

fun findZygiskSo(buildDir: File, buildType: String): File {
    val candidates = listOf(
        File(buildDir, "intermediates/cmake/zygisk${cap(buildType)}/obj/arm64-v8a/libxazygisk.so"),
        File(buildDir, "intermediates/cmake/zygisk$buildType/obj/arm64-v8a/libxazygisk.so"),
    )
    candidates.firstOrNull { it.isFile }?.let { return it }

    val cxxDir = File(buildDir, "intermediates/cxx")
    if (cxxDir.isDirectory) {
        val typeFilter = if (buildType.equals("debug", ignoreCase = true)) "Debug" else "Rel"
        val found = cxxDir.walkTopDown()
            .filter {
                it.isFile &&
                    it.name == "libxazygisk.so" &&
                    it.parentFile?.name == "arm64-v8a" &&
                    it.absolutePath.contains("obj")
            }
            .sortedByDescending { it.lastModified() }
            .toList()
        found.firstOrNull { it.absolutePath.contains(typeFilter, ignoreCase = true) }?.let { return it }
        found.firstOrNull()?.let { return it }
    }
    error("libxazygisk.so not found for buildType=$buildType under ${buildDir.absolutePath}")
}

androidComponents.onVariants { variant ->
    if (variant.name == "xposedRelease") {
        val updateArtifact = project.tasks.register<CopyApksTask>("copy${variant.name.capitalize()}Apk")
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
            val stdout = ByteArrayOutputStream()
            val appGradlePath = "app/build.gradle.kts"
            val cmd = exec {
                workingDir = project.rootDir

                val cmdLine = if (OperatingSystem.current().isWindows) {
                    arrayOf("cmd", "/c", "for /f usebackq^ tokens^=2^ delims^=^\" %G in (`git diff $appGradlePath ^| findstr /r /c:\"^+val[ ]appVerName\"`) do @echo %G")
                } else {
                    arrayOf("sh", "-c", "git diff $appGradlePath | grep -e '^+val appVerName' | awk -F '\"' '{print \$2}'")
                }
                commandLine(*cmdLine)
                standardOutput = stdout
                // 没有更新版本号，会返回非0导致构建失败
                isIgnoreExitValue = true
            }
            if (cmd.exitValue == 0 && stdout.size() > 0) {
                println("version be updated to ${stdout.toString().trim()}")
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
}

val osName = System.getProperty("os.name").toLowerCase(Locale.ENGLISH)
val executableSuffix = if (osName.contains("win")) ".exe" else ""
val ndkHost = when {
    osName.contains("win") -> "windows-x86_64"
    osName.contains("mac") -> "darwin-x86_64"
    else -> "linux-x86_64"
}

androidComponents.onVariants(androidComponents.selector().withFlavor("loader" to "zygisk")) { variant ->
    val capitalized = cap(variant.name)
    val buildType = checkNotNull(variant.buildType)
    val typeName = cap(buildType)
    variant.packaging.dex.useLegacyPackaging.set(false)
    variant.androidResources.noCompress.add("")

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
        inputs.dir(payloadDirectory)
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
            val rawSo = findZygiskSo(buildDir, buildType)
            val strippedSo = File(outDir, "zygisk/arm64-v8a.so").apply { parentFile.mkdirs() }
            exec {
                commandLine(llvmStrip.absolutePath, "-o", strippedSo.absolutePath, rawSo.absolutePath)
            }.assertNormalExitValue()

            val binaryIso = strippedSo.readBytes().toString(StandardCharsets.ISO_8859_1)
            val identityMatcher = Pattern.compile("XA_INJECTOR_ID_V1=[0-9a-f]{64}").matcher(binaryIso)
            check(identityMatcher.find()) { "Injector has no embedded XA_INJECTOR_ID_V1 identity" }
            val identityValue = identityMatcher.group()
            check(!identityMatcher.find()) { "Injector has multiple XA_INJECTOR_ID_V1 identities" }
            logger.lifecycle("Zygisk injector: {}", identityValue)

            val payloadApk = payloadDirectory.get().asFile.walkTopDown()
                .firstOrNull { it.isFile && it.extension == "apk" }
                ?: error("Zygisk payload APK missing under ${payloadDirectory.get().asFile.absolutePath}")
            payloadApk.copyTo(File(outDir, "main.apk"), overwrite = true)

            File(outDir, "payload.sha256").writeText(sha256Hex(payloadApk), StandardCharsets.US_ASCII)
            File(outDir, "injector.sha256").writeText(sha256Hex(strippedSo), StandardCharsets.US_ASCII)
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

    add("xposedCompileOnly", "de.robv.android.xposed:api:82")
    add("zygiskImplementation", "com.linkedin.dexmaker:dexmaker:2.28.6")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.6.1")
    implementation("com.google.protobuf:protobuf-kotlin-lite:3.21.2")
    compileOnly("com.google.protobuf:protoc:3.21.2")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:1.1.5")

    // jetpack compose
    implementation("androidx.activity:activity-compose:1.4.0")
    implementation("androidx.compose.ui:ui:${rootProject.extra["composeVersion"]}")
    implementation("androidx.compose.ui:ui-tooling:${rootProject.extra["composeVersion"]}")
    implementation("androidx.compose.material:material:${rootProject.extra["composeVersion"]}")
    implementation("androidx.navigation:navigation-compose:2.5.0-alpha04")
    implementation("cn.hutool:hutool-core:5.8.0.M1")
    implementation("com.squareup.okhttp3:okhttp:4.9.3")
    // Other
    implementation("com.hankcs:aho-corasick-double-array-trie:1.2.3")
    implementation("net.bytebuddy:byte-buddy-android:1.18.8")
    implementation("com.charleskorn.kaml:kaml:0.44.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.3.2")
    // implementation ("org.apache-extras.beanshell:bsh:2.0b6")
    // shizuku
    implementation("dev.rikka.shizuku:api:13.1.3")
    implementation("dev.rikka.shizuku:provider:13.1.3")

    testImplementation("junit:junit:4.13.2")
}

val adbExecutableProvider = androidComponents.sdkComponents.adb

val restartQQ = task("restartQQ").doLast {
    val adbExecutable = adbExecutableProvider.get().asFile.absolutePath
    exec {
        commandLine(adbExecutable, "shell", "am", "force-stop", "com.tencent.mobileqq")
    }
    exec {
        commandLine(
            adbExecutable, "shell", "am", "start",
            "$(pm resolve-activity --components com.tencent.mobileqq)"
        )
    }
}

fun registerOptimizeReleaseResTask(variantName: String): TaskProvider<Task> {
    return tasks.register("optimize${cap(variantName)}Res") {
        doLast {
            val aapt2 = Paths.get(
                project.android.sdkDirectory.path,
                "build-tools", project.android.buildToolsVersion, "aapt2"
            )
            val zip = Paths.get(
                project.buildDir.path, "intermediates",
                "optimized_processed_res", variantName, "resources-${variantName}-optimize.ap_"
            )
            if (zip.toFile().isFile) {
                val optimized = File("${zip}.opt")
                val cmd = exec {
                    commandLine(aapt2, "optimize", "--collapse-resource-names", "-o", optimized, zip)
                    isIgnoreExitValue = true
                }
                if (cmd.exitValue == 0) {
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
        "installXposedDebug" -> finalizedBy(restartQQ)
    }
}
