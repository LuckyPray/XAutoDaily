plugins {
    `kotlin-dsl`
}

group = "me.teble.xposed.autodaily.buildlogic"

java {
    val javaVersion = JavaVersion.toVersion(libs.versions.jvm.target.get())
    sourceCompatibility = javaVersion
    targetCompatibility = javaVersion
}

kotlin {
    jvmToolchain(libs.versions.jvm.target.get().toInt())
}

dependencies {
    compileOnly("com.android.tools.build:gradle:${libs.versions.agp.get()}")
}

gradlePlugin {
    plugins {
        register("zygiskPackaging") {
            id = "xautodaily.zygisk.packaging"
            implementationClass = "me.teble.xposed.autodaily.buildlogic.ZygiskPackagingPlugin"
        }
    }
}
