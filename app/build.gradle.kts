plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.erictran.sleepsounds"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.erictran.sleepsounds"
        minSdk = 29
        targetSdk = 36
        versionCode = 10
        versionName = "0.10"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // Phones only; the x86 builds of TensorFlow Lite are for emulators on Intel computers.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    testOptions {
        // Lets code that logs run in the unit tests on the computer.
        unitTests.isReturnDefaultValues = true
    }

    androidResources {
        // The model is memory-mapped straight from the APK, which needs it stored uncompressed.
        noCompress += "tflite"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("org.tensorflow:tensorflow-lite:2.17.0")

    testImplementation("junit:junit:4.13.2")
    // Android's own JSON classes are empty stubs in unit tests.
    testImplementation("org.json:json:20250517")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
