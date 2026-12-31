plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.4.10"
}

android {
    namespace = "app.raff.mesh"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.raff.mesh"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { buildConfig = false }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.google.android.gms:play-services-nearby:19.5.1")
    // ٣١ ديسمبر ٢٠٢٦: رفع الرسايل الأوفلاين للسيرفر (بند ١ و٢).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // تشفير الرسالة بين الجهازين — مكتبة جاهزة (Apache-2.0)، مفيش كريبتو بالإيد.
    implementation("com.google.crypto.tink:tink-android:1.15.0")
}
