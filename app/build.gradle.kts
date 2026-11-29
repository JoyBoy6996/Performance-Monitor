plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.framescope.monitor"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.qstats.fpsmonitor"
        minSdk = 26
        targetSdk = 36
        versionCode = 58
        versionName = "1.2.39"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                it.testLogging {
                    events("passed", "skipped", "failed")
                    showExceptions = true
                    showCauses = true
                    showStackTraces = true
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    // No key or password lives in this project. Debug uses Android's own
    // debug key. A release is signed only when the four secrets are supplied
    // by the release environment.
    val releaseKeystore = System.getenv("FRAME_SCOPE_KEYSTORE_FILE")
        ?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = rootProject.file(releaseKeystore)
                storePassword = System.getenv("FRAME_SCOPE_KEYSTORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("FRAME_SCOPE_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("FRAME_SCOPE_KEY_PASSWORD").orEmpty()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseKeystore != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs = freeCompilerArgs + listOf(
            "-opt-in=kotlin.RequiresOptIn",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi"
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    systemProperty("robolectric.dependency.repo.id", "central-mirror")
    // Robolectric's native graphics runtime has no Linux/aarch64 binary. On an
    // ARM development machine the pixel tests cannot run at all; skip only
    // those two classes there and run the full suite everywhere else.
    if (System.getProperty("os.arch").contains("aarch64")) {
        exclude("**/UiSnapshotTest.class", "**/PdfRenderTest.class")
    }
}

// Conscrypt is required on the device for ADB-over-TLS, but its native library
// is an Android .so. Robolectric runs the unit tests on the JVM and tries to
// load that .so as a security provider, which fails every Android test. Keep
// the dependency in the APK and leave it out of the JVM test classpaths only.
configurations {
    matching { it.name.contains("UnitTest") }.all {
        exclude(group = "org.conscrypt", module = "conscrypt-android")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Verified ADB-over-TLS stack: SPAKE2 pairing, TLS 1.3 and RSA auth,
    // plus Conscrypt and the Android port of sun.security.x509 for the key.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
