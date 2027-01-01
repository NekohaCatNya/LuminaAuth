plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val compileSdkVersion = 37
val compileSdkMinorVersion = 2 // miuix 0.9.5-rc07 的 AAR 要求 minCompileMinorSdk=2（compileSdk 37.2）
val targetSdkVersion = 34

android {
    namespace = "com.luminaauth"
    compileSdk = compileSdkVersion
    compileSdkMinor = compileSdkMinorVersion
    ndkVersion = "25.2.9519653"

    defaultConfig {
        applicationId = "com.luminaauth"
        minSdk = 29
        multiDexEnabled = true
        targetSdk = targetSdkVersion
        versionCode = 344
        versionName = "1.2.0"
        buildConfigField("int", "COMPILE_SDK", compileSdkVersion.toString())

        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    splits {
        // 只出 3 个包：universal（all）+ arm64-v8a + x86_64
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        create("release") {
            // 签名文件与口令只保留在本地/CI Secret，仓库不提交任何密钥材料
            System.getenv("LUMINA_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }?.let { storeFile = file(it) }
            storePassword = System.getenv("LUMINA_STORE_PASSWORD").orEmpty()
            keyAlias = "schoolautologin"
            keyPassword = System.getenv("LUMINA_KEY_PASSWORD").orEmpty()
            // v3-only 会被部分 MIUI 安装器判为“解析软件包时出现问题(33)”，强制走 v2
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = false
        }
    }

    buildTypes {
        release {
            // 启用 R8 压缩/混淆/资源缩减；类名映射见根目录 R8-类名映射.md
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    packaging {
        // 压缩 DEX（minSdk>=28 时 AGP 默认未压缩，导致 APK 偏大）
        // 仅压缩 dex；原生库 .so 仍保持 Stored 页对齐，不影响安装
        dex {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
    }
}


dependencies {
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    // OOBE 第二/三页顶部动图：直接播放 HyperOS 4 OOBE 提取的 Lottie JSON
    implementation("com.airbnb.android:lottie-compose:6.7.1")

    implementation(files("libs/preference-1.2.1.aar"))
    implementation(files("libs/recyclerview-1.3.2.aar"))
    implementation(files("libs/miuix-ui.aar"))
    implementation(files("libs/miuix-icons-symbol.aar"))
    implementation(files("libs/miuix-blur.aar"))
    implementation(files("libs/miuix-glass.aar"))
    implementation(files("libs/miuix-material.aar"))
    implementation(files("libs/miuix-preference.aar"))
    implementation(files("libs/miuix-core.aar"))
    implementation(files("libs/miuix-squircle.aar"))
    implementation(files("libs/miuix-shader.aar"))
    implementation(files("libs/material-color-utilities.aar"))
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
