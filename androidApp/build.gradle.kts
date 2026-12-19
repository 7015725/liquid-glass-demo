import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

data class FlowglassSigning(
    val storeFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String,
)

fun environmentSigning(): FlowglassSigning? {
    val path = System.getenv("FLOWGLASS_KEYSTORE_PATH")?.takeIf { it.isNotBlank() } ?: return null
    val storePassword = System.getenv("FLOWGLASS_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } ?: return null
    val keyAlias = System.getenv("FLOWGLASS_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: return null
    val keyPassword = System.getenv("FLOWGLASS_KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: return null
    val storeFile = File(path)
    if (!storeFile.isFile) return null
    return FlowglassSigning(storeFile, storePassword, keyAlias, keyPassword)
}

fun localSigning(): FlowglassSigning? {
    val propertiesFile = File(System.getProperty("user.home"), ".flowglass/signing/signing.properties")
    if (!propertiesFile.isFile) return null
    val properties = Properties().apply { propertiesFile.inputStream().use { load(it) } }
    val storeFileValue = properties.getProperty("storeFile")?.takeIf { it.isNotBlank() } ?: return null
    val storeFile = File(storeFileValue).let { if (it.isAbsolute) it else File(propertiesFile.parentFile, storeFileValue) }
    if (!storeFile.isFile) return null
    val storePassword = properties.getProperty("storePassword")?.takeIf { it.isNotBlank() } ?: return null
    val keyAlias = properties.getProperty("keyAlias")?.takeIf { it.isNotBlank() } ?: return null
    val keyPassword = properties.getProperty("keyPassword")?.takeIf { it.isNotBlank() } ?: return null
    return FlowglassSigning(storeFile, storePassword, keyAlias, keyPassword)
}

val flowglassSigning = environmentSigning() ?: localSigning()
if (flowglassSigning == null) {
    logger.warn("FlowGlass signing: no fixed key found in FLOWGLASS_KEYSTORE_PATH or ~/.flowglass/signing/signing.properties; release packaging will be refused.")
}

android {
    namespace = "com.flowglass.demo"
    // Miuix 0.9.5-rc05 AAR metadata declares minCompileSdk=37 / minCompileMinorSdk=2.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.flowglass.demo"
        minSdk = 26
        targetSdk = 37
        versionCode = 330
        versionName = "0.8.0-alpha292"
        androidResources.localeFilters += arrayOf("zh", "en")
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    signingConfigs {
        create("release") {
            if (flowglassSigning != null) {
                storeFile = flowglassSigning.storeFile
                storePassword = flowglassSigning.storePassword
                keyAlias = flowglassSigning.keyAlias
                keyPassword = flowglassSigning.keyPassword
                storeType = "JKS"
            }
        }
    }

    buildTypes {
        debug {
            // Debug builds must never carry the shipping identity.
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // No silent fallback: a release without the fixed key is a configuration error, not a debug build.
            signingConfig = flowglassSigning?.let { signingConfigs.getByName("release") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            vcsInfo.include = false
        }
    }
    // Refuse to package a release APK when the fixed key is absent instead of falling back silently.
    gradle.taskGraph.whenReady {
        if (flowglassSigning == null && allTasks.any { it.name == "packageRelease" }) {
            throw GradleException(
                "FlowGlass signing: fixed release key missing (FLOWGLASS_KEYSTORE_PATH/PASSWORD/ALIAS/KEY_PASSWORD " +
                    "or ~/.flowglass/signing/signing.properties). Refusing to package a release APK with the debug key.",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        aidl = true
    }
    packaging {
        resources {
            excludes += arrayOf(
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "kotlin/**",
                "META-INF/*.version",
                "META-INF/**/LICENSE.txt"
            )
        }
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    lint {
        checkReleaseBuilds = false
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Compose tests use a process-wide recomposer; isolate test classes so a later
        // Robolectric class cannot inherit a paused/finished Compose clock.
        unitTests.all {
            it.forkEvery = 1
            it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("flowglass-${output.versionName.get()}.apk")
        }
    }
}

dependencies {
    implementation(project(":engine"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.kyant.shapes)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(project(":backdrop"))
    implementation("org.mozilla:rhino:1.9.2")
    // 现代 ES2023 JavaScript 引擎：QuickJS-NG（默认新脚本引擎，arm64-v8a 16KB 对齐）
    implementation("io.github.dokar3:quickjs-kt:1.1.4")
    // Java 代码解释器：BeanShell 2.0b6（纯解释，不生成 dex）
    implementation("org.apache-extras.beanshell:bsh:2.0b6")
    // 二维码生成与解析：ZXing Core 纯逻辑库
    implementation("com.google.zxing:core:3.5.3")
    // 跨 ROM 与混淆字节码检索：DexKit（仅在主 App 进程按需运行，绝不注入 system_server / 目标进程）
    implementation("org.luckypray:dexkit:2.3.1")
    // Shizuku 特权通道：纯 Java/AIDL（零 .so），未 Root 设备经无线调试/ADB 复用 PrivilegedOps
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(platform(libs.sora.editor.bom))
    implementation(libs.sora.editor)
    implementation(libs.sora.language.textmate)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.libxposed.service)
    compileOnly("de.robv.android.xposed:api:82")
    compileOnly(libs.libxposed.api)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
