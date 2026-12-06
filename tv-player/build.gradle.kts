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
        // Builds from GitHub Actions carry the run number and commit, so the hub's admin page
        // can tell which build each box has.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.1.0" + (System.getenv("GITHUB_SHA")?.take(7)?.let { "+$it" } ?: "")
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

    testOptions { unitTests { isIncludeAndroidResources = true } }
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
    implementation(libs.zxing.core) // QR code in the video overlay

    // Screen pictures (Robolectric + Roborazzi) into docs/screenshots.
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
}

tasks.withType<Test>().configureEach {
    systemProperty("roborazzi.test.record", "true")
    systemProperty("evs.screenshotDir", rootProject.file("docs/screenshots").absolutePath)
}
