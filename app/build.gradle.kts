plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.u4plus.opencode"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    val appVersionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
    val appVersionName = (project.findProperty("appVersionName") as String?) ?: "0.1.0"

    defaultConfig {
        applicationId = "com.u4plus.opencode"
        minSdk = 26
        targetSdk = 28
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("int", "APP_VERSION_CODE", appVersionCode.toString())
        buildConfigField("String", "APP_VERSION_NAME", "\"$appVersionName\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Two packaging variants share everything but the opencode binary: lite
    // downloads it on first run so the APK stays tiny, full ships it inside.
    flavorDimensions += "pkg"
    productFlavors {
        create("lite") {
            dimension = "pkg"
            applicationId = "com.u4plus.opencode"
            versionNameSuffix = "-lite"
            resValue("string", "app_name", "OpenCode")
            buildConfigField("boolean", "BUNDLED_OPENCODE", "false")
        }
        create("full") {
            dimension = "pkg"
            applicationId = "com.u4plus.opencode.full"
            versionNameSuffix = "-full"
            resValue("string", "app_name", "OpenCode Full")
            buildConfigField("boolean", "BUNDLED_OPENCODE", "true")
        }
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("keystore/opencode.jks")
            storePassword = "alpterm"
            keyAlias = "alpterm"
            keyPassword = "alpterm"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("gz", "tgz", "tar", "bin")
    }

    lint {
        // targetSdk 28 is a hard requirement (exec from the app data directory), so the
        // Play Store target-API check is expected and must not abort the release build.
        disable += "ExpiredTargetSdkVersion"
    }

    packaging {
        resources.excludes += setOf("META-INF/*.version", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    implementation(project(":terminal-view"))
    implementation("androidx.core:core:1.13.1")
}
