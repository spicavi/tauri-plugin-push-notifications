plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.tauri.pushnotifications"
    // For Notification.ProgressStyle. Not 36.1 or later: 36 is what Tauri's own
    // Android library already asks of every consumer's Android Gradle Plugin.
    compileSdk = 36

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric needs Java 21 for API 36; skip those tests on 17.
            if (!JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_21)) {
                it.systemProperty("robolectric.enabledSdks", "26,32,35")
            }
        }
    }
}

dependencies {
    implementation(project(":tauri-android"))
    // FCM. The CONSUMER app must be Firebase-configured (google-services.json
    // + the com.google.gms.google-services Gradle plugin) or registration
    // rejects at runtime — see the README's Android setup section.
    implementation("com.google.firebase:firebase-messaging:24.1.0")
    // The version Tauri's own Android library uses.
    implementation("androidx.appcompat:appcompat:1.6.0")

    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.15.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
