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

dependencies {
    api(project(":core:mesh"))
    api(project(":carry"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
