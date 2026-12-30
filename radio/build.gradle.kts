plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.raff.radio"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}

// bitchat's code targets Kotlin 2.4; 2.5 turned some of its warnings into errors.
kotlin.compilerOptions.languageVersion = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4

dependencies {
    api(project(":core:mesh"))
    api(project(":carry"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
