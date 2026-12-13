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
    // .glb and .filamat must stay as they are in the APK; the scenes' ibl/*.webp are stored as they
    // are too (aapt never packs .webp), ~2.8 MB for the five (Env decodes them on the device)
    androidResources { noCompress += listOf("glb", "filamat") }
}

// The Mégane CC is in this repo (assets/carview/megane_cc.glb; its author allowed it). The private
// repo megaopen-assets keeps the owner's own files, laid out as assets/carview/<file>: owner.json
// (his number plate). Taken from -PmegaopenAssets, $MEGAOPEN_ASSETS, or a checkout beside this repo
// (../megaopen-assets, or ../../megaopen-assets from a worktree in MegaOpen-wt/<name>); without
// one the plates are blank, nothing else changes.
val ownAssets = ((findProperty("megaopenAssets") as String?) ?: System.getenv("MEGAOPEN_ASSETS")
    ?: listOf("../../megaopen-assets", "../../../megaopen-assets").map { rootDir.resolve(it) }
        .firstOrNull { it.resolve("assets").isDirectory }?.path
    ?: rootDir.resolve("../../megaopen-assets").path).let { file(it).resolve("assets") }
// The CC must be in every build: v1.20.0-rc2 went out without it and showed a cut-down sedan.
if (!file("src/main/assets/carview/megane_cc.glb").isFile)
    throw GradleException("carview: src/main/assets/carview/megane_cc.glb is missing (the CC, tracked in this repo)")
// Only owner.json is taken (copied into build/), whatever else the checkout holds: a model left
// there would be a duplicate asset of the repo's.
val ownerJson = ownAssets.resolve("carview/owner.json")
if (ownerJson.isFile) {
    val dir = layout.buildDirectory.dir("ownerAssets").get().asFile
    dir.resolve("carview").mkdirs()
    ownerJson.copyTo(dir.resolve("carview/owner.json"), overwrite = true)
    android.sourceSets.getByName("main").assets.srcDir(dir)
    logger.lifecycle("carview: the number plate from $ownerJson")
} else logger.lifecycle("carview: no $ownerJson: no number plate")

val filament = "1.74.0"   // the last one without kotlin-stdlib 2.4 (the project is on Kotlin 1.9)
dependencies {
    api("com.google.android.filament:filament-android:$filament")
    api("com.google.android.filament:gltfio-android:$filament")
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json for CarModelTest (android.jar has stubs)
}
