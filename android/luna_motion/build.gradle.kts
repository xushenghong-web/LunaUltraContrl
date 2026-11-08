// Luna Motion — root build. Version anchors per android-kotlin-standard /
// android-app-builder apk-naming baseline (AGP 8.7.3 / Kotlin 2.0.21 / detekt 1.23.8).
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("io.gitlab.arturbosch.detekt") version "1.23.8" apply false
}
