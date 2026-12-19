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
    implementation(project(":definition-runtime"))
    implementation(project(":driver-runtime-quickjs"))
    implementation(project(":protocol-extension-api"))
    implementation(project(":vendor:testbed"))
    testImplementation(libs.junit)
}

tasks.register<JavaExec>("compilePackages") {
    group = "build"
    description = "Compiles *.btdsl.json5 device sources into versioned .dcpkg artifacts"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.Fusion.Btremix.tools.btxc.BtxcMainKt")
    val samplesDir = rootProject.file("../samples")
    val outDir = layout.buildDirectory.dir("compiled-samples").get().asFile
    args("--input", samplesDir.absolutePath, "--out", outDir.absolutePath)
}

// Keep a single editable library. An index also works inside JARs without directory entries.
val stdLibrary = rootProject.layout.projectDirectory.dir("packs/std")
val stdIndex = layout.buildDirectory.file("generated/std-index.txt")
val indexStdLibrary = tasks.register("indexStdLibrary") {
    val root = stdLibrary.asFile
    inputs.dir(root)
    outputs.file(stdIndex)
    doLast {
        val paths = root.walkTopDown().filter { it.isFile && it.name.endsWith(".btdsl.json5") }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .sorted()
        outputs.files.singleFile.writeText(paths.joinToString("\n", postfix = "\n"))
    }
}

tasks.processResources {
    dependsOn(indexStdLibrary)
    from(stdLibrary) {
        include("**/*.btdsl.json5")
        into("std")
    }
    from(stdIndex) { into("std") }
}

val quickJsNativeDir = rootProject.file("driver-runtime-quickjs/build/native")
val quickJsNativeLib = quickJsNativeDir.resolve(System.mapLibraryName("btremix_driver"))

tasks.test {
    dependsOn(":driver-runtime-quickjs:buildDesktop")
    inputs.file(quickJsNativeLib)
    inputs.dir(rootProject.file("packs/examples"))
    inputs.dir(rootProject.file("packs/drivers"))
    inputs.dir(rootProject.file("packs/xiaomi.mma"))
    inputs.dir(rootProject.file("packs/cleer.arc3"))
    systemProperty("java.library.path", quickJsNativeDir.absolutePath)
    if (javaLauncher.get().metadata.languageVersion.asInt() >= 24) {
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}

tasks.named<JavaExec>("run") {
    dependsOn(":driver-runtime-quickjs:buildDesktop")
    systemProperty("java.library.path", quickJsNativeDir.absolutePath)
    if (javaLauncher.get().metadata.languageVersion.asInt() >= 24) {
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}

tasks.register<JavaExec>("indexOfficialRepo") {
    group = "build"
    description = "Validate published archives and generate the official repository index"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.Fusion.Btremix.tools.btxc.BtxcMainKt")
    args(
        "index-repo", "--repo", rootProject.file("repo").absolutePath,
        "--repo-id", "btremix-official", "--name", "BtRemix 官方仓库",
        "--description", "BtRemix 官方维护的协议驱动包与设备定义包仓库",
        "--homepage", "https://github.com/jerry-2009/BtRemix",
    )
}
