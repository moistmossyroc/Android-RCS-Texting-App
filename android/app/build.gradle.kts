import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localSettings = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
/** Only its owner has this key. Anyone else's build is signed with the debug key Android makes on each computer. */
val ownKey = rootProject.file("../test.keystore")
val bridgeOutput = layout.buildDirectory.dir("bridge")

/** Android only lets an app run a program that is packaged like a native library, hence the .so name. */
val buildBridge by tasks.registering(Exec::class) {
    val source = rootProject.file("../bridge")
    inputs.files(fileTree(source) { include("**/*.go", "go.mod", "go.sum", "vendor/**") })
    outputs.dir(bridgeOutput)
    workingDir = source
    environment("GOOS", "android")
    environment("GOARCH", "arm64")
    environment("CGO_ENABLED", "0")
    commandLine(
        localSettings.getProperty("go.exe") ?: "go", "build", "-mod=vendor", "-trimpath", "-ldflags", "-s -w",
        "-o", bridgeOutput.get().file("arm64-v8a/libbridge.so").asFile.path, ".",
    )
}

/** The sign-in script belongs to libgm, so it always comes from the same version as the bridge. */
val copySignInScript by tasks.registering(Copy::class) {
    from(rootProject.file("../bridge/vendor/go.mau.fi/mautrix-gmessages/pkg/libgm/botguard.js"))
    into(layout.buildDirectory.dir("signInScript"))
}

android {
    namespace = "app.rcstext"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "app.rcstext"
        minSdk = 33
        targetSdk = 36
        versionCode = 64
        versionName = "0.45"
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        if (ownKey.exists()) create("personal") {
            storeFile = ownKey
            storePassword = "android"
            keyAlias = "test"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.findByName("personal") ?: signingConfigs["debug"] }
        release {
            signingConfig = signingConfigs.findByName("personal") ?: signingConfigs["debug"]
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    sourceSets["main"].jniLibs.srcDir(bridgeOutput)
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("signInScript"))
    // The code is compressed too, so the APK is small enough to be sent in chat.
    packaging { dex.useLegacyPackaging = true; jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libbridge.so" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

tasks.named("preBuild") { dependsOn(buildBridge, copySignInScript) }

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.0")
    implementation("com.google.mlkit:text-recognition:16.0.1") // finds words in pictures, on the phone itself
    // Translates on the phone itself. Only a language is downloaded, once, after asking.
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.mlkit:smart-reply:17.0.4") // works on the phone itself
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20180813")
}
