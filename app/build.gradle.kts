plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.raff.mesh"
    // Compose and Backdrop are built against these minor releases of Android 17.
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "app.raff.messenger"
        minSdk = 26
        targetSdk = 37
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.1.$versionCode"
        buildConfigField("String", "SITE_URL", "\"${System.getenv("RAFF_SITE_URL") ?: "https://raffbooks.duckdns.org"}\"")
    }

    signingConfigs.getByName("debug") {
        // Shared test key, so a newer test APK installs over an older one. Never for the store.
        storeFile = file("test.keystore")
        storePassword = "android"
        keyAlias = "raff-test"
        keyPassword = "android"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1,versions/9/OSGI-INF/MANIFEST.MF}"
    lint { abortOnError = false }
}

dependencies {
    implementation(project(":radio"))
    implementation(project(":site"))
    implementation(libs.androidx.security.crypto)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.graphics.shapes)
    implementation(libs.navigation3.ui)
    implementation(libs.androidx.paging.compose)
    implementation(libs.androidx.room.paging)
    implementation(libs.accompanist.permissions)
    implementation(libs.lottie.compose)
    implementation(libs.backdrop)
    implementation(libs.shimmer)
    implementation(libs.lucide)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime)
}
