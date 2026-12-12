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

// Paid car models (the Mégane CC, Swan3DStudios; its author allowed it in our APKs) live in a
// private repo, megaopen-assets, laid out as assets/carview/<file>. Taken from -PmegaopenAssets,
// $MEGAOPEN_ASSETS, or a checkout beside this repo (../megaopen-assets, or ../../megaopen-assets
// from a worktree in MegaOpen-wt/<name>); without one the build has the free models only and
// CarModel.load falls back to them (the CC becomes the roofless cut of the sedan).
// A release build (RELEASE_TAG set) without the CC is refused: v1.20.0-rc2 went out that way
// and showed the owner a cut-down sedan instead of his car.
val paidAssets = ((findProperty("megaopenAssets") as String?) ?: System.getenv("MEGAOPEN_ASSETS")
    ?: listOf("../../megaopen-assets", "../../../megaopen-assets").map { rootDir.resolve(it) }
        .firstOrNull { it.resolve("assets/carview/megane_cc.glb").isFile }?.path
    ?: rootDir.resolve("../../megaopen-assets").path).let { file(it).resolve("assets") }
val releaseTag = System.getenv("RELEASE_TAG").orEmpty()
if (releaseTag.isNotEmpty() && !paidAssets.resolve("carview/megane_cc.glb").isFile)
    throw GradleException("carview: $releaseTag without the paid CC model ($paidAssets has no carview/megane_cc.glb): " +
        "build with -PmegaopenAssets=<megaopen-assets checkout>")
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
