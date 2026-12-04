plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "dk.familietavlen"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dk.familietavlen"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    // Én fælles nøgle til alle builds, så en ny version altid kan installeres
    // oven i den gamle (uden at familiens data forsvinder). Nøglen er offentlig
    // og kun beregnet til at installere appen selv. Se README.md.
    signingConfigs {
        create("faelles") {
            storeFile = file("noegle/familietavlen.keystore")
            storePassword = "familietavlen"
            keyAlias = "familietavlen"
            keyPassword = "familietavlen"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("faelles")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("faelles")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Skærmbillederne i README laves med Robolectric (uden telefon):
    // ./gradlew recordRoborazziDebug
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            // Valgfrit: hent Robolectrics store Android-filer fra et spejl af Maven Central
            // (fx -ProbolectricRepo=https://maven-central.storage-download.googleapis.com/maven2).
            providers.gradleProperty("robolectricRepo").orNull?.let {
                test.systemProperty("robolectric.dependency.repo.url", it)
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
