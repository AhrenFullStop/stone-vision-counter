plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ahrenfullstop.stonevisioncounter"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.ahrenfullstop.stonevisioncounter"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        // Sideloaded to specific phones, not distributed via Play Store —
        // arm64-v8a covers virtually every Android device since ~2017;
        // armeabi-v7a as a fallback for older hardware. Dropping x86/x86_64
        // (emulator-only ABIs) roughly halves the APK size.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    sourceSets {
        getByName("main").kotlin.srcDirs("src/main/kotlin")
        getByName("test").kotlin.srcDirs("src/test/kotlin")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

val cameraxVersion = "1.4.1"

dependencies {
    // Pinned to 4.9.0 (not the newer 5.x) to match org.openpnp:opencv:4.9.0-0
    // below exactly — same OpenCV version, same org.opencv.* API layout, so
    // StoneCounter compiles identically against both and the JVM unit tests
    // verify the exact code that ships (5.x moved some constants, e.g.
    // distance-transform types, into new packages).
    implementation("org.opencv:opencv:4.9.0")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    testImplementation("junit:junit:4.13.2")
    // Desktop OpenCV build for JVM unit tests — same org.opencv.* API as the
    // Android AAR above, so StoneCounter needs no test-only code path. The
    // AAR is excluded below since both jars define the same classes and the
    // AAR's native libs are Android-only (would UnsatisfiedLinkError on the
    // desktop JVM that runs unit tests).
    testImplementation("org.openpnp:opencv:4.9.0-0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// Android Gradle plugin names the unit-test classpath configurations per
// build variant (testDebugCompileClasspath, testDebugUnitTestRuntimeClasspath,
// ...), created lazily — configureEach catches all of them by name pattern
// rather than guessing the exact variant name.
configurations.configureEach {
    if (name.startsWith("test") && (name.contains("CompileClasspath") || name.contains("RuntimeClasspath"))) {
        exclude(group = "org.opencv", module = "opencv")
    }
}
