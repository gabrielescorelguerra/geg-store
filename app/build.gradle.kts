plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// O CI passa -PbuildNumber=N; o release recebe a tag "build-N" e o app versionName "build-N".
val buildNumber = (findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.geg.store"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.geg.store"
        minSdk = 24
        targetSdk = 34
        versionCode = buildNumber
        versionName = "build-$buildNumber"
    }
    signingConfigs {
        create("fixed") {
            // Vem de GitHub Secrets via variáveis de ambiente (nunca commitado).
            storeFile = System.getenv("KEYSTORE_FILE")?.let { file(it) }
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
