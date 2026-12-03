plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
}

android {
    namespace = "com.imatefx.healthmcp"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.imatefx.healthmcp"
        minSdk = 28
        targetSdk = 36
        versionCode = 8
        versionName = "0.3.5"

        // Hosted relay pre-filled for "Pair with code"; self-hosters can still enter their own address.
        buildConfigField("String", "DEFAULT_RELAY_URL", "\"https://health.imatefx.com\"")

        // Instrumented e2e tests (src/androidTest): seed Health Connect on an emulator and run the tools.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing comes only from the environment (CI secrets, or a local shell for a one-off build).
    // Without ANDROID_KEYSTORE_FILE the release APK is built unsigned. The keystore lives in 1Password.
    val releaseKeystore = System.getenv("ANDROID_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // android.* stubs (e.g. Log) return defaults in JVM unit tests instead of throwing.
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.health.connect)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    // Official Health Connect fake (FakeHealthConnectClient + aggregation stubs) for JVM tool tests.
    testImplementation(libs.androidx.health.connect.testing)
    // RelayConnection protocol tests: a real WebSocket server and virtual time for backoff/timeouts.
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)

    // Emulator end-to-end tests (connectedDebugAndroidTest; see .github/workflows/e2e-emulator.yml).
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}

kover {
    reports {
        filters {
            excludes {
                // Generated code: BuildConfig, R, Compose singletons and kotlinx.serialization serializers.
                classes(
                    "com.imatefx.healthmcp.BuildConfig",
                    "com.imatefx.healthmcp.R",
                    "com.imatefx.healthmcp.R$*",
                    "*ComposableSingletons*",
                    "*\$\$serializer",
                )
                // Compose UI and Activities: need a device/instrumentation, not JVM unit tests.
                packages("com.imatefx.healthmcp.ui")
                // Android framework glue (foreground Service and boot BroadcastReceiver) that only runs inside
                // the Android runtime; their logic is a thin shell around RelayConnection.
                classes(
                    "com.imatefx.healthmcp.relay.RelayService*",
                    "com.imatefx.healthmcp.relay.BootReceiver*",
                )
            }
        }
        variant("debug") {
            verify {
                rule("Debug unit-test line coverage") {
                    // Default bound type is COVERED_PERCENTAGE of LINE.
                    minBound(80)
                }
            }
        }
    }
}
