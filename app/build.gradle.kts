plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.m0"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.m0"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("personal") {
            dimension = "distribution"
            applicationIdSuffix = ".personal"
            versionNameSuffix = "-personal"
            buildConfigField("boolean", "PERSONAL_BUILD", "true")
            // The personal build is sideloaded on the owner's phone, never uploaded to Play. Its
            // release type is signed with the same debug key as its debug type, so it installs over
            // a debug install and keeps the data. A release build is what the phone should run day
            // to day: a debug build is debuggable, so Android never compiles its Kotlin ahead of time.
            // The play flavour gets no signing here; its upload key belongs to the owner.
            signingConfig = signingConfigs.getByName("debug")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "PERSONAL_BUILD", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // A separate copy of M0 for answer-quality runs on a real phone: its own package
        // (app.m0.personal.eval) and therefore its own empty database, filled only with the made-up
        // corpus in eval/synthetic. It carries the debug receivers; the owner's app is never touched.
        create("eval") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".eval"
            versionNameSuffix = "-eval"
            matchingFallbacks += listOf("debug")
        }
    }
    sourceSets {
        getByName("eval") {
            java.srcDir("src/debug/java")
            manifest.srcFile("src/debug/AndroidManifest.xml")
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
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:design"))
    implementation(project(":core:data"))
    implementation(project(":extract"))
    implementation(project(":ingest"))
    implementation(project(":intelligence"))
    implementation(project(":billing"))
    implementation(project(":feature:chat"))
    implementation(project(":feature:memory"))
    implementation(project(":feature:search"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(kotlin("test"))
}
