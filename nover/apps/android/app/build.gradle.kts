import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.paparazzi)
}

// NOVER API base URL baked into the build (gradle.properties `nover.apiBaseUrl`,
// -Pnover.apiBaseUrl=…, or NOVER_API_BASE_URL). Empty means "development
// build without an API": the app says so and cannot sign in or connect.
val apiBaseUrl: String = providers.gradleProperty("nover.apiBaseUrl")
    .orElse(providers.environmentVariable("NOVER_API_BASE_URL"))
    .getOrElse("")
    .trim()

require(apiBaseUrl.isEmpty() || Regex("""^https://[A-Za-z0-9.\-]+(:[0-9]{1,5})?(/[A-Za-z0-9._~\-/]*)?$""").matches(apiBaseUrl)) {
    "nover.apiBaseUrl must be empty or an https:// URL (got \"$apiBaseUrl\"). " +
        "Plain-HTTP development servers are set at runtime in the debug build's developer settings."
}

// Public website and support address shown on the Help page (optional; a
// link is hidden when its value is empty). Same sources as the API URL.
val websiteUrl: String = providers.gradleProperty("nover.websiteUrl")
    .orElse(providers.environmentVariable("NOVER_WEBSITE_URL"))
    .getOrElse("")
    .trim()
    .trimEnd('/')
val supportEmail: String = providers.gradleProperty("nover.supportEmail")
    .orElse(providers.environmentVariable("NOVER_SUPPORT_EMAIL"))
    .getOrElse("")
    .trim()

require(websiteUrl.isEmpty() || Regex("""^https://[A-Za-z0-9.\-]+(/[A-Za-z0-9._~\-/]*)?$""").matches(websiteUrl)) {
    "nover.websiteUrl must be empty or an https:// URL (got \"$websiteUrl\")."
}
require(supportEmail.isEmpty() || Regex("""^[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}$""").matches(supportEmail)) {
    "nover.supportEmail must be empty or an e-mail address (got \"$supportEmail\")."
}

android {
    namespace = "net.nover.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "net.nover.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
        buildConfigField("String", "WEBSITE_URL", "\"$websiteUrl\"")
        buildConfigField("String", "SUPPORT_EMAIL", "\"$supportEmail\"")
        // Exactly the ABIs scripts/build-engine.sh builds the engine for.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        localeFilters += listOf("en", "da")
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        checkDependencies = false
        // Newer AndroidX/AGP releases need compileSdk 36; the project is pinned to 35.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// The NOVER engine (Go, ../../mobile) is built into this AAR by
// scripts/build-engine.sh. It is a build output and is not committed.
val engineAar = layout.projectDirectory.file("libs/nover-engine.aar")
val checkEngineAar by tasks.registering {
    description = "Fails with instructions when the NOVER engine AAR has not been built."
    val aar = engineAar.asFile
    doLast {
        if (!aar.isFile) {
            throw GradleException(
                "NOVER engine AAR is missing: ${aar.path}\n" +
                    "Build it first with apps/android/scripts/build-engine.sh " +
                    "(needs Go, the Android NDK and gomobile; see the script header).",
            )
        }
    }
}
tasks.named("preBuild") { dependsOn(checkEngineAar) }

dependencies {
    implementation(files(engineAar))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
