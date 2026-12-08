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
        versionCode = 2
        versionName = "1.1"
    }

    // Chiave fissa inclusa nel progetto: ogni APK compilato (anche su GitHub) ha la
    // stessa firma, così gli aggiornamenti si installano sopra la versione precedente.
    signingConfigs {
        create("glyphwave") {
            storeFile = file("glyphwave.keystore")
            storePassword = "glyphwave"
            keyAlias = "glyphwave"
            keyPassword = "glyphwave"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("glyphwave")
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
