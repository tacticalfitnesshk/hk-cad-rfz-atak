import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("atak-takdev-plugin")
}

val atakVersion = project.findProperty("ATAK_VERSION")?.toString() ?: "5.2.0"
val pluginVersion = project.findProperty("PLUGIN_VERSION")?.toString() ?: "1.0.0"

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "hk.cad.rfz.atak"
    compileSdk = 34

    defaultConfig {
        applicationId = "hk.cad.rfz.atak"
        minSdk = 21
        targetSdk = 33
        versionCode = 1
        versionName = pluginVersion

        buildConfigField(
            "String",
            "DEFAULT_KMZ_URL",
            "\"https://raw.githubusercontent.com/tacticalfitnesshk/hk-cad-rfz-atak/main/latest/HK_RFZ_Latest.kmz\""
        )
        buildConfigField(
            "String",
            "DEFAULT_STATUS_URL",
            "\"https://raw.githubusercontent.com/tacticalfitnesshk/hk-cad-rfz-atak/main/latest/status.json\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "application"
    productFlavors {
        create("civ") {
            dimension = "application"
            manifestPlaceholders["atakApiVersion"] = "com.atakmap.app@$atakVersion.CIV"
        }
    }

    signingConfigs {
        create("debugSign") {
            val storePath = localProps.getProperty("takDebugKeyFile")
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = localProps.getProperty("takDebugKeyFilePassword", "android")
                keyAlias = localProps.getProperty("takDebugKeyAlias", "androiddebugkey")
                keyPassword = localProps.getProperty("takDebugKeyPassword", "android")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles("proguard-gradle.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
