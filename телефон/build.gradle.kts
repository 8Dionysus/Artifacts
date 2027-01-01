buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0") } }
plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}

android {
    namespace = "work.maister.artifacts"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "work.maister.artifacts"
        minSdk = 34
        targetSdk = 36
        versionCode = 5
        versionName = "0.5"
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
    }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    // Ed25519 uses no post-quantum Picnic tables or X509 reviewer localisation.
    packaging.resources.excludes += setOf(
        "org/bouncycastle/pqc/crypto/picnic/lowmc*.bin.properties",
        "org/bouncycastle/x509/CertPathReviewerMessages*.properties"
    )
    lint { checkReleaseBuilds = false }
}
dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
