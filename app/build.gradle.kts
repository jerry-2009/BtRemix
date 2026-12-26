plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.Fusion.Btremix"
    compileSdk {
        version = release(37)
    }

    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = rootProject.file("driver-runtime-quickjs/src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    defaultConfig {

        applicationId = "com.Fusion.Btremix"
        minSdk = 35
        targetSdk = 37
        versionCode = 4
        versionName = "1.4-rc1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            ndk { abiFilters += "arm64-v8a" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        // MELODY_BRIDGE_SPEC §11.1: the Melody bridge talks to BtRemix over AIDL.
        aidl = true
        buildConfig = true
    }
    packaging {
        resources {
            // libxposed module metadata (module.prop / scope.list / java_init.list) must
            // survive resource merging so LSPosed can discover the module.
            merges += "META-INF/xposed/*"
            excludes += "META-INF/*.kotlin_module"
        }
    }
}

dependencies {
    implementation(project(":definition-core"))
    implementation(project(":definition-runtime"))
    implementation(project(":driver-runtime-quickjs"))
    implementation(project(":protocol-extension-api"))
    implementation(project(":vendor:testbed"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    // Liquid Glass bottom navigation (QWEA0/Liquid-Glass-Android) and M3 Expressive shapes.
    implementation(libs.qwea.liquidglass)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.coui.ui)
    implementation(libs.coui.preference)
    // libxposed API 101 entry point; the framework supplies the implementation at runtime.
    compileOnly(libs.libxposed.api)
    // Host (com.oplus.melody) class lookup for R8-renamed anchors; used from M1 onwards.
    implementation(libs.dexkit)
    testImplementation(libs.junit)
    testImplementation("org.smali:dexlib2:2.5.2")
    testImplementation(project(":tools:btxc"))
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

tasks.withType<Test>().configureEach {
    dependsOn(":driver-runtime-quickjs:buildDesktop")
    inputs.file(rootProject.file("driver-runtime-quickjs/build/native/${System.mapLibraryName("btremix_driver")}"))
    systemProperty("java.library.path", rootProject.file("driver-runtime-quickjs/build/native").absolutePath)
    if (javaLauncher.get().metadata.languageVersion.asInt() >= 24) {
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
    inputs.files(rootProject.fileTree("../extra") {
        include("无线耳机_17.6.3.apk", "无线耳机_17.8.1.apk")
    })
    inputs.dir(rootProject.file("packs/examples/sandbox-earbuds"))
    inputs.dir(rootProject.file("packs/cleer.arc3"))
    inputs.dir(rootProject.file("packs/drivers"))
    inputs.dir(rootProject.file("packs/xiaomi.mma"))
    inputs.file(rootProject.file("packs/examples/standard-earbuds/device.btdsl.json5"))
}
