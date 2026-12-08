import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val touchMixerOutDir = layout.buildDirectory.dir("generated/touchMixerJniLibs")

android {
    namespace = "com.endfield.combatassist"
    compileSdk = 37
    ndkVersion = providers.gradleProperty("sudongzai.ndkVersion").orElse("29.0.13599879").get()

    defaultConfig {
        applicationId = "com.endfield.combatassist"
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 10
        versionName = "0.4.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
                arguments += "-DSDZ_LITERT_VERSION=${libs.versions.litert.get()}"
                cppFlags += listOf("-O2", "-std=c++20")
            }
        }
    }

    flavorDimensions += "runtime"
    productFlavors {
        create("standard") {
            dimension = "runtime"
            buildConfigField("boolean", "QNN_INCLUDED", "false")
            buildConfigField("String", "RUNTIME_FLAVOR", "\"standard\"")
        }
        create("qnn") {
            dimension = "runtime"
            buildConfigField("boolean", "QNN_INCLUDED", "true")
            buildConfigField("String", "RUNTIME_FLAVOR", "\"qnn\"")
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("fieldtest").map { it.toBoolean() }.getOrElse(false)) {
                applicationIdSuffix = ".fieldtest"
                versionNameSuffix = "-fieldtest"
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    packaging {
        jniLibs {
            // Must extract libtouch_mixer.so to nativeLibraryDir with +x so su can exec it directly,
            // and extract QNN HTP / Skel libs so FastRPC DSP driver can locate them via ADSP_LIBRARY_PATH.
            useLegacyPackaging = true
            pickFirsts += setOf("**/libc++_shared.so")
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories.add(touchMixerOutDir.get().asFile.absolutePath)
        }
    }
}

// A device-specific SDK build can supply the matching official NeuroPilot adapter locally.
// Leaving the property unset always builds the ROM-adapter APK, including after a local SDK build.
providers.gradleProperty("sudongzai.neuronAdapter").orNull?.let { path ->
    val adapter = file(path)
    require(adapter.isFile && adapter.name in setOf("libneuronusdk_adapter.mtk.so", "libneuronusdk_adapter.so")) {
        "sudongzai.neuronAdapter must point to the official arm64 v8 or v9 NeuroPilot adapter .so"
    }
    val outputDir = layout.buildDirectory.dir("generated/neuronAdapterJniLibs")
    val stageNeuronAdapter = tasks.register<Sync>("stageNeuronAdapter") {
        from(adapter) { into("arm64-v8a") }
        into(outputDir)
    }
    android.sourceSets.getByName("main").jniLibs.directories.add(outputDir.get().asFile.absolutePath)
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
        dependsOn(stageNeuronAdapter)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

fun resolveHostPrebuilt(): String {
    val osName = System.getProperty("os.name").lowercase()
    val osArch = System.getProperty("os.arch").lowercase()
    return when {
        osName.contains("win") -> "windows-x86_64"
        osName.contains("mac") -> if (osArch.contains("aarch64") || osArch.contains("arm64")) "darwin-arm64" else "darwin-x86_64"
        else -> "linux-x86_64"
    }
}

fun resolveSdkDir(): File {
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.isFile) {
        val props = Properties()
        localPropsFile.inputStream().use { props.load(it) }
        val dir = props.getProperty("sdk.dir")
        if (!dir.isNullOrBlank()) return File(dir)
    }
    val envHome = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
    require(!envHome.isNullOrBlank()) { "Android SDK directory not found in local.properties or ANDROID_HOME" }
    return File(envHome)
}

val buildTouchMixer by tasks.registering(Exec::class) {
    val srcFile = layout.projectDirectory.file("src/main/cpp/touch_mixer.cpp")
    val outFile = touchMixerOutDir.map { it.file("arm64-v8a/libtouch_mixer.so") }
    val ndkVer = android.ndkVersion
    inputs.files(srcFile, layout.projectDirectory.file("src/main/cpp/emergency_stop_key.h"))
    outputs.file(outFile)

    doFirst {
        val sdkDir = resolveSdkDir()
        val ndkDir = File(sdkDir, "ndk/$ndkVer")
        val clangName = if (System.getProperty("os.name").lowercase().contains("win")) "clang++.exe" else "clang++"
        val clang = File(ndkDir, "toolchains/llvm/prebuilt/${resolveHostPrebuilt()}/bin/$clangName")
        require(clang.isFile) { "NDK clang++ not found at: ${clang.absolutePath}" }

        val targetFile = outFile.get().asFile
        targetFile.parentFile.mkdirs()

        commandLine(
            clang.absolutePath,
            "--target=aarch64-linux-android29",
            "-O2",
            "-std=c++20",
            "-fPIE",
            "-pie",
            "-static-libstdc++",
            "-Wall",
            "-Wextra",
            srcFile.asFile.absolutePath,
            "-o",
            targetFile.absolutePath,
        )
    }
}

tasks.named("preBuild") {
    dependsOn(buildTouchMixer)
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(buildTouchMixer)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.litert.runtime) {
        // Models come from local storage. LiteRT's optional Play AI Delivery backend is unused.
        exclude(group = "com.google.android.play", module = "ai-delivery")
    }
    implementation(libs.litert.mediatek)
    implementation(libs.onnxruntime.android)
    "qnnImplementation"(libs.onnxruntime.android.qnn)
    "qnnImplementation"(libs.qnn.runtime)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.libsu.core)

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.ui.tooling)
}
