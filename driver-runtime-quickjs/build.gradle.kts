import java.util.Properties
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
    api(project(":driver-runtime-api"))
    implementation(project(":definition-core"))
    testImplementation(libs.junit)
}

val desktop = layout.buildDirectory.dir("native")
val configureDesktop = tasks.register<Exec>("configureDesktop") {
    inputs.file("src/main/cpp/CMakeLists.txt")
    outputs.file(desktop.map { it.file("CMakeCache.txt") })
    environment("JAVA_HOME", System.getProperty("java.home"))
    val sdk = System.getenv("ANDROID_HOME") ?: rootProject.file("local.properties").takeIf { it.isFile }?.let {
        val props = Properties()
        it.inputStream().use(props::load)
        props.getProperty("sdk.dir")
    }
    commandLine("cmake", "-S", "src/main/cpp", "-B", desktop.get().asFile, "-DANDROID_SDK=${sdk.orEmpty()}")
}
val buildDesktop = tasks.register<Exec>("buildDesktop") {
    dependsOn(configureDesktop)
    inputs.dir("src/main/cpp")
    outputs.file(desktop.map { it.file(System.mapLibraryName("btremix_driver")) })
    commandLine("cmake", "--build", desktop.get().asFile, "--parallel", "4")
}
tasks.test {
    inputs.files(buildDesktop)
    systemProperty("java.library.path", desktop.get().asFile.absolutePath)
    if (javaLauncher.get().metadata.languageVersion.asInt() >= 24) {
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}
