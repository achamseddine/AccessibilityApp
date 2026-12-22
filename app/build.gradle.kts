import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Optional cloud speech key, kept out of source control in local.properties:
//   azure.speech.key=...
//   azure.speech.region=westeurope
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// A second copy that installs next to the main app, to try new versions without losing
// the old one: ./gradlew assembleRelease -Pedition=beta  ->  "SignView Beta" (org.signview.tv.beta)
val beta = (findProperty("edition") as String?) == "beta"

android {
    namespace = "org.signview.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = if (beta) "org.signview.tv.beta" else "org.signview.tv"
        manifestPlaceholders["appLabel"] = if (beta) "SignView Beta" else "SignView"
        manifestPlaceholders["serviceLabel"] = if (beta) "SignView Beta interpreter" else "SignView interpreter"
        minSdk = 26
        targetSdk = 35
        versionCode = 23
        versionName = "0.12.3"
        // TVs use ARM chips: leave out the PC (x86) copies of the native libraries.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        buildConfigField("String", "AZURE_SPEECH_KEY", "\"${localProps.getProperty("azure.speech.key", "")}\"")
        buildConfigField("String", "AZURE_SPEECH_REGION", "\"${localProps.getProperty("azure.speech.region", "")}\"")
    }

    // Release signing key, kept outside the repository. Set in local.properties:
    //   signing.store=/path/to/signview-release.jks
    //   signing.password=...
    val store = localProps.getProperty("signing.store")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (store != null) create("release") {
            storeFile = store
            storePassword = localProps.getProperty("signing.password")
            keyAlias = "signview"
            keyPassword = localProps.getProperty("signing.password")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources { noCompress += listOf("glb", "task") }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            // Azure's wake-word ("keyword spotting") add-on: not used by SignView.
            excludes += listOf("**/libMicrosoft.CognitiveServices.Speech.extension.kws*.so")
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    val filament = "1.66.1"
    implementation("com.google.android.filament:filament-android:$filament")
    implementation("com.google.android.filament:gltfio-android:$filament")
    implementation("com.google.android.filament:filament-utils-android:$filament")
    implementation("com.microsoft.cognitiveservices.speech:client-sdk:1.53.1@aar")
    implementation("com.google.zxing:core:3.5.3") // QR code for entering the Azure key from a phone
    // Fingerspelling to the camera: hand tracking on the device, no internet needed.
    implementation("com.google.mediapipe:tasks-vision:0.10.35")
    val camerax = "1.4.2"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
