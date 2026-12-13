// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// One BouncyCastle in the APK. pdfbox-android 2.0.27 pulls the jdk15to18 1.72 jars; the backup
// format (core/data, Argon2id) uses jdk18on 1.77. Both ship the same org.bouncycastle classes, so
// AGP's duplicate-class check fails the APK. Substitute the older line with the newer one everywhere.
subprojects {
    configurations.configureEach {
        resolutionStrategy.dependencySubstitution {
            listOf("bcprov", "bcpkix", "bcutil").forEach { artifact ->
                substitute(module("org.bouncycastle:$artifact-jdk15to18"))
                    .using(module("org.bouncycastle:$artifact-jdk18on:${libs.versions.bouncycastle.get()}"))
                    .because("pdfbox-android and the backup crypto must share one BouncyCastle")
            }
        }
    }
}
