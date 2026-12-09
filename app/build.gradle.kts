plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "app.scratchnotes"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.scratchnotes"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The published release is signed with a key that never enters the repo: its path and
    // password come from the environment at build time. Without them, release builds fall
    // back to the local debug key so anyone can build and sideload their own APK.
    val releaseKeystore = System.getenv("SCRATCH_KEYSTORE")?.takeIf { it.isNotBlank() }
    if (releaseKeystore == null) {
        logger.warn("SCRATCH_KEYSTORE is not set: release builds are signed with the local debug key")
    } else if (System.getenv("SCRATCH_KEYSTORE_PASSWORD").isNullOrBlank()) {
        throw GradleException("SCRATCH_KEYSTORE is set but SCRATCH_KEYSTORE_PASSWORD is empty")
    }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storeType = System.getenv("SCRATCH_KEYSTORE_TYPE") ?: "pkcs12"
                storePassword = System.getenv("SCRATCH_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SCRATCH_KEY_ALIAS") ?: "scratchnotes"
                keyPassword = System.getenv("SCRATCH_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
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
        compose = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    sourceSets {
        // Expose exported Room schemas to migration tests. Robolectric reads the app's
        // merged assets, so they go in debug (never release); androidTest covers devices.
        getByName("debug").assets.srcDirs("$projectDir/schemas")
        getByName("androidTest").assets.srcDirs("$projectDir/schemas")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    // Google Identity Services (AuthorizationClient) for Drive OAuth.
    implementation("com.google.android.gms:play-services-auth:21.6.0")
    // Daily background Drive sync.
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // Tasks.await() for silent token acquisition inside the worker.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    // Local JVM unit tests (plain + Robolectric)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("androidx.test.ext:junit-ktx:1.2.1")
    testImplementation("androidx.room:room-testing:2.7.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // Instrumented UI tests (emulator)
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    // Compose ui-test transitively pulls espresso-core 3.5.x, which crashes on API 34+
    // (InputManager.getInstance reflection). Force a fixed version.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
