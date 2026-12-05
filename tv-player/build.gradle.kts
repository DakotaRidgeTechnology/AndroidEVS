plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.dakotaridge.evs.tv"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.dakotaridge.evs.tv"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    // Release builds are signed with the EVS key when it is provided (GitHub Actions, or a
    // PC that has it): EVS_SIGNING_KEYSTORE = path to the keystore, EVS_SIGNING_PASSWORD.
    // The key is never in the repo; see README, "Building and signing the apps".
    val evsKeystore = System.getenv("EVS_SIGNING_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (evsKeystore != null) create("evs") {
            storeFile = evsKeystore
            storePassword = System.getenv("EVS_SIGNING_PASSWORD")
            keyAlias = System.getenv("EVS_SIGNING_ALIAS") ?: "evs"
            keyPassword = System.getenv("EVS_SIGNING_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (evsKeystore != null) signingConfig = signingConfigs.getByName("evs")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":protocol"))
    implementation(libs.ktor.client.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
}
