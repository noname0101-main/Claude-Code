import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

// Familiens Firebase-projekt. google-services.json hentes med
//   npx -y firebase-tools@latest apps:sdkconfig ANDROID <app-id> --project <projekt>
// og lægges i app/. Den er ikke i git. Uden filen vælger forælderen den i appen,
// og barnets telefon får opsætningen fra QR-koden, ligesom før.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// Din egen signeringsnøgle (se README). Findes den ikke, bruges Androids debug-nøgle.
val noegleFil = file("noegle/noegle.properties")
val noegle = Properties().apply { if (noegleFil.exists()) noegleFil.inputStream().use { load(it) } }

android {
    namespace = "dk.skaermro"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dk.skaermro"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "1.6"
        ndk {
            // Kortet (MapLibre) har et stort bibliotek for hver slags processor. Kun dem, telefoner
            // (arm64-v8a og ældre armeabi-v7a) og emulatorer på en pc (x86_64) bruger.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // Pak bibliotekerne sammen, så APK-filen er mindre at hente og sende.
    packaging {
        jniLibs.useLegacyPackaging = true
    }

    signingConfigs {
        if (noegleFil.exists()) {
            create("egen") {
                storeFile = file("noegle/" + noegle.getProperty("storeFile"))
                storePassword = noegle.getProperty("storePassword")
                keyAlias = noegle.getProperty("keyAlias")
                keyPassword = noegle.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("egen")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("egen") ?: signingConfigs.getByName("debug")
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

    // Skærmbillederne i README laves med Robolectric (uden telefon):
    // ./gradlew recordRoborazziDebug
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            // Valgfrit: hent Robolectrics store Android-filer fra et spejl af Maven Central.
            providers.gradleProperty("robolectricRepo").orNull?.let {
                test.systemProperty("robolectric.dependency.repo.url", it)
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.play.location)
    implementation(libs.play.code.scanner)
    implementation(libs.zxing.core)
    implementation(libs.maplibre)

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
