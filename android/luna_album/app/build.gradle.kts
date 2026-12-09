import com.android.build.gradle.internal.api.BaseVariantOutputImpl
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

val appCode: String = providers.gradleProperty("app.code").getOrElse("App")
val appVersionName: String = providers.gradleProperty("app.versionName").getOrElse("0.0.0")
val appVersionCode: Int = providers.gradleProperty("app.versionCode").getOrElse("1").toInt()
val gitShortHash: String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short", "HEAD") }
        .standardOutput.asText.get().trim()
}.getOrDefault("nogit")
val buildDate: String = SimpleDateFormat("yyyyMMdd").format(Date())

// keystore.properties 不入库；不存在时 debug 回退默认签名，release 构建显式报错
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.gitlab.arturbosch.detekt")
}

android {
    namespace = "com.xsh.lunaalbum"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xsh.lunaalbum"
        // minSdk 29: MediaStore scoped storage insert path (FR-008/FR-017);
        // verify device OPPO Ace2 is far above.
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("shared") {
            storeFile = ksProps["storeFile"]?.let { rootProject.file(it.toString()) }
            storePassword = ksProps["storePassword"]?.toString()
            keyAlias = ksProps["keyAlias"]?.toString()
            keyPassword = ksProps["keyPassword"]?.toString()
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = ksProps["storeFile"]?.let { signingConfigs.getByName("shared") }
                ?: signingConfigs.getByName("debug")
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("shared")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    applicationVariants.all {
        val variant = this
        outputs.all {
            (this as BaseVariantOutputImpl).outputFileName =
                "$appCode-${variant.versionName}-${variant.buildType.name}-$gitShortHash-$buildDate.apk"
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("detekt.yml"))
    parallel = true
}

dependencies {
    detektPlugins("io.gitlab.arturbosch.detekt:detekt-formatting:1.23.8")
    detektPlugins("io.nlopez.compose.rules:detekt:0.4.22")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
