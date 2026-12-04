plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.glyphwave"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.glyphwave"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Firma con la chiave di debug così l'APK release è installabile subito.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Nothing Glyph Matrix Developer Kit (glyph-matrix-sdk-2.0.aar)
    implementation(files("libs/glyph-matrix-sdk-2.0.aar"))
}
