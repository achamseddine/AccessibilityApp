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

android {
    namespace = "org.signview.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.signview.tv"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "0.7.0"
        buildConfigField("String", "AZURE_SPEECH_KEY", "\"${localProps.getProperty("azure.speech.key", "")}\"")
        buildConfigField("String", "AZURE_SPEECH_REGION", "\"${localProps.getProperty("azure.speech.region", "")}\"")
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources { noCompress += "glb" }

    packaging { jniLibs { useLegacyPackaging = false } }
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

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
