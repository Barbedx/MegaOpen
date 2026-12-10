plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// The 3D car view (Filament): no data source of its own, a host feeds it.
// Used by Companion and meant to be dropped into other apps (BoardLauncher).
android {
    namespace = "ua.megaopen.carview"
    compileSdk = 34
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // .glb and .filamat must stay as they are in the APK
    androidResources { noCompress += listOf("glb", "filamat", "ktx") }
}

val filament = "1.74.0"   // the last one without kotlin-stdlib 2.4 (the project is on Kotlin 1.9)
dependencies {
    api("com.google.android.filament:filament-android:$filament")
    api("com.google.android.filament:gltfio-android:$filament")
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
}
