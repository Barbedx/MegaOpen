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

// Paid car models (the Mégane CC: Swan3DStudios, no redistribution) live in a private repo,
// megaopen-assets, laid out as assets/carview/<file>. Taken from -PmegaopenAssets, $MEGAOPEN_ASSETS
// or a checkout beside this repo (../megaopen-assets); without one the build has the free models
// only and CarModel.load falls back to them. Never in CI or a release: the licence (TurboSquid
// Standard) forbids an open format such as .glb in anything distributed; local builds only.
val paidAssets = ((findProperty("megaopenAssets") as String?) ?: System.getenv("MEGAOPEN_ASSETS")
    ?: rootDir.resolve("../../megaopen-assets").path).let { file(it).resolve("assets") }
if (paidAssets.isDirectory) {
    android.sourceSets.getByName("main").assets.srcDir(paidAssets)
    logger.lifecycle("carview: paid models from $paidAssets")
} else logger.lifecycle("carview: no paid models (${paidAssets.parentFile}): the free ones only")

val filament = "1.74.0"   // the last one without kotlin-stdlib 2.4 (the project is on Kotlin 1.9)
dependencies {
    api("com.google.android.filament:filament-android:$filament")
    api("com.google.android.filament:gltfio-android:$filament")
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json for CarModelTest (android.jar has stubs)
}
