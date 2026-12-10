plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "ai.antigem.box.sample.mod82"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "ai.antigem.box.sample.mod82"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(project(":xposed-bridge"))
}
