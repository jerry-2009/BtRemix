import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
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

dependencies {
    api(project(":definition-core"))
    api(project(":driver-runtime-api"))
    api(project(":protocol-extension-api"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
