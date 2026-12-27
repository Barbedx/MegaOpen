plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The board's firmware version is the app's too: one release, one number.
val fwVersion: String = run {
    val v = rootProject.file("../src/Version.h").readText()
    Regex("""#define MEGAOPEN_VERSION "([0-9.]+)"""").find(v)?.groupValues?.get(1) ?: "0.0.0"
}
// The release tag this APK is built for (release.yml sets RELEASE_TAG; "" for a
// local build): an APK put on by hand still knows it is an rc and sees the next.
val releaseTag: String = providers.environmentVariable("RELEASE_TAG").getOrElse("")
// 2.1.0-rc2 -> 2010002, a build with no rc -> 2010099: each rc over the one before, the final over all.
val code: Int = fwVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c } * 100 +
    (Regex("""-rc(\d+)$""").find(releaseTag)?.groupValues?.get(1)?.toInt() ?: 99)

// The few things a fork changes, in one place (docs/design/companion-app.md).
val releasesRepo = "Barbedx/MegaOpen"
// GitHub over https only: the app's updates and cloud (update/, cloud/GitHub.kt).
val netHosts = listOf("api.github.com", "github.com", "objects.githubusercontent.com",
    "release-assets.githubusercontent.com")
// The board's USB device (variants/t2can/pins_arduino.h; res/xml/usb_device_filter.xml).
val usbVid = 0x303A
val usbPid = 0x80C3

android {
    namespace = "ua.megaopen.companion"
    compileSdk = 34
    defaultConfig {
        applicationId = "ua.megaopen.companion"
        minSdk = 24
        targetSdk = 34
        versionCode = code
        versionName = fwVersion
        buildConfigField("String", "RELEASES_REPO", "\"$releasesRepo\"")
        buildConfigField("String", "RELEASE_TAG", "\"$releaseTag\"")
        buildConfigField("String[]", "NET_HOSTS", netHosts.joinToString(",", "{", "}") { "\"$it\"" })
        buildConfigField("int", "USB_VID", "$usbVid")
        buildConfigField("int", "USB_PID", "$usbPid")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    // The release key lives in the repo's secrets (release.yml writes it to
    // MO_KEYSTORE); one key for every release, so each installs over the last.
    // Without it (CI on a push, a local build) the debug key signs.
    val ks = System.getenv("MO_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (ks != null) create("release") {
            storeFile = ks
            storeType = "pkcs12"
            storePassword = System.getenv("MO_KEYSTORE_PASS")
            keyAlias = "megaopen"
            keyPassword = System.getenv("MO_KEYSTORE_PASS")
        }
    }
    buildTypes {
        // A test build installs beside the released app (signed with another key).
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            // + x86_64: the PC emulator
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        release {
            // Head units are ARM; Filament (:carview) ships native code for every ABI otherwise.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (ks != null) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        // Lint is a gate: an error fails the build. Warnings are read, not fatal.
        abortOnError = true
        checkReleaseBuilds = true
        // A sideloaded app: the Play store's rules on target SDK age do not apply.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi", "GradleDependency", "NewerVersionAvailable")
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

// The unit tests see the assets as the APK packs them, from the build's merge step, not
// src/main/assets (the merge unpacks a `.gz` asset and drops the extension): DdtPackagedTest
// fails when the file the app opens is not in the package.
tasks.withType<Test>().configureEach {
    val variant = name.removePrefix("test").removeSuffix("UnitTest")   // Debug, Release
    val merged = tasks.named<com.android.build.gradle.tasks.MergeSourceSetFolders>("merge${variant}Assets").flatMap { it.outputDir }
    inputs.dir(merged)
    doFirst { systemProperty("mo.packagedAssets", merged.get().asFile.path) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.3")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation(project(":carview"))   // the 3D car (Filament)
    // the street map (docs/design/street-map.md); 13.0 is the last built with a Kotlin this project reads; OpenGL as Filament
    implementation("org.maplibre.gl:android-sdk-opengl:13.0.2")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json on the JVM
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
