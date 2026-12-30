plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val ciTagVersion = System.getenv("GITHUB_REF_NAME")
    ?.takeIf { System.getenv("GITHUB_REF")?.startsWith("refs/tags/v") == true }
    ?.removePrefix("v")
    ?.removePrefix("V")
    ?.replace(Regex("-pnk$", RegexOption.IGNORE_CASE), "")
    ?.takeIf { it.isNotBlank() }
val ksPath = System.getenv("SHELLKIT_KEYSTORE_PATH")
val ksPass = System.getenv("SHELLKIT_KEYSTORE_PASS")
val ksAlias = System.getenv("SHELLKIT_KEY_ALIAS")
val ksKeyPass = System.getenv("SHELLKIT_KEY_PASS")
val hasReleaseKeystore = !ksPath.isNullOrBlank() &&
    file(ksPath).exists() &&
    !ksPass.isNullOrBlank() &&
    !ksAlias.isNullOrBlank() &&
    !ksKeyPass.isNullOrBlank()

android {
    namespace = "dev.shellkit.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.shellkit.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 33 + ciRunNumber
        versionName = ciTagVersion ?: "0.1.33-beta"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("full") {
            dimension = "edition"
            buildConfigField("boolean", "PNK_ONLY", "false")
            resValue("string", "app_name", "ShellKit")
        }
        create("pnk") {
            dimension = "edition"
            applicationIdSuffix = ".pnk.diag"
            versionNameSuffix = "-diag"
            buildConfigField("boolean", "PNK_ONLY", "true")
            resValue("string", "app_name", "ShellKit Diag")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython("/usr/bin/python3")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.github.luben:zstd-jni:1.5.7-9@aar")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.luben:zstd-jni:1.5.7-9")
}
