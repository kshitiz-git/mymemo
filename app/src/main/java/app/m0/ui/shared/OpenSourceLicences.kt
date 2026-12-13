package app.m0.ui.shared

/**
 * One line of the licence list in Settings. [mavenGroups] ties the entry to `gradle/libs.versions.toml`:
 * a unit test fails when a library is added to the catalogue without an entry here.
 */
internal data class OpenSourceNotice(
    val name: String,
    val licence: String,
    val detail: String,
    val mavenGroups: List<String> = emptyList(),
    /**
     * The licence texts shipped in `app/src/main/assets`, copied verbatim from the library itself.
     * MIT and Bouncy Castle require the permission notice, and Apache-2.0 a copy of the licence, so
     * naming the licence is not enough. Empty for Google's service terms, which are linked instead.
     */
    val fullTextAssets: List<String> = emptyList()
)

internal const val APACHE_2_0_TEXT = "licenses/Apache-2.0.txt"

/**
 * Everything bundled in the app other than M0's own code. Model weights are covered by the Gemma
 * section of the dialog, not here. Bouncy Castle ships for the backup key derivation (Argon2id) and
 * PDFBox's encrypted-PDF support; there is no SQLCipher or zstd in this build.
 */
internal val OPEN_SOURCE_NOTICES: List<OpenSourceNotice> = listOf(
    OpenSourceNotice(
        name = "llama.cpp and ggml",
        licence = "MIT",
        detail = "Runs the on-device models. Copyright (c) 2023-2026 The ggml authors. " +
            "Includes nlohmann/json, Copyright (c) 2013-2025 Niels Lohmann, also MIT.",
        fullTextAssets = listOf("licenses/llama.cpp-MIT.txt", "licenses/nlohmann-json-MIT.txt")
    ),
    OpenSourceNotice(
        name = "PDFBox-Android",
        licence = "Apache License 2.0",
        detail = "Reads text from PDF files. An Android port of Apache PDFBox by Tom Roush.",
        mavenGroups = listOf("com.tom-roush"),
        fullTextAssets = listOf(APACHE_2_0_TEXT)
    ),
    OpenSourceNotice(
        name = "ML Kit Text Recognition and Barcode Scanning",
        licence = "Google ML Kit Terms of Service",
        detail = "Reads text and QR codes from images on the phone. Terms: developers.google.com/ml-kit/terms.",
        mavenGroups = listOf("com.google.mlkit")
    ),
    OpenSourceNotice(
        name = "Jetpack Compose and Material 3",
        licence = "Apache License 2.0",
        detail = "The screens: UI, Foundation, Material 3 and Material Icons, Copyright The Android Open Source Project.",
        mavenGroups = listOf("androidx.compose"),
        fullTextAssets = listOf(APACHE_2_0_TEXT)
    ),
    OpenSourceNotice(
        name = "AndroidX Core, Activity, Lifecycle, Navigation, WorkManager and DocumentFile",
        licence = "Apache License 2.0",
        detail = "Copyright The Android Open Source Project.",
        mavenGroups = listOf(
            "androidx.core", "androidx.activity", "androidx.lifecycle",
            "androidx.navigation", "androidx.work", "androidx.documentfile"
        ),
        fullTextAssets = listOf(APACHE_2_0_TEXT)
    ),
    OpenSourceNotice(
        name = "Kotlin standard library and kotlinx.coroutines",
        licence = "Apache License 2.0",
        detail = "Copyright JetBrains s.r.o. and Kotlin Programming Language contributors.",
        mavenGroups = listOf("org.jetbrains.kotlinx", "org.jetbrains.kotlin"),
        fullTextAssets = listOf(APACHE_2_0_TEXT)
    ),
    OpenSourceNotice(
        name = "Bouncy Castle",
        licence = "Bouncy Castle Licence (MIT)",
        detail = "Derives the backup key (Argon2id) and opens password-protected PDFs. " +
            "Copyright (c) 2000-2023 The Legion of the Bouncy Castle Inc.",
        mavenGroups = listOf("org.bouncycastle"),
        fullTextAssets = listOf("licenses/BouncyCastle-MIT.txt")
    ),
    OpenSourceNotice(
        name = "Google Play Billing Library",
        licence = "Android Software Development Kit License",
        detail = "Part of both builds. Only the Play Store build ever starts it.",
        mavenGroups = listOf("com.android.billingclient")
    )
)
