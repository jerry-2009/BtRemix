import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

application {
    mainClass.set("com.Fusion.Btremix.tools.btxc.BtxcMainKt")
}

dependencies {
    implementation(project(":definition-core"))
    implementation(project(":protocol-extension-api"))
    implementation(project(":vendor:testbed"))
    implementation(project(":vendor:xiaomi"))
    testImplementation(libs.junit)
}

tasks.register<JavaExec>("compilePackages") {
    group = "build"
    description = "Compiles *.btdsl.json5 device sources into static v6 .dcpkg artifacts"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.Fusion.Btremix.tools.btxc.BtxcMainKt")
    val samplesDir = rootProject.file("../samples")
    val outDir = layout.buildDirectory.dir("compiled-samples").get().asFile
    args("--input", samplesDir.absolutePath, "--out", outDir.absolutePath)
}
