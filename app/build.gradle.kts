import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 签名凭据放在工程根目录的 keystore.properties，不随代码一起分发
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.riolu.vpn"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.riolu.vpn"
        minSdk = 26
        targetSdk = 35
        versionCode = 83
        versionName = "0.0.1-rc83"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        // 构建时间写进包内，装到设备后能直接确认手里是哪一次构建
        val buildStamp = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
        buildConfigField("String", "BUILD_STAMP", "\"$buildStamp\"")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file(
                keystoreProperties.getProperty("storeFile", "keystore/riolu-release.jks"),
            )
            storePassword = keystoreProperties.getProperty("storePassword")
            keyAlias = keystoreProperties.getProperty("keyAlias")
            keyPassword = keystoreProperties.getProperty("keyPassword")
            // minSdk 26 已覆盖 V2/V3 校验，不再启用存在历史风险的 V1 签名
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs {
            // 本地 Linux 环境的运行时（proot 与 loader）要被直接执行，
            // 必须落到设备上的原生库目录，所以这里保留传统打包方式
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libproot.so", "**/libproot-loader.so")
        }
    }
}

// 把许可全文与第三方声明打进安装包 assets/licenses，随 APK 一起分发
val copyLicenseAssets = tasks.register<Copy>("copyLicenseAssets") {
    into(layout.buildDirectory.dir("generated/licenseAssets/licenses"))
    from(rootProject.file("LICENSE"))
    from(rootProject.file("THIRD_PARTY_NOTICES.md"))
    from(rootProject.file("licenses"))
}
val licenseAssetsDir = layout.buildDirectory.dir("generated/licenseAssets").get().asFile
android.sourceSets.getByName("main").assets.srcDir(licenseAssetsDir)
tasks.named("preBuild").configure { dependsOn(copyLicenseAssets) }
tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets")) dependsOn(copyLicenseAssets)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    // ViewModel 聚合首页多路状态流
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // 背罩折射材质：底栏实时采样正下方内容，按轮廓做折射/淡化/轮廓光
    implementation("dev.chrisbanes.haze:haze:2.2.0")
    implementation("dev.chrisbanes.haze:haze-glass:2.2.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Code Mode 脚本沙箱：纯 Java 的 Rhino 引擎，Android 与 JVM 单测都可运行
    implementation("org.mozilla:rhino:1.7.15.1")
    // 聊天公式渲染：JLatexMath 的 Android 版，把 LaTeX 画成位图（资源与字体在 AAR 内）
    implementation("ru.noties:jlatexmath-android:0.2.0")
    // 清单验签：Ed25519。java.security 原生 Ed25519 要 API 33+（minSdk 26 不够），
    // 用 BouncyCastle 纯 Java 实现，见 ManifestVerifier
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    // PDF 正文提取：离线 PDFBox Android 移植版。其加密/公钥处理器才引用 BouncyCastle，
    // 排除该传递依赖，避免与内置验签所用的 BC 版本混杂；加密 PDF 按需密码失败处理
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        exclude(group = "org.bouncycastle")
    }
    // mihomo 内核：gomobile 编译出的 arm64-v8a 库
    implementation(files("libs/mihomo.aar"))
    debugImplementation("androidx.compose.ui:ui-tooling")

    // —— 单元测试（JVM）——
    testImplementation("junit:junit:4.13.2")
    // AppRelease 的清单解析用 org.json，JVM 单测没有 Android 平台实现，补一个真实现
    testImplementation("org.json:json:20240303")
    // 协程测试调度器，供涉及 suspend 的用例使用
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // 本地假服务端，用来验证分块下载、分段响应与线路探测缓存
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
