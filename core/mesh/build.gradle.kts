plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "com.bitchat.android.core.mesh"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false }
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
}

// bitchat's code targets Kotlin 2.4; 2.5 turned some of its warnings into errors.
kotlin.compilerOptions.languageVersion = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4

dependencies {
    api(project(":core:domain"))
    api(libs.kotlinx.coroutines.android)
    api(libs.javax.inject)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.bouncycastle)
    implementation(libs.tink)
    implementation(libs.gson)
    implementation(libs.androidx.security.crypto)
}
