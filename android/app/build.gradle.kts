plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tickip.threadkeeper"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tickip.threadkeeper"
        minSdk = 26
        // 34: keeps the classic (non edge-to-edge) window.
        targetSdk = 34
        // The one place the version lives; the app reads it from BuildConfig.
        versionCode = 10
        versionName = "0.2.8"
    }

    buildFeatures {
        buildConfig = true
    }

    // Release signing comes from the environment (tools/release.sh, or GitHub secrets) and is
    // never stored in the repository. Without it, builds use the Android debug key.
    val keystorePath = System.getenv("THREADKEEPER_KEYSTORE")
    val keystorePassword = System.getenv("THREADKEEPER_KEYSTORE_PASSWORD")
    val hasReleaseKey = !keystorePath.isNullOrEmpty() && !keystorePassword.isNullOrEmpty()

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                storeType = "PKCS12"
                keyAlias = "threadkeeper"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    // FileProvider, for handing a downloaded update to Android's installer.
    implementation("androidx.core:core:1.1.0")
    testImplementation("junit:junit:4.13.2")
}
