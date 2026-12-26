plugins {
    id("com.android.application")
}

android {
    namespace = "com.glidewish.app.voice"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.glidewish.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-voice"
    }
    // Only the network transport and audio I/O are shared with the full app.
    sourceSets["main"].kotlin.directories.addAll(listOf(
        "../app/src/main/java/com/glidewish/app/audio",
        "../app/src/main/java/com/glidewish/app/live"
    ))
    buildTypes {
        create("preview") {
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
