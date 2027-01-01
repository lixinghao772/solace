import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.yuwen.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.yuwen.warm"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "0.5.6"
        vectorDrawables { useSupportLibrary = true }
        ndk {
            // arm64-v8a 给真机；x86_64 给电脑模拟器调试，避免打包 32 位冗余原生库
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.SF", "/META-INF/*.RSA", "/META-INF/*.EC")
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-opt-in=kotlin.RequiresOptIn", "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Kyant0 / AndroidLiquidGlass 液态玻璃（Apache-2.0）
    implementation("io.github.kyant0:backdrop:1.0.3")

    // 端侧零样本声音克隆推理（sherpa-onnx, Apache-2.0，ORT 由下方统一版本提供）与 tar.bz2 解压
    implementation(files("libs/sherpa-onnx-v1.13.5-noort.aar"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
    implementation("org.apache.commons:commons-compress:1.27.1")

    // 微信截图本地中文 OCR（不消耗任何 Token，图片不出手机）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
}
