package me.teble.xposed.autodaily.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.tasks.PackageApplication
import org.gradle.api.Plugin
import org.gradle.api.Project

class ZygiskPackagingPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.withPlugin("com.android.application") {
            val android = extensions.getByType(ApplicationExtension::class.java)
            val androidComponents = extensions.getByType(ApplicationAndroidComponentsExtension::class.java)

            androidComponents.onVariants(androidComponents.selector().withFlavor("loader" to "zygisk")) { variant ->
                val capitalized = variant.name.replaceFirstChar { it.uppercaseChar() }
                val buildType = checkNotNull(variant.buildType)
                val typeName = buildType.replaceFirstChar { it.uppercaseChar() }
                val appVerName = checkNotNull(android.defaultConfig.versionName) {
                    "android.defaultConfig.versionName must be configured"
                }
                val appVerCode = checkNotNull(android.defaultConfig.versionCode) {
                    "android.defaultConfig.versionCode must be configured"
                }

                // payload.cpp 通过 ZipFile.getInputStream 读取 DEX，ZygiskEntry 通过 ZipFile 解压 SO，
                // AGP 默认已保证 resources.arsc 不压缩以兼容 AssetManager，显式压缩 DEX 以减小 xautodaily.apk 体积。
                variant.packaging.dex.useLegacyPackaging.set(true)

                val payloadDirectory = layout.buildDirectory.dir("intermediates/zygiskPayload/$buildType")
                afterEvaluate {
                    tasks.named("package$capitalized", PackageApplication::class.java).configure {
                        outputDirectory.set(payloadDirectory)
                        ideModelOutputFile.set(payloadDirectory.map { it.file("output-metadata.json") })
                    }
                }

                val stagedDirProvider = layout.buildDirectory.dir("zygisk-module-${variant.name}")
                val suffix = if (buildType == "release") "" else "-$buildType"
                val moduleZipProvider = layout.buildDirectory.file(
                    "outputs/zygisk/$buildType/XAutoDaily-zygisk-$appVerName$suffix.zip",
                )

                val prepareTask = tasks.register("prepareZygiskModule$typeName", PrepareZygiskModuleTask::class.java) {
                    group = "zygisk"
                    description = "Prepare staged files for the $buildType Zygisk module"
                    dependsOn("externalNativeBuild$capitalized", "package$capitalized")
                    templateDir.set(layout.projectDirectory.dir("src/main/zygisk-template"))
                    zygiskCppDir.set(layout.projectDirectory.dir("src/zygisk/cpp"))
                    topCmakeFile.set(layout.projectDirectory.file("src/main/cpp/CMakeLists.txt"))
                    payloadDir.set(payloadDirectory)
                    cmakeSoFile.set(
                        layout.buildDirectory.file("intermediates/cmake/${variant.name}/obj/arm64-v8a/libxa_zygisk.so"),
                    )
                    versionName.set(appVerName)
                    versionCode.set(appVerCode)
                    ndkVersion.set(provider { android.ndkVersion })
                    this.buildType.set(buildType)
                    sdkDir.set(androidComponents.sdkComponents.sdkDirectory)
                    buildDir.set(layout.buildDirectory)
                    outputDir.set(stagedDirProvider)
                }

                val packageTask = tasks.register("packageZygiskModule$typeName", PackageZygiskModuleTask::class.java) {
                    group = "zygisk"
                    description = "Package the $buildType Zygisk module ZIP"
                    stagedDir.set(prepareTask.flatMap { it.outputDir })
                    outputZip.set(moduleZipProvider)
                }

                tasks.matching { it.name == "assemble$capitalized" }.configureEach {
                    dependsOn(packageTask)
                }
            }

            tasks.register("packageZygiskModule") {
                group = "zygisk"
                description = "Package the release Zygisk module ZIP"
                dependsOn("packageZygiskModuleRelease")
            }
        }
    }
}
