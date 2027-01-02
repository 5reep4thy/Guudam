import java.time.Duration

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.guudam.chat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.guudam.chat"
        minSdk = 28
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
        // Real phones. The x86_64 library is only added to debug builds, for emulators.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        debug { ndk { abiFilters += "x86_64" } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        // The library's builds for desktop computers, which the tests use, and its test hooks.
        resources.excludes += listOf("libsignal_jni*.dylib", "signal_jni*.dll", "libsignal_jni*.so")
        jniLibs.excludes += "**/libsignal_jni_testing.so"
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Signal's library is compiled for Java 21. Android's own tools convert it for the app.
                it.javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
                it.maxHeapSize = "768m"
                it.timeout.set(Duration.ofMinutes(5))
                it.testLogging { events("started", "passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
                it.maxParallelForks = 3  // most of the time goes into waiting
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            }
        }
    }
}

// Signal's library comes with its debug symbols, over 100 MB of them. The Android tools remove them if
// the NDK is installed. Otherwise this does, with LLVM from Homebrew (brew install llvm).
val strip = listOf("/opt/homebrew/opt/llvm/bin/llvm-strip", "/usr/local/opt/llvm/bin/llvm-strip", "/usr/bin/llvm-strip").map(::File).firstOrNull { it.canExecute() }
tasks.matching { it.name.matches(Regex("strip(Debug|Release)DebugSymbols")) }.configureEach {
    doLast {
        val large = outputs.files.asFileTree.filter { it.extension == "so" && it.length() > 60_000_000 }.files
        if (large.isNotEmpty() && strip == null) logger.warn("The app will be over 200 MB: install the Android NDK or LLVM to make it smaller.")
        if (strip != null) large.forEach { file ->
            check(ProcessBuilder(strip.path, "--strip-unneeded", file.path).inheritIO().start().waitFor() == 0) { "Cannot strip ${file.name}" }
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation("org.signal:libsignal-android:0.110.0")
    implementation("net.zetetic:sqlcipher-android:4.12.0")
    implementation("androidx.sqlite:sqlite:2.5.2")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")

    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.sqlite:sqlite-framework:2.5.2")
    testImplementation(platform("androidx.compose:compose-bom:2025.06.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.3.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
