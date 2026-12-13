// Golden-set evaluation harness (docs/07-quality/EVAL_GOLDEN_SET.md).
//
// src/main     pure Kotlin: manifest + query-set parsing, scoring, metrics, report. No Android
//              classes, so it is covered by ordinary JVM unit tests (`:eval:testDebugUnitTest`).
// src/androidTest  the on-device runner. Retrieval runs on Android SQLite (FTS5/FTS4), ML Kit OCR
//              and PdfRenderer, none of which exist on the JVM, so the corpus has to be ingested
//              and queried on a phone or emulator. Driven by scripts/run-eval.ps1.
//
// The runner is a plain android.app.Instrumentation, not AndroidJUnitRunner: the harness emits a
// report, it is not a pass/fail test class, and it needs no androidx.test artifacts.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.m0.eval"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "app.m0.eval.EvalInstrumentation"
    }

    testOptions {
        // A test APK that targets minSdk is refused or warned about by newer Android releases.
        targetSdk = 35
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":extract"))
    implementation("com.google.code.gson:gson:2.10.1")

    androidTestImplementation(project(":core:domain"))
    androidTestImplementation(project(":core:data"))
    androidTestImplementation(project(":ingest"))
    androidTestImplementation(project(":intelligence"))
    androidTestImplementation(libs.androidx.core.ktx)
    androidTestImplementation(libs.kotlinx.coroutines.core)
    androidTestImplementation(libs.kotlinx.coroutines.android)

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    // QueryRouter is plain Kotlin, so the sample's route column can be checked on the JVM.
    testImplementation(project(":intelligence"))
}

// The instrumentation here is a report generator that needs a corpus pushed to the device first
// (scripts/run-eval.ps1). Started by a blanket `connectedAndroidTest` it would have nothing to
// evaluate and would show up as a failure in an unrelated device-test run.
tasks.configureEach {
    if (name.startsWith("connected") && name.endsWith("AndroidTest")) enabled = false
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    useJUnitPlatform()
    // The sample corpus and example manifests are read from the module directory.
    workingDir = projectDir
}
