plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "ai.antigem.box.lsplant"
    compileSdk = 37
    compileSdkMinor = 1
    ndkVersion = libs.versions.androidNdk.get()

    defaultConfig {
        minSdk = 26
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    "-DLSPLANT_BUILD_SHARED=OFF",
                )
                cppFlags += listOf(
                    "-Wno-gnu-string-literal-operator-template",
                    "-Wno-unknown-attributes",
                )
            }
        }
    }

    buildFeatures {
        prefab = true
        buildConfig = false
    }

    packaging {
        jniLibs {
            // Provided directly by the shadowhook AAR to avoid duplicate .so entries when linked via Prefab.
            excludes += "**/libshadowhook.so"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.hiddenapibypass)
    implementation(libs.shadowhook)
}
